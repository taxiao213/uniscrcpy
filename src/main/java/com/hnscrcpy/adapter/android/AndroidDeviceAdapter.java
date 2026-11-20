package com.hnscrcpy.adapter.android;

import com.hnscrcpy.adapter.DeviceAdapter;
import com.hnscrcpy.adapter.DeviceConnection;
import com.hnscrcpy.adapter.Platform;
import com.hnscrcpy.adapter.VideoConfig;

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
