package com.uniscrcpy.adapter.android;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/** adb 输出解析（devices / wm size / connect），不动子进程。 */
class AdbClientParseTest {

    @Test
    void parseDevicesSkipsHeaderAndOffline() {
        String out = """
                List of devices attached
                ABC123\tdevice
                DEF456\toffline
                GHI789\tunauthorized
                * daemon started successfully
                """;
        assertThat(AdbClient.parseDevicesStates(out))
                .extracting(AdbClient.DeviceEntry::serial, AdbClient.DeviceEntry::state)
                .containsExactly(
                        org.assertj.core.groups.Tuple.tuple("ABC123", "device"),
                        org.assertj.core.groups.Tuple.tuple("DEF456", "offline"),
                        org.assertj.core.groups.Tuple.tuple("GHI789", "unauthorized"));
    }

    @Test
    void parseDevicesEmpty() {
        assertThat(AdbClient.parseDevicesStates("List of devices attached\n")).isEmpty();
    }

    @Test
    void parseWmSizePhysical() {
        assertThat(AdbClient.parseWmSize("Physical size: 1080x2400"))
                .contains(new int[]{1080, 2400});
    }

    @Test
    void parseWmSizeOverrideWins() {
        assertThat(AdbClient.parseWmSize("Physical size: 1080x2400\nOverride size: 720x1600"))
                .contains(new int[]{720, 1600});
    }

    @Test
    void parseWmSizeInvalid() {
        assertThat(AdbClient.parseWmSize("garbage")).isEmpty();
    }

    @Test
    void parseConnectOk() {
        assertThat(AdbClient.parseConnect("connected to 192.168.1.9:5555").ok()).isTrue();
        assertThat(AdbClient.parseConnect("already connected to 192.168.1.9:5555").ok()).isTrue();
    }

    @Test
    void parseConnectFailure() {
        AdbClient.ConnectResult r = AdbClient.parseConnect(
                "cannot connect to 192.168.1.9:5555: Connection refused");
        assertThat(r.ok()).isFalse();
        assertThat(r.message()).contains("cannot connect");
    }

    /**
     * already connected 陷阱回归（真机实锤 2026-12-08）：adb 残留记录使错误 IP 的
     * connect 永远立即返回 already connected + exit 0，通道未建立——措辞判成功必须
     * 被 devices 核验拆穿。
     */
    @Test
    void connectPhantomRecordCaughtByDevicesVerify() {
        AdbClient client = new AdbClient(java.nio.file.Path.of("/adb"), (cmd, timeout) -> {
            if (cmd.contains("connect")) {
                return new com.uniscrcpy.util.ProcessRunner.Result(
                        0, "already connected to 172.16.17.39:44575", "", false, 0);
            }
            // devices：目标不在线（错误 IP 的残留记录不会出现在 devices）
            return new com.uniscrcpy.util.ProcessRunner.Result(
                    0, "List of devices attached\n\n", "", false, 0);
        });
        client.connectVerifyTries = 1;
        AdbClient.ConnectResult r = client.connect("172.16.17.39:44575");
        assertThat(r.ok()).isFalse();
        assertThat(r.message()).contains("通道未建立");
    }

    @Test
    void connectVerifiedOnlineIsOk() {
        AdbClient client = new AdbClient(java.nio.file.Path.of("/adb"), (cmd, timeout) -> {
            if (cmd.contains("connect")) {
                return new com.uniscrcpy.util.ProcessRunner.Result(
                        0, "connected to 192.168.31.7:33027", "", false, 0);
            }
            return new com.uniscrcpy.util.ProcessRunner.Result(
                    0, "List of devices attached\n192.168.31.7:33027\tdevice\n", "", false, 0);
        });
        client.connectVerifyTries = 1;
        assertThat(client.connect("192.168.31.7:33027").ok()).isTrue();
    }
}
