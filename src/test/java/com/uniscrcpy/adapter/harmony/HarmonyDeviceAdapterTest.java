package com.uniscrcpy.adapter.harmony;

import com.uniscrcpy.util.ProcessRunner;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.nio.file.Path;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 鸿蒙 PC（2in1 / 7.0+）路由判定单测。
 *
 * @Author: taxiao
 * Github: https://github.com/taxiao213
 */
class HarmonyDeviceAdapterTest {

    /** 按参数名返回设备属性。 */
    private static final class FakeParams implements HdcClient.CommandRunner {
        private final String devicetype;
        private final String distVersion;
        private final String softwareVersion;

        FakeParams(String devicetype, String distVersion, String softwareVersion) {
            this.devicetype = devicetype;
            this.distVersion = distVersion;
            this.softwareVersion = softwareVersion;
        }

        @Override
        public ProcessRunner.Result run(List<String> command, long timeoutSec) {
            String joined = String.join(" ", command);
            if (joined.contains("const.product.devicetype")) {
                return new ProcessRunner.Result(0, devicetype + "\n", "", false, 1);
            }
            if (joined.contains("const.product.os.dist.version")) {
                return new ProcessRunner.Result(0, distVersion + "\n", "", false, 1);
            }
            if (joined.contains("const.product.software.version")) {
                return new ProcessRunner.Result(0, softwareVersion + "\n", "", false, 1);
            }
            return new ProcessRunner.Result(0, "\n", "", false, 1);
        }
    }

    private static HdcClient hdc(String type, String dist, String sw) {
        return new HdcClient(Path.of("/opt/hdc"), new FakeParams(type, dist, sw));
    }

    @Test
    @DisplayName("2in1 + 7.0 → 截图降级通道")
    void pc7_usesScreenshot() {
        assertThat(HarmonyDeviceAdapter.useScreenshotMode(
                hdc("2in1", "7.0.0", "HAD-W24 7.0.0.130"), "SN")).isTrue();
    }

    @Test
    @DisplayName("2in1 + 6.x → 仍走 hosScrcpy")
    void pc6_usesHosScrcpy() {
        assertThat(HarmonyDeviceAdapter.useScreenshotMode(
                hdc("2in1", "6.0.0", "6.0.0.120"), "SN")).isFalse();
    }

    @Test
    @DisplayName("手机 7.0 → 不走 PC 通道")
    void phone7_notPc() {
        assertThat(HarmonyDeviceAdapter.useScreenshotMode(
                hdc("phone", "7.0.0", "7.0.0.1"), "SN")).isFalse();
    }

    @Test
    @DisplayName("版本号解析")
    void majorOf() {
        assertThat(HarmonyDeviceAdapter.majorOf("7.0.0")).isEqualTo(7);
        assertThat(HarmonyDeviceAdapter.majorOf("HAD-W24 7.0.0.130(SP10C00)")).isEqualTo(7);
        assertThat(HarmonyDeviceAdapter.majorOf("6.1.0.117")).isEqualTo(6);
        assertThat(HarmonyDeviceAdapter.majorOf("")).isEqualTo(-1);
        assertThat(HarmonyDeviceAdapter.majorOf(null)).isEqualTo(-1);
    }
}
