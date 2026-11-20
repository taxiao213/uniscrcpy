package com.hnscrcpy.adapter.harmony;

import com.hnscrcpy.adapter.DeviceAdapter;
import com.hnscrcpy.adapter.DeviceConnection;
import com.hnscrcpy.adapter.Platform;
import com.hnscrcpy.adapter.VideoConfig;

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
