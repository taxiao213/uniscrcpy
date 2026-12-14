package com.uniscrcpy;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.InputStream;
import java.util.Properties;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 版本号单一真相源 = pom.xml：构建期 Maven 过滤进 app.properties，
 * App.VERSION 运行时读取。防止「关于页」与发布 tag 漂移（v1.0.2 曾显示 1.0.1）。
 *
 * @Author: taxiao
 * WeChat：他晓
 */
class AppVersionTest {

    @Test
    @DisplayName("VERSION equals filtered app.properties and looks like a release version")
    void version_matchesFilteredResource() throws Exception {
        Properties p = new Properties();
        try (InputStream in = getClass().getResourceAsStream("/app.properties")) {
            assertThat(in).as("app.properties must be on classpath").isNotNull();
            p.load(in);
        }
        String raw = p.getProperty("app.version");
        assertThat(raw).as("Maven resource filtering must inject pom version")
                .doesNotContain("${");
        assertThat(App.VERSION).isEqualTo(raw.trim());
        assertThat(App.VERSION).matches("\\d+\\.\\d+\\.\\d+.*");
    }

    @Test
    @DisplayName("macOS 26+ 判定（内核 Darwin≥25）触发 sw 渲染管线；其他平台/旧版不触发")
    void macTahoeDetection_gatesSwPipeline() {
        // macOS 26.6.2 = Darwin 25.6.2（客户乱码机型）
        assertThat(App.isMacKernel25OrNewer("Mac OS X", "25.6.2")).isTrue();
        // 更新的 Darwin（开发机 27.2.0）
        assertThat(App.isMacKernel25OrNewer("Mac OS X", "27.2.0")).isTrue();
        // macOS 15 Sequoia = Darwin 24 → 不动（Metal 正常已验证）
        assertThat(App.isMacKernel25OrNewer("Mac OS X", "24.6.0")).isFalse();
        // 非 mac / 异常值
        assertThat(App.isMacKernel25OrNewer("Windows 11", "10.0")).isFalse();
        assertThat(App.isMacKernel25OrNewer("Linux", "6.8.0")).isFalse();
        assertThat(App.isMacKernel25OrNewer("Mac OS X", "")).isFalse();
        assertThat(App.isMacKernel25OrNewer("Mac OS X", "x.y")).isFalse();
    }
}
