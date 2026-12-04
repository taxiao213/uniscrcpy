package com.uniscrcpy.adapter.ios.pair;

import com.uniscrcpy.adapter.ios.crypto.Hkdf;
import com.uniscrcpy.adapter.ios.crypto.Srp6a;

import javax.crypto.Cipher;
import javax.crypto.KeyAgreement;
import javax.crypto.KeyGenerator;
import javax.crypto.spec.IvParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import java.math.BigInteger;
import java.security.KeyFactory;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.MessageDigest;
import java.security.PrivateKey;
import java.security.PublicKey;
import java.security.Signature;
import java.security.spec.PKCS8EncodedKeySpec;
import java.security.spec.X509EncodedKeySpec;
import java.util.ArrayList;
import java.util.List;

/**
 * 测试专用：AirPlay 发送端（iPhone 侧）配对协议的独立实现。
 * 与接收端实现共用 RFC 5054/HAP 公开公式，但独立编码，用于回环互验。
 * 仅供测试使用，不在主代码中。
 */
public final class SrpTestClient {

    public static final String USER = "Pair-Setup";

    private final byte[] password;
    private BigInteger a;
    private byte[] aPadded;
    private BigInteger bigS;
    private byte[] keyK;
    private byte[] encryptKey;
    private byte[] encryptIv;
    private long writeCounter = 0;

    public SrpTestClient(byte[] password) {
        this.password = password;
    }

    /** 诊断用：固定 a 的 clientProof。 */
    public byte[][] clientProofWithFixedA(byte[] salt, byte[] bPadded, byte[] fixedA) {
        BigInteger x = hashInt(concat(salt, sha512(concat((USER + ":").getBytes(), password))));
        BigInteger v = Srp6a.G.modPow(x, Srp6a.N);
        BigInteger k = hashInt(concat(pad(Srp6a.N), pad(Srp6a.G)));
        a = new BigInteger(1, fixedA);
        aPadded = pad(Srp6a.G.modPow(a, Srp6a.N));
        BigInteger bigB = new BigInteger(1, bPadded);
        BigInteger u = hashInt(concat(aPadded, bPadded));
        BigInteger base = bigB.subtract(k.multiply(v)).mod(Srp6a.N);
        bigS = base.modPow(a.add(u.multiply(x)), Srp6a.N);
        keyK = sha512(pad(bigS));
        byte[] m1 = hashBytes(concat(xor(hash(pad(Srp6a.N)), hash(pad(Srp6a.G))),
                sha512(USER.getBytes()), salt,
                aPadded, bPadded, keyK));
        return new byte[][]{aPadded, m1};
    }

    /** M3 输入：接收端 M2 的 salt 与 B；输出 {A, M1}。 */
    public byte[][] clientProof(byte[] salt, byte[] bPadded) {
        BigInteger x = hashInt(concat(salt, sha512(concat((USER + ":").getBytes(), password))));
        BigInteger v = Srp6a.G.modPow(x, Srp6a.N);
        BigInteger k = hashInt(concat(pad(Srp6a.N), pad(Srp6a.G)));
        a = new BigInteger(256 * 8, new java.security.SecureRandom());
        aPadded = pad(Srp6a.G.modPow(a, Srp6a.N));
        BigInteger bigB = new BigInteger(1, bPadded);
        BigInteger u = hashInt(concat(aPadded, bPadded));
        BigInteger base = bigB.subtract(k.multiply(v)).mod(Srp6a.N);
        bigS = base.modPow(a.add(u.multiply(x)), Srp6a.N);
        keyK = sha512(pad(bigS));
        byte[] m1 = hashBytes(concat(xor(hash(pad(Srp6a.N)), hash(pad(Srp6a.G))),
                sha512(USER.getBytes()), salt,
                aPadded, bPadded, keyK));
        return new byte[][]{aPadded, m1};
    }

    public byte[] sessionKey() {
        return keyK;
    }

    /** M5：{Identifier, LTPK, Signature} 的加密载荷（写入 EncryptedData 槽）。 */
    public byte[] encryptedM5(byte[] identifier, byte[] ltpk, byte[] receiverLtpk, PrivateKey senderKey) {
        deriveSessionKeys();
        byte[] signature = sign(concat(
                Tlv8.encode(List.of(new Tlv8.Entry(Tlv8.IDENTIFIER, identifier))),
                Tlv8.encode(List.of(new Tlv8.Entry(Tlv8.PUBLIC_KEY, ltpk))),
                Tlv8.encode(List.of(new Tlv8.Entry(Tlv8.PUBLIC_KEY, receiverLtpk)))), senderKey);
        byte[] inner = Tlv8.encode(List.of(
                new Tlv8.Entry(Tlv8.IDENTIFIER, identifier),
                new Tlv8.Entry(Tlv8.PUBLIC_KEY, ltpk),
                new Tlv8.Entry(Tlv8.SIGNATURE, signature)));
        return ctrApply(encryptKey, counterIv(writeCounter++), inner);
    }

    public byte[] decryptM6(byte[] encrypted) {
        deriveSessionKeys();
        return ctrApply(encryptKey, counterIv(writeCounter++), encrypted);
    }

