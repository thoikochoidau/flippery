#!/system/bin/sh
# CoverSplit KABOOM v9.0 — All-in-One 1-Click Provisioner & Settings Engine for Galaxy Z Flip 5.
#
#   sh kaboom.sh status       <asset_dir>   emit live STAT:key=val lines for UI dashboard
#   sh kaboom.sh apply        <asset_dir>   full 1-click install (Zygisk + Vector + modules + host display/UI)
#   sh kaboom.sh preset       <asset_dir>   force exact host phone display + CoverSplit UI preset
#   sh kaboom.sh restart_ui   <asset_dir>   restart SystemUI safely by exact PID
#   sh kaboom.sh revert       <asset_dir>   undo display/animation/refresh & queue Kaboom modules for removal
#   sh kaboom.sh check        <asset_dir>   dry-run validation of floating_feature.xml
#
# Output protocol read by KaboomActivity:
#   STEP:<text>   WARN:<text>   STAT:<key>=<val>   NEED_REBOOT:1   DONE:<text>
#
# Hard safety rules:
#   - NEVER run `setprop ctl.restart zygote` from here; restart SystemUI by exact PID only
#   - Always `sync` after writing /data/adb/modules (f2fs fsync_mode=nobarrier)
#   - floating_feature.xml is only installed after XML + diff validation
#   - force_desktop_mode_on_external_displays & enable_freeform_support ALWAYS stay 0

MODE="$1"
A="$2"
MODS=/data/adb/modules
FF_SYS=/system/etc/floating_feature.xml
FF_REL=system/etc/floating_feature.xml
WARNS=0
NEED_REBOOT=0

step() { echo "STEP:$*"; }
warn() { echo "WARN:$*"; WARNS=$((WARNS + 1)); }

[ "$(id -u)" = "0" ] || { echo "WARN:ROOT REQUIRED (uid=$(id -u))"; exit 2; }

valid_ff() {
  [ -s "$1" ] \
    && head -c 256 "$1" 2>/dev/null | grep -q "SecFloatingFeatureSet" \
    && tail -c 256 "$1" 2>/dev/null | grep -q "</SecFloatingFeatureSet>"
}

put_file() { # <src> <dst> <mode>
  if [ -f "$2" ] && cmp -s "$1" "$2"; then
    chmod "$3" "$2"
    return 0
  fi
  cp -f "$1" "$2.kaboom.tmp" || return 1
  chmod "$3" "$2.kaboom.tmp"
  chown 0:0 "$2.kaboom.tmp"
  sync
  mv -f "$2.kaboom.tmp" "$2" || return 1
  sync
}

ff_set_key() { # <file> <key> <value>
  if grep -q "<$2>" "$1"; then
    sed -i "s|<$2>[^<]*</$2>|<$2>$3</$2>|" "$1"
  else
    sed -i "s|</SecFloatingFeatureSet>|    <$2>$3</$2>\n</SecFloatingFeatureSet>|" "$1"
  fi
}

gen_ff() { # <out>
  valid_ff "$FF_SYS" || { warn "SYSTEM floating_feature.xml INVALID - DEX MODULE SKIPPED"; return 1; }
  cp -f "$FF_SYS" "$1" || return 1
  ff_set_key "$1" SEC_FLOATING_FEATURE_COMMON_SUPPORT_DESKTOP_WINDOWING TRUE
  ff_set_key "$1" SEC_FLOATING_FEATURE_COMMON_SUPPORT_KNOX_DESKTOP TRUE
  ff_set_key "$1" SEC_FLOATING_FEATURE_COMMON_CONFIG_DEX_MODE "dual,wireless"
  valid_ff "$1" || { warn "PATCHED floating_feature.xml INVALID - DEX MODULE SKIPPED"; return 1; }
  grep -q "<SEC_FLOATING_FEATURE_COMMON_SUPPORT_DESKTOP_WINDOWING>TRUE<" "$1" \
    && grep -q "<SEC_FLOATING_FEATURE_COMMON_SUPPORT_KNOX_DESKTOP>TRUE<" "$1" \
    && grep -q "<SEC_FLOATING_FEATURE_COMMON_CONFIG_DEX_MODE>dual,wireless<" "$1" \
    || { warn "PATCHED floating_feature.xml MISSING KEYS - DEX MODULE SKIPPED"; return 1; }
  n=$(diff "$FF_SYS" "$1" | grep -c '^[<>]')
  [ "$n" -le 6 ] || { warn "PATCH CHANGED $n LINES - DEX MODULE SKIPPED"; return 1; }
  return 0
}

