package com.uniscrcpy.adapter.ios.session;

import javax.crypto.Cipher;
import javax.crypto.spec.IvParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import java.security.MessageDigest;

/**
 * AirPlay Mirroring 视频流解密（AES-128-CTR，校准点 #2）。
 *
 * <p>协议事实（UxPlay mirror_buffer.c 协议行为分析，社区公开共识，非代码引用）：
 * 密钥不直接下发，由 RTSP SETUP 的 16B aeskey（72B ekey 经 FairPlay 解出，配对成立时
 * 再与 pairing ECDH secret 做 SHA256 哈希）+ streamConnectionID（SETUP URL/参数）
 * 派生：</p>
 * <pre>
 * key = SHA512("AirPlayStreamKey" + streamConnectionID(十进制) + aeskey)[:16]
 * iv  = SHA512("AirPlayStreamIV"  + streamConnectionID(十进制) + aeskey)[:16]
 * </pre>
 * <p><strong>keystream 跨包连续</strong>：一条镜像连接上的所有 type 0x00（加密视频 VCL）包
 * 按到达顺序共用同一条 CTR keystream——计数器不重置、包与包之间<strong>不对齐</strong> 16 字节块，
 * 上一包末尾不足一块的 keystream 余量由下一包开头继续消耗（UxPlay mirror_buffer.c 的
 * nextDecryptCount/og 语义；其 aes_ctr_decrypt 不更新 block_offset，故
 * aes_ctr_start_fresh_block 在该路径上是空操作）。真机实锤：IDR 包 13437B（%16=13）按包首
 * 重置可解，紧随其后的 1444B 包按包首重置则 AVCC 首个 NAL 长度字段错位。</p>
 *
 * <p>⚠️ 实例有状态且非线程安全：一条镜像连接对应一个实例，由单个读线程顺序调用。</p>
 *
 * <p>密钥链（ekey → aeskey → videoKeyBase）见 {@link AirPlaySessionHandler}；playfair 经
 * {@code PlayfairNative} 以独立原生库提供，项目内不含其源码。</p>
 *
 * @Author: taxiao
 * Github: https://github.com/taxiao213
 */
public final class MirroringCrypto {

    private static final String STREAM_KEY_PREFIX = "AirPlayStreamKey";
    private static final String STREAM_IV_PREFIX = "AirPlayStreamIV";

    private final byte[] key;
    private final byte[] iv;

    /**
     * ⚠️ 派生哈希 = SHA-512（UxPlay crypto.c sha 模块实锤 EVP_sha512；曾误用 SHA-256）。
     */
    public static MirroringCrypto fromAudioKey(byte[] aeskeyAudio, long streamConnectionId) {
        if (aeskeyAudio == null || aeskeyAudio.length != 16) {
            throw new IllegalArgumentException("aeskey must be 16 bytes");
        }
        // streamConnectionID 是 uint64（真机值 9519333641344533832 超过 Long.MAX_VALUE），
        // UxPlay 以 PRIu64（无符号十进制）拼入派生串
        String scid = Long.toUnsignedString(streamConnectionId);
        return new MirroringCrypto(
                sha512First16((STREAM_KEY_PREFIX + scid).getBytes(), aeskeyAudio),
                sha512First16((STREAM_IV_PREFIX + scid).getBytes(), aeskeyAudio));
    }

    /**
     * 配对成立时 aeskey 的二次哈希（UxPlay raop_handler_setup）：
     * {@code SHA512(aeskey16 ‖ ecdh_secret32)[:16]}。ecdh_secret 为 null 时原样返回
     * （发送端未做 legacy pairing 的情况）。
     */
    public static byte[] hashWithEcdh(byte[] aeskey16, byte[] ecdhSecret32) {
        if (aeskey16 == null || aeskey16.length != 16) {
            throw new IllegalArgumentException("aeskey must be 16 bytes");
        }
        if (ecdhSecret32 == null || ecdhSecret32.length != 32) {
            return aeskey16.clone();
        }
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-512");
            md.update(aeskey16);
            md.update(ecdhSecret32);
            return java.util.Arrays.copyOf(md.digest(), 16);
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private static byte[] sha512First16(byte[] prefix, byte[] aeskey) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-512");
            md.update(prefix);
            md.update(aeskey);
            byte[] full = md.digest();
            byte[] out = new byte[16];
            System.arraycopy(full, 0, out, 0, 16);
            return out;
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    /** 持久 CTR：keystream 位置跨包累积，只允许 update，禁止 doFinal（会回到 IV）。 */
    private final Cipher ctr;
    private long streamOffset;

    /**
     * 同密钥的重置副本（CTR 回到 IV）。镜像 TCP **每条连接从 IV 重新起步**：
     * iPhone 断线重连/重叠会话若共用一条 keystream，第二条连接起全部解出乱码
     * （2026-12-25 tap 取证实锤：单文件含 7 次连接，共享 parser 会话后段
     * AVCC off=4 连续失败）。每连接必须用 fresh() 实例。
     */
    public MirroringCrypto fresh() {
        return new MirroringCrypto(key, iv);
    }

    private MirroringCrypto(byte[] key, byte[] iv) {
        this.key = key.clone();
        this.iv = iv.clone();
        try {
            ctr = Cipher.getInstance("AES/CTR/NoPadding");
            ctr.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(this.key, "AES"), new IvParameterSpec(this.iv));
        } catch (Exception e) {
            throw new IllegalStateException("mirroring ctr init failed", e);
        }
    }

    /**
     * 解密一个包的 payload（密文长度 = 明文长度）。CTR 是对称运算，加解密同路径。
     * 必须对该连接上的 type 0x00 包按到达顺序逐个调用，不得跳包。
     */
    public byte[] decryptPacket(byte[] cipher) {
        try {
            byte[] out = ctr.update(cipher);
            streamOffset += cipher.length;
            return out;
        } catch (Exception e) {
            throw new IllegalStateException("mirroring ctr decrypt failed", e);
        }
    }

    /** 已消费的 keystream 字节数（所有已解密包的 payload 长度之和），诊断用。 */
    public long streamOffset() {
        return streamOffset;
    }

    /** 仅供测试。 */
    byte[] key() {
        return key.clone();
    }

    byte[] iv() {
        return iv.clone();
    }
}
