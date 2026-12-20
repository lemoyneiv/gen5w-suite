#!/bin/sh
# Off-car unit test for usb/NEMESIS.sh pre-kickoff cleanup (Leafia, Evergreen,
# competing standalone NEMESIS packages) and aa-dpi tap_limit=false migration.
set -e
HERE=$(cd "$(dirname "$0")/.." && pwd)
HMGAPI_SDK=${HMGAPI_SDK:-$HERE/../HMG-API/out/sdk}
T=$(mktemp -d)
trap 'rm -rf "$T"' EXIT
fail=0

check() {
    if [ "$2" = "$3" ]; then
        echo "ok    $1"
    else
        echo "FAIL  $1: expected [$2], got [$3]"
        fail=1
    fi
}

has() {
    case "$3" in
        *"$2"*) echo "ok    $1" ;;
        *) echo "FAIL  $1: wanted [$2] in [$3]"; fail=1 ;;
    esac
}

hasnt() {
    case "$3" in
        *"$2"*) echo "FAIL  $1: unexpected [$2] in [$3]"; fail=1 ;;
        *) echo "ok    $1" ;;
    esac
}

# 1. Verify usb/NEMESIS.sh passes Gen5W KitKat toolbox script check
sh "$HMGAPI_SDK/bin/check-scripts.sh" "$HERE/usb/NEMESIS.sh"
echo "ok    usb/NEMESIS.sh passes KitKat check-scripts.sh"

# 2. Simulate /data/nemesis/apps, /data/leafia, /data/evergreen, /data/hmgapi on a fake root
R="$T/root"
USB="$T/usb"
mkdir -p "$R/data/nemesis/apps" \
         "$R/data/leafia" \
         "$R/data/evergreen" \
         "$R/data/local/coldstart-heat" \
         "$R/data/hmgapi/mods/aa-dpi/META-HMGAPI" \
         "$R/data/hmgapi/mods/leafia-helper" \
         "$R/data/hmgapi/settings" \
         "$R/system/bin" \
         "$R/system/xbin" \
         "$USB/packages" \
         "$USB/HMGAPI/updates"

# Populate legacy NEMESIS packages that MUST be uninstalled (including standalone eqengine & comfort.gen5w)
for p in wireless.carplay.aa carplay.wifi.audio leafia.custom evergreen.tweaks aa.dpi wireless.projection enhanced.projection eqengine comfort.gen5w; do
    mkdir -p "$R/data/nemesis/apps/$p"
    printf '[nemesis]\nid=%s\nname=Test %s\n' "$p" "$p" > "$R/data/nemesis/apps/$p/NEMESIS.data"
done

# Populate standalone eqengine user presets & converter choice that MUST survive eqengine uninstall
mkdir -p "$R/data/eqengine/settings"
printf 'mode=easy\npreamp=-15\nbands=30,10,-15,15,35\ncp_eq=1\n' > "$R/data/eqengine/settings/current.txt"
printf 'name=Ioniq5 Bass\nmode=easy\npreamp=-20\nbands=45,15,-10,10,30\n' > "$R/data/eqengine/settings/preset1.txt"
printf '4\n' > "$R/data/eqengine/settings/converter"

# A package with a neutral ID whose NEMESIS.data name mentions Evergreen
mkdir -p "$R/data/nemesis/apps/old.projection.helper"
cat > "$R/data/nemesis/apps/old.projection.helper/NEMESIS.data" <<'EOF'
[nemesis]
id=old.projection.helper
name=Evergreen Wireless Helper
EOF

# Legitimate HMG-API packages + an unrelated NEMESIS package that MUST NOT be uninstalled
for p in hmgapi hmgapi.wireless-carplay-aa unrelated.utility; do
    mkdir -p "$R/data/nemesis/apps/$p"
    printf '[nemesis]\nid=%s\nname=Keep %s\ndepends=!wireless.carplay.aa\n' "$p" "$p" > "$R/data/nemesis/apps/$p/NEMESIS.data"
done

