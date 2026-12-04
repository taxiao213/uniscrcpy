package com.uniscrcpy.adapter.ios.quicktime;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * QuickTime/CoreMedia 字典（key-value pair）编解码。
 * 协议文档 §4 + qvh coremedia/dict.go + dict_serializer.go。
 *
 * <p>字典内 value 类型：
 * <ul>
 *   <li>bulv (0x62756C76) — Boolean</li>
 *   <li>strv (0x73747276) — String</li>
 *   <li>datv (0x64617476) — byte[]</li>
 *   <li>nmbv (0x6E626D76) — NSNumber (type=3 int32 / type=4 int64 / type=6 float64)</li>
 *   <li>dict (0x64696374) — 嵌套 StringKeyDict 或 IndexKeyDict</li>
 * </ul>
 *
 * <p>层叠结构（小端）：
 * <pre>
 *   [4B length] [4B dict magic "dict"]
 *     [4B pairLen] [4B pair magic "keyv"]  ← 重复 N 次
 *       [4B keyLen] [4B key magic "strk" or "idxk"]
 *         [key bytes / uint16]
 *       [4B valLen] [4B val magic]
 *         [val body]
 * </pre>
 *
 * @author taxiao
 */
public final class QTDictCodec {
    private QTDictCodec() {}

    // --- Magic constants（编译期常量，switch-case 可用）---
    public static final int MAGIC_DICT = 0x64696374;  // "dict"
    public static final int MAGIC_KEYV = 0x6B657976;  // "keyv"
    public static final int MAGIC_STRK = 0x7374726B;  // "strk"
    public static final int MAGIC_IDXK = 0x6964786B;  // "idxk"
    public static final int MAGIC_BOOLV = 0x62756C76;  // "bulv"
    public static final int MAGIC_STRV = 0x73747276;  // "strv"
    public static final int MAGIC_DATAV = 0x64617476;  // "datv"
    public static final int MAGIC_NMBV = 0x6E6D6276;  // "nmbv"

    // ---- Encoding ----

    /** 把 Map<String, Object> 序列化成 StringKeyDict bytes（带 dict 头）。 */
    public static byte[] encodeStringKeyDict(Map<String, Object> entries) {
        List<byte[]> pairBlobs = new ArrayList<>();
        for (Map.Entry<String, Object> e : entries.entrySet()) {
            pairBlobs.add(encodeStringEntry(e.getKey(), e.getValue()));
        }
        int total = 8; // dict header
        for (byte[] b : pairBlobs) total += b.length;
        byte[] out = new byte[total];
        QTLittleEndian.putU32(out, 0, total);
        QTLittleEndian.putU32(out, 4, MAGIC_DICT);
        int off = 8;
        for (byte[] b : pairBlobs) {
            System.arraycopy(b, 0, out, off, b.length);
            off += b.length;
        }
        return out;
    }

    private static byte[] encodeStringEntry(String key, Object value) {
        byte[] keyBytes = key.getBytes(StandardCharsets.UTF_8);
        byte[] keyBlob = new byte[8 + keyBytes.length];
        QTLittleEndian.putU32(keyBlob, 0, keyBlob.length);
        QTLittleEndian.putU32(keyBlob, 4, MAGIC_STRK);
        System.arraycopy(keyBytes, 0, keyBlob, 8, keyBytes.length);

        byte[] valBlob = encodeValue(value);
        byte[] pair = new byte[8 + keyBlob.length + valBlob.length];
        int pairLen = pair.length;
        QTLittleEndian.putU32(pair, 0, pairLen);
        QTLittleEndian.putU32(pair, 4, MAGIC_KEYV);
        System.arraycopy(keyBlob, 0, pair, 8, keyBlob.length);
        System.arraycopy(valBlob, 0, pair, 8 + keyBlob.length, valBlob.length);
        return pair;
    }