install_module() { # <id>
  d="$MODS/$1"
  existed=0
  [ -d "$d" ] && [ ! -f "$d/disable" ] && [ ! -f "$d/remove" ] && existed=1
  mkdir -p "$d" || return 1
  for f in "$A/$1"/*; do
    [ -f "$f" ] || continue
    n=${f##*/}
    mode=644
    case "$n" in *.sh|hinge_lock|touch_port|vol_flip) mode=755 ;; esac
    put_file "$f" "$d/$n" "$mode" || { warn "WRITE FAILED: $1/$n"; return 1; }
  done
  rm -f "$d/remove" "$d/disable"
  sync
  [ "$existed" = "0" ] && NEED_REBOOT=1
  return 0
}

find_vector_cli() {
  for c in /data/adb/lspd/cli /data/adb/modules/zygisk_vector/cli; do
    [ -x "$c" ] && { echo "$c"; return 0; }
  done
  return 1
}

has_zygisk() {
  [ -d "$MODS/zygisksu" ] && [ ! -f "$MODS/zygisksu/disable" ] && return 0
  [ -d "$MODS/rezygisk" ] && [ ! -f "$MODS/rezygisk/disable" ] && return 0
  [ -d "$MODS/zygisk_next" ] && [ ! -f "$MODS/zygisk_next/disable" ] && return 0
  # Magisk built-in zygisk check
  if command -v magisk >/dev/null 2>&1; then
    z=$(magisk --sqlite "SELECT value FROM settings WHERE key='zygisk';" 2>/dev/null)
    case "$z" in *1*) return 0 ;; esac
  fi
  return 1
}

has_xposed_framework() {
  [ -d "$MODS/zygisk_vector" ] && [ ! -f "$MODS/zygisk_vector/disable" ] && return 0
  [ -d "$MODS/zygisk_lsposed" ] && [ ! -f "$MODS/zygisk_lsposed/disable" ] && return 0
  return 1
}

restart_sysui() {
  PID=$(pidof com.android.systemui)
  [ -n "$PID" ] && kill $PID
}

live_prop() { # <name> <value>
  for rp in resetprop /data/adb/ksu/bin/resetprop /data/adb/magisk/resetprop; do
    if command -v "$rp" >/dev/null 2>&1 || [ -x "$rp" ]; then
      "$rp" "$1" "$2" >/dev/null 2>&1 && return 0
    fi
  done
  setprop "$1" "$2" 2>/dev/null
}

put_sec_if_unset() { # <key> <val>
  cur=$(settings get secure "$1" 2>/dev/null)
  if [ -z "$cur" ] || [ "$cur" = "null" ]; then
    settings put secure "$1" "$2"
  fi
}

