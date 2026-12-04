package com.uniscrcpy.adapter.ios.crypto;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;

/**
 * HKDF（RFC 5869）：extract + expand 两步，纯 JDK 实现（HmacSHA256/HmacSHA512）。
 * AirPlay pair-verify 用 SHA-512，流密钥派生用 SHA-256/SHA-512（按协议位置定）。
 *
 * @Author: taxiao
 * Github: https://github.com/taxiao213
 */
public final class Hkdf {

    private static final int SHA256_LEN = 32;
    private static final int SHA512_LEN = 64;
    private static final int MAX_EXPAND_PER_HASH = 255;

    private Hkdf() {
    }

    /** RFC 5869 extract：PRK = HMAC-Hash(salt, IKM)。salt 可为空（按 RFC 补零）。 */
    public static byte[] extract(byte[] salt, byte[] ikm, String hashAlg) {
        byte[] s = (salt == null || salt.length == 0) ? new byte[digestLen(hashAlg)] : salt;
        return hmac(hashAlg, s, ikm);
    }

    /**
     * RFC 5869 expand：OKM = T(1) || T(2) || ...（T(i) = HMAC-Hash(PRK, T(i-1) || info || i)）。
     * 输出长度 ≤ 255 * HashLen。
     */
    public static byte[] expand(byte[] prk, byte[] info, int outLen, String hashAlg) {
        int hashLen = digestLen(hashAlg);
        if (outLen <= 0 || outLen > MAX_EXPAND_PER_HASH * hashLen) {
            throw new IllegalArgumentException("bad HKDF output length: " + outLen);
        }
        byte[] t = new byte[0];
        byte[] okm = new byte[outLen];
        int generated = 0;
        byte counter = 1;
        while (generated < outLen) {
            byte[] input = concat(t, info == null ? new byte[0] : info);
            t = hmac(hashAlg, prk, concat(input, new byte[]{counter}));
            int n = Math.min(t.length, outLen - generated);
            System.arraycopy(t, 0, okm, generated, n);
            generated += n;
            counter++;
        }
        return okm;
    }

    /** 一步式 derive。 */
    public static byte[] derive(byte[] ikm, byte[] salt, byte[] info, int outLen, String hashAlg) {
        return expand(extract(salt, ikm, hashAlg), info, outLen, hashAlg);
    }

    private static byte[] hmac(String hashAlg, byte[] key, byte[] data) {
        String jceName = "Hmac" + hashAlg.replace("-", "");
        try {
            Mac mac = Mac.getInstance(jceName);
            mac.init(new SecretKeySpec(key, jceName));
            return mac.doFinal(data);
        } catch (Exception e) {
            throw new IllegalStateException("HMAC failed for " + hashAlg, e);
        }
    }

    private static int digestLen(String hashAlg) {
        try {
            return MessageDigest.getInstance(hashAlg).getDigestLength();
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("unknown hash " + hashAlg, e);
        }
    }

    private static byte[] concat(byte[] a, byte[] b) {
        byte[] out = new byte[a.length + b.length];
        System.arraycopy(a, 0, out, 0, a.length);
        System.arraycopy(b, 0, out, a.length, b.length);
        return out;
    }
}
