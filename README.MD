English | [简体中文](README_CN.md)

# WeaveMask for Huawei

![](docs/images/logo.png)

A Magisk fork for Huawei / Kirin devices, built on Magisk 28.1 sepolicy with a
Miuix UI and Huawei-specific boot / ramdisk fixes.

> **This is an independent build** maintained at
> [jiexinb/WeaveMask-For-Huawei](https://github.com/jiexinb/WeaveMask-For-Huawei).
> It is not affiliated with the upstream Seyud/WeaveMask project.

## Why this build

Huawei and Kirin devices split the kernel and ramdisk across non-standard
partitions (`ramdisk`, `recovery_ramdisk`, `boot`, ...), and their `init` is
statically linked, which breaks the sepolicy injection used by Magisk 29+.
This build:

- Restores the **Magisk 28.1 sepolicy / LD_PRELOAD** injection path, which works
  on Huawei's static `init`.
- Prioritizes **ramdisk partitions** when detecting the flash target, so the
  picker always lists a ramdisk-bearing partition.
- Hardens **vbmeta / AVB / dm-verity / SELinux** patching so a patched image
  still boots (required vbmeta and sepolicy patches are always applied).
- Ships a **platform-signed** APK and drops the manager certificate check, so it
  can be installed as a system app on Huawei firmware.
- Keeps only `arm64-v8a` / `armeabi-v7a` native libraries and aggressively
  shrinks resources for a small install footprint.

## Features

- **MagiskSU**: Provide root access for applications
- **Magisk Modules**: Modify read-only partitions by installing modules
- **MagiskBoot**: The most complete tool for unpacking and repacking Android boot images
- **Zygisk**: Run code in every Android application's processes (third-party
  Zygisk implementations are correctly detected)
- **Whitelist Mode**: Automatically adds all non-system apps to DenyList; only
  explicitly granted apps can access root. Bidirectional sync with Zygisk Next.
- **Module Repository**: Built-in browsing of the [KernelSU module repository](https://modules.kernelsu.org)
- **WebUI**: Supports module web interfaces with Monet color integration
- **Customization**: 6 theme modes, Monet color picking, dual home layouts
  (Classic / Weavsk), blur effects, floating bottom bar, page scaling, multi-icon support

## Downloads

Grab the latest signed APK from
[GitHub Releases](https://github.com/jiexinb/WeaveMask-For-Huawei/releases).

## Notes before flashing

See [NOTES.md](NOTES.md) for device-specific caveats; for the full change history
see [CHANGELOG.md](CHANGELOG.md). In short:

1. Back up your original boot / ramdisk image before patching.
2. On A/B devices, flash the patched image to **both** slots or disable AVB verification.
3. If the device fails to boot, restore the backup image via fastboot or a custom recovery.

## Bug Reports

Please report issues at
[GitHub Issues](https://github.com/jiexinb/WeaveMask-For-Huawei/issues).

- Installation issues: upload the boot image and the full install log.
- Boot problems: upload boot logcat or dmesg.
- App crashes: record and upload the logcat at the time of the crash.

## Building

```bash
./build.py -vr all
```

Signing keys and ABI / version are configured in `config.prop`.

## Acknowledgements

- [Magisk](https://github.com/topjohnwu/Magisk)
- [Miuix](https://github.com/compose-miuix-ui/miuix)
- [KernelSU](https://github.com/tiann/KernelSU)
- [InstallerX-Revived](https://github.com/wxxsfxyzm/InstallerX-Revived)
- [Seyud/WeaveMask](https://github.com/Seyud/WeaveMask) — upstream project this fork is based on

## License

    WeaveMask, including all git submodules are free software:
    you can redistribute it and/or modify it under the terms of the
    GNU General Public License as published by the Free Software Foundation,
    either version 3 of the License, or (at your option) any later version.

    This program is distributed in the hope that it will be useful,
    but WITHOUT ANY WARRANTY; without even the implied warranty of
    MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
    GNU General Public License for more details.

    You should have received a copy of the GNU General Public License
    along with this program.  If not, see <http://www.gnu.org/licenses/>.
