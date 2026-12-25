#!/system/bin/sh
# SwapD0D1 Persistent State & Auto-Check Self-Heal Watchdog
# Ensures:
#   1. com.yungbae.d0d1swap stays enabled in Vector LSPosed (scope: com.android.systemui/0)
#      and loaded into SystemUI across reboots.
#   2. Persisted user choice (Settings.Secure d0d1swap_persisted_mode) is remembered across
#      lock/unlock, SystemUI restarts, and full reboots, and auto-healed if anything drifts.

MODDIR="${0%/*}"
PKG="com.yungbae.d0d1swap"
LOG="$MODDIR/d0d1swap_guard.log"
PIDFILE="/dev/.d0d1swap_guard.pid"
KEY_PERSISTED="d0d1swap_persisted_mode"
KEY_ACTIVE="d0d1swap_active"
SYSUI_RETRY_DONE="/dev/.d0d1swap_sysui_kick"

log_msg() {
  TS=$(date '+%Y-%m-%d %H:%M:%S' 2>/dev/null || echo "now")
  echo "[$TS] $1" >> "$LOG" 2>/dev/null
  if [ -f "$LOG" ]; then
    LINES=$(wc -l < "$LOG" 2>/dev/null || echo 0)
    if [ "$LINES" -gt 120 ]; then
      tail -n 80 "$LOG" > "$LOG.tmp" 2>/dev/null && mv -f "$LOG.tmp" "$LOG" 2>/dev/null
    fi
  fi
}

find_cli() {
  for c in /data/adb/lspd/cli /data/adb/modules/zygisk_vector/cli; do
    if [ -x "$c" ]; then
      echo "$c"
      return 0
    fi
  done
  return 1
}

ensure_vector_module_enabled() {
  CLI=$(find_cli) || return 0
  if ! "$CLI" status >/dev/null 2>&1; then
    return 0
  fi
  MOD_LINE=$("$CLI" modules ls 2>/dev/null | grep "$PKG")
  case "$MOD_LINE" in
    *enabled*) ;;
    *)
      "$CLI" modules enable "$PKG" >/dev/null 2>&1 || true
      "$CLI" scope set "$PKG" com.android.systemui/0 com.sec.android.app.launcher/0 >/dev/null 2>&1 || true
      sync
      log_msg "[HEAL] Re-enabled $PKG in Vector LSPosed (scope: systemui + launcher)"
      ;;
  esac
  SCOPE_OUT=$("$CLI" scope ls "$PKG" 2>/dev/null)
  if ! echo "$SCOPE_OUT" | grep -q "com.android.systemui" || ! echo "$SCOPE_OUT" | grep -q "com.sec.android.app.launcher" || echo "$SCOPE_OUT" | grep -q "com.samsung.android.honeyboard"; then
    "$CLI" scope set "$PKG" com.android.systemui/0 com.sec.android.app.launcher/0 >/dev/null 2>&1 || true
    sync
    log_msg "[HEAL] Restored Vector scope (systemui + launcher) for $PKG"
  fi
}

ensure_loaded_in_sysui() {
  LATEST=$(ls -t /data/adb/lspd/log/modules_*.log 2>/dev/null | head -n 1)
  [ -z "$LATEST" ] && return 0
  SYSUI_PID=$(pidof com.android.systemui 2>/dev/null | awk '{print $1}')
  [ -z "$SYSUI_PID" ] && return 0
  if ! grep -q " $SYSUI_PID: .*SwapD0D1: Loaded" "$LATEST" 2>/dev/null; then
    if [ ! -f "$SYSUI_RETRY_DONE" ]; then
      touch "$SYSUI_RETRY_DONE"
      log_msg "[HEAL] SwapD0D1 not loaded in SystemUI pid=$SYSUI_PID -> restarting SystemUI once"
      kill "$SYSUI_PID" 2>/dev/null || true
      sleep 6
    fi
  fi
}

is_awake_and_unlocked() {
  PWR=$(dumpsys power 2>/dev/null | grep -m1 "mWakefulness=")
  case "$PWR" in
    *Awake*) ;;
    *) return 1 ;;
  esac
  KG=$(dumpsys window policy 2>/dev/null | grep -m1 -E "showing=|isStatusBarKeyguard|mInputRestricted")
  case "$KG" in
    *"showing=true"*|*"mInputRestricted=true"*) return 1 ;;
  esac
  return 0
}

