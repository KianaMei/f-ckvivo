package dev.ganvivo.twspopup;

import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothSocket;
import android.os.ParcelUuid;
import android.os.SystemClock;

import java.io.ByteArrayOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.Arrays;
import java.util.Locale;
import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;

/**
 * 独立、有界的 OPPO Enco / 一加 Buds / Realme Buds 直连 RFCOMM OPOv1 三电量客户端。
 *
 * <p>完全运行在 {@code com.android.vivo.tws.vivotws} 进程内，无需安装或 Hook 欢律（HeyMelody），
 * 无需 Hook {@code com.android.bluetooth}：</p>
 * <ul>
 *   <li>仅对已配对（{@code BOND_BONDED}）且具备 OPOv1 UUID 或名称匹配 Enco/OnePlus/OPPO/Realme 的耳机触发；</li>
 *   <li>单次连接最多维持 20 秒窗口与 128 个数据包，无重试循环、不发任何配对或设置改写命令；</li>
 *   <li>严格校验分包边界（单包 ≤ 4096 B，最多 64 分片）与重复部件防护，0 电量按厂商语义视为未知（{@code -1}）。</li>
 * </ul>
 */
final class EncoRfcommClient {

    interface Callback {
        void onReading(String mac, BatteryReading reading);
    }

    private static final UUID SERVICE_UUID = UUID.fromString("00001107-D102-11E1-9B23-00025B00A5A5");

    private static final int CMD_CAPABILITIES = 0x0200;
    private static final int CMD_CAPABILITIES_RESP = 0x8200;
    private static final int CMD_REGISTER = 0x0201;
    private static final int CMD_REGISTER_RESP = 0x8201;
    private static final int CMD_NOTIFICATION = 0x0204;

    private static final int MAX_PACKET_BYTES = 4096;
    private static final int MAX_FRAGMENTS = 64;
    private static final int MAX_PACKETS = 128;
    private static final long WINDOW_SECONDS = 20L;

    private static final String[] NAME_HINTS = {"enco", "oneplus", "oppo", "realme"};

    private static final ScheduledExecutorService TIMER = Executors.newSingleThreadScheduledExecutor(r -> {
        Thread t = new Thread(r, "VivoTwsPopup-Enco-Timer");
        t.setDaemon(true);
        return t;
    });

    private static Session sCurrent;

    private static final class Packet {
        final int command;
        final int sequence;
        final byte[] payload;

        Packet(int command, int sequence, byte[] payload) {
            this.command = command;
            this.sequence = sequence;
            this.payload = payload;
        }
    }

    private static final class Session {
        final String mac;
        final BluetoothSocket socket;
        final Callback callback;
        volatile boolean closed;
        ScheduledFuture<?> timeout;

        Session(String mac, BluetoothSocket socket, Callback callback) {
            this.mac = mac;
            this.socket = socket;
            this.callback = callback;
        }
    }

    private EncoRfcommClient() {
    }