    private void deriveSessionKeys() {
        if (encryptKey != null) {
            return;
        }
        byte[] hk = Hkdf.derive(keyK,
                "Pair-Setup-Encrypt-Salt".getBytes(), "Pair-Setup-Encrypt-Info".getBytes(), 32, "SHA-512");
        encryptKey = new byte[16];
        encryptIv = new byte[16];
        System.arraycopy(hk, 0, encryptKey, 0, 16);
        System.arraycopy(hk, 16, encryptIv, 0, 16);
    }

    // —— pair-verify（X25519） ——

    private KeyPair x25519;
    private byte[] verifyKey;
    private byte[] verifyIv;

    /** M1：生成 X25519 临时对，返回公钥。 */
    public byte[] verifyStart() throws Exception {
        x25519 = KeyPairGenerator.getInstance("X25519").generateKeyPair();
        return raw32(x25519.getPublic());
    }

    /**
     * M3：输入接收端 M2（B 公钥），派生 verify 会话密钥，输出加密的 {Identifier, Signature}。
     */
    public byte[] verifyClient(byte[] serverB, byte[] identifier, PrivateKey senderKey) throws Exception {
        KeyAgreement ka = KeyAgreement.getInstance("XDH");
        ka.init(x25519.getPrivate());
        ka.doPhase(x25519Public(serverB), true);
        byte[] shared = ka.generateSecret();
        byte[] hk = Hkdf.derive(shared, "Pair-Verify-Encrypt-Salt".getBytes(),
                "Pair-Verify-Encrypt-Info".getBytes(), 32, "SHA-512");
        verifyKey = new byte[16];
        verifyIv = new byte[16];
        System.arraycopy(hk, 0, verifyKey, 0, 16);
        System.arraycopy(hk, 16, verifyIv, 0, 16);
        byte[] signature = sign(concat(
                Tlv8.encode(List.of(new Tlv8.Entry(Tlv8.IDENTIFIER, identifier))),
                Tlv8.encode(List.of(new Tlv8.Entry(Tlv8.PUBLIC_KEY, raw32(x25519.getPublic()))))), senderKey);
        byte[] inner = Tlv8.encode(List.of(
                new Tlv8.Entry(Tlv8.IDENTIFIER, identifier),
                new Tlv8.Entry(Tlv8.SIGNATURE, signature)));
        return ctrApply(verifyKey, new byte[16], inner);
    }

    public byte[] decryptVerifyAck(byte[] encrypted) {
        return ctrApply(verifyKey, counterIv(0), encrypted);
    }

    // —— 公共小工具 ——

    private static byte[] counterIv(long counter) {
        byte[] iv = new byte[16];
        for (int i = 0; i < 8; i++) {
            iv[8 + i] = (byte) (counter >>> (8 * i));
        }
        return iv;
    }

    static byte[] ctrApply(byte[] key, byte[] iv, byte[] data) {
        try {
            Cipher c = Cipher.getInstance("AES/CTR/NoPadding");
            c.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(key, "AES"), new IvParameterSpec(iv));
            return c.doFinal(data);
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    static byte[] sign(byte[] data, PrivateKey key) {
        try {
            Signature s = Signature.getInstance("Ed25519");
            s.initSign(key);
            s.update(data);
            return s.sign();
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    public static KeyPair ed25519KeyPair() {
        try {
            return KeyPairGenerator.getInstance("Ed25519").generateKeyPair();
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    static PublicKey x25519Public(byte[] raw32) {
        try {
            byte[] x509 = concat(new byte[]{0x30, 0x2A, 0x30, 0x05, 0x06, 0x03, 0x2B, 0x65, 0x6E,
                    0x03, 0x21, 0x00}, raw32);
            return KeyFactory.getInstance("XDH").generatePublic(new X509EncodedKeySpec(x509));
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    static byte[] raw32(PublicKey key) {
        byte[] der = key.getEncoded();
        byte[] out = new byte[32];
        System.arraycopy(der, der.length - 32, out, 0, 32);
        return out;
    }

    static byte[] pad(BigInteger val) {
        byte[] raw = val.toByteArray();
        byte[] out = new byte[384];
        int copyLen = Math.min(raw.length, 384);
        int src = raw.length > 384 ? raw.length - 384 : 0;
        System.arraycopy(raw, src, out, 384 - copyLen, copyLen);
        return out;
    }

    private static BigInteger hashInt(byte[] data) {
        return new BigInteger(1, sha512(data));
    }

    static byte[] sha512(byte[] data) {
        try {
            return MessageDigest.getInstance("SHA-512").digest(data);
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    static byte[] hash(byte[] data) {
        return sha512(data);
    }

    private static byte[] hashBytes(byte[] data) {
        return sha512(data);
    }

    private static byte[] xor(byte[] a, byte[] b) {
        byte[] out = new byte[a.length];
        for (int i = 0; i < a.length; i++) {
            out[i] = (byte) (a[i] ^ b[i]);
        }
        return out;
    }

    static byte[] concat(byte[]... parts) {
        int total = 0;
        for (byte[] p : parts) {
            total += p.length;
        }
        byte[] out = new byte[total];
        int off = 0;
        for (byte[] p : parts) {
            System.arraycopy(p, 0, out, off, p.length);
            off += p.length;
        }
        return out;
    }
}
