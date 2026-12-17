package hmgapi.mods.wireless;

import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.media.AudioManager;
import android.os.IBinder;
import android.os.ParcelUuid;
import android.os.SystemClock;

import java.io.File;
import java.io.FileInputStream;
import java.lang.reflect.Method;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;

import hmgapi.hook.CarEvents;
import hmgapi.hook.LoadedApp;
import hmgapi.hook.MethodHook;
import hmgapi.hook.ModContext;
import hmgapi.hook.Points;

/**
 * Clean parked/shutdown wireless projection teardown and post-quick-stop
 * SoftAP+BT-ready reconnect coordinator for Android Auto ({@code HKMC_GPM})
 * and CarPlay ({@code HKMC_DiPO}).
 *
 * Design invariants:
 *  - Per-boot RAM-only phone tracking ({@link ParkSessionPolicy}): never writes
 *    persistent {@code Settings.Global} phone-choice lock-outs, so switching
 *    between household phones works freely.
 *  - Never triggers SoftAP or wireless projection while HMG-API Home Wi-Fi or
 *    OpenLink Dark Standby holds {@code wlan0}.
 *  - Waits until BOTH Connectivity SoftAP ({@code WIFI_AP_STATE_ENABLED == 13})
 *    and Bluetooth ({@code STATE_ON == 12}) are ready before nudging
 *    {@code connectWirelessSession} or {@code restartBonjour}, including a
 *    one-shot cold-boot fallback if Bluetooth connected while SoftAP was still
 *    coming up.
 */
public final class ParkSession {
    private ParkSession() {}

    public static final int WIFI_AP_STATE_DISABLING = 10;
    public static final int WIFI_AP_STATE_ENABLED = 13;
    public static final int BT_STATE_ON = 12;
    public static final int APPLE_VENDOR_ID = 76;
    public static final String UUID_APPLE_IAP = "00000000-deca-fade-deca-deafdecacaff";
    public static final String UUID_CARPLAY_WIRELESS = "2d8d2466-e14d-451c-88bc-7301abea291a";
    public static final long LEASE_FRESHNESS_MS = 30_000L;
    public static final long PROJECTION_RESUME_LEASE_MS = 45_000L;

    static final String ACTION_WIFI_AP_STATE_CHANGED = "android.net.wifi.WIFI_AP_STATE_CHANGED";
    static final String EXTRA_WIFI_AP_STATE = "wifi_state";

    private static final Object GPM_CONNECT_TOKEN = new Object();
    private static final Object GPM_CHECK_TOKEN = new Object();
    private static final Object DIPO_CHECK_TOKEN = new Object();

    private static final ParkSessionPolicy GPM_POLICY = new ParkSessionPolicy();
    private static final ParkSessionPolicy DIPO_POLICY = new ParkSessionPolicy();

    private static volatile Object sGalService;
    private static volatile boolean sGpmReceiverRegistered;
    private static volatile boolean sInSelfConnect;
    private static volatile Object sCpService;
    private static volatile boolean sDipoReceiverRegistered;
    private static volatile Object sPpManager;
    private static volatile Object sGpmManager;
    private static volatile boolean sGpmManagerTried;
    private static volatile Method sGetVendor;
    private static volatile boolean sVendorResolved;

    public static void gpm(final ModContext mod, final LoadedApp app) {
        final ClassLoader cl = app.classLoader;
        final String[] required = {
            "gpm.receiver_service.on_create",
            "gpm.sensor_source.init",
            "gpm.receiver.destroy",
            "gpm.receiver_service.disconnected",
            "gpm.receiver_service.connection_manager",
            "gpm.connection_manager.send_byebye",
            "gpm.receiver_service.wireless_explorer",
            "gpm.wireless_explorer.connected_device",
            "gpm.receiver_service.connect_wireless_session"
        };
        for (String id : required) {
            if (!Points.has(id)) {
                mod.log("park session: GPM off on this car (" + id + " not mapped)");
                return;
            }
        }

        mod.hook(cl, "gpm.receiver_service.on_create", new MethodHook() {
            @Override
            protected void afterHookedMethod(Param p) {
                sGalService = p.thisObject;
                Context ctx = p.thisObject instanceof Context ? (Context) p.thisObject : app.context;
                ensureGpmReceivers(mod, cl, ctx);
            }
        });

        mod.hook(cl, "gpm.sensor_source.init", new MethodHook() {
            @Override
            protected void afterHookedMethod(Param p) {
                String addr = connectedWirelessAddr(cl);
                GPM_POLICY.onAaConnected(addr);
                cancelGpmPending();
                ensureGpmReceivers(mod, cl, app.context);
            }
        });

        mod.hook(cl, "gpm.receiver.destroy", new MethodHook() {
            @Override
            protected void beforeHookedMethod(Param p) {
                String addr = connectedWirelessAddr(cl);
                GPM_POLICY.onAaDisconnected(addr);
            }
        });
        mod.hook(cl, "gpm.receiver_service.disconnected", new MethodHook() {
            @Override
            protected void beforeHookedMethod(Param p) {
                String addr = connectedWirelessAddr(cl);
                GPM_POLICY.onAaDisconnected(addr);
                if (!mod.enabled() || p.args == null || p.args.length < 2 || !Boolean.TRUE.equals(p.args[1])) {
                    return;
                }
                Context ctx = sGalService instanceof Context ? (Context) sGalService : app.context;
                long now = SystemClock.elapsedRealtime();
                boolean hold = isHomeWifiOrParkedLeaseActiveOnDevice(now, readSysProp("init.svc.wpa_supplicant", ""));
                boolean btStandby = isBtStandbyMarkerActiveOnDevice();
                int apState = readWifiApState(ctx);
                int btState = readBtState();
                if (GPM_POLICY.shouldSuppressAaDisconnectRetry(apState, btState, hold, btStandby, now)) {
                    p.args[1] = Boolean.FALSE;
                    cancelGpmPending();
                    mod.log("park session: suppressed stock onDisconnected wireless retry during parked teardown");
                }
            }
        });
        mod.hook(cl, "gpm.receiver_service.connect_wireless_session", new MethodHook() {
            @Override
            protected void beforeHookedMethod(Param p) {
                if (!sInSelfConnect) {
                    cancelGpmPending();
                    Context ctx = sGalService instanceof Context ? (Context) sGalService : app.context;
                    int apState = readWifiApState(ctx);
                    int btState = readBtState();
                    if (mod.enabled()) {
                        long now = SystemClock.elapsedRealtime();
                        boolean hold = isHomeWifiOrParkedLeaseActiveOnDevice(now, readSysProp("init.svc.wpa_supplicant", ""));
                        boolean btStandby = isBtStandbyMarkerActiveOnDevice();
                        if (GPM_POLICY.shouldSuppressExternalAaConnect(apState, btState, hold, btStandby, now)) {
                            p.setResult(null);
                            mod.log("park session: suppressed external connectWirelessSession during parked teardown");
                            return;
                        }
                    }
                    if (apState == WIFI_AP_STATE_ENABLED && btState == BT_STATE_ON) {
                        GPM_POLICY.onExternalConnectWhileApReady();
                    }
                }
            }
        });

        ensureGpmReceivers(mod, cl, app.context);

        try {
            mod.onCarEvent(app, new CarEvents.Listener() {
                @Override
                public void onCarEvent(final String event) {
                    if (!mod.enabled()) return;
                    if (CarEvents.PARKED.equals(event) || CarEvents.SHUTDOWN.equals(event)) {
                        cancelGpmPending();
                        GPM_POLICY.noteAaPhone(connectedWirelessAddr(cl));
                        if (!GPM_POLICY.onParkOrShutdown(true, SystemClock.elapsedRealtime())) return;
                        FocusGuard.mainHandler().post(new Runnable() {
                            @Override
                            public void run() {
                                sendAaByeBye(mod, cl, event);
                            }
                        });
                    } else if (CarEvents.UNPARKED.equals(event) || CarEvents.WAKE.equals(event)) {
                        GPM_POLICY.onWakeOrUnpark();
                        scheduleGpmCheck(mod, cl, app.context, 1200L, null);
                        scheduleGpmCheck(mod, cl, app.context, 5200L, null);
                    }
                }
            });
        } catch (Throwable t) {
            mod.error("park session: GPM onCarEvent", t);
        }

        mod.log("park session: wireless Android Auto parked teardown & reconnect ready in " + app.processName);
    }

