package com.uniscrcpy.adapter.ios.crypto;

import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyFactory;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.PrivateKey;
import java.security.PublicKey;
import java.security.SecureRandom;
import java.security.Signature;
import java.security.spec.PKCS8EncodedKeySpec;
import java.security.spec.X509EncodedKeySpec;
import java.util.Base64;

/**
 * AirPlay 接收端身份密钥（Ed25519）：首次运行生成，持久化于 ~/.uniscrcpy/ios/identity.json5
 * （X509/PKCS8 DER 的 base64）。JDK 17 原生支持，无第三方依赖。
 *
 * @Author: taxiao
 * Github: https://github.com/taxiao213
 */
public final class IosKeys {

    private static final String ALG = "Ed25519";
    private static final Path DEFAULT_STORE =
            Path.of(System.getProperty("user.home"), ".uniscrcpy", "ios", "identity.key");

    private final KeyPair identity;

    private IosKeys(KeyPair identity) {
        this.identity = identity;
    }

    /** 加载或首次生成（幂等）。 */
    public static IosKeys load(Path store) {
        try {
            if (Files.exists(store)) {
                return new IosKeys(readKeyPair(store));
            }
            IosKeys keys = new IosKeys(generate());
            keys.save(store);
            return keys;
        } catch (Exception e) {
            throw new IllegalStateException("ios identity key store failed: " + store, e);
        }
    }

    public static IosKeys loadDefault() {
        return load(DEFAULT_STORE);
    }

    /** 仅供测试：临时密钥（不落盘）。 */
    public static IosKeys ephemeral() {
        return new IosKeys(generate());
    }

    public KeyPair keyPair() {
        return identity;
    }

    /** Ed25519 裸公钥 32B（mDNS pk / 配对注册用；getEncoded() 是 44B X509 DER）。 */
    public byte[] publicKeyRaw() {
        return raw32(identity.getPublic());
    }

    /** mDNS TXT "pk" 字段（base64 裸公钥）。 */
    public String publicKeyBase64() {
        return Base64.getEncoder().encodeToString(publicKeyRaw());
    }

    public byte[] sign(byte[] data) {
        try {
            Signature sig = Signature.getInstance(ALG);
            sig.initSign(identity.getPrivate());
            sig.update(data);
            return sig.sign();
        } catch (Exception e) {
            throw new IllegalStateException("ed25519 sign failed", e);
        }
    }

    public boolean verify(byte[] data, byte[] signature) {
        return verifyWith(identity.getPublic(), data, signature);
    }

    /** 用任意 Ed25519 公钥验签（对端配对密钥验证用）。 */
    public static boolean verifyWith(PublicKey key, byte[] data, byte[] signature) {
        try {
            Signature sig = Signature.getInstance(ALG);
            sig.initVerify(key);
            sig.update(data);
            return sig.verify(signature);
        } catch (Exception e) {
            return false;
        }
    }

    /** 公钥原始 32 字节。 */
    public static byte[] raw(PublicKey key) {
        return key.getEncoded(); // X509: 前缀 12 字节 + 32B 裸钥
    }

    /** 从 X509 DER 提取裸公钥（Ed25519 X509 固定 12 字节头）。 */
    public static byte[] raw32(PublicKey key) {
        byte[] der = key.getEncoded();
        byte[] out = new byte[32];
        System.arraycopy(der, der.length - 32, out, 0, 32);
        return out;
    }

    /** 由 32 字节裸公钥重建 PublicKey（对端密钥）。 */
    public static PublicKey publicFromRaw32(byte[] raw32) {
        try {
            byte[] x509 = concat(new byte[]{0x30, 0x2A, 0x30, 0x05, 0x06, 0x03, 0x2B, 0x65, 0x70,
                    0x03, 0x21, 0x00}, raw32);
            return KeyFactory.getInstance(ALG).generatePublic(new X509EncodedKeySpec(x509));
        } catch (Exception e) {
            throw new IllegalArgumentException("bad ed25519 raw key", e);
        }
    }

    private static void save(KeyPair pair, Path store) throws Exception {
        Files.createDirectories(store.getParent());
        byte[] b64 = Base64.getEncoder().encode(concat(
                pair.getPublic().getEncoded(), pair.getPrivate().getEncoded()));
        Files.writeString(store, new String(b64));
    }

    private void save(Path store) throws Exception {
        save(identity, store);
    }

    private static KeyPair readKeyPair(Path store) throws Exception {
        byte[] der = Base64.getDecoder().decode(Files.readString(store).trim());
        // X509 头 12B + 32B 裸钥 = 44；PKCS8 头 16B + 64B = 80
        byte[] pub = new byte[44];
        System.arraycopy(der, 0, pub, 0, 44);
        byte[] priv = new byte[der.length - 44];
        System.arraycopy(der, 44, priv, 0, priv.length);
        KeyFactory kf = KeyFactory.getInstance(ALG);
        return new KeyPair(kf.generatePublic(new X509EncodedKeySpec(pub)),
                kf.generatePrivate(new PKCS8EncodedKeySpec(priv)));
    }

    private static KeyPair generate() {
        try {
            return KeyPairGenerator.getInstance(ALG).generateKeyPair();
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private static byte[] concat(byte[]... parts) {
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

    /** 生成随机 PIN/密码字节（pair-setup 自动密码模式）。 */
    public static byte[] randomPassword(SecureRandom random, int length) {
        byte[] out = new byte[length];
        random.nextBytes(out);
        return out;
    }

    /** 供 PairVerify 做对端公钥透传（未用 PrivateKey 字段场景下保持封装）。 */
    public PrivateKey privateKey() {
        return identity.getPrivate();
    }
}
