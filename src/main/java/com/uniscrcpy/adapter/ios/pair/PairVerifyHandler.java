package com.uniscrcpy.adapter.ios.pair;

import com.uniscrcpy.adapter.ios.crypto.IosKeys;

import javax.crypto.Cipher;
import javax.crypto.KeyAgreement;
import javax.crypto.spec.IvParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import java.security.KeyFactory;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.MessageDigest;
import java.security.PrivateKey;
import java.security.PublicKey;
import java.security.Signature;
import java.security.spec.PKCS8EncodedKeySpec;
import java.security.spec.X509EncodedKeySpec;

/**
 * AirPlay /pair-verify（真机裸二进制协议，2026-11-29 抓包实锤 + UxPlay pairing.c
 * 协议行为分析；非代码引用）。
 *
 * <p>M1：body = [type=1 u8][3B 填充][clientX25519 32B][clientEd25519 32B]（68B）。</p>
 * <ol>
 *   <li>接收端生成临时 X25519 对，ecdh_secret = X25519(eph_priv, clientX25519Pub)</li>
 *   <li>sig_msg = serverX25519Pub(32) ‖ clientX25519Pub(32)，
 *       signature = Ed25519_sign(sig_msg, serverEdPriv)</li>
 *   <li>key = SHA256("Pair-Verify-AES-Key" ‖ ecdh_secret)[:16]，
 *       iv = SHA256("Pair-Verify-AES-IV" ‖ ecdh_secret)[:16]</li>
 *   <li>signature' = AES-128-CTR(key, iv, signature)（fresh keystream）</li>
 *   <li>响应 96B = serverX25519Pub ‖ signature'</li>
 * </ol>
 *
 * <p>M2：body = [type=0 u8][3B 填充][加密的客户端签名 64B]（68B）。</p>
 * <ol>
 *   <li>解密注意 UxPlay 语义：先对 64B 零做一轮"fake" CTR 加密（推进 keystream
 *       4 个 block），再对密文连续解密——即客户端密文的 keystream 从 block 4 起</li>
 *   <li>sig_msg = clientX25519Pub(32) ‖ serverX25519Pub(32)（客户端在前！），
 *       用 M1 里的 clientEd25519 公钥验签</li>
 *   <li>成功 → 200 无 body；失败 → 断连</li>
 * </ol>
 *
 * <p>verify 通过后的 ecdh_secret 供 RTSP SETUP 的 aeskey 再哈希：
 * aeskey' = SHA256(aeskey ‖ ecdh_secret)[:16]。</p>
 *
 * @Author: taxiao
 * Github: https://github.com/taxiao213
 */
public final class PairVerifyHandler {

    private static final String SALT_KEY = "Pair-Verify-AES-Key";
    private static final String SALT_IV = "Pair-Verify-AES-IV";

    private final IosKeys identity;
    private final java.util.function.Function<byte[], PublicKey> pairedKeyOf;

    private KeyPair ephemeral;
    private byte[] clientX25519Pub;
    private byte[] clientEd25519Pub;
    private byte[] ecdhSecret;
    private byte[] ourX25519Pub;
    private boolean handshakeDone;

    public PairVerifyHandler(IosKeys identity,
                             java.util.function.Function<byte[], PublicKey> pairedKeyOf) {
        this.identity = identity;
        this.pairedKeyOf = pairedKeyOf;
    }

    /**
     * 处理 /pair-verify 请求体。
     * 返回响应体；M2 验签成功返回 null（200 无 body）。
     *
     * @throws SecurityException M2 验签失败（调用方应断连/470）
     * @throws IllegalArgumentException body 格式非法
     */
    public byte[] handle(byte[] body) {
        if (body == null || body.length < 4) {
            throw new IllegalArgumentException("pair-verify body too short");
        }
        int type = body[0] & 0xFF;
        if (type == 1) {
            return verifyM1(body);
        }
        if (type == 0) {
            return verifyM2(body);
        }
        throw new IllegalArgumentException("pair-verify unexpected type=" + type);
    }

    /** verify 通过后的 ECDH secret（SETUP aeskey 再哈希用）。 */
    public byte[] ecdhSecret() {
        return ecdhSecret == null ? null : ecdhSecret.clone();
    }