# Pre-HMG-API direct Leafia & Evergreen runtime installs
: > "$R/system/bin/app_process.leafia-stock"
cat > "$R/data/leafia/uninstall.sh" <<EOF
#!/bin/sh
echo "leafia-uninstalled \$*" >> "$T/events.log"
rm -f "$R/system/bin/app_process.leafia-stock"
EOF

: > "$R/system/bin/app_process.evergreen-stock"
cat > "$R/data/evergreen/uninstall.sh" <<EOF
#!/bin/sh
echo "evergreen-uninstalled \$*" >> "$T/events.log"
rm -f "$R/system/bin/app_process.evergreen-stock"
EOF

# Existing aa-dpi 0.2.1 with old settings + existing hmgapi.json with updates=false & ignore_system
printf '{"id": "aa-dpi", "version": "0.2.1"}\n' > "$R/data/hmgapi/mods/aa-dpi/mod.json"
printf '{"dpi": 240, "tap_limit": true}\n' > "$R/data/hmgapi/settings/aa-dpi.json"
printf '{\n  "updates": false,\n  "overrides": {\n    "ignore_system": ["wireless-carplay-aa"]\n  }\n}\n' > "$R/data/hmgapi/settings/hmgapi.json"

# Existing adb & hmgapi-comfort signed by old suite key (should be migrated while preserving settings) +
# existing egmp-aa-ev already signed by AwsomeFox UUID (should NOT be removed)
mkdir -p "$R/data/hmgapi/mods/wireless-carplay-aa/META-HMGAPI" "$R/data/hmgapi/mods/adb/META-HMGAPI" "$R/data/hmgapi/mods/egmp-aa-ev/META-HMGAPI" "$R/data/hmgapi/mods/hmgapi-comfort/META-HMGAPI"
printf '{"uuid": "8c82dc63-8f40-8543-b2f4-672f57db9d61"}\n' > "$R/data/hmgapi/mods/wireless-carplay-aa/META-HMGAPI/manifest.json"
printf '{"aa_compass": true, "tbt_standard": true}\n' > "$R/data/hmgapi/settings/wireless-carplay-aa.json"
printf '{"uuid": "28ad71e0-07c0-8e61-8bf3-380cc71f9280"}\n' > "$R/data/hmgapi/mods/adb/META-HMGAPI/manifest.json"
printf '{"uuid": "839375d3-8aea-884a-a9e9-c79964fe5d88"}\n' > "$R/data/hmgapi/mods/egmp-aa-ev/META-HMGAPI/manifest.json"
printf '{"uuid": "28ad71e0-07c0-8e61-8bf3-380cc71f9280"}\n' > "$R/data/hmgapi/mods/hmgapi-comfort/META-HMGAPI/manifest.json"
printf '{"heat_high_f": 28, "wheel_enabled": true}\n' > "$R/data/hmgapi/settings/hmgapi-comfort.json"

mkdir -p "$R/data/hmgapi/mods/light-vibes" "$R/data/data/lightvibes.app/files/settings" "$R/data/hmgapi/logs/light-vibes" "$R/data/nemesis/apps/hmgapi.light-vibes"
printf 'b:synesthesia\n' > "$R/data/data/lightvibes.app/files/active"
printf 'duet\n' > "$R/data/data/lightvibes.app/files/settings/mode"
printf '1 2 3 4 5 0 1\n' > "$R/data/hmgapi/logs/light-vibes/original_light"
: > "$T/lv_pkg_row"

# Simulate an active <=0.8.7 EQ Engine bind mount on /system/etc/audio_effects.conf
mkdir -p "$R/system/etc" "$R/proc"
printf 'libraries {\n  eqengine {\n    path /data/eqengine/lib/libeqengine.so\n  }\n}\neffects {\n  eqengine {\n    library eqengine\n    uuid 64b3439e-9662-4040-9fd1-83f116f74988\n  }\n}\n' > "$R/system/etc/audio_effects.conf"
printf '/dev/block/system %s/system ext4 ro 0 0\n/data/eqengine/conf/audio_effects.conf %s/system/etc/audio_effects.conf ext4 rw 0 0\n' "$R" "$R" > "$R/proc/mounts"

