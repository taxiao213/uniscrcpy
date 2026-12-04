package com.uniscrcpy.adapter.android;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledOnOs;
import org.junit.jupiter.api.condition.OS;

import java.io.InputStream;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 各平台 adb 内置资源存在性检查。
 *
 * <p>pom.xml profile exclusions 保证打包后 <b>只留本平台</b> adb 二进制
 * （mac-arm64 包 → 只留 adb/mac/adb；windows-x64 包 → 只留 adb/windows-x64/；
 * linux-x64 包 → 只留 adb/linux-64/）。
 * 跨平台断言加 {@link EnabledOnOs} 条件，避免在非本平台 profile 下失败。</p>
 *
 * @Author: taxiao
 * Github: https://github.com/taxiao213
 */
class AdbLocatorResourcesTest {

    private static long resourceSize(String res) {
        try (InputStream in = AdbLocator.class.getResourceAsStream(res)) {
            assertThat(in).as("resource missing: " + res).isNotNull();
            long n = 0;
            byte[] buf = new byte[8192];
            int r;
            while ((r = in.read(buf)) > 0) {
                n += r;
            }
            return n;
        } catch (Exception e) {
            throw new AssertionError(e);
        }
    }

    /** macOS（两个 arch 共享同一份 universal binary）。 */
    @EnabledOnOs({OS.MAC})
    @Test
    void macUniversalBinaryPresent() {
        assertThat(resourceSize("/adb/mac/adb")).isGreaterThan(1_000_000);
    }

    @EnabledOnOs(OS.WINDOWS)
    @Test
    void windowsBinaryAndDllsPresent() {
        assertThat(resourceSize("/adb/windows-x64/adb.exe")).isGreaterThan(1_000_000);
        assertThat(resourceSize("/adb/windows-x64/AdbWinApi.dll")).isGreaterThan(50_000);
        assertThat(resourceSize("/adb/windows-x64/AdbWinUsbApi.dll")).isGreaterThan(20_000);
    }

    @EnabledOnOs(OS.LINUX)
    @Test
    void linuxBinaryPresent() {
        assertThat(resourceSize("/adb/linux-64/adb")).isGreaterThan(1_000_000);
    }

    /** scrcpy-server.jar 跨平台都在 resources 根目录，不受 profile exclusions 影响。 */
    @Test
    void scrcpyServerJarPresent() {
        assertThat(resourceSize("/scrcpy-server.jar")).isGreaterThan(50_000);
    }
}
