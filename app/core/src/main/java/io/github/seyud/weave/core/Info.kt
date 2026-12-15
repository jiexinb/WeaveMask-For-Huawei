package io.github.seyud.weave.core

import android.app.KeyguardManager
import android.os.Build
import androidx.lifecycle.MutableLiveData
import io.github.seyud.weave.core.AppContext
import io.github.seyud.weave.core.ktx.getProperty
import io.github.seyud.weave.core.model.UpdateInfo
import io.github.seyud.weave.core.repository.NetworkService
import com.topjohnwu.superuser.CallbackList
import com.topjohnwu.superuser.Shell
import com.topjohnwu.superuser.ShellUtils.fastCmd
import com.topjohnwu.superuser.ShellUtils.fastCmdResult
import kotlinx.coroutines.Runnable

object Info {

    private val EMPTY_UPDATE = UpdateInfo()
    private var updateCacheKey = ""
    var update = EMPTY_UPDATE
        private set

    suspend fun fetchUpdate(svc: NetworkService): UpdateInfo? {
        val cacheKey = "${Config.updateChannel}|${Config.customChannelUrl}"
        return if (update === EMPTY_UPDATE || updateCacheKey != cacheKey) {
            svc.fetchUpdate()?.apply {
                update = this
                updateCacheKey = cacheKey
            }
        } else update
    }

    fun resetUpdate() {
        update = EMPTY_UPDATE
        updateCacheKey = ""
    }

    var isRooted = false
    var noDataExec = false
    var patchBootVbmeta = false

    @JvmStatic var env = Env()
        private set
    @JvmStatic var isSAR = false
        private set
    var legacySAR = false
        private set
    var isAB = false
        private set
    var slot = ""
        private set
    var isVendorBoot = false
        private set
    private val zygiskEnvInjected = System.getenv("ZYGISK_ENABLED") == "1"

    /**
     * 设备上是否存在任意生效的 Zygisk 实现（含 ZygiskNext / ReZygisk 等第三方）。
     * 由 root shell 的 check_zygisk_enabled 在 [init] 时检测一次。
     * 第三方 Zygisk 未必给管理器进程注入 ZYGISK_ENABLED 环境变量，
     * 单靠 [zygiskEnvInjected] 会把"刷入成功"误判为"已禁用"。
     */
    @JvmStatic var zygiskDetectedByShell = false
        private set

    /**
     * Zygisk 是否启用：daemon 注入了 ZYGISK_ENABLED=1，
     * 或设备上检测到任意生效的 Zygisk 实现（含第三方），
     * 或用户在设置中开启了手动注入（[Config.zygiskEnvInject]）
     */
    @JvmStatic val isZygiskEnabled: Boolean
        get() = zygiskEnvInjected || zygiskDetectedByShell || Config.zygiskEnvInject
    @JvmStatic val isFDE get() = crypto == "block"
    @JvmStatic var ramdisk = false
        private set
    private var crypto = ""

    val isEmulator =
        Build.DEVICE.contains("vsoc")
            || getProperty("ro.kernel.qemu", "0") == "1"
            || getProperty("ro.boot.qemu", "0") == "1"

    val isGooglebook get() =
        AppContext.packageManager.hasSystemFeature("com.google.desktop.gms")

    val isPixel get() =
        Build.BRAND.equals("google", ignoreCase = true) && !isGooglebook && !isEmulator

    val isHeadlessSystemUser by lazy {
        getProperty("ro.fw.mu.headless_system_user", "false").toBoolean()
    }

    val isConnected = MutableLiveData(false)

    val isRootServiceConnected = MutableLiveData(false)

    val showSuperUser: Boolean get() {
        return env.isActive && (Const.USER_ID == 0 || isHeadlessSystemUser
                || Config.suMultiuserMode == Config.Value.MULTIUSER_MODE_USER)
    }

    val isDeviceSecure get() =
        AppContext.getSystemService(KeyguardManager::class.java).isDeviceSecure

    class Env(
        val versionString: String = "",
        val isDebug: Boolean = false,
        code: Int = -1
    ) {
        val versionCode = when {
            code < Const.Version.MIN_VERCODE -> -1
            isRooted -> code
            else -> -1
        }
        val isUnsupported = code > 0 && code < Const.Version.MIN_VERCODE
        val isActive = versionCode > 0
    }

    /** 执行一次 root shell 的 (app_init)，返回它 printvar 出来的键值。 */
    private fun readAppInit(shell: Shell): Map<String, String> {
        val map = mutableMapOf<String, String>()
        val list = object : CallbackList<String>(Runnable::run) {
            override fun onAddElement(e: String) {
                val split = e.split("=", limit = 2)
                if (split.size >= 2) map[split[0]] = split[1]
            }
        }
        shell.newJob().add("(app_init)").to(list).exec()
        return map
    }

