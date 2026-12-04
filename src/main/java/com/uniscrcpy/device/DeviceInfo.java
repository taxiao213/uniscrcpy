package com.uniscrcpy.device;

import com.uniscrcpy.adapter.Platform;

/**
 * 一台已连接设备。
 *
 * @param serial     序列号（无线为 IP:端口）
 * @param model      型号（未授权/未知时可能为空或提示文案）
 * @param osVersion  系统版本字符串
 * @param platform   所属平台（Android/HarmonyOS；iOS 预留）
 * @param state      adb/hdc 连接状态：device / unauthorized / offline / ""（未知）
 * @param sdkInt     Android API 级别（仅 Android 平台有意义；0=未知）
 *
 * @Author: taxiao
 * WeChat：他晓
 * CSDN:http://blog.csdn.net/yin13753884368/article
 * Github: https://github.com/taxiao213
 */
public record DeviceInfo(String serial, String model, String osVersion, Platform platform,
                         String state, int sdkInt) {

    public enum Type { REAL, EMULATOR }

    /** 兼容旧构造（鸿蒙主路径；平台默认 HarmonyOS）。 */
    public DeviceInfo(String serial, String model, String osVersion) {
        this(serial, model, osVersion, Platform.HARMONY, "device", 0);
    }

    public DeviceInfo(String serial, String model, String osVersion, Platform platform) {
        this(serial, model, osVersion, platform, "device", 0);
    }

    public Type type() {
        return serial.startsWith("127.0.") ? Type.EMULATOR : Type.REAL;
    }

    public boolean unauthorized() {
        return "unauthorized".equals(state);
    }

    /** 列表展示文本：型号 (序列号)；型号未知时只显示序列号；跨平台列表追加平台标记。 */
    public String displayName() {
        String base = (model == null || model.isBlank()) ? serial : model + "  (" + serial + ")";
        return base + " · " + (platform != null ? platform.displayName() : "HarmonyOS");
    }
}
