package io.github.seyud.weave.core.tasks

import android.net.Uri
import android.os.ParcelFileDescriptor
import android.os.Process
import android.system.Os
import androidx.annotation.WorkerThread
import androidx.core.os.postDelayed
import io.github.seyud.weave.core.AppApkPath
import io.github.seyud.weave.core.BuildConfig
import io.github.seyud.weave.core.Config
import io.github.seyud.weave.core.Const
import io.github.seyud.weave.core.Info
import io.github.seyud.weave.core.di.ServiceLocator
import io.github.seyud.weave.core.ktx.copyAll
import io.github.seyud.weave.core.ktx.writeTo
import io.github.seyud.weave.core.utils.DataChannel
import io.github.seyud.weave.core.utils.DummyList
import io.github.seyud.weave.core.utils.MediaStoreUtils
import io.github.seyud.weave.core.utils.MediaStoreUtils.openFd
import io.github.seyud.weave.core.utils.MediaStoreUtils.outputStream
import io.github.seyud.weave.core.utils.ProgressInputStream
import io.github.seyud.weave.core.utils.ProgressOutputStream
import io.github.seyud.weave.core.utils.RootUtils
import io.github.seyud.weave.core.utils.UsbBlockDevice
import com.topjohnwu.superuser.Shell
import com.topjohnwu.superuser.ShellUtils
import com.topjohnwu.superuser.internal.UiThreadHandler
import com.topjohnwu.superuser.nio.ExtendedFile
import com.topjohnwu.superuser.nio.FileSystemManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import timber.log.Timber
import java.io.Closeable
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.security.SecureRandom
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean

interface WholeFilePatcher : Closeable {
    @Throws(IOException::class)
    suspend fun start(input: InputStream): ExtendedFile

    @Throws(IOException::class)
    suspend fun finish(patched: ExtendedFile)

    // Release resources if the patching process is aborted before finish
    override fun close() {}
}

interface ImageExtractor {
    @Throws(IOException::class)
    suspend fun extract(channel: DataChannel)
}

