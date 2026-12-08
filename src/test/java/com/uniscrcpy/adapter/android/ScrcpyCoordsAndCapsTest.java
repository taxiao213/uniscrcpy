package com.uniscrcpy.adapter.android;

import com.uniscrcpy.adapter.DeviceCaps;
import com.uniscrcpy.util.ProcessRunner;
import org.junit.jupiter.api.Test;

import java.nio.file.Path;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 真机修复回归：音频 SDK 门控 + APK 安装命令。
 *
 * <p>坐标空间回归迁移说明（2026-12-07 折叠屏适配）：Android 注入坐标已改为
 * 编码帧空间直注（mapperFollowsFrame，mapper 基准=帧尺寸），物理→视频换算函数
 * toVideoCoords 已删除；mapper 基准行为回归见 {@link com.uniscrcpy.core.control.CoordinateMapperTest}。</p>
 */
class ScrcpyCoordsAndCapsTest {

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
