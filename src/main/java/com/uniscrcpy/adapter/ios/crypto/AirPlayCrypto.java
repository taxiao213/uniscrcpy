package com.uniscrcpy.adapter.ios.crypto;

import javax.crypto.KeyAgreement;
import java.security.KeyFactory;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.PrivateKey;
import java.security.PublicKey;
import java.security.spec.PKCS8EncodedKeySpec;
import java.security.spec.X509EncodedKeySpec;
import java.util.Arrays;

/**
 * AirPlay 镜像流密码学（fp-setup / 流解密）。
 *
 * <p>⚠️ 常量层：以下“接收端固定 X25519 私钥”与密钥派生公式来自公开逆向文档
 * （UxPlay/pcairplay 的协议行为分析，均为社区共识常量，非代码引用）。
 * 无真机前按文档实现，**真机联调时以 fp-setup/流首包实测为准校准**。</p>
 *
 * @Author: taxiao
 * Github: https://github.com/taxiao213
 */
public final class AirPlayCrypto {

    /**
     * ⚠️ 待真机标定：AirPlay 接收端固定 X25519 私钥（32B，公开逆向共识常量，
     * fp-setup ECDH 用）。**当前为占位 null**——真机联调第一步就是从公开协议
     * 文档把正确常量填进来（校准点 #1）。回环测试用 {@link #newX25519Pair()}
     * 自造密钥对，不依赖此常量。
     */
    public static final byte[] RECEIVER_FP_PRIVATE_KEY = null;

    private static final String FP_SALT = "Communications-Setup-Salt";
    private static final String FP_INFO = "Communications-Setup-Info";

    private AirPlayCrypto() {
    }

    /** fp-setup（生产路径）：用内置接收端密钥（待真机标定）。 */
    public static byte[] fpSetupEcdh(byte[] senderPubRaw32) {
        if (RECEIVER_FP_PRIVATE_KEY == null) {
            throw new IllegalStateException("fp-setup 未标定：RECEIVER_FP_PRIVATE_KEY 待真机联调填入");
        }
        return fpSetupEcdhWith(RECEIVER_FP_PRIVATE_KEY, senderPubRaw32);
    }

    /** fp-setup（可注入密钥：测试/未来标定后替换）。 */
    public static byte[] fpSetupEcdhWith(byte[] receiverPrivRaw32, byte[] senderPubRaw32) {
        if (receiverPrivRaw32 == null || receiverPrivRaw32.length != 32) {
            throw new IllegalArgumentException("bad receiver fp key");
        }
        try {
            KeyFactory kf = KeyFactory.getInstance("XDH");
            PrivateKey priv = kf.generatePrivate(new PKCS8EncodedKeySpec(x25519Pkcs8(receiverPrivRaw32)));
            KeyAgreement ka = KeyAgreement.getInstance("XDH");
            ka.init(priv);
            ka.doPhase(x25519Public(senderPubRaw32), true);
            byte[] shared = ka.generateSecret();
            byte[] ack = new byte[64];
            System.arraycopy(shared, 0, ack, 0, 32);
            System.arraycopy(shared, 0, ack, 32, 32);
            return ack;
        } catch (Exception e) {
            throw new IllegalStateException("fp-setup ecdh failed", e);
        }
    }

    /** 流密钥：HKDF-SHA256(ikm=shared, salt=FP_SALT, info=FP_INFO, 32B)。 */
    public static byte[] streamKey(byte[] shared) {
        return Hkdf.derive(shared, FP_SALT.getBytes(), FP_INFO.getBytes(), 32, "SHA-256");
    }

    /** 生成一对 X25519 密钥（调试/回环用）。 */
    public static KeyPair newX25519Pair() {
        try {
            return KeyPairGenerator.getInstance("X25519").generateKeyPair();
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    public static byte[] x25519Shared(PrivateKey priv, byte[] peerPubRaw32) {
        try {
            KeyAgreement ka = KeyAgreement.getInstance("XDH");
            ka.init(priv);
            ka.doPhase(x25519Public(peerPubRaw32), true);
            return ka.generateSecret();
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
            throw new IllegalArgumentException("bad x25519 raw key", e);
        }
    }

    /** 由 32B 裸私钥构造 PKCS8 DER（X25519 固定 16B 头）。 */
    static byte[] x25519Pkcs8(byte[] raw32) {
        return concat(new byte[]{0x30, 0x2E, 0x02, 0x01, 0x00, 0x30, 0x05, 0x06, 0x03, 0x2B,
                0x65, 0x6E, 0x04, 0x22, 0x04, 0x20}, raw32);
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

    private static byte[] hex(String s) {
        return HexFormat.parseHex(s);
    }

    /** 轻量 hex（同 HexFormat，避免导入歧义）。 */
    private static final class HexFormat {
        static byte[] parseHex(String s) {
            s = s.replaceAll("\\s+", "");
            byte[] out = new byte[s.length() / 2];
            for (int i = 0; i < out.length; i++) {
                out[i] = (byte) Integer.parseInt(s.substring(i * 2, i * 2 + 2), 16);
            }
            return out;
        }
    }
}
