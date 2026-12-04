package com.uniscrcpy.adapter.ios;

import org.junit.jupiter.api.Test;

import java.util.Base64;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

/**
 * iOS daemon screenshot op 响应解析（jpeg_base64 提取）回归。
 */
class ScreenshotJpegParseTest {

    @Test
    void parsesJpegBase64FromResponse() {
        byte[] jpeg = {(byte) 0xFF, (byte) 0xD8, (byte) 0xFF, (byte) 0xE0, 1, 2, 3};
        String b64 = Base64.getEncoder().encodeToString(jpeg);
        String resp = "{\"kind\":\"image\",\"jpeg_base64\":\"" + b64 + "\"}";
        assertArrayEquals(jpeg, IpcHttpControl.parseJpegBase64(resp));
    }

    @Test
    void returnsNullOnMissingField() {
        assertNull(IpcHttpControl.parseJpegBase64("{\"kind\":\"text\",\"text\":\"err\"}"));
        assertNull(IpcHttpControl.parseJpegBase64(null));
    }

    @Test
    void returnsNullOnBadBase64() {
        String resp = "{\"kind\":\"image\",\"jpeg_base64\":\"%%%not-base64%%%\"}";
        assertNull(IpcHttpControl.parseJpegBase64(resp));
    }
}
