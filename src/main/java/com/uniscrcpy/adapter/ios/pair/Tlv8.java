package com.uniscrcpy.adapter.ios.pair;

import java.io.ByteArrayOutputStream;
import java.util.ArrayList;
import java.util.List;

/**
 * TLV8 编解码（HAP/AirPlay 配对载荷格式）：[type u8][len u8][value...]，
 * 单值 &gt; 255 字节自动分片，解析时自动拼回。
 *
 * @Author: taxiao
 * Github: https://github.com/taxiao213
 */
public final class Tlv8 {

    /** HAP TLV 类型常量（AirPlay pair-setup/verify 与 HomeKit 同源）。 */
    public static final int METHOD = 0x00;
    public static final int IDENTIFIER = 0x01;
    public static final int SALT = 0x03;
    public static final int PUBLIC_KEY = 0x04;
    public static final int SIGNATURE = 0x05;
    public static final int SEQNO = 0x06;
    public static final int ERROR = 0x07;
    public static final int ENCRYPTED_DATA = 0x0A;
    public static final int STATE = 0x0D;

    public record Entry(int type, byte[] value) {
    }

    private Tlv8() {
    }

    /** 编码（值 > 255B 自动分片）。 */
    public static byte[] encode(List<Entry> entries) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        for (Entry e : entries) {
            byte[] v = e.value() == null ? new byte[0] : e.value();
            int off = 0;
            do {
                int n = Math.min(v.length - off, 255);
                out.write(e.type());
                out.write(n);
                out.write(v, off, n);
                off += n;
            } while (off < v.length);
        }
        return out.toByteArray();
    }

    /** 解码（连续同类型分片自动拼接为一个值）。 */
    public static List<Entry> decode(byte[] data) {
        List<Entry> entries = new ArrayList<>();
        int i = 0;
        ByteArrayOutputStream merged = null;
        int mergedType = -1;
        while (i + 2 <= data.length) {
            int type = data[i++] & 0xFF;
            int len = data[i++] & 0xFF;
            int end = i + len;
            if (end > data.length) {
                throw new IllegalArgumentException("TLV8 truncated: type=" + type);
            }
            byte[] chunk = java.util.Arrays.copyOfRange(data, i, end);
            if (merged != null && type == mergedType) {
                merged.writeBytes(chunk);
            } else {
                if (merged != null) {
                    entries.add(new Entry(mergedType, merged.toByteArray()));
                }
                merged = new ByteArrayOutputStream();
                merged.writeBytes(chunk);
                mergedType = type;
            }
            i = end;
        }
        if (merged != null) {
            entries.add(new Entry(mergedType, merged.toByteArray()));
        }
        if (i != data.length) {
            throw new IllegalArgumentException("TLV8 trailing garbage at " + i);
        }
        return entries;
    }

    /** 取第一个指定类型的值；不存在返回 null。 */
    public static byte[] get(List<Entry> entries, int type) {
        for (Entry e : entries) {
            if (e.type() == type) {
                return e.value();
            }
        }
        return null;
    }

    public static byte[] longBytes(long v) {
        byte[] b = new byte[8];
        for (int i = 0; i < 8; i++) {
            b[i] = (byte) (v >>> (8 * i));
        }
        return b;
    }

    public static long toLong(byte[] b) {
        long v = 0;
        for (int i = 0; i < Math.min(8, b.length); i++) {
            v |= (b[i] & 0xFFL) << (8 * i);
        }
        return v;
    }
}