abstract class MagiskInstallImpl protected constructor(
    protected val console: MutableList<String>,
    private val logs: MutableList<String>,
    protected val bootPartition: String = ""
) {

    private lateinit var installDir: ExtendedFile
    private lateinit var targetImage: ExtendedFile

    private val shell = Shell.getShell()
    private val useRootFs = shell.isRoot && Info.noDataExec
    protected val context get() = ServiceLocator.deContext

    private val rootFS get() = RootUtils.fs
    private val localFS get() = FileSystemManager.getLocal()

    private val destName: String by lazy {
        if (Config.randName) {
            val alpha = "abcdefghijklmnopqrstuvwxyz"
            val alphaNum = "$alpha${alpha.uppercase(Locale.ROOT)}0123456789"
            val random = SecureRandom()
            StringBuilder("magisk_patched-${BuildConfig.APP_VERSION_CODE}_").run {
                for (i in 1..5) {
                    append(alphaNum[random.nextInt(alphaNum.length)])
                }
                toString()
            }
        } else {
            "magisk_patched"
        }
    }

    private fun findImage(slot: String): Boolean {
        val cmd =
            "RECOVERYMODE=${Config.recovery} " +
            "VENDORBOOT=${Info.isVendorBoot} " +
            "SLOT=$slot " +
            "BOOT_PARTITION=$bootPartition " +
            "find_boot_image; echo \$BOOTIMAGE"
        val bootPath = ("($cmd)").fsh()
        if (bootPath.isEmpty()) {
            console.add("! Unable to detect target image")
            return false
        }
        targetImage = rootFS.getFile(bootPath)
        console.add("- Target image: $bootPath")
        return true
    }

    private fun findImage(): Boolean {
        return findImage(Info.slot)
    }

    private fun findSecondary(): Boolean {
        val slot = if (Info.slot == "_a") "_b" else "_a"
        console.add("- Target slot: $slot")
        return findImage(slot)
    }

    private suspend fun extractFiles(): Boolean {
        console.add("- Device platform: ${Const.CPU_ABI}")
        console.add("- Installing: ${BuildConfig.APP_VERSION_NAME} (${BuildConfig.APP_VERSION_CODE})")

        installDir = localFS.getFile(context.filesDir.parent, "install")
        installDir.deleteRecursively()
        installDir.mkdirs()

        try {
            // Extract binaries
            val info = context.applicationInfo
            val libs = File(info.nativeLibraryDir).listFiles { _, name ->
                name.startsWith("lib") && name.endsWith(".so")
            } ?: emptyArray()

            for (lib in libs) {
                val name = lib.name.substring(3, lib.name.length - 3)
                Os.symlink(lib.path, "$installDir/$name")
            }

            // Also extract magisk32 on 64-bit devices that supports 32-bit
            val abi32 = Const.CPU_ABI_32
            if (Process.is64Bit() && abi32 != null) {
                val name = "lib/$abi32/libmagisk.so"
                val entry = javaClass.classLoader!!.getResourceAsStream(name)
                if (entry != null) {
                    val magisk32 = File(installDir, "magisk32")
                    entry.writeTo(magisk32)
                }
            }

            // Extract scripts
            for (script in listOf("util_functions.sh", "boot_patch.sh", "addon.d.sh")) {
                val dest = File(installDir, script)
                context.assets.open(script).writeTo(dest)
            }
        } catch (e: Exception) {
            console.add("! Unable to extract files")
            Timber.e(e)
            return false
        }

        if (useRootFs) {
            // Move everything to tmpfs to workaround Samsung bullshit
            rootFS.getFile(Const.TMPDIR).also {
                arrayOf(
                    "rm -rf $it",
                    "mkdir -p $it",
                    "cp_readlink $installDir $it",
                    "rm -rf $installDir"
                ).sh()
                installDir = it
            }
        }

        return true
    }

    private suspend fun InputStream.copyAndCloseOut(out: OutputStream) =
        out.use { copyAll(it, 1024 * 1024) }

    private suspend fun processFile(uri: Uri, usbDeviceName: String? = null): Boolean {
        val input = try {
            if (uri.scheme.equals("https", ignoreCase = true) || uri.scheme.equals("http", ignoreCase = true)) {
                DataChannel.Http(ServiceLocator.okhttp, uri.toString())
            } else {
                DataChannel.File(ParcelFileDescriptor.AutoCloseInputStream(uri.openFd()).channel)
            }
        } catch (e: IOException) {
            console.add("! Error: " + (e.message ?: "Process error"))
            Timber.e(e)
            return false
        }
        return processInput(input, usbDeviceName)
    }

    private class SpeedTracker {
        var bytes = 0L
            private set
        private var prevBytes = 0L
        private var prevTime = 0L
        private var smoothedSpeed = -1f

        val mb get() = bytes.toFloat() / 1048576

        fun speed(now: Long): Float {
            if (prevTime == 0L || now - prevTime > 2000) {
                return 0f
            }
            return maxOf(0f, smoothedSpeed)
        }

        fun update(newBytes: Long): Boolean {
            if (newBytes == bytes) return false
            bytes = newBytes
            val now = System.currentTimeMillis()
            val dt = now - prevTime
            if (prevTime == 0L || dt <= 0) {
                prevBytes = newBytes
                prevTime = now
                return false
            }
            val instantSpeed = (newBytes - prevBytes).toFloat() * 1000 / dt / 1048576
            smoothedSpeed = if (smoothedSpeed < 0f) {
                instantSpeed
            } else {
                0.3f * instantSpeed + 0.7f * smoothedSpeed
            }
            prevBytes = newBytes
            prevTime = now
            return true
        }

        fun reset() {
            prevBytes = bytes
            prevTime = 0L
            smoothedSpeed = -1f
        }
    }

    private suspend fun processInput(input: DataChannel, usbDeviceName: String? = null): Boolean {
        try {
            input.use {
                PatchFileClassifier(input).use { file ->
                    logs.add("Input type: ${file.type}, payload: ${file.entryPath ?: "<input>"}")
                    if (usbDeviceName != null && file.type != PatchFileClassifier.Type.RecoveryGpt) {
                        console.add("! Selected file is not a recovery disk image")
                        return false
                    }
                    return when (file.type) {
                        PatchFileClassifier.Type.Tar -> {
                            processWholeFile(file, "tar") { out ->
                                TarProcessor(installDir, out, console, logs)
                            }
                        }
                        PatchFileClassifier.Type.RecoveryGpt -> {
                            file.entryPath?.let { console.add("- Processing $it") }
                            if (usbDeviceName != null) {
                                processUsbRecovery(file, usbDeviceName)
                            } else {
                                processWholeFile(file, "bin") { out ->
                                    RecoveryGptProcessor(installDir, out, console, logs)
                                }
                            }
                        }
                        PatchFileClassifier.Type.PayloadBin -> extractAndProcessImage { out ->
                            console.add("- Processing as OTA package")
                            OtaPayloadExtractor(out, console, logs).extract(file.openChannel())
                        }
                        PatchFileClassifier.Type.BootZip -> extractAndProcessImage { out ->
                            console.add("- Extracting: ${file.entryPath} (${file.size} bytes)")
                            file.openStream().use { it.copyAndCloseOut(out.newOutputStream()) }
                        }
                        PatchFileClassifier.Type.RawFile -> extractAndProcessImage { out ->
                            console.add("- Copying image to cache")
                            file.openStream().use { it.copyAndCloseOut(out.newOutputStream()) }
                        }
                    }
                }
            }
        } catch (e: IOException) {
            console.add("! Process error")
            Timber.e(e)
            return false
        }
    }

    private suspend fun runWholeFilePatcher(
        file: PatchFileClassifier,
        rawOut: OutputStream,
        outputLabel: String,
        createPatcher: (OutputStream) -> WholeFilePatcher
    ): Boolean {
        val max = file.rawSize
        val total = max.toFloat() / 1048576
        val readTracker = SpeedTracker()
        val writeTracker = SpeedTracker()

        fun emitProgress() {
            val now = System.currentTimeMillis()
            val readSpeed = readTracker.speed(now)
            val writeSpeed = writeTracker.speed(now)
            val readInfo = if (max > 0) {
                val pct = readTracker.bytes * 100 / max
                "%.2f / %.2f MB (%d%%) - %.2f MB/s".format(readTracker.mb, total, pct, readSpeed)
            } else {
                "%.2f MB / ?? - %.2f MB/s".format(readTracker.mb, readSpeed)
            }
            val writeInfo = "%.2f MB - %.2f MB/s".format(writeTracker.mb, writeSpeed)
            console.add("\rRead : $readInfo\nWrite: $writeInfo")
        }

        val outStream = ProgressOutputStream(rawOut) { bytes ->
            if (writeTracker.update(bytes)) emitProgress()
        }
        val patcher = createPatcher(outStream)

        // Process input file
        try {
            val input = file.openStream { raw ->
                ProgressInputStream(raw) { bytes ->
                    if (readTracker.update(bytes)) emitProgress()
                }
            }
            targetImage = patcher.start(input)
        } catch (e: IOException) {
            patcher.close()
            runCatching { outStream.close() }
            if (e is TarProcessor.NoBootException)
                console.add("! No boot image found")
            console.add("! Process error")
            Timber.e(e)
            return false
        }

        // Patch file
        if (!patchBoot()) {
            patcher.close()
            runCatching { outStream.close() }
            return false
        }

        readTracker.reset()
        writeTracker.reset()

        // Output file
        try {
            val newBoot = installDir.getChildFile("new-boot.img")
            patcher.finish(newBoot)
            newBoot.delete()
            outStream.close()
        } catch (e: IOException) {
            patcher.close()
            runCatching { outStream.close() }
            console.add("! Failed to output to $outputLabel")
            Timber.e(e)
            return false
        } finally {
            patcher.close()
            runCatching { outStream.close() }
        }

        return true
    }

    // Patch the boot image in a whole file (e.g. tar archive), and output a new file
    // with all the original contents and the patched boot image
    private suspend fun processWholeFile(
        file: PatchFileClassifier,
        ext: String,
        createPatcher: (OutputStream) -> WholeFilePatcher
    ): Boolean {
        val outFile = MediaStoreUtils.getFile("$destName.$ext")
        val outStream = outFile.uri.outputStream().buffered(1024 * 1024)
        if (!runWholeFilePatcher(file, outStream, outFile.toString(), createPatcher)) {
            outFile.delete()
            return false
        }
        return onOutputWritten(outFile)
    }

    private suspend fun processUsbRecovery(file: PatchFileClassifier, usbDeviceName: String): Boolean {
        val outStream = try {
            UsbBlockDevice.open(context, usbDeviceName, file.size, console, logs)
        } catch (e: IOException) {
            console.add("! " + (e.message ?: "Failed to open USB drive"))
            Timber.e(e)
            return false
        }
        if (!runWholeFilePatcher(file, outStream, usbDeviceName) { out ->
            RecoveryGptProcessor(installDir, out, console, logs)
        }) {
            return false
        }

        console.add("")
        console.add("****************************")
        console.add(" Recovery image flashed to USB ")
        console.add("****************************")

        targetImage.delete()
        "cp_readlink $installDir".sh()
        return true
    }

    // Extract the boot image from the input, and output the patched boot image
    private suspend fun extractAndProcessImage(extract: suspend (ExtendedFile) -> Unit): Boolean {
        // Process input file
        targetImage = installDir.getChildFile("boot.img")
        try {
            extract(targetImage)
        } catch (e: IOException) {
            console.add("! Process error")
            Timber.e(e)
            return false
        }

        // Patch file
        if (!patchBoot())
            return false

        // Output file
        val outFile = MediaStoreUtils.getFile("$destName.img")
        try {
            val newBoot = installDir.getChildFile("new-boot.img")
            outFile.uri.outputStream().use { out ->
                newBoot.newInputStream().use { it.copyAll(out, 1024 * 1024) }
            }
            newBoot.delete()
        } catch (e: IOException) {
            console.add("! Failed to output to $outFile")
            outFile.delete()
            Timber.e(e)
            return false
        }

        return onOutputWritten(outFile)
    }

    private fun onOutputWritten(outFile: MediaStoreUtils.UriFile): Boolean {
        console.add("")
        console.add("****************************")
        console.add(" Output file is written to ")
        console.add(" $outFile ")
        console.add("****************************")

        // Fix up binaries
        targetImage.delete()
        "cp_readlink $installDir".sh()

        return true
    }

    private fun patchBoot(): Boolean {
        val newBoot = installDir.getChildFile("new-boot.img")
        if (!useRootFs) {
            // Create output files before hand
            newBoot.createNewFile()
            File(installDir, "stock_boot.img").createNewFile()
        }

        // vbmeta 与 SELinux(sepolicy) 修补是华为 / AVB 设备能否正常开机的硬性前提，
        // 必须与界面的勾选状态解耦：界面上这两个开关默认不勾选（只用于控制子选项是
        // 否展开），但底层刷入时恒定开启，否则未清除的 vbmeta flag / 未修补的 sepolicy
        // 会直接导致卡开机。用户勾选后仅改变 SELINUX_MODE / VBMETA_* 这些细化参数。
        val cmds = arrayOf(
            "cd $installDir",
            "KEEPFORCEENCRYPT=${Config.keepEnc} " +
            "KEEPVERITY=${Config.keepVerity} " +
            "PATCHVBMETAFLAG=true " +
            "PATCHSELINUX=true " +
            "SELINUX_MODE=${Config.selinuxMode} " +
            "VBMETA_ARCH=${Config.vbmetaArch.ifEmpty { "auto" }} " +
            "VBMETA_HASH=${Config.vbmetaHash} " +
            "VBMETA_VERSION=${Config.vbmetaVersion} " +
            "RECOVERYMODE=${Config.recovery} " +
            "LEGACYSAR=${Info.legacySAR} " +
            "sh boot_patch.sh $targetImage")
        val isSuccess = cmds.sh().isSuccess

        shell.newJob().add("./magiskboot cleanup", "cd /").exec()

        return isSuccess
    }

    private fun flashBoot() = "direct_install $installDir $targetImage".sh().isSuccess

    private fun postOTA(): Boolean {
        "post_ota".sh()

        console.add("*************************************************************")
        console.add(" Next reboot will boot to second slot!")
        console.add(" Go back to System Updates and press Restart to complete OTA")
        console.add("*************************************************************")
        return true
    }

    // 镜像修补的完整日志：boot_patch.sh 的 ui_print 走 stdout，而 magiskboot 的
    // 详细信息（解包/重打包/fstab/dtb/hexpatch 等）全部走 stderr。此前 stderr 只
    // 写入静默的 logs 列表，终端看不到，导致"修补镜像日志不完整"。这里让 stdout
    // 和 stderr 都进入 console（Compose 下即 outItems，会同步到终端与日志文件）。
    private fun String.sh() = shell.newJob().add(this).to(console, console).exec()
    private fun Array<String>.sh() = shell.newJob().add(*this).to(console, console).exec()
    private fun String.fsh() = ShellUtils.fastCmd(shell, this)

    protected suspend fun patchFile(file: Uri, usbDeviceName: String? = null) =
        extractFiles() && processFile(file, usbDeviceName)

    protected suspend fun direct() = findImage() && extractFiles() && patchBoot() && flashBoot()

    protected suspend fun secondSlot() =
        findSecondary() && extractFiles() && patchBoot() && flashBoot() && postOTA()

    protected suspend fun fixEnv() = extractFiles() && "fix_env $installDir".sh().isSuccess

    protected fun restore() = findImage() && "restore_imgs $targetImage".sh().isSuccess

    protected fun uninstall() = "run_uninstaller $AppApkPath".sh().isSuccess

    @WorkerThread
    protected abstract suspend fun operations(): Boolean

    open suspend fun exec(): Boolean {
        if (haveActiveSession.getAndSet(true))
            return false

        // Always release the session: if the caller is cancelled, withContext throws once the
        // operations finish, and a stuck session would make every later operation fail
        val result = try {
            withContext(Dispatchers.IO) { operations() }
        } finally {
            haveActiveSession.set(false)
        }
        if (result)
            return true

        // Not every operation initializes installDir
        if (::installDir.isInitialized)
            Shell.cmd("rm -rf $installDir").submit()
        return false
    }

    companion object {
        private var haveActiveSession = AtomicBoolean(false)
    }
}

