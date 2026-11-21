package com.hnscrcpy.adapter.android;

import org.junit.jupiter.api.Test;

import java.io.InputStream;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 四平台 adb 内置资源存在性检查（不执行 adb，纯资源断言）。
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

    @Test
    void macUniversalBinaryPresent() {
        assertThat(resourceSize("/adb/mac/adb")).isGreaterThan(1_000_000);
    }

    @Test
    void windowsBinaryAndDllsPresent() {
        assertThat(resourceSize("/adb/windows-x64/adb.exe")).isGreaterThan(1_000_000);
        assertThat(resourceSize("/adb/windows-x64/AdbWinApi.dll")).isGreaterThan(50_000);
        assertThat(resourceSize("/adb/windows-x64/AdbWinUsbApi.dll")).isGreaterThan(20_000);
    }

    @Test
    void linuxBinaryPresent() {
        assertThat(resourceSize("/adb/linux-64/adb")).isGreaterThan(1_000_000);
    }

    @Test
    void scrcpyServerJarPresent() {
        assertThat(resourceSize("/scrcpy-server.jar")).isGreaterThan(50_000);
    }
}
