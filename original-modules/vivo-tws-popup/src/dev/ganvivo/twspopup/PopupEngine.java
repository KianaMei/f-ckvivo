package dev.ganvivo.twspopup;

import android.app.Application;
import android.bluetooth.BluetoothClass;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothProfile;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;

import java.lang.reflect.Method;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;

import io.github.libxposed.api.XposedModule;

/**
 * 原生弹窗核心控制器（完全运行在 com.android.vivo.tws.vivotws 主进程内，免 Hook com.android.bluetooth）：
 * 1. 监听本进程内动态注册的 A2DP/HFP 连接、ACL 断连与电量变化广播，自动为任意非 vivo 第三方蓝牙耳机触发原生弹窗；
 * 2. 四层分体电量栈：Android 原生 Metadata(10..15) -> OPPO Enco/一加有界 RFCOMM / AirPods BLE 短扫 -> HFP 总电量兜底；
 * 3. 完整生命周期与竞态防线：断连单调截断过期回报、取消待执行延迟弹窗、归属校验防误关原厂 vivo TWS 弹窗；
 * 4. 监听 DongleBroadcastReceiver 自定义显式广播（SHOW / DISMISS / CONFIG），供本模块 App 预览与热改配置；
 * 5. 接管 TwsFastPairViewServerManager.onClick(String)，让第三方弹窗的关闭按钮、点击空白与自动关闭完全生效。
 */
final class PopupEngine {

    static final String ACTION_PREFIX = "dev.ganvivo.twspopup.";
    static final String ACTION_SHOW = ACTION_PREFIX + "SHOW";
    static final String ACTION_DISMISS = ACTION_PREFIX + "DISMISS";
    static final String ACTION_CONFIG = ACTION_PREFIX + "CONFIG";

    private static final String A2DP_STATE = "android.bluetooth.a2dp.profile.action.CONNECTION_STATE_CHANGED";
    private static final String HEADSET_STATE = "android.bluetooth.headset.profile.action.CONNECTION_STATE_CHANGED";
    private static final String BATTERY_CHANGED = "android.bluetooth.device.action.BATTERY_LEVEL_CHANGED";
    private static final String ACL_DISCONNECTED = BluetoothDevice.ACTION_ACL_DISCONNECTED;
    private static final String EXTRA_BATTERY = "android.bluetooth.device.extra.BATTERY_LEVEL";

    private static final int CLICK_CLOSE = 1;
    private static final long REBIND_DELAY_MS = 650L;
    private static final long CONNECTING_MS = 1600L;
    private static final long SAME_CONN_DEBOUNCE_MS = 15_000L;
    private static final long BATTERY_FOLLOW_UP_MS = 22_000L;
    private static final long SETTLE_DELAY_MS = 1_100L;

    private static final String[] NATIVE_VIVO_PREFIXES = {
            "vivo tws", "vivo buds", "vivo wireless", "iqoo tws", "iqoo wireless"
    };

    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final Map<String, Long> LAST_SHOWN = new HashMap<String, Long>();
    private static final BatteryReading.DeliveryCache BATTERY_CACHE = new BatteryReading.DeliveryCache();

    private static VivoTwsBridge sBridge;
    private static Session sSession;
    private static int sGen;
    private static volatile boolean sBtReceiverRegistered;

    // 待执行的延迟弹窗追踪（用于断连/新设备到来时取消过期任务）
    private static Runnable sPendingSettle;
    private static String sPendingSettleMac;
    private static long sPendingSettleAt;
    private static String sPendingOpenMac;
    private static long sPendingOpenAt;

    private static final class Session {
        final Object manager;
        final Object rawBean;
        final Object dataRef;
        PopupParams params;
        int state;
        boolean perPartLocked;

        Session(Object manager, Object rawBean, Object dataRef, PopupParams params, boolean perPartLocked) {
            this.manager = manager;
            this.rawBean = rawBean;
            this.dataRef = dataRef;
            this.params = params;
            this.state = params.state;
            this.perPartLocked = perPartLocked;
        }
    }

    private PopupEngine() {
    }

