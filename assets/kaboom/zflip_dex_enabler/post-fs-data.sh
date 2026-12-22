#!/system/bin/sh
MODDIR="${0%/*}"
SRC="$MODDIR/system/etc/floating_feature.xml"
DST="/system/etc/floating_feature.xml"
if [ -s "$SRC" ]    && head -c 256 "$SRC" 2>/dev/null | grep -q "SecFloatingFeatureSet"    && tail -c 256 "$SRC" 2>/dev/null | grep -q "</SecFloatingFeatureSet>"; then
  if ! mount | grep -q " on $DST "; then
    chmod 644 "$SRC" 2>/dev/null
    chcon u:object_r:system_file:s0 "$SRC" 2>/dev/null
    mount --bind "$SRC" "$DST"
  fi
fi