# Stub USB files and head-unit binaries (nemesis, hmgapid, getprop, pm, am, reboot, sync)
: > "$USB/packages/hmgapi.zip"
for m in 01-wireless-carplay-aa 02-adb 03-aa-dpi 04-egmp-aa-ev 05-hmgapi-comfort 06-synesthesia 07-eq-engine; do
    : > "$USB/HMGAPI/updates/$m.hmgapi.zip"
done

BIN="$T/bin"
mkdir -p "$BIN"

cat > "$R/system/xbin/nemesis" <<EOF
#!/bin/sh
if [ "\$1" = "pkg-list" ]; then
    [ -f "$T/lv_pkg_row" ] && echo "hmgapi.light-vibes|Light Vibes|0|application||"
    exit 0
fi
echo "nemesis [force=\${HMGAPI_FORCE:-unset}] [sync=\${HMGAPI_NEMESIS_SYNC:-unset}] \$*" >> "$T/events.log"
echo "nemesis-env [with_nemesis=\${HMGAPI_WITH_NEMESIS:-unset}] \$1" >> "$T/events.log"
if [ "\$1" = "uninstall" ]; then
    shift
    [ "\$1" = "--force" ] && shift
    rm -rf "$R/data/nemesis/apps/\$1"
    [ "\$1" = "hmgapi.light-vibes" ] && rm -f "$T/lv_pkg_row"
    # Standalone eqengine postun.sh deletes /data/eqengine on uninstall: simulate that wipe!
    [ "\$1" = "eqengine" ] && rm -rf "$R/data/eqengine"
fi
exit 0
EOF
chmod 755 "$R/system/xbin/nemesis"

cat > "$R/system/bin/hmgapid" <<EOF
#!/bin/sh
if [ "\$1" = "vehicle" ] && [ "\$2" = "gear.park" ]; then
    echo "gear.park 1"
    exit 0
fi
echo "hmgapid \$*" >> "$T/events.log"
if [ "\$1" = "engine" ] && [ "\$2" = "remove" ] && [ -n "\$3" ]; then
    rm -rf "$R/data/hmgapi/mods/\$3"
fi
exit 0
EOF
chmod 755 "$R/system/bin/hmgapid"

cat > "$BIN/umount" <<EOF
#!/bin/sh
echo "umount \$*" >> "$T/events.log"
grep -v " \$1 " "$R/proc/mounts" > "$R/proc/mounts.tmp" || true
mv "$R/proc/mounts.tmp" "$R/proc/mounts"
exit 0
EOF
cat > "$BIN/md5" <<'EOF'
#!/bin/sh
[ -f "$1" ] || exit 1
set -- $(md5sum "$1")
echo "$1 $2"
EOF
cat > "$BIN/getprop" <<'EOF'
#!/bin/sh
[ "$1" = "sys.boot_completed" ] && echo 1
EOF
cat > "$BIN/setprop" <<EOF
#!/bin/sh
echo "setprop \$*" >> "$T/events.log"
EOF
cat > "$BIN/pm" <<EOF
#!/bin/sh
if [ "\$1" = "path" ]; then
    case "\$2" in
        hmgapi.app|leafia.app|evergreen.app|com.eqengine.app) echo "package:/data/app/\$2-1.apk" ;;
    esac
elif [ "\$1" = "uninstall" ]; then
    echo "pm-uninstall \$2" >> "$T/events.log"
elif [ "\$1" = "install" ]; then
    echo "pm-install \$*" >> "$T/events.log"
    echo "Success"
fi
EOF
cat > "$BIN/am" <<EOF
#!/bin/sh
echo "am \$*" >> "$T/events.log"
exit 0
EOF
chmod 755 "$BIN/umount" "$BIN/md5" "$BIN/getprop" "$BIN/setprop" "$BIN/pm" "$BIN/am"

