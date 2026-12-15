# Notes & Caveats / 注意事项

Read this before patching and flashing. 刷机前请务必阅读。

## 通用事项 / General

1. **备份优先** — 修补前先备份原始 boot / ramdisk 镜像，出问题可恢复。
   Back up your original boot / ramdisk image before patching.
2. **platform 签名** — 本 APK 使用 `platform.pk8` / `platform.x509.pem` 签名，
   需与固件的 platform 密钥匹配，否则无法作为系统应用安装。
3. **仅 arm64 / arm32** — 运行库只有 `arm64-v8a` 与 `armeabi-v7a`，
   不支持 x86 设备 / 模拟器。

## 华为 / 麒麟设备 / Huawei / Kirin

- 华为 `init` 为静态链接，必须使用本版的 Magisk 28.1 sepolicy 注入路径；
  不要替换为 Magisk 29+ 的 sepolicy 实现，否则开机后无 Root。
- 内核与 ramdisk 可能分布于 `ramdisk`、`recovery_ramdisk`、`boot` 等多个分区。
  直接安装时请在弹窗中选择**实际承载 ramdisk 的分区**；不确定时可逐个尝试，
  选错不会导致刷写失败，会自动回退到探测结果。
- vbmeta / AVB / dm-verity / SELinux 的必需修补在底层强制执行，不受界面勾选影响，
  以防修补后卡开机。

## A/B 设备 / A/B devices

- 修补镜像需刷入**两个槽位**（`_a` 与 `_b`），否则 OTA 后可能失去 Root。
- 或关闭 AVB 校验（`--patch-vbmeta`），但会降低启动安全性。

## 无法开机 / Boot loop

1. 进入 fastboot 或第三方 Recovery，刷回备份的原始镜像。
2. 确认所选分区正确，重新修补后再刷入。
3. 附上完整安装日志与 boot logcat / dmesg 提交 issue。

## 更新检查 / Update check

应用内「检查更新」与「关于 - 查看源码」均指向
`jiexinb/WeaveMask-For-Huawei`，请从该仓库的 Releases 获取新版本。