    static void install(XposedModule module, ClassLoader cl) throws ReflectiveOperationException {
        if (sBridge != null) {
            return;
        }
        sBridge = new VivoTwsBridge(cl);

        // 1. Hook DongleBroadcastReceiver.onReceive：处理本模块 App 的预览/关闭/配置同步命令
        Method onReceive = Hooks.findMethod(sBridge.triggerReceiverCls, "onReceive", Context.class, Intent.class);
        Hooks.hook(module, onReceive, chain -> {
            Context ctx = (Context) chain.getArgs().get(0);
            Intent in = (Intent) chain.getArgs().get(1);
            String action = in != null ? in.getAction() : null;
            if (ctx == null || action == null || !action.startsWith(ACTION_PREFIX)) {
                return chain.proceed();
            }
            try {
                Application app = (Application) ctx.getApplicationContext();
                ensureBtReceiverRegistered(app);
                handleCommand(app, action, in);
            } catch (Throwable t) {
                Logx.w("command failed: " + action, t);
            }
            return null;
        });

        // 2. Hook TwsFastPairViewServerManager.onClick(String)：响应弹窗上的关闭/连接按钮
        Hooks.hook(module, sBridge.onClickMethod, chain -> {
            Object res = chain.proceed();
            try {
                onPopupClick(chain.getThisObject(), String.valueOf(chain.getArgs().get(0)));
            } catch (Throwable t) {
                Logx.w("onPopupClick failed", t);
            }
            return res;
        });

        // 3. Hook Application.onCreate：主进程一启动即注册蓝牙自动弹窗监听（免 Hook com.android.bluetooth）
        Method appOnCreate = Hooks.findMethod(Application.class, "onCreate");
        Hooks.hook(module, appOnCreate, chain -> {
            Object res = chain.proceed();
            if (chain.getThisObject() instanceof Application) {
                ensureBtReceiverRegistered((Application) chain.getThisObject());
            }
            return res;
        });

        // 4. 顺带在 TwsFastPairViewServerManager.getInstance 兜底确保已注册（防止 onCreate 早于 hook）
        Method getInst = Hooks.findMethod(sBridge.managerCls, "getInstance", Application.class);
        Hooks.hook(module, getInst, chain -> {
            Object res = chain.proceed();
            if (!chain.getArgs().isEmpty() && chain.getArgs().get(0) instanceof Application) {
                ensureBtReceiverRegistered((Application) chain.getArgs().get(0));
            }
            return res;
        });

        Logx.i("PopupEngine " + LibXposedEntry.VERSION + " installed cleanly in " + VivoTwsBridge.PACKAGE);
    }

    private static void ensureBtReceiverRegistered(final Application app) {
        if (sBtReceiverRegistered || app == null) {
            return;
        }
        synchronized (PopupEngine.class) {
            if (sBtReceiverRegistered) {
                return;
            }
            try {
                IntentFilter filter = new IntentFilter();
                filter.addAction(A2DP_STATE);
                filter.addAction(HEADSET_STATE);
                filter.addAction(BATTERY_CHANGED);
                filter.addAction(ACL_DISCONNECTED);
                BroadcastReceiver rx = new BroadcastReceiver() {
                    @Override
                    public void onReceive(Context context, Intent intent) {
                        onBluetoothEvent(app, intent);
                    }
                };
                if (Build.VERSION.SDK_INT >= 33) {
                    app.registerReceiver(rx, filter, Context.RECEIVER_EXPORTED);
                } else {
                    app.registerReceiver(rx, filter);
                }
                sBtReceiverRegistered = true;
                Logx.i("In-process Bluetooth watcher registered (zero bluetooth-process hook)");
            } catch (Throwable t) {
                Logx.w("register Bluetooth watcher failed", t);
            }
        }
    }