mkdir -p "$R/data/hmgapi/public" "$R/data/hmgapi/hook" "$R/data/hmgapi/mods/brake-indicator-gen5w" "$R/dev"
: > "$R/data/hmgapi/HmgApi.apk"
: > "$R/data/hmgapi/public/HmgApi.apk"
echo 4 > "$R/data/hmgapi/hook/starts"
: > "$R/data/hmgapi/hook/disable"

# Rewrite absolute /data, /system, /proc/mounts, and /dev/eqengine paths in a test copy of usb/NEMESIS.sh to point into $R
sed -e "s|^export PATH=.*|export PATH=$BIN:/usr/bin:/bin|" \
    -e "s|/data/|$R/data/|g" \
    -e "s|/system/|$R/system/|g" \
    -e "s|/proc/mounts|$R/proc/mounts|g" \
    -e "s|/dev/eqengine|$R/dev/eqengine|g" \
    "$HERE/usb/NEMESIS.sh" > "$USB/NEMESIS.sh"
chmod 755 "$USB/NEMESIS.sh"

sh "$USB/NEMESIS.sh" >/dev/null

EVENTS=$(cat "$T/events.log")
hasnt "usb/NEMESIS.sh does NOT export global HMGAPI_FORCE=1" "[force=1]" "$EVENTS"
has "uninstalled HMG Leafia Plus (wireless.carplay.aa)" "nemesis [force=unset] [sync=unset] uninstall wireless.carplay.aa" "$EVENTS"
has "uninstalled carplay.wifi.audio" "nemesis [force=unset] [sync=unset] uninstall carplay.wifi.audio" "$EVENTS"
has "uninstalled leafia.custom by id" "nemesis [force=unset] [sync=unset] uninstall leafia.custom" "$EVENTS"
has "uninstalled evergreen.tweaks by id" "nemesis [force=unset] [sync=unset] uninstall evergreen.tweaks" "$EVENTS"
has "uninstalled old.projection.helper by Evergreen name" "nemesis [force=unset] [sync=unset] uninstall old.projection.helper" "$EVENTS"
has "uninstalled enhanced.projection" "nemesis [force=unset] [sync=unset] uninstall enhanced.projection" "$EVENTS"
has "uninstalled standalone eqengine NEMESIS package" "nemesis [force=unset] [sync=unset] uninstall eqengine" "$EVENTS"
has "uninstalled standalone comfort.gen5w NEMESIS package" "nemesis [force=unset] [sync=unset] uninstall comfort.gen5w" "$EVENTS"
has "uninstalled orphaned standalone com.eqengine.app APK" "pm-uninstall com.eqengine.app" "$EVENTS"
hasnt "did NOT uninstall hmgapi core" "nemesis [force=unset] [sync=unset] uninstall hmgapi " "$EVENTS"
hasnt "did NOT uninstall hmgapi.wireless-carplay-aa" "nemesis [force=unset] [sync=unset] uninstall hmgapi.wireless-carplay-aa" "$EVENTS"
hasnt "did NOT uninstall unrelated.utility" "nemesis [force=unset] [sync=unset] uninstall unrelated.utility" "$EVENTS"
check "hmgapi.wireless-carplay-aa still present" "yes" "$([ -f "$R/data/nemesis/apps/hmgapi.wireless-carplay-aa/NEMESIS.data" ] && echo yes || echo no)"
check "unrelated.utility still present" "yes" "$([ -f "$R/data/nemesis/apps/unrelated.utility/NEMESIS.data" ] && echo yes || echo no)"