ensure_hinge_lock_daemon() {
  BIN="$MODDIR/hinge_lock"
  [ -f "$BIN" ] || return 0
  [ -x "$BIN" ] || chmod 755 "$BIN" 2>/dev/null
  HPID=$(cat /dev/.d0d1swap_hinge_lock.pid 2>/dev/null || true)
  if [ -z "$HPID" ] || ! kill -0 "$HPID" 2>/dev/null; then
    nohup "$BIN" >/dev/null 2>&1 &
    sleep 0.2
    HPID=$(cat /dev/.d0d1swap_hinge_lock.pid 2>/dev/null || true)
    log_msg "[HEAL] Started Flippery systemwide hinge_lock daemon (pid=${HPID:-?})"
  fi
  if [ -n "$HPID" ] && kill -0 "$HPID" 2>/dev/null; then
    HINGE_OFF=$(settings get global flippery_hinge_disabled 2>/dev/null)
    CUR_L=$(cat /dev/.flippery_hinge_disabled 2>/dev/null || cat /dev/.d0d1swap_hinge_locked 2>/dev/null || echo 0)
    CUR_STATE=$(cmd device_state print-state 2>/dev/null || echo "")
    if [ "$HINGE_OFF" = "0" ]; then
      [ "$CUR_L" = "1" ] && kill -USR2 "$HPID" 2>/dev/null || true
    else
      if [ -z "$HINGE_OFF" ] || [ "$HINGE_OFF" = "null" ]; then
        settings put global flippery_hinge_disabled 1 >/dev/null 2>&1 || true
      fi
      # Anti-blackout guard: NEVER ask hinge_lock to grab while DeviceState is 2/3 (HALF_OPENED/OPENED)
      if [ "$CUR_STATE" = "0" ] || [ "$CUR_STATE" = "4" ]; then
        [ "$CUR_L" != "1" ] && kill -USR1 "$HPID" 2>/dev/null || true
      elif [ "$CUR_STATE" = "2" ] || [ "$CUR_STATE" = "3" ]; then
        log_msg "[GUARD] DeviceState=$CUR_STATE while hinge disabled; keeping ungrabbed for Cover recovery"
      fi
    fi
  fi
}

ensure_touch_port_daemon() {
  BIN="$MODDIR/touch_port"
  [ -f "$BIN" ] || return 0
  [ -x "$BIN" ] || chmod 755 "$BIN" 2>/dev/null
  TPID=$(cat /dev/.d0d1swap_touch_port.pid 2>/dev/null || true)
  if [ -z "$TPID" ] || ! kill -0 "$TPID" 2>/dev/null; then
    nohup "$BIN" >/dev/null 2>&1 &
    sleep 0.2
    TPID=$(cat /dev/.d0d1swap_touch_port.pid 2>/dev/null || true)
    log_msg "[HEAL] Started native kernel touch_port daemon (pid=${TPID:-?})"
  fi
  if [ -n "$TPID" ] && kill -0 "$TPID" 2>/dev/null; then
    ACT=$(settings get secure "$KEY_ACTIVE" 2>/dev/null)
    TLK=$(settings get global coversplit_touch_locked 2>/dev/null)
    CUR_T=$(cat /dev/.d0d1swap_touch_port_active 2>/dev/null || echo 0)
    if [ "$ACT" = "1" ] && [ "$TLK" != "1" ] && is_awake_and_unlocked; then
      [ "$CUR_T" != "1" ] && kill -USR1 "$TPID" 2>/dev/null || true
    else
      [ "$CUR_T" = "1" ] && kill -USR2 "$TPID" 2>/dev/null || true
    fi
  fi
}

