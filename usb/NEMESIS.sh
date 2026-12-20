#!/system/bin/sh
# Gen5W Suite Unified One-Tap Installer (executed by NEMESIS USB Handler as root).
#
# 1. Uninstalls legacy/competing standalone NEMESIS packages if installed.
# 2. Installs or updates HMG-API Core 2.0.0-alpha.8 incrementally (skipping reinstall when
#    HMGAPI/CORE_STAMP and on-unit binaries already match), driving HMG-API 2.0's full-screen
#    ProgressActivity across the entire 12-step suite installation without premature reboot prompts.
# 3. Verifies/enables the car's hook map (260507 + 260903) and pre-grants owner permissions
#    incrementally (skipping redundant JVM calls when already configured).
# 4. Installs changed signed suite mods (plus any extra drop-in HMGAPI/updates/*.zip packages,
#    skipping unchanged suite mods whose META-HMGAPI/manifest.json already matches HMGAPI/MOD_STAMPS,
#    while preserving settings across author-key migrations), seeds hmgapi-openlink into
#    overrides.allow_cellular, and runs one atomic `hmgapid engine apply`.
# 5. Syncs mod APKs and NEMESIS Manager package listings, then marks ProgressActivity done so
#    the owner can tap "Restart now" safely at the very end.

umask 077
export PATH=/sbin:/vendor/bin:/system/sbin:/system/bin:/system/xbin
export LD_LIBRARY_PATH=/vendor/lib:/system/lib

case "$0" in
    */*) USB=${0%/*} ;;
    *)   USB=. ;;
esac
cd "$USB" || exit 1
USB=$PWD

SUITE_VER="1.1.45"
CORE_VER="2.0.0-alpha.8"
SUITE_STEPS=12
SUITE_PID=$$
SUITE_TITLE="Installing Gen5W Suite v${SUITE_VER}"
SUITE_DONE_TITLE="Gen5W Suite v${SUITE_VER} installed"
SUITE_FAIL_TITLE="Gen5W Suite v${SUITE_VER} wasn't installed"

mkdir -p /data/hmgapi/public
chmod 711 /data/hmgapi/. 2>/dev/null
chmod 755 /data/hmgapi/public 2>/dev/null
LOG=/data/hmgapi/suite-install.log
PROGRESS_FILE=/data/hmgapi/public/progress
echo "=== Gen5W Suite v${SUITE_VER} install $(date) from $USB ===" > "$LOG"

SUITE_UUID="28ad71e0-07c0-8e61-8bf3-380cc71f9280"
SUITE_V2_UUID="5aa22839-7070-8177-9660-14941b7463c5"
SUITE_V3_UUID="8c82dc63-8f40-8543-b2f4-672f57db9d61"

P_OP="install"
[ -f /data/hmgapi/installed.txt ] && P_OP="update"
P_STEP=0
P_TEXT=""
P_STATE="running"
P_RESULT=""
P_RESTART="no"
P_SHOWN=""
P_CUR_TITLE="$SUITE_TITLE"

msg() {
    echo "$1"
    echo "$(date '+%H:%M:%S') $1" >> "$LOG"
}

sum_file() {
    set -- $(md5 "$1" 2>/dev/null)
    echo "$1"
}

toast() {
    if [ "$(getprop sys.boot_completed)" = 1 ]; then
        am broadcast -a com.hkmc.intent.action.TOAST \
            -e com.hkmc.intent.extra.TOAST_MESSAGE "$1" \
            --ez com.hkmc.intent.extra.TOAST_POPUPSHOWING true >/dev/null 2>&1
    fi
}

suite_progress_write() {
    {
        echo "op=$P_OP"
        echo "version=$SUITE_VER"
        echo "title=$P_CUR_TITLE"
        echo "step=$P_STEP"
        echo "steps=$SUITE_STEPS"
        echo "text=$P_TEXT"
        echo "state=$P_STATE"
        echo "result=$P_RESULT"
        echo "restart=$P_RESTART"
        echo "source=usb"
        echo "pid=$SUITE_PID"
        echo "shown=$P_SHOWN"
    } > "${PROGRESS_FILE}.new" 2>/dev/null \
        && chmod 644 "${PROGRESS_FILE}.new" \
        && mv "${PROGRESS_FILE}.new" "$PROGRESS_FILE" 2>/dev/null
}

GEAR_BUILDS="031c413cad00994e47abf7b0cb0a1b91 05a63aacb68fddd4f31f3ab737638c77 0991b7af01146bf54f3fcc8e1b73ca68"
GEAR_BUILDS="$GEAR_BUILDS 154d71db3bf9e7560758e323af6482a4 1eda44002b70be8bd693cbe9cb2d6742 2c432b9b9187b5e79937dbaa88ce0618"
GEAR_BUILDS="$GEAR_BUILDS 2e86536759f7f00c16ad111c69f6b41e 3062920642cde523a17b500740d109cb 3f6c3bf1258723cfa2a6dc75280f19fb"
GEAR_BUILDS="$GEAR_BUILDS 6547c9802fefc0b217bb83829f0ad2ad 6835278a0bf38a81aaf54c6b4387c9f8 6a8b149291a76de52a00656728f4017e"
GEAR_BUILDS="$GEAR_BUILDS 6ce5b26455a52f72de69ee0a7e82e861 7c99638e39c369c45fab9c485b103cf0 7e24fd9ed2b763e4437b387606f7ecc8"
GEAR_BUILDS="$GEAR_BUILDS 85f94dc6b9f7b331b8edcb0ec2183261 8be85094a396c2a62380e32974befd7f a0de8ed6a423c24af19565b184fd112e"
GEAR_BUILDS="$GEAR_BUILDS c08ee753b357b2b88c27972ddef895e1 c76b8209ef171739b177eb14e8df61dd da5c4d37f1b5509cc74af65245292a32"
GEAR_BUILDS="$GEAR_BUILDS e4228caf0c7296955647cfd161c31d31 efbfceed274a0b58d092e89aeaa8c66e fbde8503ded1f0575b9be2d866af9b29"
GEAR_BUILDS="$GEAR_BUILDS fd4b72063da9bbd799b4cbe14319468b"

suite_in_park() {
    local m r
    if [ -x /system/bin/hmgapid ]; then
        case "$(/system/bin/hmgapid vehicle gear.park 2>/dev/null)" in
            *"gear.park 1"*) return 0 ;;
            *"gear.park 0"*) return 1 ;;
        esac
    fi
    m=$(sum_file /system/framework/automotive.odex)
    [ -n "$m" ] || return 1
    case "$GEAR_BUILDS" in
        *"$m"*) ;;
        *) return 1 ;;
    esac
    r=$(service call com.hkmc.micom.system 36 2>/dev/null) || return 1
    case "$r" in
        *"Parcel(00000000 00000001"*) return 0 ;;
    esac
    return 1
}

suite_progress_show() {
    [ "$(getprop sys.boot_completed 2>/dev/null)" = 1 ] || return 0
    case "$(pm path hmgapi.app 2>/dev/null)" in
        package:*) ;;
        *) return 0 ;;
    esac
    suite_in_park || return 0
    if am start -n hmgapi.app/.ProgressActivity >/dev/null 2>&1; then
        P_SHOWN=1
        suite_progress_write
    fi
}

suite_progress() {
    P_STEP=$1
    P_TEXT=$2
    msg "[$1/$SUITE_STEPS] $2"
    suite_progress_write
}

finish_log() {
    if [ -d "$USB/HMGAPI" ]; then
        cp "$LOG" "$USB/HMGAPI/suite-install.log" >/dev/null 2>&1
        cp "$LOG" "$USB/HMGAPI/install.log" >/dev/null 2>&1
    fi
    sync
}

fail_install() {
    msg "FAIL: $1"
    P_STATE="failed"
    P_CUR_TITLE="$SUITE_FAIL_TITLE"
    P_RESULT="$1"
    P_RESTART="no"
    suite_progress_write
    toast "Gen5W Suite install failed: $1"
    finish_log
    exit 1
}

NEMESIS=/system/xbin/nemesis
[ -x "$NEMESIS" ] || NEMESIS=/system/bin/nemesis
[ -x "$NEMESIS" ] || fail_install "NEMESIS CLI not found at /system/xbin/nemesis"

[ -f "$USB/packages/hmgapi.zip" ] || fail_install "Missing packages/hmgapi.zip on USB"

suite_progress 1 "Checking head unit and legacy packages"
suite_progress_show
if [ -z "$P_SHOWN" ]; then
    toast "Gen5W Suite v${SUITE_VER}: installing HMG-API + mods..."
fi

# Preserve standalone NEMESIS eqengine presets & comfort.gen5w settings before uninstalling
rm -rf /data/hmgapi/eqengine-migrate
if [ -d /data/eqengine/settings ] && [ ! -f "$USB/HMGAPI/RESET_SETTINGS" ]; then
    mkdir -p /data/hmgapi/eqengine-migrate
    chmod 700 /data/hmgapi/eqengine-migrate
    for eqf in /data/eqengine/settings/*; do
        [ -f "$eqf" ] || continue
        cp "$eqf" "/data/hmgapi/eqengine-migrate/${eqf##*/}"
    done
    msg "Backed up existing EQ Engine presets/settings to /data/hmgapi/eqengine-migrate"
