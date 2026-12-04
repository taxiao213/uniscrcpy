package com.uniscrcpy.adapter.ios.quicktime;

import java.util.ArrayList;
import java.util.List;

/**
 * CoreMedia 基础结构体编解码（小端）。
 * 协议文档 §4 + qvh coremedia/cmtime.go + cmsamplebuf.go。
 *
 * <p>结构：
 * <pre>
 * CMTime          (24B) : u64 value | u32 scale | u32 flags | u64 epoch
 * CMSampleBuffer  (变长) : [sbuf magic + length] + opts | stia | nsmp | ssiz | sdat | fdsc | satt | sary ...
 * CMSampleTimingInfo (72B) : Duration(CMTime) + PresentationTimeStamp(CMTime) + DecodeTimeStamp(CMTime)
 * </pre>
 *
 * @author taxiao
 */
public final class QTCodecs {
    private QTCodecs() {}

    // CMTime constants
    public static final int CM_TIME_BYTES = 24;
    public static final long TIME_NS_SCALE = 1_000_000_000L; // kCMTimeScale for nanoseconds

    // CMSampleBuffer magics（编译期常量）
    public static final int MAGIC_SBUF = 0x73627566;  // "sbuf"
    public static final int MAGIC_OPTS = 0x6F707473;  // "opts"
    public static final int MAGIC_STIA = 0x73746961;  // "stia"
    public static final int MAGIC_SDAT = 0x73646174;  // "sdat"
    public static final int MAGIC_SATT = 0x73617474;  // "satt"
    public static final int MAGIC_SARY = 0x73617279;  // "sary"
    public static final int MAGIC_SSIZ = 0x7373697A;  // "ssiz"
    public static final int MAGIC_NSMP = 0x6E736D70;  // "nsmp"
    public static final int MAGIC_FDSC = 0x66647363;  // "fdsc"

    /** CMTime = 24B 小端。 */
    public static final class CMTime {
        public long value;
        public int scale;
        public int flags;
        public long epoch;

        public CMTime() {}
        public CMTime(long value, int scale) { this.value = value; this.scale = scale; }

        public double seconds() {
            if (scale == 0) return 0;
            return (double) value / (double) scale;
        }

        /** 当前 hostTime 的 CMTime（nanoseconds scale）。 */
        public static CMTime nowNs() {
            long ns = System.nanoTime();
            return new CMTime(ns, (int) TIME_NS_SCALE);
        }
    }

    public static byte[] writeCMTime(CMTime t) {
        byte[] b = new byte[CM_TIME_BYTES];
        QTLittleEndian.putU64(b, 0, t.value);
        QTLittleEndian.putU32(b, 8, t.scale);
        QTLittleEndian.putU32(b, 12, t.flags);
        QTLittleEndian.putU64(b, 16, t.epoch);
        return b;
    }

    public static CMTime readCMTime(byte[] data, int off) {
        CMTime t = new CMTime();
        t.value = QTLittleEndian.u64(data, off);
        t.scale = QTLittleEndian.u32(data, off + 8);
        t.flags = QTLittleEndian.u32(data, off + 12);
        t.epoch = QTLittleEndian.u64(data, off + 16);
        return t;
    }

    /** 从 32B (24 CMTime + 8 extra) 的 SYNC TIME reply body 读 time。 */
    public static CMTime readCMTimeReplyBody(byte[] data, int off) {
        // SYNC TIME RPLY body 从 off+8 开始是 CMTime（跳过 correlationId+0 padding）
        return readCMTime(data, off);
    }

    // --- CMSampleBuffer ---

    public static final class CMSampleBuffer {
        public CMTime outputPresentationTimestamp;
        public byte[] sampleData;        // NALU（video）或 PCM（audio）
        public int numSamples;
        public boolean hasFormatDescription;
        public byte[] formatDescriptionBytes;
        public byte[] attachmentsBytes;
        public byte[] saryBytes;
        public int[] sampleSizes;
        public List<CMTime> sampleTimingInfo;
        public int mediaType;           // 'vide' or 'soun'