apply_host_display_and_system() {
  step "APPLYING HOST DISPLAYS (D1 1040x1000@320, D0 320DPI)..."
  wm size 1040x1000 -d 1
  wm density 320 -d 1
  wm density 320 -d 0
  settings put system font_scale 0.8

  step "APPLYING 120HZ + 0.4X ANIMATIONS + COVER UX..."
  settings put system min_refresh_rate 120.0
  settings put system peak_refresh_rate 120.0
  settings put secure refresh_rate_mode 2
  settings put secure navigation_mode 2
  settings put global window_animation_scale 0.4
  settings put global transition_animation_scale 0.4
  settings put global animator_duration_scale 0.4
  settings put system screen_off_timeout 600000
  settings put system cover_screen_timeout 30
  settings put system large_cover_screen_apps 1
  settings put system fold_phone_to_end 1
  settings put system now_bar_aod_enabled 1
  settings put system aodlock_support_lunar 1

  step "APPLYING MULTI-WINDOW + SAFE DEX FLAGS..."
  settings put global force_resizable_activities 1
  settings put global development_force_resizable_activities 1
  settings put global enable_non_resizable_multi_window 1
  settings put global coversplit_d1_as_d0 1
  settings put global coversplit_cutout_rect 1
  settings put global screen_zoom_on_external_desktop_display 160
  settings put system dex_mode_enabled 1
  settings put system autorun_dex_mode 1
  # NEVER enable AOSP freeform/external desktop (breaks Display 1 + Recents)
  settings put global force_desktop_mode_on_external_displays 0
  settings put global enable_freeform_support 0
  settings delete global override_desktop_mode_features >/dev/null 2>&1
  settings delete secure coversplit_folder_as_home >/dev/null 2>&1
}

apply_host_ui_preset() { # $1 = force (0=unset only, 1=overwrite with host preset)
  FORCE="$1"
  set_kv() {
    if [ "$FORCE" = "1" ]; then
      settings put secure "$1" "$2"
    else
      put_sec_if_unset "$1" "$2"
    fi
  }
  step "APPLYING COVERSPLIT HOST UI PRESET..."
  # Home & AOD (host phone calibrated)
  set_kv coversplit_widget_edit_lock 1
  set_kv coversplit_home_scale_pct 100
  set_kv coversplit_home_offset_x_dp 0
  set_kv coversplit_home_offset_y_dp 0
  set_kv coversplit_lock_show 1
  set_kv coversplit_lock_offset_y_dp 0
  set_kv coversplit_aod_scale_pct 101
  set_kv coversplit_aod_offset_x_dp 0
  set_kv coversplit_aod_offset_y_dp 21
  set_kv coversplit_aod_opacity_pct 100
  set_kv coversplit_aod_color_idx 0
  set_kv coversplit_aod_time_scale_pct 150
  set_kv coversplit_aod_time_offset_x_dp -1
  set_kv coversplit_aod_time_offset_y_dp 0
  set_kv coversplit_aod_widgets_show 0
  set_kv coversplit_aod_widgets_scale_pct 95
  set_kv coversplit_aod_top_show 1
  set_kv coversplit_aod_top_scale_pct 100
  set_kv coversplit_aod_top_offset_y_dp 0

  # Control Center (host phone calibrated)
  set_kv coversplit_cc_top_dp 64
  set_kv coversplit_cc_bright_gap_dp 14
  set_kv coversplit_cc_cols 4
  set_kv coversplit_cc_rows 2
  set_kv coversplit_cc_tile_dp 60
  set_kv coversplit_cc_show_bright 1
  set_kv coversplit_cc_show_media 1
  set_kv coversplit_cc_swipe_split 1
  set_kv coversplit_cc_split_pct 50
  set_kv coversplit_cc_tile_shape 0
  set_kv coversplit_cc_active_color 0
  set_kv coversplit_cc_inactive_style 0
  set_kv coversplit_cc_icon_scale_pct 44
  set_kv coversplit_cc_vgap_dp 14
  set_kv coversplit_cc_hgap_dp 0
  set_kv coversplit_cc_rim_width 1
  set_kv coversplit_cc_bg_style 1
  set_kv coversplit_cc_bg_color 0
  set_kv coversplit_cc_bg_alpha 100
  set_kv coversplit_cc_bg_blur 130

  # Cover App Grid & Genie Dock (host phone calibrated)
  set_kv coversplit_folder_view_mode 0
  set_kv coversplit_folder_cols 4
  set_kv coversplit_folder_icon_dp 96
  set_kv coversplit_folder_list_icon_dp 42
  set_kv coversplit_folder_rowgap_dp 15
  set_kv coversplit_folder_def_tab 0
  set_kv coversplit_folder_pin_favs 1
  set_kv coversplit_folder_surface 0
  set_kv coversplit_folder_frame 2
  set_kv coversplit_folder_radius_pct 10
  set_kv coversplit_folder_icon_alpha 100
  set_kv coversplit_folder_mono 0
  set_kv coversplit_folder_labels 1
  set_kv coversplit_folder_label_sp 11
  set_kv coversplit_folder_label_style 0
  set_kv coversplit_folder_label_lines 1
  set_kv coversplit_folder_details 1
  set_kv coversplit_folder_border 0
  set_kv coversplit_folder_dock_side 0
  set_kv coversplit_folder_dock_scale 185
  set_kv coversplit_folder_dock_sp 13

  # Mirror inner QS tiles to cover if user hasn't customized tiles yet
  edited=$(settings get secure coversplit_cc_user_tiles 2>/dev/null)
  if [ "$edited" != "1" ]; then
    main_tiles=$(settings get secure sysui_qs_tiles 2>/dev/null)
    if [ -n "$main_tiles" ] && [ "$main_tiles" != "null" ]; then
      settings put secure sysui_sub_qs_tiles "$main_tiles"
    fi
  fi
}

