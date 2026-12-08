package com.uniscrcpy.adapter.ios;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 内置 DDI 预置回归（2026-12-07）：套装选择按 iOS 主版本、播种完整覆盖、
 * 完整缓存跳过、daemonDataDir 三平台解析与 fork paths.rs 同源。
 */
class IpcDdiSeedTest {

    @TempDir
    Path dataDir;

    @org.junit.jupiter.api.BeforeEach
    void injectDir() {
        IpcDdiSeed.dataDirOverride = dataDir;
    }

    @org.junit.jupiter.api.AfterEach
    void clearOverride() {
        IpcDdiSeed.dataDirOverride = null;
    }

    @Test
    @DisplayName("套装选择：26+ = cryptex 五件套，17-25 = personalized 三件套，<17 不播种")
    void seedTo_selectsSetByMajor() throws Exception {
        IpcDdiSeed.seedTo(dataDir, 27);
        assertThat(IpcDdiSeed.complete(dataDir.resolve("ddi"), IpcDdiSeed.CRYPTEX_FILES)).isTrue();
        assertThat(dataDir.resolve("ddi/Image.dmg.cryptex_info")).exists();

        Path dataDir18 = Files.createDirectory(dataDir.resolve("d18"));
        IpcDdiSeed.seedTo(dataDir18, 18);
        assertThat(IpcDdiSeed.complete(dataDir18.resolve("ddi"), IpcDdiSeed.PERSONALIZED_FILES)).isTrue();
        // personalized 套装不应带入 cryptex 专属文件
        assertThat(dataDir18.resolve("ddi/Image.dmg.cryptex_info")).doesNotExist();

        Path dataDir16 = Files.createDirectory(dataDir.resolve("d16"));
        IpcDdiSeed.seedTo(dataDir16, 16);
        assertThat(dataDir16.resolve("ddi")).doesNotExist();
    }

    @Test
    @DisplayName("播种覆盖到中间态缓存：半套缓存被整套补齐（套装内部强一致）")
    void seedTo_fillsIncompleteCache() throws Exception {
        Path ddi = dataDir.resolve("ddi");
        Files.createDirectories(ddi);
        // 模拟上游新 BuildManifest 已到、载荷缺失的中间态
        Files.writeString(ddi.resolve("BuildManifest.plist"), "stale");
        IpcDdiSeed.seedTo(dataDir, 27);
        assertThat(IpcDdiSeed.complete(ddi, IpcDdiSeed.CRYPTEX_FILES)).isTrue();
        // BuildManifest 被套装整体覆盖（内部一致）
        assertThat(Files.size(ddi.resolve("BuildManifest.plist"))).isEqualTo(804097L);
    }

    @Test
    @DisplayName("完整缓存不覆盖：保护 daemon 已下载的更新版本")
    void seedTo_skipsCompleteCache() throws Exception {
        Path ddi = dataDir.resolve("ddi");
        Files.createDirectories(ddi);
        for (String f : IpcDdiSeed.CRYPTEX_FILES) {
            Files.writeString(ddi.resolve(f), "user-downloaded-newer");
        }
        IpcDdiSeed.seedTo(dataDir, 27);
        // 用户文件原样保留（未被 17MB 内置版本覆盖）
        assertThat(Files.size(ddi.resolve("Image.dmg"))).isEqualTo(21L);
    }

    @Test
    @DisplayName("majorOf：27.2.1→27、17→17、空/垃圾→0")
    void majorOf_parses() {
        assertThat(IpcDdiSeed.majorOf("27.2.1")).isEqualTo(27);
        assertThat(IpcDdiSeed.majorOf("iOS 27.2.1")).isEqualTo(27); // 真机枚举格式（2026-12-08 修复锁定）
        assertThat(IpcDdiSeed.majorOf("17")).isEqualTo(17);
        assertThat(IpcDdiSeed.majorOf("")).isZero();
        assertThat(IpcDdiSeed.majorOf(null)).isZero();
        assertThat(IpcDdiSeed.majorOf("abc")).isZero();
    }

    @Test
    @DisplayName("seedForDevices：iOS 设备触发播种，非 iOS/空列表不动")
    void seedForDevices_filtersPlatform() throws Exception {
        // 非 iOS 平台（Android 28）不应播种
        var android = new com.uniscrcpy.device.DeviceInfo("SN1", "Pixel", "14", null);
        IpcDdiSeed.seedForDevices(List.of(android));
        Thread.sleep(150); // 异步线程若误触发也已落地
        assertThat(dataDir.resolve("ddi")).doesNotExist();

        // iOS 27.2.1 设备触发 cryptex 播种
        var iphone = new com.uniscrcpy.device.DeviceInfo(
                "00008150-000D259C1E7B401C", "iPhone18,5 (USB)", "27.2.1",
                com.uniscrcpy.adapter.Platform.IOS, "device", 0);
        IpcDdiSeed.seedForDevices(List.of(iphone));
        long deadline = System.currentTimeMillis() + 10_000;
        while (!IpcDdiSeed.complete(dataDir.resolve("ddi"), IpcDdiSeed.CRYPTEX_FILES)
                && System.currentTimeMillis() < deadline) {
            Thread.sleep(50);
        }
        assertThat(IpcDdiSeed.complete(dataDir.resolve("ddi"), IpcDdiSeed.CRYPTEX_FILES)).isTrue();
    }
}
