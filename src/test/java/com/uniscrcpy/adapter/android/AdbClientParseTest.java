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
}
