package hmgapi.mods.wireless;

/**
 * Pure Java focus policy between Bluetooth Audio
 * ({@code com.daudio.av.app.btaudio.ui}, ModeType 54, MICOM audio mode 14) and
 * Phone Projection (CarPlay ModeType 115, Android Auto ModeType 116).
 *
 * Covers both startup/connect races and mid-session same-phone AVRCP hijacks:
 *  - While wireless projection is shaking hands ("connecting", up to 15 s) and
 *    during the post-connect startup window ("connected", up to 8 s or 35 s),
 *    Bluetooth Audio media focus requests and self-UI launches are declined so
 *    an automatic A2DP/AVRCP resume at boot cannot steal focus.
 *  - Throughout an active projection session, Bluetooth Audio media focus
 *    requests and self-launches from the same projected phone (e.g. Gen5W's
 *    {@code MobisAvrcpControllerService} AutoTransForm firing when switching
 *    between Android Auto media apps such as YouTube Music -> Castbox) are
 *    also declined, while immediately allowing:
 *      1. A second/passenger phone streaming over Bluetooth Audio (detected
 *         via {@code IPPManager} BT addresses / dual-phone status), and
 *      2. Explicit driver selection of Bluetooth Audio from the Launcher or
 *         Media menu ({@code Activity.onResume}/{@code onNewIntent}), which
 *         stays unblocked until the driver returns to CarPlay / Android Auto.
 *  - HFP voice-call and ring streams are never blocked.
 *  - Reclaims never hijack non-Bluetooth sources (FM/AM/SiriusXM/USB) and
 *    defer while any reverse, driving rear-view, or surround-view camera is up.
 */
public final class FocusPolicy {
    public static final int SOURCE_NONE = 0;
    public static final int SOURCE_CARPLAY = 1;
    public static final int SOURCE_ANDROID_AUTO = 2;

    public static final int ACTION_NONE = 0;
    public static final int ACTION_RECLAIM_CARPLAY = 1;
    public static final int ACTION_RECLAIM_ANDROID_AUTO = 2;
    public static final int ACTION_DEFER_CAMERA = 3;

    /** Android AudioManager.STREAM_VOICE_CALL (0) and STREAM_RING (2). */
    public static final int STREAM_VOICE_CALL = 0;
    public static final int STREAM_RING = 2;

    /** Gen5W ModeManager ModeType constants. */
    public static final int MODE_NONE = 0;
    public static final int MODE_BT_AUDIO = 54;
    public static final int MODE_CARPLAY = 115;
    public static final int MODE_ANDROID_AUTO = 116;

    /** Gen5W MicomAudioManager audio mode for Bluetooth Audio. */
    public static final int MICOM_BT_AUDIO = 14;

    /** Bounded lease while wireless SPP/GAL startup handshake is in flight. */
    public static final long CONNECTING_LEASE_MS = 15_000L;
    /** Short post-connect startup window after CarPlay/AA reports connected. */
    public static final long CONNECT_WINDOW_MS = 8_000L;
    /**
     * Extended post-connect window during head-unit cold boot so delayed
     * BOOT_COMPLETED receivers (e.g. com.hkmc.av.app.mediagate BTAudioStatusReceiver
     * firing 20-30 s after early projection connect) cannot hijack Mode 54.
     */
    public static final long COLD_BOOT_CONNECT_WINDOW_MS = 35_000L;
    /** Hard ceiling on camera-deferred reclaim (e.g. long reverse maneuver). */
    public static final long MAX_CAMERA_DEFER_MS = 60_000L;
    /** Expiry for a handshake-only BT pick if the projection session never reaches connected. */
    public static final long UNCONNECTED_LATCH_EXPIRY_MS = 60_000L;
    /** Short window for a mid-session same-phone hijack snap-back reclaim. */
    public static final long MID_SESSION_RECLAIM_WINDOW_MS = 5_000L;
    /** Cooldown between mid-session hijack reclaims so a stuck mode cannot loop. */
    public static final long MID_SESSION_RECLAIM_COOLDOWN_MS = 5_000L;
    /** Grace period after explicit driver BT selection before projection mode clears it. */
    public static final long BT_USER_SELECT_SETTLE_MS = 2_500L;

    public static final String PKG_BTAUDIO = "com.daudio.av.app.btaudio.ui";
    public static final String SHORTCUT_CARPLAY = "com.hkmc.intent.action.DIPO_CUSTOM_SHORTCUT";
    public static final String SHORTCUT_ANDROID_AUTO = "com.hkmc.intent.action.GPM_CUSTOM_SHORTCUT";