abstract class ConsoleInstaller(
    console: MutableList<String>,
    logs: MutableList<String>,
    bootPartition: String = ""
) : MagiskInstallImpl(console, logs, bootPartition) {
    override suspend fun exec(): Boolean {
        val success = super.exec()
        if (success) {
            console.add("- All done!")
        } else {
            console.add("! Installation failed")
        }
        return success
    }
}

abstract class CallBackInstaller : MagiskInstallImpl(DummyList, DummyList) {
    suspend fun exec(callback: (Boolean) -> Unit): Boolean {
        val success = exec()
        callback(success)
        return success
    }
}

class MagiskInstaller {

    class Patch(
        private val uri: Uri,
        private val usbDeviceName: String? = null,
        console: MutableList<String>,
        logs: MutableList<String>
    ) : ConsoleInstaller(console, logs) {
        override suspend fun operations() = patchFile(uri, usbDeviceName)
    }

    class Download(
        private val url: String,
        console: MutableList<String>,
        logs: MutableList<String>
    ) : ConsoleInstaller(console, logs) {
        // Fork: kept for the existing URL patch entry; routed through the same
        // unified pipeline as local files (DataChannel accepts http/https URIs)
        override suspend fun operations() = patchFile(Uri.parse(url))
    }

    class SecondSlot(
        console: MutableList<String>,
        logs: MutableList<String>,
        bootPartition: String = ""
    ) : ConsoleInstaller(console, logs, bootPartition) {
        override suspend fun operations() = secondSlot()
    }

