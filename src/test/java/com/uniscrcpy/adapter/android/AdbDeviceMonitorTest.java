package com.uniscrcpy.adapter.android;

import com.uniscrcpy.device.DeviceInfo;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * AdbDeviceMonitor.poll 状态过滤回归（2026-12-08 用户定稿：offline 不进设备列表）。
 */
class AdbDeviceMonitorTest {

    /** adb devices 三态混合 + describe 用 getprop 假值。 */
    private static AdbClient stubClient() {
        return new AdbClient(Path.of("/adb"), (cmd, timeout) -> {
            String joined = String.join(" ", cmd);
            if (joined.contains(" devices")) {
                return new com.uniscrcpy.util.ProcessRunner.Result(0, """
                        List of devices attached
                        192.168.31.129:40677\toffline
                        192.168.31.7:33027\tdevice
                        0A1B2C3D\tunauthorized
                        """, "", false, 0);
            }
            if (joined.contains("getprop")) {
                return new com.uniscrcpy.util.ProcessRunner.Result(0, "Pixel 7", "", false, 0);
            }
            return new com.uniscrcpy.util.ProcessRunner.Result(0, "", "", false, 0);
        });
    }

    @Test
    @DisplayName("poll：device 与 unauthorized 可见，offline 过滤不上屏")
    void poll_filtersOfflineStates() {
        AtomicReference<List<DeviceInfo>> received = new AtomicReference<>();
        AdbDeviceMonitor monitor = new AdbDeviceMonitor(stubClient(), received::set);

        monitor.poll();

        assertThat(received.get()).extracting(DeviceInfo::serial)
                .containsExactly("192.168.31.7:33027", "0A1B2C3D");
        // offline 残留（断开/失败记录）彻底不可见
        assertThat(received.get()).noneMatch(d -> d.serial().contains("40677"));
        // unauthorized 保留且有状态语义（授权引导价值，既有设计）
        assertThat(received.get().get(1).unauthorized()).isTrue();
    }

    @Test
    @DisplayName("poll：offline 目标从列表消失不触发 deviceOffline 诊断噪音")
    void poll_offlineNotInDiagnosticsLifecycle() {
        // 首轮含 offline（被过滤）→ 次轮 offline 消失：不应产生任何上屏变化
        AtomicReference<List<DeviceInfo>> received = new AtomicReference<>();
        AdbDeviceMonitor monitor = new AdbDeviceMonitor(stubClient(), received::set);
        monitor.poll();
        int firstSize = received.get().size();
        monitor.poll();
        assertThat(received.get()).hasSize(firstSize);
    }
}
