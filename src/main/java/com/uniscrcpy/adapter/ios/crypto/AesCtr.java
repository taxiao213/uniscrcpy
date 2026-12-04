package com.uniscrcpy.adapter.ios.crypto;

import javax.crypto.Cipher;
import javax.crypto.spec.IvParameterSpec;
import javax.crypto.spec.SecretKeySpec;

/**
 * AES-CTR 薄封装（pair-setup M5/M6 载荷加解密、配对后控制通道）。
 * AirPlay 相关位置的 key/iv 长度统一 16 字节（AES-128）。
 *
 * @Author: taxiao
 * Github: https://github.com/taxiao213
 */
public final class AesCtr {

    private AesCtr() {
    }

    /** 单段 CTR 加解密（同 key+iv 时加解密互逆）。 */
    public static byte[] apply(byte[] key, byte[] iv, byte[] data) {
        try {
            Cipher c = Cipher.getInstance("AES/CTR/NoPadding");
            c.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(key, "AES"), new IvParameterSpec(iv));
            return c.doFinal(data);
        } catch (Exception e) {
            throw new IllegalStateException("aes-ctr failed", e);
        }
    }
}