    /**
     * Explicit camera and surround-view package names on Gen5W Hyundai/Kia units,
     * paired with PGS reverse / rear-view / front-view status from HMG-API hook points.
     */
    private static final String[] CAMERA_PACKAGES = {
        "com.hkmc.app.rearcamera",
        "com.daudio.app.rearcamera",
        "com.hkmc.app.avm",
        "com.daudio.app.avm",
        "com.hkmc.avm.ui",
        "com.lge.app.avm"
    };

    private int activeSource = SOURCE_NONE;
    private long connectingUntil;
    private long connectStartedAt;
    private long connectWindowUntil;
    private long reclaimArmedAt;
    private long reclaimDeadline;
    private long lastMidSessionReclaimAt;
    private boolean coldBootWindow;
    private boolean coldBootReclaimRearmed;
    private boolean reclaimPending;
    private boolean cameraDeferring;
    private boolean sawProjectionForeground;
    private boolean preemptedBtFocus;
    private boolean cpConnected;
    private boolean aaConnected;
    private boolean cpDriverPickedBt;
    private boolean aaDriverPickedBt;
    private boolean btUserSelected;
    private long btUserSelectedAtMs;
    private boolean sawBtModeSinceSelect;
    private long cpLastConnectingAt;
    private long aaLastConnectingAt;
    private String aaBroadcastAddr = "";
    private String cpBroadcastAddr = "";

    public static int parseSource(String s) {
        if ("cp".equals(s)) return SOURCE_CARPLAY;
        if ("aa".equals(s)) return SOURCE_ANDROID_AUTO;
        return SOURCE_NONE;
    }

    public static String sourceCode(int source) {
        if (source == SOURCE_CARPLAY) return "cp";
        if (source == SOURCE_ANDROID_AUTO) return "aa";
        return "";
    }

    public static String shortcutForAction(int action) {
        if (action == ACTION_RECLAIM_CARPLAY) return SHORTCUT_CARPLAY;
        if (action == ACTION_RECLAIM_ANDROID_AUTO) return SHORTCUT_ANDROID_AUTO;
        return null;
    }

    public static boolean isCameraActive(boolean pgsCameraActive, String topPackage) {
        if (pgsCameraActive) return true;
        if (topPackage == null) return false;
        for (String pkg : CAMERA_PACKAGES) {
            if (pkg.equals(topPackage)) return true;
        }
        return false;
    }

    /** Normalizes a Bluetooth MAC to uppercase {@code XX:XX:XX:XX:XX:XX}, or {@code ""} if invalid/zero. */
    public static String normalizeBtMac(String addr) {
        if (addr == null) return "";
        String s = addr.trim().toUpperCase(java.util.Locale.US);
        if (s.length() != 17) return "";
        for (int i = 0; i < 17; i++) {
            char c = s.charAt(i);
            if ((i % 3) == 2) {
                if (c != ':') return "";
            } else {
                boolean hex = (c >= '0' && c <= '9') || (c >= 'A' && c <= 'F');
                if (!hex) return "";
            }
        }
        if ("00:00:00:00:00:00".equals(s) || "FF:FF:FF:FF:FF:FF".equals(s)) return "";
        return s;
    }

    /**
     * Determines whether Bluetooth Audio belongs to a different (passenger) phone
     * than the currently projected CarPlay / Android Auto phone.
     *
     * When both {@code playingBtAddr} and the projected phone's MAC are known,
     * compares them directly so a dual-phone car still blocks AVRCP steals from
     * the projected phone itself while allowing the passenger phone immediately.
     */
    public static boolean isOtherPhoneBtAudioActive(
            int activeSource,
            String aaBtAddr,
            String cpBtAddr,
            String playingBtAddr,
            String a2dp1Addr,
            String a2dp2Addr,
            boolean btConnectWithOther) {
        String aa = normalizeBtMac(aaBtAddr);
        String cp = normalizeBtMac(cpBtAddr);
        String playing = normalizeBtMac(playingBtAddr);
        String a1 = normalizeBtMac(a2dp1Addr);
        String a2 = normalizeBtMac(a2dp2Addr);

        String proj;
        if (activeSource == SOURCE_ANDROID_AUTO) {
            proj = !aa.isEmpty() ? aa : cp;
        } else {
            proj = !cp.isEmpty() ? cp : aa;
        }

        if (!playing.isEmpty() && !proj.isEmpty()) {
            return !playing.equals(proj);
        }
        if (btConnectWithOther) {
            return true;
        }
        if (!proj.isEmpty()) {
            if (!a1.isEmpty() && !a1.equals(proj)) return true;
            if (!a2.isEmpty() && !a2.equals(proj)) return true;
        }
        return false;
    }