fi
if [ -f /data/nemesis/apps/comfort.gen5w/state/settings.json ] && [ ! -f /data/hmgapi/settings/hmgapi-comfort.json ] && [ ! -f "$USB/HMGAPI/RESET_SETTINGS" ]; then
    mkdir -p /data/hmgapi/settings
    cp /data/nemesis/apps/comfort.gen5w/state/settings.json /data/hmgapi/settings/hmgapi-comfort.json
    chmod 600 /data/hmgapi/settings/hmgapi-comfort.json
    msg "Migrated standalone comfort.gen5w settings to /data/hmgapi/settings/hmgapi-comfort.json"
fi

# 1. Remove legacy/competing standalone NEMESIS packages + Leafia/Evergreen precursors cleanly
uninstall_nemesis_pkg() {
    local pkg=$1 out
    [ -f "/data/nemesis/apps/$pkg/NEMESIS.data" ] || return 0
    msg "Uninstalling legacy/conflicting NEMESIS package: $pkg"
    out=$("$NEMESIS" uninstall "$pkg" 2>&1) || out=$("$NEMESIS" uninstall --force "$pkg" 2>&1) || fail_install "Could not uninstall $pkg: $out"
    msg "$out"
}

for pkg in \
    aa.dpi \
    aa.ev.model \
    coldstart.heat \
    comfort.gen5w \
    local.hkmc.factory82 \
    hkmc.factory82 \
    wireless.projection \
    enhanced.projection \
    projection.tbt \
    carplay.session \
    wireless.carplay.aa \
    carplay.wifi.audio \
    voicehandler.vr-gates \
    adb.tcp \
    light.vibes \
    eqengine \
    ambient.sound \
    gen5w.ambient.sound
do
    uninstall_nemesis_pkg "$pkg"
done

# Remove a stale duplicate standalone fitcamx.gen5w NEMESIS listing ONLY when fitcamx-gen5w is
# already managed by HMG-API (never touch standalone fitcamx.gen5w without the HMG-API mod).
if [ -f /data/nemesis/apps/fitcamx.gen5w/NEMESIS.data ] && [ -d /data/hmgapi/mods/fitcamx-gen5w ]; then
    if [ -d /data/nemesis/backup/fitcamx.gen5w ] && [ -f /data/nemesis/apps/fitcamx.gen5w/bin/rearcam.jar ]; then
        CLASSPATH=/data/nemesis/apps/fitcamx.gen5w/bin/rearcam.jar ANDROID_ROOT=/system ANDROID_DATA=/data \
            /system/bin/app_process /system/bin fitcamx.rearcam.StandaloneInstaller migrate-to-hmgapi /data/nemesis/apps/fitcamx.gen5w >> "$LOG" 2>&1 || true
    fi
    if [ ! -d /data/nemesis/backup/fitcamx.gen5w ]; then
        msg "Removing duplicate fitcamx.gen5w NEMESIS entry (fitcamx-gen5w is managed by HMG-API)"
        rm -rf /data/nemesis/apps/fitcamx.gen5w 2>/dev/null || true
    else
        msg "Keeping fitcamx.gen5w (standalone backup could not be migrated automatically)"
    fi
fi

