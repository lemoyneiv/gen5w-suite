package hmgapi.mods.wireless;

/**
 * Host unit tests for FocusPolicy covering startup race arbitration and all
 * mid-session non-interference guarantees:
 *  1. Idle: Bluetooth Audio focus and UI work normally when no projection is starting.
 *  2. Wireless handshake ("connecting"): declines BT Audio media focus & self-launches,
 *     never blocks HFP voice-call or ring streams, and expires after 15 s (or immediately on "aborted").
 *  3. Cold-boot race: BT Audio grabbed Mode 54 / MICOM 14 before projection connected ->
 *     projection reclaims once via DIPO_CUSTOM_SHORTCUT / GPM_CUSTOM_SHORTCUT.
 *  4. Driver picks Bluetooth Audio during an active session (Review #1):
 *     - Once projection has reached foreground (115/116), after the one-shot startup
 *       reclaim, or after the 8 s startup window, opening BT Audio never schedules a
 *       reclaim and immediately ends any remaining startup window so audio plays right away.
 *  5. Passenger phone streams over Bluetooth Audio during an active session (Review #2):
 *     - After the 8 s startup window, requestAudioFocus is never blocked while CarPlay/AA stays up.
 *  6. Camera deferral (Smaller #2): PGS camera flags (reverse / DRVM / front view) and
 *     explicit Gen5W camera packages defer startup reclaim (even past 8 s during a long
 *     backup maneuver) and reclaim once the camera closes; arbitrary ".camera" substrings
 *     do not falsely match unrelated apps.
 *  7. Non-BT sources (FM/AM/SiriusXM/USB) are never hijacked at startup.
 */
public final class FocusPolicyTest {
    private static int passed;

    private static void check(String name, boolean cond) {
        if (!cond) throw new AssertionError("FAILED: " + name);
        passed++;
    }