    public synchronized int activeSource() {
        return activeSource;
    }

    public synchronized boolean hasConnectedProjection() {
        return cpConnected || aaConnected;
    }

    public synchronized boolean isSourceConnected(int source) {
        return source == SOURCE_CARPLAY ? cpConnected : source == SOURCE_ANDROID_AUTO && aaConnected;
    }

    public synchronized boolean isBtUserSelected() {
        return btUserSelected || isDriverPickedBt(activeSource);
    }

    public synchronized void setProjectionBtAddr(int source, String addr) {
        String norm = normalizeBtMac(addr);
        if (source == SOURCE_ANDROID_AUTO) aaBroadcastAddr = norm;
        else if (source == SOURCE_CARPLAY) cpBroadcastAddr = norm;
    }

    public synchronized String projectionBtAddr(int source) {
        if (source == SOURCE_ANDROID_AUTO) return aaBroadcastAddr;
        if (source == SOURCE_CARPLAY) return cpBroadcastAddr;
        return "";
    }

    /**
     * Synchronizes live CarPlay / Android Auto connection state and ModeManager mode
     * inside {@code HKMC_BtAudio} in case {@code HKMC_BtAudio} (or {@code :Activity})
     * spawned after the initial {@code PROJECTION_FOCUS} broadcast or missed a mode
     * transition back to projection.
     */
    public synchronized void syncLiveProjectionState(boolean liveCp, boolean liveAa, int currentMode, long nowMs) {
        if (liveCp && !cpConnected) {
            cpConnected = true;
            if (activeSource == SOURCE_NONE) activeSource = SOURCE_CARPLAY;
        } else if (!liveCp && cpConnected && nowMs >= connectWindowUntil) {
            cpConnected = false;
            cpBroadcastAddr = "";
            if (activeSource == SOURCE_CARPLAY) activeSource = otherConnectedSource();
        }
        if (liveAa && !aaConnected) {
            aaConnected = true;
            if (activeSource == SOURCE_NONE) activeSource = SOURCE_ANDROID_AUTO;
        } else if (!liveAa && aaConnected && nowMs >= connectWindowUntil) {
            aaConnected = false;
            aaBroadcastAddr = "";
            if (activeSource == SOURCE_ANDROID_AUTO) activeSource = otherConnectedSource();
        }
        if (!cpConnected && !aaConnected && nowMs >= connectingUntil) {
            activeSource = SOURCE_NONE;
            clearBtUserSelected();
        }
        observeMode(currentMode, nowMs);
    }

    /**
     * Records a projection lifecycle signal ("connecting", "connected",
     * "aborted", "disconnected", "driver_bt").
     *
     * @return true when Bluetooth Audio should immediately yield any media
     *         AudioFocus listeners it grabbed earlier during boot/connect
     */
    public synchronized boolean onProjectionEvent(int source, String state, long nowMs) {
        return onProjectionEvent(source, state, nowMs, false);
    }