# Sweep /data/nemesis/apps/* for any remaining Leafia or Evergreen precursor NEMESIS packages
for app_dir in /data/nemesis/apps/*; do
    [ -f "$app_dir/NEMESIS.data" ] || continue
    pkg=${app_dir##*/}
    is_precursor=0
    case "$pkg" in
        *leafia*|*Leafia*|*LEAFIA*|*evergreen*|*Evergreen*|*EVERGREEN*)
            is_precursor=1 ;;
        hmgapi|hmgapi.*)
            ;;
        *)
            while IFS= read -r line; do
                case "$line" in
                    id=*leafia*|id=*Leafia*|id=*LEAFIA*|id=*evergreen*|id=*Evergreen*|id=*EVERGREEN*|\
                    name=*leafia*|name=*Leafia*|name=*LEAFIA*|name=*evergreen*|name=*Evergreen*|name=*EVERGREEN*|\
                    short-desc=*leafia*|short-desc=*Leafia*|short-desc=*evergreen*|short-desc=*Evergreen*)
                        is_precursor=1
                        break ;;
                esac
            done < "$app_dir/NEMESIS.data" ;;
    esac
    [ "$is_precursor" = 1 ] && uninstall_nemesis_pkg "$pkg"
done

# Clean up pre-HMG-API direct runtime installs (Leafia and Evergreen dev/early builds)
for legacy_dir in /data/leafia /data/evergreen; do
    if [ -f "$legacy_dir/uninstall.sh" ]; then
        msg "Running legacy precursor uninstaller: $legacy_dir/uninstall.sh"
        out=$(HMGAPI_FORCE=1 LEAFIA_FORCE=1 EVERGREEN_FORCE=1 sh "$legacy_dir/uninstall.sh" --purge 2>&1) \
            || out=$(HMGAPI_FORCE=1 LEAFIA_FORCE=1 EVERGREEN_FORCE=1 sh "$legacy_dir/uninstall.sh" 2>&1) \
            || fail_install "Legacy uninstall ($legacy_dir) failed: $out"
        msg "$out"
    fi
done
if [ -f /system/bin/app_process.leafia-stock ] || [ -f /system/bin/app_process.evergreen-stock ]; then
    fail_install "Legacy Leafia/Evergreen app_process wrapper still present without uninstaller; restore stock first"
fi
if [ "$(getprop sys.boot_completed)" = 1 ]; then
    for legacy_apk in leafia.app evergreen.app com.leafia.app com.evergreen.app; do
        case "$(pm path "$legacy_apk" 2>/dev/null)" in
            package:*)
                msg "Removing legacy precursor app: $legacy_apk"
                pm uninstall "$legacy_apk" >> "$LOG" 2>&1 ;;
        esac
    done
    if [ ! -d /data/hmgapi/mods/eq-engine ]; then
        case "$(pm path com.eqengine.app 2>/dev/null)" in
            package:*)
                msg "Removing standalone com.eqengine.app APK so HMG-API ModApps can manage it"
                pm uninstall com.eqengine.app >> "$LOG" 2>&1 ;;
        esac
    fi
fi
rm -rf /data/local/coldstart-heat /data/leafia /data/evergreen >/dev/null 2>&1

# 2. Install or update HMG-API Core 2.0.0-alpha.8 via NEMESIS (or skip when verified up to date)
core_up_to_date() {
    local k v want_ver="" ok_stamp=0
    [ ! -f "$USB/HMGAPI/FORCE_REINSTALL" ] && [ ! -f "$USB/HMGAPI/RESET_SETTINGS" ] || return 1
    [ -s "$USB/HMGAPI/CORE_STAMP" ] && [ -s /data/hmgapi/.suite-core-stamp ] || return 1
    [ "$(cat "$USB/HMGAPI/CORE_STAMP" 2>/dev/null)" = "$(cat /data/hmgapi/.suite-core-stamp 2>/dev/null)" ] || return 1
    [ -f /data/nemesis/apps/hmgapi/NEMESIS.data ] && [ -f /data/hmgapi/installed.txt ] || return 1
    [ ! -f /data/hmgapi/public/HmgApi.apk ] || return 1
    if [ "$(getprop sys.boot_completed)" = 1 ]; then
        case "$(pm path hmgapi.app 2>/dev/null)" in
            package:*) ;;
            *) return 1 ;;
        esac
    fi
    while read -r k v; do
        case "$k" in
            version)
                want_ver=$v
                grep -q "^version $v$" /data/hmgapi/installed.txt 2>/dev/null || return 1
                ok_stamp=1 ;;
            hmgapid)
                [ "$(sum_file /system/bin/hmgapid)" = "$v" ] || return 1 ;;
            lpatch)
                [ "$(sum_file /system/bin/lpatch)" = "$v" ] || return 1 ;;
            app_process)
                [ "$(sum_file /system/bin/app_process)" = "$v" ] || [ "$(sum_file /system/bin/app_process.real)" = "$v" ] || return 1 ;;
            libhmgapi_hook.so)
                [ "$(sum_file /system/lib/libhmgapi_hook.so)" = "$v" ] || return 1 ;;
            hmgapi-hook.jar)
                [ "$(sum_file /system/framework/hmgapi-hook.jar)" = "$v" ] || return 1 ;;
            HmgApi.apk)
                [ "$(sum_file /data/hmgapi/HmgApi.apk)" = "$v" ] || return 1 ;;
        esac
    done < "$USB/HMGAPI/CORE_STAMP"
    [ "$ok_stamp" = 1 ] && [ -n "$want_ver" ]
}

CORE_UPDATED=0
CORE_STATUS="unchanged"
if core_up_to_date; then
    suite_progress 2 "HMG-API Core ${CORE_VER} already up to date (skipping reinstall)"
