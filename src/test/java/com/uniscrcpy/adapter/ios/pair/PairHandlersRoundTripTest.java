package com.uniscrcpy.adapter.ios.pair;

import com.uniscrcpy.adapter.ios.crypto.IosKeys;
import org.junit.jupiter.api.Test;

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
import java.security.spec.PKCS8EncodedKeySpec;
import java.security.spec.X509EncodedKeySpec;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * 真机裸二进制配对协议回环（2026-11-29 抓包实锤协议）：
 * pair-setup 32B↔32B Ed25519 公钥交换 + pair-verify M1(68B)→96B / M2(68B)→200。
 * 客户端侧在测试内用 JDK 原生 X25519/Ed25519 模拟，加密参数与接收端同源推导。
 */
class PairHandlersRoundTripTest {

    private static final String SALT_KEY = "Pair-Verify-AES-Key";
    private static final String SALT_IV = "Pair-Verify-AES-IV";

    @Test
    void setupExchangesEd25519PublicKeys() throws Exception {
        IosKeys receiverKeys = IosKeys.ephemeral();
        PairSetupHandler setup = new PairSetupHandler(receiverKeys);
        // 直接构造 32B 客户端公钥请求
        byte[] req = new byte[32];
        for (int i = 0; i < 32; i++) {
            req[i] = (byte) (0xA0 + i);
        }
        byte[] resp = setup.handle(req);
        assertThat(resp).hasSize(32);
        // 响应必须等于接收端 Ed25519 裸公钥
        assertThat(resp).isEqualTo(receiverKeys.publicKeyRaw());
        // 错误长度必须拒绝
        assertThatThrownBy(() -> setup.handle(new byte[31]))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void verifyM1M2RoundTripWithClientSimulation() throws Exception {
        IosKeys receiverKeys = IosKeys.ephemeral();
        KeyPair clientEd = SrpTestClient.ed25519KeyPair();
        KeyPair clientX = KeyPairGenerator.getInstance("X25519").generateKeyPair();
        byte[] clientXRaw = SrpTestClient.raw32(clientX.getPublic());

        PairVerifyHandler verify = new PairVerifyHandler(receiverKeys, null);

        // —— M1：[1][3B][clientX 32B][clientEd 32B] ——
        byte[] m1 = new byte[68];
        m1[0] = 1;
        System.arraycopy(clientXRaw, 0, m1, 4, 32);
        System.arraycopy(SrpTestClient.raw32(clientEd.getPublic()), 0, m1, 36, 32);
        byte[] resp = verify.handle(m1);
        assertThat(resp).hasSize(96);
        byte[] serverXRaw = java.util.Arrays.copyOf(resp, 32);
        byte[] encSig = java.util.Arrays.copyOfRange(resp, 32, 96);

        // 客户端侧推导：ecdh_secret 相同 → key/iv 相同 → 解密验签
        KeyAgreement ka = KeyAgreement.getInstance("XDH");
        ka.init(clientX.getPrivate());
        ka.doPhase(x25519Public(serverXRaw), true);
        byte[] shared = ka.generateSecret();
        byte[] key = sha512First16(SALT_KEY.getBytes(), shared);
        byte[] iv = sha512First16(SALT_IV.getBytes(), shared);
        byte[] plainSig = freshCtr(key, iv, encSig); // M1 响应 = fresh keystream（无 fake round）
        // 服务器签名内容 = serverX || clientX
        boolean ok = IosKeys.verifyWith(receiverKeys.keyPair().getPublic(),
                concat(serverXRaw, clientXRaw), plainSig);
        assertThat(ok).as("server signature over serverX||clientX").isTrue();

        // —— M2：客户端签名 (clientX || serverX)，fake-round CTR 加密 ——
        byte[] clientSig = SrpTestClient.sign(concat(clientXRaw, serverXRaw),
                clientEd.getPrivate());
        byte[] encClientSig = uxplayStyleEncrypt(key, iv, clientSig);
        byte[] m2 = new byte[68];
        m2[0] = 0;
        System.arraycopy(encClientSig, 0, m2, 4, 64);
        byte[] m2Resp = verify.handle(m2);
        assertThat(m2Resp).isNull(); // 200 无 body
        assertThat(verify.ecdhSecret()).hasSize(32).isEqualTo(shared);
    }

    @Test
    void verifyM2WithWrongClientKeyFails() throws Exception {
        IosKeys receiverKeys = IosKeys.ephemeral();
        KeyPair clientEd = SrpTestClient.ed25519KeyPair();
        KeyPair otherEd = SrpTestClient.ed25519KeyPair(); // 冒名客户端签名密钥
        KeyPair clientX = KeyPairGenerator.getInstance("X25519").generateKeyPair();
        byte[] clientXRaw = SrpTestClient.raw32(clientX.getPublic());

        PairVerifyHandler verify = new PairVerifyHandler(receiverKeys, null);
        byte[] m1 = new byte[68];
        m1[0] = 1;
        System.arraycopy(clientXRaw, 0, m1, 4, 32);
        System.arraycopy(SrpTestClient.raw32(clientEd.getPublic()), 0, m1, 36, 32);
        byte[] resp = verify.handle(m1);
        byte[] serverXRaw = java.util.Arrays.copyOf(resp, 32);

        KeyAgreement ka = KeyAgreement.getInstance("XDH");
        ka.init(clientX.getPrivate());
        ka.doPhase(x25519Public(serverXRaw), true);
        byte[] shared = ka.generateSecret();
        byte[] key = sha512First16(SALT_KEY.getBytes(), shared);
        byte[] iv = sha512First16(SALT_IV.getBytes(), shared);
        // 用「别人的」Ed25519 私钥签名 → 接收端必须拒绝
        byte[] badSig = SrpTestClient.sign(concat(clientXRaw, serverXRaw), otherEd.getPrivate());
        byte[] m2 = new byte[68];
        m2[0] = 0;
        System.arraycopy(uxplayStyleEncrypt(key, iv, badSig), 0, m2, 4, 64);
        assertThatThrownBy(() -> verify.handle(m2)).isInstanceOf(SecurityException.class);
    }

    // —— 客户端侧工具（与接收端 UxPlay 语义同源） ——

    private static byte[] freshCtr(byte[] key, byte[] iv, byte[] data) {
        try {
            Cipher c = Cipher.getInstance("AES/CTR/NoPadding");
            c.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(key, "AES"), new IvParameterSpec(iv));
            return c.doFinal(data);
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private static byte[] uxplayStyleEncrypt(byte[] key, byte[] iv, byte[] data64) {
        try {
            Cipher c = Cipher.getInstance("AES/CTR/NoPadding");
            c.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(key, "AES"), new IvParameterSpec(iv));
            c.update(new byte[64]); // fake round
            return c.doFinal(data64);
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private static byte[] sha512First16(byte[] prefix, byte[] secret) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-512");
            md.update(prefix);
            md.update(secret);
            byte[] full = md.digest();
            byte[] out = new byte[16];
            System.arraycopy(full, 0, out, 0, 16);
            return out;
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private static PublicKey x25519Public(byte[] raw32) {
        try {
            byte[] x509 = new byte[]{0x30, 0x2A, 0x30, 0x05, 0x06, 0x03, 0x2B, 0x65, 0x6E,
                    0x03, 0x21, 0x00};
            byte[] der = new byte[x509.length + 32];
            System.arraycopy(x509, 0, der, 0, x509.length);
            System.arraycopy(raw32, 0, der, x509.length, 32);
            return KeyFactory.getInstance("XDH")
                    .generatePublic(new X509EncodedKeySpec(der));
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private static byte[] concat(byte[] a, byte[] b) {
        byte[] out = new byte[a.length + b.length];
        System.arraycopy(a, 0, out, 0, a.length);
        System.arraycopy(b, 0, out, a.length, b.length);
        return out;
    }
}
