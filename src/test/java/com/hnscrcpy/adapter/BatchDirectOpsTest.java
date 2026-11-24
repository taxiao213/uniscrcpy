package com.hnscrcpy.adapter;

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
    @DisplayName("鸿蒙音量：uinput -K -d/-u（115=VOL_UP 114=VOL_DOWN，真机实测）")
    void hdcUinputCommand() {
        assertThat(BatchDirectOps.hdcUinputCommand(HDC, "SN", 115))
                .containsExactly(HDC, "-t", "SN", "shell", "uinput",
                        "-K", "-d", "115", "-u", "115");
        assertThat(BatchDirectOps.hdcUinputCommand(HDC, "SN", 114)).contains("-d", "114");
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
    @DisplayName("鸿蒙未投屏「最近任务」明确不支持（而非静默失败）")
    void recentsIdleHarmony_unsupported() {
        BatchDirectOps.DirectResult r = BatchDirectOps.execute(Platform.HARMONY,
                "nonexistent-device", BatchDirectOps.Action.RECENTS);
        assertThat(r.ok()).isFalse();
        assertThat(r.message()).contains("不支持最近任务");
    }
}