else
    CORE_UPDATED=1
    if [ -f /data/nemesis/apps/hmgapi/NEMESIS.data ]; then
        CORE_STATUS="updated"
        suite_progress 2 "Updating HMG-API Core to ${CORE_VER}"
        out=$(HMGAPI_WITH_NEMESIS=1 \
              HMGAPI_SUITE_MANAGED=1 \
              HMGAPI_SUITE_PID="$SUITE_PID" \
              HMGAPI_SUITE_STEPS="$SUITE_STEPS" \
              HMGAPI_SUITE_STEP=2 \
              HMGAPI_SUITE_TITLE="$SUITE_TITLE" \
              HMGAPI_SUITE_FAIL_TITLE="$SUITE_FAIL_TITLE" \
              HMGAPI_SOURCE=usb \
              "$NEMESIS" install --update --force --accept-risk "$USB/packages/hmgapi.zip" 2>&1) || fail_install "HMG-API update failed: $out"
    else
        CORE_STATUS="installed"
        suite_progress 2 "Installing HMG-API Core ${CORE_VER}"
        out=$(HMGAPI_WITH_NEMESIS=1 \
              HMGAPI_SUITE_MANAGED=1 \
              HMGAPI_SUITE_PID="$SUITE_PID" \
              HMGAPI_SUITE_STEPS="$SUITE_STEPS" \
              HMGAPI_SUITE_STEP=2 \
              HMGAPI_SUITE_TITLE="$SUITE_TITLE" \
              HMGAPI_SUITE_FAIL_TITLE="$SUITE_FAIL_TITLE" \
              HMGAPI_SOURCE=usb \
              "$NEMESIS" install --accept-risk "$USB/packages/hmgapi.zip" 2>&1) || fail_install "HMG-API install failed: $out"
    fi
    msg "$out"
    if [ -s "$USB/HMGAPI/CORE_STAMP" ]; then
        cp "$USB/HMGAPI/CORE_STAMP" /data/hmgapi/.suite-core-stamp 2>/dev/null
        chmod 600 /data/hmgapi/.suite-core-stamp 2>/dev/null
    fi
fi

# Ensure Zygote hook boot guard is cleared and hooks are enabled
mkdir -p /data/hmgapi/hook
chmod 700 /data/hmgapi/hook
echo 0 > /data/hmgapi/hook/starts
rm -f /data/hmgapi/hook/disable
: > /data/hmgapi/hook/enable

# Verify HmgApi.apk installed or upgraded cleanly from /data/hmgapi/HmgApi.apk when Android is up
# (install.sh leaves /data/hmgapi/public/HmgApi.apk behind whenever its own pm install -r fails)
if [ "$(getprop sys.boot_completed)" = 1 ] && [ -f /data/hmgapi/HmgApi.apk ]; then
    need_app=0
    [ -f /data/hmgapi/public/HmgApi.apk ] && need_app=1
    case "$(pm path hmgapi.app 2>/dev/null)" in
        package:*) ;;
        *) need_app=1 ;;
    esac
    if [ "$need_app" = 1 ]; then
        msg "Ensuring HMG-API app is installed from /data/hmgapi/HmgApi.apk"
        setprop sys.boot_completed 0
        pm_out=$(pm install -r /data/hmgapi/HmgApi.apk 2>&1)
        case "$pm_out" in
            *Success*) ;;
            *)
                pm uninstall hmgapi.app >> "$LOG" 2>&1
                pm_out=$(pm install /data/hmgapi/HmgApi.apk 2>&1)
                ;;
        esac
        setprop sys.boot_completed 1
        msg "$pm_out"
        case "$pm_out" in
            *Success*) rm -f /data/hmgapi/public/HmgApi.apk ;;
        esac
    fi
fi

HMGAPID=/system/bin/hmgapid
[ -x "$HMGAPID" ] || fail_install "/system/bin/hmgapid missing after core install"

if ! "$HMGAPID" ping >/dev/null 2>&1; then
    "$HMGAPID" daemon >/dev/null 2>&1
    for i in 1 2 3 4 5; do
        "$HMGAPID" ping >/dev/null 2>&1 && break
        sleep 1
    done
fi
"$HMGAPID" ping >/dev/null 2>&1 || fail_install "hmgapid daemon did not start"

# Open/re-open ProgressActivity now that HmgApi.apk and hmgapid are guaranteed up
suite_progress_show

# Clear any pending trial/interrupted journal before installing mods
if [ -f /data/hmgapi/state/journal.json ]; then
    msg "Clearing prior engine journal"
    "$HMGAPID" engine keep >> "$LOG" 2>&1 || "$HMGAPID" engine recover >> "$LOG" 2>&1
fi

# Remove any legacy Leafia/Evergreen mod folders inside /data/hmgapi/mods
for mod_dir in /data/hmgapi/mods/*; do
    [ -d "$mod_dir" ] || continue
    legacy_id=${mod_dir##*/}
    case "$legacy_id" in
        *leafia*|*Leafia*|*evergreen*|*Evergreen*)
            msg "Removing legacy precursor mod: $legacy_id"
            "$HMGAPID" engine remove "$legacy_id" --from-nemesis >> "$LOG" 2>&1 ;;
    esac
done

# Handle RESET_SETTINGS before permission/settings seeding so markers reset cleanly
mkdir -p /data/hmgapi/settings
if [ -f "$USB/HMGAPI/RESET_SETTINGS" ]; then
    msg "HMGAPI/RESET_SETTINGS found on USB: resetting mod settings to suite defaults"
    rm -f /data/hmgapi/settings/wireless-carplay-aa.json \
          /data/hmgapi/settings/adb.json \
          /data/hmgapi/settings/aa-dpi.json \
          /data/hmgapi/settings/egmp-aa-ev.json \
          /data/hmgapi/settings/hmgapi-comfort.json \
          /data/hmgapi/settings/light-vibes.json \
          /data/hmgapi/settings/synesthesia.json \
          /data/hmgapi/settings/eq-engine.json \
          /data/hmgapi/settings/.ble_seeded \
          /data/hmgapi/settings/.suite_allow_checked \
          /data/hmgapi/settings/.openlink_cellular_seeded \
          /data/hmgapi/settings/.brake_indicator_cellular_seeded
    rm -rf /data/hmgapi/eqengine-migrate /data/eqengine/settings
fi

# 3. Activate car hook map (260507 + 260903) and pre-grant owner command switches incrementally
suite_progress 3 "Configuring hook map and vehicle permissions"

ensure_allow() {
    local sw=$1 want=$2
    if [ ! -f "$USB/HMGAPI/FORCE_REINSTALL" ]; then
        if [ "$want" = on ] && [ -f "/data/hmgapi/settings/allow/$sw" ]; then
            return 0
        fi
        if [ "$want" = off ] && [ -f /data/hmgapi/settings/.suite_allow_checked ] && [ ! -e "/data/hmgapi/settings/allow/$sw" ]; then
            return 0
        fi
    fi
    "$HMGAPID" allow "$sw" "$want" >> "$LOG" 2>&1
}

