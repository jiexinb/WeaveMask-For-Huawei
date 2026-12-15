#!/system/bin/sh
#######################################################################################
# Magisk Boot Image Patcher
#######################################################################################
#
# Usage: boot_patch.sh <bootimage>
#
# The following environment variables can configure the installation:
# KEEPVERITY, KEEPFORCEENCRYPT, PATCHVBMETAFLAG, RECOVERYMODE, LEGACYSAR, PATCHSELINUX,
# SELINUX_MODE, VBMETA_ARCH, VBMETA_HASH, VBMETA_VERSION
#
# This script should be placed in a directory with the following files:
#
# File name          Type      Description
#
# boot_patch.sh      script    A script to patch boot image for Magisk.
#                  (this file) The script will use files in its same
#                              directory to complete the patching process.
# util_functions.sh  script    A script which hosts all functions required
#                              for this script to work properly.
# magiskinit         binary    The binary to replace /init.
# magisk             binary    The magisk binary.
# magiskboot         binary    A tool to manipulate boot images.
# init-ld            binary    The library that will be LD_PRELOAD of /init
#
#######################################################################################

############
# Functions
############

# Pure bash dirname implementation
getdir() {
  case "$1" in
    */*)
      dir=${1%/*}
      if [ -z $dir ]; then
        echo "/"
      else
        echo $dir
      fi
    ;;
    *) echo "." ;;
  esac
}

#################
# Initialization
#################

if [ -z $SOURCEDMODE ]; then
  # Switch to the location of the script file
  cd "$(getdir "${BASH_SOURCE:-$0}")"
  # Load utility functions
  . ./util_functions.sh
fi

BOOTIMAGE="$1"
[ -e "$BOOTIMAGE" ] || abort "$BOOTIMAGE does not exist!"

# Dump image for MTD/NAND character device boot partitions
if [ -c "$BOOTIMAGE" ]; then
  nanddump -f boot.img "$BOOTIMAGE"
  BOOTNAND="$BOOTIMAGE"
  BOOTIMAGE=boot.img
fi

# Flags
[ -z $KEEPVERITY ] && KEEPVERITY=false
[ -z $KEEPFORCEENCRYPT ] && KEEPFORCEENCRYPT=false
[ -z $PATCHVBMETAFLAG ] && PATCHVBMETAFLAG=false
[ -z $RECOVERYMODE ] && RECOVERYMODE=false
[ -z $LEGACYSAR ] && LEGACYSAR=false
[ -z $PATCHSELINUX ] && PATCHSELINUX=true
# SELinux mode: 0 = enforcing (强制), 1 = permissive (宽容)
[ -z $SELINUX_MODE ] && SELINUX_MODE=0
# vbmeta patch details (recorded in config + full patch log)
[ -z $VBMETA_ARCH ] && VBMETA_ARCH=auto
[ -z $VBMETA_HASH ] && VBMETA_HASH=sha256
[ -z $VBMETA_VERSION ] && VBMETA_VERSION=v2
export KEEPVERITY
export KEEPFORCEENCRYPT
export PATCHVBMETAFLAG
export PATCHSELINUX
export SELINUX_MODE
export VBMETA_ARCH
export VBMETA_HASH
export VBMETA_VERSION

chmod -R 755 .

# Record the original image byte size so we can force the repacked image back
# to exactly this size. Keeping the patched image byte-for-byte the same size as
# the stock one is required on Huawei / AVB devices: flash_image refuses an
# image larger than the partition, and some bootloaders reject a short image.
ORIG_SIZE=$(wc -c < "$BOOTIMAGE" 2>/dev/null | tr -d ' ')

#########
# Unpack
#########

VENDORBOOT=false

ui_print "- Unpacking boot image"
./magiskboot unpack "$BOOTIMAGE"

case $? in
  0 ) ;;
  3 )
    ui_print "- Vendor boot image detected"
    VENDORBOOT=true
    ;;
  * )
    abort "! Unable to unpack boot image"
    ;;
esac

#################
# Ramdisk Checks
#################

unset RAMDISK
for path in ramdisk.cpio vendor_ramdisk/init_boot.cpio vendor_ramdisk/ramdisk.cpio; do
  if [ -e $path ]; then
    RAMDISK=$path
    break
  fi
done

ui_print "- Checking ramdisk status"
if [ -n "$RAMDISK" ]; then
  ./magiskboot cpio $RAMDISK test
  STATUS=$?
  SKIP_BACKUP=""
else
  # No ramdisk found, create one from scratch
  RAMDISK=ramdisk.cpio
  # Could be stock A only legacy SAR, or some Android 13 GKIs
  STATUS=0
  SKIP_BACKUP="#"
fi

case $STATUS in
  0 )
    # Stock boot
    ui_print "- Stock boot image detected"
    SHA1=$(./magiskboot sha1 "$BOOTIMAGE" 2>/dev/null)
    cat $BOOTIMAGE > stock_boot.img
    cp -af $RAMDISK ramdisk.cpio.orig 2>/dev/null
    ;;
  1 )
    # Magisk patched
    ui_print "- Magisk patched boot image detected"
    ./magiskboot cpio $RAMDISK \
    "extract .backup/.magisk config.orig" \
    "restore"
    cp -af $RAMDISK ramdisk.cpio.orig
    rm -f stock_boot.img
    ;;
  2 )
    # Unsupported
    ui_print "! Boot image patched by unsupported programs"
    abort "! Please restore back to stock boot image"
    ;;
esac

if [ -f config.orig ]; then
  # Read existing configs
  chmod 0644 config.orig
  SHA1=$(grep_prop SHA1 config.orig)
  if ! $BOOTMODE; then
    # Do not inherit config if not in recovery
    PREINITDEVICE=$(grep_prop PREINITDEVICE config.orig)
  fi
  rm config.orig
fi

##################
# Ramdisk Patches
##################

# Full patch summary: show exactly how the image will be patched and which
# values were selected, so the terminal log is complete and self-explanatory.
ui_print "- Patch options:"
ui_print "    KEEPVERITY=$KEEPVERITY KEEPFORCEENCRYPT=$KEEPFORCEENCRYPT RECOVERYMODE=$RECOVERYMODE"
ui_print "    PATCHVBMETAFLAG=$PATCHVBMETAFLAG VBMETA_ARCH=$VBMETA_ARCH VBMETA_HASH=$VBMETA_HASH VBMETA_VERSION=$VBMETA_VERSION"
ui_print "    PATCHSELINUX=$PATCHSELINUX SELINUX_MODE=$SELINUX_MODE"

ui_print "- Patching ramdisk"

$BOOTMODE && [ -z "$PREINITDEVICE" ] && PREINITDEVICE=$(./magisk --preinit-device)

# Compress to save precious ramdisk space
./magiskboot compress=xz magisk magisk.xz
./magiskboot compress=xz init-ld init-ld.xz

echo "KEEPVERITY=$KEEPVERITY" > config
echo "KEEPFORCEENCRYPT=$KEEPFORCEENCRYPT" >> config
echo "RECOVERYMODE=$RECOVERYMODE" >> config
echo "VENDORBOOT=$VENDORBOOT" >> config
echo "PATCHSELINUX=$PATCHSELINUX" >> config
echo "SELINUX_MODE=$SELINUX_MODE" >> config
echo "VBMETA_ARCH=$VBMETA_ARCH" >> config
echo "VBMETA_HASH=$VBMETA_HASH" >> config
echo "VBMETA_VERSION=$VBMETA_VERSION" >> config
# Ensure vbmeta flag is read back truthfully so the UI reflects the real state.
echo "PATCHVBMETAFLAG=$PATCHVBMETAFLAG" >> config
if [ -n "$PREINITDEVICE" ]; then
  ui_print "- Pre-init storage partition: $PREINITDEVICE"
  echo "PREINITDEVICE=$PREINITDEVICE" >> config
fi
[ -n "$SHA1" ] && echo "SHA1=$SHA1" >> config

./magiskboot cpio $RAMDISK \
"add 0750 init magiskinit" \
"mkdir 0750 overlay.d" \
"mkdir 0750 overlay.d/sbin" \
"add 0644 overlay.d/sbin/magisk.xz magisk.xz" \
"add 0644 overlay.d/sbin/init-ld.xz init-ld.xz" \
"patch" \
"$SKIP_BACKUP backup ramdisk.cpio.orig" \
"mkdir 000 .backup" \
"add 000 .backup/.magisk config" \
|| abort "! Unable to patch ramdisk"

rm -f ramdisk.cpio.orig config *.xz

#################
# Binary Patches
#################

for dt in dtb kernel_dtb extra; do
  if [ -f $dt ]; then
    if ! ./magiskboot dtb $dt test; then
      ui_print "! Boot image $dt was patched by old (unsupported) Magisk"
      abort "! Please try again with *unpatched* boot image"
    fi
    if ./magiskboot dtb $dt patch; then
      ui_print "- Patch fstab in boot image $dt"
    fi
  fi
done

if [ -f kernel ]; then
  PATCHEDKERNEL=false
  # Remove Samsung RKP
  ./magiskboot hexpatch kernel \
  49010054011440B93FA00F71E9000054010840B93FA00F7189000054001840B91FA00F7188010054 \
  A1020054011440B93FA00F7140020054010840B93FA00F71E0010054001840B91FA00F7181010054 \
  && PATCHEDKERNEL=true

  # Remove Samsung defex
  # Before: [mov w2, #-221]   (-__NR_execve)
  # After:  [mov w2, #-32768]
  ./magiskboot hexpatch kernel 821B8012 E2FF8F12 && PATCHEDKERNEL=true

  # Disable Samsung PROCA
  # proca_config -> proca_magisk
  ./magiskboot hexpatch kernel \
  70726F63615F636F6E66696700 \
  70726F63615F6D616769736B00 \
  && PATCHEDKERNEL=true

  # Force kernel to load rootfs for legacy SAR devices
  # skip_initramfs -> want_initramfs
  $LEGACYSAR && ./magiskboot hexpatch kernel \
  736B69705F696E697472616D667300 \
  77616E745F696E697472616D667300 \
  && PATCHEDKERNEL=true

  # If the kernel doesn't need to be patched at all,
  # keep raw kernel to avoid bootloops on some weird devices
  $PATCHEDKERNEL || rm -f kernel
fi

#################
# Repack & Flash
#################

ui_print "- Repacking boot image"
./magiskboot repack "$BOOTIMAGE" || abort "! Unable to repack boot image"

# Keep the patched image byte-for-byte the original size ("大小原封不动").
# magiskboot repack already zero-pads a smaller image up to boot.map.size();
# this is a hard, device-independent guarantee on top of that:
#   - smaller -> append zeros up to ORIG_SIZE so the flashed image is complete
#   - larger  -> warn only; truncating here could cut off dtb/signature/bootconfig
#                tail data and bootloop. Real payloads (kernel/ramdisk/dtb) live
#                within header-declared sizes, so an over-size image is rare and
#                is left intact rather than risking a broken flash.
if [ -n "$ORIG_SIZE" ] && [ -f new-boot.img ]; then
  NEW_SIZE=$(wc -c < new-boot.img 2>/dev/null | tr -d ' ')
  if [ -n "$NEW_SIZE" ] && [ "$NEW_SIZE" -lt "$ORIG_SIZE" ]; then
    dd if=/dev/zero bs=1 count=$((ORIG_SIZE - NEW_SIZE)) >> new-boot.img 2>/dev/null
  elif [ -n "$NEW_SIZE" ] && [ "$NEW_SIZE" -gt "$ORIG_SIZE" ]; then
    ui_print "! Patched image ($NEW_SIZE B) exceeds stock ($ORIG_SIZE B): left intact to avoid bootloop"
  fi
  FINAL_SIZE=$(wc -c < new-boot.img 2>/dev/null | tr -d ' ')
  ui_print "- Patched image size: $FINAL_SIZE bytes (stock $ORIG_SIZE bytes)"
fi

# Restore the original boot partition path
[ -e "$BOOTNAND" ] && BOOTIMAGE="$BOOTNAND"

# Reset any error code
true