    private static void onBluetoothEvent(final Application app, Intent in) {
        if (in == null || in.getAction() == null) {
            return;
        }
        try {
            final String action = in.getAction();
            final BluetoothDevice dev = in.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE);
            if (dev == null) {
                return;
            }
            final String mac = dev.getAddress();
            final long now = SystemClock.elapsedRealtime();

            // 断连事件优先处理（即使 autoEnabled 刚被关掉，也应清理未完成任务与旧缓存）
            if (ACL_DISCONNECTED.equals(action)) {
                handleDeviceDisconnected(mac, now, "ACL_DISCONNECTED");
                return;
            }
            if (A2DP_STATE.equals(action) || HEADSET_STATE.equals(action)) {
                int state = in.getIntExtra(BluetoothProfile.EXTRA_STATE, -1);
                if (state == BluetoothProfile.STATE_DISCONNECTED) {
                    handleDeviceDisconnected(mac, now, action);
                    return;
                }
                if (state != BluetoothProfile.STATE_CONNECTED) {
                    return;
                }
            }

            final TwsConfigStore cfg = TwsConfigStore.load(app);
            if (!cfg.autoEnabled) {
                return;
            }
            final String name = deviceNameOf(dev);
            if (!shouldPopupForDevice(dev, name, cfg)) {
                return;
            }

            Long prev = LAST_SHOWN.get(mac);

            if (BATTERY_CHANGED.equals(action)) {
                if (prev != null && (now - prev.longValue()) < BATTERY_FOLLOW_UP_MS) {
                    if (cfg.metadataBattery) {
                        BatteryReading meta = AndroidMetadataBatteryReader.read(dev, now);
                        if (meta != null) {
                            onAsyncBatteryReading(app, dev, name, meta, cfg);
                            return;
                        }
                    }
                    // 若当前会话已锁定更精细的分体电量，则不让聚合 HFP 电量覆盖分体 L/R/盒显示
                    Session cur = sSession;
                    if (cur != null && cur.perPartLocked && mac != null && mac.equalsIgnoreCase(cur.params.mac)) {
                        return;
                    }
                    int bat = in.getIntExtra(EXTRA_BATTERY, -1);
                    if (bat >= 0) {
                        PopupParams update = PopupParams.forConnectedDevice(
                                dev, name, bat, bat, -1, 0,
                                PopupParams.LEFT | PopupParams.RIGHT, true, cfg);
                        show(app, update, false, now);
                    }
                }
                return;
            }

            // A2DP / HEADSET STATE_CONNECTED
            if (prev != null && (now - prev.longValue()) < SAME_CONN_DEBOUNCE_MS) {
                return;
            }
            LAST_SHOWN.put(mac, Long.valueOf(now));

            cancelPendingSettle();
            AirPodsBleScanner.stop();
            EncoRfcommClient.cancel(null);

            final long connectedAt = now;
            final Runnable settleTask = new Runnable() {
                @Override
                public void run() {
                    if (sPendingSettle != this) {
                        return;
                    }
                    sPendingSettle = null;
                    sPendingSettleMac = null;
                    if (BATTERY_CACHE.isStaleAgainstDisconnect(mac, connectedAt)) {
                        Logx.i("Aborted stale settle popup after disconnect: " + mac);
                        return;
                    }
                    dispatchConnectedPopup(app, dev, mac, name, connectedAt, cfg);
                }
            };
            sPendingSettle = settleTask;
            sPendingSettleMac = mac;
            sPendingSettleAt = connectedAt;
            // 留给 vivo 原厂 BLE 弹窗 1.1s 抢先机会；若原厂已经在弹（mData!=null 且非本模块 session）则让位
            MAIN.postDelayed(settleTask, SETTLE_DELAY_MS);
        } catch (Throwable t) {
            Logx.w("onBluetoothEvent error", t);
        }
    }

    private static void dispatchConnectedPopup(
            final Application app,
            final BluetoothDevice dev,
            final String mac,
            final String name,
            final long connectedAt,
            final TwsConfigStore cfg) {
        try {
            Object mgr = sBridge.getManager(app);
            Object curData = sBridge.getCurrentData(mgr);
            if (curData != null && (sSession == null || sSession.dataRef != curData)) {
                Logx.i("Native vivo TWS popup already showing, yield for " + name);
                return;
            }

            long now = SystemClock.elapsedRealtime();
            BatteryReading initial = BATTERY_CACHE.getFresh(mac, now);
            if (initial == null && cfg.metadataBattery) {
                initial = AndroidMetadataBatteryReader.read(dev, now);
                if (initial != null) {
                    BATTERY_CACHE.put(mac, initial, now);
                    Logx.i("Initial metadata battery: " + initial);
                }
            }

            PopupParams req;
            boolean perPart;
            if (initial != null) {
                req = PopupParams.forConnectedDevice(
                        dev, name, initial.left, initial.right, initial.box,
                        initial.charging, initial.inCase, false, cfg);
                perPart = initial.perPart;
            } else {
                int bat = queryHfpBattery(dev);
                req = PopupParams.forConnectedDevice(
                        dev, name, bat, bat, -1, 0,
                        PopupParams.LEFT | PopupParams.RIGHT, false, cfg);
                perPart = false;
            }
            show(app, req, perPart, connectedAt);

            // 分层分体电量增强：Enco/一加走有界 RFCOMM，其余兼容耳机走 AirPods BLE 短扫
            boolean isEnco = cfg.encoRfcomm && EncoRfcommClient.isCandidateDevice(dev, name);
            if (isEnco) {
                EncoRfcommClient.start(dev, (reportedMac, reading) -> MAIN.post(() ->
                        onAsyncBatteryReading(app, dev, name, reading, cfg)));
            } else if (cfg.airpodsBle) {
                AirPodsBleScanner.startBurstScan((l, r, b, chg, inC) -> MAIN.post(() -> {
                    BatteryReading reading = new BatteryReading(
                            BatteryReading.SOURCE_AIRPODS_BLE,
                            SystemClock.elapsedRealtime(),
                            l, r, b, chg, inC, true);
                    onAsyncBatteryReading(app, dev, name, reading, cfg);
                }));
            }
        } catch (Throwable t) {
            Logx.w("auto popup dispatch failed", t);
        }
    }

    private static void onAsyncBatteryReading(
            Application app,
            BluetoothDevice dev,
            String name,
            BatteryReading reading,
            TwsConfigStore cfg) {
        if (dev == null || reading == null || !reading.hasAnyLevel()) {
            return;
        }
        String mac = dev.getAddress();
        long now = SystemClock.elapsedRealtime();
        if (!BATTERY_CACHE.put(mac, reading, now)) {
            Logx.i("Dropped stale/rejected battery reading for " + mac + ": " + reading);
            return;
        }
        try {
            // 仅原地刷新已打开的同设备弹窗，绝不重新弹出用户已手动关闭的卡片
            PopupParams enriched = PopupParams.forConnectedDevice(
                    dev, name, reading.left, reading.right, reading.box,
                    reading.charging, reading.inCase, true, cfg);
            show(app, enriched, reading.perPart, reading.observedElapsedMs);
        } catch (Throwable t) {
            Logx.w("apply async battery reading failed", t);
        }
    }

    private static void handleDeviceDisconnected(String mac, long disconnectedAt, String reason) {
        if (mac == null || mac.isEmpty()) {
            return;
        }
        BATTERY_CACHE.recordDisconnect(mac, disconnectedAt);
        LAST_SHOWN.remove(mac);
        EncoRfcommClient.cancel(mac);

        if (sPendingSettle != null
                && mac.equalsIgnoreCase(sPendingSettleMac)
                && disconnectedAt >= sPendingSettleAt) {
            cancelPendingSettle();
            AirPodsBleScanner.stop();
            Logx.i("Cancelled pending settle popup on disconnect: " + mac + " (" + reason + ")");
        }

        if (sPendingOpenMac != null
                && mac.equalsIgnoreCase(sPendingOpenMac)
                && disconnectedAt >= sPendingOpenAt) {
            sPendingOpenMac = null;
            sGen++;
            AirPodsBleScanner.stop();
            Logx.i("Cancelled pending rebind popup on disconnect: " + mac + " (" + reason + ")");
        }

        Session s = sSession;
        if (s != null && mac.equalsIgnoreCase(s.params.mac)) {
            AirPodsBleScanner.stop();
            try {
                // 仅当当前界面仍属于本模块弹窗时才主动关闭，避免误关后到的原厂 vivo TWS 弹窗
                if (sBridge.getCurrentData(s.manager) == s.dataRef) {
                    closeSession("disconnected " + mac + " (" + reason + ")");
                } else {
                    sSession = null;
                    Logx.i("Popup superseded by native/other session, skip close on disconnect: " + mac);
                }
            } catch (Throwable t) {
                sSession = null;
                Logx.w("disconnect close check failed", t);
            }
        }
    }

    private static void cancelPendingSettle() {
        if (sPendingSettle != null) {
            MAIN.removeCallbacks(sPendingSettle);
            sPendingSettle = null;
            sPendingSettleMac = null;
        }
    }

    private static boolean shouldPopupForDevice(BluetoothDevice dev, String name, TwsConfigStore cfg) {
        String filter = cfg.filterKeywords == null ? "" : cfg.filterKeywords.trim();
        if (!filter.isEmpty()) {
            String lowName = name == null ? "" : name.toLowerCase(Locale.ROOT);
            String mac = dev.getAddress() == null ? "" : dev.getAddress().toLowerCase(Locale.ROOT);
            for (String token : filter.split("[,，;；\\s]+")) {
                String k = token.trim().toLowerCase(Locale.ROOT);
                if (!k.isEmpty() && (lowName.contains(k) || mac.equals(k))) {
                    return true;
                }
            }
            return false;
        }

        // 未填关键词：放行全部非 vivo 原厂的音频设备
        if (name != null) {
            String low = name.toLowerCase(Locale.ROOT);
            for (String prefix : NATIVE_VIVO_PREFIXES) {
                if (low.startsWith(prefix)) {
                    return false;
                }
            }
        }
        try {
            BluetoothClass btClass = dev.getBluetoothClass();
            if (btClass != null && btClass.getMajorDeviceClass() != BluetoothClass.Device.Major.AUDIO_VIDEO
                    && btClass.getMajorDeviceClass() != BluetoothClass.Device.Major.UNCATEGORIZED) {
                return false;
            }
        } catch (Throwable ignored) {
        }
        return true;
    }

    private static void handleCommand(Application app, String action, Intent in) throws Exception {
        if (ACTION_CONFIG.equals(action)) {
            TwsConfigStore saved = TwsConfigStore.saveFromIntent(app, in);
            Logx.i("Config synced: model=" + saved.defaultModel
                    + " auto=" + saved.autoEnabled
                    + " metadata=" + saved.metadataBattery
                    + " airpodsBle=" + saved.airpodsBle
                    + " encoRfcomm=" + saved.encoRfcomm
                    + " filter=" + saved.filterKeywords);
            return;
        }
        if (ACTION_DISMISS.equals(action)) {
            cancelPendingSettle();
            closeSession("dismiss command");
            return;
        }
        if (ACTION_SHOW.equals(action)) {
            TwsConfigStore cfg = TwsConfigStore.load(app);
            show(app, PopupParams.fromIntent(in, cfg), false, SystemClock.elapsedRealtime());
        }
    }

    private static void show(
            final Application app,
            final PopupParams req,
            final boolean perPart,
            final long eventElapsedMs) throws Exception {
        final Object mgr = sBridge.getManager(app);
        Object curData = sBridge.getCurrentData(mgr);
        boolean bound = sBridge.isBound(mgr);

        Session s = sSession;
        if (s != null && bound && curData == s.dataRef && s.state == req.state && s.params.sameDevice(req)) {
            s.params = req;
            if (perPart) {
                s.perPartLocked = true;
            }
            sBridge.applyDynamicState(s.rawBean, req, s.state);
            sBridge.push(mgr, s.rawBean);
            Logx.i("Popup updated in-place: " + req);
            return;
        }
        if (req.updateOnly) {
            return;
        }

        final int gen = ++sGen;
        sSession = null;
        sPendingOpenMac = req.btDevice != null ? req.mac : null;
        sPendingOpenAt = eventElapsedMs;
        if (curData != null || bound) {
            sBridge.reset(mgr);
        }
        Runnable openTask = () -> {
            if (gen == sGen) {
                sPendingOpenMac = null;
                openNow(app, mgr, req, perPart, gen);
            }
        };
        if (bound) {
            MAIN.postDelayed(openTask, REBIND_DELAY_MS);
        } else {
            openTask.run();
        }
    }

    private static void openNow(Application app, Object mgr, PopupParams req, boolean perPart, final int gen) {
        try {
            // 在真正渲染前再读一次短期缓存，及时吸收 rebind 延迟 650ms 内到达的分体电量回报
            boolean lockedPerPart = perPart;
            if (req.btDevice != null) {
                BatteryReading fresh = BATTERY_CACHE.getFresh(req.mac, SystemClock.elapsedRealtime());
                if (fresh != null) {
                    req.left = fresh.left;
                    req.right = fresh.right;
                    req.box = fresh.box;
                    req.charging = fresh.charging;
                    req.inCase = fresh.inCase;
                    if (fresh.perPart) {
                        lockedPerPart = true;
                    }
                }
            }
            Object rawBean = sBridge.buildBean(app, req);
            if (rawBean == null) {
                return;
            }
            sBridge.push(mgr, rawBean);
            Object data = sBridge.getCurrentData(mgr);
            if (data == null) {
                Logx.w("vivotws manager rejected popup data for " + req);
                return;
            }
            sSession = new Session(mgr, rawBean, data, req, lockedPerPart);
            Logx.i("Popup shown: " + req + " perPart=" + lockedPerPart);
            if (req.timeoutSec > 0) {
                MAIN.postDelayed(() -> {
                    if (gen == sGen) {
                        closeSession("timeout " + req.timeoutSec + "s");
                    }
                }, req.timeoutSec * 1000L);
            }
        } catch (Throwable t) {
            Logx.w("openNow failed for " + req, t);
        }
    }

    private static void onPopupClick(Object mgr, String codeStr) {
        Session s = sSession;
        if (s == null || sBridge.getCurrentData(mgr) != s.dataRef) {
            return;
        }
        int code;
        try {
            code = Integer.parseInt(codeStr);
        } catch (NumberFormatException ignored) {
            return;
        }
        if (code != CLICK_CLOSE && s.state < PopupParams.STATE_CONNECTING) {
            final int gen = sGen;
            s.state = PopupParams.STATE_CONNECTING;
            sBridge.applyDynamicState(s.rawBean, s.params, s.state);
            sBridge.push(s.manager, s.rawBean);
            MAIN.postDelayed(() -> {
                if (gen != sGen || sSession != s) {
                    return;
                }
                try {
                    s.state = PopupParams.STATE_CONNECTED;
                    sBridge.applyDynamicState(s.rawBean, s.params, s.state);
                    sBridge.push(s.manager, s.rawBean);
                } catch (Throwable ignored) {
                }
            }, CONNECTING_MS);
        } else {
            closeSession("popup click=" + code);
        }
    }

    private static void closeSession(String reason) {
        AirPodsBleScanner.stop();
        EncoRfcommClient.cancel(null);
        sPendingOpenMac = null;
        Session s = sSession;
        sSession = null;
        sGen++;
        if (s != null) {
            try {
                if (sBridge.getCurrentData(s.manager) == s.dataRef) {
                    sBridge.close(s.manager);
                    Logx.i("Popup closed: " + reason);
                } else {
                    Logx.i("Popup already replaced, skipped close: " + reason);
                }
            } catch (Throwable t) {
                Logx.w("closeSession error", t);
            }
        }
    }

    private static String deviceNameOf(BluetoothDevice dev) {
        try {
            String alias = Build.VERSION.SDK_INT >= 30 ? dev.getAlias() : null;
            if (alias != null && !alias.trim().isEmpty()) {
                return alias.trim();
            }
            return dev.getName();
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static int queryHfpBattery(BluetoothDevice dev) {
        try {
            Method m = BluetoothDevice.class.getMethod("getBatteryLevel");
            Object v = m.invoke(dev);
            return (v instanceof Integer) ? ((Integer) v).intValue() : -1;
        } catch (Throwable ignored) {
            return -1;
        }
    }
}