    public synchronized boolean onProjectionEvent(int source, String state, long nowMs, boolean coldBoot) {
        if ("driver_bt".equals(state)) {
            int target = (source == SOURCE_CARPLAY || source == SOURCE_ANDROID_AUTO) ? source : activeSource;
            if (target != SOURCE_NONE) {
                setDriverPickedBt(target, true);
            }
            btUserSelected = true;
            btUserSelectedAtMs = Math.max(1L, nowMs);
            sawBtModeSinceSelect = false;
            if (inStartupWindow(nowMs) || reclaimPending) {
                clearStartupWindow();
            }
            return false;
        }
        if ((source != SOURCE_CARPLAY && source != SOURCE_ANDROID_AUTO) || state == null) {
            return false;
        }
        if ("connecting".equals(state)) {
            if (isSourceConnected(source)) return false;
            expireUnconnectedLatch(source, nowMs);
            setLastConnectingAt(source, nowMs);
            if (isDriverPickedBt(source)) return false;
            activeSource = source;
            connectingUntil = nowMs + CONNECTING_LEASE_MS;
            sawProjectionForeground = false;
            clearBtUserSelected();
            return true;
        }
        if ("connected".equals(state)) {
            if (isSourceConnected(source)) return false;
            expireUnconnectedLatch(source, nowMs);
            setSourceConnected(source, true);
            if (isDriverPickedBt(source)) {
                btUserSelected = true;
                if (btUserSelectedAtMs <= 0L) btUserSelectedAtMs = Math.max(1L, nowMs);
                if (activeSource == source) clearStartupWindow();
                return false;
            }
            activeSource = source;
            connectingUntil = 0L;
            connectStartedAt = nowMs;
            coldBootWindow = coldBoot;
            coldBootReclaimRearmed = false;
            connectWindowUntil = nowMs + (coldBoot ? COLD_BOOT_CONNECT_WINDOW_MS : CONNECT_WINDOW_MS);
            reclaimPending = true;
            reclaimArmedAt = nowMs;
            reclaimDeadline = connectWindowUntil;
            lastMidSessionReclaimAt = 0L;
            cameraDeferring = false;
            sawProjectionForeground = false;
            clearBtUserSelected();
            return true;
        }
        if ("aborted".equals(state)) {
            setDriverPickedBt(source, false);
            setProjectionBtAddr(source, "");
            if (activeSource == source && !isSourceConnected(source)) {
                clearStartupWindow();
                activeSource = otherConnectedSource();
            }
            if (activeSource == SOURCE_NONE) {
                clearBtUserSelected();
            }
            return false;
        }
        if ("disconnected".equals(state)) {
            setDriverPickedBt(source, false);
            setSourceConnected(source, false);
            setProjectionBtAddr(source, "");
            if (activeSource == source) {
                clearStartupWindow();
                activeSource = otherConnectedSource();
            }
            if (activeSource == SOURCE_NONE) {
                clearBtUserSelected();
            }
            return false;
        }
        return false;
    }

    /**
     * Re-arms a one-shot mode reclaim if a delayed cold-boot BOOT_COMPLETED
     * receiver (such as BTAudioStatusReceiver switching ModeManager to Mode 54)
     * triggers a blocked Bluetooth Audio focus request or self-launch after
     * projection had already reached foreground.
     */
    public synchronized boolean armColdBootHijackReclaim(long nowMs) {
        if (!coldBootWindow || !inStartupWindow(nowMs) || activeSource == SOURCE_NONE || coldBootReclaimRearmed) {
            return false;
        }
        if (btUserSelected || isDriverPickedBt(activeSource)) {
            return false;
        }
        coldBootReclaimRearmed = true;
        reclaimPending = true;
        cameraDeferring = false;
        reclaimArmedAt = nowMs;
        reclaimDeadline = connectWindowUntil;
        return true;
    }

    /**
     * Rate-limited mid-session snap-back reclaim in case an external service
     * (e.g. MobisAvrcpControllerService AutoTransForm) flipped ModeManager to
     * Mode 54 before {@code HKMC_BtAudio}'s blocked {@code requestAudioFocus}
     * ran. No-ops cleanly inside {@link #decideReclaim} if projection kept Mode
     * 115/116.
     */
    public synchronized boolean armMidSessionHijackReclaim(long nowMs) {
        if (inStartupWindow(nowMs) || activeSource == SOURCE_NONE || !(cpConnected || aaConnected)) {
            return false;
        }
        if (btUserSelected || isDriverPickedBt(activeSource)) {
            return false;
        }
        if (lastMidSessionReclaimAt > 0L && nowMs - lastMidSessionReclaimAt < MID_SESSION_RECLAIM_COOLDOWN_MS) {
            return false;
        }
        lastMidSessionReclaimAt = nowMs;
        reclaimPending = true;
        cameraDeferring = false;
        reclaimArmedAt = nowMs;
        reclaimDeadline = nowMs + MID_SESSION_RECLAIM_WINDOW_MS;
        return true;
    }

    public synchronized void noteBtFocusPreempted() {
        preemptedBtFocus = true;
    }

    /** True only while a wireless handshake or initial post-connect window is active. */
    public synchronized boolean inStartupWindow(long nowMs) {
        return activeSource != SOURCE_NONE && (nowMs < connectingUntil || nowMs < connectWindowUntil);
    }