has "ran /data/leafia/uninstall.sh" "leafia-uninstalled" "$EVENTS"
has "ran /data/evergreen/uninstall.sh" "evergreen-uninstalled" "$EVENTS"
has "uninstalled leafia.app APK" "pm-uninstall leafia.app" "$EVENTS"
has "uninstalled evergreen.app APK" "pm-uninstall evergreen.app" "$EVENTS"
has "fallback pm install -r upgraded HmgApi.apk even when old hmgapi.app existed" "pm-install install -r $R/data/hmgapi/HmgApi.apk" "$EVENTS"
check "cleared pending public/HmgApi.apk on fallback success" "no" "$([ -f "$R/data/hmgapi/public/HmgApi.apk" ] && echo yes || echo no)"
check "reset Zygote boot guard starts counter to 0" "0" "$(cat "$R/data/hmgapi/hook/starts")"
check "removed /data/hmgapi/hook/disable" "no" "$([ -e "$R/data/hmgapi/hook/disable" ] && echo yes || echo no)"
check "created /data/hmgapi/hook/enable" "yes" "$([ -f "$R/data/hmgapi/hook/enable" ] && echo yes || echo no)"
has "removed legacy leafia-helper mod from /data/hmgapi/mods" "hmgapid engine remove leafia-helper --from-nemesis" "$EVENTS"
has "migrated v1.1.24 wireless-carplay-aa to trusted lemoyneiv UUID" "hmgapid engine remove wireless-carplay-aa --from-nemesis" "$EVENTS"
check "preserved wireless-carplay-aa.json user settings across migration" '{"aa_compass": true, "tbt_standard": true}' "$(cat "$R/data/hmgapi/settings/wireless-carplay-aa.json")"
has "migrated old suite-signed adb to official VysseCodes UUID" "hmgapid engine remove adb --from-nemesis" "$EVENTS"
has "migrated hmgapi-comfort author key cleanly" "hmgapid engine remove hmgapi-comfort --from-nemesis" "$EVENTS"
has "uninstalled old-cert dev.lemoyne.comfort APK on migration" "pm-uninstall dev.lemoyne.comfort" "$EVENTS"
check "preserved hmgapi-comfort.json user settings across migration" '{"heat_high_f": 28, "wheel_enabled": true}' "$(cat "$R/data/hmgapi/settings/hmgapi-comfort.json")"
hasnt "kept already-matching AwsomeFox egmp-aa-ev without remove" "hmgapid engine remove egmp-aa-ev" "$EVENTS"
has "ensured block_ambient_light is off" "hmgapid allow block_ambient_light off" "$EVENTS"
has "seeded allow ble on once" "hmgapid allow ble on" "$EVENTS"
has "passed HMGAPI_WITH_NEMESIS=1 to core packages/hmgapi.zip install" "nemesis-env [with_nemesis=1] install" "$EVENTS"
has "did NOT export global HMGAPI_WITH_NEMESIS=1 on uninstalls" "nemesis-env [with_nemesis=unset] uninstall" "$EVENTS"
has "passed --gear-unknown-ok to hmgapid engine apply" "hmgapid engine apply --gear-unknown-ok" "$EVENTS"
has "migrated legacy light-vibes via engine remove" "hmgapid engine remove light-vibes --from-nemesis" "$EVENTS"
has "unlisted legacy hmgapi.light-vibes via NEMESIS with HMGAPI_NEMESIS_SYNC=1" "nemesis [force=unset] [sync=1] uninstall --force hmgapi.light-vibes" "$EVENTS"
has "uninstalled legacy lightvibes.app APK on migration" "pm-uninstall lightvibes.app" "$EVENTS"
check "migrated light-vibes active preset into synesthesia vault" "b:synesthesia" "$(cat "$R/data/hmgapi/persist/synesthesia/active" 2>/dev/null)"
check "migrated light-vibes original_light into synesthesia logs" "1 2 3 4 5 0 1" "$(cat "$R/data/hmgapi/logs/synesthesia/original_light" 2>/dev/null)"
has "stopped eq-engine boot before unmounting <=0.8.7 bind overlay" "hmgapid service-stop eq-engine boot" "$EVENTS"
has "unmounted legacy <=0.8.7 audio_effects.conf bind overlay before Option B install" "umount $R/system/etc/audio_effects.conf" "$EVENTS"
has "installed 06-synesthesia.hmgapi.zip" "06-synesthesia.hmgapi.zip" "$EVENTS"
has "installed 07-eq-engine.hmgapi.zip" "07-eq-engine.hmgapi.zip" "$EVENTS"