    public static void main(String[] args) {
        // 1. Idle: BT Audio focus & UI allowed when no projection is connecting
        FocusPolicy p = new FocusPolicy();
        check("idle allows 4-arg mode 54", !p.shouldBlockBtAudioFocus(3, FocusPolicy.MODE_BT_AUDIO, 1000L));
        check("idle allows 3-arg mode 0", !p.shouldBlockBtAudioFocus(3, 0, 1000L));
        check("idle allows MusicActivity", !p.shouldBlockBtActivityLaunch(FocusPolicy.PKG_BTAUDIO, 1000L));
        check("idle does not reclaim",
                p.decideReclaim(false, false, FocusPolicy.MODE_BT_AUDIO, FocusPolicy.MICOM_BT_AUDIO, false, FocusPolicy.PKG_BTAUDIO, 1000L)
                        == FocusPolicy.ACTION_NONE);

        // 2. Wireless CarPlay handshake ("connecting"): yields held BT focus, blocks startup retries, expires after 15 s
        p = new FocusPolicy();
        check("connecting tells BT to yield", p.onProjectionEvent(FocusPolicy.SOURCE_CARPLAY, "connecting", 2000L));
        check("handshake blocks mode 54", p.shouldBlockBtAudioFocus(3, FocusPolicy.MODE_BT_AUDIO, 5000L));
        check("handshake blocks 3-arg mode 0", p.shouldBlockBtAudioFocus(3, 0, 5000L));
        check("handshake blocks BT self-launch", p.shouldBlockBtActivityLaunch(FocusPolicy.PKG_BTAUDIO, 5000L));
        check("handshake allows external Settings launch", !p.shouldBlockBtActivityLaunch("com.android.btsettings", 5000L));
        check("handshake never blocks HFP voice call", !p.shouldBlockBtAudioFocus(FocusPolicy.STREAM_VOICE_CALL, FocusPolicy.MODE_BT_AUDIO, 5000L));
        check("handshake never blocks ring stream", !p.shouldBlockBtAudioFocus(FocusPolicy.STREAM_RING, 0, 5000L));
        check("handshake expires after 15 s if CarPlay disabled on phone",
                !p.shouldBlockBtAudioFocus(3, FocusPolicy.MODE_BT_AUDIO, 2000L + FocusPolicy.CONNECTING_LEASE_MS));

        // 3. Aborted SPP handshake releases immediately without waiting 15 s
        p = new FocusPolicy();
        p.onProjectionEvent(FocusPolicy.SOURCE_CARPLAY, "connecting", 2000L);
        check("aborted does not yank again", !p.onProjectionEvent(FocusPolicy.SOURCE_CARPLAY, "aborted", 4000L));
        check("aborted immediately unblocks BT Audio", !p.shouldBlockBtAudioFocus(3, FocusPolicy.MODE_BT_AUDIO, 4001L));

        // 4. Cold-boot race + PGS / explicit camera deferral (even across >8 s reverse maneuver) + one-shot reclaim
        p = new FocusPolicy();
        p.onProjectionEvent(FocusPolicy.SOURCE_CARPLAY, "connecting", 2500L);
        p.noteBtFocusPreempted();
        check("connected tells BT to yield", p.onProjectionEvent(FocusPolicy.SOURCE_CARPLAY, "connected", 7000L));
        check("PGS reverse camera defers CarPlay reclaim",
                p.decideReclaim(true, false, FocusPolicy.MODE_BT_AUDIO, FocusPolicy.MICOM_BT_AUDIO, true, "com.daudio.app.launcher", 7400L)
                        == FocusPolicy.ACTION_DEFER_CAMERA);
        check("explicit rearcamera package defers CarPlay reclaim",
                p.decideReclaim(true, false, FocusPolicy.MODE_BT_AUDIO, FocusPolicy.MICOM_BT_AUDIO, false, "com.hkmc.app.rearcamera", 10_000L)
                        == FocusPolicy.ACTION_DEFER_CAMERA);
        check("explicit AVM package extends defer past initial 8 s window while reversing",
                p.decideReclaim(true, false, FocusPolicy.MODE_NONE, -1, false, "com.daudio.app.avm", 15_500L)
                        == FocusPolicy.ACTION_DEFER_CAMERA);
        check("unrelated third-party .camera substring is not treated as car camera",
                !FocusPolicy.isCameraActive(false, "com.example.camera.helper"));
        int cpAct = p.decideReclaim(true, false, FocusPolicy.MODE_NONE, -1, false, "com.daudio.app.launcher", 16_500L);
        check("after camera closes, CarPlay reclaims preempted empty mode once", cpAct == FocusPolicy.ACTION_RECLAIM_CARPLAY);
        check("CarPlay shortcut matches DIPO_CUSTOM_SHORTCUT",
                FocusPolicy.SHORTCUT_CARPLAY.equals(FocusPolicy.shortcutForAction(cpAct)));
        check("second check does NOT reclaim again (one-shot per connect)",
                p.decideReclaim(true, false, FocusPolicy.MODE_BT_AUDIO, FocusPolicy.MICOM_BT_AUDIO, false, FocusPolicy.PKG_BTAUDIO, 18_000L)
                        == FocusPolicy.ACTION_NONE);

        // 5a. Driver picks Bluetooth Audio during wireless handshake (connecting at 0 s ->
        //     BT Audio picked at 4 s -> second connecting at 6 s -> connected at 9 s -> decideReclaim at 9.4 s):
        //     subsequent connecting/connected events for that session must NOT re-arm the lease,
        //     yield BT listeners, or reclaim focus (e.g. passenger phone streaming over BT).
        p = new FocusPolicy();
        check("handshake at 0 s arms connecting lease",
                p.onProjectionEvent(FocusPolicy.SOURCE_CARPLAY, "connecting", 0L));
        check("driver picking BT Audio at 4 s ends connecting lease",
                p.onBtScreenOpened(FocusPolicy.MODE_BT_AUDIO, false, FocusPolicy.PKG_BTAUDIO, 4000L)
                        && !p.shouldBlockBtAudioFocus(3, FocusPolicy.MODE_BT_AUDIO, 4000L));
        check("second connecting (session_created at 6 s) does NOT yield BT listeners or re-arm lease",
                !p.onProjectionEvent(FocusPolicy.SOURCE_CARPLAY, "connecting", 6000L)
                        && !p.shouldBlockBtAudioFocus(3, FocusPolicy.MODE_BT_AUDIO, 6500L));
        check("connected at 9 s does NOT yield BT listeners or open startup focus block",
                !p.onProjectionEvent(FocusPolicy.SOURCE_CARPLAY, "connected", 9000L)
                        && !p.shouldBlockBtAudioFocus(3, FocusPolicy.MODE_BT_AUDIO, 9100L)
                        && !p.hasPendingReclaim());
        check("decideReclaim at 9.4 s returns ACTION_NONE after handshake BT pick",
                p.decideReclaim(true, false, FocusPolicy.MODE_BT_AUDIO, FocusPolicy.MICOM_BT_AUDIO, false, FocusPolicy.PKG_BTAUDIO, 9400L)
                        == FocusPolicy.ACTION_NONE);
        p.onProjectionEvent(FocusPolicy.SOURCE_CARPLAY, "disconnected", 30_000L);
        check("disconnected clears handshake driver pick so next session reclaims normally",
                p.onProjectionEvent(FocusPolicy.SOURCE_CARPLAY, "connecting", 40_000L)
                        && p.shouldBlockBtAudioFocus(3, FocusPolicy.MODE_BT_AUDIO, 41_000L));

        // Stalled handshake that never sends aborted/disconnected: unconnected latch expires 60 s
        // after the last connecting event, whereas a slow handshake still emitting connecting
        // within 60 s refreshes the clock and keeps the driver's pick across connected:
        p = new FocusPolicy();
        p.onProjectionEvent(FocusPolicy.SOURCE_ANDROID_AUTO, "connecting", 0L);
        p.onBtScreenOpened(FocusPolicy.MODE_BT_AUDIO, false, FocusPolicy.PKG_BTAUDIO, 4000L);
        check("slow handshake: connecting at 50 s stays latched and refreshes last-connecting clock",
                !p.onProjectionEvent(FocusPolicy.SOURCE_ANDROID_AUTO, "connecting", 50_000L)
                        && !p.shouldBlockBtAudioFocus(3, FocusPolicy.MODE_BT_AUDIO, 50_100L));
        check("slow handshake: connected at 70 s (20 s after last connecting) keeps driver's BT pick",
                !p.onProjectionEvent(FocusPolicy.SOURCE_ANDROID_AUTO, "connected", 70_000L)
                        && !p.shouldBlockBtAudioFocus(3, FocusPolicy.MODE_BT_AUDIO, 70_100L)
                        && p.decideReclaim(false, true, FocusPolicy.MODE_BT_AUDIO, FocusPolicy.MICOM_BT_AUDIO, false, FocusPolicy.PKG_BTAUDIO, 70_400L)
                                == FocusPolicy.ACTION_NONE);

        p = new FocusPolicy();
        p.onProjectionEvent(FocusPolicy.SOURCE_ANDROID_AUTO, "connecting", 0L);
        p.onBtScreenOpened(FocusPolicy.MODE_BT_AUDIO, false, FocusPolicy.PKG_BTAUDIO, 4000L);
        check("stalled handshake: retry before 60 s stays latched",
                !p.onProjectionEvent(FocusPolicy.SOURCE_ANDROID_AUTO, "connecting", 30_000L));
        check("stalled handshake: retry at 600 s expires unconnected latch and arms guard",
                p.onProjectionEvent(FocusPolicy.SOURCE_ANDROID_AUTO, "connecting", 600_000L)
                        && p.shouldBlockBtAudioFocus(3, FocusPolicy.MODE_BT_AUDIO, 601_000L));
        check("stalled handshake: connected at 605 s reclaims normally",
                p.onProjectionEvent(FocusPolicy.SOURCE_ANDROID_AUTO, "connected", 605_000L)
                        && p.decideReclaim(false, true, FocusPolicy.MODE_BT_AUDIO, FocusPolicy.MICOM_BT_AUDIO, false, FocusPolicy.PKG_BTAUDIO, 605_400L)
                                == FocusPolicy.ACTION_RECLAIM_ANDROID_AUTO);

        // 5b. Driver picks Bluetooth Audio inside the startup window (3 s after connect, before
        //     reclaim fires) AND at 20 s after reversing out of a driveway (camera deferral):
        p = new FocusPolicy();
        p.onProjectionEvent(FocusPolicy.SOURCE_CARPLAY, "connected", 5000L);
        // Driver picks Bluetooth Audio 3 s after connect (t=8000 ms, while reclaimPending is still true!)
        check("driver picking BT Audio 3 s after connect ends startup window",
                p.onBtScreenOpened(FocusPolicy.MODE_BT_AUDIO, false, FocusPolicy.PKG_BTAUDIO, 8000L));
        check("driver picking BT Audio 3 s after connect immediately allows requestAudioFocus",
                !p.shouldBlockBtAudioFocus(3, FocusPolicy.MODE_BT_AUDIO, 8000L));
        check("driver picking BT Audio 3 s after connect cancels pending reclaim at 3.5 s",
                p.decideReclaim(true, false, FocusPolicy.MODE_BT_AUDIO, FocusPolicy.MICOM_BT_AUDIO, false, FocusPolicy.PKG_BTAUDIO, 8500L)
                        == FocusPolicy.ACTION_NONE);

        // Driveway reverse scenario: CarPlay connects while camera is up (stretching window to 60 s),
        // camera closes, and driver picks Bluetooth Audio at t=25 s (+20 s after connect)
        p = new FocusPolicy();
        p.onProjectionEvent(FocusPolicy.SOURCE_CARPLAY, "connected", 5000L);
        check("camera up at connect defers reclaim",
                p.decideReclaim(true, false, FocusPolicy.MODE_BT_AUDIO, FocusPolicy.MICOM_BT_AUDIO, true, "com.hkmc.app.rearcamera", 5400L)
                        == FocusPolicy.ACTION_DEFER_CAMERA);
        // While camera is still active, an incidental BT resume behind camera does NOT cancel camera deferral
        check("incidental resume while camera is active returns false and preserves pending camera-deferred reclaim",
                !p.onBtScreenOpened(FocusPolicy.MODE_BT_AUDIO, true, "com.hkmc.app.rearcamera", 6000L)
                        && p.hasPendingReclaim());
        // At +20 s (t=25_000 ms), camera has closed and driver picks Bluetooth Audio
        check("driver picking BT Audio at +20 s after camera closes ends deferred startup window",
                p.onBtScreenOpened(FocusPolicy.MODE_BT_AUDIO, false, FocusPolicy.PKG_BTAUDIO, 25_000L));
        check("driver picking BT Audio at +20 s after camera closes allows requestAudioFocus",
                !p.shouldBlockBtAudioFocus(3, FocusPolicy.MODE_BT_AUDIO, 25_000L));
        check("driver picking BT Audio at +20 s after camera closes is NOT switched back to CarPlay",
                p.decideReclaim(true, false, FocusPolicy.MODE_BT_AUDIO, FocusPolicy.MICOM_BT_AUDIO, false, FocusPolicy.PKG_BTAUDIO, 25_500L)
                        == FocusPolicy.ACTION_NONE);

        // Also cover CarPlay already in foreground (mode 115) followed by driver opening BT Audio
        p = new FocusPolicy();
        p.onProjectionEvent(FocusPolicy.SOURCE_CARPLAY, "connected", 5000L);
        check("no reclaim needed when CarPlay is already in foreground (mode 115)",
                p.decideReclaim(true, false, FocusPolicy.MODE_CARPLAY, -1, false, "com.daudio.app.dipo", 5400L)
                        == FocusPolicy.ACTION_NONE);
        p.onBtScreenOpened(FocusPolicy.MODE_BT_AUDIO, false, FocusPolicy.PKG_BTAUDIO, 7000L);
        check("driver opening BT Audio after CarPlay foreground unblocks focus within 8 s",
                !p.shouldBlockBtAudioFocus(3, FocusPolicy.MODE_BT_AUDIO, 7050L));

        // 6. Review #2: Passenger's phone streams over Bluetooth Audio during an active AA session,
        //    while same-phone mid-session AVRCP steals (e.g. YouTube Music -> Castbox inside AA) are blocked
        p = new FocusPolicy();
        p.onProjectionEvent(FocusPolicy.SOURCE_ANDROID_AUTO, "connected", 8000L);
        int aaAct = p.decideReclaim(false, true, FocusPolicy.MODE_BT_AUDIO, FocusPolicy.MICOM_BT_AUDIO, false, "com.daudio.app.launcher", 8400L);
        check("Android Auto reclaims boot ModeType 54 once", aaAct == FocusPolicy.ACTION_RECLAIM_ANDROID_AUTO);
        check("Android Auto shortcut matches GPM_CUSTOM_SHORTCUT",
                FocusPolicy.SHORTCUT_ANDROID_AUTO.equals(FocusPolicy.shortcutForAction(aaAct)));
        check("startup window still guards immediate post-connect AVRCP bounce at +2 s",
                p.shouldBlockBtAudioFocus(3, FocusPolicy.MODE_BT_AUDIO, false, 10_000L));
        check("after 8 s startup window, passenger phone Bluetooth streaming is allowed while AA stays connected",
                !p.shouldBlockBtAudioFocus(3, FocusPolicy.MODE_BT_AUDIO, true, 8000L + FocusPolicy.CONNECT_WINDOW_MS));
        check("after 8 s startup window, same-phone AVRCP focus steal is STILL blocked while AA stays connected",
                p.shouldBlockBtAudioFocus(3, FocusPolicy.MODE_BT_AUDIO, false, 8000L + FocusPolicy.CONNECT_WINDOW_MS));
        check("duplicate connecting signal while AA is already up does NOT re-block passenger BT Audio",
                !p.onProjectionEvent(FocusPolicy.SOURCE_ANDROID_AUTO, "connecting", 30_000L)
                        && !p.shouldBlockBtAudioFocus(3, FocusPolicy.MODE_BT_AUDIO, true, 30_500L));

        // 7. FM/AM/SiriusXM Radio preservation: never hijack Radio even if BT focus was preempted earlier
        p = new FocusPolicy();
        p.onProjectionEvent(FocusPolicy.SOURCE_ANDROID_AUTO, "connecting", 2500L);
        p.noteBtFocusPreempted();
        p.onProjectionEvent(FocusPolicy.SOURCE_ANDROID_AUTO, "connected", 8000L);
        check("FM Radio (mode 11, micom 1) is NOT hijacked by Android Auto",
                p.decideReclaim(false, true, 11, 1, false, "com.daudio.app.launcher", 8400L) == FocusPolicy.ACTION_NONE);

        // 8. Disconnect resets state so a later reconnect gets a fresh startup handoff
        p.onProjectionEvent(FocusPolicy.SOURCE_ANDROID_AUTO, "disconnected", 40_000L);
        check("after disconnect, BT Audio is allowed normally",
                !p.shouldBlockBtAudioFocus(3, FocusPolicy.MODE_BT_AUDIO, false, 41_000L));
        check("reconnect after disconnect gets a fresh startup window",
                p.onProjectionEvent(FocusPolicy.SOURCE_ANDROID_AUTO, "connected", 50_000L)
                        && p.decideReclaim(false, true, FocusPolicy.MODE_BT_AUDIO, FocusPolicy.MICOM_BT_AUDIO, false, FocusPolicy.PKG_BTAUDIO, 50_400L)
                                == FocusPolicy.ACTION_RECLAIM_ANDROID_AUTO);

        // 9. Cold-boot delayed BOOT_COMPLETED hijack (e.g. AA connected & reached Mode 116 at 28 s,
        //    then mediagate BTAudioStatusReceiver wakes at 52 s (+24 s), switches ModeManager to 54,
        //    and MusicService requests focus + self-launches MusicActivityNew):
        FocusPolicy cb = new FocusPolicy();
        check("cold-boot catchup arms 35 s window",
                cb.onProjectionEvent(FocusPolicy.SOURCE_ANDROID_AUTO, "connected", 28_000L, true));
        cb.observeMode(FocusPolicy.MODE_ANDROID_AUTO);
        check("initial reclaimPending cleared once AA is already in foreground (Mode 116)",
                !cb.hasPendingReclaim());
        check("cold-boot window still blocks delayed BTAudioStatusReceiver focus hijack at +24 s",
                cb.shouldBlockBtAudioFocus(3, FocusPolicy.MODE_BT_AUDIO, false, 52_000L));
        check("cold-boot window still suppresses MusicService self-launch of MusicActivityNew at +24 s",
                cb.shouldBlockBtActivityLaunch(FocusPolicy.PKG_BTAUDIO, false, 52_000L));
        check("armColdBootHijackReclaim re-arms one-shot reclaim to snap Mode 54 back to 116",
                cb.armColdBootHijackReclaim(52_000L) && cb.hasPendingReclaim());
        check("armColdBootHijackReclaim is strictly one-shot per session",
                !cb.armColdBootHijackReclaim(52_100L));
        check("re-armed cold-boot reclaim restores Android Auto from Mode 54",
                cb.decideReclaim(false, true, FocusPolicy.MODE_BT_AUDIO, FocusPolicy.MICOM_BT_AUDIO, false, "com.daudio.app.launcher", 52_250L)
                        == FocusPolicy.ACTION_RECLAIM_ANDROID_AUTO);
        check("after 35 s cold-boot window expires, passenger Bluetooth Audio is allowed normally",
                !cb.shouldBlockBtAudioFocus(3, FocusPolicy.MODE_BT_AUDIO, true, 28_000L + FocusPolicy.COLD_BOOT_CONNECT_WINDOW_MS));
        check("after 35 s cold-boot window expires, same-phone AVRCP steal is still blocked",
                cb.shouldBlockBtAudioFocus(3, FocusPolicy.MODE_BT_AUDIO, false, 28_000L + FocusPolicy.COLD_BOOT_CONNECT_WINDOW_MS));

        // 9b. Cross-process :Activity -> MusicService driver_bt override during cold-boot window:
        FocusPolicy cbDriver = new FocusPolicy();
        cbDriver.onProjectionEvent(FocusPolicy.SOURCE_ANDROID_AUTO, "connected", 10_000L, true);
        cbDriver.observeMode(FocusPolicy.MODE_ANDROID_AUTO);
        check("cross-process driver_bt sync immediately ends 35 s cold-boot window in MusicService",
                !cbDriver.onProjectionEvent(FocusPolicy.SOURCE_ANDROID_AUTO, "driver_bt", 18_000L, false)
                        && !cbDriver.shouldBlockBtAudioFocus(3, FocusPolicy.MODE_BT_AUDIO, false, 18_050L)
                        && !cbDriver.armColdBootHijackReclaim(18_050L));

        // 10. Warm-uptime (>75 s) connect after Driver Entry / quick-stop (e.g. sensor_source.init at 95.1 s,
        //     AA foreground Mode 116 at 110.4 s, delayed phone AVRCP PLAYING yanks Mode 54 at 120.4 s (+25.3 s)):
        FocusPolicy warm = new FocusPolicy();
        check("warm-uptime connect with extendedStartup=true arms 35 s window",
                warm.onProjectionEvent(FocusPolicy.SOURCE_ANDROID_AUTO, "connected", 95_132L, true));
        warm.observeMode(FocusPolicy.MODE_ANDROID_AUTO);
        check("warm-uptime delayed AVRCP Mode 54 yank at +25.3 s is blocked and re-arms one-shot reclaim",
                warm.shouldBlockBtAudioFocus(3, FocusPolicy.MODE_BT_AUDIO, false, 120_441L)
                        && warm.armColdBootHijackReclaim(120_441L)
                        && warm.decideReclaim(false, true, FocusPolicy.MODE_BT_AUDIO, FocusPolicy.MICOM_BT_AUDIO, false, "com.daudio.app.launcher", 120_700L)
                                == FocusPolicy.ACTION_RECLAIM_ANDROID_AUTO);
        check("warm-uptime driver manual BT Audio tap still immediately cancels remaining 35 s window",
                warm.onBtScreenOpened(FocusPolicy.MODE_BT_AUDIO, false, FocusPolicy.PKG_BTAUDIO, 125_000L)
                        && !warm.shouldBlockBtAudioFocus(3, FocusPolicy.MODE_BT_AUDIO, false, 125_050L));

        // 10b. Mid-session same-phone AVRCP guard (2026-12-22 Drive 1 repro: YouTube Music -> Castbox
        //      inside AA at +89.4 s, 46 s after the 35 s startup window expired):
        FocusPolicy mid = new FocusPolicy();
        String driverPhone = "0C:C4:13:4C:B9:E4";
        String passengerPhone = "AA:BB:CC:DD:EE:FF";
        mid.setProjectionBtAddr(FocusPolicy.SOURCE_ANDROID_AUTO, driverPhone);
        mid.onProjectionEvent(FocusPolicy.SOURCE_ANDROID_AUTO, "connected", 8_400L, true);
        mid.observeMode(FocusPolicy.MODE_ANDROID_AUTO, 17_300L);
        check("BT MAC normalization rejects zero/broadcast/malformed strings",
                driverPhone.equals(FocusPolicy.normalizeBtMac(" 0c:c4:13:4c:b9:e4 "))
                        && "".equals(FocusPolicy.normalizeBtMac("00:00:00:00:00:00"))
                        && "".equals(FocusPolicy.normalizeBtMac("FF:FF:FF:FF:FF:FF"))
                        && "".equals(FocusPolicy.normalizeBtMac("not-a-mac")));
        check("same phone playing over BT is NOT treated as other phone (even if passenger is paired on A2DP2)",
                !FocusPolicy.isOtherPhoneBtAudioActive(
                        FocusPolicy.SOURCE_ANDROID_AUTO, driverPhone, "", driverPhone, driverPhone, passengerPhone, true));
        check("passenger phone playing over BT IS treated as other phone",
                FocusPolicy.isOtherPhoneBtAudioActive(
                        FocusPolicy.SOURCE_ANDROID_AUTO, driverPhone, "", passengerPhone, driverPhone, passengerPhone, true));
        check("single phone on A2DP1 matching AA phone is same phone",
                !FocusPolicy.isOtherPhoneBtAudioActive(
                        FocusPolicy.SOURCE_ANDROID_AUTO, driverPhone, "", "", driverPhone, "", false));
        check("second phone on A2DP2 when playing addr unknown is treated as other phone",
                FocusPolicy.isOtherPhoneBtAudioActive(
                        FocusPolicy.SOURCE_ANDROID_AUTO, driverPhone, "", "", driverPhone, passengerPhone, false));
        // At +89.4 s (past 35 s window): same-phone AutoTransForm hijack is blocked!
        check("mid-session same-phone AVRCP steal at +89.4 s is blocked",
                mid.shouldBlockBtAudioFocus(3, FocusPolicy.MODE_BT_AUDIO, false, 89_400L)
                        && mid.shouldBlockBtActivityLaunch(FocusPolicy.PKG_BTAUDIO, false, 89_400L));
        check("mid-session HFP voice call / ring streams are still never blocked",
                !mid.shouldBlockBtAudioFocus(FocusPolicy.STREAM_VOICE_CALL, FocusPolicy.MODE_BT_AUDIO, false, 89_400L)
                        && !mid.shouldBlockBtAudioFocus(FocusPolicy.STREAM_RING, 0, false, 89_400L));
        // If blocking prevented Mode 54 (Mode is still 116), mid-session reclaim no-ops cleanly:
        check("mid-session reclaim arms once and no-ops when Mode 116 held",
                mid.armMidSessionHijackReclaim(89_400L)
                        && mid.decideReclaim(false, true, FocusPolicy.MODE_ANDROID_AUTO, 23, false, "com.google.android.projection.sink", 89_650L)
                                == FocusPolicy.ACTION_NONE);
        check("mid-session reclaim respects 5 s cooldown",
                !mid.armMidSessionHijackReclaim(91_000L));
        // If AutoTransForm already flipped ModeManager to 54 before MusicService ran, reclaim snaps back to AA:
        check("after cooldown, mid-session hijack reclaim snaps Mode 54 back to AA",
                mid.armMidSessionHijackReclaim(95_000L)
                        && mid.decideReclaim(false, true, FocusPolicy.MODE_BT_AUDIO, FocusPolicy.MICOM_BT_AUDIO, false, "com.google.android.projection.sink", 95_250L)
                                == FocusPolicy.ACTION_RECLAIM_ANDROID_AUTO);
        // Driver explicitly taps Bluetooth Audio from Launcher / Media menu mid-drive:
        check("mid-session explicit driver BT Audio open unblocks same-phone BT immediately",
                mid.onBtScreenOpened(FocusPolicy.MODE_ANDROID_AUTO, false, FocusPolicy.PKG_BTAUDIO, 120_000L)
                        && !mid.shouldBlockBtAudioFocus(3, FocusPolicy.MODE_BT_AUDIO, false, 120_100L));
        // Brief Mode 116 observation 100 ms after driver tap does NOT prematurely clear driver pick:
        mid.observeMode(FocusPolicy.MODE_ANDROID_AUTO, 120_100L);
        check("driver BT selection survives transient Mode 116 during 2.5 s settle",
                !mid.shouldBlockBtAudioFocus(3, FocusPolicy.MODE_BT_AUDIO, false, 120_200L));
        // Mode 54 is observed while listening to BT Audio, then driver returns to AA (Mode 116):
        mid.observeMode(FocusPolicy.MODE_BT_AUDIO, 121_000L);
        check("BT Audio stays unblocked while driver remains in Mode 54",
                !mid.shouldBlockBtAudioFocus(3, FocusPolicy.MODE_BT_AUDIO, false, 150_000L));
        mid.observeMode(FocusPolicy.MODE_ANDROID_AUTO, 180_000L);
        check("returning to Android Auto (Mode 116) automatically re-arms mid-session same-phone guard",
                mid.shouldBlockBtAudioFocus(3, FocusPolicy.MODE_BT_AUDIO, false, 185_000L));
        // Late-spawned HKMC_BtAudio catches up via syncLiveProjectionState:
        FocusPolicy late = new FocusPolicy();
        late.syncLiveProjectionState(false, true, FocusPolicy.MODE_ANDROID_AUTO, 200_000L);
        check("late-spawned HKMC_BtAudio syncs live AA state and blocks same-phone hijack",
                late.hasConnectedProjection()
                        && late.shouldBlockBtAudioFocus(3, FocusPolicy.MODE_BT_AUDIO, false, 200_100L)
                        && !late.shouldBlockBtAudioFocus(3, FocusPolicy.MODE_BT_AUDIO, true, 200_100L));
        late.syncLiveProjectionState(false, false, FocusPolicy.MODE_NONE, 250_000L);
        check("syncLiveProjectionState clears guard once AA disconnects",
                !late.hasConnectedProjection()
                        && !late.shouldBlockBtAudioFocus(3, FocusPolicy.MODE_BT_AUDIO, false, 250_100L));

        // 11. ParkSession cold-boot SoftAP-after-Bluetooth fallback (Drive 1 2026-12-15 06:41 repro):
        check("Apple vendor ID 76 rejected as Apple device",
                ParkSession.isAppleDeviceMetadata(ParkSession.APPLE_VENDOR_ID, null, "Phone"));
        check("Apple Wireless CarPlay UUID rejected as Apple device",
                ParkSession.isAppleDeviceMetadata(-1, new String[] { ParkSession.UUID_CARPLAY_WIRELESS }, "Device"));
        check("iPhone device name rejected as Apple device",
                ParkSession.isAppleDeviceMetadata(-1, null, "Sarah's iPhone"));
        check("Android phone metadata accepted for AA cold-boot candidate",
                !ParkSession.isAppleDeviceMetadata(15, new String[] { "0000110e-0000-1000-8000-00805f9b34fb" }, "Pixel 9 Pro"));

        ParkSession.ParkSessionPolicy ps = new ParkSession.ParkSessionPolicy();
        String pixelMac = "AA:BB:CC:11:22:33";
        ps.onAclConnected(pixelMac);
        check("single ACL peer exposed when one phone is connected",
                pixelMac.equals(ps.singleAclConnectedPeer()));
        ps.onAclConnected("AA:BB:CC:44:55:66");
        check("singleAclConnectedPeer returns empty when two ACL peers are connected simultaneously",
                "".equals(ps.singleAclConnectedPeer()));
        ps.onAclDisconnected("AA:BB:CC:44:55:66");
        check("singleAclConnectedPeer recovers once second peer disconnects",
                pixelMac.equals(ps.singleAclConnectedPeer()));

        // At +12s: phone BT connects while SoftAP is STILL down (apState=11 != 13): must NOT consume cold-boot nudge!
        check("cold-boot BT connect while SoftAP is down waits without burning cold-boot nudge",
                "".equals(ps.selectAaReconnectTarget(11, ParkSession.BT_STATE_ON, false,
                        FocusPolicy.MODE_NONE, "", pixelMac, pixelMac, true, 12_000L)));

        // At +22.2s: SoftAP reaches WIFI_AP_STATE_ENABLED (13) -> selects cold-boot Android phone ONCE!
        check("cold-boot SoftAP reaching 13 after BT selects connected Android phone",
                pixelMac.equals(ps.selectAaReconnectTarget(ParkSession.WIFI_AP_STATE_ENABLED, ParkSession.BT_STATE_ON,
                        false, FocusPolicy.MODE_NONE, "", pixelMac, null, true, 22_200L)));
        check("cold-boot fallback is strictly one-shot per boot once dispatched",
                "".equals(ps.selectAaReconnectTarget(ParkSession.WIFI_AP_STATE_ENABLED, ParkSession.BT_STATE_ON,
                        false, FocusPolicy.MODE_NONE, "", pixelMac, null, true, 30_000L)));

        // If connectRun had to abort before sending because SoftAP blipped, releaseColdBootNudgeIfUnconnected restores it:
        ps.releaseColdBootNudgeIfUnconnected();
        check("released cold-boot reservation retries once SoftAP stabilizes again",
                pixelMac.equals(ps.selectAaReconnectTarget(ParkSession.WIFI_AP_STATE_ENABLED, ParkSession.BT_STATE_ON,
                        false, FocusPolicy.MODE_NONE, "", pixelMac, null, true, 35_000L)));

        // Normal boot where stock WirelessPhoneProjectionService already called connectWirelessSession while SoftAP was 13:
        ParkSession.ParkSessionPolicy psStock = new ParkSession.ParkSessionPolicy();
        psStock.onAclConnected(pixelMac);
        psStock.onExternalConnectWhileApReady();
        check("stock connectWirelessSession while SoftAP is already up suppresses redundant cold-boot fallback",
                "".equals(psStock.selectAaReconnectTarget(ParkSession.WIFI_AP_STATE_ENABLED, ParkSession.BT_STATE_ON,
                        false, FocusPolicy.MODE_NONE, "", pixelMac, null, true, 15_000L)));

        // 12. Parked teardown suppression of stock onDisconnected(retry=true) & external connectWirelessSession
        //     (prevents WirelessExplorer.setProjectionThread NPE at 2026-12-16 10:07:15 & 17:31:15):
        check("BtStandby marker detected when boot_id matches /dev/.openlink-bt",
                ParkSession.isBtStandbyMarkerActive("boot-abc", "boot-abc\n", "")
                        && !ParkSession.isBtStandbyMarkerActive("boot-abc", "boot-old\n", ""));
        ParkSession.ParkSessionPolicy psTeardown = new ParkSession.ParkSessionPolicy();
        psTeardown.onAaConnected(pixelMac);
        check("mid-drive transient AA disconnect with SoftAP+BT up preserves stock GPM retry",
                !psTeardown.shouldSuppressAaDisconnectRetry(
                        ParkSession.WIFI_AP_STATE_ENABLED, ParkSession.BT_STATE_ON, false, false, 100_000L));
        check("cold-boot early external connectWirelessSession while BT is ON and SoftAP is starting (12) is allowed",
                !psTeardown.shouldSuppressExternalAaConnect(12, ParkSession.BT_STATE_ON, false, false, 12_000L));
        check("PARKED/SHUTDOWN event immediately arms 15s teardown guard even before SoftAP finishes stopping",
                psTeardown.onParkOrShutdown(true, 200_000L)
                        && psTeardown.shouldSuppressAaDisconnectRetry(
                                ParkSession.WIFI_AP_STATE_ENABLED, ParkSession.BT_STATE_ON, false, false, 204_000L)
                        && psTeardown.shouldSuppressExternalAaConnect(
                                ParkSession.WIFI_AP_STATE_ENABLED, ParkSession.BT_STATE_ON, false, false, 204_000L));
        check("Dark Standby (SoftAP disabled / BT off / Home Wi-Fi hold) suppresses retry well past 15s guard",
                psTeardown.shouldSuppressAaDisconnectRetry(11, 10, true, true, 500_000L)
                        && psTeardown.shouldSuppressExternalAaConnect(11, 10, true, true, 500_000L));
        psTeardown.onWakeOrUnpark();
        check("WAKE/UNPARKED immediately clears teardown guard so normal power-on connect proceeds",
                !psTeardown.shouldSuppressExternalAaConnect(12, ParkSession.BT_STATE_ON, false, false, 205_000L)
                        && !psTeardown.shouldSuppressAaDisconnectRetry(
                                ParkSession.WIFI_AP_STATE_ENABLED, ParkSession.BT_STATE_ON, false, false, 206_000L));

        System.out.println("ok    FocusPolicy & ParkSessionPolicy: " + passed + " checks (no car access)");
    }
}
