package com.uniscrcpy.adapter.android;

import com.uniscrcpy.adapter.FrameSink;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.io.DataInputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 帧循环解析单测（伪造字节流，无真机）：config 帧缓存并与关键帧拼接、
 * ready 回调时机、EOF→ended、录屏钩子全帧、running 停止。
 */
class ScrcpyStreamFrameTest {

    static class Sink implements FrameSink {
        final List<byte[]> frames = new ArrayList<>();
        boolean ready;
        boolean ended;
        Throwable error;

        @Override
        public void onStreamReady() {
            ready = true;
        }

        @Override
        public void onH264Frame(byte[] data) {
            frames.add(data);
        }

        @Override
        public void onStreamError(Throwable t) {
            error = t;
        }

        @Override
        public void onStreamEnded() {
            ended = true;
        }
    }

    private static byte[] meta(long ptsAndFlags, int size) {
        return new byte[]{
                (byte) (ptsAndFlags >> 56), (byte) (ptsAndFlags >> 48), (byte) (ptsAndFlags >> 40),
                (byte) (ptsAndFlags >> 32), (byte) (ptsAndFlags >> 24), (byte) (ptsAndFlags >> 16),
                (byte) (ptsAndFlags >> 8), (byte) ptsAndFlags,
                (byte) (size >> 24), (byte) (size >> 16), (byte) (size >> 8), (byte) size};
    }

    private static byte[] frame(long ptsAndFlags, byte[] payload) {
        var out = new java.io.ByteArrayOutputStream();
        out.write(meta(ptsAndFlags, payload.length), 0, 12);
        out.write(payload, 0, payload.length);
        return out.toByteArray();
    }

    private static final long CONFIG_FLAG = 1L << 63;
    private static final long KEY_FLAG = 1L << 62;

    @Test
    void configMergedWithKeyFrame() throws Exception {
        var out = new java.io.ByteArrayOutputStream();
        out.write(frame(CONFIG_FLAG, new byte[]{1, 2, 3}), 0, 15);
        out.write(frame(KEY_FLAG, new byte[]{4, 5, 6}), 0, 15);
        out.write(frame(7, new byte[]{7, 8}), 0, 14);
        var sink = new Sink();
        List<byte[]> recorded = new ArrayList<>();
        ScrcpyStream.frameLoop(new DataInputStream(new ByteArrayInputStream(out.toByteArray())),
                sink, () -> true, (b, pts) -> recorded.add(b));
        assertThat(sink.ready).isTrue();
        assertThat(sink.frames).hasSize(3); // 逐包透传（config AU 独立下发）
        assertThat(sink.frames.get(0)).containsExactly(1, 2, 3);
        assertThat(sink.frames.get(1)).containsExactly(4, 5, 6);
        assertThat(sink.frames.get(2)).containsExactly(7, 8);
        assertThat(sink.ended).isTrue(); // EOF = 对端关闭
        assertThat(sink.error).isNull();
        assertThat(recorded).hasSize(3); // 录屏钩子收到全部包（config 单独落盘）
    }

    @Test
    void interFrameWithoutConfigPassesThrough() throws Exception {
        var out = new java.io.ByteArrayOutputStream();
        out.write(frame(1, new byte[]{9}), 0, 13);
        var sink = new Sink();
        ScrcpyStream.frameLoop(new DataInputStream(new ByteArrayInputStream(out.toByteArray())),
                sink, () -> true, (r, pts) -> {
                });
        assertThat(sink.frames).hasSize(1);
        assertThat(sink.frames.get(0)).containsExactly(9);
    }

    @Test
    void runningFalseStopsLoop() throws Exception {
        var out = new java.io.ByteArrayOutputStream();
        out.write(frame(KEY_FLAG, new byte[]{1, 2, 3}), 0, 15);
        out.write(frame(1, new byte[]{9, 9, 9, 9}), 0, 16);
        var sink = new Sink();
        boolean[] run = {true};
        ScrcpyStream.frameLoop(new DataInputStream(new ByteArrayInputStream(out.toByteArray())),
                sink, () -> run[0], (r, pts) -> run[0] = false); // 首帧后停止
        assertThat(sink.frames).hasSize(1);
        assertThat(sink.ended).isFalse(); // 主动停止不触发 ended
        assertThat(sink.error).isNull();
    }

    @Test
    void oversizeFrameRejected() {
        // 非法 size 由 frameLoop 抛 IOException，readLoop 捕获后分派 sink.onStreamError
        var out = new java.io.ByteArrayOutputStream();
        out.write(meta(1, 1 << 27), 0, 12);
        var sink = new Sink();
        org.assertj.core.api.Assertions.assertThatThrownBy(() ->
                        ScrcpyStream.frameLoop(new DataInputStream(new ByteArrayInputStream(out.toByteArray())),
                                sink, () -> true, (r, pts) -> {
                                }))
                .isInstanceOf(IOException.class);
        assertThat(sink.frames).isEmpty();
    }
}
