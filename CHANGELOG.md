# Changelog / 更新日志

All notable changes to this Huawei-specific build are documented here.
本文件记录本华为定制版的所有重要变更。

## [0e5872128-31.1D-hw]

### Huawei compatibility / 华为兼容
- 恢复 Magisk 28.1 sepolicy / LD_PRELOAD 注入路径，兼容华为静态链接的 `init`。
- ramdisk 优先：直接安装的分区弹窗始终列出含 ramdisk 的候选分区。
- 底层强制 vbmeta / sepolicy 修补，修复修补后无法开机的问题。
- 平台签名 APK，移除管理器 su 证书强校验；修复爱玩机工具箱模块识别。

### Performance / 性能
- 分区探测改为单次快照 + 纯 shell 内建匹配（零 fork），检测从数秒降至约 0.1ms。
- Kotlin 层加入分区列表进程内缓存与核心候选兜底，弹窗打开即用、无需返回重试。
- 开启 R8 full mode 深度代码缩减，cold start 更快、dex 更小。
- 修复第三方 Zygisk 已启用却显示禁用、刷入后 Ramdisk 显示不支持的状态问题。
- 修复授权弹窗卡顿与打开软件卡死。

### Size / 体积
- 仅保留 arm64-v8a / armeabi-v7a 运行库，移除全部 x86 库。
- 裁剪语言资源至简体中文 / 繁体中文 / 英文，去调试符号，shrinkResources。
- 移除 WebView 演示用 eruda 资源。

### Fixed / 修复
- 镜像重打包保持原始大小对齐。
- 统一版本号：native 与 APK 使用同一 `版本-hw` 字符串。
