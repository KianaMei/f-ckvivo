package dev.ganvivo.twspopup;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 不可变分体电量快照与短期投递缓存（含断连单调截断，防止旧连接的延迟/异步回调回灌污染新会话）。
 */
final class BatteryReading {

    static final String SOURCE_HFP = "hfp_aggregate";
    static final String SOURCE_METADATA = "android_metadata";
    static final String SOURCE_AIRPODS_BLE = "airpods_ble";
    static final String SOURCE_ENCO_RFCOMM = "enco_rfcomm";

    final String source;
    final long observedElapsedMs;
    final int left;
    final int right;
    final int box;
    final int charging;
    final int inCase;
    final boolean perPart;

    BatteryReading(
            String source,
            long observedElapsedMs,
            int left,
            int right,
            int box,
            int charging,
            int inCase,
            boolean perPart) {
        this.source = source == null ? SOURCE_HFP : source;
        this.observedElapsedMs = observedElapsedMs;
        this.left = validPercent(left);
        this.right = validPercent(right);
        this.box = validPercent(box);
        this.charging = charging & (PopupParams.LEFT | PopupParams.RIGHT | PopupParams.CASE);
        this.inCase = inCase & (PopupParams.LEFT | PopupParams.RIGHT);
        this.perPart = perPart;
    }

    static int validPercent(int v) {
        return (v >= 0 && v <= 100) ? v : -1;
    }

    boolean hasAnyLevel() {
        return left >= 0 || right >= 0 || box >= 0;
    }

    @Override
    public String toString() {
        return "source=" + source + " L=" + left + " R=" + right + " box=" + box
                + " chg=" + charging + " perPart=" + perPart;
    }

    /**
     * 每设备短期投递缓存（最多保留 16 台设备，有效期 10 秒），并记录每台设备的断连单调时间戳，
     * 用于拦截断连前排队的过期异步电量回报。
     */
    static final class DeliveryCache {
        static final long MAX_AGE_MS = 10_000L;
        private static final int MAX_SLOTS = 16;

        private static final class Slot {
            BatteryReading reading;
            long disconnectedAt = -1L;
        }

        private final Map<String, Slot> slots = new LinkedHashMap<String, Slot>();

        synchronized void recordDisconnect(String mac, long elapsedMs) {
            if (mac == null || mac.isEmpty() || elapsedMs < 0L) {
                return;
            }
            Slot slot = slots.get(mac);
            if (slot == null) {
                slot = new Slot();
            }
            if (elapsedMs > slot.disconnectedAt) {
                slot.disconnectedAt = elapsedMs;
            }
            if (slot.reading != null && slot.reading.observedElapsedMs <= slot.disconnectedAt) {
                slot.reading = null;
            }
            touch(mac, slot);
        }

        synchronized boolean isStaleAgainstDisconnect(String mac, long observedElapsedMs) {
            if (mac == null || observedElapsedMs < 0L) {
                return true;
            }
            Slot slot = slots.get(mac);
            return slot != null && observedElapsedMs <= slot.disconnectedAt;
        }

        synchronized boolean put(String mac, BatteryReading reading, long nowElapsedMs) {
            if (mac == null || mac.isEmpty() || reading == null || !reading.hasAnyLevel()) {
                return false;
            }
            if (reading.observedElapsedMs < 0L
                    || nowElapsedMs < reading.observedElapsedMs
                    || (nowElapsedMs - reading.observedElapsedMs) > MAX_AGE_MS) {
                return false;
            }
            Slot slot = slots.get(mac);
            if (slot == null) {
                slot = new Slot();
            }
            if (reading.observedElapsedMs <= slot.disconnectedAt) {
                return false;
            }
            if (slot.reading != null && reading.observedElapsedMs < slot.reading.observedElapsedMs) {
                return false;
            }
            slot.reading = reading;
            touch(mac, slot);
            return true;
        }

        synchronized BatteryReading getFresh(String mac, long nowElapsedMs) {
            if (mac == null || mac.isEmpty()) {
                return null;
            }
            Slot slot = slots.get(mac);
            if (slot == null || slot.reading == null) {
                return null;
            }
            BatteryReading r = slot.reading;
            if (r.observedElapsedMs <= slot.disconnectedAt
                    || nowElapsedMs < r.observedElapsedMs
                    || (nowElapsedMs - r.observedElapsedMs) > MAX_AGE_MS) {
                slot.reading = null;
                return null;
            }
            return r;
        }

        private void touch(String mac, Slot slot) {
            slots.remove(mac);
            slots.put(mac, slot);
            if (slots.size() > MAX_SLOTS) {
                slots.remove(slots.keySet().iterator().next());
            }
        }
    }
}
