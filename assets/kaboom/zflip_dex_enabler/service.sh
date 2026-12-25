#!/system/bin/sh
MODDIR="${0%/*}"
SRC="$MODDIR/system/etc/floating_feature.xml"
DST="/system/etc/floating_feature.xml"

# Wait for boot completion BEFORE launching input-grabbing daemons so Android's InputReader
# and DeviceStateManagerService always receive the initial hardware SW_LID=1 (CLOSED) state!
until [ "$(getprop sys.boot_completed)" = "1" ]; do
  sleep 2
done

# Clear stale swap-active flag from any unclean reboot so touch_port never grabs Cover touch at BFU
settings put secure d0d1swap_active 0 2>/dev/null || true

# 0. Flippery Anti-Blackout Hinge Disabler + Native Cover->D0 Touch Port + Volume Flip Daemon
if [ -f "$MODDIR/hinge_lock" ]; then
  chmod 755 "$MODDIR/hinge_lock" 2>/dev/null
  nohup "$MODDIR/hinge_lock" >/dev/null 2>&1 &
fi
if [ -f "$MODDIR/touch_port" ]; then
  chmod 755 "$MODDIR/touch_port" 2>/dev/null
  nohup "$MODDIR/touch_port" >/dev/null 2>&1 &
fi
if [ -f "$MODDIR/vol_flip" ]; then
  chmod 755 "$MODDIR/vol_flip" 2>/dev/null
  nohup "$MODDIR/vol_flip" >/dev/null 2>&1 &
fi

# 1. Ensure valid floating_feature.xml overlay is mounted once (needed for KSU late-load)
if [ -s "$SRC" ] \
  && head -c 256 "$SRC" 2>/dev/null | grep -q "SecFloatingFeatureSet" \
  && tail -c 256 "$SRC" 2>/dev/null | grep -q "</SecFloatingFeatureSet>"; then
  if ! mount | grep -q " on $DST "; then
    chmod 644 "$SRC" 2>/dev/null
    chcon u:object_r:system_file:s0 "$SRC" 2>/dev/null
    mount --bind "$SRC" "$DST"
  fi
fi

# 2. Apply ONLY native Samsung DeX settings (NEVER enable global AOSP freeform/external-desktop,
#    which breaks Display 1 Cover Screen & Recents by making them freeform windows!)
settings put global force_desktop_mode_on_external_displays 0
settings put global enable_freeform_support 0
settings delete global override_desktop_mode_features 2>/dev/null || true
settings put system dex_mode_enabled 1
settings put system autorun_dex_mode 1
if [ "$(settings get global flippery_hinge_disabled 2>/dev/null)" != "0" ]; then
  settings put global flippery_hinge_disabled 1
fi
if [ "$(settings get global flippery_vol_flip 2>/dev/null)" != "0" ]; then
  settings put global flippery_vol_flip 1
fi

# 3. Post-unlock one-shot Vector activation (for fresh KABOOM installs after first reboot)
#    CRITICAL: Wait until User 0 is UNLOCKED (sys.user.0.ce_available=true) before touching
#    SystemUI or Vector so AppWidgetServiceImpl never prunes non-direct-boot providers.
(
  until [ "$(getprop sys.user.0.ce_available)" = "true" ]; do
    sleep 3
  done
  sleep 6

  # Auto-enable CoverSplit in Vector LSPosed on fresh target phone first boot
  if [ -f "$MODDIR/.pending_vector_enable" ]; then
    CLI=""
    for c in /data/adb/lspd/cli /data/adb/modules/zygisk_vector/cli; do
      [ -x "$c" ] && { CLI="$c"; break; }
    done
    if [ -n "$CLI" ]; then
      for try in 1 2 3 4 5; do
        if "$CLI" status >/dev/null 2>&1; then
          "$CLI" modules enable com.yungbae.coversplit >/dev/null 2>&1 || true
          "$CLI" scope set com.yungbae.coversplit \
            system/0 com.android.systemui/0 com.sec.android.app.launcher/0 com.android.settings/0 com.samsung.android.smartmirroring/0 >/dev/null 2>&1 || true
          rm -f "$MODDIR/.pending_vector_enable"
          sync
          PID=$(pidof com.android.systemui)
          [ -n "$PID" ] && kill $PID
          break
        fi
        sleep 3
      done
    fi
  fi

  # Start persistent Apps Grid auto-check & auto-restore watchdog (runs after unlock)
  if [ -x "$MODDIR/ensure_apps_grid.sh" ]; then
    sh "$MODDIR/ensure_apps_grid.sh" --daemon >/dev/null 2>&1 &
  fi

  # Start SwapD0D1 persistent state & auto-check self-heal watchdog
  if [ -x "$MODDIR/ensure_d0d1swap.sh" ]; then
    sh "$MODDIR/ensure_d0d1swap.sh" --daemon >/dev/null 2>&1 &
  fi

  # One-shot guard for KSU late-load NeoZygisk/Vector race condition or stale CoverSplit APK path
  sleep 4
  [ -f /dev/.vector_boot_fix_done ] && exit 0
  if grep -q "No Vector module reached system_server" /data/adb/lspd/log/verbose_*.log 2>/dev/null; then
    if ! grep -q "Loaded into system_server" /data/adb/lspd/log/modules_*.log 2>/dev/null; then
      touch /dev/.vector_boot_fix_done
      killall vectord 2>/dev/null || true
      sleep 1
      sh /data/adb/modules/zygisk_vector/service.sh
      kill -USR2 "$(cat /dev/.d0d1swap_hinge_lock.pid 2>/dev/null)" 2>/dev/null || true
      sleep 1
      setprop ctl.restart zygote
      exit 0
    fi
  fi
  if grep -qE "Failed to open APK '.*com\.yungbae\.coversplit" /data/adb/lspd/log/verbose_*.log 2>/dev/null; then
    if ! grep -q "CoverSplit: Loaded into system_server" /data/adb/lspd/log/modules_*.log 2>/dev/null; then
      touch /dev/.vector_boot_fix_done
      kill -USR2 "$(cat /dev/.d0d1swap_hinge_lock.pid 2>/dev/null)" 2>/dev/null || true
      sync
      sleep 1
      setprop ctl.restart zygote
    fi
  fi
) &
