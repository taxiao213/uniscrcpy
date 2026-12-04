package com.uniscrcpy.adapter;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 未投屏设备批量直连命令构造回归（2026-11-25 nova 真机实测的命令形态）：
 * 鸿蒙 uitest keyEvent（Back/Home）/uinput 音量键/snapshot_display；Android input keyevent/screencap。
 *
 * @Author: taxiao
 * WeChat：他晓
 * Github: https://github.com/taxiao213
 */
class BatchDirectOpsTest {

    private static final String HDC = "/tools/hdc";
    private static final String ADB = "/tools/adb";

    @Test
    @DisplayName("鸿蒙按键：uitest uiInput keyEvent 形态")
    void hdcKeyCommand() {
        assertThat(BatchDirectOps.hdcKeyCommand(HDC, "5KRUT25421010222", "Back"))
                .containsExactly(HDC, "-t", "5KRUT25421010222",
                        "shell", "uitest", "uiInput", "keyEvent", "Back");
        assertThat(BatchDirectOps.hdcKeyCommand(HDC, "SN", "Home"))
                .contains("keyEvent", "Home");
    }

    @Test
    @DisplayName("鸿蒙音量/最近任务：OHOS 键码 16/17/2720（uinput，M0+今日真机实测）")
    void hdcUinputCommand() {
        assertThat(BatchDirectOps.hdcUinputCommand(HDC, "SN", 16))
                .containsExactly(HDC, "-t", "SN", "shell", "uinput",
                        "-K", "-d", "16", "-u", "16");
        assertThat(BatchDirectOps.hdcUinputCommand(HDC, "SN", 17)).contains("-d", "17");
        assertThat(BatchDirectOps.hdcUinputCommand(HDC, "SN", 2720)).contains("-d", "2720");
    }

    @Test
    @DisplayName("熄屏直连：Android keyevent 26（电源键切换）/ 鸿蒙 uitest keyEvent Power")
    void screenOffCommands() {
        // Android 熄屏走电源键 26（未投屏无 SET_DISPLAY_POWER 通道，26 为亮/熄切换）
        assertThat(BatchDirectOps.adbKeyCommand(ADB, "SN1", 26))
                .containsExactly(ADB, "-s", "SN1", "shell", "input", "keyevent", "26");
        // 鸿蒙熄屏走 uitest keyEvent Power（2026-11-24 70X 实测该键名有效）
        assertThat(BatchDirectOps.hdcKeyCommand(HDC, "SN", "Power")).contains("keyEvent", "Power");
    }

    @Test
    @DisplayName("未投屏支持矩阵：熄屏双平台可用；旋转仅投屏会话")
    void supportsIdleMatrix() {
        assertThat(BatchDirectOps.supportsIdle(com.uniscrcpy.adapter.Platform.ANDROID,
                BatchDirectOps.Action.SCREEN_OFF)).isTrue();
        assertThat(BatchDirectOps.supportsIdle(com.uniscrcpy.adapter.Platform.HARMONY,
                BatchDirectOps.Action.SCREEN_OFF)).isTrue();
        assertThat(BatchDirectOps.supportsIdle(com.uniscrcpy.adapter.Platform.ANDROID,
                BatchDirectOps.Action.ROTATE_HORIZONTAL)).isFalse();
        assertThat(BatchDirectOps.supportsIdle(com.uniscrcpy.adapter.Platform.HARMONY,
                BatchDirectOps.Action.ROTATE_VERTICAL)).isFalse();
    }

    @Test
    @DisplayName("未投屏旋转：明确拒绝并提示需投屏会话")
    void rotateIdleRejected() {
        BatchDirectOps.DirectResult r = BatchDirectOps.execute(
                com.uniscrcpy.adapter.Platform.ANDROID, "SN1",
                BatchDirectOps.Action.ROTATE_HORIZONTAL);
        assertThat(r.ok()).isFalse();
        assertThat(r.message()).contains("投屏");
        BatchDirectOps.DirectResult rh = BatchDirectOps.execute(
                com.uniscrcpy.adapter.Platform.HARMONY, "SN",
                BatchDirectOps.Action.ROTATE_VERTICAL);
        assertThat(rh.ok()).isFalse();
    }

    @Test
    @DisplayName("Android 按键：input keyevent 形态（4=Back 3=Home 187=Recents 24/25=音量）")
    void adbKeyCommand() {
        assertThat(BatchDirectOps.adbKeyCommand(ADB, "SN1", 4))
                .containsExactly(ADB, "-s", "SN1", "shell", "input", "keyevent", "4");
        assertThat(BatchDirectOps.adbKeyCommand(ADB, "SN1", 187)).contains("187");
        assertThat(BatchDirectOps.adbKeyCommand(ADB, "SN1", 24)).contains("24");
        assertThat(BatchDirectOps.adbKeyCommand(ADB, "SN1", 25)).contains("25");
    }

