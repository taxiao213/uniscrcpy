package com.uniscrcpy.adapter.ios.session;

import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;

/**
 * AirPlay Mirroring 镜像数据通道解析（校准点 #2 已按 UxPlay/RPiPlay 共识落实）。
 *
 * <p>真实分帧：<strong>固定 128B 头 + payload</strong>（旧的 [size32][type32] 分帧是
 * 错误假设）。头字段：</p>
 * <ul>
 *   <li>[0:4]  <strong>LE32</strong> payload_size（不含 128B 头）——UxPlay 用 byteutils_get_int
 *       （memcpy 原生序 = 小端）读取；2026-11-29 真机实锤：首包 37B 写作 25 00 00 00，
 *       按大端读成 620756992</li>
 *   <li>[4]    包类型：0x00=加密视频 VCL（[5]: 0x00=非IDR / 0x10=IDR）、
 *       0x01=未加密 SPS+PPS（[6:8] 常见 0x16 0x01）、0x02=旧协议空包、
 *       0x05=streaming report</li>
 *   <li>[8:16] <strong>LE64</strong> 视频时间戳（UxPlay byteutils_get_long，同为原生序；
 *       真机实锤 02 2b 87 5d 78 16 00 00；report 包无效）</li>
 *   <li>[16:128] 未加密 SPS/PPS 包内含图像尺寸数据（小端 float）</li>
 * </ul>
 *
 * <p>payload = AVCC 链 [len32|nalu]*（此处 NAL 长度为 BE32；SPS/PPS 包内 sps_size/pps_size
 * 为 BE16）；加密包先经 {@link MirroringCrypto}
 * （AES-128-CTR，keystream 跨包连续、不按包重置）解出；统一转 Annex B（00 00 00 01）输出。
 * 解密后校验 forbidden_zero_bit（NALU 首字节最高位必须 0）作为解密正确性判据。</p>
 *
 * @Author: taxiao
 * Github: https://github.com/taxiao213
 */
public final class MirroringStreamParser {

    /** header[4] 包类型（UxPlay 实测注释）。 */
    public static final int PKT_VIDEO_ENCRYPTED = 0x00;
    public static final int PKT_SPS_PPS_PLAIN = 0x01;
    public static final int PKT_EMPTY_OLD = 0x02;
    public static final int PKT_STREAM_REPORT = 0x05;

    public static final int HEADER_LEN = 128;

    private final boolean encrypted;
    private MirroringCrypto crypto;

    /** encrypted=true 时必须随后 setCrypto（真机 SETUP 后注入）。 */
    public MirroringStreamParser(boolean encrypted) {
        this.encrypted = encrypted;
    }

    /** SETUP 完成后注入流密钥（共享实例仅作密钥模板，实际解密走 freshConnection）。 */
    public void setCrypto(MirroringCrypto crypto) {
        this.crypto = crypto;
    }

    /**
     * 为一条新的 mirror TCP 连接派生独立解析器：同密钥但 **keystream 从 IV 重置**
     * （iPhone 每条连接独立计数——2026-12-25 tap 取证）。跨连接共用同一实例会
     * 造成密钥流错位（首连接正常、重连后全乱码）与并发读线程互踩。
     */
    public MirroringStreamParser freshConnection() {
        MirroringStreamParser np = new MirroringStreamParser(encrypted);
        if (crypto != null) {
            np.crypto = crypto.fresh();
        }
        return np;
    }

    /** 已消费的 keystream 字节数（未注入密钥时为 -1），诊断用。 */
    public long cryptoStreamOffset() {
        return crypto == null ? -1 : crypto.streamOffset();
    }