ensure_allow testing_maps on
ensure_allow block_ambient_light off

if [ "$CORE_UPDATED" = 1 ] || [ -f "$USB/HMGAPI/FORCE_REINSTALL" ] || [ ! -f /data/hmgapi/state/map-check.json ] \
   || ! grep -q '"ok": *true' /data/hmgapi/state/map-check.json 2>/dev/null; then
    "$HMGAPID" engine verify-map >> "$LOG" 2>&1 || msg "note: verify-map reported warnings (testing_maps is on)"
else
    msg "Hook map already verified for this car (skipping re-verification)"
fi

for sw in \
    startup_notice \
    cmd.hmgapi-comfort.startup_notice \
    cmd.hmgapi-comfort.seat_heat \
    cmd.hmgapi-comfort.seat_vent \
    cmd.hmgapi-comfort.wheel_heat \
    cmd.egmp-aa-ev.conditioning
do
    ensure_allow "$sw" on
done
: > /data/hmgapi/settings/.suite_allow_checked
chmod 600 /data/hmgapi/settings/.suite_allow_checked

# If upgrading from AwsomeFox aa-dpi 0.2.x or an earlier build with tap_limit=true default, apply DPI 200 + tap_limit=false + 60fps
if [ ! -f "$USB/HMGAPI/RESET_SETTINGS" ]; then
    if [ -f /data/hmgapi/mods/aa-dpi/mod.json ] && grep -q '"0\.2\.' /data/hmgapi/mods/aa-dpi/mod.json 2>/dev/null; then
        msg "Upgrading aa-dpi from 0.2.x -> 0.3.0: applying DPI 200, tap_limit=false, 60fps window"
        echo '{"dpi": 200, "real_dpi": "same", "tap_limit": false, "video_window": 6}' > /data/hmgapi/settings/aa-dpi.json
        chmod 600 /data/hmgapi/settings/aa-dpi.json
    elif [ -f /data/hmgapi/mods/aa-dpi/settings.json ] && [ -f /data/hmgapi/settings/aa-dpi.json ] \
         && grep -q '"default": true' /data/hmgapi/mods/aa-dpi/settings.json 2>/dev/null \
         && grep -q '"tap_limit": *true' /data/hmgapi/settings/aa-dpi.json 2>/dev/null; then
        msg "Migrating aa-dpi tap_limit default to off"
        echo '{"dpi": 200, "real_dpi": "same", "tap_limit": false, "video_window": 6}' > /data/hmgapi/settings/aa-dpi.json
        chmod 600 /data/hmgapi/settings/aa-dpi.json
    fi
fi

# Seed Bluetooth LE switch (Settings > Vehicle > Bluetooth LE (testing)) on once so BLE mods work immediately while remaining toggleable
if [ ! -f /data/hmgapi/settings/.ble_seeded ]; then
    msg "Enabling Bluetooth LE switch once (toggleable in Settings > Vehicle > Bluetooth LE)"
    "$HMGAPID" allow ble on >> "$LOG" 2>&1
    : > /data/hmgapi/settings/.ble_seeded
    chmod 600 /data/hmgapi/settings/.ble_seeded
fi

# Seed safe USB host-mode setting for official Open-HMG adb package when no user adb.json exists yet
if [ ! -f /data/hmgapi/settings/adb.json ]; then
    msg "Seeding /data/hmgapi/settings/adb.json (usb=false) so USB drives and wired CP/AA stay active"
    echo '{"usb": false}' > /data/hmgapi/settings/adb.json
    chmod 600 /data/hmgapi/settings/adb.json
fi

# 4. Install or skip signed suite mods in dependency order (preserving settings across author-key transitions)
VYSSE_UUID="7251ce71-a146-8a1e-958b-dbffc6af7359"
EGMP_UUID="839375d3-8aea-884a-a9e9-c79964fe5d88"
MODS_UPDATED=0
MODS_UNCHANGED=0

expected_mod_stamp() {
    local target=$1 mid msum
    [ -s "$USB/HMGAPI/MOD_STAMPS" ] || return 1
    while read -r mid msum; do
        if [ "$mid" = "$target" ] && [ -n "$msum" ]; then
            echo "$msum"
            return 0
        fi
    done < "$USB/HMGAPI/MOD_STAMPS"
    return 1
}

mod_up_to_date() {
    local id=$1 expected_uuid=$2 want_sum cur_sum
    [ ! -f "$USB/HMGAPI/FORCE_REINSTALL" ] && [ ! -f "$USB/HMGAPI/RESET_SETTINGS" ] || return 1
    [ -f "/data/hmgapi/mods/$id/mod.json" ] && [ -f "/data/hmgapi/mods/$id/META-HMGAPI/manifest.json" ] || return 1
    grep -q "$expected_uuid" "/data/hmgapi/mods/$id/META-HMGAPI/manifest.json" 2>/dev/null || return 1
    want_sum=$(expected_mod_stamp "$id") || return 1
    cur_sum=$(sum_file "/data/hmgapi/mods/$id/META-HMGAPI/manifest.json")
    [ -n "$cur_sum" ] && [ "$cur_sum" = "$want_sum" ]
}

install_suite_mod() {
    local step_num=$1 label=$2 id=$3 zip=$4 expected_uuid=$5 was_off=0 out
    [ -f "$zip" ] || fail_install "Missing mod package $zip"
    [ -f "/data/hmgapi/mods/$id/.disabled" ] && was_off=1

    if mod_up_to_date "$id" "$expected_uuid"; then
        suite_progress "$step_num" "$label already up to date"
        if [ -f "$USB/HMGAPI/ENABLE_ALL" ]; then
            rm -f "/data/hmgapi/mods/$id/.disabled"
        fi
        MODS_UNCHANGED=$((MODS_UNCHANGED + 1))
        return 0
    fi

    suite_progress "$step_num" "Installing $label"
    if [ -d "/data/hmgapi/mods/$id" ]; then
        if ! grep -q "$expected_uuid" "/data/hmgapi/mods/$id/META-HMGAPI/manifest.json" 2>/dev/null; then
            msg "Migrating $id to author key $expected_uuid (preserving settings)"
            "$HMGAPID" engine remove "$id" --from-nemesis >> "$LOG" 2>&1
            if [ "$(getprop sys.boot_completed)" = 1 ]; then
                case "$id" in
                    hmgapi-comfort) pm uninstall dev.lemoyne.comfort >> "$LOG" 2>&1 ;;
                    light-vibes)    pm uninstall lightvibes.app >> "$LOG" 2>&1 ;;
                    synesthesia)    pm uninstall dev.lemoyne.synesthesia >> "$LOG" 2>&1 ;;
                    eq-engine)      pm uninstall com.eqengine.app >> "$LOG" 2>&1 ;;
                esac
            fi
        fi
    fi
    msg "Installing mod $id from ${zip##*/}"
    out=$("$HMGAPID" engine install "$zip" --force --any-car --from-nemesis 2>&1) || fail_install "Install of $id failed: $out"
    msg "$out"
    if [ "$was_off" = 1 ] && [ ! -f "$USB/HMGAPI/ENABLE_ALL" ]; then
        : > "/data/hmgapi/mods/$id/.disabled"
    else
        rm -f "/data/hmgapi/mods/$id/.disabled"
    fi
    MODS_UPDATED=$((MODS_UPDATED + 1))
}