    /**
     * 把 (app_init) 的结果应用到运行时状态字段。ramdisk / Zygisk 等状态在
     * 刷入镜像或安装第三方 Zygisk 后可能变化，首页加载时通过 [refreshStatus]
     * 重新执行本方法，避免只依赖进程启动时的旧快照而误判"不支持/已禁用"。
     */
    private fun applyRuntimeStatus(map: Map<String, String>, shell: Shell) {
        fun getVar(name: String) = map[name] ?: ""
        fun getBool(name: String) = map[name].toBoolean()

        isSAR = getBool("SYSTEM_AS_ROOT")
        ramdisk = getBool("RAMDISKEXIST")
        // Zygisk 检测走独立的轻量检查（只读固定的模块目录，绝不再扫描
        // /proc/[0-9]*/maps —— 那会在华为内核上冻结整个 App 启动）。
        // 第三方实现（zygisksu/ZygiskNext/ReZygisk）不会给管理器进程注入
        // ZYGISK_ENABLED，单靠环境变量会误判为"已禁用"，故补一次目录检测。
        zygiskDetectedByShell = shell.isRoot && fastCmdResult(shell, "check_zygisk_enabled")
        isAB = getBool("ISAB")
        patchBootVbmeta = getBool("PATCHVBMETAFLAG")
        crypto = getVar("CRYPTOTYPE")
        slot = getVar("SLOT")
        legacySAR = getBool("LEGACYSAR")
        isVendorBoot = getBool("VENDORBOOT")
    }

    /**
     * 首页/设置页进入时调用，只刷新会在运行时变化的状态（Zygisk 模块开关）。
     *
     * 刻意不重新执行 (app_init)：那会在每次进主页时跑 mount_partitions /
     * run_migrations / check_boot_ramdisk 等整套初始化。ramdisk 由刷机时的镜像
     * 决定、只有重启后才变化，Info.init() 在进程启动时已检测一次，无需重载。
     * 之前每次进主页都重跑 app_init 也是造成卡顿的原因之一。
     */
    fun refreshStatus(shell: Shell) {
        if (!shell.isRoot) return
        zygiskDetectedByShell = runCatching {
            fastCmdResult(shell, "check_zygisk_enabled")
        }.getOrDefault(false)
        // 冷启动时 UI 可能抢在 Info.init() 之前渲染,导致 ramdisk 停留在默认
        // false、首页误显示"Ramdisk 不支持"。这里从已刷入的 config 轻量重读
        // 一次,保证进主页时状态正确(不重跑整套 app_init)。
        runCatching {
            fastCmd(shell, "grep -m1 '^RAMDISKEXIST=' \\$(magisk --path)/.magisk/config 2>/dev/null")
                .substringAfter('=', "").trim()
                .let { if (it.isNotEmpty()) ramdisk = it.toBoolean() }
        }
    }

    fun init(shell: Shell) {
        if (shell.isRoot) {
            val v = fastCmd(shell, "magisk -v").split(":")
            env = Env(
                v[0], v.size >= 3 && v[2] == "D",
                runCatching { fastCmd("magisk -V").toInt() }.getOrDefault(-1)
            )
            Config.denyList = fastCmdResult(shell, "magisk --denylist status")
        }

        val map = readAppInit(shell)
        applyRuntimeStatus(map, shell)

        fun getVar(name: String) = map[name] ?: ""
        fun getBool(name: String) = map[name].toBoolean()

        // Default presets
        Config.recovery = getBool("RECOVERYMODE")
        Config.keepVerity = getBool("KEEPVERITY")
        Config.keepEnc = getBool("KEEPFORCEENCRYPT")
        // Optional patch switches default OFF so sub-options stay collapsed
        // until the user opts in. Only turn on when the installed config
        // explicitly recorded true.
        Config.patchSelinux = getVar("PATCHSELINUX").let { it.isNotEmpty() && it.toBoolean() }
        Config.patchVbmeta = getVar("PATCHVBMETAFLAG").let { it.isNotEmpty() && it.toBoolean() }
        Config.selinuxMode = getVar("SELINUX_MODE").toIntOrNull() ?: 0
        Config.vbmetaArch = getVar("VBMETA_ARCH")
        Config.vbmetaHash = getVar("VBMETA_HASH").ifEmpty { "sha256" }
        Config.vbmetaVersion = getVar("VBMETA_VERSION").ifEmpty { "v2" }
    }
}
