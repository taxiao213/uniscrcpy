package com.uniscrcpy.adapter.ios.quicktime;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;

/**
 * QuickTime 协议全程小端序。集中一个工具类避免散落各处。
 * 所有方法都操作 Java byte[]，避免 ByteBuffer 的 position 管理开销。
 *
 * <p>参考：danielpaulus/quicktime_video_hack 的 packet/util.go + 技术文档 §3。
 *
 * @author taxiao
 */
public final class QTLittleEndian {
    private QTLittleEndian() {}

    public static int u32(byte[] src, int off) {
        return ((src[off] & 0xFF))
                | ((src[off + 1] & 0xFF) << 8)
                | ((src[off + 2] & 0xFF) << 16)
                | ((src[off + 3] & 0xFF) << 24);
    }

    public static void putU32(byte[] dst, int off, int v) {
        dst[off] = (byte) v;
        dst[off + 1] = (byte) (v >>> 8);
        dst[off + 2] = (byte) (v >>> 16);
        dst[off + 3] = (byte) (v >>> 24);
    }

    public static long u64(byte[] src, int off) {
        return ((long) (src[off] & 0xFF))
                | ((long) (src[off + 1] & 0xFF) << 8)
                | ((long) (src[off + 2] & 0xFF) << 16)
                | ((long) (src[off + 3] & 0xFF) << 24)
                | ((long) (src[off + 4] & 0xFF) << 32)
                | ((long) (src[off + 5] & 0xFF) << 40)
                | ((long) (src[off + 6] & 0xFF) << 48)
                | ((long) (src[off + 7] & 0xFF) << 56);
    }

    public static void putU64(byte[] dst, int off, long v) {
        dst[off] = (byte) v;
        dst[off + 1] = (byte) (v >>> 8);
        dst[off + 2] = (byte) (v >>> 16);
        dst[off + 3] = (byte) (v >>> 24);
        dst[off + 4] = (byte) (v >>> 32);
        dst[off + 5] = (byte) (v >>> 40);
        dst[off + 6] = (byte) (v >>> 48);
        dst[off + 7] = (byte) (v >>> 56);
    }

    public static float f32(byte[] src, int off) {
        return Float.intBitsToFloat(u32(src, off));
    }

    public static void putF32(byte[] dst, int off, float v) {
        putU32(dst, off, Float.floatToIntBits(v));
    }

    public static double f64(byte[] src, int off) {
        return Double.longBitsToDouble(u64(src, off));
    }

    public static void putF64(byte[] dst, int off, double v) {
        putU64(dst, off, Double.doubleToLongBits(v));
    }

    /** 把 ASCII 四字符魔数直接当 u32 小端读写。 */
    public static int magic(String fourAscii) {
        byte[] b = fourAscii.getBytes(java.nio.charset.StandardCharsets.US_ASCII);
        return u32(b, 0);
    }

    public static String magicStr(int magic) {
        byte[] b = new byte[4];
        putU32(b, 0, magic);
        return new String(b, java.nio.charset.StandardCharsets.US_ASCII);
    }

    /** 从 ByteBuffer 取连续 n 字节小端视图（不拷贝）。 */
    public static ByteBuffer sliceLE(ByteBuffer bb, int off, int len) {
        bb.position(off);
        ByteBuffer s = bb.slice();
        s.limit(len);
        s.order(ByteOrder.LITTLE_ENDIAN);
        return s;
    }
}