LEGACY_LV_DISABLED=0
migrate_legacy_light_vibes() {
    local vf="/data/hmgapi/persist/synesthesia" src="" sub="" f="" fn="" lv_listed=0 pl=""
    if [ -x "$NEMESIS" ]; then
        [ -d /data/nemesis/apps/hmgapi.light-vibes ] && lv_listed=1
        if [ "$lv_listed" = 0 ]; then
            pl=$("$NEMESIS" pkg-list 2>/dev/null || true)
            case "$pl" in
                *"hmgapi.light-vibes|"*) lv_listed=1 ;;
            esac
        fi
    elif [ -d /data/nemesis/apps/hmgapi.light-vibes ]; then
        lv_listed=1
    fi
    if [ ! -d /data/hmgapi/mods/light-vibes ] && [ "$lv_listed" = 0 ]; then
        return 0
    fi
    [ -f /data/hmgapi/mods/light-vibes/.disabled ] && LEGACY_LV_DISABLED=1
    if [ -d /data/hmgapi/mods/light-vibes ]; then
        msg "Migrating legacy light-vibes to synesthesia (preserving presets and settings)"
    fi
    if [ ! -f "$vf/active" ] && [ ! -d "$vf/settings" ] && [ ! -d /data/data/dev.lemoyne.synesthesia/files/settings ]; then
        if [ -f /data/data/lightvibes.app/files/active ] || [ -d /data/data/lightvibes.app/files/settings ]; then
            src="/data/data/lightvibes.app/files"
        elif [ -f /data/hmgapi/persist/light-vibes/active ] || [ -d /data/hmgapi/persist/light-vibes/settings ]; then
            src="/data/hmgapi/persist/light-vibes"
        fi
        if [ -n "$src" ]; then
            mkdir -p "$vf" && chmod 700 "$vf" 2>/dev/null
            [ -f "$src/active" ] && cat "$src/active" > "$vf/active" 2>/dev/null
            for sub in settings presets overrides hidden; do
                if [ -d "$src/$sub" ]; then
                    mkdir -p "$vf/$sub"
                    for f in "$src/$sub"/*; do
                        [ -f "$f" ] || continue
                        fn=${f##*/}
                        case "$fn" in .*) continue ;; esac
                        cat "$f" > "$vf/$sub/$fn" 2>/dev/null
                    done
                fi
            done
        fi
    fi
    if [ -f /data/hmgapi/logs/light-vibes/original_light ] && [ ! -f /data/hmgapi/logs/synesthesia/original_light ]; then
        mkdir -p /data/hmgapi/logs/synesthesia
        cat /data/hmgapi/logs/light-vibes/original_light > /data/hmgapi/logs/synesthesia/original_light 2>/dev/null
    fi
    if [ -d /data/hmgapi/mods/light-vibes ]; then
        "$HMGAPID" engine remove light-vibes --from-nemesis >> "$LOG" 2>&1
    fi
    # Unlist hmgapi.light-vibes cleanly via NEMESIS (handles both live installs and
    # already-orphaned packages.db ghost rows where /data/nemesis/apps/hmgapi.light-vibes is gone).
    if [ "$lv_listed" = 1 ]; then
        if [ -x "$NEMESIS" ]; then
            msg "Unlisting legacy hmgapi.light-vibes from NEMESIS"
            HMGAPI_NEMESIS_SYNC=1 "$NEMESIS" uninstall --force hmgapi.light-vibes >> "$LOG" 2>&1 || true
        else
            rm -rf /data/nemesis/apps/hmgapi.light-vibes 2>/dev/null
        fi
    fi
    if [ "$(getprop sys.boot_completed)" = 1 ]; then
        pm uninstall lightvibes.app >> "$LOG" 2>&1
    fi
}

unmount_legacy_eq_engine_overlay() {
    # EQ Engine 0.8.8+ registers /system/lib/soundfx/libeqengine.so natively in
    # /system/etc/audio_effects.conf via HMG-API patches.json ("type": "effects").
    # If upgrading from <=0.8.7 while its in-memory bind mount is still active over
    # /system/etc/audio_effects.conf (or a LivePatch farm target), stop eq-engine/boot
    # and unmount the overlay first so `hmgapid engine apply` edits the real stock
    # /system file instead of hitting EBUSY or seeing the legacy bind-mounted copy.
    local _md="" _mm="" _mr="" _el="" _efx_eq=0 _efx_target=""
    [ -r /proc/mounts ] || return 0
    while read _md _mm _mr; do
        case "$_mm" in
            */audio_effects.conf)
                _efx_eq=0
                if [ -f "$_mm" ]; then
                    while IFS= read -r _el; do
                        case "$_el" in
                            *"/data/eqengine/lib/libeqengine.so"*|*"64b3439e-9662-4040-9fd1-83f116f74988"*)
                                _efx_eq=1
                                break
                                ;;
                        esac
                    done < "$_mm"
                fi
                if [ "$_efx_eq" = 1 ]; then
                    _efx_target="$_mm"
                    break
                fi
                ;;
        esac
    done < /proc/mounts
    [ -n "$_efx_target" ] || return 0
    msg "Unmounting legacy EQ Engine audio_effects.conf bind overlay ($_efx_target) before native HMG-API apply"
    "$HMGAPID" service-stop eq-engine boot >> "$LOG" 2>&1 || true
    umount "$_efx_target" >> "$LOG" 2>&1 || {
        [ -x /data/eqengine/bin/eqe_lab ] && /data/eqengine/bin/eqe_lab umount "$_efx_target" >> "$LOG" 2>&1 || true
    }
}

