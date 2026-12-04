package com.uniscrcpy.adapter.android.scrcpy;

import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.io.DataInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** video socket 握手解析：reverse（无 dummy）/ forward（有 dummy）/ 错误流。 */
class ScrcpyHandshakeTest {

    private static byte[] handshakeBytes(String name, int codecId, int w, int h, boolean dummy) {
        var out = new java.io.ByteArrayOutputStream();
        if (dummy) {
            out.write(0);
        }
        byte[] nameBytes = name.getBytes(StandardCharsets.UTF_8);
        out.write(nameBytes, 0, Math.min(nameBytes.length, 64));
        for (int i = nameBytes.length; i < 64; i++) {
            out.write(0);
        }
        out.write((codecId >> 24) & 0xFF);
        out.write((codecId >> 16) & 0xFF);
        out.write((codecId >> 8) & 0xFF);
        out.write(codecId & 0xFF);
        out.write((w >> 24) & 0xFF);
        out.write((w >> 16) & 0xFF);
        out.write((w >> 8) & 0xFF);
        out.write(w & 0xFF);
        out.write((h >> 24) & 0xFF);
        out.write((h >> 16) & 0xFF);
        out.write((h >> 8) & 0xFF);
        out.write(h & 0xFF);
        return out.toByteArray();
    }

    @Test
    void reverseModeNoDummy() throws Exception {
        var in = new DataInputStream(new java.io.ByteArrayInputStream(
                handshakeBytes("Pixel 8", ScrcpyProtocol.CODEC_ID_H264, 1080, 2400, false)));
        ScrcpyHandshake.Info info = ScrcpyHandshake.read(in, false);
        assertThat(info.deviceName()).isEqualTo("Pixel 8");
        assertThat(info.isH264()).isTrue();
        assertThat(info.width()).isEqualTo(1080);
        assertThat(info.height()).isEqualTo(2400);
    }

    @Test
    void forwardModeWithDummy() throws Exception {
        var in = new DataInputStream(new java.io.ByteArrayInputStream(
                handshakeBytes("Mate 60", ScrcpyProtocol.CODEC_ID_H264, 1272, 2860, true)));
        ScrcpyHandshake.Info info = ScrcpyHandshake.read(in, true);
        assertThat(info.deviceName()).isEqualTo("Mate 60");
        assertThat(info.width()).isEqualTo(1272);
    }

    @Test
    void wrongCodecRejected() throws Exception {
        var in = new DataInputStream(new java.io.ByteArrayInputStream(
                handshakeBytes("X", ScrcpyProtocol.CODEC_ID_H264 + 1, 1080, 2400, false)));
        ScrcpyHandshake.Info info = ScrcpyHandshake.read(in, false);
        assertThat(info.isH264()).isFalse();
    }

    @Test
    void truncatedThrows() {
        var in = new DataInputStream(new java.io.ByteArrayInputStream(new byte[10]));
        assertThatThrownBy(() -> ScrcpyHandshake.read(in, false)).isInstanceOf(IOException.class);
    }
}