setup_default_cover_widget() {
  settings put system large_cover_screen_apps 1 >/dev/null 2>&1 || true
  done_flag=$(settings get secure coversplit_auto_widget_done 2>/dev/null)
  [ "$done_flag" = "1" ] && return 0
  step "AUTO-SETTING APPS GRID AS COVER SCREEN WIDGET..."
  # Do NOT call content query before content update (SubScreenProvider.query terminates its facade!)
  content update --uri content://com.samsung.android.app.aodservice.provider.subscreen/widget \
    --bind enable:s:com.yungbae.coversplit/com.yungbae.coversplit.CoverAppFolderWidgetProvider >/dev/null 2>&1 || true
}

do_status() {
  echo "STAT:root=1"
  has_zygisk && echo "STAT:zygisk=1" || echo "STAT:zygisk=0"
  has_xposed_framework && echo "STAT:vector=1" || echo "STAT:vector=0"
  CLI=$(find_vector_cli)
  if [ -n "$CLI" ] && "$CLI" status >/dev/null 2>&1; then
    echo "STAT:vector_live=1"
    if "$CLI" modules ls 2>/dev/null | grep -q "com.yungbae.coversplit.*enabled"; then
      echo "STAT:module_enabled=1"
    else
      echo "STAT:module_enabled=0"
    fi
  else
    echo "STAT:vector_live=0"
    echo "STAT:module_enabled=0"
  fi
  [ -d "$MODS/no_cover_decor" ] && [ ! -f "$MODS/no_cover_decor/disable" ] \
    && echo "STAT:no_cover_decor=1" || echo "STAT:no_cover_decor=0"
  [ -d "$MODS/zflip_dex_enabler" ] && [ ! -f "$MODS/zflip_dex_enabler/disable" ] \
    && echo "STAT:dex_module=1" || echo "STAT:dex_module=0"
  d1_sz=$(wm size -d 1 2>/dev/null | grep -i override | sed 's/.*: *//')
  [ -z "$d1_sz" ] && d1_sz=$(wm size -d 1 2>/dev/null | head -n 1 | sed 's/.*: *//')
  d1_dpi=$(wm density -d 1 2>/dev/null | grep -i override | sed 's/.*: *//')
  [ -z "$d1_dpi" ] && d1_dpi=$(wm density -d 1 2>/dev/null | head -n 1 | sed 's/.*: *//')
  d0_dpi=$(wm density -d 0 2>/dev/null | grep -i override | sed 's/.*: *//')
  [ -z "$d0_dpi" ] && d0_dpi=$(wm density -d 0 2>/dev/null | head -n 1 | sed 's/.*: *//')
  echo "STAT:d1_size=$d1_sz"
  echo "STAT:d1_dpi=$d1_dpi"
  echo "STAT:d0_dpi=$d0_dpi"
  echo "STAT:font_scale=$(settings get system font_scale 2>/dev/null)"
  echo "STAT:anim_scale=$(settings get global animator_duration_scale 2>/dev/null)"
  echo "STAT:refresh_mode=$(settings get secure refresh_rate_mode 2>/dev/null)"
  echo "STAT:d1_as_d0=$(settings get global coversplit_d1_as_d0 2>/dev/null)"
  echo "STAT:cutout_rect=$(settings get global coversplit_cutout_rect 2>/dev/null)"
  echo "STAT:edit_lock=$(settings get secure coversplit_widget_edit_lock 2>/dev/null)"
  echo "STAT:dex_enabled=$(settings get system dex_mode_enabled 2>/dev/null)"
  echo "STAT:multi_win=$(settings get global force_resizable_activities 2>/dev/null)"
  cw_q=$(content query --uri content://com.samsung.android.app.aodservice.provider.subscreen/widget 2>/dev/null || true)
  case "$cw_q" in
    *CoverAppFolderWidgetProvider*) echo "STAT:cover_widget=1" ;;
    *com.powerflip.cover/com.powerflip.cover.widget.CoverWidgetProvider*) echo "STAT:cover_widget=2" ;;
    *) echo "STAT:cover_widget=0" ;;
  esac
  echo "DONE:STATUS_OK"
}

