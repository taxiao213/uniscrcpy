package com.uniscrcpy.core.record;

import java.util.ArrayList;
import java.util.List;

/**
 * H.264 Annex B ↔ AVCC 纯转换（MP4 封装地基，无 FFmpeg 依赖便于单测）。
 * scrcpy/hosScrcpy 帧流为 Annex B（起始码分段）；MP4 (mov muxer) 要求
 * AVCC（4 字节大端长度前缀）+ avcC (AVCDecoderConfigurationRecord) extradata。
 *
 * <p>坐标系陷阱不涉及此层；NALU 解析只按起始码切分，不做 RBSP 去 payload 层——
 * 播放器/封装器只需要字节完整。</p>
 *
 * @Author: taxiao
 * WeChat：他晓
 * Github: https://github.com/taxiao213
 */
public final class H264AnnexB {

    private H264AnnexB() {
    }

    /** 单个 NALU：type = 首字节低 5 位；data = 不含起始码的完整 NALU 字节。 */
    public record Nalu(int type, byte[] data) {
    }

    /** 参数集分离结果：SPS(type7)/PPS(type8) 与其余 NALU。 */
    public record Params(List<byte[]> sps, List<byte[]> pps, List<Nalu> rest) {
    }

    /** 解析 Annex B 字节流（3/4 字节起始码混合识别）。 */
    public static List<Nalu> parse(byte[] annexB) {
        List<Nalu> out = new ArrayList<>();
        List<Integer> starts = new ArrayList<>();
        for (int i = 0; i + 3 < annexB.length + 1 && i < annexB.length - 2; i++) {
            if ((annexB[i] & 0xFF) == 0 && (annexB[i + 1] & 0xFF) == 0) {
                if ((annexB[i + 2] & 0xFF) == 1) {
                    starts.add(i);
                    i += 2;
                } else if (i + 3 < annexB.length && (annexB[i + 2] & 0xFF) == 0
                        && (annexB[i + 3] & 0xFF) == 1) {
                    starts.add(i);
                    i += 3;
                }
            }
        }
        for (int s = 0; s < starts.size(); s++) {
            int begin = starts.get(s);
            int scLen = (annexB[begin + 2] & 0xFF) == 1 ? 3 : 4;
            int naluStart = begin + scLen;
            int naluEnd = s + 1 < starts.size() ? starts.get(s + 1) : annexB.length;
            if (naluStart >= naluEnd) {
                continue;
            }
            byte[] data = java.util.Arrays.copyOfRange(annexB, naluStart, naluEnd);
            out.add(new Nalu(data[0] & 0x1F, data));
        }
        return out;
    }

    /** 参数集分离。 */
    public static Params splitParams(List<Nalu> nalus) {
        List<byte[]> sps = new ArrayList<>();
        List<byte[]> pps = new ArrayList<>();
        List<Nalu> rest = new ArrayList<>();
        for (Nalu n : nalus) {
            switch (n.type()) {
                case 7 -> sps.add(n.data());
                case 8 -> pps.add(n.data());
                default -> rest.add(n);
            }
        }
        return new Params(sps, pps, rest);
    }

    /** NALU 列表 → AVCC 字节（每段前 4 字节大端长度）。 */
    public static byte[] toAvcc(List<Nalu> nalus) {
        int total = 0;
        for (Nalu n : nalus) {
            total += 4 + n.data().length;
        }
        byte[] out = new byte[total];
        int pos = 0;
        for (Nalu n : nalus) {
            int len = n.data().length;
            out[pos++] = (byte) (len >>> 24);
            out[pos++] = (byte) (len >>> 16);
            out[pos++] = (byte) (len >>> 8);
            out[pos++] = (byte) len;
            System.arraycopy(n.data(), 0, out, pos, len);
            pos += len;
        }
        return out;
    }

    /**
     * SPS/PPS → AVCDecoderConfigurationRecord（avcC box 载荷，首字节 0x01）。
     * profile/compat/level 取首个 SPS 的 1..3 字节；lengthSizeMinusOne=3（4 字节前缀）。
     */
    public static byte[] avcCRecord(List<byte[]> sps, List<byte[]> pps) {
        byte[] firstSps = sps.get(0);
        // 布局：6B 头 + 1B ppsCount 前置于各 (2B len + 内容)
        int size = 6 + 1;
        for (byte[] s : sps) {
            size += 2 + s.length;
        }
        for (byte[] p : pps) {
            size += 2 + p.length;
        }
        byte[] out = new byte[size];
        int pos = 0;
        out[pos++] = 0x01;                       // configurationVersion
        out[pos++] = firstSps[1];                // AVCProfileIndication
        out[pos++] = firstSps[2];                // profile_compatibility
        out[pos++] = firstSps[3];                // AVCLevelIndication
        out[pos++] = (byte) 0xFF;                // lengthSizeMinusOne = 3
        out[pos++] = (byte) (0xE0 | sps.size()); // 0b11100000 | numOfSequenceParameterSets
        for (byte[] s : sps) {
            pos = putLenPrefixed(out, pos, s);
        }
        out[pos++] = (byte) pps.size();          // numOfPictureParameterSets
        for (byte[] p : pps) {
            pos = putLenPrefixed(out, pos, p);
        }
        return out;
    }

    private static int putLenPrefixed(byte[] out, int pos, byte[] data) {
        out[pos++] = (byte) (data.length >>> 8);
        out[pos++] = (byte) data.length;
        System.arraycopy(data, 0, out, pos, data.length);
        return pos + data.length;
    }
}