    public static void dipo(final ModContext mod, final LoadedApp app) {
        final ClassLoader cl = app.classLoader;
        final String[] required = {
            "dipo.carplay.session_started",
            "dipo.carplay.session_finalized",
            "dipo.carplay.disconnect",
            "dipo.carplay.restart_bonjour"
        };
        for (String id : required) {
            if (!Points.has(id)) {
                mod.log("park session: DiPO off on this car (" + id + " not mapped)");
                return;
            }
        }

        mod.hook(cl, "dipo.carplay.session_started", new MethodHook() {
            @Override
            protected void afterHookedMethod(Param p) {
                sCpService = p.thisObject;
                int transport = (p.args != null && p.args.length > 0 && p.args[0] instanceof Integer)
                        ? ((Integer) p.args[0]).intValue() : 0;
                DIPO_POLICY.onCpStarted(transport);
                FocusGuard.mainHandler().removeCallbacksAndMessages(DIPO_CHECK_TOKEN);
                ensureDipoReceivers(mod, cl, app.context);
            }
        });

        mod.hook(cl, "dipo.carplay.session_finalized", new MethodHook() {
            @Override
            protected void afterHookedMethod(Param p) {
                if (p.thisObject != null) sCpService = p.thisObject;
                DIPO_POLICY.onCpFinalized();
            }
        });

        ensureDipoReceivers(mod, cl, app.context);

        try {
            mod.onCarEvent(app, new CarEvents.Listener() {
                @Override
                public void onCarEvent(final String event) {
                    if (!mod.enabled()) return;
                    if (CarEvents.PARKED.equals(event) || CarEvents.SHUTDOWN.equals(event)) {
                        FocusGuard.mainHandler().removeCallbacksAndMessages(DIPO_CHECK_TOKEN);
                        if (!DIPO_POLICY.onParkOrShutdown(false)) return;
                        FocusGuard.mainHandler().post(new Runnable() {
                            @Override
                            public void run() {
                                Object cp = sCpService;
                                if (cp == null) return;
                                try {
                                    Object r = Points.call(cl, "dipo.carplay.disconnect", cp);
                                    mod.log("park session: CarPlay disconnect on " + event + " -> " + r);
                                } catch (Throwable t) {
                                    mod.error("park session: disconnectCarPlay", t);
                                }
                            }
                        });
                    } else if (CarEvents.UNPARKED.equals(event) || CarEvents.WAKE.equals(event)) {
                        DIPO_POLICY.onWakeOrUnpark();
                        scheduleDipoCheck(mod, cl, app.context, 900L);
                        scheduleDipoCheck(mod, cl, app.context, 3800L);
                    }
                }
            });
        } catch (Throwable t) {
            mod.error("park session: DiPO onCarEvent", t);
        }

        mod.log("park session: wireless CarPlay parked teardown & Bonjour resume ready in " + app.processName);
    }

