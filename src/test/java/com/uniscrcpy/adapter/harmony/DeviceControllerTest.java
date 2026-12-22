package com.uniscrcpy.adapter.harmony;

import com.uniscrcpy.adapter.harmony.HdcClient;
import com.uniscrcpy.adapter.harmony.StubJar;
import com.uniscrcpy.adapter.harmony.HosScrcpyBridge;
import com.uniscrcpy.adapter.VideoConfig;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * @Author: taxiao
 * WeChat：他晓
 * CSDN:http://blog.csdn.net/yin13753884368/article
 * Github:https://github.com/taxiao213
 */

class DeviceControllerTest {

    @TempDir
    static Path dir;
    private static HosScrcpyBridge bridge;

    /** 记录 shell 命令的假 HdcClient。 */
    private static final class FakeHdc extends HdcClient {
        final List<String> commands = new ArrayList<>();

        FakeHdc() {
            super(Path.of("/nonexistent-hdc"));
        }

        @Override
        public String shell(String sn, String command, long timeoutSec) {
            commands.add(command);
            return "ok";
        }
    }

    @BeforeAll
    static void openBridge() throws Exception {
        bridge = HosScrcpyBridge.open(StubJar.create(dir), "SN99", "/opt/hdc", VideoConfig.defaults());
    }

    @BeforeEach
    void clearLog() {
        StubJar.clearLog();
    }

    @Test
    @DisplayName("touch/mouse/wheel/rotation calls reach the device stub")
    void controlMethods_reachStub() {
        FakeHdc hdc = new FakeHdc();
        DeviceController ctl = new DeviceController(bridge, hdc, "SN99");

        ctl.touchDown(10, 20);
        ctl.touchMove(11, 21);
        ctl.touchUp(12, 22);
        ctl.mouseDown(DeviceController.MOUSE_RIGHT, 1, 2);
        ctl.mouseMove(DeviceController.MOUSE_RIGHT, 2, 3);
        ctl.mouseUp(DeviceController.MOUSE_RIGHT, 3, 4);
        // 滚轮走内核拖动命令（不再使用阻塞且带惯性的 uitest drag）
        ctl.mouseWheelUp(1, 1);
        ctl.mouseWheel(1, 1, 3);
        ctl.setRotationHorizontal();
        ctl.setRotationVertical();
        ctl.drainWheelForTest();
        ctl.mouseWheelStop(1, 1);

        String log = StubJar.log();
        assertThat(log)
                .contains("touchDown:10,20")
                .contains("touchMove:11,21")
                .contains("touchUp:12,22")
                .contains("mouseDown:mouseRight:1,2")
                .contains("mouseMove:mouseRight")
                .contains("mouseUp:mouseRight")
                .contains("shell:uinput -T -m ")
                .doesNotContain("uitest uiInput drag")
                .contains("rotH").contains("rotV");
    }

    @Test
    @DisplayName("滚轮 = 内核拖动：向下滚手指上滑，位移 = 格数 × 每格像素，停住再抬起")
    void wheel_kernelDrag_directionAndDistance() {
        FakeHdc hdc = new FakeHdc();
        DeviceController ctl = new DeviceController(bridge, hdc, "SN99", new int[]{1272, 2860});
        ctl.pinWheelScaleForTest(1.0);

        ctl.mouseWheel(600, 1400, 3);
        ctl.drainWheelForTest();
        // 每格 = 64vp × (1272px / 412vp) ≈ 198px；3 格 594px，以光标 1400 为中点，手指上滑
        assertThat(StubJar.log())
                .contains("shell:uinput -T -m 600 1697 600 1103 -k 120 120");

        StubJar.clearLog();
        ctl.mouseWheel(600, 1400, -1);
        ctl.drainWheelForTest();
        // 向上滚：手指下滑 198px
        assertThat(StubJar.log())
                .contains("shell:uinput -T -m 600 1301 600 1499 -k 120 120");
        assertThat(hdc.commands).isEmpty();
    }

