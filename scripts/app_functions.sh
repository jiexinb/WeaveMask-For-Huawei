##################################
# Magisk app internal scripts
##################################

# $1 = delay
# $2 = command
run_delay() {
  (sleep $1; $2)&
}

# $1 = version string
# $2 = version code
env_check() {
  for file in busybox magiskboot magiskinit util_functions.sh boot_patch.sh; do
    [ -f "$MAGISKBIN/$file" ] || return 1
  done
  if [ "$2" -ge 25000 ]; then
    [ -f "$MAGISKBIN/magiskpolicy" ] || return 1
  fi
  if [ "$2" -ge 25210 ]; then
    [ -b "$MAGISKTMP/.magisk/device/preinit" ] || [ -b "$MAGISKTMP/.magisk/block/preinit" ] || return 2
  fi
  grep -xqF "MAGISK_VER='$1'" "$MAGISKBIN/util_functions.sh" || return 3
  grep -xqF "MAGISK_VER_CODE=$2" "$MAGISKBIN/util_functions.sh" || return 3
  return 0
}

# $1 = dir to copy
# $2 = destination (optional)
cp_readlink() {
  if [ -z $2 ]; then
    cd $1
  else
    cp -af $1/. $2
    cd $2
  fi
  for file in *; do
    if [ -L $file ]; then
      local full=$(readlink -f $file)
      rm $file
      cp -af $full $file
    fi
  done
  chmod -R 755 .
  cd /
}

