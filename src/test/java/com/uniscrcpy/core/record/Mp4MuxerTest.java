package com.uniscrcpy.core.record;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * MP4 封装器回归：真 avformat 产物结构断言（ftyp/avcC/moov）+ 分段/缓冲/计数器模式。
 * 合成 SPS/PPS（真实编码器尾字节含 stop bit），avformat 只要求 avcC 记录结构合法。
 *
 * @Author: taxiao
 * WeChat：他晓
 * Github: https://github.com/taxiao213
 */
class Mp4MuxerTest {

    private static final byte[] SPS = {0x67, 0x64, 0x00, 0x28, (byte) 0xAC, (byte) 0x80};
    private static final byte[] PPS = {0x68, (byte) 0xEB, 0x43};
    private static final byte[] SPS2 = {0x67, 0x64, 0x00, 0x1F, (byte) 0xB0, (byte) 0x80};
    private static final byte[] PPS2 = {0x68, 0x00, 0x11};

    private static byte[] annexb(byte[]... nalus) {
        java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
        for (byte[] nalu : nalus) {
            out.writeBytes(new byte[]{0, 0, 0, 1});
            out.writeBytes(nalu);
        }
        return out.toByteArray();
    }

    private static final long FLAG_CONFIG = Mp4Muxer.FLAG_CONFIG;
    private static final long FLAG_KEY = Mp4Muxer.FLAG_KEY_FRAME;

    @Test
    @DisplayName("基础封装：config→IDR→P 序列产出合法 mp4（ftyp/avcC/moov）")
    void basicMux(@TempDir Path dir) throws Exception {
        Path out = dir.resolve("rec.mp4");
        Mp4Muxer muxer = Mp4Muxer.open(out, () -> new int[]{1080, 2400}, 30);
        muxer.writePacket(annexb(SPS, PPS), FLAG_CONFIG);
        muxer.writePacket(annexb(IDR(200)), FLAG_KEY | 1_000_000L);
        muxer.writePacket(annexb(P(60)), 1_133_333L);
        muxer.writePacket(annexb(P(60)), 1_266_667L);
        Path result = muxer.close();

        assertThat(result).isEqualTo(out);
        assertThat(Files.size(out)).isGreaterThan(64);
        byte[] bytes = Files.readAllBytes(out);
        // MP4 box 布局：[4B 大端 size]["ftyp"]... → fourcc 在第 4 字节
        assertThat(indexOf(bytes, "ftyp")).isEqualTo(4);
        assertThat(indexOf(bytes, "avcC")).isGreaterThan(0);
        assertThat(indexOf(bytes, "moov")).isGreaterThan(0); // faststart：moov 已前移
    }

    private static byte[] IDR(int len) {
        byte[] b = new byte[len];
        b[0] = 0x65;
        for (int i = 1; i < len; i++) {
            b[i] = (byte) (i * 31);
        }
        return b;
    }

    private static byte[] P(int len) {
        byte[] b = new byte[len];
        b[0] = 0x41;
        for (int i = 1; i < len; i++) {
            b[i] = (byte) (i * 7);
        }
        return b;
    }

    @Test
    @DisplayName("录制中途启动：IDR 先于参数集到达 → 缓冲后在 config 时冲写")
    void midStreamStart(@TempDir Path dir) throws Exception {
        Path out = dir.resolve("rec.mp4");
        Mp4Muxer muxer = Mp4Muxer.open(out, () -> new int[]{1080, 2400}, 30);
        muxer.writePacket(annexb(IDR(100)), FLAG_KEY | 500_000L); // 参数集未就绪 → 缓冲
        muxer.writePacket(annexb(P(50)), 633_333L);
        muxer.writePacket(annexb(SPS, PPS), FLAG_CONFIG);
        muxer.writePacket(annexb(P(50)), 766_667L);
        Path result = muxer.close();

        assertThat(result).isEqualTo(out);
        byte[] bytes = Files.readAllBytes(out);
        assertThat(indexOf(bytes, "moov")).isGreaterThan(0);
        assertThat(indexOf(bytes, "avcC")).isGreaterThan(0);
    }

    @Test
    @DisplayName("server 无 pts → fps 计数器模式，moov 正常写出")
    void counterMode(@TempDir Path dir) throws Exception {
        Path out = dir.resolve("rec.mp4");
        Mp4Muxer muxer = Mp4Muxer.open(out, () -> new int[]{1080, 2400}, 30);
        muxer.writePacket(annexb(SPS, PPS), FLAG_CONFIG);
        for (int i = 0; i < 10; i++) {
            muxer.writePacket(annexb(i == 0 ? IDR(80) : P(40)), i == 0 ? FLAG_KEY : 0);
        }
        Path result = muxer.close();
        assertThat(result).isEqualTo(out);
        assertThat(indexOf(Files.readAllBytes(out), "moov")).isGreaterThan(0);
    }

    @Test
    @DisplayName("旋转（SPS 变化）→ 自动分段：两段文件，close 返回最后一段")
    void rotationSegments(@TempDir Path dir) throws Exception {
        Path base = dir.resolve("rec.mp4");
        Mp4Muxer muxer = Mp4Muxer.open(base, () -> new int[]{1080, 2400}, 30);
        muxer.writePacket(annexb(SPS, PPS), FLAG_CONFIG);
        muxer.writePacket(annexb(IDR(100)), FLAG_KEY | 1_000_000L);
        // 旋转：新 SPS/PPS
        muxer.writePacket(annexb(SPS2, PPS2), FLAG_CONFIG);
        muxer.writePacket(annexb(IDR(100)), FLAG_KEY | 2_000_000L);
        Path last = muxer.close();

        List<Path> segs = muxer.segments();
        assertThat(segs).hasSize(2);
        assertThat(last).isEqualTo(segs.get(1));
        assertThat(Files.exists(segs.get(0))).isTrue();
        assertThat(Files.exists(segs.get(1))).isTrue();
        assertThat(segs.get(1).getFileName().toString()).isNotEqualTo("rec.mp4");
        assertThat(indexOf(Files.readAllBytes(segs.get(1)), "avcC")).isGreaterThan(0);
    }

    @Test
    @DisplayName("全程无参数集（如设备侧零帧）→ close 返回 null，不产生文件")
    void noParams_returnsNull(@TempDir Path dir) throws Exception {
        Path out = dir.resolve("rec.mp4");
        Mp4Muxer muxer = Mp4Muxer.open(out, () -> new int[]{1080, 2400}, 30);
        muxer.writePacket(annexb(IDR(50)), FLAG_KEY | 1_000L); // 无 SPS/PPS → 只能缓冲
        assertThat(muxer.close()).isNull();
        assertThat(Files.exists(out)).isFalse();
    }

    private static int indexOf(byte[] haystack, String needle) {
        byte[] n = needle.getBytes(java.nio.charset.StandardCharsets.US_ASCII);
        outer:
        for (int i = 0; i + n.length <= haystack.length; i++) {
            for (int j = 0; j < n.length; j++) {
                if (haystack[i + j] != n[j]) {
                    continue outer;
                }
            }
            return i;
        }
        return -1;
    }
}
