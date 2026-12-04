package com.uniscrcpy.adapter.android;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.DisplayName;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * USB 转无线引导（USB 取 IP + 一键 tcpip）的纯函数层：
 * ip route 输出解析 / tcpip 输出解析 / 命令 golden。
 */
class AdbClientUsbGuideTest {

    @Test
    @DisplayName("parseWifiIp：ip route 标准形态取 wlan0 的 src 地址")
    void parseWifiIp_standard() {
        String output = """
                192.168.214.0/24 dev wlan0 proto kernel scope link src 192.168.214.178 metric 302
                fe80::/64 dev wlan0 proto kernel metric 256
                default via 192.168.214.1 dev wlan0 proto dhcp metric 302""";
        assertThat(AdbClient.parseWifiIp(output)).isEqualTo("192.168.214.178");
    }

    @Test
    @DisplayName("parseWifiIp：多接口时只取 wlan0 行（eth0 上的 src 不误取）")
    void parseWifiIp_prefersWlan0() {
        String output = """
                10.0.0.0/8 dev eth0 proto kernel scope link src 10.1.2.3
                192.168.5.0/24 dev wlan0 proto kernel scope link src 192.168.5.9""";
        assertThat(AdbClient.parseWifiIp(output)).isEqualTo("192.168.5.9");
    }

    @Test
    @DisplayName("parseWifiIp：无 wlan0 / 无 src / 空输出 → null")
    void parseWifiIp_missing() {
        assertThat(AdbClient.parseWifiIp("10.0.0.0/8 dev eth0 proto kernel scope link src 10.1.2.3")).isNull();
        assertThat(AdbClient.parseWifiIp("192.168.5.0/24 dev wlan0 proto kernel metric 256")).isNull();
        assertThat(AdbClient.parseWifiIp("")).isNull();
        assertThat(AdbClient.parseWifiIp(null)).isNull();
    }

    @Test
    @DisplayName("parseTcpip：成功形态（restarting in TCP mode）与失败形态")
    void parseTcpip() {
        assertThat(AdbClient.parseTcpip("restarting in TCP mode port: 5555").ok()).isTrue();
        assertThat(AdbClient.parseTcpip("").ok()).isFalse();
        assertThat(AdbClient.parseTcpip("error: device 'SN' not found").ok()).isFalse();
    }

    @Test
    @DisplayName("命令 golden：tcpip 5555 与 ip route")
    void commandGolden() {
        assertThat(AdbClient.tcpipCommand("/adb", "SN1"))
                .containsExactly("/adb", "-s", "SN1", "tcpip", "5555");
        assertThat(AdbClient.ipRouteCommand("/adb", "SN1"))
                .containsExactly("/adb", "-s", "SN1", "shell", "ip", "route");
    }
}