ensure_vol_flip_daemon() {
  BIN="$MODDIR/vol_flip"
  [ -f "$BIN" ] || return 0
  [ -x "$BIN" ] || chmod 755 "$BIN" 2>/dev/null
  VPID=$(cat /dev/.flippery_vol_flip.pid 2>/dev/null || true)
  if [ -z "$VPID" ] || ! kill -0 "$VPID" 2>/dev/null; then
    nohup "$BIN" >/dev/null 2>&1 &
    sleep 0.2
    VPID=$(cat /dev/.flippery_vol_flip.pid 2>/dev/null || true)
    log_msg "[HEAL] Started Flippery vol_flip daemon (pid=${VPID:-?})"
  fi
  if [ -n "$VPID" ] && kill -0 "$VPID" 2>/dev/null; then
    VON=$(settings get global flippery_vol_flip 2>/dev/null)
    if [ "$VON" = "0" ]; then
      grep -q "enabled=1" /dev/.flippery_vol_flip_state 2>/dev/null && kill -USR2 "$VPID" 2>/dev/null || true
    else
      if [ -z "$VON" ] || [ "$VON" = "null" ]; then
        settings put global flippery_vol_flip 1 >/dev/null 2>&1 || true
      fi
      grep -q "enabled=0" /dev/.flippery_vol_flip_state 2>/dev/null && kill -USR1 "$VPID" 2>/dev/null || true
    fi
  fi
}

check_and_heal_once() {
  ensure_vector_module_enabled
  ensure_loaded_in_sysui
  ensure_hinge_lock_daemon
  ensure_touch_port_daemon
  ensure_vol_flip_daemon

  PERSISTED=$(settings get secure "$KEY_PERSISTED" 2>/dev/null)
  ACTIVE=$(settings get secure "$KEY_ACTIVE" 2>/dev/null)

  if [ "$PERSISTED" = "1" ]; then
    if is_awake_and_unlocked; then
      if [ "$ACTIVE" != "1" ]; then
        log_msg "[HEAL] persisted=1 but active=${ACTIVE:-0} while awake/unlocked -> triggering ACTION_ENSURE"
        am broadcast -a com.yungbae.d0d1swap.ACTION_ENSURE >/dev/null 2>&1 || true
      elif [ "$(settings get global coversplit_d1_as_d0 2>/dev/null)" != "0" ]; then
        settings put global coversplit_d1_as_d0 0 >/dev/null 2>&1 || true
        log_msg "[HEAL] Forced coversplit_d1_as_d0=0 while D0 mode active"
      fi
    fi
  elif [ "$PERSISTED" = "0" ] || [ "$PERSISTED" = "null" ] || [ -z "$PERSISTED" ]; then
    if [ "$ACTIVE" = "1" ]; then
      log_msg "[HEAL] persisted=0 but active=1 -> sending ACTION_RESET"
      am broadcast -a com.yungbae.d0d1swap.ACTION_RESET >/dev/null 2>&1 || true
    elif [ "$(settings get global coversplit_d1_as_d0 2>/dev/null)" = "0" ]; then
      SAVED=$(settings get secure d0d1swap_saved_d1_as_d0 2>/dev/null)
      if [ "$SAVED" != "0" ]; then
        settings put global coversplit_d1_as_d0 1 >/dev/null 2>&1 || true
        log_msg "[HEAL] Restored coversplit_d1_as_d0=1 after D0 mode inactive"
      fi
    fi
  fi
}

case "${1:-daemon}" in
  --once|once)
    check_and_heal_once
    ;;
  --daemon|daemon)
    if [ -f "$PIDFILE" ]; then
      OLD_PID=$(cat "$PIDFILE" 2>/dev/null)
      if [ -n "$OLD_PID" ] && kill -0 "$OLD_PID" 2>/dev/null; then
        if tr '\0' ' ' < "/proc/$OLD_PID/cmdline" 2>/dev/null | grep -q "ensure_d0d1swap"; then
          if [ "${2:-}" = "--replace" ]; then
            kill -9 "$OLD_PID" 2>/dev/null || true
            sleep 1
          else
            exit 0
          fi
        fi
      fi
    fi
    echo $$ > "$PIDFILE"

    until [ "$(getprop sys.boot_completed)" = "1" ]; do
      sleep 2
    done
    until [ "$(getprop sys.user.0.ce_available)" = "true" ]; do
      sleep 2
    done

    log_msg "[START] SwapD0D1 auto-check watchdog started (pid=$$)"
    sleep 3
    check_and_heal_once

    while true; do
      sleep 20
      check_and_heal_once
    done
    ;;
esac