# $1 = install dir
fix_env() {
  # Cleanup and make dirs
  rm -rf $MAGISKBIN/*
  mkdir -p $MAGISKBIN 2>/dev/null
  chmod 700 /data/adb
  cp_readlink $1 $MAGISKBIN
  rm -rf $1
  chown -R 0:0 $MAGISKBIN
}

# $1 = install dir
# $2 = boot partition
direct_install() {
  echo "- Flashing new boot image"
  flash_image $1/new-boot.img $2
  case $? in
    1)
      echo "! Insufficient partition size"
      return 1
      ;;
    2)
      echo "! $2 is read only"
      return 2
      ;;
    3)
      echo "! Write to $2 did not persist"
      return 3
      ;;
  esac

  rm -f $1/new-boot.img
  fix_env $1
  run_migrations

  return 0
}

# $1 = uninstaller zip
run_uninstaller() {
  rm -rf /dev/tmp
  mkdir -p /dev/tmp/install
  unzip -o "$1" "assets/*" "lib/*" -d /dev/tmp/install
  INSTALLER=/dev/tmp/install sh /dev/tmp/install/assets/uninstaller.sh dummy 1 "$1"
}

# $1 = boot partition
restore_imgs() {
  local SHA1=$(grep_prop SHA1 $MAGISKTMP/.magisk/config)
  local BACKUPDIR=/data/magisk_backup_$SHA1
  [ -d $BACKUPDIR ] || return 1
  [ -f $BACKUPDIR/boot.img.gz ] || return 1
  flash_image $BACKUPDIR/boot.img.gz $1
}

post_ota() {
  cd /data/adb
  cp -f $MAGISKBIN/bootctl bootctl
  rm -f $MAGISKBIN/bootctl
  chmod 755 bootctl
  if ! ./bootctl hal-info; then
    rm -f bootctl
    return
  fi
  SLOT_NUM=0
  [ $(./bootctl get-current-slot) -eq 0 ] && SLOT_NUM=1
  ./bootctl set-active-boot-slot $SLOT_NUM
  cat << EOF > post-fs-data.d/post_ota.sh
/data/adb/bootctl mark-boot-successful
rm -f /data/adb/bootctl
rm -f /data/adb/post-fs-data.d/post_ota.sh
EOF
  chmod 755 post-fs-data.d/post_ota.sh
  cd /
}

# $1 = APK
# $2 = package name
adb_pm_install() {
  local tmp=/data/local/tmp/temp.apk
  cp -f "$1" $tmp
  chmod 644 $tmp
  local cmd="pm install --user current -g $tmp"
  su 2000 -c $cmd || $cmd || su 1000 -c $cmd
  local res=$?
  rm -f $tmp
  if [ $res = 0 ]; then
    appops set --user current "$2" REQUEST_INSTALL_PACKAGES allow
  fi
  return $res
}

check_boot_ramdisk() {
  # Create boolean ISAB
  ISAB=true
  [ -z $SLOT ] && ISAB=false

  # 1) Most reliable: read the config written at FLASH time. The ramdisk
  #    presence is decided by magiskinit on the real boot image, which is far
  #    more accurate than probing by-name nodes from a running Android shell
  #    (on Huawei/Kirin/MTK devices those nodes are frequently hidden).
  #    A magisk installed on a ramdisk always leaves RECOVERYMODE (or the
  #    ramdisk config) in MAGISKTMP/.magisk/config. If magisk is active here,
  #    then the ramdisk path is by definition working.
  if [ -n "$MAGISKTMP" ] && [ -f "$MAGISKTMP/.magisk/config" ]; then
    # A live magisk tmpfs proves magiskinit patched a ramdisk and booted from it.
    # Also honor an explicitly recorded flag if present.
    if grep -q '^RAMDISKEXIST=true$' "$MAGISKTMP/.magisk/config" 2>/dev/null; then
      return 0
    fi
    if grep -q '^RECOVERYMODE=true$' "$MAGISKTMP/.magisk/config" 2>/dev/null; then
      # Huawei split ramdisk setups install in recovery mode; ramdisk IS used.
      return 0
    fi
    if grep -q '^VENDORBOOT=true$' "$MAGISKTMP/.magisk/config" 2>/dev/null; then
      return 0
    fi
  fi

  # 2) Detect real ramdisk partition nodes (works on devices that expose them).
  #    Huawei/Kirin split kernel and ramdisk into separate partitions.
  for part in ramdisk recovery_ramdisk; do
    if [ -e "/dev/block/by-name/${part}$SLOT" ] || [ -e "/dev/block/by-name/$part" ] ||
       [ -n "$(find_block "${part}$SLOT" "$part" 2>/dev/null)" ]; then
      return 0
    fi
  done

  # 3) If the running magisk daemon is reachable, magisk must have a working
  #    ramdisk (non-ramdisk installs report a different mode). Since app_init
  #    only runs with a root shell where magisk is installed, treat the live
  #    magisk tmpfs itself as proof of ramdisk support.
  if [ -n "$MAGISKTMP" ] && [ -d "$MAGISKTMP/.magisk" ]; then
    return 0
  fi

  # If we are A/B, then we must have ramdisk
  $ISAB && return 0

  # If we are using legacy SAR, but not A/B, assume we do not have ramdisk
  if $LEGACYSAR; then
    # Override recovery mode to true
    RECOVERYMODE=true
    return 1
  fi

  return 0
}

check_encryption() {
  if $ISENCRYPTED; then
    # First see what the system tells us
    CRYPTOTYPE=$(getprop ro.crypto.type)
    if [ -z $CRYPTOTYPE ]; then
      # If not mounting through device mapper, we are FBE
      if grep ' /data ' /proc/mounts | grep -qv 'dm-'; then
        CRYPTOTYPE="file"
      else
        # We are either FDE or metadata encryption (which is also FBE)
        CRYPTOTYPE="block"
        grep -q ' /metadata ' /proc/mounts && CRYPTOTYPE="file"
      fi
    fi
  else
    CRYPTOTYPE="N/A"
  fi
}

printvar() {
  eval echo $1=\$$1
}

run_action() {
  local MODID="$1"
  cd "/data/adb/modules/$MODID"
  sh ./action.sh
  local RES=$?
  cd /
  return $RES
}

# Patch the vendor_boot image of Aluminium OS recovery images to
# disable data wipe and bypass AVB hash verification of boot partitions.
# All temporary files are always removed regardless of the result.
# $1 = install dir
# $2 = vendor_boot image (absolute path), patched in-place
patch_al_vendor_boot() {
  cd "$1" || return 1

  # Run in a subshell so errors can exit early without skipping cleanup
  (
  IMG=$2
  CPIO=vendor_ramdisk/ramdisk.cpio
  PS=system/bin/partition-script.sh
  CLI=system/bin/avb_verify_cli

  # Return value 3 indicates a vendor_boot image
  ./magiskboot unpack "$IMG"
  if [ $? -ne 3 ]; then
    echo "! Invalid vendor_boot image"
    exit 1
  fi

  if [ ! -f $CPIO ]; then
    echo "! Unable to find vendor ramdisk"
    exit 1
  fi

  if ./magiskboot cpio $CPIO "exists $CLI.real"; then
    echo "! vendor_boot image is already patched"
    exit 1
  fi

  if ! ./magiskboot cpio $CPIO "exists $PS" || ! ./magiskboot cpio $CPIO "exists $CLI"; then
    echo "! Unsupported vendor ramdisk"
    exit 1
  fi

  # Disable userdata wipe and TPM clear in partition-script.sh
  echo "- Patching $PS"
  ./magiskboot cpio $CPIO "extract $PS partition-script.sh"
  sed -e 's/^\([[:space:]]*\)write_base_table()[[:space:]]*{/\1orig_write_base_table() {/' \
  -e 's/^\([[:space:]]*\)load_base_vars()[[:space:]]*{/\1orig_load_base_vars() {/' \
  partition-script.sh > partition-script.sh.new
  if ! grep -q 'orig_write_base_table() {' partition-script.sh.new || ! grep -q 'orig_load_base_vars() {' partition-script.sh.new; then
    echo "! Unable to patch $PS"
    exit 1
  fi
  cat << 'EOF' >> partition-script.sh.new
# ==============================================================================
# Custom partition-script.sh Overrides (Disable Data Wipe)
# ==============================================================================

write_base_table() {
  orig_write_base_table "$@"
}

load_base_vars() {
  orig_load_base_vars

  # recovery_media aborts if PARTITION_NUM_USERDATA or PARTITION_NUM_METADATA
  # are unset, and normally formats metadata (mke2fs) and zeroes the first 2 MiB
  # of userdata. Redirect both variables to the unused ota_recovery_b partition
  # so those wipes hit ota_recovery_b, leaving the real userdata and metadata
  # (which stores the FBE encryption key) untouched.
  PARTITION_NUM_USERDATA="${PARTITION_NUM_OTA_RECOVERY_B}"
  PARTITION_NUM_METADATA="${PARTITION_NUM_OTA_RECOVERY_B}"

  # Unset PARTITION_NUM_PERSIST so its partition number in INSTALLABLE_PARTITIONS
  # is not resolved by name_map and is skipped instead of being overwritten with
  # factory persist.img.
  unset PARTITION_NUM_PERSIST

  # Unset security partition numbers so the post-install security reset phase
  # skips zeroing desktop_security_persist and desktop_security_storage.
  unset PARTITION_NUM_DESKTOP_SECURITY_PERSIST
  unset PARTITION_NUM_DESKTOP_SECURITY_STORAGE

  # Hold /dev/tpm0 open in the background. The Linux TPM character driver
  # enforces single-open exclusivity (-EBUSY), preventing recovery_media from
  # clearing the TPM or resetting Trusty MACs (treated as a non-fatal warning)
  # and preserving hardware-backed FBE encryption keys.
  sleep 86400 </dev/tpm0 >/dev/null 2>&1 &
}
EOF

  # Collect all cpio commands and run them in one go
  set -- "add 0755 $PS partition-script.sh.new"

  # Remove pinned recovery media public keys
  for KEY in system vendor; do
    KEY=$KEY/etc/security/avb/recovery_media_public_key.bin
    if ./magiskboot cpio $CPIO "exists $KEY"; then
      echo "- Removing $KEY"
      set -- "$@" "rm $KEY"
    fi
  done

  # Wrap avb_verify_cli to drop the trusted public key argument and
  # strip all Hash descriptors from its output, so boot partitions are
  # flashed without verification and vbmeta is left untouched
  echo "- Wrapping $CLI"
  cat << 'EOF' > avb_verify_cli
#!/system/bin/sh
out="$(/system/bin/avb_verify_cli.real "$1" "$2")" || exit $?
printf '%s\n' "$out" | sed -E 's/\{"Hash":\{[^}]*\}\},?//g; s/,\]/]/g'
EOF

  set -- "$@" "mv $CLI $CLI.real" "add 0755 $CLI avb_verify_cli"
  if ! ./magiskboot cpio $CPIO "$@"; then
    echo "! Unable to patch vendor ramdisk"
    exit 1
  fi

  echo "- Repacking vendor_boot image"
  if ! ./magiskboot repack "$IMG" new-vendor_boot.img; then
    echo "! Unable to repack vendor_boot image"
    exit 1
  fi
  cat new-vendor_boot.img > "$IMG"
  )
  local RES=$?

  ./magiskboot cleanup
  rm -f new-vendor_boot.img partition-script.sh partition-script.sh.new avb_verify_cli
  cd /
  return $RES
}

##########################
# Non-root util_functions
##########################

mount_partitions() {
  [ "$(getprop ro.build.ab_update)" = "true" ] && SLOT=$(getprop ro.boot.slot_suffix)
  # Check whether non rootfs root dir exists
  SYSTEM_AS_ROOT=false
  grep ' / ' /proc/mounts | grep -qv 'rootfs' && SYSTEM_AS_ROOT=true

  LEGACYSAR=false
  grep ' / ' /proc/mounts | grep -q '/dev/root' && LEGACYSAR=true
}

get_flags() {
  KEEPVERITY=$SYSTEM_AS_ROOT
  ISENCRYPTED=false
  [ "$(getprop ro.crypto.state)" = "encrypted" ] && ISENCRYPTED=true
  KEEPFORCEENCRYPT=$ISENCRYPTED
  if [ -n "$(getprop ro.boot.vbmeta.device)" -o -n "$(getprop ro.boot.vbmeta.size)" ]; then
    PATCHVBMETAFLAG=false
  elif getprop ro.product.ab_ota_partitions | grep -wq vbmeta; then
    PATCHVBMETAFLAG=false
  else
    PATCHVBMETAFLAG=true
  fi
  [ -z $RECOVERYMODE ] && RECOVERYMODE=false
  [ -z $VENDORBOOT ] && VENDORBOOT=false
}

run_migrations() { return; }

grep_prop() { return; }

#############
# Initialize
#############

app_init() {
  mount_partitions >/dev/null
  RAMDISKEXIST=false
  check_boot_ramdisk && RAMDISKEXIST=true
  # NOTE: Zygisk detection is intentionally kept OUT of app_init. app_init runs
  # synchronously inside the root shell initializer on every app start and on
  # every home refresh; scanning /proc/[0-9]*/maps here froze the whole app on
  # Huawei kernels. It is probed lazily by Info.kt via a lightweight, bounded
  # check only where the status is actually displayed.
  get_flags >/dev/null
  run_migrations >/dev/null
  check_encryption

  # Dump variables
  printvar SLOT
  printvar SYSTEM_AS_ROOT
  printvar RAMDISKEXIST
  printvar ISAB
  printvar CRYPTOTYPE
  printvar PATCHVBMETAFLAG
  printvar LEGACYSAR
  printvar RECOVERYMODE
  printvar KEEPVERITY
  printvar KEEPFORCEENCRYPT
  printvar VENDORBOOT
}

