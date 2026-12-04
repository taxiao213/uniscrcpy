package com.uniscrcpy.adapter.ios.crypto;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIf;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HexFormat;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * FairPlay(playfair) 解密黄金样本（2026-11-29 真机 iPhone12,1 / iOS 17.2.1 实测）。
 *
 * <p>输入：fp-setup 第二步 164B 握手包 + SETUP1 的 72B ekey；输出：16B aeskey。
 * 该向量由参考实现（UxPlay lib/playfair，经 JNI）产生，可作为任何重实现的验收用例。</p>
 *
 * <p>仅在本地库可用时执行（-Duniscrcpy.playfair.lib=... 或 UNISCRCPY_PLAYFAIR_LIB=...）。</p>
 */
@EnabledIf("libConfigured")
class PlayfairNativeTest {

    static boolean libConfigured() {
        String env = System.getenv("UNISCRCPY_PLAYFAIR_LIB");
        return !System.getProperty("uniscrcpy.playfair.lib", "").isBlank() || (env != null && !env.isBlank());
    }

    @Test
    void goldenVector_realIPhone_ekeyToAeskey() throws Exception {
        assumeTrue(PlayfairNative.isAvailable(), () -> "playfair lib unavailable: " + PlayfairNative.loadError());
        byte[] keymsg = Files.readAllBytes(Path.of(getClass().getResource("/ios/fp-handshake-iphone.bin").toURI()));
        byte[] ekey = Files.readAllBytes(Path.of(getClass().getResource("/ios/setup1-ekey-iphone.bin").toURI()));
        assertThat(keymsg).hasSize(164);
        assertThat(ekey).hasSize(72);

        byte[] aeskey = PlayfairNative.decrypt(keymsg, ekey);
        assertThat(HexFormat.of().formatHex(aeskey)).isEqualTo("06d59132b729d05a93ab48cde10ecbbb");
    }

    @Test
    void rejectsBadSizes() {
        try {
            PlayfairNative.decrypt(new byte[16], new byte[72]);
            assertThat(false).as("expected IAE").isTrue();
        } catch (IllegalArgumentException expected) {
            // ok
        }
    }
}