    class Direct(
        console: MutableList<String>,
        logs: MutableList<String>,
        bootPartition: String = ""
    ) : ConsoleInstaller(console, logs, bootPartition) {
        override suspend fun operations() = direct()
    }

    class Emulator(
        console: MutableList<String>,
        logs: MutableList<String>
    ) : ConsoleInstaller(console, logs) {
        override suspend fun operations() = fixEnv()
    }

    class Uninstall(
        console: MutableList<String>,
        logs: MutableList<String>
    ) : ConsoleInstaller(console, logs) {
        override suspend fun operations() = uninstall()

        override suspend fun exec(): Boolean {
            val success = super.exec()
            if (success) {
                UiThreadHandler.handler.postDelayed(3000) {
                    Shell.cmd("pm uninstall ${context.packageName}").exec()
                }
            }
            return success
        }
    }

    class Restore : CallBackInstaller() {
        override suspend fun operations() = restore()
    }

    class FixEnv : CallBackInstaller() {
        override suspend fun operations() = fixEnv()
    }

    companion object {
        // 分区列表在一台设备上是固定的（只有刷机/换机才会变），进程内探测一次后
        // 常驻缓存：进入安装页、点"开始"弹分区框都直接命中缓存，做到"打开即用"，
        // 不再每次重复跑 shell。Shell 探测脚本本身也已优化为纯 shell 内建、零 fork。
        @Volatile
        private var cachedFlashPartitions: List<String>? = null

        /**
         * 分区弹窗初始值：不预置任何设备可能没有的分区。
         * 只列真实探测到的分区；探测为空时 UI 跳过弹窗，走 find_boot_image 自动探测。
         */
        val fallbackFlashPartitions: List<String> = emptyList()

        /**
         * 自包含的分区表探测命令（每次都用 APK 里的最新逻辑，不依赖 shell 会话里
         * 可能陈旧的 list_flash_partitions 函数）。三处探测，纯 shell 内建零 fork：
         *   1. /dev/block/by-name* 各常见符号链接位置的节点名（华为是符号链接，
         *      不能用 -e 过滤，会把指向块设备的链接误判为不存在）；
         *   2. /proc/cmdline（'=' 归一化后整词精确匹配）；
         *   3. sysfs uevent 的 PARTNAME —— 华为隐藏 by-name 时的权威来源，
         *      find_boot_image 也靠它解析，两者看到的分区一致。
         *
         * 只输出设备上真实存在的分区：没有对应分区就不报告，绝不做兜底猜测。
         * 单行空格分隔输出（fastCmd 只取最后一行），ramdisk 变体优先。
         */
        private val PROBE_CMD = listOf(
            "_n=' ';",
            "for _p in /dev/block/by-name/\u002a /dev/block/bootdevice/by-name/\u002a /dev/block/platform/\u002a/by-name/\u002a /dev/block/by-name/system/\u002a; do",
            "  _b=\${_p##\u002a/}; case \"\$_b\" in '*') continue;; esac; _n=\"\$_n\$_b \";",
            "done;",
            "_c=' '; read -r _c < /proc/cmdline 2>/dev/null; _c=\"\$_c\"; _c=\"\${_c//=/ }\"; _n=\"\$_n\$_c \";",
            "for _u in /sys/dev/block/\u002a/uevent; do",
            "  [ -r \"\$_u\" ] || continue;",
            "  while IFS='=' read -r _k _v; do",
            "    [ \"\$_k\" = PARTNAME ] && _n=\"\$_n\$_v \";",
            "  done < \"\$_u\";",
            "done;",
            "_out='';",
            "for _part in ramdisk recovery_ramdisk init_boot vendor_boot recovery boot; do",
            "  case \"\$_n\" in",
            "    *\" \$_part \"*|*\" \${_part}_a \"*|*\" \${_part}_b \"*) _out=\"\$_out\$_part \";;",
            "  esac;",
            "done;",
            "echo \"\$_out\""
        ).joinToString("\n")

        /**
         * 列出设备上真实存在、可用于刷入 Magisk 的候选分区名（带进程内缓存）。
         * 顺序仅为推荐展示（ramdisk 优先），绝不新增设备不存在的候选。
         * 空结果不缓存，留给 shell 就绪后的重探机会。
         */
        @JvmStatic
        fun listFlashPartitions(): List<String> {
            cachedFlashPartitions?.let { if (it.isNotEmpty()) return it }

            val out = runCatching {
                ShellUtils.fastCmd(Shell.getShell(), PROBE_CMD)
            }.getOrDefault("")
            val found = out.split(Regex("\\s+"))
                .map { it.trim() }.filter { it.isNotEmpty() }
                .distinct()

            val order = listOf(
                "ramdisk", "recovery_ramdisk", "init_boot", "vendor_boot", "recovery", "boot"
            )
            val result = found.sortedBy { order.indexOf(it).let { i -> if (i < 0) order.size else i } }
            if (result.isNotEmpty()) cachedFlashPartitions = result
            return result
        }

        /** 刷机/换机后如需强制重检，或点"开始"弹分区框前调用，清空缓存。 */
        @JvmStatic
        fun clearFlashPartitionsCache() {
            cachedFlashPartitions = null
        }

        /** 强制重新探测（清缓存 + 立即探测），用于点"开始"时的即时获取。 */
        @JvmStatic
        fun listFlashPartitionsFresh(): List<String> {
            cachedFlashPartitions = null
            return listFlashPartitions()
        }
    }
}
