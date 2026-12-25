#!/system/bin/sh
# CoverSplit System Widget & Apps Grid Watchdog
# Prevents & auto-heals:
#   1. AppWidgetServiceImpl provider wipes (e.g. KSU late-load soft-reboot during Direct Boot
#      wiping Weather, Battery, Clock, Calendar, Crypto, and Apps Grid providers).
#   2. Cover Screen Apps Grid (CoverAppFolderWidgetProvider) disappearance from SubLauncher.

MODDIR="${0%/*}"
PKG="com.yungbae.coversplit"
CLS="com.yungbae.coversplit.CoverAppFolderWidgetProvider"
TARGET="$PKG/$CLS"
URI="content://com.samsung.android.app.aodservice.provider.subscreen/widget"
LOG="$MODDIR/apps_grid_guard.log"
PIDFILE="/dev/.apps_grid_guard.pid"
SKIPFILE="/dev/.widget_guard_skip"
SYSUI_COOLDOWN_FILE="/dev/.widget_guard_sysui_ts"
GUARD_KEY="coversplit_apps_grid_guard_enabled"

log_msg() {
  TS=$(date '+%Y-%m-%d %H:%M:%S' 2>/dev/null || echo "now")
  echo "[$TS] $1" >> "$LOG" 2>/dev/null
  if [ -f "$LOG" ]; then
    LINES=$(wc -l < "$LOG" 2>/dev/null || echo 0)
    if [ "$LINES" -gt 180 ]; then
      tail -n 120 "$LOG" > "$LOG.tmp" 2>/dev/null && mv -f "$LOG.tmp" "$LOG" 2>/dev/null
    fi
  fi
}

is_guard_enabled() {
  VAL=$(settings get secure "$GUARD_KEY" 2>/dev/null)
  [ "$VAL" != "0" ]
}

# Re-register every installed APPWIDGET_UPDATE package currently missing from AppWidgetServiceImpl.
# Sets global HEALED_PKGS (count) and HEALED_CRITICAL (1 if weather/battery/apps-grid/bulk healed).
heal_missing_providers() {
  HEALED_PKGS=0
  HEALED_CRITICAL=0
  TMP_DUMP="/dev/.wg_dump_$$"
  TMP_REG="/dev/.wg_reg_$$"
  TMP_ALL="/dev/.wg_all_$$"

  dumpsys appwidget > "$TMP_DUMP" 2>/dev/null || { rm -f "$TMP_DUMP"; return 0; }
  sed -n 's/.*cmp:ComponentInfo{\([^/]*\)\/.*/\1/p' "$TMP_DUMP" | sort -u > "$TMP_REG"
  pm query-receivers --components -a android.appwidget.action.APPWIDGET_UPDATE 2>/dev/null | sort -u > "$TMP_ALL"

  SEEN=""
  TOUCHED_PKGS=""
  while IFS= read -r comp; do
    [ -z "$comp" ] && continue
    pkg="${comp%%/*}"
    case " $SEEN " in *" $pkg "*) continue ;; esac
    if ! grep -qx "$pkg" "$TMP_REG" 2>/dev/null; then
      # Skip packages already known to have non-widget receivers (no appwidget.provider meta-data)
      if [ -f "$SKIPFILE" ] && grep -qx "$pkg" "$SKIPFILE" 2>/dev/null; then
        continue
      fi
      SEEN="$SEEN $pkg"
      pm disable "$comp" >/dev/null 2>&1 || true
      pm enable "$comp" >/dev/null 2>&1 || true
      HEALED_PKGS=$((HEALED_PKGS + 1))
      TOUCHED_PKGS="$TOUCHED_PKGS $pkg"
      case "$pkg" in
        com.sec.android.daemonapp|com.android.settings.intelligence|com.sec.android.app.clockpackage|com.samsung.android.calendar|com.yungbae.coversplit)
          HEALED_CRITICAL=1
          ;;
      esac
    fi
  done < "$TMP_ALL"

  # Also verify CoverAppFolderWidgetProvider specifically (in case package had other providers only)
  if grep -q "$PKG" "$TMP_ALL" 2>/dev/null && ! grep -q "$TARGET" "$TMP_DUMP" 2>/dev/null; then
    pm disable "$TARGET" >/dev/null 2>&1 || true
    pm enable "$TARGET" >/dev/null 2>&1 || true
    HEALED_PKGS=$((HEALED_PKGS + 1))
    HEALED_CRITICAL=1
  fi

  if [ "$HEALED_PKGS" -gt 0 ]; then
    sleep 1
    # Verify which touched packages actually registered; remember any broken 3rd-party manifests
    dumpsys appwidget 2>/dev/null | sed -n 's/.*cmp:ComponentInfo{\([^/]*\)\/.*/\1/p' | sort -u > "$TMP_REG"
    for tp in $TOUCHED_PKGS; do
      if ! grep -qx "$tp" "$TMP_REG" 2>/dev/null; then
        echo "$tp" >> "$SKIPFILE"
      fi
    done
    AFTER_CNT=$(dumpsys appwidget 2>/dev/null | grep -c 'provider ProviderId' || echo 0)
    log_msg "[HEAL] Restored $HEALED_PKGS missing widget package(s) -> $AFTER_CNT total providers in AppWidgetServiceImpl"
    [ "$HEALED_PKGS" -ge 3 ] && HEALED_CRITICAL=1
  fi

  rm -f "$TMP_DUMP" "$TMP_REG" "$TMP_ALL"
}

