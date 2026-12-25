package com.uniscrcpy.adapter.ios.session;

import org.junit.jupiter.api.Test;

import javax.crypto.Cipher;
import javax.crypto.spec.IvParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import java.util.Arrays;
import java.util.HexFormat;

import static org.assertj.core.api.Assertions.assertThat;

class AirPlayAudioPlayerTest {

    @Test
    void resolvesAirPlayAudioFormats() {
        assertThat(AirPlayAudioPlayer.resolveFormat(0, AirPlayAudioPlayer.FMT_AAC_ELD_44100_2, 0, 0))
                .containsExactly(AirPlayAudioPlayer.CT_AAC_ELD, 44100, 480);
        assertThat(AirPlayAudioPlayer.resolveFormat(0, AirPlayAudioPlayer.FMT_AAC_ELD_48000_2, 0, 0))
                .containsExactly(AirPlayAudioPlayer.CT_AAC_ELD, 48000, 480);
        assertThat(AirPlayAudioPlayer.resolveFormat(0, AirPlayAudioPlayer.FMT_AAC_LC_44100_2, 0, 0))
                .containsExactly(AirPlayAudioPlayer.CT_AAC_LC, 44100, 1024);
        assertThat(AirPlayAudioPlayer.resolveFormat(0, AirPlayAudioPlayer.FMT_ALAC_44100_16_2, 0, 0))
                .containsExactly(AirPlayAudioPlayer.CT_ALAC, 44100, 352);
    }

    @Test
    void buildsExactAacAscBytes() {
        assertThat(AirPlayAudioPlayer.buildAacAsc(AirPlayAudioPlayer.CT_AAC_ELD, 44100, 2))
                .isEqualTo(HexFormat.of().parseHex("f8e85000"));
        assertThat(AirPlayAudioPlayer.buildAacAsc(AirPlayAudioPlayer.CT_AAC_ELD, 48000, 2))
                .isEqualTo(HexFormat.of().parseHex("f8e65000"));
        assertThat(AirPlayAudioPlayer.buildAacAsc(AirPlayAudioPlayer.CT_AAC_LC, 44100, 2))
                .isEqualTo(HexFormat.of().parseHex("1210"));
    }

    @Test
    void buildsAlacCookie() {
        byte[] cookie = AirPlayAudioPlayer.buildAlacCookie(352, 44100, 2);
        assertThat(cookie).hasSize(36);
        assertThat(new String(cookie, 4, 4)).isEqualTo("alac");
    }

    @Test
    void decryptsAesCbcAndLeavesTrailingBytesPlain() throws Exception {
        byte[] key = HexFormat.of().parseHex("00112233445566778899aabbccddeeff");
        byte[] iv = HexFormat.of().parseHex("ffeeddccbbaa99887766554433221100");
        byte[] plain = new byte[37]; // 2 AES blocks (32B) + 5 trailing plaintext bytes
        for (int i = 0; i < plain.length; i++) {
            plain[i] = (byte) (i + 1);
        }
        Cipher enc = Cipher.getInstance("AES/CBC/NoPadding");
        enc.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(key, "AES"), new IvParameterSpec(iv));
        byte[] payload = Arrays.copyOf(plain, plain.length);
        byte[] encryptedBlocks = enc.doFinal(plain, 0, 32);
        System.arraycopy(encryptedBlocks, 0, payload, 0, 32);

        try (AirPlayAudioPlayer player = new AirPlayAudioPlayer(
                key, null, iv, AirPlayAudioPlayer.CT_AAC_ELD, 0, 480, 44100)) {
            // Initialize cipher without opening host audio line
            java.lang.reflect.Field f = AirPlayAudioPlayer.class.getDeclaredField("cipher");
            f.setAccessible(true);
            f.set(player, Cipher.getInstance("AES/CBC/NoPadding"));

            byte[] out = player.decryptPayload(payload, key);
            assertThat(out).isEqualTo(plain);
        }
    }
}
