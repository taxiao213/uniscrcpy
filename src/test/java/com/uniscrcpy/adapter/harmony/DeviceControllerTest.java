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
        // 【鸿蒙滚轮暂缓 2026-12-07】mouseWheel 为 no-op：任何滚轮调用都不得下发设备命令
        ctl.mouseWheelUp(1, 1);
        ctl.mouseWheel(1, 1, 3);
        ctl.mouseWheelStop(1, 1);
        ctl.setRotationHorizontal();
        ctl.setRotationVertical();
        ctl.drainWheelForTest();

        String log = StubJar.log();
        assertThat(log)
                .contains("touchDown:10,20")
                .contains("touchMove:11,21")
                .contains("touchUp:12,22")
                .contains("mouseDown:mouseRight:1,2")
                .contains("mouseMove:mouseRight")
                .contains("mouseUp:mouseRight")
                // 【鸿蒙滚轮暂缓】no-op：不得出现设备命令
                .doesNotContain("uitest uiInput drag")
                .contains("rotH").contains("rotV");
    }

    @Test
    @DisplayName("【鸿蒙滚轮暂缓 2026-12-07】合并实现保留但 no-op：不下发任何设备命令")
    void wheelTicks_mergedDrag() {
        FakeHdc hdc = new FakeHdc();
        DeviceController ctl = new DeviceController(bridge, hdc, "SN99");
        ctl.mouseWheel(100, 500, 3);
        ctl.drainWheelForTest();
        assertThat(StubJar.log())
                .doesNotContain("uitest uiInput drag");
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