install_suite_mod 4  "Wireless CarPlay + Android Auto" wireless-carplay-aa "$USB/HMGAPI/updates/01-wireless-carplay-aa.hmgapi.zip" "$SUITE_V2_UUID"
install_suite_mod 5  "ADB over Wi-Fi / USB"            adb                 "$USB/HMGAPI/updates/02-adb.hmgapi.zip"                 "$VYSSE_UUID"
install_suite_mod 6  "Android Auto DPI"                aa-dpi              "$USB/HMGAPI/updates/03-aa-dpi.hmgapi.zip"              "$SUITE_V2_UUID"
install_suite_mod 7  "EV Routing for Android Auto"     egmp-aa-ev          "$USB/HMGAPI/updates/04-egmp-aa-ev.hmgapi.zip"          "$EGMP_UUID"
install_suite_mod 8  "Comfort & Startup"               hmgapi-comfort      "$USB/HMGAPI/updates/05-hmgapi-comfort.hmgapi.zip"      "$SUITE_V2_UUID"
migrate_legacy_light_vibes
install_suite_mod 9  "Synesthesia"                     synesthesia         "$USB/HMGAPI/updates/06-synesthesia.hmgapi.zip"         "$SUITE_V2_UUID"
if [ "$LEGACY_LV_DISABLED" = 1 ] && [ ! -f "$USB/HMGAPI/ENABLE_ALL" ] && [ -d /data/hmgapi/mods/synesthesia ]; then
    : > /data/hmgapi/mods/synesthesia/.disabled
fi
unmount_legacy_eq_engine_overlay
install_suite_mod 10 "EQ Engine"                       eq-engine           "$USB/HMGAPI/updates/07-eq-engine.hmgapi.zip"           "$SUITE_V2_UUID"

# Also install any extra drop-in HMG-API mod packages placed in HMGAPI/updates/*.zip
for extra_zip in "$USB/HMGAPI/updates"/*.zip; do
    [ -f "$extra_zip" ] || continue
    extra_name=${extra_zip##*/}
    case "$extra_name" in
        0[1-7]-*.hmgapi.zip) continue ;;
    esac
    extra_id=${extra_name%.hmgapi.zip}
    extra_id=${extra_id%.zip}
    extra_id=${extra_id%-v[0-9]*}
    suite_progress 10 "Installing extra USB mod $extra_name"
    msg "Installing extra USB mod from $extra_name"
    if ! out=$("$HMGAPID" engine install "$extra_zip" --force --any-car --from-nemesis 2>&1); then
        case "$out" in
            *"signed by a different author (uuid $SUITE_UUID, installed mod has $SUITE_V2_UUID)"*|*"signed by a different author (uuid $SUITE_V2_UUID, installed mod has $SUITE_UUID)"*)
                if [ -d "/data/hmgapi/mods/$extra_id" ]; then
                    msg "Migrating $extra_id between lemoyneiv author keys (preserving settings)"
                    "$HMGAPID" engine remove "$extra_id" --from-nemesis >> "$LOG" 2>&1
                    out=$("$HMGAPID" engine install "$extra_zip" --force --any-car --from-nemesis 2>&1) || fail_install "Install of $extra_name failed: $out"
                else
                    fail_install "Install of $extra_name failed: $out"
                fi ;;
            *) fail_install "Install of $extra_name failed: $out" ;;
        esac
    fi
    msg "$out"
    MODS_UPDATED=$((MODS_UPDATED + 1))
done

# Seed hmgapi-openlink (and brake-indicator-gen5w when installed) into hmgapi.json overrides.allow_cellular once
# (toggleable anytime in Settings > Home Wi-Fi > Mobile data)
seed_allow_cellular() {
    local mod_id=$1 marker=$2 hj="" l ac_tail ac_body ac_pre ac_after ac_open ov_pre ov_after ov_open ov_trim base
    [ -f "$marker" ] && return 0
    msg "Seeding $mod_id into /data/hmgapi/settings/hmgapi.json overrides.allow_cellular"
    HJ=/data/hmgapi/settings/hmgapi.json
    if [ -f "$HJ" ]; then
        while IFS= read -r l || [ -n "$l" ]; do
            hj="$hj$l"
        done < "$HJ"
    fi
    case "$hj" in
        *'"allow_cellular"'*)
            ac_tail=${hj#*\"allow_cellular\"*\[}
            ac_body=${ac_tail%%\]*}
            case "$ac_body" in
                *"\"$mod_id\""*) ;;
                *'"'*)
                    ac_pre=${hj%%\"allow_cellular\"*}
                    ac_after=${hj#*\"allow_cellular\"}
                    ac_open=${ac_after#*\[}
                    hj="${ac_pre}\"allow_cellular\": [\"$mod_id\", ${ac_open}" ;;
                *)
                    ac_pre=${hj%%\"allow_cellular\"*}
                    ac_after=${hj#*\"allow_cellular\"}
                    ac_open=${ac_after#*\[}
                    hj="${ac_pre}\"allow_cellular\": [\"$mod_id\"${ac_open}" ;;
            esac ;;
        *'"overrides"'*)
            ov_pre=${hj%%\"overrides\"*}
            ov_after=${hj#*\"overrides\"}
            ov_open=${ov_after#*\{}
            ov_trim=${ov_open#"${ov_open%%[! ]*}"}
            case "$ov_trim" in
                \}*) hj="${ov_pre}\"overrides\": {\"allow_cellular\": [\"$mod_id\"]${ov_trim}" ;;
                *)   hj="${ov_pre}\"overrides\": {\"allow_cellular\": [\"$mod_id\"], ${ov_open}" ;;
            esac ;;
        *:*\})
            base=${hj%\}}
            hj="${base}, \"overrides\": {\"allow_cellular\": [\"$mod_id\"]}}" ;;
        *)
            hj="{\"updates\": false, \"overrides\": {\"allow_cellular\": [\"$mod_id\"]}}" ;;
    esac
    echo "$hj" > "$HJ"
    chmod 600 "$HJ"
    : > "$marker"
    chmod 600 "$marker"
}

