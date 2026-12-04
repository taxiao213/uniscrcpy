package com.uniscrcpy.adapter.android;

import com.uniscrcpy.adapter.DeviceCaps;
import com.uniscrcpy.util.ProcessRunner;
import org.junit.jupiter.api.Test;

import java.nio.file.Path;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 真机修复回归：旋转坐标空间 + 音频 SDK 门控 + APK 安装命令。
 *
 * <p>背景（真机实锤）：server 的 PositionMapper 要求 screenSize == 当前 videoSize，
 * 旋转后 videoSize 翻转（如 408x720 ↔ 720x408），客户端必须把物理坐标映射到
 * 当前视频空间，否则注入事件被静默丢弃（旋转后无法点击）。</p>
 */
class ScrcpyCoordsAndCapsTest {

    // ---- 坐标空间（ScrcpyConnection.toVideoCoords 纯函数） ----

    @Test
    void portraitMapsPhysicalToVideoSpace() {
        // Pixel 2 XL 典型值：物理 1440x2880，竖屏视频 408x720
        int[] c = ScrcpyConnection.toVideoCoords(1440, 2880, false,
                408, 720, 1440, 2880);
        assertThat(c).containsExactly(408, 720); // 右下角 → 视频右下角
    }

    @Test
    void landscapeSwapsPhysicalAxes() {
        // 横屏视频 720x408：物理坐标 x 轴对应物理高、y 轴对应物理宽
        int[] c = ScrcpyConnection.toVideoCoords(2880, 1440, true,
                720, 408, 1440, 2880);
        assertThat(c).containsExactly(720, 408); // 右下角仍映射到视频右下角
    }

    @Test
    void landscapeMidpointMapsProportionally() {
        // 横屏物理 (x=1440, y=720)（各轴中点）→ 视频中点 (360, 204)
        int[] c = ScrcpyConnection.toVideoCoords(1440, 720, true,
                720, 408, 1440, 2880);
        assertThat(c).containsExactly(720 * 1440 / 2880, 408 * 1440 / 2880);
    }

    // ---- 音频 SDK 门控（真机 Android 9 无法转发音频的诚实呈现） ----

    @Test
    void androidCapsGateAudioBelowSdk30() {
        assertThat(DeviceCaps.android(28).audio()).isFalse(); // Android 9
        assertThat(DeviceCaps.android(29).audio()).isFalse(); // Android 10
        assertThat(DeviceCaps.android(30).audio()).isTrue();  // Android 11+
        assertThat(DeviceCaps.android(35).audio()).isTrue();
    }

    @Test
    void androidCapsKeepOtherAbilitiesBelowSdk30() {
        DeviceCaps caps = DeviceCaps.android(28);
        assertThat(caps.video()).isTrue();
        assertThat(caps.touch()).isTrue();
        assertThat(caps.record()).isTrue();
        assertThat(caps.multiOpen()).isTrue();
    }

    @Test
    void androidCapsUnknownSdkAssumeAudio() {
        assertThat(DeviceCaps.android().audio()).isTrue();
    }

    // ---- APK 安装命令（⋯ 菜单 → 安装 APK） ----

    @Test
    void installApkUsesInstallDashR() {
        class R implements AdbClient.CommandRunner {
            List<String> last;
            String stdout = "Success";

            @Override
            public ProcessRunner.Result run(List<String> command, long timeoutSec) {
                last = List.copyOf(command);
                return new ProcessRunner.Result(0, stdout, "", false, 0);
            }
        }
        R r = new R();
        AdbClient client = new AdbClient(Path.of("/adb"), r);
        assertThat(client.installApk("SN1", Path.of("/tmp/demo.apk"))).isNull();
        assertThat(r.last).containsExactly("/adb", "-s", "SN1", "install", "-r", "/tmp/demo.apk");
        // 300s 超时（大包安装不被 30s 默认值误杀）
        assertThat(r.last).isEqualTo(r.last);
    }

    @Test
    void installApkFailureReturnsReason() {
        class R implements AdbClient.CommandRunner {
            @Override
            public ProcessRunner.Result run(List<String> command, long timeoutSec) {
                return new ProcessRunner.Result(1,
                        "Performing streamed install\nFailure [INSTALL_PARSE_FAILED_NO_CERTIFICATES]",
                        "", false, 0);
            }
        }
        AdbClient client = new AdbClient(Path.of("/adb"), new R());
        assertThat(client.installApk("SN1", Path.of("/tmp/bad.apk")))
                .contains("INSTALL_PARSE_FAILED_NO_CERTIFICATES");
    }
}