    /** 把 value 序列化成 [4B length][4B magic][body]。 */
    public static byte[] encodeValue(Object value) {
        if (value instanceof Boolean) {
            byte[] b = new byte[9];
            QTLittleEndian.putU32(b, 0, 9);
            QTLittleEndian.putU32(b, 4, MAGIC_BOOLV);
            b[8] = (byte) (((Boolean) value) ? 1 : 0);
            return b;
        }
        if (value instanceof Integer) {
            byte[] b = new byte[13];
            QTLittleEndian.putU32(b, 0, 13);
            QTLittleEndian.putU32(b, 4, MAGIC_NMBV);
            b[8] = 3;  // typeSpecifier 1B
            QTLittleEndian.putU32(b, 9, (Integer) value);
            return b;
        }
        if (value instanceof Long) {
            byte[] b = new byte[17];
            QTLittleEndian.putU32(b, 0, 17);
            QTLittleEndian.putU32(b, 4, MAGIC_NMBV);
            b[8] = 4;  // typeSpecifier 1B
            QTLittleEndian.putU64(b, 9, (Long) value);
            return b;
        }
        if (value instanceof Float || value instanceof Double) {
            double d = (value instanceof Float) ? (Double) ((Float) value).doubleValue() : (Double) value;
            byte[] b = new byte[17];
            QTLittleEndian.putU32(b, 0, 17);
            QTLittleEndian.putU32(b, 4, MAGIC_NMBV);
            b[8] = 6;  // typeSpecifier 1B
            QTLittleEndian.putF64(b, 9, d);
            return b;
        }
        if (value instanceof String) {
            byte[] sb = ((String) value).getBytes(StandardCharsets.UTF_8);
            byte[] b = new byte[8 + sb.length];
            QTLittleEndian.putU32(b, 0, b.length);
            QTLittleEndian.putU32(b, 4, MAGIC_STRV);
            System.arraycopy(sb, 0, b, 8, sb.length);
            return b;
        }
        if (value instanceof byte[]) {
            byte[] data = (byte[]) value;
            byte[] b = new byte[8 + data.length];
            QTLittleEndian.putU32(b, 0, b.length);
            QTLittleEndian.putU32(b, 4, MAGIC_DATAV);
            System.arraycopy(data, 0, b, 8, data.length);
            return b;
        }
        if (value instanceof Map) {
            @SuppressWarnings("unchecked")
            Map<String, Object> inner = (Map<String, Object>) value;
            return encodeStringKeyDict(inner);
        }
        throw new IllegalArgumentException("Unsupported dict value type: " + (value == null ? "null" : value.getClass()));
    }

    // ---- Decoding ----

    /** 从完整 dict bytes（含 8B dict 头）解析 StringKeyDict。 */
    public static Map<String, Object> decodeStringKeyDict(byte[] data) {
        return decodeStringKeyDict(data, 0);
    }

    public static Map<String, Object> decodeStringKeyDict(byte[] data, int off) {
        int totalLen = QTLittleEndian.u32(data, off);
        int magic = QTLittleEndian.u32(data, off + 4);
        if (magic != MAGIC_DICT) {
            throw new IllegalArgumentException("Not a dict magic: 0x" + Integer.toHexString(magic) +
                    " (expected dict/0x" + Integer.toHexString(MAGIC_DICT) + ")");
        }
        Map<String, Object> result = new HashMap<>();
        int end = off + totalLen;
        int pos = off + 8;
        while (pos < end) {
            int pairLen = QTLittleEndian.u32(data, pos);
            int pairMagic = QTLittleEndian.u32(data, pos + 4);
            if (pairMagic != MAGIC_KEYV) {
                throw new IllegalArgumentException("Expected keyv at pos " + pos + ", got 0x" + Integer.toHexString(pairMagic));
            }
            // key
            int keyLen = QTLittleEndian.u32(data, pos + 8);
            int keyMagic = QTLittleEndian.u32(data, pos + 12);
            if (keyMagic != MAGIC_STRK) {
                throw new IllegalArgumentException("Expected strk at pos " + pos + ", got 0x" + Integer.toHexString(keyMagic));
            }
            String key = new String(data, pos + 16, keyLen - 8, StandardCharsets.UTF_8);

            // value
            int valOff = pos + 8 + keyLen;
            int valLen = QTLittleEndian.u32(data, valOff);
            int valMagic = QTLittleEndian.u32(data, valOff + 4);
            Object v = decodeValue(valMagic, data, valOff + 8, valLen - 8);
            result.put(key, v);

            pos += pairLen;
        }
        return result;
    }

    private static Object decodeValue(int magic, byte[] data, int bodyOff, int bodyLen) {
        switch (magic) {
            case MAGIC_BOOLV:
                return data[bodyOff] == 1;
            case MAGIC_STRV:
                return new String(data, bodyOff, bodyLen, StandardCharsets.UTF_8);
            case MAGIC_DATAV:
                byte[] copy = new byte[bodyLen];
                System.arraycopy(data, bodyOff, copy, 0, bodyLen);
                return copy;
            case MAGIC_NMBV: {
                int type = data[bodyOff] & 0xFF;  // typeSpecifier 是 1B
                switch (type) {
                    case 3: return QTLittleEndian.u32(data, bodyOff + 1);  // 1B type + 4B int32
                    case 4: return QTLittleEndian.u64(data, bodyOff + 1);  // 1B type + 8B int64
                    case 6: return QTLittleEndian.f64(data, bodyOff + 1);  // 1B type + 8B float64
                    default: return "UNKNOWN_NMBV_TYPE_" + type;
                }
            }
            case MAGIC_DICT:
                return decodeStringKeyDict(data, bodyOff - 8); // bodyOff-8 即含 dict header
            default:
                throw new IllegalArgumentException("Unknown value magic: 0x" + Integer.toHexString(magic));
        }
    }
}