    /** Updates foreground tracking when ModeManager reports the current mode. */
    public synchronized void observeMode(int currentMode) {
        observeMode(currentMode, 0L);
    }

    public synchronized void observeMode(int currentMode, long nowMs) {
        if (currentMode == MODE_BT_AUDIO && btUserSelected) {
            sawBtModeSinceSelect = true;
        }
        boolean inProjectionMode = (currentMode == MODE_CARPLAY && (activeSource == SOURCE_CARPLAY || cpConnected))
                || (currentMode == MODE_ANDROID_AUTO && (activeSource == SOURCE_ANDROID_AUTO || aaConnected));
        if (inProjectionMode) {
            sawProjectionForeground = true;
            reclaimPending = false;
            cameraDeferring = false;
            reclaimDeadline = 0L;
            if (btUserSelected && (sawBtModeSinceSelect
                    || (nowMs > 0L && btUserSelectedAtMs > 0L && nowMs - btUserSelectedAtMs >= BT_USER_SELECT_SETTLE_MS))) {
                clearBtUserSelected();
                if (currentMode == MODE_CARPLAY) setDriverPickedBt(SOURCE_CARPLAY, false);
                if (currentMode == MODE_ANDROID_AUTO) setDriverPickedBt(SOURCE_ANDROID_AUTO, false);
            }
        }
    }

    /**
     * Called before Bluetooth Audio's own Activity resumes (or receives a new
     * launch intent). Self-launches from inside HKMC_BtAudio are blocked during
     * startup and same-phone projection, so an Activity opening while no camera
     * view is active means the driver explicitly chose Bluetooth Audio. Latches
     * that choice (across handshake/startup and mid-session until the driver
     * returns to CarPlay/Android Auto or disconnects), ends any startup window,
     * and cancels any pending reclaim immediately.
     *
     * @return true if an active startup window, pending reclaim, or connected
     *         projection guard was yielded for the driver's BT Audio open
     */
    public synchronized boolean onBtScreenOpened(int currentMode, boolean pgsCameraActive,
                                                 String topPackage, long nowMs) {
        observeMode(currentMode, nowMs);
        if (!isCameraActive(pgsCameraActive, topPackage)
                && (inStartupWindow(nowMs) || reclaimPending || cpConnected || aaConnected)) {
            if (activeSource != SOURCE_NONE) {
                setDriverPickedBt(activeSource, true);
            }
            btUserSelected = true;
            btUserSelectedAtMs = Math.max(1L, nowMs);
            sawBtModeSinceSelect = (currentMode == MODE_BT_AUDIO);
            clearStartupWindow();
            return true;
        }
        return false;
    }

    public synchronized boolean onBtScreenOpened(int currentMode, long nowMs) {
        return onBtScreenOpened(currentMode, false, null, nowMs);
    }

    public synchronized boolean hasPendingReclaim() {
        return reclaimPending;
    }

    /**
     * Declines Bluetooth Audio media focus requests during the startup/connect
     * window AND mid-session when only the projected phone itself is active on
     * Bluetooth Audio (preventing AutoTransForm / AVRCP focus steals on AA app
     * switches), while immediately allowing passenger dual-phone A2DP or
     * explicit driver Bluetooth Audio selection.
     */
    public synchronized boolean shouldBlockBtAudioFocus(int streamType, int mode, long nowMs) {
        return shouldBlockBtAudioFocus(streamType, mode, false, nowMs);
    }

    public synchronized boolean shouldBlockBtAudioFocus(
            int streamType, int mode, boolean otherPhoneBtActive, long nowMs) {
        if (streamType == STREAM_VOICE_CALL || streamType == STREAM_RING) return false;
        if (mode != 0 && mode != MODE_BT_AUDIO) return false;
        if (btUserSelected || isDriverPickedBt(activeSource)) return false;
        if (inStartupWindow(nowMs)) return true;
        return (cpConnected || aaConnected) && !otherPhoneBtActive;
    }

    /** Suppresses HKMC_BtAudio self-launching its UI during startup or same-phone projection. */
    public synchronized boolean shouldBlockBtActivityLaunch(String targetPackage, long nowMs) {
        return shouldBlockBtActivityLaunch(targetPackage, false, nowMs);
    }

    public synchronized boolean shouldBlockBtActivityLaunch(
            String targetPackage, boolean otherPhoneBtActive, long nowMs) {
        if (!PKG_BTAUDIO.equals(targetPackage)) return false;
        if (btUserSelected || isDriverPickedBt(activeSource)) return false;
        if (inStartupWindow(nowMs)) return true;
        return (cpConnected || aaConnected) && !otherPhoneBtActive;
    }

