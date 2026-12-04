package com.uniscrcpy.adapter.ios;

import com.uniscrcpy.adapter.DeviceAdapter;
import com.uniscrcpy.adapter.DeviceConnection;
import com.uniscrcpy.adapter.Platform;
import com.uniscrcpy.adapter.VideoConfig;

/**
 * iOS 平台适配器（Route B：AirPlay 只读接收端）。
 * open(serial)：serial = 发送端远端地址（由 IosDeviceEnumerator 下发）。
 *
 * @Author: taxiao
 * Github: https://github.com/taxiao213
 */
public final class IosDeviceAdapter implements DeviceAdapter {

    private final IosAirPlayManager manager;

    public IosDeviceAdapter(IosAirPlayManager manager) {
        this.manager = manager;
    }

    @Override
    public Platform platform() {
        return Platform.IOS;
    }

    @Override
    public DeviceConnection open(String serial, VideoConfig config) {
        return new IosConnection(manager, serial);
    }
}