has "restored EQ Engine current.txt across standalone eqengine wipe" \
    "bands=30,10,-15,15,35" \
    "$(cat "$R/data/eqengine/settings/current.txt")"
has "restored EQ Engine preset1.txt across standalone eqengine wipe" \
    "name=Ioniq5 Bass" \
    "$(cat "$R/data/eqengine/settings/preset1.txt")"
check "restored EQ Engine converter choice across standalone eqengine wipe" \
    "4" \
    "$(cat "$R/data/eqengine/settings/converter")"

check "seeded adb.json has usb=false" \
    '{"usb": false}' \
    "$(cat "$R/data/hmgapi/settings/adb.json")"

check "migrated aa-dpi.json has tap_limit=false and dpi=200" \
    '{"dpi": 200, "real_dpi": "same", "tap_limit": false, "video_window": 6}' \
    "$(cat "$R/data/hmgapi/settings/aa-dpi.json")"

HMGAPI_JSON_PARSED=$(python3 - "$R/data/hmgapi/settings/hmgapi.json" <<'PY'
import json, sys
d = json.load(open(sys.argv[1]))
ov = d.get("overrides", {})
print(f"updates={d.get('updates')} ignore_system={ov.get('ignore_system')} allow_cellular={sorted(ov.get('allow_cellular', []))}")
PY
)
check "hmgapi.json non-destructively merges hmgapi-openlink and installed brake-indicator-gen5w into overrides.allow_cellular" \
    "updates=False ignore_system=['wireless-carplay-aa'] allow_cellular=['brake-indicator-gen5w', 'hmgapi-openlink']" \
    "$HMGAPI_JSON_PARSED"

# Simulate owner turning mobile data and BLE OFF in HMG-API Settings, PLUS an already-orphaned
# hmgapi.light-vibes packages.db ghost row (dir already gone, only nemesis pkg-list has it), then re-run NEMESIS.sh
: > "$T/events.log"
: > "$T/lv_pkg_row"
printf '{"updates": false}\n' > "$R/data/hmgapi/settings/hmgapi.json"
sh "$USB/NEMESIS.sh" >/dev/null
RE_EVENTS=$(cat "$T/events.log")
check "owner mobile-data opt-out preserved across subsequent suite installs" \
    '{"updates": false}' \
    "$(cat "$R/data/hmgapi/settings/hmgapi.json")"
hasnt "owner BLE opt-out preserved across subsequent suite installs" "hmgapid allow ble on" "$RE_EVENTS"
has "orphaned hmgapi.light-vibes packages.db ghost row purged via nemesis pkg-list + uninstall --force" \
    "nemesis [force=unset] [sync=1] uninstall --force hmgapi.light-vibes" "$RE_EVENTS"
hasnt "Option B run with no active audio_effects.conf bind mount skips umount" "umount " "$RE_EVENTS"

# Simulate HMGAPI/RESET_SETTINGS on USB re-seeding allow_cellular & BLE and clearing eqengine settings
: > "$USB/HMGAPI/RESET_SETTINGS"
sh "$USB/NEMESIS.sh" >/dev/null
RESET_PARSED=$(python3 - "$R/data/hmgapi/settings/hmgapi.json" <<'PY'
import json, sys
d = json.load(open(sys.argv[1]))
print(sorted(d.get("overrides", {}).get("allow_cellular", [])))
PY
)
check "RESET_SETTINGS re-seeds hmgapi-openlink and brake-indicator-gen5w into overrides.allow_cellular" \
    "['brake-indicator-gen5w', 'hmgapi-openlink']" \
    "$RESET_PARSED"
has "RESET_SETTINGS re-seeds allow ble on" "hmgapid allow ble on" "$(cat "$T/events.log")"
check "RESET_SETTINGS cleared EQ Engine migrated preset1.txt" \
    "no" \
    "$([ -f "$R/data/eqengine/settings/preset1.txt" ] && echo yes || echo no)"
rm -f "$USB/HMGAPI/RESET_SETTINGS"