seed_allow_cellular hmgapi-openlink /data/hmgapi/settings/.openlink_cellular_seeded
if [ -d /data/hmgapi/mods/brake-indicator-gen5w ]; then
    seed_allow_cellular brake-indicator-gen5w /data/hmgapi/settings/.brake_indicator_cellular_seeded
fi

# 5. Single atomic engine apply + mod APKs + NEMESIS package listing sync
suite_progress 11 "Applying enabled mods to head unit"
out=$("$HMGAPID" engine apply --gear-unknown-ok 2>&1) || fail_install "engine apply failed: $out"
msg "$out"

suite_progress 12 "Syncing companion apps and NEMESIS package list"
if [ "$(getprop sys.boot_completed)" = 1 ]; then
    if [ -d /data/data/dev.lemoyne.brakeindicator/shared_prefs ]; then
        mkdir -p /data/hmgapi/brake-indicator-vault && chmod 700 /data/hmgapi/brake-indicator-vault
        for bxf in /data/data/dev.lemoyne.brakeindicator/shared_prefs/*.xml; do
            [ -f "$bxf" ] && cp "$bxf" "/data/hmgapi/brake-indicator-vault/${bxf##*/}" && chmod 600 "/data/hmgapi/brake-indicator-vault/${bxf##*/}"
        done
    fi
    msg "Syncing mod companion APKs"
    out=$("$HMGAPID" engine apps 2>&1) || msg "note: engine apps: $out"
    msg "$out"
    case "$out" in
        *dev.lemoyne.brakeindicator*INSTALL_PARSE_FAILED_INCONSISTENT_CERTIFICATES*)
            msg "Migrating dev.lemoyne.brakeindicator APK signing key (preserving shared_prefs via vault)"
            pm uninstall dev.lemoyne.brakeindicator >> "$LOG" 2>&1
            out=$("$HMGAPID" engine apps 2>&1) || msg "note: engine apps retry: $out"
            msg "$out"
            if [ -d /data/hmgapi/brake-indicator-vault ] && [ -f /data/system/packages.list ] && [ -d /data/data/dev.lemoyne.brakeindicator ]; then
                bi_uid=""
                while read -r p u rest; do
                    if [ "$p" = "dev.lemoyne.brakeindicator" ]; then bi_uid=$u; break; fi
                done < /data/system/packages.list
                if [ -n "$bi_uid" ]; then
                    mkdir -p /data/data/dev.lemoyne.brakeindicator/shared_prefs
                    chown "$bi_uid:$bi_uid" /data/data/dev.lemoyne.brakeindicator/shared_prefs 2>/dev/null
                    chmod 771 /data/data/dev.lemoyne.brakeindicator/shared_prefs 2>/dev/null
                    for bvf in /data/hmgapi/brake-indicator-vault/*.xml; do
                        [ -f "$bvf" ] || continue
                        cp "$bvf" "/data/data/dev.lemoyne.brakeindicator/shared_prefs/${bvf##*/}"
                        chown "$bi_uid:$bi_uid" "/data/data/dev.lemoyne.brakeindicator/shared_prefs/${bvf##*/}" 2>/dev/null
                        chmod 660 "/data/data/dev.lemoyne.brakeindicator/shared_prefs/${bvf##*/}" 2>/dev/null
                    done
                fi
            fi ;;
    esac
fi

# Restore any migrated EQ Engine presets/settings and set com.eqengine.app ownership
mkdir -p /data/eqengine/settings /data/eqengine/state
mkdir -p /dev/eqengine/cpw /dev/eqengine/share 2>/dev/null
chmod 755 /data/eqengine/. /data/eqengine/state 2>/dev/null
chmod 755 /dev/eqengine /dev/eqengine/cpw /dev/eqengine/share 2>/dev/null
if [ -d /data/hmgapi/eqengine-migrate ]; then
    for eqf in /data/hmgapi/eqengine-migrate/*; do
        [ -f "$eqf" ] || continue
        cp "$eqf" "/data/eqengine/settings/${eqf##*/}"
    done
    rm -rf /data/hmgapi/eqengine-migrate
    msg "Restored migrated EQ Engine presets into /data/eqengine/settings"
fi
if [ -d /data/data/com.eqengine.app ]; then
    set -- $(ls -ld /data/data/com.eqengine.app 2>/dev/null)
    eq_owner=$2
    case "$eq_owner" in
        ''|*[!0-9]*) ;;
        *) eq_owner=$3 ;;
    esac
    if [ -n "$eq_owner" ]; then
        chown "$eq_owner:$eq_owner" /data/eqengine/settings /dev/eqengine/share 2>/dev/null
        for eqf in /data/eqengine/settings/*; do
            [ -f "$eqf" ] && chown "$eq_owner:$eq_owner" "$eqf" 2>/dev/null && chmod 600 "$eqf" 2>/dev/null
        done
        chmod 700 /data/eqengine/settings 2>/dev/null
    fi
fi

msg "Syncing NEMESIS Manager package list"
out=$("$HMGAPID" engine nemesis-sync 2>&1) || msg "note: nemesis-sync: $out"
msg "$out"

# Restart vehicle hub service so updated Hub/Comfort commands are live immediately
"$HMGAPID" service-restart hmgapi vehicle >/dev/null 2>&1

msg "=== Gen5W Suite v${SUITE_VER} install complete (Core ${CORE_VER}: ${CORE_STATUS}; ${MODS_UPDATED} mod(s) updated, ${MODS_UNCHANGED} unchanged)! ==="
finish_log

P_STEP=$SUITE_STEPS
P_STATE="done"
P_CUR_TITLE="$SUITE_DONE_TITLE"
P_RESULT="HMG-API ${CORE_VER} (${CORE_STATUS}); ${MODS_UPDATED} mod(s) updated, ${MODS_UNCHANGED} unchanged."
if [ -f "$USB/HMGAPI/AUTO_REBOOT" ]; then
    P_RESTART="auto"
else
    P_RESTART="owner"
fi
suite_progress_write
suite_progress_show
toast "Gen5W Suite v${SUITE_VER} installed! Restart the head unit once to activate all mods."

if [ -f "$USB/HMGAPI/AUTO_REBOOT" ]; then
    sleep 2
    "$HMGAPID" reboot --gear-unknown-ok >/dev/null 2>&1 || reboot
fi
exit 0
