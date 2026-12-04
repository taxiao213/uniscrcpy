package com.uniscrcpy.core.record;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Annex B ↔ AVCC 纯转换回归：MP4 封装的地基。scrcpy/hosScrcpy 流为 Annex B
 * （00 00 01 / 00 00 00 01 起始码），MP4 要求 AVCC（长度前缀）+ avcC 配置记录。
 *
 * @Author: taxiao
 * WeChat：他晓
 * Github: https://github.com/taxiao213
 */
class H264AnnexBTest {

    // SPS 尾字节含 rbsp stop bit（≥0x80）——真实编码器输出不可能以裸 0x00 结尾
    // （那会是 Annex B 的 trailing_zero_8bits，不属于 NALU，解析时按规范剥离）
    private static final byte[] SPS = {0x67, 0x64, 0x00, 0x28, (byte) 0xAC, (byte) 0x80};
    private static final byte[] PPS = {0x68, (byte) 0xEB, 0x43};
    private static final byte[] IDR = {0x65, 0x11, 0x22, 0x33};
    private static final byte[] P = {0x41, 0x55};

    private static byte[] annexb(byte[]... nalus) {
        java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
        for (byte[] nalu : nalus) {
            out.writeBytes(new byte[]{0, 0, 0, 1});
            out.writeBytes(nalu);
        }
        return out.toByteArray();
    }

    @Test
    @DisplayName("解析 Annex B：3/4 字节起始码混合都能识别，类型正确")
    void parse_handlesMixedStartCodes() {
        java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
        out.writeBytes(new byte[]{0, 0, 0, 1});
        out.writeBytes(SPS);
        out.writeBytes(new byte[]{0, 0, 1}); // 3 字节起始码
        out.writeBytes(PPS);
        out.writeBytes(new byte[]{0, 0, 0, 1});
        out.writeBytes(IDR);

        List<H264AnnexB.Nalu> nalus = H264AnnexB.parse(out.toByteArray());
        assertThat(nalus).hasSize(3);
        assertThat(nalus.get(0).type()).isEqualTo(7);
        assertThat(nalus.get(1).type()).isEqualTo(8);
        assertThat(nalus.get(2).type()).isEqualTo(5);
        assertThat(nalus.get(0).data()).isEqualTo(SPS);
        assertThat(nalus.get(1).data()).isEqualTo(PPS);
        assertThat(nalus.get(2).data()).isEqualTo(IDR);
    }

    @Test
    @DisplayName("splitParams：SPS/PPS 与其余 NALU 分离")
    void splitParams_separatesParameterSets() {
        List<H264AnnexB.Nalu> nalus = H264AnnexB.parse(annexb(SPS, PPS, IDR, P));
        H264AnnexB.Params params = H264AnnexB.splitParams(nalus);
        assertThat(params.sps()).containsExactly(SPS);
        assertThat(params.pps()).containsExactly(PPS);
        assertThat(params.rest()).hasSize(2);
        assertThat(params.rest().get(0).type()).isEqualTo(5);
        assertThat(params.rest().get(1).type()).isEqualTo(1);
    }

    @Test
    @DisplayName("toAvcc：起始码换 4 字节大端长度前缀")
    void toAvcc_lengthPrefixes() {
        byte[] avcc = H264AnnexB.toAvcc(List.of(
                new H264AnnexB.Nalu(5, IDR),
                new H264AnnexB.Nalu(1, P)));
        assertThat(avcc).hasSize((4 + IDR.length) + (4 + P.length));
        // 第一个长度 = IDR 长度
        assertThat(avcc[0]).isZero();
        assertThat(avcc[1]).isZero();
        assertThat(avcc[2]).isZero();
        assertThat(avcc[3]).isEqualTo((byte) IDR.length);
        assertThat(java.util.Arrays.copyOfRange(avcc, 4, 4 + IDR.length)).isEqualTo(IDR);
    }

    @Test
    @DisplayName("avcC 记录：configurationVersion=1、lengthSize=4、SPS/PPS 计数与长度正确、profile 取自 SPS")
    void avcCRecord_layout() {
        byte[] rec = H264AnnexB.avcCRecord(List.of(SPS), List.of(PPS));
        // 布局：5B 头 + 1B(0xE0|spsCount) + (2+len)×SPS + 1B ppsCount + (2+len)×PPS
        int expected = 6 + (2 + SPS.length) + 1 + (2 + PPS.length);
        assertThat(rec).hasSize(expected);
        assertThat(rec[0]).isEqualTo((byte) 1);            // configurationVersion
        assertThat(rec[1]).isEqualTo(SPS[1]);              // AVCProfileIndication
        assertThat(rec[2]).isEqualTo(SPS[2]);              // profile_compatibility
        assertThat(rec[3]).isEqualTo(SPS[3]);              // AVCLevelIndication
        assertThat(rec[4]).isEqualTo((byte) 0xFF);         // lengthSizeMinusOne=3
        assertThat(rec[5]).isEqualTo((byte) 0xE1);         // 0xE0 | spsCount=1
        assertThat(rec[6]).isZero();
        assertThat(rec[7]).isEqualTo((byte) SPS.length);   // SPS 长度（2B 大端）
        assertThat(java.util.Arrays.copyOfRange(rec, 8, 8 + SPS.length)).isEqualTo(SPS);
        int ppsCountAt = 8 + SPS.length;
        assertThat(rec[ppsCountAt]).isEqualTo((byte) 1);   // ppsCount
        assertThat(rec[ppsCountAt + 1]).isZero();
        assertThat(rec[ppsCountAt + 2]).isEqualTo((byte) PPS.length);
        assertThat(java.util.Arrays.copyOfRange(rec, ppsCountAt + 3, rec.length)).isEqualTo(PPS);
    }

    @Test
    @DisplayName("多 SPS/PPS 时计数与排列正确")
    void avcCRecord_multipleParamSets() {
        byte[] sps2 = {0x67, 0x64, 0x00, 0x1F};
        byte[] pps2 = {0x68, 0x00, 0x11};
        byte[] rec = H264AnnexB.avcCRecord(List.of(SPS, sps2), List.of(PPS, pps2));
        assertThat(rec[5]).isEqualTo((byte) 0xE2); // 2 个 SPS
        int afterSps = 6 + (2 + SPS.length) + (2 + sps2.length);
        assertThat(rec[afterSps]).isEqualTo((byte) 2);
    }
}
