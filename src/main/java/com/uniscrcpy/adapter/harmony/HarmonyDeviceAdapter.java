package com.uniscrcpy.adapter.harmony;

import com.uniscrcpy.adapter.DeviceAdapter;
import com.uniscrcpy.adapter.DeviceConnection;
import com.uniscrcpy.adapter.Platform;
import com.uniscrcpy.adapter.VideoConfig;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * HarmonyOS 平台适配器。
 *
 * <p>路由策略：</p>
 * <ul>
 *   <li>普通鸿蒙手机/平板 → {@link HarmonyConnection}（hosScrcpy H.264 实时投屏）。</li>
 *   <li><b>鸿蒙 PC（2in1）且系统 ≥ 7.0</b> → {@link HarmonyPcConnection}（截图降级通道）。
 *       原因：hosScrcpy 设备端投屏库（6.x 编译）在 7.0 上因 Rosen DisplayManager ABI
 *       变更 dlopen 失败，实时 H.264 不可用；截图 + uitest 注入是当前唯一可行路径。</li>
 * </ul>
 *
 * @Author: taxiao
 * WeChat：他晓
 * Github: https://github.com/taxiao213
 */
public final class HarmonyDeviceAdapter implements DeviceAdapter {

    private static final Logger log = LoggerFactory.getLogger(HarmonyDeviceAdapter.class);
    private static final Pattern MAJOR = Pattern.compile("(\\d+)\\.");

    @Override
    public Platform platform() {
        return Platform.HARMONY;
    }

    @Override
    public DeviceConnection open(String serial, VideoConfig config) {
        HdcClient hdc = new HdcClient();
        if (useScreenshotMode(hdc, serial)) {
            log.info("device {} 为鸿蒙 PC(2in1)/7.0+，启用截图降级通道", serial);
            return new HarmonyPcConnection(serial, config);
        }
        return new HarmonyConnection(serial, config);
    }

    /** 是否走截图降级通道：设备类型为 2in1 且系统主版本 ≥ 7。包可见便于测试。 */
    static boolean useScreenshotMode(HdcClient hdc, String sn) {
        String type = safeParam(hdc, sn, "const.product.devicetype");
        if (type.isEmpty()) {
            // 设备刚上线时 hdc 可能瞬时失败，短暂重试一次
            sleepQuietly(800);
            type = safeParam(hdc, sn, "const.product.devicetype");
        }
        if (!"2in1".equals(type)) {
            return false;
        }
        String version = safeParam(hdc, sn, "const.product.os.dist.version");
        if (version.isEmpty()) {
            version = safeParam(hdc, sn, "const.product.software.version");
        }
        return majorOf(version) >= 7;
    }

    private static String safeParam(HdcClient hdc, String sn, String name) {
        try {
            String v = hdc.getParam(sn, name);
            if (v == null || v.isBlank() || v.contains("[Fail]")) {
                return "";
            }
            return v.trim();
        } catch (RuntimeException e) {
            return "";
        }
    }

    /** 从 "7.0.0"/"HAD-W24 7.0.0.130(...)" 提取主版本号；解析失败返回 -1。 */
    static int majorOf(String version) {
        if (version == null) {
            return -1;
        }
        Matcher m = MAJOR.matcher(version);
        if (m.find()) {
            try {
                return Integer.parseInt(m.group(1));
            } catch (NumberFormatException ignored) {
                return -1;
            }
        }
        return -1;
    }

    private static void sleepQuietly(long ms) {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
