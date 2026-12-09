#!/system/bin/sh
MODDIR=${0%/*}
while [ "$(getprop sys.boot_completed)" != "1" ]; do
    sleep 2
done

installed_version=$(dumpsys package dev.flyme.twowindows 2>/dev/null | sed -n 's/.*versionName=\([^ ]*\).*/\1/p' | head -n 1)
if [ "$installed_version" != "1.1.5" ]; then
    pm install -r "$MODDIR/app-debug.apk"
fi
