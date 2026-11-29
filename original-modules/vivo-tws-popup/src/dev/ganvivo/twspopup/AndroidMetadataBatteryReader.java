package dev.ganvivo.twspopup;

import android.bluetooth.BluetoothDevice;

import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;

/**
 * 通过 Android 原生 {@code BluetoothDevice.getMetadata(int)}（AOSP 键 10..15）读取分体左/右/盒电量与充电态。
 *
 * <p>零额外蓝牙/BLE 射频开销，支持 Google Fast Pair、Sony、Pixel Buds、Galaxy Buds、Nothing 等
 * 向系统 Bluetooth 协议栈上报分体元数据的耳机；任意单个键读取失败不会影响其余键，全部缺失时返回 {@code null}。</p>
 */
final class AndroidMetadataBatteryReader {

    // AOSP BluetoothDevice.METADATA_UNTETHERED_* 常量
    private static final int KEY_LEFT_BATTERY = 10;
    private static final int KEY_RIGHT_BATTERY = 11;
    private static final int KEY_CASE_BATTERY = 12;
    private static final int KEY_LEFT_CHARGING = 13;
    private static final int KEY_RIGHT_CHARGING = 14;
    private static final int KEY_CASE_CHARGING = 15;

    private static volatile boolean sResolved;
    private static Method sGetMetadataMethod;

    private AndroidMetadataBatteryReader() {
    }

    static BatteryReading read(BluetoothDevice device, long nowElapsedMs) {
        if (device == null) {
            return null;
        }
        Method getter = resolveGetter();
        if (getter == null) {
            return null;
        }
        int left = parsePercent(invokeKey(getter, device, KEY_LEFT_BATTERY));
        int right = parsePercent(invokeKey(getter, device, KEY_RIGHT_BATTERY));
        int box = parsePercent(invokeKey(getter, device, KEY_CASE_BATTERY));
        if (left < 0 && right < 0 && box < 0) {
            return null;
        }
        int charging = 0;
        if (Boolean.TRUE.equals(parseCharging(invokeKey(getter, device, KEY_LEFT_CHARGING)))) {
            charging |= PopupParams.LEFT;
        }
        if (Boolean.TRUE.equals(parseCharging(invokeKey(getter, device, KEY_RIGHT_CHARGING)))) {
            charging |= PopupParams.RIGHT;
        }
        if (Boolean.TRUE.equals(parseCharging(invokeKey(getter, device, KEY_CASE_CHARGING)))) {
            charging |= PopupParams.CASE;
        }
        int inCase = 0;
        if (left >= 0) {
            inCase |= PopupParams.LEFT;
        }
        if (right >= 0) {
            inCase |= PopupParams.RIGHT;
        }
        if (inCase == 0) {
            inCase = PopupParams.LEFT | PopupParams.RIGHT;
        }
        return new BatteryReading(
                BatteryReading.SOURCE_METADATA,
                nowElapsedMs,
                left,
                right,
                box,
                charging,
                inCase,
                true);
    }

    private static Method resolveGetter() {
        if (!sResolved) {
            synchronized (AndroidMetadataBatteryReader.class) {
                if (!sResolved) {
                    try {
                        Method m = BluetoothDevice.class.getMethod("getMetadata", int.class);
                        m.setAccessible(true);
                        sGetMetadataMethod = m;
                    } catch (Throwable ignored) {
                        sGetMetadataMethod = null;
                    }
                    sResolved = true;
                }
            }
        }
        return sGetMetadataMethod;
    }

    private static byte[] invokeKey(Method getter, BluetoothDevice device, int key) {
        try {
            Object raw = getter.invoke(device, Integer.valueOf(key));
            return raw instanceof byte[] ? (byte[]) raw : null;
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static int parsePercent(byte[] raw) {
        String s = decodeText(raw);
        if (s == null || s.length() > 3) {
            return -1;
        }
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c < '0' || c > '9') {
                return -1;
            }
        }
        try {
            return BatteryReading.validPercent(Integer.parseInt(s));
        } catch (NumberFormatException ignored) {
            return -1;
        }
    }

    private static Boolean parseCharging(byte[] raw) {
        String s = decodeText(raw);
        if ("true".equalsIgnoreCase(s)) {
            return Boolean.TRUE;
        }
        if ("false".equalsIgnoreCase(s)) {
            return Boolean.FALSE;
        }
        return null;
    }

    private static String decodeText(byte[] raw) {
        if (raw == null || raw.length == 0 || raw.length > 16) {
            return null;
        }
        String text = new String(raw, StandardCharsets.UTF_8).trim();
        return text.isEmpty() ? null : text;
    }
}