# Verify full-suite HMG-API 2.0 ProgressActivity file & launch behavior, plus fast incremental skip logic
pv() { while IFS="=" read -r k v; do [ "$k" = "$1" ] && { echo "$v"; return; }; done < "$R/data/hmgapi/public/progress"; }
check "ProgressActivity completed at step 12 of 12 with owner restart" \
    "done|12|12|owner|Gen5W Suite v1.1.45 installed" \
    "$(pv state)|$(pv step)|$(pv steps)|$(pv restart)|$(pv title)"
has "launched hmgapi.app/.ProgressActivity in Park" "am start -n hmgapi.app/.ProgressActivity" "$(cat "$T/events.log")"
check "wrote both suite-install.log and install.log on USB" "yes" \
    "$([ -s "$USB/HMGAPI/suite-install.log" ] && [ -s "$USB/HMGAPI/install.log" ] && echo yes || echo no)"

# Populate CORE_STAMP, MOD_STAMPS, map-check.json, and settings/allow/* to simulate an installed v1.1.45 unit,
# then mutate ONLY wireless-carplay-aa's stamp so 1 mod updates while Core + 6 unchanged mods + verify-map + allow are skipped!
mkdir -p "$R/system/lib" "$R/system/framework" "$R/data/hmgapi/state" "$R/data/hmgapi/settings/allow"
for f in "$R/system/bin/lpatch" "$R/system/bin/app_process" "$R/system/lib/libhmgapi_hook.so" "$R/system/framework/hmgapi-hook.jar"; do
    printf 'core-bin-%s\n' "${f##*/}" > "$f"
done
printf 'version 2.0.0-alpha.8\n' > "$R/data/hmgapi/installed.txt"
cat > "$USB/HMGAPI/CORE_STAMP" <<EOF
version 2.0.0-alpha.8
hmgapid $(md5sum < "$R/system/bin/hmgapid" | cut -c1-32)
lpatch $(md5sum < "$R/system/bin/lpatch" | cut -c1-32)
app_process $(md5sum < "$R/system/bin/app_process" | cut -c1-32)
libhmgapi_hook.so $(md5sum < "$R/system/lib/libhmgapi_hook.so" | cut -c1-32)
hmgapi-hook.jar $(md5sum < "$R/system/framework/hmgapi-hook.jar" | cut -c1-32)
HmgApi.apk $(md5sum < "$R/data/hmgapi/HmgApi.apk" | cut -c1-32)
EOF
cp "$USB/HMGAPI/CORE_STAMP" "$R/data/hmgapi/.suite-core-stamp"
printf '{"ok": true}\n' > "$R/data/hmgapi/state/map-check.json"
for sw in testing_maps startup_notice cmd.hmgapi-comfort.startup_notice cmd.hmgapi-comfort.seat_heat cmd.hmgapi-comfort.seat_vent cmd.hmgapi-comfort.wheel_heat cmd.egmp-aa-ev.conditioning; do
    : > "$R/data/hmgapi/settings/allow/$sw"
done

: > "$USB/HMGAPI/MOD_STAMPS"
for pair in \
    "wireless-carplay-aa:5aa22839-7070-8177-9660-14941b7463c5" \
    "adb:7251ce71-a146-8a1e-958b-dbffc6af7359" \
    "aa-dpi:5aa22839-7070-8177-9660-14941b7463c5" \
    "egmp-aa-ev:839375d3-8aea-884a-a9e9-c79964fe5d88" \
    "hmgapi-comfort:5aa22839-7070-8177-9660-14941b7463c5" \
    "synesthesia:5aa22839-7070-8177-9660-14941b7463c5" \
    "eq-engine:5aa22839-7070-8177-9660-14941b7463c5"