    /** 解析一条视频 payload → Annex B；解密正确性由 forbidden_zero_bit 校验。 */
    public byte[] videoPayloadToAnnexB(int pktType, byte[] payload) {
        if (pktType == PKT_SPS_PPS_PLAIN) {
            byte[] avccRecord = parseAvccRecord(payload);
            if (avccRecord != null) {
                return avccRecord;
            }
        }
        byte[] data = payload;
        if (pktType == PKT_VIDEO_ENCRYPTED && encrypted) {
            if (crypto == null) {
                throw new IllegalStateException("mirroring crypto not set (SETUP 未完成)");
            }
            data = crypto.decryptPacket(payload);
        }
        List<byte[]> nalus = new ArrayList<>();
        int off = 0;
        while (off + 4 <= data.length) {
            int naluLen = ((data[off] & 0xFF) << 24) | ((data[off + 1] & 0xFF) << 16)
                    | ((data[off + 2] & 0xFF) << 8) | (data[off + 3] & 0xFF);
            off += 4;
            if (naluLen <= 0 || off + naluLen > data.length) {
                if (pktType == PKT_VIDEO_ENCRYPTED && encrypted) {
                    throw new IllegalStateException(
                            "AVCC 链解析失败（解密密钥错误或包损坏）: off=" + off);
                }
                break; // 未加密路径的截断保护
            }
            byte[] nalu = new byte[naluLen];
            System.arraycopy(data, off, nalu, 0, naluLen);
            if (encrypted && (nalu[0] & 0x80) != 0) {
                throw new IllegalStateException("forbidden_zero_bit 置位（解密密钥错误的实锤判据）");
            }
            nalus.add(nalu);
            off += naluLen;
        }
        if (nalus.isEmpty()) {
            return new byte[0];
        }
        int total = 0;
        byte[] sc = {0, 0, 0, 1};
        for (byte[] n : nalus) {
            total += sc.length + n.length;
        }
        byte[] out = new byte[total];
        int w = 0;
        for (byte[] n : nalus) {
            System.arraycopy(sc, 0, out, w, sc.length);
            w += sc.length;
            System.arraycopy(n, 0, out, w, n.length);
            w += n.length;
        }
        return out;
    }

    /**
     * 解析 AirPlay 真机 type 0x01 包中的 ISO/IEC 14496-15 avcC（AVCDecoderConfigurationRecord）：
     * [0]=0x01, [1..3]=profile/compat/level, [4]=lenSizeMinusOne, [5]=0xE0|numSPS,
     * [BE16 spsLen][SPS]..., numPPS, [BE16 ppsLen][PPS]...（忽略尾部填充字节）。
     * 不符合 avcC 结构时返回 null，交回调用方按 [len32|nalu]* 兼容处理。
     */
    static byte[] parseAvccRecord(byte[] data) {
        if (data == null || data.length < 7 || data[0] != 1) {
            return null;
        }
        int numSps = data[5] & 0x1F;
        if (numSps <= 0) {
            return null;
        }
        List<byte[]> nalus = new ArrayList<>();
        int off = 6;
        for (int i = 0; i < numSps; i++) {
            if (off + 2 > data.length) {
                return null;
            }
            int len = ((data[off] & 0xFF) << 8) | (data[off + 1] & 0xFF);
            off += 2;
            if (len <= 0 || off + len > data.length) {
                return null;
            }
            byte[] sps = new byte[len];
            System.arraycopy(data, off, sps, 0, len);
            nalus.add(sps);
            off += len;
        }
        if (off >= data.length) {
            return null;
        }
        int numPps = data[off++] & 0xFF;
        for (int i = 0; i < numPps; i++) {
            if (off + 2 > data.length) {
                return null;
            }
            int len = ((data[off] & 0xFF) << 8) | (data[off + 1] & 0xFF);
            off += 2;
            if (len <= 0 || off + len > data.length) {
                return null;
            }
            byte[] pps = new byte[len];
            System.arraycopy(data, off, pps, 0, len);
            nalus.add(pps);
            off += len;
        }
        if (nalus.isEmpty()) {
            return null;
        }
        int total = 0;
        byte[] sc = {0, 0, 0, 1};
        for (byte[] n : nalus) {
            total += sc.length + n.length;
        }
        byte[] out = new byte[total];
        int w = 0;
        for (byte[] n : nalus) {
            System.arraycopy(sc, 0, out, w, sc.length);
            w += sc.length;
            System.arraycopy(n, 0, out, w, n.length);
            w += n.length;
        }
        return out;
    }

    /**
     * 该 Annex B 包是否以「新图像首切片」开始（slice NAL 的 first_mb_in_slice==0）。
     * iPhone AirPlay 把一幅 IDR 拆成多个 type-0 包（多切片 AU），逐包直喂解码器会把
     * 续片当新帧 → 输出全零帧覆盖 IDR（绿屏根因，2026-12-25 AVFrame 探针实锤
     * key=1 部分帧后紧跟 key=0 全零帧）。调用方据此跨包合帧。
     * 返回 true：新图像开始（含 SEI-only/无法判定的保守情形）；false：续片。
     */
    public static boolean startsNewPicture(byte[] annexB) {
        int i = 0;
        int n = annexB.length;
        while (i + 5 < n) {
            // 定位 00 00 00 01 起始码
            if (!(annexB[i] == 0 && annexB[i + 1] == 0 && annexB[i + 2] == 0 && annexB[i + 3] == 1)) {
                i++;
                continue;
            }
            int nalType = annexB[i + 4] & 0x1F;
            if (nalType == 6 || nalType == 9 || nalType == 7 || nalType == 8) {
                // SEI/AUD/SPS/PPS：跳到下一 NAL（AU 边界仍由 slice 判定）
                i += 5;
                continue;
            }
            if (nalType == 1 || nalType == 5) {
                // slice header 首字段 ue(v) first_mb_in_slice，从 NAL 头后第 1 字节起
                return readUe(annexB, i + 5) == 0;
            }
            i += 5;
        }
        return true; // 无 slice（纯 SEI 等）→ 独立成 AU 安全
    }

