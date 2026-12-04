package com.uniscrcpy.ui;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * ControlCenterView.validateAddr 纯静态校验测试（不初始化 JavaFX 控件）。
 *
 * @Author: taxiao
 * WeChat：他晓
 * Github: https://github.com/taxiao213
 */
class ControlCenterViewAddrTest {

    @Test
    @DisplayName("valid IPv4:port and hostname:port pass")
    void validAddresses() {
        assertThat(ControlCenterView.validateAddr("192.168.1.100:10123")).isNull();
        assertThat(ControlCenterView.validateAddr("10.0.0.1:1")).isNull();
        assertThat(ControlCenterView.validateAddr("phone.local:5555")).isNull();
    }

    @Test
    @DisplayName("missing host/port/separator rejected")
    void malformedAddresses() {
        assertThat(ControlCenterView.validateAddr("192.168.1.100")).isNotNull();
        assertThat(ControlCenterView.validateAddr(":10123")).isNotNull();
        assertThat(ControlCenterView.validateAddr("192.168.1.100:")).isNotNull();
        assertThat(ControlCenterView.validateAddr("")).isNotNull();
    }

    @Test
    @DisplayName("port range and format rejected")
    void portValidation() {
        assertThat(ControlCenterView.validateAddr("192.168.1.100:0")).isNotNull();
        assertThat(ControlCenterView.validateAddr("192.168.1.100:65536")).isNotNull();
        assertThat(ControlCenterView.validateAddr("192.168.1.100:abc")).isNotNull();
    }

    @Test
    @DisplayName("invalid host characters rejected")
    void hostValidation() {
        assertThat(ControlCenterView.validateAddr("19 2.168.1.1:8080")).isNotNull();
        assertThat(ControlCenterView.validateAddr("手机:8080")).isNotNull();
    }
}