    private byte[] verifyM1(byte[] body) {
        if (body.length != 4 + 32 + 32) {
            throw new IllegalArgumentException("pair-verify M1 len=" + body.length + " (want 68)");
        }
        clientX25519Pub = slice(body, 4, 32);
        clientEd25519Pub = slice(body, 36, 32);
        try {
            KeyPairGenerator gen = KeyPairGenerator.getInstance("X25519");
            ephemeral = gen.generateKeyPair();
            KeyAgreement ka = KeyAgreement.getInstance("XDH");
            ka.init(ephemeral.getPrivate());
            ka.doPhase(x25519Public(clientX25519Pub), true);
            ecdhSecret = ka.generateSecret();
            ourX25519Pub = raw32(ephemeral.getPublic());
        } catch (Exception e) {
            throw new IllegalStateException("pair-verify x25519 exchange failed", e);
        }
        // sig_msg = ourX || clientX，Ed25519 签名
        byte[] sigMsg = concat(ourX25519Pub, clientX25519Pub);
        byte[] signature = identity.sign(sigMsg);
        // AES-128-CTR 加密（fresh keystream）
        byte[] cipher = ctrCrypt(deriveKey(SALT_KEY), deriveKey(SALT_IV), signature, false);
        handshakeDone = true;
        return concat(ourX25519Pub, cipher);
    }

    private byte[] verifyM2(byte[] body) {
        if (body.length != 4 + 64) {
            throw new IllegalArgumentException("pair-verify M2 len=" + body.length + " (want 68)");
        }
        if (!handshakeDone) {
            throw new IllegalStateException("pair-verify M2 without M1");
        }
        byte[] key = deriveKey(SALT_KEY);
        byte[] iv = deriveKey(SALT_IV);
        // UxPlay 语义：先对 64B 零 fake 一轮推进 keystream（blocks 0-3），再解密（blocks 4-7）
        byte[] plain = uxplayStyleDecrypt(key, iv, slice(body, 4, 64));
        // sig_msg = clientX || ourX（客户端在前）
        byte[] sigMsg = concat(clientX25519Pub, ourX25519Pub);
        PublicKey clientKey = IosKeys.publicFromRaw32(clientEd25519Pub);
        // 已配对优先用注册公钥校验（未配对场景信任 M1 提供的公钥——真机首连即此路径）
        PublicKey registered = pairedKeyOf != null
                ? pairedKeyOf.apply(clientEd25519Pub) : null;
        boolean ok = IosKeys.verifyWith(registered != null ? registered : clientKey, sigMsg, plain);
        if (!ok) {
            throw new SecurityException("pair-verify M2 signature invalid");
        }
        return null; // 200 无 body
    }

    /** M1 响应加密路径：fresh CTR 一次加密 64B。 */
    private static byte[] ctrCrypt(byte[] key, byte[] iv, byte[] data, boolean decryptUnused) {
        try {
            Cipher c = Cipher.getInstance("AES/CTR/NoPadding");
            c.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(key, "AES"), new IvParameterSpec(iv));
            return c.doFinal(data);
        } catch (Exception e) {
            throw new IllegalStateException("pair-verify ctr failed", e);
        }
    }

    /**
     * UxPlay M2 解密精确复刻：先 update 64B 零（fake round 推进 keystream 4 blocks），
     * 再 doFinal 密文（blocks 4-7）。
     */
    public static byte[] uxplayStyleDecrypt(byte[] key, byte[] iv, byte[] cipher64) {
        try {
            Cipher c = Cipher.getInstance("AES/CTR/NoPadding");
            c.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(key, "AES"), new IvParameterSpec(iv));
            c.update(new byte[64]);              // fake round
            return c.doFinal(cipher64);
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    /**
     * UxPlay derive_key_internal 精确复刻：hash = SHA-512(salt ‖ ecdh_secret)，取前 16B。
     * ⚠️ 2026-11-29 实锤：UxPlay crypto.c 的 sha 模块是 EVP_sha512（曾误用 SHA-256
     * 导致 pair-verify 被真机拒收）。
     */
    private byte[] deriveKey(String salt) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-512");
            md.update(salt.getBytes());
            md.update(ecdhSecret);
            byte[] full = md.digest();
            byte[] out = new byte[16];
            System.arraycopy(full, 0, out, 0, 16);
            return out;
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private static byte[] slice(byte[] src, int off, int len) {
        byte[] out = new byte[len];
        System.arraycopy(src, off, out, 0, len);
        return out;
    }

    private static PublicKey x25519Public(byte[] raw32) {
        try {
            byte[] x509 = concat(new byte[]{0x30, 0x2A, 0x30, 0x05, 0x06, 0x03, 0x2B, 0x65, 0x6E,
                    0x03, 0x21, 0x00}, raw32);
            return KeyFactory.getInstance("XDH").generatePublic(new X509EncodedKeySpec(x509));
        } catch (Exception e) {
            throw new IllegalArgumentException("bad x25519 raw key", e);
        }
    }

    private static byte[] raw32(PublicKey key) {
        byte[] der = key.getEncoded();
        byte[] out = new byte[32];
        System.arraycopy(der, der.length - 32, out, 0, 32);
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