    @Test
    @DisplayName("滚轮手势：路径平移进屏幕边界；单段上限随屏幕可用高度放大，超限格数下一段承接")
    void wheel_kernelDrag_clampAndResidue() {
        FakeHdc hdc = new FakeHdc();
        DeviceController ctl = new DeviceController(bridge, hdc, "SN99", new int[]{1272, 2860});
        ctl.pinWheelScaleForTest(1.0);

        // 光标贴近顶缘：单格 198px 以 y=60 为中点会越界，整体下移到距边 340px（避开系统手势区）
        ctl.mouseWheel(5, 60, 1);
        ctl.drainWheelForTest();
        assertThat(StubJar.log())
                .contains("shell:uinput -T -m 340 538 340 340 -k 120 120");

        // 5 格（990px）一段合成一条手势，不再按 3 格截断
        StubJar.clearLog();
        ctl.mouseWheel(600, 1400, 5);
        ctl.drainWheelForTest();
        assertThat(StubJar.log())
                .contains("shell:uinput -T -m 600 1895 600 905 -k 120 120");

        // 15 格：单段上限 11 格（2178px ≤ 安全区 2179px；路径触底后整体上移到 340 安全线），余 4 格下一段承接
        StubJar.clearLog();
        ctl.mouseWheel(600, 1400, 15);
        ctl.drainWheelForTest();
        assertThat(StubJar.log())
                .contains("shell:uinput -T -m 600 2518 600 340 -k 120 120")
                .contains("shell:uinput -T -m 600 1796 600 1004 -k 120 120");
    }

    @Test
    @DisplayName("滚轮速度跟随：快滚步长放大（pin 2.0 → 每格 396px，单格位移随输入速率放大）")
    void wheel_speedScaling_pinnedScale() {
        FakeHdc hdc = new FakeHdc();
        DeviceController ctl = new DeviceController(bridge, hdc, "SN99", new int[]{1272, 2860});
        ctl.pinWheelScaleForTest(2.0);

        ctl.mouseWheel(600, 1400, 1);
        ctl.drainWheelForTest();
        // 每格 = 198 × 2.0 = 396px；以 1400 为中点，手指上滑 198→1598/1202
        assertThat(StubJar.log())
                .contains("shell:uinput -T -m 600 1598 600 1202 -k 120 120");
        assertThat(hdc.commands).isEmpty();
    }

    /** 按真实事件流回放：累加每个事件折算出的格数（即 InputForwarder 会下发的格数）。 */
    private static int feed(DeviceController ctl, int events, int dir, long[] now, long gapMs) {
        int ticks = 0;
        for (int i = 0; i < events; i++) {
            now[0] += gapMs;
            ticks += ctl.wheelEventTicks(dir);
        }
        return ticks;
    }

    @Test
    @DisplayName("滚轮节归一化：macOS 一格滚轮 = 6–8 个事件，按「节」计格后慢滚不再占满手势管线；快滚按每节事件数折算")
    void wheel_notchNormalization_macWheelBursts() {
        FakeHdc hdc = new FakeHdc();
        DeviceController ctl = new DeviceController(bridge, hdc, "SN99", new int[]{1272, 2860});
        ctl.pinWheelScaleForTest(1.0);
        long[] now = {1_000_000};
        ctl.wheelClock = () -> now[0];

        // 慢滚：5 格滚轮，每格 7 个事件（间隔 20ms），格间 400ms
        // 首节 K 未知 → 7 格（与旧行为一致）；随后 K 校准为 7 → 每节 1 格（共 11 格，旧逻辑 35 格）
        int slow = 0;
        for (int n = 0; n < 5; n++) {
            slow += feed(ctl, 7, 1, now, 20);
            now[0] += 400;
        }
        assertThat(slow).isEqualTo(11);

        // 快滚：事件首尾相接（间隔 8ms）100 个 ≈ 14 节 → 14 格（旧逻辑 100 格 → 队列封顶丢弃）
        assertThat(feed(ctl, 100, 1, now, 8)).isEqualTo(14);

        // 反向：第一个事件立即出 1 格；其后同节 6 个事件不再重复计格
        now[0] += 30;
        assertThat(ctl.wheelEventTicks(-1.0)).isEqualTo(1);
        assertThat(feed(ctl, 6, -1, now, 20)).isZero();
        // 该格经 mouseWheel 正常下发为一次反向手势
        ctl.mouseWheel(600, 1400, -1);
        ctl.drainWheelForTest();
        assertThat(StubJar.log()).contains("uinput -T -m 600 1301 600 1499 -k 120 120");

        // 单事件/格的鼠标（每节 1 个事件）：K 回落到 1，恢复每事件 1 格
        int single = 0;
        for (int n = 0; n < 12; n++) {
            now[0] += 400;
            single += feed(ctl, 1, -1, now, 20);
        }
        assertThat(single).isBetween(11, 12);
        assertThat(ctl.wheelEventTicks(-1.0)).isEqualTo(1);
    }