maybe_reload_systemui_after_bulk_heal() {
  NOW=$(date +%s 2>/dev/null || echo 0)
  LAST=0
  [ -f "$SYSUI_COOLDOWN_FILE" ] && LAST=$(cat "$SYSUI_COOLDOWN_FILE" 2>/dev/null || echo 0)
  DIFF=$((NOW - LAST))
  if [ "$DIFF" -lt 180 ] && [ "$DIFF" -ge 0 ]; then
    log_msg "[INFO] Skipping SystemUI reload (cooldown ${DIFF}s < 180s)"
    return 0
  fi
  echo "$NOW" > "$SYSUI_COOLDOWN_FILE"
  sleep 2
  PID=$(pidof com.android.systemui 2>/dev/null || true)
  if [ -n "$PID" ]; then
    log_msg "[HEAL] Reloading SystemUI (pid=$PID) so Cover Home re-binds Weather/Battery/Home widgets"
    kill "$PID" 2>/dev/null || true
    sleep 8
  fi
}

ensure_cover_apps_grid() {
  VERBOSE="${1:-0}"
  [ -n "$(pm path "$PKG" 2>/dev/null)" ] || return 0

  Q=$(content query --uri "$URI" 2>/dev/null || true)
  case "$Q" in
    *"$TARGET"*)
      if [ "$VERBOSE" = "1" ]; then
        log_msg "[OK] Apps Grid active on Cover Screen"
      fi
      ;;
    *)
      log_msg "[HEAL] Apps Grid missing from Cover Screen; re-adding $TARGET"
      settings put system large_cover_screen_apps 1 >/dev/null 2>&1 || true
      content update --uri "$URI" --bind "enable:s:$TARGET" >/dev/null 2>&1 || true
      sleep 1
      content update --uri "$URI" --bind "enable:s:$TARGET" >/dev/null 2>&1 || true
      sleep 1
      Q2=$(content query --uri "$URI" 2>/dev/null || true)
      case "$Q2" in
        *"$TARGET"*)
          log_msg "[OK] Apps Grid restored to Cover Screen"
          ;;
        *)
          log_msg "[WARN] Apps Grid not yet confirmed in SubScreenProvider (will retry)"
          ;;
      esac
      ;;
  esac
}

check_and_heal() {
  FORCE_FULL="${1:-0}"
  VERBOSE="${2:-0}"
  ALLOW_SYSUI_RELOAD="${3:-1}"

  [ "$(getprop sys.user.0.ce_available)" = "true" ] || return 0
  is_guard_enabled || return 0

  # Fast check: inspect dumpsys appwidget (~30ms, zero app wakeups)
  NEED_PROVIDER_HEAL=0
  if [ "$FORCE_FULL" = "1" ]; then
    NEED_PROVIDER_HEAL=1
  else
    DUMP_CHECK=$(dumpsys appwidget 2>/dev/null)
    REG_CNT=$(printf '%s\n' "$DUMP_CHECK" | grep -c 'provider ProviderId' || echo 0)
    if [ "$REG_CNT" -lt 100 ]; then
      NEED_PROVIDER_HEAL=1
    else
      case "$DUMP_CHECK" in
        *"$TARGET"*);;
        *) NEED_PROVIDER_HEAL=1 ;;
      esac
      case "$DUMP_CHECK" in
        *"com.sec.android.daemonapp"*) ;;
        *) NEED_PROVIDER_HEAL=1 ;;
      esac
      case "$DUMP_CHECK" in
        *"com.android.settings.intelligence"*) ;;
        *) NEED_PROVIDER_HEAL=1 ;;
      esac
    fi
  fi

  HEALED_PKGS=0
  HEALED_CRITICAL=0
  if [ "$NEED_PROVIDER_HEAL" = "1" ]; then
    heal_missing_providers
  fi

  # If critical home widgets (Weather/Battery/Clock/bulk) were just restored after a wipe,
  # reload SystemUI once (with 180s cooldown) so Cover Home drops stale unbound IDs & re-binds.
  if [ "$HEALED_CRITICAL" = "1" ] && [ "$ALLOW_SYSUI_RELOAD" = "1" ]; then
    if [ "$HEALED_PKGS" -ge 3 ] || ! dumpsys appwidget 2>/dev/null | grep -q "cmp:ComponentInfo{com.sec.android.daemonapp/"; then
      maybe_reload_systemui_after_bulk_heal
    elif dumpsys appwidget 2>/dev/null | sed -n '/^Widgets:/,/^Hosts:/p' | grep -q "hostId:2345" \
      && ! dumpsys appwidget 2>/dev/null | sed -n '/^Widgets:/,/^Hosts:/p' | grep -q "provider=ProviderId"; then
      maybe_reload_systemui_after_bulk_heal
    fi
  fi

  if [ "$FORCE_FULL" = "1" ] || [ "$HEALED_PKGS" -gt 0 ]; then
    ensure_cover_apps_grid "$VERBOSE"
  fi
}

