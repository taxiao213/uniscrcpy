package com.uniscrcpy.adapter.ios.plist;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Apple Binary Plist (bplist00) 解析器——支持子集：
 * int(有符号,2^n 宽)/real/data/ASCII+UTF16BE 字符串/array/dict/bool/null/uid。
 * dict 以 LinkedHashMap&lt;String,Object&gt; 承载（AirPlay 键恒为字符串）。
 *
 * @Author: taxiao
 * Github: https://github.com/taxiao213
 */
public final class BinaryPlistParser {

    private final byte[] data;
    private final int refSize;
    private final int[] offsets;
    private final int topIndex;

    private BinaryPlistParser(byte[] data, int refSize, int[] offsets, int topIndex) {
        this.data = data;
        this.refSize = refSize;
        this.offsets = offsets;
        this.topIndex = topIndex;
    }

    /** 解析完整 bplist，返回顶层对象。 */
    public static Object parse(byte[] data) {
        if (data == null || data.length < 40 || !startsWithHeader(data)) {
            throw new IllegalArgumentException("not a bplist00 payload");
        }
        int offIntSize = data[data.length - 26] & 0xFF;
        int refSize = data[data.length - 25] & 0xFF;
        long count = readUint(data, data.length - 24, 8);
        long top = readUint(data, data.length - 16, 8);
        long offTable = readUint(data, data.length - 8, 8);
        if (count > Integer.MAX_VALUE || refSize == 0 || refSize > 4 || offIntSize == 0 || offIntSize > 8) {
            throw new IllegalArgumentException("bplist trailer invalid");
        }
        int[] offsets = new int[(int) count];
        for (int i = 0; i < count; i++) {
            offsets[i] = (int) readUint(data, (int) (offTable + (long) i * offIntSize), offIntSize);
        }
        return new BinaryPlistParser(data, refSize, offsets, (int) top).object((int) top);
    }

    /** 便捷方法：顶层必须是 dict。 */
    @SuppressWarnings("unchecked")
    public static Map<String, Object> parseDict(byte[] data) {
        Object top = parse(data);
        if (!(top instanceof Map)) {
            throw new IllegalArgumentException("bplist top is not a dict: " + top);
        }
        return (Map<String, Object>) top;
    }

    private Object object(int index) {
        if (index < 0 || index >= offsets.length) {
            throw new IllegalArgumentException("bplist object index out of range: " + index);
        }
        return parseObjectAt(offsets[index]);
    }

    private Object parseObjectAt(int off) {
        int marker = data[off] & 0xFF;
        int high = marker >>> 4;
        int low = marker & 0x0F;
        return switch (high) {
            case 0x0 -> low == 0x00 ? null
                    : low == 0x08 ? Boolean.FALSE
                    : low == 0x09 ? Boolean.TRUE
                    : (low == 0x0F ? parseAsLength(off) : null);
            case 0x1 -> readInt(off, low == 0 ? 1 : 1 << low);
            case 0x2 -> readReal(off, 1 << low);
            case 0x3 -> low == 0x03 ? readDate(off) : null;
            case 0x4 -> readData(off);
            case 0x5 -> readString(off, StandardCharsets.US_ASCII);
            case 0x6 -> readString(off, StandardCharsets.UTF_16BE);
            case 0x8 -> readUint(data, off + 1, 1 << low); // uid（AirPlay 不用，按无符号数容错）
            case 0xA -> readArray(off);
            case 0xD -> readDict(off);
            default -> throw new IllegalArgumentException("bplist marker unsupported: 0x"
                    + Integer.toHexString(marker));
        };
    }

    /** 0xF 标记（集合/数据长度），此处仅在单对象上下文出现（uid 容错），返回其数值。 */
    private Object parseAsLength(int off) {
        int next = data[off + 1] & 0xFF;
        if ((next >>> 4) == 0x1) {
            return readInt(off + 1, 1 << (next & 0x0F));
        }
        return (long) next;
    }

    private Object readInt(int off, int width) {
        long v = readUint(data, off + 1, width);
        if (width < 8) {
            int shift = 64 - width * 8;
            return (long) (v << shift) >> shift; // 符号扩展
        }
        return v;
    }

    private Object readReal(int off, int width) {
        long bits = readUint(data, off + 1, width);
        if (width == 8) {
            return Double.longBitsToDouble(bits);
        }
        return (double) Float.intBitsToFloat((int) bits);
    }

    private Object readDate(int off) {
        double seconds = Double.longBitsToDouble(readUint(data, off + 1, 8));
        // Apple epoch 2001-01-01T00:00:00Z
        return java.time.Instant.ofEpochMilli((long) ((seconds + 978307200.0) * 1000.0));
    }

    private Object readData(int off) {
        long len = readLen(data, off);
        int body = bodyOffset(data, off);
        byte[] out = new byte[(int) len];
        System.arraycopy(data, body, out, 0, (int) len);
        return out;
    }

    private Object readString(int off, java.nio.charset.Charset cs) {
        long len = readLen(data, off);
        int body = bodyOffset(data, off);
        byte[] raw = new byte[(int) (len * (cs == StandardCharsets.UTF_16BE ? 2 : 1))];
        System.arraycopy(data, body, raw, 0, raw.length);
        return new String(raw, cs);
    }

    private Object readArray(int off) {
        long count = readLen(data, off);
        int body = bodyOffset(data, off);
        List<Object> list = new ArrayList<>((int) count);
        for (int i = 0; i < (int) count; i++) {
            list.add(object((int) readUint(data, (int) (body + (long) i * refSize), refSize)));
        }
        return list;
    }

    private Object readDict(int off) {
        long count = readLen(data, off);
        int body = bodyOffset(data, off);
        Map<String, Object> map = new LinkedHashMap<>((int) count * 2);
        for (int i = 0; i < (int) count; i++) {
            int keyRef = (int) readUint(data, (int) (body + (long) i * refSize), refSize);
            int valRef = (int) readUint(data, (int) (body + (long) (count + i) * refSize), refSize);
            Object key = object(keyRef);
            map.put(String.valueOf(key), object(valRef));
        }
        return map;
    }

    /** 标记字节里的长度 nibble；0xF 时读后随整数对象值。 */
    private static long readLen(byte[] data, int off) {
        int low = data[off] & 0x0F;
        if (low != 0x0F) {
            return low;
        }
        int intMarker = data[off + 1] & 0xFF;
        if ((intMarker >>> 4) != 0x1) {
            throw new IllegalArgumentException("bplist: length follow is not an int: 0x"
                    + Integer.toHexString(intMarker));
        }
        return readUint(data, off + 2, 1 << (intMarker & 0x0F));
    }

    /** 跳过标记 + 长度域，返回对象体起始偏移。 */
    private static int bodyOffset(byte[] data, int off) {
        int low = data[off] & 0x0F;
        if (low != 0x0F) {
            return off + 1;
        }
        int intMarker = data[off + 1] & 0xFF;
        return off + 2 + (1 << (intMarker & 0x0F));
    }

    private static long readUint(byte[] data, int off, int width) {
        long v = 0;
        for (int i = 0; i < width; i++) {
            v = (v << 8) | (data[off + i] & 0xFFL);
        }
        return v;
    }

    private static boolean startsWithHeader(byte[] data) {
        return data.length >= 8 && data[0] == 'b' && data[1] == 'p' && data[2] == 'l'
                && data[3] == 'i' && data[4] == 's' && data[5] == 't'
                && data[6] == '0' && data[7] == '0';
    }
}