        /** 从 ASYN FEED/EAT payload 里的 CMSampleBuffer 完整解析。
         *  data 指向 CMSampleBuffer 头部起始（即 sbuf magic + length 处）。 */
        public static CMSampleBuffer parse(byte[] data, int off) {
            CMSampleBuffer buf = new CMSampleBuffer();
            int totalLen = QTLittleEndian.u32(data, off);
            // 8 = length(4) + sbuf magic(4) → payloadLen = totalLen - 8
            // 但要注意 CMSampleBuffer 本身就是 ASYN FEED 的 payload：
            //   ASYN FEED = [4B len][4B ASYN magic][8B clockRef][4B FEED magic][4B CMSampleBuf len][4B sbuf magic][CMSampleBuf body...]
            // 调用点会先剥掉 ASYN header 和 CMSampleBuf 的外层 length，data 应该在 sbuf magic 位置
            if (QTLittleEndian.u32(data, off + 4) != MAGIC_SBUF) {
                throw new IllegalArgumentException("Expected sbuf magic at " + off);
            }
            int payloadEnd = off + totalLen;
            int pos = off + 8; // 跳过 totalLen + sbuf magic

            while (pos < payloadEnd) {
                int entryLen = QTLittleEndian.u32(data, pos);
                if (entryLen == 0) break;
                int magic = QTLittleEndian.u32(data, pos + 4);
                int bodyOff = pos + 8;
                int bodyLen = entryLen - 8;

                switch (magic) {
                    case MAGIC_OPTS:
                        buf.outputPresentationTimestamp = readCMTime(data, bodyOff);
                        break;
                    case MAGIC_STIA:
                        buf.sampleTimingInfo = parseStia(data, bodyOff, bodyLen);
                        break;
                    case MAGIC_SDAT:
                        buf.sampleData = new byte[bodyLen];
                        System.arraycopy(data, bodyOff, buf.sampleData, 0, bodyLen);
                        break;
                    case MAGIC_NSMP:
                        buf.numSamples = QTLittleEndian.u32(data, bodyOff);
                        break;
                    case MAGIC_SSIZ:
                        buf.sampleSizes = parseSampleSizes(data, bodyOff, bodyLen);
                        break;
                    case MAGIC_FDSC:
                        buf.hasFormatDescription = true;
                        buf.formatDescriptionBytes = new byte[entryLen];
                        System.arraycopy(data, pos, buf.formatDescriptionBytes, 0, entryLen);
                        break;
                    case MAGIC_SATT:
                        buf.attachmentsBytes = new byte[entryLen];
                        System.arraycopy(data, pos, buf.attachmentsBytes, 0, entryLen);
                        break;
                    case MAGIC_SARY:
                        buf.saryBytes = new byte[entryLen];
                        System.arraycopy(data, pos, buf.saryBytes, 0, entryLen);
                        break;
                    default:
                        // 未知 magic，跳过
                }
                pos += entryLen;
            }
            return buf;
        }

        private static int[] parseSampleSizes(byte[] data, int off, int len) {
            int n = len / 4;
            int[] sizes = new int[n];
            for (int i = 0; i < n; i++) sizes[i] = QTLittleEndian.u32(data, off + i * 4);
            return sizes;
        }

        private static List<CMTime> parseStia(byte[] data, int off, int len) {
            int perEntry = CM_TIME_BYTES * 3;
            int n = len / perEntry;
            List<CMTime> list = new ArrayList<>(n * 3);
            for (int i = 0; i < n; i++) {
                int base = off + i * perEntry;
                list.add(readCMTime(data, base));
                list.add(readCMTime(data, base + CM_TIME_BYTES));
                list.add(readCMTime(data, base + CM_TIME_BYTES * 2));
            }
            return list;
        }
    }

