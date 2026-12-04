package com.uniscrcpy.adapter;

import com.uniscrcpy.device.DeviceInfo;

import java.util.List;

/**
 * 设备发现 SPI：轮询/事件式设备列表 + 无线连接管理。
 * 每平台一个实现（Android=adb devices/connect，HarmonyOS=hdc list targets/tconn）。
 *
 * @Author: taxiao
 * Github: https://github.com/taxiao213
 */
public interface DeviceEnumerator {

    /** 启动轮询。 */
    void start();

    /** 停止轮询并释放资源。 */
    void stop();

    /** 立即触发一轮刷新（无线连接/断开后马上刷新列表）。 */
    void refreshNow();

    /** 连接无线设备（addr = IP:端口）。成功返回 null，失败返回错误信息。 */
    String connectWireless(String addr);

    /** 断开无线设备。成功返回 null，失败返回错误信息。 */
    String disconnectWireless(String addr);

    /** 设备列表变化回调。 */
    interface Listener {
        void onDevicesChanged(List<DeviceInfo> devices);
    }
}