    /**
     * Evaluates whether a newly connected (or mid-session hijacked) projection
     * session should reclaim focus from Bluetooth Audio.
     */
    public synchronized int decideReclaim(boolean liveCp, boolean liveAa,
                                          int currentMode, int micomAudioMode,
                                          boolean pgsCameraActive, String topPackage,
                                          long nowMs) {
        observeMode(currentMode, nowMs);
        long baseDeadline = Math.max(connectWindowUntil, reclaimDeadline);
        long armedBase = reclaimArmedAt > 0L ? reclaimArmedAt : connectStartedAt;
        long deadline = cameraDeferring ? armedBase + MAX_CAMERA_DEFER_MS : baseDeadline;
        if (!reclaimPending || activeSource == SOURCE_NONE
                || btUserSelected || isDriverPickedBt(activeSource) || nowMs >= deadline) {
            reclaimPending = false;
            cameraDeferring = false;
            reclaimDeadline = 0L;
            return ACTION_NONE;
        }
        boolean live = (activeSource == SOURCE_CARPLAY && liveCp)
                || (activeSource == SOURCE_ANDROID_AUTO && liveAa);
        if (!live) return ACTION_NONE;

        if (isCameraActive(pgsCameraActive, topPackage)) {
            cameraDeferring = true;
            return ACTION_DEFER_CAMERA;
        }

        boolean btHolding = currentMode == MODE_BT_AUDIO
                || micomAudioMode == MICOM_BT_AUDIO
                || PKG_BTAUDIO.equals(topPackage)
                || (preemptedBtFocus && currentMode == MODE_NONE);

        reclaimPending = false;
        cameraDeferring = false;
        reclaimDeadline = 0L;
        preemptedBtFocus = false;
        if (!btHolding) {
            return ACTION_NONE;
        }
        return activeSource == SOURCE_CARPLAY ? ACTION_RECLAIM_CARPLAY : ACTION_RECLAIM_ANDROID_AUTO;
    }

    private void setSourceConnected(int source, boolean connected) {
        if (source == SOURCE_CARPLAY) cpConnected = connected;
        else if (source == SOURCE_ANDROID_AUTO) aaConnected = connected;
    }

    private boolean isDriverPickedBt(int source) {
        return source == SOURCE_CARPLAY ? cpDriverPickedBt : source == SOURCE_ANDROID_AUTO && aaDriverPickedBt;
    }

    private void setDriverPickedBt(int source, boolean picked) {
        if (source == SOURCE_CARPLAY) cpDriverPickedBt = picked;
        else if (source == SOURCE_ANDROID_AUTO) aaDriverPickedBt = picked;
    }

    private long lastConnectingAt(int source) {
        return source == SOURCE_CARPLAY ? cpLastConnectingAt : source == SOURCE_ANDROID_AUTO ? aaLastConnectingAt : 0L;
    }

    private void setLastConnectingAt(int source, long at) {
        if (source == SOURCE_CARPLAY) cpLastConnectingAt = at;
        else if (source == SOURCE_ANDROID_AUTO) aaLastConnectingAt = at;
    }

    private void expireUnconnectedLatch(int source, long nowMs) {
        if (!isSourceConnected(source) && isDriverPickedBt(source)
                && nowMs - lastConnectingAt(source) >= UNCONNECTED_LATCH_EXPIRY_MS) {
            setDriverPickedBt(source, false);
            clearBtUserSelected();
        }
    }

    private int otherConnectedSource() {
        if (cpConnected) return SOURCE_CARPLAY;
        if (aaConnected) return SOURCE_ANDROID_AUTO;
        return SOURCE_NONE;
    }

    private void clearBtUserSelected() {
        btUserSelected = false;
        btUserSelectedAtMs = 0L;
        sawBtModeSinceSelect = false;
    }

    private void clearStartupWindow() {
        connectingUntil = 0L;
        connectStartedAt = 0L;
        connectWindowUntil = 0L;
        reclaimArmedAt = 0L;
        reclaimDeadline = 0L;
        coldBootWindow = false;
        coldBootReclaimRearmed = false;
        reclaimPending = false;
        cameraDeferring = false;
        sawProjectionForeground = false;
        preemptedBtFocus = false;
    }
}