    /** 从 byteOffset 的 MSB 起 Exp-Golomb ue(v)；解析失败返回 0（视为新图像，保守）。 */
    static long readUe(byte[] d, int byteOffset) {
        int bit = byteOffset * 8;
        int total = d.length * 8;
        int zeros = 0;
        while (bit < total && ((d[bit >> 3] >>> (7 - (bit & 7))) & 1) == 0) {
            zeros++;
            bit++;
        }
        if (bit >= total || zeros > 30) {
            return 0;
        }
        bit++; // 跳过终结位的 1
        long suffix = 0;
        for (int k = 0; k < zeros; k++) {
            if (bit >= total) {
                return 0;
            }
            suffix = (suffix << 1) | ((d[bit >> 3] >>> (7 - (bit & 7))) & 1);
            bit++;
        }
        // codeNum = 2^zeros - 1 + suffix
        return (1L << zeros) - 1 + suffix;
    }

    /**
     * 从流中读一条完整包；流关闭返回 null。
     * 返回 [pktType(int), payload(byte[]), ntpTimestampRaw(long), flags(int)]，
     * flags = header[5]（0x10 = IDR 帧）。
     */
    public Object[] readPacket(InputStream in) throws IOException {
        byte[] header = readFully(in, HEADER_LEN);
        if (header == null) {
            return null;
        }
        int payloadSize = payloadSize(header);
        int pktType = packetType(header);
        long ntpTs = timestampRaw(header);
        if (payloadSize < 0 || payloadSize > 64 * 1024 * 1024) {
            throw new IOException("mirroring payload size insane: " + payloadSize
                    + " type=0x" + Integer.toHexString(pktType) + " header[0:16]=" + hex16(header));
        }
        byte[] payload = readFully(in, payloadSize);
        if (payload == null) {
            return null;
        }
        return new Object[]{pktType, payload, ntpTs, header[5] & 0xFF};
    }

    /** payload_size：小端 32 位（真机实锤）。 */
    public static int payloadSize(byte[] h) {
        return le32(h, 0);
    }

    public static int packetType(byte[] h) {
        return h[4] & 0xFF;
    }

    /** 加密视频包是否 IDR（header[5] & 0x10）。 */
    public static boolean isIdr(byte[] h) {
        return (h[5] & 0x10) != 0;
    }

    /** header[6:8] 选项（SPS/PPS 包常见 0x1601）。 */
    public static int option(byte[] h) {
        return ((h[6] & 0xFF) << 8) | (h[7] & 0xFF);
    }

    /** 视频时间戳原值：小端 64 位（发送端时钟域，Q32.32 外观，无 1900 纪元偏移）。 */
    public static long timestampRaw(byte[] h) {
        return le64(h, 8);
    }

    private static String hex16(byte[] h) {
        java.util.HexFormat f = java.util.HexFormat.of();
        return f.formatHex(java.util.Arrays.copyOf(h, 16));
    }

    private static int le32(byte[] b, int off) {
        return (b[off] & 0xFF) | ((b[off + 1] & 0xFF) << 8) | ((b[off + 2] & 0xFF) << 16)
                | ((b[off + 3] & 0xFF) << 24);
    }

    private static long le64(byte[] b, int off) {
        long v = 0;
        for (int i = 7; i >= 0; i--) {
            v = (v << 8) | (b[off + i] & 0xFFL);
        }
        return v;
    }

    private static byte[] readFully(InputStream in, int len) throws IOException {
        if (len == 0) {
            return new byte[0];
        }
        byte[] out = new byte[len];
        int off = 0;
        while (off < len) {
            int n = in.read(out, off, len - off);
            if (n < 0) {
                if (off == 0) {
                    return null;
                }
                throw new EOFException("mirroring stream truncated");
            }
            off += n;
        }
        return out;
    }
}