    /** FormatDescriptor 内嵌的 H.264 SPS/PPS 提取（CVRP 字典里 FormatDescription 结构）。
     *  从 CoreMedia CMFormatDescription 的 extensions 字典里拿 "SampleDescriptionExtensionAtoms" → "avcC" 里的 SPS/PPS。
     *  这是 CVRP RPLY 里给出的初始 SPS/PPS，比逐包自寻更可靠。
     */
    public static class FormatDescriptorExtractor {
        // fdsc 内部 extension dict 里 "SampleDescriptionExtensionAtoms" 下的 "avcC" key
        // avcC box 格式：[1B version=1][1B profile][1B compat][1B level][1B reserved(0xFF)][1B lengthSizeMinusOne(0xFF)]
        //                [1B reserved(0xF8)][1B numSPS][2B SPS length][SPS bytes][1B numPPS][2B PPS length][PPS bytes]
        public static byte[] extractAvcC(byte[] fdscBytes) {
            // 简化：直接找 avcC 字节序列的位置
            byte[] marker = new byte[]{'a', 'v', 'c', 'C'};
            for (int i = 0; i < fdscBytes.length - 4; i++) {
                if (fdscBytes[i] == marker[0] && fdscBytes[i + 1] == marker[1]
                        && fdscBytes[i + 2] == marker[2] && fdscBytes[i + 3] == marker[3]) {
                    // avcC 后面 8 字节是 [4B len][4B 'datv']，然后才是 avcC body
                    int avcCbodyOff = i + 16;
                    // 再往前 4 字节是 avcC 的 length（小端）
                    int avcCLen = QTLittleEndian.u32(fdscBytes, i - 4);
                    byte[] avcC = new byte[avcCLen - 8]; // 减去 magic 头
                    System.arraycopy(fdscBytes, avcCbodyOff, avcC, 0, avcC.length);
                    return avcC;
                }
            }
            return null;
        }

        /** 从 avcC box 提取 SPS 和 PPS，并转成 Annex B 格式（带 00 00 00 01 起始码）。 */
        public static byte[] extractSpsPpsAnnexB(byte[] avcC) {
            if (avcC == null || avcC.length < 8) return null;
            int pos = 6; // 跳过 version(1) + profile + compat + level + reserved(FF) + lengthSizeMinusOne(FF)
            // SPS
            int numSPS = avcC[pos++] & 0x1F;
            if (numSPS == 0) return null;
            int spsLen = ((avcC[pos] & 0xFF) << 8) | (avcC[pos + 1] & 0xFF);
            pos += 2;
            byte[] sps = new byte[spsLen];
            System.arraycopy(avcC, pos, sps, 0, spsLen);
            pos += spsLen;

            // PPS
            int numPPS = avcC[pos++];
            int ppsLen = ((avcC[pos] & 0xFF) << 8) | (avcC[pos + 1] & 0xFF);
            pos += 2;
            byte[] pps = new byte[ppsLen];
            System.arraycopy(avcC, pos, pps, 0, ppsLen);

            // 组装 Annex B
            byte[] start = new byte[]{0, 0, 0, 1};
            byte[] out = new byte[4 + spsLen + 4 + ppsLen];
            System.arraycopy(start, 0, out, 0, 4);
            System.arraycopy(sps, 0, out, 4, spsLen);
            System.arraycopy(start, 0, out, 4 + spsLen, 4);
            System.arraycopy(pps, 0, out, 4 + spsLen + 4, ppsLen);
            return out;
        }
    }

    /** AudioStreamBasicDescription — 40B，AFMT 里收到，audio 输出配置用。
     *  参考 Apple CoreAudioTypes.h。
     */
    public static final class AudioStreamBasicDescription {
        public double sampleRate;      // 8B float64
        public String formatId;        // 4B 'lpcm'
        public int formatFlags;        // 4B
        public int bytesPerPacket;     // 4B
        public int framesPerPacket;    // 4B
        public int bytesPerFrame;      // 4B
        public int channelsPerFrame;   // 4B
        public int bitsPerChannel;     // 4B
        public int reserved;           // 4B padding

        /** 从 AFMT body（40B）读。 */
        public static AudioStreamBasicDescription parse(byte[] data, int off) {
            AudioStreamBasicDescription a = new AudioStreamBasicDescription();
            a.sampleRate = QTLittleEndian.f64(data, off);
            a.formatId = new String(data, off + 8, 4, java.nio.charset.StandardCharsets.US_ASCII);
            a.formatFlags = QTLittleEndian.u32(data, off + 12);
            a.bytesPerPacket = QTLittleEndian.u32(data, off + 16);
            a.framesPerPacket = QTLittleEndian.u32(data, off + 20);
            a.bytesPerFrame = QTLittleEndian.u32(data, off + 24);
            a.channelsPerFrame = QTLittleEndian.u32(data, off + 28);
            a.bitsPerChannel = QTLittleEndian.u32(data, off + 32);
            a.reserved = QTLittleEndian.u32(data, off + 36);
            return a;
        }
    }
}