do
    mid=${pair%%:*}
    muuid=${pair#*:}
    mkdir -p "$R/data/hmgapi/mods/$mid/META-HMGAPI"
    printf '{"id": "%s", "version": "1.0.0"}\n' "$mid" > "$R/data/hmgapi/mods/$mid/mod.json"
    printf '{"uuid": "%s", "mod": "%s"}\n' "$muuid" "$mid" > "$R/data/hmgapi/mods/$mid/META-HMGAPI/manifest.json"
    if [ "$mid" = "wireless-carplay-aa" ]; then
        printf '%s %s\n' "$mid" "ffffffffffffffffffffffffffffffff" >> "$USB/HMGAPI/MOD_STAMPS"
    else
        printf '%s %s\n' "$mid" "$(md5sum < "$R/data/hmgapi/mods/$mid/META-HMGAPI/manifest.json" | cut -c1-32)" >> "$USB/HMGAPI/MOD_STAMPS"
    fi
done

: > "$T/events.log"
sh "$USB/NEMESIS.sh" >/dev/null
INC_EVENTS=$(cat "$T/events.log")
hasnt "incremental run skipped unchanged HMG-API Core reinstall" "packages/hmgapi.zip" "$INC_EVENTS"
hasnt "incremental run skipped already-verified hook map check" "verify-map" "$INC_EVENTS"
hasnt "incremental run skipped already-configured allow switches" "hmgapid allow" "$INC_EVENTS"
has "incremental run installed the 1 changed mod (wireless-carplay-aa)" "01-wireless-carplay-aa.hmgapi.zip" "$INC_EVENTS"
hasnt "incremental run skipped unchanged adb" "02-adb.hmgapi.zip" "$INC_EVENTS"
hasnt "incremental run skipped unchanged aa-dpi" "03-aa-dpi.hmgapi.zip" "$INC_EVENTS"
hasnt "incremental run skipped unchanged egmp-aa-ev" "04-egmp-aa-ev.hmgapi.zip" "$INC_EVENTS"
hasnt "incremental run skipped unchanged hmgapi-comfort" "05-hmgapi-comfort.hmgapi.zip" "$INC_EVENTS"
hasnt "incremental run skipped unchanged synesthesia" "06-synesthesia.hmgapi.zip" "$INC_EVENTS"
hasnt "incremental run skipped unchanged eq-engine" "07-eq-engine.hmgapi.zip" "$INC_EVENTS"
has "incremental run still executed single engine apply" "hmgapid engine apply --gear-unknown-ok" "$INC_EVENTS"
check "ProgressActivity result reports unchanged Core + 1 updated, 6 unchanged mods" \
    "HMG-API 2.0.0-alpha.8 (unchanged); 1 mod(s) updated, 6 unchanged." \
    "$(pv result)"

# Extra drop-in HMGAPI/updates/*.zip packages install automatically in the same single-pass run
: > "$USB/HMGAPI/updates/hmgapi-openlink-v0.3.21.zip"
: > "$USB/HMGAPI/updates/brake-indicator-gen5w-v0.10.7.zip"
: > "$T/events.log"
sh "$USB/NEMESIS.sh" >/dev/null
EXTRA_EVENTS=$(cat "$T/events.log")
has "drop-in hmgapi-openlink zip installed in same pass" "hmgapi-openlink-v0.3.21.zip" "$EXTRA_EVENTS"
has "drop-in brake-indicator-gen5w zip installed in same pass" "brake-indicator-gen5w-v0.10.7.zip" "$EXTRA_EVENTS"
rm -f "$USB/HMGAPI/updates/hmgapi-openlink-v0.3.21.zip" "$USB/HMGAPI/updates/brake-indicator-gen5w-v0.10.7.zip"

# FORCE_REINSTALL overrides incremental skips
: > "$USB/HMGAPI/FORCE_REINSTALL"
: > "$T/events.log"
sh "$USB/NEMESIS.sh" >/dev/null
FORCE_EVENTS=$(cat "$T/events.log")
has "FORCE_REINSTALL forces Core update" "packages/hmgapi.zip" "$FORCE_EVENTS"
has "FORCE_REINSTALL forces all 7 mods to reinstall" "07-eq-engine.hmgapi.zip" "$FORCE_EVENTS"
rm -f "$USB/HMGAPI/FORCE_REINSTALL"

exit "$fail"
