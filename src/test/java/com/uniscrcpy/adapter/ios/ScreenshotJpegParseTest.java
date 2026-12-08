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

    /**
     * parseGeometrySize：screenshot 响应 geometry 段（真机 2026-12-08 实形）。
     * AX（读界面）挂死窗口期 status 宽高=None 时本通道仍可得——geometry 值 float
     * 形态（390.0）且 base64/caption 在前，解析只认 geometry 段（不误吞）。
     */
    @Test
    void geometryFromRealResponseShape() {
        String resp = "{\"kind\":\"image\",\"jpeg_base64\":\"/9j/4AAQSk...abc\",\"caption\""
                + ":\"390x844 点,图像像素即点坐标(经 CoreDevice)\",\"geometry\":{\"width\":390.0,"
                + "\"height\":844.0,\"point_width\":390.0,\"point_height\":844.0,"
                + "\"region\":{\"x\":0.0,\"y\":0.0,\"width\":390.0,\"height\":844.0},"
                + "\"coordinate_scale\":1.0}}";
        assertArrayEquals(new int[]{390, 844}, IpcHttpControl.parseGeometrySize(resp));
    }

    @Test
    void geometryMissingReturnsZero() {
        assertArrayEquals(new int[]{0, 0},
                IpcHttpControl.parseGeometrySize("{\"kind\":\"error\",\"message\":\"手机未连接\"}"));
        assertArrayEquals(new int[]{0, 0}, IpcHttpControl.parseGeometrySize(null));
        assertArrayEquals(new int[]{0, 0}, IpcHttpControl.parseGeometrySize(""));
    }
}