case "${1:-once}" in
  --once|once)
    check_and_heal 1 1 1
    Q=$(content query --uri "$URI" 2>/dev/null || true)
    PROV_CNT=$(dumpsys appwidget 2>/dev/null | grep -c 'provider ProviderId' || echo 0)
    echo "TOTAL_PROVIDERS=$PROV_CNT"
    echo "WEATHER_OK=$(dumpsys appwidget 2>/dev/null | grep -q 'com.sec.android.daemonapp' && echo 1 || echo 0)"
    echo "BATTERY_OK=$(dumpsys appwidget 2>/dev/null | grep -q 'com.android.settings.intelligence' && echo 1 || echo 0)"
    echo "APPWIDGET_OK=$(dumpsys appwidget 2>/dev/null | grep -q "$TARGET" && echo 1 || echo 0)"
    case "$Q" in
      *"$TARGET"*) echo "COVERSCREEN_OK=1" ;;
      *) echo "COVERSCREEN_OK=0" ;;
    esac
    ;;
  --daemon|daemon)
    # Replace any older daemon instance cleanly if restarted with --replace, else exit if running
    if [ -f "$PIDFILE" ]; then
      OLD_PID=$(cat "$PIDFILE" 2>/dev/null)
      if [ -n "$OLD_PID" ] && kill -0 "$OLD_PID" 2>/dev/null; then
        if tr '\0' ' ' < "/proc/$OLD_PID/cmdline" 2>/dev/null | grep -q "ensure_apps_grid"; then
          if [ "${2:-}" = "--replace" ]; then
            kill "$OLD_PID" 2>/dev/null || true
            sleep 1
          else
            exit 0
          fi
        fi
      fi
    fi
    echo $$ > "$PIDFILE"
    rm -f "$SKIPFILE"

    until [ "$(getprop sys.user.0.ce_available)" = "true" ]; do
      sleep 3
    done

    log_msg "[START] System Widget & Apps Grid watchdog started (pid=$$)"
    sleep 5
    check_and_heal 1 1 1
    sleep 20
    check_and_heal 1 0 1

    LAST_SYSUI=$(pidof com.android.systemui 2>/dev/null || true)
    LAST_APK=$(pm path "$PKG" 2>/dev/null || true)
    TICK=0

    while true; do
      sleep 30
      TICK=$((TICK + 1))

      CUR_SYSUI=$(pidof com.android.systemui 2>/dev/null || true)
      CUR_APK=$(pm path "$PKG" 2>/dev/null || true)
      FORCE=0

      if [ -n "$CUR_SYSUI" ] && [ "$CUR_SYSUI" != "$LAST_SYSUI" ]; then
        log_msg "[EVENT] SystemUI PID changed ($LAST_SYSUI -> $CUR_SYSUI); verifying widgets"
        LAST_SYSUI="$CUR_SYSUI"
        sleep 6
        FORCE=1
      fi

      if [ -n "$CUR_APK" ] && [ "$CUR_APK" != "$LAST_APK" ]; then
        log_msg "[EVENT] CoverSplit APK path changed; verifying widgets"
        LAST_APK="$CUR_APK"
        sleep 3
        FORCE=1
      fi

      # Periodic full audit every 10 minutes (20 x 30s)
      if [ "$TICK" -ge 20 ]; then
        TICK=0
        FORCE=1
      fi

      check_and_heal "$FORCE" 0 1
    done
    ;;
esac
