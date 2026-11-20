package com.hnscrcpy.device;

import com.hnscrcpy.adapter.Platform;

/**
 * 一台已连接设备。type 由序列号前缀推断：127.0.* 为模拟器。
 *
 * @param platform  所属平台（Android/HarmonyOS；iOS 预留）
 *
 * @Author: taxiao
 * WeChat：他晓
 * CSDN:http://blog.csdn.net/yin13753884368/article
 * Github: https://github.com/taxiao213
 */
public record DeviceInfo(String serial, String model, String osVersion, Platform platform) {

    public enum Type { REAL, EMULATOR }

    /** 兼容旧构造（鸿蒙主路径；平台默认 HarmonyOS）。 */
    public DeviceInfo(String serial, String model, String osVersion) {
        this(serial, model, osVersion, Platform.HARMONY);
    }

    public Type type() {
        return serial.startsWith("127.0.") ? Type.EMULATOR : Type.REAL;
    }

    /** 列表展示文本：型号 (序列号)；型号未知时只显示序列号；跨平台列表追加平台标记。 */
    public String displayName() {
        String base = (model == null || model.isBlank()) ? serial : model + "  (" + serial + ")";
        return base + " · " + (platform != null ? platform.displayName() : "HarmonyOS");
    }
}