    private static void ensureGpmReceivers(final ModContext mod, final ClassLoader cl, final Context ctx) {
        if (sGpmReceiverRegistered || ctx == null) return;
        Context appCtx = ctx.getApplicationContext() != null ? ctx.getApplicationContext() : ctx;
        synchronized (ParkSession.class) {
            if (sGpmReceiverRegistered) return;
            try {
                IntentFilter f = new IntentFilter();
                f.addAction(BluetoothDevice.ACTION_ACL_CONNECTED);
                f.addAction(BluetoothDevice.ACTION_ACL_DISCONNECTED);
                f.addAction(BluetoothAdapter.ACTION_STATE_CHANGED);
                f.addAction(ACTION_WIFI_AP_STATE_CHANGED);
                appCtx.registerReceiver(new BroadcastReceiver() {
                    @Override
                    public void onReceive(Context c, Intent intent) {
                        if (!mod.enabled() || intent == null) return;
                        String act = intent.getAction();
                        if (BluetoothDevice.ACTION_ACL_CONNECTED.equals(act)) {
                            BluetoothDevice dev = intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE);
                            String addr = dev != null ? dev.getAddress() : null;
                            if (addr != null && !addr.isEmpty()) {
                                GPM_POLICY.onAclConnected(addr);
                                scheduleGpmCheck(mod, cl, c, 400L, addr);
                            }
                        } else if (BluetoothDevice.ACTION_ACL_DISCONNECTED.equals(act)) {
                            BluetoothDevice dev = intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE);
                            String addr = dev != null ? dev.getAddress() : null;
                            if (addr != null && !addr.isEmpty()) {
                                GPM_POLICY.onAclDisconnected(addr);
                            }
                            cancelGpmPending();
                        } else if (BluetoothAdapter.ACTION_STATE_CHANGED.equals(act)) {
                            int st = intent.getIntExtra(BluetoothAdapter.EXTRA_STATE, -1);
                            if (st == BT_STATE_ON) {
                                scheduleGpmCheck(mod, cl, c, 900L, null);
                            } else if (st == BluetoothAdapter.STATE_OFF || st == BluetoothAdapter.STATE_TURNING_OFF) {
                                GPM_POLICY.onBtOff();
                                cancelGpmPending();
                            }
                        } else if (ACTION_WIFI_AP_STATE_CHANGED.equals(act)) {
                            int st = intent.getIntExtra(EXTRA_WIFI_AP_STATE, -1);
                            if (st == WIFI_AP_STATE_ENABLED) {
                                scheduleGpmCheck(mod, cl, c, 900L, null);
                            }
                        }
                    }
                }, f);
                sGpmReceiverRegistered = true;
            } catch (Throwable t) {
                mod.error("park session: GPM receiver", t);
            }
        }
    }

    private static void ensureDipoReceivers(final ModContext mod, final ClassLoader cl, final Context ctx) {
        if (sDipoReceiverRegistered || ctx == null) return;
        Context appCtx = ctx.getApplicationContext() != null ? ctx.getApplicationContext() : ctx;
        synchronized (ParkSession.class) {
            if (sDipoReceiverRegistered) return;
            try {
                IntentFilter f = new IntentFilter();
                f.addAction(BluetoothAdapter.ACTION_STATE_CHANGED);
                f.addAction(ACTION_WIFI_AP_STATE_CHANGED);
                appCtx.registerReceiver(new BroadcastReceiver() {
                    @Override
                    public void onReceive(Context c, Intent intent) {
                        if (!mod.enabled() || intent == null) return;
                        String act = intent.getAction();
                        if (BluetoothAdapter.ACTION_STATE_CHANGED.equals(act)) {
                            if (intent.getIntExtra(BluetoothAdapter.EXTRA_STATE, -1) == BT_STATE_ON) {
                                scheduleDipoCheck(mod, cl, c, 600L);
                            }
                        } else if (ACTION_WIFI_AP_STATE_CHANGED.equals(act)) {
                            if (intent.getIntExtra(EXTRA_WIFI_AP_STATE, -1) == WIFI_AP_STATE_ENABLED) {
                                scheduleDipoCheck(mod, cl, c, 600L);
                            }
                        }
                    }
                }, f);
                sDipoReceiverRegistered = true;
            } catch (Throwable t) {
                mod.error("park session: DiPO receiver", t);
            }
        }
    }

    private static void sendAaByeBye(ModContext mod, ClassLoader cl, String event) {
        Object svc = sGalService;
        if (svc == null) return;
        try {
            Object cm = Points.get(cl, "gpm.receiver_service.connection_manager", svc);
            if (cm != null) {
                Points.call(cl, "gpm.connection_manager.send_byebye", cm, Integer.valueOf(1));
                mod.log("park session: sent Android Auto ByeByeRequest(1) on " + event);
            }
        } catch (Throwable t) {
            mod.error("park session: send_byebye", t);
        }
    }

    private static void scheduleGpmCheck(
            final ModContext mod,
            final ClassLoader cl,
            final Context ctx,
            long delayMs,
            final String aclAddrOrNull) {
        if (ctx == null) return;
        Runnable r = new Runnable() {
            @Override
            public void run() {
                evaluateGpmReconnect(mod, cl, ctx, aclAddrOrNull);
            }
        };
        FocusGuard.mainHandler().postAtTime(r, GPM_CHECK_TOKEN, SystemClock.uptimeMillis() + Math.max(0L, delayMs));
    }

    private static void evaluateGpmReconnect(
            final ModContext mod,
            final ClassLoader cl,
            final Context ctx,
            final String aclAddrOrNull) {
        if (!mod.enabled() || sGalService == null || ctx == null) return;
        if (!connectedWirelessAddr(cl).isEmpty() || FocusGuard.isAndroidAutoConnected(ctx) || FocusGuard.isCarPlayConnected(ctx)) {
            return;
        }
        if (isPhoneCallActive(ctx)) {
            scheduleGpmCheck(mod, cl, ctx, 4000L, aclAddrOrNull);
            return;
        }
        long now = SystemClock.elapsedRealtime();
        boolean hold = isHomeWifiOrParkedLeaseActiveOnDevice(now, readSysProp("init.svc.wpa_supplicant", ""));
        int apState = readWifiApState(ctx);
        int btState = readBtState();
        int resumeMode = extractProjectionResumeModeOnDevice(now);
        String resumeAddr = extractProjectionResumeBtAddrOnDevice(now);

        String candidate = GPM_POLICY.lastAaPhone();
        if (candidate.isEmpty() && resumeMode == FocusPolicy.MODE_ANDROID_AUTO) {
            candidate = resumeAddr;
        }
        String coldBootCandidate = "";
        if (candidate.isEmpty() && apState == WIFI_AP_STATE_ENABLED && btState == BT_STATE_ON && !hold) {
            coldBootCandidate = resolveColdBootConnectedAaCandidate();
            candidate = coldBootCandidate;
        }
        final boolean isColdBootFallback = !coldBootCandidate.isEmpty();
        boolean btLinkUp = !candidate.isEmpty() && isTargetBtDeviceConnected(candidate);
        final String target = GPM_POLICY.selectAaReconnectTarget(
                apState, btState, hold, resumeMode, resumeAddr, coldBootCandidate, aclAddrOrNull, btLinkUp, now);
        if (target.isEmpty() || !isBondedOrUnknown(target)) {
            return;
        }

        long connectDelayMs = isColdBootFallback ? 3500L
                : ((aclAddrOrNull != null && !aclAddrOrNull.isEmpty()) ? 3200L : 2400L);
        FocusGuard.mainHandler().removeCallbacksAndMessages(GPM_CONNECT_TOKEN);
        Runnable connectRun = new Runnable() {
            @Override
            public void run() {
                if (!mod.enabled()) return;
                Object svc = sGalService;
                if (svc == null) return;
                if (!connectedWirelessAddr(cl).isEmpty()
                        || FocusGuard.isAndroidAutoConnected(ctx)
                        || FocusGuard.isCarPlayConnected(ctx)) {
                    return;
                }
                if (isPhoneCallActive(ctx)) {
                    if (isColdBootFallback) GPM_POLICY.releaseColdBootNudgeIfUnconnected();
                    scheduleGpmCheck(mod, cl, ctx, 4000L, target);
                    return;
                }
                long t = SystemClock.elapsedRealtime();
                if (isHomeWifiOrParkedLeaseActiveOnDevice(t, readSysProp("init.svc.wpa_supplicant", ""))) {
                    if (isColdBootFallback) GPM_POLICY.releaseColdBootNudgeIfUnconnected();
                    return;
                }
                if (readWifiApState(ctx) != WIFI_AP_STATE_ENABLED || readBtState() != BT_STATE_ON) {
                    if (isColdBootFallback) GPM_POLICY.releaseColdBootNudgeIfUnconnected();
                    return;
                }
                if (!isTargetBtDeviceConnected(target)) {
                    if (isColdBootFallback) GPM_POLICY.releaseColdBootNudgeIfUnconnected();
                    return;
                }
                try {
                    FocusGuard.onAaConnecting(mod, ctx);
                    sInSelfConnect = true;
                    try {
                        Points.call(cl, "gpm.receiver_service.connect_wireless_session", svc, target);
                    } finally {
                        sInSelfConnect = false;
                    }
                    mod.log(isColdBootFallback
                            ? "park session: requested cold-boot SoftAP-ready wireless Android Auto connect"
                            : "park session: requested wireless Android Auto reconnect");
                    scheduleGpmCheck(mod, cl, ctx, 6500L, null);
                } catch (Throwable ex) {
                    Throwable cause = ex.getCause() != null ? ex.getCause() : ex;
                    if (cause instanceof NullPointerException) {
                        mod.log("park session: wireless SPP handshake already in flight; skipping duplicate connect");
                    } else {
                        mod.error("park session: connect_wireless_session", ex);
                    }
                }
            }
        };
        FocusGuard.mainHandler().postAtTime(connectRun, GPM_CONNECT_TOKEN, SystemClock.uptimeMillis() + connectDelayMs);
    }

    private static void scheduleDipoCheck(
            final ModContext mod,
            final ClassLoader cl,
            final Context ctx,
            long delayMs) {
        if (ctx == null) return;
        Runnable r = new Runnable() {
            @Override
            public void run() {
                if (!mod.enabled() || ctx == null) return;
                Object cp = sCpService;
                if (cp == null || FocusGuard.isCarPlayConnected(ctx) || FocusGuard.isAndroidAutoConnected(ctx)) {
                    return;
                }
                long now = SystemClock.elapsedRealtime();
                boolean hold = isHomeWifiOrParkedLeaseActiveOnDevice(now, readSysProp("init.svc.wpa_supplicant", ""));
                int apState = readWifiApState(ctx);
                int btState = readBtState();
                int resumeMode = extractProjectionResumeModeOnDevice(now);
                if (!DIPO_POLICY.shouldRestartCarPlayBonjour(apState, btState, hold, resumeMode, now)) {
                    return;
                }
                try {
                    Object res = Points.call(cl, "dipo.carplay.restart_bonjour", cp);
                    mod.log("park session: CarPlay restartBonjour -> " + res);
                } catch (Throwable t) {
                    mod.error("park session: restart_bonjour", t);
                }
            }
        };
        FocusGuard.mainHandler().postAtTime(r, DIPO_CHECK_TOKEN, SystemClock.uptimeMillis() + Math.max(0L, delayMs));
    }

    private static void cancelGpmPending() {
        FocusGuard.mainHandler().removeCallbacksAndMessages(GPM_CONNECT_TOKEN);
        FocusGuard.mainHandler().removeCallbacksAndMessages(GPM_CHECK_TOKEN);
    }

    private static String connectedWirelessAddr(ClassLoader cl) {
        Object svc = sGalService;
        if (svc == null) return "";
        try {
            Object we = Points.get(cl, "gpm.receiver_service.wireless_explorer", svc);
            if (we == null) return "";
            Object dev = Points.call(cl, "gpm.wireless_explorer.connected_device", we);
            return dev instanceof String ? normalizeBtMac((String) dev) : "";
        } catch (Throwable ignored) {
            return "";
        }
    }

    private static int readWifiApState(Context ctx) {
        if (ctx == null) return -1;
        try {
            Object wifi = ctx.getSystemService(Context.WIFI_SERVICE);
            if (wifi == null) return -1;
            Object st = wifi.getClass().getMethod("getWifiApState").invoke(wifi);
            if (st instanceof Integer) return ((Integer) st).intValue();
            boolean on = Boolean.TRUE.equals(wifi.getClass().getMethod("isWifiApEnabled").invoke(wifi));
            return on ? WIFI_AP_STATE_ENABLED : -1;
        } catch (Throwable ignored) {
            return -1;
        }
    }

    private static int readBtState() {
        try {
            BluetoothAdapter bt = BluetoothAdapter.getDefaultAdapter();
            if (bt == null) return -1;
            return bt.isEnabled() ? BT_STATE_ON : bt.getState();
        } catch (Throwable ignored) {
            return -1;
        }
    }

    private static boolean isPhoneCallActive(Context c) {
        Object pp = getPpManager();
        if (pp != null) {
            if (invokePpBoolean(pp, "isBtCalling") || invokePpBoolean(pp, "isBtIncomingCall")) {
                return true;
            }
        }
        if (c != null) {
            try {
                AudioManager am = (AudioManager) c.getSystemService(Context.AUDIO_SERVICE);
                if (am != null) {
                    int m = am.getMode();
                    if (m == AudioManager.MODE_IN_CALL
                            || m == AudioManager.MODE_RINGTONE
                            || m == AudioManager.MODE_IN_COMMUNICATION) {
                        return true;
                    }
                }
            } catch (Throwable ignored) {}
            if (Points.has("framework.gpm_manager.new") && Points.has("framework.gpm_manager.is_call")) {
                try {
                    Object gpm = sGpmManager;
                    if (gpm == null && !sGpmManagerTried) {
                        sGpmManagerTried = true;
                        Context app = c.getApplicationContext() != null ? c.getApplicationContext() : c;
                        gpm = sGpmManager = Points.newInstance(null, "framework.gpm_manager.new", app);
                    }
                    if (gpm != null && Boolean.TRUE.equals(Points.call(null, "framework.gpm_manager.is_call", gpm))) {
                        return true;
                    }
                } catch (Throwable ignored) {}
            }
        }
        return false;
    }

    private static Object getPpManager() {
        Object pp = sPpManager;
        if (pp != null) return pp;
        try {
            if (!Points.has("framework.service_manager.get_service")) return null;
            IBinder b = (IBinder) Points.call(null, "framework.service_manager.get_service", null, "phoneprojection");
            if (b == null) return null;
            Class<?> stub = Class.forName("android.phoneprojection.IPPManager$Stub");
            pp = stub.getMethod("asInterface", IBinder.class).invoke(null, b);
            sPpManager = pp;
            return pp;
        } catch (Throwable t) {
            return null;
        }
    }

    private static String invokePpString(Object pp, String method) {
        try {
            Object r = pp.getClass().getMethod(method).invoke(pp);
            return r instanceof String ? (String) r : "";
        } catch (Throwable ignored) {
            return "";
        }
    }

    private static boolean invokePpBoolean(Object pp, String method) {
        try {
            Object r = pp.getClass().getMethod(method).invoke(pp);
            return Boolean.TRUE.equals(r);
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static boolean isTargetBtDeviceConnected(String normalizedMac) {
        if (normalizedMac == null || normalizedMac.isEmpty()) return false;
        if (GPM_POLICY.isAclConnected(normalizedMac)) {
            return true;
        }
        String hfp = "";
        String a2dp1 = "";
        String a2dp2 = "";
        String conn = "";
        String play = "";
        boolean withMe = false;
        boolean withOther = false;
        Object pp = getPpManager();
        if (pp != null) {
            hfp = invokePpString(pp, "getBtHfpConnectDevice");
            a2dp1 = invokePpString(pp, "getBtA2dp1ConnectDevice");
            a2dp2 = invokePpString(pp, "getBtA2dp2ConnectDevice");
            conn = invokePpString(pp, "getConnectedDeviceBtAddress");
            play = invokePpString(pp, "getPlayingBtAudioDevice");
            withMe = invokePpBoolean(pp, "isBtConnectwithMe");
            withOther = invokePpBoolean(pp, "isBtConnectwithOther")
                    || invokePpBoolean(pp, "isBtConnectWithOther");
        }
        boolean profileConnected = false;
        try {
            BluetoothAdapter bt = BluetoothAdapter.getDefaultAdapter();
            if (bt != null && bt.isEnabled()) {
                profileConnected = bt.getProfileConnectionState(1) == BluetoothAdapter.STATE_CONNECTED
                        || bt.getProfileConnectionState(2) == BluetoothAdapter.STATE_CONNECTED;
            }
        } catch (Throwable ignored) {}
        return isTargetBtLinkActive(
                normalizedMac, hfp, a2dp1, a2dp2, conn, play, withMe, withOther, profileConnected);
    }

    private static boolean isBondedOrUnknown(String normalizedMac) {
        try {
            BluetoothAdapter bt = BluetoothAdapter.getDefaultAdapter();
            if (bt == null) return true;
            Set<BluetoothDevice> bonded = bt.getBondedDevices();
            if (bonded == null || bonded.isEmpty()) return true;
            for (BluetoothDevice d : bonded) {
                if (d != null && normalizedMac.equals(normalizeBtMac(d.getAddress()))) {
                    return true;
                }
            }
            return false;
        } catch (Throwable ignored) {
            return true;
        }
    }

    private static String resolveColdBootConnectedAaCandidate() {
        String candidate = "";
        Object pp = getPpManager();
        if (pp != null) {
            if (invokePpBoolean(pp, "isCarPlayRunning") || invokePpBoolean(pp, "isCarPlayWifiRunning")) {
                return "";
            }
            String[] ppAddrs = {
                invokePpString(pp, "getBtHfpConnectDevice"),
                invokePpString(pp, "getConnectedDeviceBtAddress"),
                invokePpString(pp, "getBtA2dp1ConnectDevice")
            };
            for (int i = 0; i < ppAddrs.length; i++) {
                String m = normalizeBtMac(ppAddrs[i]);
                if (!m.isEmpty()) {
                    candidate = m;
                    break;
                }
            }
        }
        if (candidate.isEmpty()) {
            candidate = GPM_POLICY.singleAclConnectedPeer();
        }
        if (candidate.isEmpty() || !isBondedOrUnknown(candidate) || isAppleBluetoothDevice(candidate)) {
            return "";
        }
        return candidate;
    }

    private static boolean isAppleBluetoothDevice(String normalizedMac) {
        if (normalizedMac == null || normalizedMac.isEmpty()) return false;
        try {
            BluetoothAdapter bt = BluetoothAdapter.getDefaultAdapter();
            if (bt == null) return false;
            BluetoothDevice target = null;
            try {
                target = bt.getRemoteDevice(normalizedMac);
            } catch (Throwable ignored) {}
            if (target == null) {
                Set<BluetoothDevice> bonded = bt.getBondedDevices();
                if (bonded != null) {
                    for (BluetoothDevice d : bonded) {
                        if (d != null && normalizedMac.equals(normalizeBtMac(d.getAddress()))) {
                            target = d;
                            break;
                        }
                    }
                }
            }
            if (target == null) return false;
            int vendor = -1;
            try {
                Method gv = sGetVendor;
                if (gv == null && !sVendorResolved) {
                    try {
                        gv = BluetoothDevice.class.getMethod("getVendor");
                        sGetVendor = gv;
                    } catch (Throwable ignored) {
                    } finally {
                        sVendorResolved = true;
                    }
                }
                if (gv != null) {
                    Object v = gv.invoke(target);
                    if (v instanceof Integer) vendor = ((Integer) v).intValue();
                }
            } catch (Throwable ignored) {}
            String[] uuidStrs = null;
            try {
                ParcelUuid[] uuids = target.getUuids();
                if (uuids != null && uuids.length > 0) {
                    uuidStrs = new String[uuids.length];
                    for (int i = 0; i < uuids.length; i++) {
                        ParcelUuid u = uuids[i];
                        uuidStrs[i] = (u != null && u.getUuid() != null) ? u.getUuid().toString() : null;
                    }
                }
            } catch (Throwable ignored) {}
            String name = null;
            try {
                name = target.getName();
            } catch (Throwable ignored) {}
            return isAppleDeviceMetadata(vendor, uuidStrs, name);
        } catch (Throwable ignored) {
            return false;
        }
    }

    public static boolean isAppleDeviceMetadata(int vendorId, String[] uuidStrings, String deviceName) {
        if (vendorId == APPLE_VENDOR_ID) return true;
        if (uuidStrings != null) {
            for (int i = 0; i < uuidStrings.length; i++) {
                String u = uuidStrings[i];
                if (u == null) continue;
                if (UUID_APPLE_IAP.equalsIgnoreCase(u) || UUID_CARPLAY_WIRELESS.equalsIgnoreCase(u)) {
                    return true;
                }
            }
        }
        if (deviceName != null) {
            String lower = deviceName.toLowerCase(Locale.US);
            if (lower.contains("iphone") || lower.contains("ipad")) {
                return true;
            }
        }
        return false;
    }

    private static String readSysProp(String key, String fallback) {
        try {
            return (String) Class.forName("android.os.SystemProperties")
                    .getMethod("get", String.class, String.class)
                    .invoke(null, key, fallback);
        } catch (Throwable ignored) {
            return fallback;
        }
    }

    // ---- Pure-Java parked teardown, Home Wi-Fi wlan0 ownership & reconnect helpers ----

    public static String normalizeBtMac(String addr) {
        if (addr == null) return "";
        String s = addr.trim().toUpperCase(Locale.US);
        if (s.length() != 17 || "00:00:00:00:00:00".equals(s)) return "";
        for (int i = 0; i < 17; i++) {
            char c = s.charAt(i);
            if (i % 3 == 2) {
                if (c != ':') return "";
            } else {
                boolean hex = (c >= '0' && c <= '9') || (c >= 'A' && c <= 'F');
                if (!hex) return "";
            }
        }
        return s;
    }

    public static boolean isBtStandbyMarkerActiveOnDevice() {
        String curBoot = readSmallUtf8(new File("/proc/sys/kernel/random/boot_id")).trim();
        String ol = readSmallUtf8(new File("/dev/.openlink-bt")).trim();
        String bn = readSmallUtf8(new File("/dev/.hmgapi-bounce-bt")).trim();
        return isBtStandbyMarkerActive(curBoot, ol, bn);
    }

    public static boolean isBtStandbyMarkerActive(String curBootId, String openlinkBtMarker, String bounceBtMarker) {
        String boot = curBootId == null ? "" : curBootId.trim();
        if (boot.isEmpty()) return false;
        String ol = openlinkBtMarker == null ? "" : openlinkBtMarker.trim();
        String bn = bounceBtMarker == null ? "" : bounceBtMarker.trim();
        return (!ol.isEmpty() && boot.equals(ol)) || (!bn.isEmpty() && boot.equals(bn));
    }

    public static boolean isHomeWifiOrParkedLeaseActiveOnDevice(long nowElapsedMs, String wpaSupplicantProp) {
        String curBoot = readSmallUtf8(new File("/proc/sys/kernel/random/boot_id")).trim();
        String wifiJson = readSmallUtf8(new File("/data/hmgapi/public/wifi.json"));
        String openlinkLease = readSmallUtf8(new File("/data/hmgapi/public/openlink-keepawake.json"));
        String hmgLease = readSmallUtf8(new File("/data/hmgapi/public/keepawake.json"));
        return shouldSuppressBridgeForHomeWifiOrPark(
                curBoot, nowElapsedMs, wpaSupplicantProp, wifiJson, openlinkLease, hmgLease);
    }

    public static boolean shouldSuppressBridgeForHomeWifiOrPark(
            String curBootId,
            long nowElapsedMs,
            String wpaSupplicantProp,
            String wifiJson,
            String openlinkLeaseJson,
            String hmgLeaseJson) {
        if (isActiveFreshLeaseJson(openlinkLeaseJson, curBootId, nowElapsedMs)) {
            return true;
        }
        if (isActiveFreshLeaseJson(hmgLeaseJson, curBootId, nowElapsedMs)) {
            return true;
        }
        String st = extractJsonString(wifiJson, "state");
        if ("up".equalsIgnoreCase(st)
                || "searching".equalsIgnoreCase(st)
                || "nolease".equalsIgnoreCase(st)) {
            String wpa = wpaSupplicantProp == null ? "" : wpaSupplicantProp.trim();
            if ("running".equalsIgnoreCase(wpa)) {
                return true;
            }
        }
        return false;
    }

    public static int extractProjectionResumeModeOnDevice(long nowElapsedMs) {
        String curBoot = readSmallUtf8(new File("/proc/sys/kernel/random/boot_id")).trim();
        String resumeJson = readSmallUtf8(new File("/data/hmgapi/public/projection-resume.json"));
        if (!isStandbyProjectionResumeActive(curBoot, nowElapsedMs, resumeJson)) {
            return FocusPolicy.MODE_NONE;
        }
        long preMode = extractJsonLong(resumeJson, "preMode", -1L);
        if (preMode == FocusPolicy.MODE_CARPLAY || preMode == FocusPolicy.MODE_ANDROID_AUTO) {
            return (int) preMode;
        }
        return FocusPolicy.MODE_NONE;
    }

    public static String extractProjectionResumeBtAddrOnDevice(long nowElapsedMs) {
        String curBoot = readSmallUtf8(new File("/proc/sys/kernel/random/boot_id")).trim();
        String resumeJson = readSmallUtf8(new File("/data/hmgapi/public/projection-resume.json"));
        if (!isStandbyProjectionResumeActive(curBoot, nowElapsedMs, resumeJson)) {
            return "";
        }
        return normalizeBtMac(extractJsonString(resumeJson, "btAddr"));
    }

    public static boolean isStandbyProjectionResumeActive(
            String curBootId,
            long nowElapsedMs,
            String resumeJson) {
        if (resumeJson == null || resumeJson.isEmpty()) return false;
        long preMode = extractJsonLong(resumeJson, "preMode", -1L);
        if (preMode != FocusPolicy.MODE_CARPLAY && preMode != FocusPolicy.MODE_ANDROID_AUTO) {
            return false;
        }
        String boot = extractJsonString(resumeJson, "bootId");
        String cur = curBootId == null ? "" : curBootId.trim();
        if (!cur.isEmpty() && !boot.isEmpty() && !cur.equals(boot)) {
            return false;
        }
        long exp = extractJsonLong(resumeJson, "expiresAtElapsedMs", -1L);
        if (exp > 0L && nowElapsedMs >= exp) {
            return false;
        }
        long resumedAt = extractJsonLong(resumeJson, "resumedAtElapsedMs", -1L);
        if (resumedAt > 0L && nowElapsedMs > 0L && Math.abs(nowElapsedMs - resumedAt) > PROJECTION_RESUME_LEASE_MS) {
            return false;
        }
        return true;
    }

    public static boolean isTargetBtLinkActive(
            String targetBtAddr,
            String hfpAddr,
            String a2dp1Addr,
            String a2dp2Addr,
            String connectedAddr,
            String playingAddr,
            boolean btConnectWithMe,
            boolean btConnectWithOther,
            boolean profileConnected) {
        String target = normalizeBtMac(targetBtAddr);
        if (target.isEmpty()) return false;
        String[] addrs = { hfpAddr, a2dp1Addr, a2dp2Addr, connectedAddr, playingAddr };
        boolean sawOtherMac = false;
        for (int i = 0; i < addrs.length; i++) {
            String m = normalizeBtMac(addrs[i]);
            if (m.isEmpty()) continue;
            if (target.equals(m)) return true;
            sawOtherMac = true;
        }
        if (sawOtherMac) return false;
        return (btConnectWithMe || profileConnected) && !btConnectWithOther;
    }

    public static final class ParkSessionPolicy {
        public static final long BONJOUR_COOLDOWN_MS = 8_000L;
        public static final long AA_CONNECT_COOLDOWN_MS = 4_500L;
        public static final long PARK_TEARDOWN_GUARD_MS = 15_000L;
        public static final int MAX_AA_RETRIES = 2;

        private String lastAaPhone = "";
        private boolean aaUp;
        private boolean cpUp;
        private boolean hadWirelessCpThisBoot;
        private boolean parkedCycle;
        private boolean coldBootNudgeUsed;
        private boolean needsBonjourRestart;
        private long parkedTeardownSinceMs;
        private long lastBonjourRestartAtMs;
        private long lastAaConnectAtMs;
        private int aaRetryCount;
        private final Set<String> aclConnectedPeers = new HashSet<String>();

        public synchronized void noteAaPhone(String addr) {
            String m = normalizeBtMac(addr);
            if (!m.isEmpty()) {
                lastAaPhone = m;
            }
        }

        public synchronized String lastAaPhone() {
            return lastAaPhone;
        }

        public synchronized void onAclConnected(String addr) {
            String m = normalizeBtMac(addr);
            if (!m.isEmpty()) {
                aclConnectedPeers.add(m);
            }
        }

        public synchronized void onAclDisconnected(String addr) {
            String m = normalizeBtMac(addr);
            if (!m.isEmpty()) {
                aclConnectedPeers.remove(m);
            }
        }

        public synchronized void onBtOff() {
            aclConnectedPeers.clear();
        }

        public synchronized boolean isAclConnected(String addr) {
            String m = normalizeBtMac(addr);
            return !m.isEmpty() && aclConnectedPeers.contains(m);
        }

        public synchronized String singleAclConnectedPeer() {
            if (aclConnectedPeers.size() != 1) return "";
            for (String s : aclConnectedPeers) {
                return s;
            }
            return "";
        }

        public synchronized void onExternalConnectWhileApReady() {
            coldBootNudgeUsed = true;
        }

        public synchronized void releaseColdBootNudgeIfUnconnected() {
            if (!aaUp && lastAaPhone.isEmpty()) {
                coldBootNudgeUsed = false;
                lastAaConnectAtMs = 0L;
            }
        }

        public synchronized void onAaConnected(String wirelessExplorerAddr) {
            noteAaPhone(wirelessExplorerAddr);
            aaUp = true;
            coldBootNudgeUsed = true;
            parkedCycle = false;
            parkedTeardownSinceMs = 0L;
            aaRetryCount = 0;
        }

        public synchronized void onAaDisconnected(String wirelessExplorerAddr) {
            noteAaPhone(wirelessExplorerAddr);
            aaUp = false;
        }

        public synchronized void onCpStarted(int transport) {
            cpUp = true;
            coldBootNudgeUsed = true;
            parkedCycle = false;
            parkedTeardownSinceMs = 0L;
            needsBonjourRestart = false;
            if (transport == 1) {
                hadWirelessCpThisBoot = true;
            }
        }

        public synchronized void onCpFinalized() {
            cpUp = false;
        }

        public synchronized boolean onParkOrShutdown(boolean isGpm) {
            return onParkOrShutdown(isGpm, 0L);
        }

        public synchronized boolean onParkOrShutdown(boolean isGpm, long nowMs) {
            parkedCycle = true;
            aaRetryCount = 0;
            if (nowMs > 0L) {
                parkedTeardownSinceMs = nowMs;
            }
            if (isGpm) {
                return aaUp;
            }
            if (cpUp) {
                needsBonjourRestart = true;
                return true;
            }
            return false;
        }

        public synchronized void onWakeOrUnpark() {
            parkedCycle = true;
            parkedTeardownSinceMs = 0L;
            aaRetryCount = 0;
        }

        private boolean inParkTeardownWindow(long nowMs) {
            return parkedTeardownSinceMs > 0L
                    && nowMs >= parkedTeardownSinceMs
                    && (nowMs - parkedTeardownSinceMs) < PARK_TEARDOWN_GUARD_MS;
        }

        /**
         * Returns {@code true} when stock {@code GalReceiverService.onDisconnected(..., retry=true, ...)}
         * must be rewritten to {@code retry=false} so {@code ConnectionHandler} does not invoke
         * {@code WirelessExplorer.connectWireless} on a torn-down projection thread (causing
         * {@code NullPointerException} at {@code WirelessExplorer.setProjectionThread}).
         */
        public synchronized boolean shouldSuppressAaDisconnectRetry(
                int apState,
                int btState,
                boolean homeOrParkedHold,
                boolean btStandbyMarkerActive,
                long nowMs) {
            if (homeOrParkedHold || btStandbyMarkerActive || inParkTeardownWindow(nowMs)) {
                return true;
            }
            return apState != WIFI_AP_STATE_ENABLED || btState != BT_STATE_ON;
        }

        /**
         * Returns {@code true} when a non-self {@code GalReceiverService.connectWirelessSession(addr)}
         * call arrives during parked teardown / Home Wi-Fi / Bluetooth standby and must be skipped,
         * while still allowing early cold-boot calls when Bluetooth is ON and SoftAP is starting.
         */
        public synchronized boolean shouldSuppressExternalAaConnect(
                int apState,
                int btState,
                boolean homeOrParkedHold,
                boolean btStandbyMarkerActive,
                long nowMs) {
            if (homeOrParkedHold || btStandbyMarkerActive || inParkTeardownWindow(nowMs)) {
                return true;
            }
            return btState != BT_STATE_ON || apState == WIFI_AP_STATE_DISABLING;
        }

        public synchronized boolean shouldRestartCarPlayBonjour(
                int apState,
                int btState,
                boolean homeOrParkedHold,
                int resumeMode,
                long nowMs) {
            if (cpUp || aaUp || homeOrParkedHold) return false;
            if (apState != WIFI_AP_STATE_ENABLED || btState != BT_STATE_ON) return false;
            boolean needed = needsBonjourRestart
                    || (parkedCycle && hadWirelessCpThisBoot)
                    || resumeMode == FocusPolicy.MODE_CARPLAY;
            if (!needed) return false;
            if (lastBonjourRestartAtMs > 0L && nowMs - lastBonjourRestartAtMs < BONJOUR_COOLDOWN_MS) {
                return false;
            }
            needsBonjourRestart = false;
            parkedCycle = false;
            lastBonjourRestartAtMs = Math.max(1L, nowMs);
            return true;
        }

        public synchronized String selectAaReconnectTarget(
                int apState,
                int btState,
                boolean homeOrParkedHold,
                int resumeMode,
                String resumeBtAddr,
                String aclConnectedAddr,
                boolean targetBtConnected,
                long nowMs) {
            return selectAaReconnectTarget(
                    apState, btState, homeOrParkedHold, resumeMode, resumeBtAddr,
                    "", aclConnectedAddr, targetBtConnected, nowMs);
        }

        public synchronized String selectAaReconnectTarget(
                int apState,
                int btState,
                boolean homeOrParkedHold,
                int resumeMode,
                String resumeBtAddr,
                String coldBootFallbackAddr,
                String aclConnectedAddr,
                boolean targetBtConnected,
                long nowMs) {
            if (aaUp || cpUp || homeOrParkedHold) return "";
            if (apState != WIFI_AP_STATE_ENABLED || btState != BT_STATE_ON) return "";

            boolean usingColdBootFallback = false;
            String candidate = "";
            if (!lastAaPhone.isEmpty()) {
                candidate = lastAaPhone;
            } else if (resumeMode == FocusPolicy.MODE_ANDROID_AUTO) {
                candidate = normalizeBtMac(resumeBtAddr);
            } else if (!coldBootNudgeUsed && !parkedCycle && !hadWirelessCpThisBoot) {
                candidate = normalizeBtMac(coldBootFallbackAddr);
                usingColdBootFallback = !candidate.isEmpty();
            }
            if (candidate.isEmpty()) return "";

            if (usingColdBootFallback) {
                if (!targetBtConnected && !aclConnectedPeers.contains(candidate)) {
                    return "";
                }
                if (lastAaConnectAtMs > 0L && nowMs - lastAaConnectAtMs < AA_CONNECT_COOLDOWN_MS) {
                    return "";
                }
                coldBootNudgeUsed = true;
                lastAaConnectAtMs = Math.max(1L, nowMs);
                return candidate;
            }

            if (aclConnectedAddr != null && !aclConnectedAddr.isEmpty()) {
                String acl = normalizeBtMac(aclConnectedAddr);
                if (acl.isEmpty() || !acl.equals(candidate)) {
                    return "";
                }
                aclConnectedPeers.add(acl);
                if (lastAaConnectAtMs > 0L && nowMs - lastAaConnectAtMs < AA_CONNECT_COOLDOWN_MS) {
                    return "";
                }
                lastAaConnectAtMs = Math.max(1L, nowMs);
                parkedCycle = false;
                aaRetryCount = 0;
                return candidate;
            }

            if (!targetBtConnected && !aclConnectedPeers.contains(candidate)) {
                return "";
            }
            if (!parkedCycle && resumeMode != FocusPolicy.MODE_ANDROID_AUTO) {
                return "";
            }
            if (aaRetryCount >= MAX_AA_RETRIES) {
                parkedCycle = false;
                return "";
            }
            if (lastAaConnectAtMs > 0L && nowMs - lastAaConnectAtMs < AA_CONNECT_COOLDOWN_MS) {
                return "";
            }
            aaRetryCount++;
            if (aaRetryCount >= MAX_AA_RETRIES) {
                parkedCycle = false;
            }
            lastAaConnectAtMs = Math.max(1L, nowMs);
            return candidate;
        }
    }

    private static boolean isActiveFreshLeaseJson(String json, String curBootId, long nowElapsedMs) {
        if (json == null || json.isEmpty()) return false;
        if (!extractJsonBoolean(json, "active")) return false;
        if (extractJsonBoolean(json, "cutBy12vFloor")) return false;
        String boot = extractJsonString(json, "bootId");
        String cur = curBootId == null ? "" : curBootId.trim();
        if (!cur.isEmpty() && !boot.isEmpty() && !cur.equals(boot)) {
            return false;
        }
        long upd = extractJsonLong(json, "updatedAtElapsedMs", -1L);
        if (upd > 0L && nowElapsedMs > 0L && Math.abs(nowElapsedMs - upd) > LEASE_FRESHNESS_MS) {
            return false;
        }
        if (!extractJsonBoolean(json, "unlimited")) {
            long exp = extractJsonLong(json, "expiresAtElapsedMs", -1L);
            if (exp > 0L && nowElapsedMs >= exp) {
                return false;
            }
        }
        return true;
    }

    private static String extractJsonString(String json, String key) {
        if (json == null || json.isEmpty()) return "";
        int k = json.indexOf("\"" + key + "\"");
        if (k < 0) return "";
        int colon = json.indexOf(':', k + key.length() + 2);
        if (colon < 0) return "";
        int q1 = json.indexOf('"', colon + 1);
        if (q1 < 0) return "";
        int q2 = json.indexOf('"', q1 + 1);
        if (q2 < 0) return "";
        return json.substring(q1 + 1, q2).trim();
    }

    private static boolean extractJsonBoolean(String json, String key) {
        if (json == null || json.isEmpty()) return false;
        int k = json.indexOf("\"" + key + "\"");
        if (k < 0) return false;
        int colon = json.indexOf(':', k + key.length() + 2);
        if (colon < 0) return false;
        int i = colon + 1;
        while (i < json.length() && Character.isWhitespace(json.charAt(i))) i++;
        return json.regionMatches(true, i, "true", 0, 4);
    }

    private static long extractJsonLong(String json, String key, long fallback) {
        if (json == null || json.isEmpty()) return fallback;
        int k = json.indexOf("\"" + key + "\"");
        if (k < 0) return fallback;
        int colon = json.indexOf(':', k + key.length() + 2);
        if (colon < 0) return fallback;
        int i = colon + 1;
        while (i < json.length() && Character.isWhitespace(json.charAt(i))) i++;
        int start = i;
        if (i < json.length() && json.charAt(i) == '-') i++;
        while (i < json.length() && Character.isDigit(json.charAt(i))) i++;
        if (i == start || (i == start + 1 && json.charAt(start) == '-')) return fallback;
        try {
            return Long.parseLong(json.substring(start, i));
        } catch (NumberFormatException e) {
            return fallback;
        }
    }

    private static String readSmallUtf8(File f) {
        if (f == null || !f.isFile()) return "";
        FileInputStream in = null;
        try {
            in = new FileInputStream(f);
            byte[] buf = new byte[1024];
            int n = in.read(buf);
            return n > 0 ? new String(buf, 0, n, "UTF-8") : "";
        } catch (Throwable ignored) {
            return "";
        } finally {
            if (in != null) {
                try {
                    in.close();
                } catch (Throwable ignored) {}
            }
        }
    }
}