    @Test
    @DisplayName("截图链路：Android screencap→pull；鸿蒙 snapshot_display→file recv")
    void screenshotCommands() {
        assertThat(BatchDirectOps.adbScreencapCommand(ADB, "SN1", "/sdcard/shot.png"))
                .containsExactly(ADB, "-s", "SN1", "shell", "screencap", "-p", "/sdcard/shot.png");
        assertThat(BatchDirectOps.adbPullCommand(ADB, "SN1", "/sdcard/shot.png", "/tmp/a.png"))
                .containsSequence("pull", "/sdcard/shot.png", "/tmp/a.png");
        assertThat(BatchDirectOps.hdcSnapshotCommand(HDC, "SN", "/data/local/tmp/shot.jpeg"))
                .containsSequence("snapshot_display", "-f", "/data/local/tmp/shot.jpeg");
        assertThat(BatchDirectOps.hdcRecvCommand(HDC, "SN", "/data/local/tmp/shot.jpeg", "/tmp/a.jpeg"))
                .containsSequence("file", "recv", "/data/local/tmp/shot.jpeg", "/tmp/a.jpeg");
    }

    @Test
    @DisplayName("未投屏支持矩阵：双平台全动作可用，唯旋转例外（绑定投屏窗口）")
    void supportsIdle_allActions() {
        for (BatchDirectOps.Action a : BatchDirectOps.Action.values()) {
            boolean expected = a == BatchDirectOps.Action.ROTATE_HORIZONTAL
                    || a == BatchDirectOps.Action.ROTATE_VERTICAL;
            // 旋转 = force-landscape 窗口语义，未投屏无注入通道（2026-11-25 批量扩面决策）
            assertThat(BatchDirectOps.supportsIdle(Platform.ANDROID, a))
                    .as("ANDROID " + a).isNotEqualTo(expected);
            assertThat(BatchDirectOps.supportsIdle(Platform.HARMONY, a))
                    .as("HARMONY " + a).isNotEqualTo(expected);
        }
    }

    @Test
    @DisplayName("iOS 未投屏：daemon press_button 覆盖的动作可用；BACK/RECENTS/旋转 置灰")
    void supportsIdle_ios() {
        assertThat(BatchDirectOps.supportsIdle(Platform.IOS, BatchDirectOps.Action.HOME)).isTrue();
        assertThat(BatchDirectOps.supportsIdle(Platform.IOS, BatchDirectOps.Action.VOLUME_UP)).isTrue();
        assertThat(BatchDirectOps.supportsIdle(Platform.IOS, BatchDirectOps.Action.VOLUME_DOWN)).isTrue();
        assertThat(BatchDirectOps.supportsIdle(Platform.IOS, BatchDirectOps.Action.SCREEN_OFF)).isTrue();
        assertThat(BatchDirectOps.supportsIdle(Platform.IOS, BatchDirectOps.Action.SCREENSHOT)).isTrue();
        // iPhone 无系统返回/最近任务键（手势仅投屏窗内）；旋转绑定窗口语义
        assertThat(BatchDirectOps.supportsIdle(Platform.IOS, BatchDirectOps.Action.BACK)).isFalse();
        assertThat(BatchDirectOps.supportsIdle(Platform.IOS, BatchDirectOps.Action.RECENTS)).isFalse();
        assertThat(BatchDirectOps.supportsIdle(Platform.IOS, BatchDirectOps.Action.ROTATE_HORIZONTAL)).isFalse();
    }

    @Test
    @DisplayName("iOS 动作→press_button 映射锁定 daemon 枚举（home/volume_up/volume_down/lock）")
    void iosButton_mapping() {
        assertThat(BatchDirectOps.iosButton(BatchDirectOps.Action.HOME)).isEqualTo("home");
        assertThat(BatchDirectOps.iosButton(BatchDirectOps.Action.VOLUME_UP)).isEqualTo("volume_up");
        assertThat(BatchDirectOps.iosButton(BatchDirectOps.Action.VOLUME_DOWN)).isEqualTo("volume_down");
        // 熄屏 = lock（按一下锁屏键语义，2026-12-01 定稿与投屏窗 keyPower 同源）
        assertThat(BatchDirectOps.iosButton(BatchDirectOps.Action.SCREEN_OFF)).isEqualTo("lock");
        assertThat(BatchDirectOps.iosButton(BatchDirectOps.Action.BACK)).isNull();
        assertThat(BatchDirectOps.iosButton(BatchDirectOps.Action.RECENTS)).isNull();
    }

    @Test
    @DisplayName("daemon 应答字段提取：成功 text / 失败 message / 转义还原")
    void extractField_daemonResponses() {
        assertThat(BatchDirectOps.extractField(
                "{\"kind\":\"text\",\"text\":\"已按 volume_up\",\"outcome\":{}}", "text"))
                .isEqualTo("已按 volume_up");
        assertThat(BatchDirectOps.extractField(
                "{\"kind\":\"error\",\"message\":\"手机已锁屏，且没有配置锁屏密码\"}", "message"))
                .isEqualTo("手机已锁屏，且没有配置锁屏密码");
        assertThat(BatchDirectOps.extractField("{\"a\":1}", "message")).isEmpty();
        assertThat(BatchDirectOps.extractField(
                "{\"kind\":\"text\",\"text\":\"line1\\nline2\"}", "text")).isEqualTo("line1\nline2");
    }
}