    @Test
    @DisplayName("滚轮吞吐同步约束：高速输入时步长自动回落，单段可承接的格数 ≥ 速率 × 单段耗时")
    void wheel_syncConstraint_backsOffStepAtHighRate() {
        FakeHdc hdc = new FakeHdc();
        DeviceController ctl = new DeviceController(bridge, hdc, "SN99", new int[]{1272, 2860});
        // 单段实际耗时 450ms、输入 20 格/s → need = 10 → syncCap = 2179 / (198×10) ≈ 1.1
        ctl.lastGestureMs = 450;
        long[] now = {10_000};
        ctl.setWheelClockForTest(() -> now[0]);
        for (int i = 0; i < 12; i++) {
            ctl.mouseWheel(600, 1400, 1);
            now[0] += 50;
        }
        // 20 格/s：速率缩放本应到上限 2.5，但受同步约束压到 ≈1.1 → 步长 198×1.1 ≈ 218px
        assertThat(ctl.wheelStepPxForTest()).isBetween(198, 240);
        assertThat(ctl.maxWheelTicksForTest()).isGreaterThanOrEqualTo(9);

        // 慢滚 2.5 格/s：不受约束影响，缩放 ≈1.25 → 步长 248px
        for (int i = 0; i < 6; i++) {
            ctl.mouseWheel(600, 1400, 1);
            now[0] += 400;
        }
        assertThat(ctl.wheelStepPxForTest()).isGreaterThan(240);
    }

    @Test
    @DisplayName("旧系统不认 -k 停留参数：退回桥接触摸三步（同样停住再抬起）")
    void wheel_fallbackToBridgeTouch_whenKeepUnsupported() {
        // 桩的 shell 返回「不支持」，模拟旧系统 uinput 不认 -k 参数
        System.setProperty("stub.shellOut", "invalid keep times");
        try {
            FakeHdc hdc = new FakeHdc();
            DeviceController ctl = new DeviceController(bridge, hdc, "SN99", new int[]{1272, 2860});
            ctl.pinWheelScaleForTest(1.0);
            ctl.mouseWheel(600, 1400, 1);
            ctl.drainWheelForTest();
            String log = StubJar.log();
            int down = log.indexOf("touchDown:600,1499");
            int move = log.indexOf("touchMove:600,1301");
            int up = log.indexOf("touchUp:600,1301");
            assertThat(log).contains("shell:uinput -T -m 600 1499 600 1301 -k 120 120");
            // 按下 → 移动 → 抬起，顺序正确，且没有再发第二条 shell 命令
            assertThat(down).isNotNegative();
            assertThat(move).isGreaterThan(down);
            assertThat(up).isGreaterThan(move);
            assertThat(hdc.commands).isEmpty();
        } finally {
            System.clearProperty("stub.shellOut");
        }
    }

    @Test
    @DisplayName("keys go through the bridge shell channel with verified keycodes")
    void keys_useUinputKeycodes() {
        FakeHdc hdc = new FakeHdc();
        DeviceController ctl = new DeviceController(bridge, hdc, "SN99");

        ctl.keyHome();
        ctl.keyBack();
        ctl.keyRecentTasks();
        ctl.keyPower();
        ctl.keyVolumeUp();
        ctl.keyVolumeDown();

        // 桥内 executeShellCommand 优先（stub 记录 shell:<cmd>），不再起本地 hdc 子进程
        assertThat(StubJar.log())
                .contains("shell:uinput -K -d 1 -u 1")
                .contains("shell:uinput -K -d 2 -u 2")
                .contains("shell:uinput -K -d 2720 -u 2720")
                .contains("shell:uinput -K -d 18 -u 18")
                .contains("shell:uinput -K -d 16 -u 16")
                .contains("shell:uinput -K -d 17 -u 17");
        assertThat(hdc.commands).isEmpty();
    }

    @Test
    @DisplayName("typeKeyChar: mapped ASCII goes uinput fast path, CJK returns false")
    void typeKeyChar_fastPathAndFallback() {
        FakeHdc hdc = new FakeHdc();
        DeviceController ctl = new DeviceController(bridge, hdc, "SN99");

        assertThat(ctl.typeKeyChar('a')).isTrue();
        assertThat(ctl.typeKeyChar('5')).isTrue();
        assertThat(StubJar.log())
                .contains("shell:uinput -K -d " + KeyCharMap.keyCode('a')
                        + " -u " + KeyCharMap.keyCode('a'))
                .contains("shell:uinput -K -d " + KeyCharMap.keyCode('5')
                        + " -u " + KeyCharMap.keyCode('5'));

        // 无映射字符：返回 false 且不发任何命令（调用方回退 inputText）
        StubJar.clearLog();
        assertThat(ctl.typeKeyChar('中')).isFalse();
        assertThat(StubJar.log()).doesNotContain("shell:uinput");
    }
}