do_apply() {
  [ -n "$A" ] && [ -d "$A" ] || { warn "ASSET DIR MISSING"; exit 2; }
  [ "$(getprop sys.user.0.ce_available)" = "true" ] || { warn "PHONE LOCKED - UNLOCK FIRST"; exit 3; }
  mkdir -p "$MODS"

  # 1. Install NeoZygisk automatically if no Zygisk implementation exists on target phone
  if ! has_zygisk; then
    if [ -f "$A/zygisksu.tar" ] || [ -f "$A/zygisksu.tar.gz" ]; then
      step "INSTALLING NEOZYGISK (ZYGISK ENGINE)..."
      rm -rf "$MODS/zygisksu"
      if [ -f "$A/zygisksu.tar" ]; then
        tar -xf "$A/zygisksu.tar" -C "$MODS" || warn "FAILED EXTRACTING NEOZYGISK"
      else
        tar -xzf "$A/zygisksu.tar.gz" -C "$MODS" || warn "FAILED EXTRACTING NEOZYGISK"
      fi
      chmod 755 "$MODS/zygisksu"/*.sh "$MODS/zygisksu/bin"/* 2>/dev/null || true
      rm -f "$MODS/zygisksu/disable" "$MODS/zygisksu/remove"
      sync
      NEED_REBOOT=1
    else
      warn "ZYGISK ARCHIVE MISSING"
    fi
  else
    step "ZYGISK ALREADY INSTALLED (OK)"
  fi

  # 2. Install Vector LSPosed automatically if no Xposed framework exists on target phone
  if ! has_xposed_framework; then
    if [ -f "$A/zygisk_vector.tar" ] || [ -f "$A/zygisk_vector.tar.gz" ]; then
      step "INSTALLING VECTOR LSPOSED FRAMEWORK..."
      rm -rf "$MODS/zygisk_vector"
      if [ -f "$A/zygisk_vector.tar" ]; then
        tar -xf "$A/zygisk_vector.tar" -C "$MODS" || warn "FAILED EXTRACTING VECTOR"
      else
        tar -xzf "$A/zygisk_vector.tar.gz" -C "$MODS" || warn "FAILED EXTRACTING VECTOR"
      fi
      chmod 755 "$MODS/zygisk_vector"/*.sh "$MODS/zygisk_vector/cli" "$MODS/zygisk_vector/daemon" "$MODS/zygisk_vector/bin"/* 2>/dev/null || true
      rm -f "$MODS/zygisk_vector/disable" "$MODS/zygisk_vector/remove"
      sync
      # Also install Vector Manager app if not installed
      if ! pm path org.matrix.vector.manager >/dev/null 2>&1 && [ -f "$MODS/zygisk_vector/manager.apk" ]; then
        step "INSTALLING VECTOR MANAGER APK..."
        cp -f "$MODS/zygisk_vector/manager.apk" /data/local/tmp/vector_mgr.apk
        chmod 644 /data/local/tmp/vector_mgr.apk
        pm install -r /data/local/tmp/vector_mgr.apk >/dev/null 2>&1 || warn "VECTOR MANAGER INSTALL FAILED"
        rm -f /data/local/tmp/vector_mgr.apk
      fi
      NEED_REBOOT=1
    else
      warn "VECTOR ARCHIVE MISSING"
    fi
  else
    step "VECTOR LSPOSED ALREADY INSTALLED (OK)"
  fi

  # 3. Install no_cover_decor (removes black 748x720 hardware mask on 1040x1000)
  step "INSTALLING NO_COVER_DECOR MODULE..."
  rm -rf "$MODS/flip5_dex_enable" /data/adb/modules_update/flip5_dex_enable
  install_module no_cover_decor
  live_prop debug.disable_screen_decorations 1

  # 4. Generate, validate & install zflip_dex_enabler (Samsung DeX + first-boot Vector enabler)
  step "BUILDING VALIDATED DEX floating_feature.xml..."
  tmpff="$A/floating_feature.gen.xml"
  if gen_ff "$tmpff"; then
    step "INSTALLING ZFLIP_DEX_ENABLER MODULE..."
    if install_module zflip_dex_enabler; then
      mkdir -p "$MODS/zflip_dex_enabler/system/etc"
      put_file "$tmpff" "$MODS/zflip_dex_enabler/$FF_REL" 644 || warn "WRITE FAILED: floating_feature.xml"
      chcon u:object_r:system_file:s0 "$MODS/zflip_dex_enabler/$FF_REL" 2>/dev/null
      valid_ff "$MODS/zflip_dex_enabler/$FF_REL" || {
        warn "INSTALLED floating_feature.xml INVALID - DEX MODULE DISABLED"
        touch "$MODS/zflip_dex_enabler/disable"
      }
    fi
  fi
  rm -f "$tmpff"

  # 5. Strip unsafe freeform from cover_direct_ksu if present
  f="$MODS/cover_direct_ksu/service.sh"
  if [ -f "$f" ] && grep -q 'enable_freeform_support 1' "$f"; then
    step "PATCHING COVER_DIRECT_KSU (FREEFORM OFF)..."
    [ -f "$f.orig" ] || { cp -f "$f" "$f.orig"; sync; }
    grep -v 'enable_freeform_support 1' "$f" > "$A/cdk.tmp" && put_file "$A/cdk.tmp" "$f" 755
    rm -f "$A/cdk.tmp"
  fi

  # 6. Enable & scope CoverSplit inside Vector LSPosed (live if running, else auto on first reboot!)
  CLI=$(find_vector_cli)
  if [ -n "$CLI" ] && "$CLI" status >/dev/null 2>&1; then
    step "ENABLING COVERSPLIT + SCOPE IN VECTOR..."
    "$CLI" modules enable com.yungbae.coversplit >/dev/null 2>&1 || warn "VECTOR MODULE ENABLE FAILED"
    "$CLI" scope set com.yungbae.coversplit \
      system/0 com.android.systemui/0 com.sec.android.app.launcher/0 com.android.settings/0 com.samsung.android.smartmirroring/0 >/dev/null 2>&1 \
      || warn "VECTOR SCOPE SET FAILED"
    rm -f "$MODS/zflip_dex_enabler/.pending_vector_enable"
  else
    step "QUEUING AUTO-ACTIVATION IN VECTOR ON FIRST REBOOT..."
    mkdir -p "$MODS/zflip_dex_enabler"
    touch "$MODS/zflip_dex_enabler/.pending_vector_enable"
    NEED_REBOOT=1
  fi
  sync

  # 7. Apply Host Phone Display, Refresh Rate, Animation, Multi-Window & DeX Overrides
  apply_host_display_and_system

  # 8. Apply Host Phone CoverSplit UI Defaults (only when unset so existing tweaks stay safe)
  apply_host_ui_preset 0
  setup_default_cover_widget
  sync

  # 9. Reload SystemUI cleanly by exact PID
  step "RESTARTING SYSTEMUI..."
  restart_sysui
  sync

  if [ "$NEED_REBOOT" = "1" ]; then
    echo "NEED_REBOOT:1"
    echo "DONE:INSTALLED — REBOOT ONCE TO ACTIVATE FULL SUITE ($WARNS WARNINGS)"
  else
    echo "DONE:ALL MODS ACTIVE & APPLIED ($WARNS WARNINGS)"
  fi
}

do_preset() {
  apply_host_display_and_system
  apply_host_ui_preset 1
  sync
  step "RESTARTING SYSTEMUI..."
  restart_sysui
  sync
  echo "DONE:HOST PRESET APPLIED"
}

do_restart_ui() {
  step "RESTARTING SYSTEMUI..."
  sync
  restart_sysui
  echo "DONE:SYSTEMUI RESTARTED"
}

do_revert() {
  step "QUEUING KABOOM MODULES FOR REMOVAL..."
  for id in no_cover_decor zflip_dex_enabler; do
    if [ -d "$MODS/$id" ]; then
      touch "$MODS/$id/disable" "$MODS/$id/remove"
    fi
  done
  rm -rf "$MODS/flip5_dex_enable" /data/adb/modules_update/flip5_dex_enable
  sync
  live_prop debug.disable_screen_decorations 0

  step "RESETTING DISPLAYS 0 + 1..."
  wm size reset -d 1
  wm density reset -d 1
  wm density reset -d 0
  settings put system font_scale 1.0

  step "RESETTING ANIMATIONS + REFRESH..."
  settings put global window_animation_scale 1.0
  settings put global transition_animation_scale 1.0
  settings put global animator_duration_scale 1.0
  settings delete system min_refresh_rate >/dev/null 2>&1
  settings delete system peak_refresh_rate >/dev/null 2>&1
  settings put global coversplit_d1_as_d0 0
  settings put global coversplit_cutout_rect 0
  settings put global force_desktop_mode_on_external_displays 0
  settings put global enable_freeform_support 0

  sync
  step "RESTARTING SYSTEMUI..."
  restart_sysui
  sync
  echo "NEED_REBOOT:1"
  echo "DONE:REVERTED — REBOOT TO UNMOUNT MODULES ($WARNS WARNINGS)"
}

do_check() {
  step "CHECKING floating_feature.xml"
  out="$A/ff_check.xml"
  if gen_ff "$out"; then
    echo "OK: patched file validates ($(wc -c < "$out") bytes)"
  fi
  rm -f "$out"
  echo "DONE:CHECK FINISHED ($WARNS WARNINGS)"
}

case "$MODE" in
  status)     do_status ;;
  apply)      do_apply ;;
  preset)     do_preset ;;
  restart_ui) do_restart_ui ;;
  revert)     do_revert ;;
  check)      do_check ;;
  *) echo "usage: kaboom.sh status|apply|preset|restart_ui|revert|check <asset_dir>"; exit 1 ;;
esac
exit 0
