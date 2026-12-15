#!/sbin/sh

#################
# Initialization
#################

umask 022

# echo before loading util_functions
ui_print() { echo "$1"; }

require_new_magisk() {
  ui_print "*******************************"
  ui_print " Please install Magisk v20.4+! "
  ui_print "*******************************"
  exit 1
}

#########################
# Load util_functions.sh
#########################

OUTFD=$2
ZIPFILE=$3
# Optional 4th arg: directory holding a known-good util_functions.sh + busybox
# bundled in the installer APK. The stock module installer always loads
# /data/adb/magisk/util_functions.sh from the device, which can be stale or
# corrupted after repeated flashes (that made install_module extract only
# module.prop and drop every script / *.so). Prefer the bundled copy when given.
BUNDLED_DIR=$4

mount /data 2>/dev/null

if [ -n "$BUNDLED_DIR" ] && [ -f "$BUNDLED_DIR/util_functions.sh" ]; then
  # Refresh the on-device magisk environment with the bundled, known-good
  # copies first. MAGISKBIN is hard-coded to /data/adb/magisk inside
  # util_functions.sh, and its ensure_bb() looks for busybox there, so repair
  # that directory in place. This guarantees install_module's unzip works.
  mkdir -p /data/adb/magisk 2>/dev/null
  chmod 700 /data/adb 2>/dev/null
  cp -af "$BUNDLED_DIR/util_functions.sh" /data/adb/magisk/util_functions.sh
  [ -f "$BUNDLED_DIR/busybox" ] && cp -afL "$BUNDLED_DIR/busybox" /data/adb/magisk/busybox
  chmod 755 /data/adb/magisk/util_functions.sh /data/adb/magisk/busybox 2>/dev/null
  . /data/adb/magisk/util_functions.sh
elif [ -f /data/adb/magisk/util_functions.sh ]; then
  . /data/adb/magisk/util_functions.sh
else
  require_new_magisk
fi
[ $MAGISK_VER_CODE -lt 20400 ] && require_new_magisk

install_module
exit 0
