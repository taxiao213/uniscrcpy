package com.uniscrcpy.adapter.android.scrcpy;

import java.io.DataInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;

/**
 * scrcpy video socket 握手解析（可单测）：
 * forward 模式首连接带 1B dummy；reverse 模式无。
 * 内容 = 64B 设备名（UTF-8 零填充）+ codecId i32 + 宽 i32 + 高 i32（大端）。
 *
 * @Author: taxiao
 * Github: https://github.com/taxiao213
 */
public final class ScrcpyHandshake {

    private ScrcpyHandshake() {
    }

    public record Info(String deviceName, int codecId, int width, int height) {
        public boolean isH264() {
            return codecId == ScrcpyProtocol.CODEC_ID_H264;
        }
    }

    public static Info read(DataInputStream in, boolean dummyByte) throws IOException {
        if (dummyByte) {
            in.readUnsignedByte(); // forward 模式：首连接 1B 探测字节
        }
        byte[] name = in.readNBytes(ScrcpyProtocol.deviceNameFieldLength());
        String deviceName = new String(name, StandardCharsets.UTF_8).trim();
        int codecId = in.readInt();
        int width = in.readInt();
        int height = in.readInt();
        return new Info(deviceName, codecId, width, height);
    }
}
