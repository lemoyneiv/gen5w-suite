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

# Stub USB files and head-unit binaries (nemesis, hmgapid, getprop, pm, am, reboot, sync)
: > "$USB/packages/hmgapi.zip"
for m in 01-wireless-carplay-aa 02-adb 03-aa-dpi 04-egmp-aa-ev 05-hmgapi-comfort 06-light-vibes 07-eq-engine; do
    : > "$USB/HMGAPI/updates/$m.hmgapi.zip"
done

BIN="$T/bin"
mkdir -p "$BIN"

cat > "$R/system/xbin/nemesis" <<EOF
#!/bin/sh
echo "nemesis [force=\${HMGAPI_FORCE:-unset}] \$*" >> "$T/events.log"
echo "nemesis-env [with_nemesis=\${HMGAPI_WITH_NEMESIS:-unset}] \$1" >> "$T/events.log"
if [ "\$1" = "uninstall" ]; then
    shift
    [ "\$1" = "--force" ] && shift
    rm -rf "$R/data/nemesis/apps/\$1"
    # Standalone eqengine postun.sh deletes /data/eqengine on uninstall: simulate that wipe!
    [ "\$1" = "eqengine" ] && rm -rf "$R/data/eqengine"
fi
exit 0
EOF
chmod 755 "$R/system/xbin/nemesis"

cat > "$R/system/bin/hmgapid" <<EOF
#!/bin/sh
echo "hmgapid \$*" >> "$T/events.log"
exit 0
EOF
chmod 755 "$R/system/bin/hmgapid"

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
cat > "$BIN/am" <<'EOF'
#!/bin/sh
exit 0
EOF
chmod 755 "$BIN/getprop" "$BIN/setprop" "$BIN/pm" "$BIN/am"

mkdir -p "$R/data/hmgapi/public" "$R/data/hmgapi/hook" "$R/data/hmgapi/mods/brake-indicator-gen5w" "$R/dev"
: > "$R/data/hmgapi/HmgApi.apk"
: > "$R/data/hmgapi/public/HmgApi.apk"
echo 4 > "$R/data/hmgapi/hook/starts"
: > "$R/data/hmgapi/hook/disable"

# Rewrite absolute /data, /system, and /dev/eqengine paths in a test copy of usb/NEMESIS.sh to point into $R
sed -e "s|^export PATH=.*|export PATH=$BIN:/usr/bin:/bin|" \
    -e "s|/data/|$R/data/|g" \
    -e "s|/system/|$R/system/|g" \
    -e "s|/dev/eqengine|$R/dev/eqengine|g" \
    "$HERE/usb/NEMESIS.sh" > "$USB/NEMESIS.sh"
chmod 755 "$USB/NEMESIS.sh"

sh "$USB/NEMESIS.sh" >/dev/null

EVENTS=$(cat "$T/events.log")
hasnt "usb/NEMESIS.sh does NOT export global HMGAPI_FORCE=1" "[force=1]" "$EVENTS"
has "uninstalled HMG Leafia Plus (wireless.carplay.aa)" "nemesis [force=unset] uninstall wireless.carplay.aa" "$EVENTS"
has "uninstalled carplay.wifi.audio" "nemesis [force=unset] uninstall carplay.wifi.audio" "$EVENTS"
has "uninstalled leafia.custom by id" "nemesis [force=unset] uninstall leafia.custom" "$EVENTS"
has "uninstalled evergreen.tweaks by id" "nemesis [force=unset] uninstall evergreen.tweaks" "$EVENTS"
has "uninstalled old.projection.helper by Evergreen name" "nemesis [force=unset] uninstall old.projection.helper" "$EVENTS"
has "uninstalled enhanced.projection" "nemesis [force=unset] uninstall enhanced.projection" "$EVENTS"
has "uninstalled standalone eqengine NEMESIS package" "nemesis [force=unset] uninstall eqengine" "$EVENTS"
has "uninstalled standalone comfort.gen5w NEMESIS package" "nemesis [force=unset] uninstall comfort.gen5w" "$EVENTS"
has "uninstalled orphaned standalone com.eqengine.app APK" "pm-uninstall com.eqengine.app" "$EVENTS"
hasnt "did NOT uninstall hmgapi core" "nemesis [force=unset] uninstall hmgapi " "$EVENTS"
hasnt "did NOT uninstall hmgapi.wireless-carplay-aa" "nemesis [force=unset] uninstall hmgapi.wireless-carplay-aa" "$EVENTS"
hasnt "did NOT uninstall unrelated.utility" "nemesis [force=unset] uninstall unrelated.utility" "$EVENTS"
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
has "installed 06-light-vibes.hmgapi.zip" "06-light-vibes.hmgapi.zip" "$EVENTS"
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

# Simulate owner turning mobile data and BLE OFF in HMG-API Settings, then re-running NEMESIS.sh
: > "$T/events.log"
printf '{"updates": false}\n' > "$R/data/hmgapi/settings/hmgapi.json"
sh "$USB/NEMESIS.sh" >/dev/null
check "owner mobile-data opt-out preserved across subsequent suite installs" \
    '{"updates": false}' \
    "$(cat "$R/data/hmgapi/settings/hmgapi.json")"
hasnt "owner BLE opt-out preserved across subsequent suite installs" "hmgapid allow ble on" "$(cat "$T/events.log")"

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

exit "$fail"