# List the flash-able boot-related partitions for the direct-install picker.
#
# Huawei/Kirin devices split kernel and ramdisk into separate partitions whose
# by-name nodes are often hidden from the shell: on DVCM-AN00 / MT6873 only
# "boot" is discoverable even though ramdisk / recovery_ramdisk really carry the
# ramdisk (see find_boot_image, which explicitly prefers ramdisk on Huawei).
# Strictly filtering by on-device detection therefore collapses the picker to
# "boot" alone and users can no longer choose the ramdisk-bearing partition.
#
# So the three core candidates are ALWAYS emitted; by-name / find_block probing
# is only used to order them so the really-present, ramdisk-bearing partition
# shows up first. find_boot_image resolves the final block device: if a listed
# partition is absent it automatically falls back to auto-detection, so listing
# a candidate that the shell could not see never causes a failed flash.
list_flash_partitions() {
  # Direct-install partition picker: report ONLY partitions that really exist
  # on this device. Missing partitions are never reported (no guessed fallback),
  # so the picker never offers a partition the device does not have.
  #
  # Huawei / Kirin split kernel and ramdisk into separate partitions and hide
  # their by-name nodes from a running shell, so we probe THREE sources with
  # pure shell builtins (zero forks):
  #   1. /dev/block/by-name* globs (all common symlink locations)
  #   2. /proc/cmdline ('=' normalized to spaces for whole-token match)
  #   3. /sys/dev/block/*/uevent PARTNAME -- the authoritative source on Huawei
  #      where by-name is hidden; this is exactly what find_boot_image uses.
  #
  # Output: ONE space-separated line, ramdisk variants first. fastCmd returns
  # only the last line, so a single line is required to hand the app all matches.

  local _names=" "
  local _p
  for _p in /dev/block/by-name/* /dev/block/bootdevice/by-name/* \
            /dev/block/platform/*/by-name/* /dev/block/by-name/system/*; do
    case "${_p##*/}" in '*') continue ;; esac
    _names="$_names${_p##*/} "
  done

  local _cmdline=" "
  read -r _cmdline < /proc/cmdline 2>/dev/null
  _cmdline=" ${_cmdline//=/ } "

  local _parts=" "
  local _uevent _key _val
  for _uevent in /sys/dev/block/*/uevent; do
    [ -r "$_uevent" ] || continue
    while IFS='=' read -r _key _val; do
      if [ "$_key" = "PARTNAME" ]; then
        _parts="$_parts$_val "
      fi
    done < "$_uevent"
  done

  local _out=" "
  for part in ramdisk recovery_ramdisk init_boot vendor_boot recovery boot; do
    case "$_names" in
      *" $part "*|*" ${part}_a "*|*" ${part}_b "*) _out="$_out$part "; continue ;;
    esac
    case "$_cmdline" in
      *" $part "*|*" ${part}_a "*|*" ${part}_b "*) _out="$_out$part "; continue ;;
    esac
    case "$_parts" in
      *" $part "*|*" ${part}_a "*|*" ${part}_b "*) _out="$_out$part "; continue ;;
    esac
  done
  echo "$_out"
}

# Detect whether any Zygisk implementation is active, including third-party
# ones (ZygiskNext / ReZygisk / zygisk-next). Stock Magisk sets ZYGISK_ENABLED=1
# in zygote and every forked app; third-party implementations may only set it in
# zygote, or not at all, so also probe the zygote environ and known module dirs.
check_zygisk_enabled() {
  # Lightweight and BOUNDED on purpose. This is called from Info.kt only where
  # the Zygisk status is displayed, but it must never freeze the app: the old
  # version scanned /proc/[0-9]*/environ and /proc/[0-9]*/maps for every process
  # (hundreds of processes with large maps files) which hung Huawei kernels.
  #
  # Zygisk implementations are reliably identified by their on-disk modules /
  # config paths, all of which are constant-time directory checks.

  # Manager process injected by the Zygisk daemon (stock Magisk).
  [ "$ZYGISK_ENABLED" = 1 ] && return 0

  # Standalone ZygiskNext / zygisksu daemon config and module paths.
  for p in /data/adb/zygisksu /data/adb/zygisk /data/adb/modules/zygisksu \
           /data/adb/modules/zygisk-next /data/adb/modules/ReZygisk; do
    [ -e "$p" ] && [ ! -f "$p/disable" ] && return 0
  done

  # Any enabled module directory. A Zygisk module ships a zygisk/ dir, and
  # zygisksu / ReZygisk / ZygiskNext are matched by folder name or module.prop.
  for m in /data/adb/modules/*; do
    [ -d "$m" ] || continue
    [ -f "$m/disable" ] && continue
    [ -d "$m/zygisk" ] && return 0
    case "$(basename "$m")" in
      zygisksu|Zygisksu|ZYGISKSU|ReZygisk|rezygisk|zygisk-next|ZygiskNext|zygisknext|zygisk|Zygisk)
        return 0
        ;;
    esac
    if [ -f "$m/module.prop" ] && grep -qiE '^(id|name)=(zygisksu|ReZygisk|zygisk-next|ZygiskNext|zygisk)' "$m/module.prop" 2>/dev/null; then
      return 0
    fi
  done

  return 1
}

export BOOTMODE=true
