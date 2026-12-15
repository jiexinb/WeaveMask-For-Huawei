[English](README.md) | 简体中文

# WeaveMask 华为定制版

![](docs/images/logo.png)

基于 Magisk 28.1 sepolicy 的华为 / 麒麟设备专用分支，配备 Miuix UI 与华为专属启动 / ramdisk 修复。

> **这是一个独立构建**，维护地址为
> [jiexinb/WeaveMask-For-Huawei](https://github.com/jiexinb/WeaveMask-For-Huawei)。
> 与上游 Seyud/WeaveMask 项目无关联。

## 为什么是这个版本

华为与麒麟设备把内核和 ramdisk 拆分到非标准分区（`ramdisk`、`recovery_ramdisk`、`boot` 等），且其 `init` 为静态链接，导致 Magisk 29+ 使用的 sepolicy 注入失效。本版本：

- 恢复 **Magisk 28.1 sepolicy / LD_PRELOAD** 注入路径，兼容华为静态 `init`。
- 探测刷入目标时 **优先 ramdisk 分区**，保证分区列表始终列出含 ramdisk 的分区。
- 强化 **vbmeta / AVB / dm-verity / SELinux** 修补，确保修补后的镜像仍可开机（必需的 vbmeta 与 sepolicy 修补始终执行）。
- 提供 **platform 签名** APK 并移除管理器证书强校验，可作为系统应用装入华为固件。
- 仅保留 `arm64-v8a` / `armeabi-v7a` 运行库并深度裁剪资源，安装体积更小。

## 功能特性

- **MagiskSU**: 为应用提供 Root 权限
- **Magisk 模块**: 通过安装模块修改只读分区
- **MagiskBoot**: 最完整的 Android 镜像解包与重打包工具
- **Zygisk**: 在每个 Android 应用进程中运行代码（可正确识别第三方 Zygisk 实现）
- **白名单模式**: 自动将所有非系统应用加入 DenyList，仅显式授权的应用可获取 Root。与 Zygisk Next 双向同步。
- **模块仓库**: 内置浏览 [KernelSU 模块仓库](https://modules.kernelsu.org)
- **WebUI**: 支持模块 Web 界面，集成 Material You 取色
- **自定义设置**: 6 种主题模式、Material You 取色、双首页布局（经典 / Weavsk）、模糊效果、浮动底栏、页面缩放、多图标切换

## 下载

从 [GitHub Releases](https://github.com/jiexinb/WeaveMask-For-Huawei/releases) 获取最新签名 APK。

## 刷入前须知

设备相关注意事项见 [NOTES.md](NOTES.md)，完整变更历史见 [CHANGELOG.md](CHANGELOG.md)。简要如下：

1. 修补前请备份原始 boot / ramdisk 镜像。
2. A/B 设备请将修补镜像刷入 **两个槽位**，或关闭 AVB 校验。
3. 若设备无法开机，请用 fastboot 或第三方 Recovery 恢复备份镜像。

## 问题反馈

请在 [GitHub Issues](https://github.com/jiexinb/WeaveMask-For-Huawei/issues) 提交问题。

- 安装问题：请上传镜像文件与完整安装日志
- 开机问题：请上传 boot logcat 或 dmesg
- 应用崩溃：请录制并上传崩溃时的 logcat

## 构建

```bash
./build.py -vr all
```

签名密钥、ABI 与版本号在 `config.prop` 中配置。

## 鸣谢

- [Magisk](https://github.com/topjohnwu/Magisk)
- [Miuix](https://github.com/compose-miuix-ui/miuix)
- [KernelSU](https://github.com/tiann/KernelSU)
- [InstallerX-Revived](https://github.com/wxxsfxyzm/InstallerX-Revived)
- [Seyud/WeaveMask](https://github.com/Seyud/WeaveMask) —— 本分支所基于的上游项目

## 许可证

    WeaveMask 及所有 git 子模块均为自由软件：
    您可以按照自由软件基金会发布的 GNU 通用公共许可证第 3 版
    或（您选择的）更高版本的条款重新分发和/或修改本程序。

    本程序的发布希望它能有用，但没有任何保证；
    甚至没有隐含的适销性或特定用途适用性的保证。
    有关更多详细信息，请参阅 GNU 通用公共许可证。

    您应已收到 GNU 通用公共许可证的副本。
    如果没有，请参阅 <http://www.gnu.org/licenses/>。
