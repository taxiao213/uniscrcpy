package com.uniscrcpy.adapter.ios.plist;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * Apple Binary Plist (bplist00) 写入器——AirPlay 控制面信封。
 * 支持子集：Map/String/byte[]/Long(Integer)/Double/Boolean/List/null。
 * 不做对象去重（AirPlay 消息很小，重复无害）。
 *
 * @Author: taxiao
 * Github: https://github.com/taxiao213
 */
public final class BinaryPlistWriter {

    private static final byte[] HEADER = {'b', 'p', 'l', 'i', 's', 't', '0', '0'};
    private static final int TRAILER_LEN = 32;

    private final List<byte[]> objects = new ArrayList<>();

    public BinaryPlistWriter() {
    }

    /** 把一个顶层值写成完整 bplist00 字节流。 */
    public byte[] write(Object top) {
        objects.clear();
        int topIndex = add(top);
        return assemble(topIndex);
    }

    private byte[] assemble(int topIndex) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try {
            out.write(HEADER);
            int count = objects.size();
            int refSize = refSize(count);
            long[] offsets = new long[count];
            for (int i = 0; i < count; i++) {
                offsets[i] = out.size();
                out.write(objects.get(i));
            }
            long offTableOffset = out.size();
            // 偏移宽度按最大偏移（≈文件总长）决定，而非对象数——13 对象 381B 文件需 2 字节
            int offsetSize = offsetSize(offTableOffset);
            for (long off : offsets) {
                out.write(bigEndianBytes(off, offsetSize));
            }
            // trailer（32B）：5B 填充 + sortVersion(1) + offsetIntSize(1) + refSize(1)
            //              + objCount(8) + topIndex(8) + offTableOffset(8)
            out.write(new byte[5]);
            out.write(0x00); // sortVersion
            out.write(offsetSize);
            out.write(refSize);
            out.write(bigEndianBytes(count, 8));
            out.write(bigEndianBytes(topIndex, 8));
            out.write(bigEndianBytes(offTableOffset, 8));
            return out.toByteArray();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private int add(Object value) {
        int index = objects.size();
        objects.add(null);            // 占位：先保留父对象槽位
        byte[] encoded = encode(value); // 子元素在此期间追加到后面
        objects.set(index, encoded);
        return index;
    }

    private byte[] encode(Object v) {
        if (v == null) {
            return new byte[]{0x00};
        }
        if (v instanceof Boolean b) {
            return new byte[]{(byte) (b ? 0x09 : 0x08)};
        }
        if (v instanceof Long l) {
            return encodeInt(l);
        }
        if (v instanceof Integer i) {
            return encodeInt(i.longValue());
        }
        if (v instanceof Double d) {
            return concat(new byte[]{0x23}, bigEndianBytes(java.lang.Double.doubleToLongBits(d), 8));
        }
        if (v instanceof byte[] data) {
            return concat(new byte[]{(byte) (0x40 | marker(data.length))}, lengthFollow(data.length), data);
        }
        if (v instanceof String s) {
            return encodeString(s);
        }
        if (v instanceof List<?> list) {
            int n = list.size();
            byte head = (byte) (0xA0 | marker(n));
            int[] refs = new int[n];
            for (int i = 0; i < n; i++) {
                refs[i] = add(list.get(i));
            }
            return concat(new byte[]{head}, lengthFollow(n), refBytes(refs, n));
        }
        if (v instanceof Map<?, ?> map) {
            int n = map.size();
            byte head = (byte) (0xD0 | marker(n));
            // bplist 规范布局：键引用块在前、值引用块在后（与 Python plistlib 一致）
            int[] keyRefs = new int[n];
            int[] valRefs = new int[n];
            int i = 0;
            for (Map.Entry<?, ?> e : map.entrySet()) {
                keyRefs[i] = add(String.valueOf(e.getKey()));
                i++;
            }
            int j = 0;
            for (Map.Entry<?, ?> e : map.entrySet()) {
                valRefs[j] = add(e.getValue());
                j++;
            }
            return concat(new byte[]{head}, lengthFollow(n),
                    refBytes(keyRefs, n), refBytes(valRefs, n));
        }
        throw new IllegalArgumentException("unsupported plist value: " + v.getClass());
    }

    private byte[] encodeInt(long value) {
        // 非负最小宽度；负数恒 8 字节（与 Python plistlib 行为一致，回环自洽）
        if (value >= 0 && value <= 0xFF) {
            return new byte[]{0x10, (byte) value};
        }
        if (value >= 0 && value <= 0xFFFF) {
            return concat(new byte[]{0x11}, bigEndianBytes(value, 2));
        }
        if (value >= 0 && value <= 0xFFFFFFFFL) {
            return concat(new byte[]{0x12}, bigEndianBytes(value, 4));
        }
        return concat(new byte[]{0x13}, bigEndianBytes(value, 8));
    }

    private byte[] encodeString(String s) {
        boolean ascii = true;
        for (int i = 0; i < s.length(); i++) {
            if (s.charAt(i) > 0x7F) {
                ascii = false;
                break;
            }
        }
        if (ascii) {
            byte[] raw = s.getBytes(StandardCharsets.US_ASCII);
            byte head = (byte) (0x50 | marker(raw.length));
            return concat(new byte[]{head}, lengthFollow(raw.length), raw);
        }
        byte[] utf16 = new byte[s.length() * 2];
        for (int i = 0; i < s.length(); i++) {
            utf16[2 * i] = (byte) (s.charAt(i) >>> 8);
            utf16[2 * i + 1] = (byte) s.charAt(i);
        }
        int chars = s.length();
        byte head = (byte) (0x60 | marker(chars));
        return concat(new byte[]{head}, lengthFollow(chars), utf16);
    }

    /** 长度标记 nibble：len<15 直接用；否则 0xF + 后随整数标记。 */
    private static int marker(int len) {
        return len < 15 ? len : 0x0F;
    }

    /** 长度 ≥ 15 时需要在标记后补一个整数对象体（最小字节宽度）。 */
    private byte[] bigEndianBytes(long v, int width) {
        byte[] out = new byte[width];
        for (int i = 0; i < width; i++) {
            out[i] = (byte) (v >>> (8 * (width - 1 - i)));
        }
        return out;
    }

    /**
     * 长度 ≥ 15 时跟随的整数对象体（bplist 规范：0x1n 标记 + 大端字节，n=最小宽度 2^n）。
     * &lt; 15 时返回空数组（长度直接编码在标记 nibble 里）。
     */
    private byte[] lengthFollow(int len) {
        if (len < 15) {
            return new byte[0];
        }
        if (len <= 0xFF) {
            return concat(new byte[]{0x10}, bigEndianBytes(len, 1));
        }
        if (len <= 0xFFFF) {
            return concat(new byte[]{0x11}, bigEndianBytes(len, 2));
        }
        if (len <= 0xFFFFFFFFL) {
            return concat(new byte[]{0x12}, bigEndianBytes(len, 4));
        }
        return concat(new byte[]{0x13}, bigEndianBytes(len, 8));
    }

    /** ref 序列按统一宽度（对象数 ≥ 256 → 2 字节/引用）直写。 */
    private byte[] refBytes(int[] refs, int count) {
        int refSize = refSize(count);
        byte[] out = new byte[refs.length * refSize];
        for (int i = 0; i < refs.length; i++) {
            for (int b = 0; b < refSize; b++) {
                out[i * refSize + b] = (byte) (refs[i] >>> (8 * (refSize - 1 - b)));
            }
        }
        return out;
    }

    private static int refSize(int count) {
        return count >= 256 ? 2 : 1;
    }

    private static int offsetSize(long maxOffset) {
        return maxOffset < 256 ? 1 : (maxOffset < 65536 ? 2 : (maxOffset < 0x1000000 ? 3 : 4));
    }

    private static byte[] concat(byte[]... parts) {
        int total = 0;
        for (byte[] p : parts) {
            total += p.length;
        }
        byte[] out = new byte[total];
        int off = 0;
        for (byte[] p : parts) {
            System.arraycopy(p, 0, out, off, p.length);
            off += p.length;
        }
        return out;
    }
}
