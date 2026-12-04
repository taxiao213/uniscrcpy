package com.uniscrcpy.adapter.android;

import com.uniscrcpy.adapter.DeviceAdapter;
import com.uniscrcpy.adapter.DeviceConnection;
import com.uniscrcpy.adapter.Platform;
import com.uniscrcpy.adapter.VideoConfig;

/**
 * Android 平台适配器（scrcpy-server v3.3.4）。
 *
 * @Author: taxiao
 * Github: https://github.com/taxiao213
 */
public final class AndroidDeviceAdapter implements DeviceAdapter {

    @Override
    public Platform platform() {
        return Platform.ANDROID;
    }

    @Override
    public DeviceConnection open(String serial, VideoConfig config) {
        return new ScrcpyConnection(serial, config);
    }
}
