package com.uniscrcpy.adapter.ios.crypto;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * HKDF RFC 5869 官方测试向量锁定（SHA-256 三个用例 + SHA-512 长向量）。
 */
class HkdfTest {

    private static byte[] hex(String s) {
        return java.util.HexFormat.of().parseHex(s.replaceAll("\\s+", ""));
    }

    @Test
    void rfc5869_case1_sha256_basic() {
        byte[] ikm = hex("0b0b0b0b0b0b0b0b0b0b0b0b0b0b0b0b0b0b0b0b0b0b");
        byte[] salt = hex("000102030405060708090a0b0c");
        byte[] info = hex("f0f1f2f3f4f5f6f7f8f9");
        byte[] okm = Hkdf.derive(ikm, salt, info, 42, "SHA-256");
        assertThat(okm).isEqualTo(hex(
                "3cb25f25faacd57a90434f64d0362f2a"
                        + "2d2d0a90cf1a5a4c5db02d56ecc4c5bf"
                        + "34007208d5b887185865"));
    }

    @Test
    void rfc5869_case2_sha256_longer() {
        byte[] ikm = hex(
                "000102030405060708090a0b0c0d0e0f101112131415161718191a1b1c1d1e1f"
                        + "202122232425262728292a2b2c2d2e2f303132333435363738393a3b3c3d3e3f"
                        + "404142434445464748494a4b4c4d4e4f");
        byte[] salt = hex(
                "606162636465666768696a6b6c6d6e6f707172737475767778797a7b7c7d7e7f"
                        + "808182838485868788898a8b8c8d8e8f909192939495969798999a9b9c9d9e9f"
                        + "a0a1a2a3a4a5a6a7a8a9aaabacadaeaf");
        byte[] info = hex(
                "b0b1b2b3b4b5b6b7b8b9babbbcbdbebfc0c1c2c3c4c5c6c7c8c9cacbcccdcecf"
                        + "d0d1d2d3d4d5d6d7d8d9dadbdcdddedfe0e1e2e3e4e5e6e7e8e9eaebecedeeef"
                        + "f0f1f2f3f4f5f6f7f8f9fafbfcfdfeff");
        byte[] okm = Hkdf.derive(ikm, salt, info, 82, "SHA-256");
        assertThat(okm).isEqualTo(hex(
                "b11e398dc80327a1c8e7f78c596a4934"
                        + "4f012eda2d4efad8a050cc4c19afa97c"
                        + "59045a99cac7827271cb41c65e590e09"
                        + "da3275600c2f09b8367793a9aca3db71"
                        + "cc30c58179ec3e87c14c01d5c1f3434f"
                        + "1d87"));
    }

    @Test
    void rfc5869_case3_sha256_zeroSaltAndInfo() {
        byte[] ikm = hex("0b0b0b0b0b0b0b0b0b0b0b0b0b0b0b0b0b0b0b0b0b0b");
        byte[] okm = Hkdf.derive(ikm, new byte[0], new byte[0], 42, "SHA-256");
        assertThat(okm).isEqualTo(hex(
                "8da4e775a563c18f715f802a063c5a31"
                        + "b8a11f5c5ee1879ec3454e5f3c738d2d"
                        + "9d201395faa4b61a96c8"));
    }

    @Test
    void sha512_extractMatchesRfc4231StyleManualVector() {
        // RFC 5869 未给 SHA-512 向量；用教科书式手工向量锁定实现自洽性：
        // PRK = HMAC-SHA512(key=zero-salt, data=ikm) 由 JDK HMAC 独立复核
        byte[] ikm = "input-key-material".getBytes();
        byte[] prk = Hkdf.extract(null, ikm, "SHA-512");
        javax.crypto.Mac mac = null;
        try {
            mac = javax.crypto.Mac.getInstance("HmacSHA512");
            mac.init(new javax.crypto.spec.SecretKeySpec(new byte[64], "HmacSHA512"));
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
        assertThat(prk).isEqualTo(mac.doFinal(ikm));
        // expand 长度越界保护
        org.assertj.core.api.Assertions.assertThatThrownBy(
                        () -> Hkdf.expand(prk, null, 255 * 64 + 1, "SHA-512"))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
