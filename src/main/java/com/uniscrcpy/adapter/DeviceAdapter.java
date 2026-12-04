package com.uniscrcpy.adapter;

/**
 * 平台适配器入口 SPI。每个平台一个实现，AdapterRegistry（M2 引入）按设备
 * 平台路由到对应适配器；M1 由 App 直接装配 HarmonyDeviceAdapter。
 *
 * @Author: taxiao
 * Github: https://github.com/taxiao213
 */
public interface DeviceAdapter {

    Platform platform();

    /**
     * 打开一次会话连接（含设备端握手）。实现可能抛 {@link AdapterException}
     * （如 hosScrcpy jar 未找到、设备握手失败），由调用方转为用户可见提示。
     */
    DeviceConnection open(String serial, VideoConfig config);
}
