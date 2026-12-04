package com.uniscrcpy.adapter.harmony;

import com.uniscrcpy.adapter.DeviceAdapter;
import com.uniscrcpy.adapter.DeviceConnection;
import com.uniscrcpy.adapter.Platform;
import com.uniscrcpy.adapter.VideoConfig;

/**
 * HarmonyOS 平台适配器。M1 由 App 直接装配；M2 AdapterRegistry 就位后
 * 按设备平台路由。
 *
 * @Author: taxiao
 * WeChat：他晓
 * Github: https://github.com/taxiao213
 */
public final class HarmonyDeviceAdapter implements DeviceAdapter {

    @Override
    public Platform platform() {
        return Platform.HARMONY;
    }

    @Override
    public DeviceConnection open(String serial, VideoConfig config) {
        return new HarmonyConnection(serial, config);
    }
}