    /** 检查设备是否为 OPPO Enco / 一加 / Realme 兼容耳机（先查已缓存 SDP UUID，零射频开销）。 */
    static boolean isCandidateDevice(BluetoothDevice device, String name) {
        if (device == null) {
            return false;
        }
        try {
            ParcelUuid[] uuids = device.getUuids();
            if (uuids != null) {
                for (ParcelUuid pu : uuids) {
                    if (pu != null && SERVICE_UUID.equals(pu.getUuid())) {
                        return true;
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        if (name == null || name.isEmpty()) {
            return false;
        }
        String low = name.toLowerCase(Locale.ROOT);
        for (String hint : NAME_HINTS) {
            if (low.contains(hint)) {
                return true;
            }
        }
        return false;
    }

    static synchronized void start(BluetoothDevice device, Callback callback) {
        cancel(null);
        if (device == null || callback == null) {
            return;
        }
        try {
            if (device.getBondState() != BluetoothDevice.BOND_BONDED) {
                Logx.i("Enco RFCOMM skipped: device not bonded");
                return;
            }
            String mac = device.getAddress();
            if (mac == null || mac.isEmpty()) {
                return;
            }
            BluetoothSocket socket = device.createRfcommSocketToServiceRecord(SERVICE_UUID);
            final Session session = new Session(mac, socket, callback);
            sCurrent = session;
            session.timeout = TIMER.schedule(
                    () -> stop(session, "20s window ended"),
                    WINDOW_SECONDS,
                    TimeUnit.SECONDS);
            Thread worker = new Thread(() -> runSession(session), "VivoTwsPopup-Enco-Read");
            worker.setDaemon(true);
            worker.start();
        } catch (Throwable t) {
            cancel(null);
            Logx.w("Enco RFCOMM start failed", t);
        }
    }

    static synchronized void cancel(String mac) {
        if (sCurrent != null && (mac == null || sCurrent.mac.equalsIgnoreCase(mac))) {
            stop(sCurrent, "cancelled");
        }
    }

    private static synchronized void stop(Session session, String reason) {
        if (session == null || session.closed) {
            return;
        }
        session.closed = true;
        if (session.timeout != null) {
            session.timeout.cancel(false);
        }
        try {
            session.socket.close();
        } catch (IOException ignored) {
        }
        if (sCurrent == session) {
            sCurrent = null;
        }
        Logx.i("Enco RFCOMM stopped (" + session.mac + "): " + reason);
    }

    private static void runSession(Session session) {
        try {
            Logx.i("Enco RFCOMM connecting: " + session.mac);
            session.socket.connect();
            if (session.closed) {
                return;
            }
            OutputStream out = session.socket.getOutputStream();
            InputStream in = session.socket.getInputStream();
            out.write(encode(CMD_CAPABILITIES, 0, new byte[0]));
            out.flush();

            boolean subscribed = false;
            for (int count = 0; count < MAX_PACKETS && !session.closed; count++) {
                Packet pkt = readPacket(in);
                if (pkt.command == CMD_CAPABILITIES_RESP && pkt.sequence == 0 && !subscribed) {
                    if (!supportsBatteryEvent(pkt)) {
                        Logx.w("Enco RFCOMM: battery event 1 not advertised");
                        break;
                    }
                    out.write(encode(CMD_REGISTER, 1, new byte[]{1}));
                    out.flush();
                    subscribed = true;
                    continue;
                }
                if (pkt.command == CMD_REGISTER_RESP && pkt.sequence == 1 && subscribed) {
                    if (pkt.payload.length < 2 || pkt.payload[0] != 0 || pkt.payload[1] != 1) {
                        Logx.w("Enco RFCOMM: battery subscription rejected");
                        break;
                    }
                    Logx.i("Enco RFCOMM: battery subscription accepted");
                    continue;
                }
                if (subscribed) {
                    BatteryReading reading = parseBatteryNotification(pkt, SystemClock.elapsedRealtime());
                    if (reading != null && !session.closed) {
                        Logx.i("Enco RFCOMM decoded " + reading);
                        session.callback.onReading(session.mac, reading);
                    }
                }
            }
        } catch (Throwable t) {
            if (!session.closed) {
                Logx.w("Enco RFCOMM session error: " + t.getClass().getSimpleName() + ": " + t.getMessage());
            }
        } finally {
            stop(session, "finished");
        }
    }

    static byte[] encode(int command, int sequence, byte[] payload) {
        if (payload.length > 120 || sequence < 0 || sequence > 255) {
            throw new IllegalArgumentException("OPO encode out of range");
        }
        byte[] frame = new byte[payload.length + 9];
        frame[0] = (byte) 0xAA;
        frame[1] = (byte) (payload.length + 7);
        frame[4] = (byte) command;
        frame[5] = (byte) (command >>> 8);
        frame[6] = (byte) sequence;
        frame[7] = (byte) payload.length;
        System.arraycopy(payload, 0, frame, 9, payload.length);
        return frame;
    }

    private static Packet readPacket(InputStream input) throws IOException {
        ByteArrayOutputStream assembled = new ByteArrayOutputStream();
        int expectedFragment = 0;
        boolean fragmented = false;
        for (int frames = 0; frames < MAX_FRAGMENTS; frames++) {
            if (readByte(input) != 0xAA) {
                throw new IOException("Invalid OPO frame marker");
            }
            int first = readByte(input);
            int length = first & 0x7F;
            if ((first & 0x80) != 0) {
                int second = readByte(input);
                if ((second & 0x80) != 0 || second == 0) {
                    throw new IOException("Invalid OPO varint length");
                }
                length |= second << 7;
            }
            if (length < 3 || length > MAX_PACKET_BYTES) {
                throw new IOException("OPO frame length out of bounds: " + length);
            }
            byte[] frame = new byte[length];
            int offset = 0;
            while (offset < length) {
                int n = input.read(frame, offset, length - offset);
                if (n < 0) {
                    throw new EOFException("Truncated OPO frame");
                }
                if (n == 0) {
                    frame[offset++] = (byte) readByte(input);
                } else {
                    offset += n;
                }
            }
            int kind = frame[0] & 0x03;
            int headerLen = (kind == 0) ? 2 : 3;
            if (kind == 0 && fragmented) {
                throw new IOException("Interrupted OPO fragments");
            }
            if (kind != 0) {
                if (kind == 1 ? fragmented : !fragmented) {
                    throw new IOException("Unexpected OPO fragment kind=" + kind);
                }
                if ((frame[2] & 0xFF) != expectedFragment++) {
                    throw new IOException("OPO fragment sequence mismatch");
                }
                fragmented = true;
            }
            if (assembled.size() + (length - headerLen) > MAX_PACKET_BYTES) {
                throw new IOException("OPO packet exceeds max size");
            }
            assembled.write(frame, headerLen, length - headerLen);
            if (kind == 0 || kind == 3) {
                return decodePacket(assembled.toByteArray());
            }
        }
        throw new IOException("Too many OPO fragments");
    }

    private static int readByte(InputStream in) throws IOException {
        int b = in.read();
        if (b < 0) {
            throw new EOFException("OPO stream closed");
        }
        return b;
    }

    private static Packet decodePacket(byte[] raw) throws IOException {
        if (raw.length < 5) {
            throw new IOException("OPO packet too short");
        }
        int payloadLen = u16(raw, 3);
        if (payloadLen != raw.length - 5) {
            throw new IOException("OPO payload length mismatch");
        }
        return new Packet(u16(raw, 0), raw[2] & 0xFF, Arrays.copyOfRange(raw, 5, raw.length));
    }

    private static int u16(byte[] data, int offset) {
        return (data[offset] & 0xFF) | ((data[offset + 1] & 0xFF) << 8);
    }

    private static boolean supportsBatteryEvent(Packet pkt) {
        byte[] d = pkt.payload;
        if (pkt.command != CMD_CAPABILITIES_RESP || pkt.sequence != 0
                || d.length < 2 || d[0] != 0 || (d[1] & 0xFF) != d.length - 2) {
            return false;
        }
        for (int i = 2; i < d.length; i++) {
            if (d[i] == 1) {
                return true;
            }
        }
        return false;
    }

    static BatteryReading parseBatteryNotification(Packet pkt, long observedElapsedMs) {
        byte[] d = pkt.payload;
        if (pkt.command != CMD_NOTIFICATION || d.length < 4 || d[0] != 1) {
            return null;
        }
        int count = d[1] & 0xFF;
        if (count == 0 || count > 16 || d.length != 2 + count * 2) {
            return null;
        }
        int[] pct = {-1, -1, -1};
        Boolean[] chg = new Boolean[3];
        boolean[] seen = new boolean[3];
        for (int i = 0; i < count; i++) {
            int type = d[2 + i * 2] & 0xFF;
            if (type < 1 || type > 3) {
                continue;
            }
            int idx = type - 1;
            if (seen[idx]) {
                // 同一包中重复部件存在歧义，作废该部件而非静默覆盖
                pct[idx] = -1;
                chg[idx] = null;
                continue;
            }
            seen[idx] = true;
            int packed = d[3 + i * 2] & 0xFF;
            int level = packed & 0x7F;
            int state = packed >>> 7;
            // OPO 协议以 0 表示该部件缺席/不可用
            pct[idx] = (level >= 1 && level <= 100) ? level : -1;
            chg[idx] = state == 1 ? Boolean.TRUE : (state == 0 ? Boolean.FALSE : null);
        }
        if (pct[0] < 0 && pct[1] < 0 && pct[2] < 0) {
            return null;
        }
        int chgMask = 0;
        if (Boolean.TRUE.equals(chg[0])) chgMask |= PopupParams.LEFT;
        if (Boolean.TRUE.equals(chg[1])) chgMask |= PopupParams.RIGHT;
        if (Boolean.TRUE.equals(chg[2])) chgMask |= PopupParams.CASE;

        int inCase = 0;
        if (pct[0] >= 0) inCase |= PopupParams.LEFT;
        if (pct[1] >= 0) inCase |= PopupParams.RIGHT;
        if (inCase == 0) inCase = PopupParams.LEFT | PopupParams.RIGHT;

        return new BatteryReading(
                BatteryReading.SOURCE_ENCO_RFCOMM,
                observedElapsedMs,
                pct[0],
                pct[1],
                pct[2],
                chgMask,
                inCase,
                true);
    }
}
