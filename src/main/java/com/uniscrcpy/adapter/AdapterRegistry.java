package com.uniscrcpy.adapter;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 平台适配器注册表：按设备平台路由 {@link DeviceConnection} 的创建。
 * M2 由 App 装配 Harmony + Android 两个适配器；M3 控制中心 UI 直接消费本类。
 *
 * @Author: taxiao
 * Github: https://github.com/taxiao213
 */
public final class AdapterRegistry {

    private static final Logger log = LoggerFactory.getLogger(AdapterRegistry.class);

    private final Map<Platform, DeviceAdapter> adapters = new LinkedHashMap<>();

    public AdapterRegistry register(DeviceAdapter adapter) {
        adapters.put(adapter.platform(), adapter);
        return this;
    }

    public DeviceAdapter adapterFor(Platform platform) {
        DeviceAdapter a = adapters.get(platform);
        if (a == null) {
            throw new AdapterException("平台未接入: " + platform);
        }
        return a;
    }

    public DeviceConnection open(Platform platform, String serial, VideoConfig config) {
        log.info("open connection: {} {}", platform, serial);
        return adapterFor(platform).open(serial, config);
    }

    /** 已注册平台（UI 平台分组用）。 */
    public Map<Platform, DeviceAdapter> registered() {
        return Map.copyOf(adapters);
    }
}
