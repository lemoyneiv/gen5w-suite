# Gen5W Unified HMG-API Suite (US Hyundai Ioniq 5 — `260507` & `260903`)

Conflict-free, single-USB HMG-API suite built for **US Hyundai Ioniq 5** (`NEEV`, `NEEV23`, `NEEV23SE`) head units running **firmware `260507` or `260903`** with **NEMESIS (`>= 1.16`)** installed.

Mods that are unmodified upstream (`adb` and `egmp-aa-ev`) are bundled using their **official upstream-signed release archives** so they retain author-key continuity with the NEMESIS Package Store and HMG-API Community Catalogue, while custom/patched mods (`wireless-carplay-aa`, `hmgapi-comfort`, `synesthesia`, `eq-engine`, `aa-dpi`) are signed with `lemoyneiv` (`5aa22839-7070-8177-9660-14941b7463c5`).

---

## Included Components

| Order | Component | Version | Authors | Source & Key Details |
|---:|---|---|---|---|
| Core | **[`lemoyneiv/HMG-API`](https://github.com/lemoyneiv/HMG-API)** | `2.0.0-alpha.8` | `VysseCodes`, `lemoyneiv` | Built on upstream `Open-HMG/HMG-API` **`release/2.0`** (`fa38a0b2` + `ffeca8f7` `/system/priv-app` `SystemUI` `verify-map` fix + `#585` stale `.hmgapi-write-test-$$` cleanup before `set -C` — 2.0 canonical hook-point catalogue & 1.x alias compat `#524`, 54 name-set car maps `#551`, `BaseState` `#528`, `ParkGate` `#433`, protected process/hook ceilings `#431`/`#531`, `#293` `ModeManager`/`MicomAudioManager`/read-only `IPgsService` points) + **full `645/646` Ioniq 5 USA `260507` hook-point parity** + bounded streaming `Report.java` Car Report writer, integrated with **`Open-HMG/HMG-API#173`** (`9185b888` + `2.0.0-alpha.8` **`0x0B` (`ACL Connection Already Exists`) orphaned LE controller handle recovery via `HCI_LE_Read_Channel_Map (0x2015)` + `ACTION_SHUTDOWN` clean BLE link disconnect**: BLE Central/GATT, `Settings → Vehicle → Bluetooth LE (testing)` owner switch, `0x1001` `CONTROLLER` Car Report probe, stock KitKat Bluedroid `0x3DBFFFFFFFFFFFFF` / `0x1DBFFFFFFFFFFFFF` event masks & `Marvell` `0x0048`), **`Open-HMG/HMG-API#303`** (`d172625a`), **`Open-HMG/HMG-API#304`**, **`WifiManager` Home Wi-Fi (`HomeWifiDaemon`, passive ARP/gateway dead-link watchdog with bounded link recovery, bounded `45 s` remote-start `ENTRY_GRACE` for locked `delay_mode`/`system_ready` with `ignOn && !charging`, deferred-AP SoftAP disable on silent reboot, ADM-exit watchdog, Self-Polled Scan Reconnect, Mid-Charge Keep-Awake Resiliency, HSCAN EVSE Plug Detection, `WIFI_SLEEP_POLICY_NEVER`, Flight Log, Live Park Scan & per-mod Mobile Data UI switches)** + **`1 s` cold-boot `sys.boot_completed` poll & out-of-Park `startup_notice dismiss` with `4.1 s` confirmation burst** + **KitKat `ndc` `" "` `<domains>` quoting, QMI RIL `/32` `rmnet0` carrier DNS restoration + `/data/hmgapi/public/cell-dns.txt` & `ip rule 904` (`from <wlanIp>/32 table 95`)** + `netd` `clearifaceforuidrange` live `allow_cellular` DNS unlock + `BtStandby` / `BtcmFastConnect` / `wake.sh`, `AudioManager` / `ContextWrapper` / `Activity` focus & lifecycle hook points, `egmp-aa-ev <= 0.8.4` `androidauto.SensorSource.shutdown` observe compatibility, the 5 `NavigationCluster` trap-frame points + `Cluster.turnList` empty-array guard, `HmgApi.apk` `versionCode="54"` upgrade fix, and `hmgapid` `rgid == egid` `AT_SECURE=0` child `app_process` fix |
| `01` | **[`wireless-carplay-aa`](https://github.com/lemoyneiv/hmgapi-wireless-cp-aa)** | `2.2.22` | `VysseCodes`, `lemoyneiv` | Built on [`feat/aa-compass`](https://github.com/lemoyneiv/hmgapi-wireless-cp-aa/tree/feat/aa-compass) (`f6a2be4e`, on `Open-HMG` `v2.2.0-rc.9` + `#105` UTF-8 AA road-text truncation fix) integrated with **`Open-HMG/hmgapi-wireless-cp-aa#56`** (`13dda67`: startup/connect `FocusGuard` / `FocusPolicy` with driver Bluetooth Audio pick latch across handshake, 60 s last-`connecting` clock refresh, pre-connect `"aborted"` broadcast, `#293` hook points, canonical HMG-API `2.0` hook-point names with zero deprecation warnings, and `handleBtDriverOpen` diagnostic log) + **restored mid-session same-phone AVRCP focus guard** (`IPPManager` + wireless AA MAC dual-phone check blocking `AutoTransForm` `Mode 54` steals on AA media app switches such as YouTube Music → Castbox while preserving passenger dual-phone A2DP and explicit driver BT Audio selection with automatic re-arm on return to AA/CarPlay): **Cluster Blue Light Filter During Phone Projection (`ClusterBluelight` — preserves Display Settings level 1–9 automatic/scheduled blue light filter on the instrument cluster while AA or CarPlay has focus, live `cluster_bluelight` toggle)**, **Android Auto Car Compass (`AaCompass` — direct `androidauto.SensorSource.reportLocation` stationary GPS stamping + `MainActivity.onResume` foreground compass warmup burst)**, **Live Experimental Lane Centering (`tbt_center_lanes`)**, **TBT & Cluster Compass Overhaul** (`NaviBridge`, `AaNavState`, dynamic native cluster & AR HUD intersection scenes, `Wifi.projectionAp()`), **Quick-Stop Wireless Reconnect & Clean Parked Teardown (`ParkSession`: self-contained RAM-only per-boot `ByeByeRequest(1)` / `disconnectCarPlay()` + Home Wi-Fi / Parked Keep-Awake `Bridge` SoftAP guard)**, `Keyframes` CarPlay freeze IDR recovery (`picture`), and PR `#28` (`wifi_direct` opt-in toggle) |
| `02` | **[`adb`](https://github.com/Open-HMG/hmgapi-adb)** | `1.0.1` | `VysseCodes` *(official release)* | Unmodified official `Open-HMG/hmgapi-adb` release archive (`7251ce71-…`); `NEMESIS.sh` seeds `/data/hmgapi/settings/adb.json` (`{"usb": false}`) when absent so USB flash drives and wired CarPlay/Android Auto keep working out of the box while turning off the Engineering Mode `eth0` subnet conflict |
| `03` | **`aa-dpi`** | `0.3.0` | `eliotwass`, `AwsomeFox`, `lemoyneiv` | Upgraded to `eliotwass/hmg-aa-dpi` `0.3.0`: target **200 DPI**, **tap/scroll limit off** (`tap_limit: false`), **60 fps** video window (`video_window: 6`), `nemesis_conflicts: ["aa.dpi"]` |
| `04` | **[`egmp-aa-ev`](https://github.com/AwsomeFox/egmp-aa-ev-hmg-api)** | `0.8.4` | `willemcvu`, `AwsomeFox` *(official release)* | Unmodified official `AwsomeFox/egmp-aa-ev-hmg-api` release archive (`839375d3-…`); Google Maps EV routing over Android Auto (live SoC, range, log-free curve learning, direct USB logs, automatic DC fast-charger battery preconditioning, metric/imperial settings) |
| `05` | **[`hmgapi-comfort`](https://github.com/lemoyneiv/hmgapi-comfort)** | `1.2.3` | `lemoyneiv` *(standalone repo)* | **Dual-mode HMG-API + standalone NEMESIS (`comfort.gen5w`) mod** replacing both `hkmc-coldstart-heat` and `hkmc-factory82` (`.hmgapi.zip` packaging, `verify-mod-release.py` check, HMG-API 2.0 parity in dual-mode NEMESIS scripts): dedicated `WelcomeDaemon` (`user=system, start=android`) for instant cold-boot & QuickBoot STR welcome screen dismissal (zero cold-boot floor delay + out-of-Park quick-shift dismissal parity on both HMG-API and standalone NEMESIS, preserving `startup_notice` quota across Bluelink Remote Climate preconditioning) + standalone NEMESIS private `dexopt` cache & `uid=system` startup fix + `12 s` cold-boot AA/CarPlay projection runway + zero-IPC parked standby dormancy + native Metric (`°C`) & Imperial (`°F`) support + 3-tier cold heating + 3-tier warm seat ventilation + independent wheel threshold + passenger/rear policies + widescreen **Material 3** Day/Night control center |
| `06` | **[`synesthesia`](https://github.com/lemoyneiv/hmgapi-synesthesia)** | `0.9.4` | `lemoyneiv`, `Kyle (dibble9012)` | Rebranded successor to **Light Vibes** (automatic vault, `original_light`, & clean NEMESIS `hmgapi.light-vibes` migration on upgrade): music- & speed-reactive Gen5W ambient lighting (`synesthesiad` static ARMv7 + `Synesthesia.apk` Material 3 preset studio, `3 s` post-restore base-color reread cooldown blocking beat-color overwrites on rapid `music quiet → music started` track bounces, logo-tap color-accurate USB screenshot capture, Niro EV `sg2ev_us` support, EQ Engine 48 kHz hold & `1.5 s` sample-rate stability guards, idempotent loopback writes, and dormant startup check skipping `LampHelper` on silent parked wakes) |
| `07` | **[`eq-engine`](https://github.com/alexkozler/Gen5W-EQ-Engine)** | `0.8.8` | `alexkozler`, `lemoyneiv` | Hardened HMG-API `2.0` integration of **Gen5W-EQ-Engine** (`87724f20`, `v0.8.8` — `AGPL-3.0-or-later`, slower clip guard, automatic Loudness preamp headroom, & `eqe_shot` display write-back screenshot helper): **native HMG-API `patches.json` `"add"` + `"effects"` registration** (`/system/lib/soundfx/libeqengine.so` + `/system/etc/audio_effects.conf` with `FxProbe` load check & `audioguard`, eliminating the ~3 s boot-time `mediaserver` bind-mount race completely while preserving automatic legacy `<=0.8.7` overlay unmounting on upgrade), **ISO 226 Loudness** (`VolumeWatch` live `IMicomAudioService` volume tracking), **Positional Sound** (per-seat speaker delay, balance & mid/side width), independent **EQ switch** & `2×` live spectrum analysis, **native Gen5W Home Screen app icon** + ★ button support, zero-data-loss migration from standalone NEMESIS `eqengine`, silent `delay_mode`/`adm`/`off` & early-boot TCU parked wake dormancy, **immediate `EqService` + `48 kHz` keeper launch & `RESUME_KICK` on `power=on` (`RESUME_DELAY` gated strictly on `SVC_STARTED=1` so cold/remote-start first launch starts immediately)** (`-Djava.library.path` `AT_SECURE` resilience + `8 s` `IDLE_AFTER` retry), `tmpfs` `/dev/eqengine` zero-flash-wear IPC, 10-band graphic / 20-band parametric EQ, CarPlay TinyALSA EQ, VHQ sinc resampler, & lossless `48 kHz` `I2S_3` output |

---

## One-Tap USB Installation (Recommended)

Assumes **NEMESIS (`>= 1.16`)** is already installed on the head unit:

1. Format a USB flash drive as **FAT32** (MBR).
2. Extract **`dist/gen5w-suite-v1.1.45-usb.zip`** directly to the **root** of the USB drive so `NEMESIS.data`, `NEMESIS.sh`, `packages/`, and `HMGAPI/` sit at the top level. *(Tip: You can also extract extra `*-hmgapi-usb.zip` packages such as `hmgapi-homeassistant` or `brake-indicator-gen5w` into `HMGAPI/updates/` on the same USB stick to install/update them automatically in the same single-reboot pass!)*
3. With the car powered on (`READY` or Utility Mode, **in Park (`P`)**) and the infotainment booted, insert the USB stick into the data USB port.
4. When NEMESIS asks to execute the USB item, tap **Yes** once and follow HMG-API 2.0's full-screen **12-step installation progress view** (`ProgressActivity` — fast incremental updates skip unchanged Core and suite mods automatically):
   - Automatically backs up any existing standalone **EQ Engine** presets (`/data/eqengine/settings/*`), **Comfort** settings (`/data/nemesis/apps/comfort.gen5w/state/settings.json`), and legacy **Light Vibes** presets/`original_light` into `/data/hmgapi/persist/synesthesia`, detects and uninstalls any old **Leafia** or **Evergreen** precursor packages/runtimes (`wireless.carplay.aa`, `carplay.wifi.audio`, `*leafia*`, `*evergreen*`, `/data/leafia/uninstall.sh`, `/data/evergreen/uninstall.sh`) plus conflicting standalone NEMESIS packages (`aa.dpi`, `aa.ev.model`, `coldstart.heat`, `comfort.gen5w`, `local.hkmc.factory82`, `wireless.projection`, `enhanced.projection`, `projection.tbt`, `adb.tcp`, `light.vibes`, `eqengine`, `ambient.sound`) and restores their stock backups first.
   - Installs or updates **HMG-API Core `2.0.0-alpha.8`** incrementally (verified against `stock.txt` with `app_process.real` LivePatch & `ParkGate` protection, upgrading `HmgApi.apk` `versionCode="54"` cleanly without premature reboot prompts) and explicitly resets `/data/hmgapi/hook/starts` so hooks recover cleanly even if the 3-strike Zygote boot guard previously tripped.
   - Enables and verifies the car's hook map (`260507` + `260903`, both with `645/646` points mapped), ensures `block_ambient_light` is `off`, pre-grants owner permissions for comfort and EV preconditioning vehicle commands, and seeds **Settings → Vehicle → Bluetooth LE (testing)** (`allow ble`) `on` once (preserving any subsequent owner toggle).
   - Seeds `/data/hmgapi/settings/adb.json` (`{"usb": false}`) when absent, installs changed signed mods in dependency order (plus any extra drop-in `HMGAPI/updates/*.zip` packages on the stick, skipping already up-to-date suite mods while preserving existing `/data/hmgapi/settings/*.json` across per-mod author-key migrations and restoring migrated EQ Engine presets, while setting `aa-dpi` to `200 DPI` + `tap_limit: false` + `60 fps`), and non-destructively seeds `"hmgapi-openlink"` (plus `"brake-indicator-gen5w"` when installed) into `/data/hmgapi/settings/hmgapi.json` `overrides.allow_cellular` once (toggleable live anytime in **HMG-API → Settings → Home Wi-Fi → Mobile data**).
   - Runs **`hmgapid engine apply --gear-unknown-ok` once** (still refusing if the car is out of `P`), installs companion APKs (`Comfort.apk`, `Synesthesia.apk`, `EQEngine.apk`, and any extra mod APKs), syncs **NEMESIS Manager → My Packages**, and enables **Restart now** only after all 12 steps complete.
5. **Restart the head unit once** (tap **Restart now** on the completed progress screen, pinhole reset, or power cycle while in `P`) to activate all Zygote hooks and mods.

### Optional Flag Files on the USB Stick (`HMGAPI/`)

| File on USB | Effect |
|---|---|
| `HMGAPI/FORCE_REINSTALL` | Forces a full reinstall of HMG-API Core, hook-map verification, and all 7 suite mods even when already up to date |
| `HMGAPI/RESET_SETTINGS` | Resets all 7 suite mods, EQ Engine presets, and OpenLink cellular allowlist seeding back to suite defaults during install |
| `HMGAPI/ENABLE_ALL` | Re-enables any mod that was previously toggled off |
| `HMGAPI/AUTO_REBOOT` | Automatically reboots the head unit 2 seconds after a successful install (in `P`) |
| `HMGAPI/suite-install.log` | Written back to the USB stick automatically at the end of installation (alongside `HMGAPI/install.log`) |

### Other Generated USB Layouts

- **`dist/gen5w-suite-v1.1.45-nemesis-store-usb.zip`**: Interactive NEMESIS `type=list` stick — opens **NEMESIS Manager → Package Store → USB** so packages can be inspected or installed one by one.
- **`dist/gen5w-suite-v1.1.45-hmgapi-updates-usb.zip`**: Contains `HMGAPI/updates/*.hmgapi.zip` for updating individual mods from inside the **HMG-API** app.

---

## Standalone Packages (`Comfort`, `Synesthesia` & `EQ Engine`)

**Comfort & Startup** has its own dedicated standalone repository at **[`lemoyneiv/hmgapi-comfort`](https://github.com/lemoyneiv/hmgapi-comfort)** (adaptive dual-mode package working standalone on NEMESIS `1.16+` or on `Open-HMG/HMG-API` `>= 1.1.0`), **Synesthesia** lives at **[`lemoyneiv/hmgapi-synesthesia`](https://github.com/lemoyneiv/hmgapi-synesthesia)**, and the **Home Screen Tile Manager** has moved out of HMG-API Core into its own standalone repository at **[`lemoyneiv/hmgapi-tile-manager`](https://github.com/lemoyneiv/hmgapi-tile-manager)**. `./build-suite.sh` also outputs ready-to-share standalone archives in **`dist/standalone/`**:

| App | One-Tap NEMESIS USB Stick | HMG-API Updates USB Stick | Direct HMG-API / NEMESIS Store Package |
|---|---|---|---|
| **[Comfort (`1.2.3`)](https://github.com/lemoyneiv/hmgapi-comfort)** | `hmgapi-comfort-v1.2.3-nemesis-usb.zip` | `hmgapi-comfort-v1.2.3-hmgapi-usb.zip` | `hmgapi-comfort-v1.2.3.hmgapi.zip` / `-nemesis-package.zip` |
| **[Synesthesia (`0.9.4`)](https://github.com/lemoyneiv/hmgapi-synesthesia)** | `synesthesia-v0.9.4-nemesis-usb.zip` | `synesthesia-v0.9.4-hmgapi-usb.zip` | `synesthesia-v0.9.4.hmgapi.zip` / `-nemesis-package.zip` |
| **[EQ Engine (`0.8.8`)](https://github.com/alexkozler/Gen5W-EQ-Engine)** | `eq-engine-v0.8.8-nemesis-usb.zip` | `eq-engine-v0.8.8-hmgapi-usb.zip` | `eq-engine-v0.8.8.hmgapi.zip` / `-nemesis-package.zip` |

- **Via NEMESIS USB**: Extract `*-nemesis-usb.zip` to the root of a FAT32 USB drive (`NEMESIS.data` and `packages/` at root), insert into the car's data USB port, and accept the NEMESIS install prompt.
- **Via HMG-API App USB**: Extract `*-hmgapi-usb.zip` to the root of a FAT32 USB drive (`HMGAPI/updates/*.zip` at root), open **HMG-API → Mods → Install from USB**, and apply.
- **Stock HMG-API Notes**:
  - On stock upstream `Open-HMG/HMG-API`, HMG-API prompts once to trust author key `lemoyneiv` (`5aa22839-7070-8177-9660-14941b7463c5`) during install.
  - For **Comfort**, enable the owner permission toggles (`startup_notice`, `seat_heat`, `seat_vent`, `wheel_heat`) under **HMG-API → Permissions** after installing on HMG-API (pure standalone NEMESIS requires no HMG-API setup). Comfort automatically detects when the standalone **Home Screen Tile Manager** (`dev.lemoyne.tiles`) is installed and opens it directly, or hides the shortcut button when Tile Manager is not installed.
  - For **Synesthesia**, ensure **Block ambient light changes** is **off** under **HMG-API → Permissions** so `synesthesiad` can drive the cabin LEDs.

---

## Building & Running All Tests From Source

### Prerequisites

- Linux or macOS with JDK 17+, Python 3.10+ (`numpy` + `zig` or `pip install ziglang` for `synesthesia`), `clang` + `lld` (for `libleafiaaac.so` & `lpatch`), `zip`/`unzip`, and Android SDK (`platforms;android-19` and `build-tools`).
- Sibling checkout of [`lemoyneiv/HMG-API`](https://github.com/lemoyneiv/HMG-API) at `../HMG-API` (or set `HMGAPI=/path/to/HMG-API`).
- Persistent signing keys in `~/.hmgapi/` (or set `HMGAPI_KEY=/path/to/author.key`).

### Build Command

```sh
./build-suite.sh
```

`build-suite.sh` runs:
1. `patches/prepare-mods.py` and `patches/prepare_eq_engine.py` on clean pinned checkouts of `wireless-carplay-aa`, `aa-dpi`, `hmgapi-synesthesia` (`0.9.4`), and `Gen5W-EQ-Engine` (`0.8.8`), while SHA-256 and ECDSA-signature verifying the official upstream releases of `Open-HMG/hmgapi-adb` (`1.0.1`) and `AwsomeFox/egmp-aa-ev-hmg-api` (`0.8.4`), and building & testing `hmgapi-comfort` (`1.2.3`) from source against the stock upstream `Open-HMG/HMG-API` `1.1.0` SDK.
2. Offline hook-point & floor checks (`check-points.py`) against the `2.0.0-alpha.8` SDK catalogue.
3. Unit & engine tests for every built mod (`CpTurnsTest`, `AaTurnsTest`, `AaNavStateTest`, `AaText`, `AaSupportTest`, `CeevRecipeTest`, `KeyframesTest`, `FocusPolicyTest`, `leafiaaac_test`, `ioniq6/integration.py`, `DpiTest`, `ComfortPolicyTest` + `hmgapi-comfort/test.sh`, `synesthesia` `test_lamp` + `ReportTest` + beat/preset DSP analysis, and `eq-engine` ASan/UBSan `host_test`, `vhq`, `cpwtest`, `tests/shot`, `tests/boot`, & `test-hmgapi.sh`).
4. Gen5W KitKat toolbox shell verification (`check-scripts.sh`) on every head-unit script (`usb/NEMESIS.sh`, `open.sh`, `svc/start.sh`, `lights.sh`, `offload.sh`, `bin/boot.sh`, `bin/act.sh`).
5. Multi-mod & standalone integration verification (`tools/integration-test.sh`) installing and applying all 7 mods simultaneously on simulated US Ioniq 5 `260507` and `260903` units (`NEEV`, `NEEV23`, `NEEV23SE`), verifying `WelcomeDaemon`, TBT trap-frame hooks & `wifi.projection` boot keeper, `ParkSession` `car_events`, `eq-engine` Home Screen tile, native `/system/lib/soundfx/libeqengine.so` + `/system/etc/audio_effects.conf` merge, & early boot service, cellular isolation + `hmgapi-openlink` allowlist behavior, byte-identical stock restoration, and standalone `Comfort` / `Synesthesia` / `EQ Engine` installs on clean head-unit fixtures.

---

## Repository Layout

- [`build-suite.sh`](build-suite.sh) — Master build, test, signing, official upstream verification, integration-test, standalone packaging, and USB packaging script
- [`patches/prepare-mods.py`](patches/prepare-mods.py), [`patches/prepare_eq_engine.py`](patches/prepare_eq_engine.py) — Deterministic patchers for `wireless-carplay-aa`, `aa-dpi`, `hmgapi-synesthesia`, and `Gen5W-EQ-Engine`
- [`patches/wireless-focus/`](patches/wireless-focus/) — Projection vs. Bluetooth Audio focus arbitrator + quick-stop wireless session teardown/reconnect (`FocusPolicy.java`, `FocusGuard.java`, `ParkSession.java`, `FocusPolicyTest.java`)
- [`patches/wireless-picture/`](patches/wireless-picture/) — CarPlay video decoder freeze IDR recovery (`Keyframes.java`, `KeyframesTest.java`)
- [`usb/NEMESIS.data`](usb/NEMESIS.data), [`usb/NEMESIS.sh`](usb/NEMESIS.sh) — One-tap NEMESIS USB installer
- [`tools/installer-test.sh`](tools/installer-test.sh) — Off-car unit test for Leafia/Evergreen precursor cleanup, legacy `light-vibes` → `synesthesia` migration, standalone `eqengine` preset migration, `HmgApi.apk` fallback, Zygote boot-guard recovery, `adb.json` & `hmgapi-openlink` cellular seeding, per-mod author UUID migration, `aa-dpi` settings migration, and KitKat shell verification
- [`tools/integration-test.sh`](tools/integration-test.sh) — Multi-mod `260507` + `260903` integration, standalone mod verification, & stock-restore test suite

## License

GNU Affero General Public License v3.0 (`AGPL-3.0`). See [`LICENSE`](LICENSE).
