package com.uniscrcpy.adapter.android;

import com.uniscrcpy.util.ProcessRunner;
import org.junit.jupiter.api.Test;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * adb reverse/forward 命令顺序 golden 测试。
 * 官方 scrcpy adb.c：reverse 的参数序 = localabstract（设备侧）在前、tcp（宿主侧）在后；
 * forward 相反。发反会导致宿主 ServerSocket 永远收不到连接（投屏黑屏超时）。
 */
class AdbClientCommandOrderTest {

    static class CapturingRunner implements AdbClient.CommandRunner {
        final List<List<String>> commands = new ArrayList<>();
        int failReverseTimes = 0;

        @Override
        public ProcessRunner.Result run(List<String> command, long timeoutSec) {
            commands.add(List.copyOf(command));
            boolean isReverse = command.contains("reverse");
            boolean fail = isReverse && failReverseTimes-- > 0;
            return new ProcessRunner.Result(fail ? 1 : 0, "ok", "", false, 0);
        }
    }

    @Test
    void reverseCommandDeviceSideFirst() {
        List<String> cmd = AdbClient.reverseCommand("/adb", "SN1", "scrcpy_0a1b2c3d", 27183);
        assertThat(cmd).containsExactly("/adb", "-s", "SN1", "reverse",
                "localabstract:scrcpy_0a1b2c3d", "tcp:27183");
    }

    @Test
    void forwardCommandHostSideFirst() {
        List<String> cmd = AdbClient.forwardCommand("/adb", "SN1", "scrcpy_0a1b2c3d", 27183);
        assertThat(cmd).containsExactly("/adb", "-s", "SN1", "forward",
                "tcp:27183", "localabstract:scrcpy_0a1b2c3d");
    }

    @Test
    void runtimeReverseUsesFixedOrder() {
        CapturingRunner runner = new CapturingRunner();
        AdbClient client = new AdbClient(Path.of("/adb"), runner);
        assertThat(client.reverse("SN1", 27183, "scrcpy_abc")).isTrue();
        assertThat(runner.commands).hasSize(1);
        List<String> cmd = runner.commands.get(0);
        assertThat(cmd.indexOf("localabstract:scrcpy_abc"))
                .as("localabstract 必须在 tcp 之前（设备侧在前）")
                .isLessThan(cmd.indexOf("tcp:27183"));
    }

    @Test
    void runtimeForwardUsesHostFirstOrder() {
        CapturingRunner runner = new CapturingRunner();
        AdbClient client = new AdbClient(Path.of("/adb"), runner);
        assertThat(client.forward("SN1", 27183, "scrcpy_abc")).isTrue();
        List<String> cmd = runner.commands.get(0);
        assertThat(cmd.indexOf("tcp:27183"))
                .as("forward 的 tcp（宿主侧）必须在 localabstract 之前")
                .isLessThan(cmd.indexOf("localabstract:scrcpy_abc"));
    }
}
