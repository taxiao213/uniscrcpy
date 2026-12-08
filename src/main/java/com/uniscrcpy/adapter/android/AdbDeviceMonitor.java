package com.uniscrcpy.adapter.android;

import com.uniscrcpy.adapter.DeviceEnumerator;
import com.uniscrcpy.device.DeviceInfo;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

/**
 * Android 设备轮询监视器（对标 adapter.harmony.DeviceMonitor）：
 * 每 2 秒 `adb devices` 刷新，仅变化时回调；设备详情缓存。
 *
 * @Author: taxiao
 * Github: https://github.com/taxiao213
 */
public final class AdbDeviceMonitor implements DeviceEnumerator {

    private static final Logger log = LoggerFactory.getLogger(AdbDeviceMonitor.class);
    private static final long POLL_INTERVAL_SEC = 2;

    private final AdbClient adb;
    private final Listener listener;
    private final Map<String, DeviceInfo> detailCache = new LinkedHashMap<>();
    private ScheduledExecutorService scheduler;
    private List<String> lastSerials = List.of();
    /** 上次各设备连接状态（unauthorized→device 串号不变，状态须单独比对否则永远早退）。 */
    private Map<String, String> lastStates = Map.of();

    public AdbDeviceMonitor(AdbClient adb, Listener listener) {
        this.adb = adb;
        this.listener = listener;
    }

    @Override
    public synchronized void start() {
        if (scheduler != null) {
            return;
        }
        scheduler = Executors.newSingleThreadScheduledExecutor(r -> {
            Thread t = new Thread(r, "android-device-monitor");
            t.setDaemon(true);
            return t;
        });
        scheduler.scheduleWithFixedDelay(this::pollSafely, 0, POLL_INTERVAL_SEC, TimeUnit.SECONDS);
    }

    @Override
    public synchronized void stop() {
        if (scheduler != null) {
            scheduler.shutdownNow();
            scheduler = null;
        }
    }

    @Override
    public synchronized void refreshNow() {
        if (scheduler != null) {
            scheduler.schedule(this::pollSafely, 0, TimeUnit.MILLISECONDS);
        }
    }

    @Override
    public String connectWireless(String addr) {
        AdbClient.ConnectResult r = adb.connect(addr);
        return r.ok() ? null : r.message();
    }

    @Override
    public String disconnectWireless(String addr) {
        AdbClient.ConnectResult r = adb.disconnect(addr);
        return r.ok() ? null : r.message();
    }

    private void pollSafely() {
        try {
            poll();
        } catch (Exception e) {
            log.warn("android device poll failed: {}", e.toString());
        }
    }

    void poll() {
        // 状态过滤（2026-12-08 用户定稿）：**offline 不进设备列表**——无线断开残留、
        // 半开连接、adb 抽风瞬间态都表现为 offline（`ip:port offline` 长期挂在
        // adb devices，实测 192.168.31.129:40677），是纯噪音；断开后其消失也依赖
        // 本过滤立即生效。device 正常显示、unauthorized 保留（授权动作有引导价值）。
        List<AdbClient.DeviceEntry> entries = adb.listTargetsDetailed().stream()
                .filter(e -> !"offline".equals(e.state()))
                .toList();
        List<String> serials = entries.stream().map(AdbClient.DeviceEntry::serial).toList();
        Map<String, String> states = new LinkedHashMap<>();
        for (AdbClient.DeviceEntry e : entries) {
            states.put(e.serial(), e.state());
        }
        if (serials.equals(lastSerials) && states.equals(lastStates)) {
            return;
        }
        for (String sn : lastSerials) {
            if (!serials.contains(sn)) {
                com.uniscrcpy.diag.DiagnosticRegistry.deviceOffline(sn);
            }
        }
        for (String sn : serials) {
            if (!lastSerials.contains(sn)) {
                com.uniscrcpy.diag.DiagnosticRegistry.deviceOnline(sn, sn);
            }
        }
        lastSerials = serials;
        lastStates = states;
        List<DeviceInfo> devices = entries.stream().map(e -> {
            // 缓存仅在"缓存已是 device 态且本轮仍 device 态"时复用；待授权/离线占位
            // 不可永久缓存（授权后要立刻重取型号——此前 computeIfAbsent 把占位缓存死）
            DeviceInfo cached = detailCache.get(e.serial());
            if (cached != null && "device".equals(cached.state()) && "device".equals(e.state())) {
                return cached;
            }
            DeviceInfo info;
            if ("device".equals(e.state())) {
                info = adb.describe(e.serial());
            } else {
                // 未授权/离线：不产生 getprop 流量，给出可读状态
                String model = "unauthorized".equals(e.state())
                        ? "（待授权：请在手机上允许 USB 调试）" : "（离线）";
                info = new DeviceInfo(e.serial(), model, "", com.uniscrcpy.adapter.Platform.ANDROID,
                        e.state(), 0);
            }
            detailCache.put(e.serial(), info);
            return info;
        }).toList();
        if (listener != null) {
            listener.onDevicesChanged(devices);
        }
    }
}
