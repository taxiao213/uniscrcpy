package com.uniscrcpy.adapter.ios.crypto;

import java.math.BigInteger;
import java.security.MessageDigest;
import java.security.SecureRandom;

/**
 * SRP-6a 服务端（RFC 5054，3072-bit 组 / SHA-512）——AirPlay pair-setup 中接收端角色。
 *
 * <p>数学流程（RFC 5054 §2.6/§2.7，H = SHA-512）：</p>
 * <pre>
 *   x = H(salt | H(username | ":" | password))
 *   v = g^x mod N
 *   k = H(N | PAD(g))
 *   B = (k·v + g^b) mod N
 *   u = H(A | B)
 *   S = (A · (B − k·v))^(b + u·x) mod N
 *   K = H(S)
 *   M1 = H(H(N) XOR H(g) | H(I) | salt | A | B | K)
 *   M2 = H(A | M1 | K)
 * </pre>
 *
 * <p>N/g 为 RFC 5054 附录 A 3072-bit 组常量（g = 5）。PAD 统一为 384 字节大端补零。</p>
 *
 * @Author: taxiao
 * Github: https://github.com/taxiao213
 */
public final class Srp6a {

    /** RFC 5054 3072-bit 组素数（附录 A）。 */
    public static final BigInteger N = new BigInteger(
            "FFFFFFFFFFFFFFFFC90FDAA22168C234C4C6628B80DC1CD129024E08"
                    + "8A67CC74020BBEA63B139B22514A08798E3404DDEF9519B3CD3A431B"
                    + "302B0A6DF25F14374FE1356D6D51C245E485B576625E7EC6F44C42E9"
                    + "A637ED6B0BFF5CB6F406B7EDEE386BFB5A899FA5AE9F24117C4B1FE6"
                    + "49286651ECE45B3DC2007CB8A163BF0598DA48361C55D39A69163FA8"
                    + "FD24CF5F83655D23DCA3AD961C62F356208552BB9ED529077096966D"
                    + "670C354E4ABC9804F1746C08CA18217C32905E462E36CE3BE39E772C"
                    + "180E86039B2783A2EC07A28FB5C55DF06F4C52C9DE2BCBF695581718"
                    + "3995497CEA956AE515D2261898FA051015728E5A8AAAC42DAD331540"
                    + "7E37", 16);
    public static final BigInteger G = BigInteger.valueOf(5);
    private static final int PAD_LEN = 384;

    private final byte[] saltRaw;
    private final BigInteger v;
    private final BigInteger x;
    private final BigInteger b;
    private final BigInteger bigB;
    private BigInteger k;
    private BigInteger sharedS;
    private byte[] keyK;

    public Srp6a(byte[] salt, byte[] username, byte[] password, SecureRandom random) {
        this(salt, username, password, null, random);
    }

    /** 测试用：注入固定 b 生成确定性 golden 向量。 */
    Srp6a(byte[] salt, byte[] username, byte[] password, BigInteger fixedB, SecureRandom random) {
        this.saltRaw = salt.clone();
        this.x = hashInt(concat(salt, sha512(concat(username, new byte[]{':'}, password))));
        this.v = G.modPow(x, N);
        BigInteger bTry;
        do {
            bTry = fixedB != null ? fixedB : new BigInteger(N.bitLength(), random);
        } while (bTry.signum() == 0 || bTry.compareTo(N) >= 0);
        this.b = bTry;
        BigInteger kTry = hashInt(pad(N), pad(G));
        this.k = kTry;
        this.bigB = kTry.multiply(v).mod(N).add(G.modPow(b, N)).mod(N);
    }

    /** 服务端公钥 B（384 字节，M2 用）。 */
    public byte[] publicKeyB() {
        return pad(bigB);
    }

    /** M3：校验客户端 proof（M1），通过则返回服务端 proof（M2），失败抛 SecurityException。 */
    public byte[] verifyClientProof(byte[] aBytes, byte[] proofM1) {
        BigInteger a = unsigned(aBytes);
        if (a.signum() == 0 || a.mod(N).signum() == 0) {
            throw new SecurityException("SRP: client A invalid");
        }
        BigInteger u = hashInt(pad(a), pad(bigB));
        // RFC 5054 服务端：S = (A · v^u)^b mod N（与客户端 (B−kv)^(a+ux) 恒等）
        sharedS = a.multiply(v.modPow(u, N)).modPow(b, N);
        keyK = sha512(pad(sharedS));
        byte[] expectedM1 = clientProof(aBytes);
        if (!MessageDigest.isEqual(expectedM1, proofM1)) {
            throw new SecurityException("SRP: client proof M1 mismatch");
        }
        return serverProof(aBytes, proofM1);
    }

    /** SRP 会话密钥 K = H(S)（pair-setup 加密密钥 HKDF 的 IKM）。 */
    public byte[] sessionKey() {
        if (keyK == null) {
            throw new IllegalStateException("SRP: exchange not completed");
        }
        return keyK;
    }

    private byte[] clientProof(byte[] aBytes) {
        try {
            MessageDigest h = MessageDigest.getInstance("SHA-512");
            byte[] hn = h.digest(pad(N));
            byte[] hg = h.digest(pad(G));
            byte[] hxor = new byte[hn.length];
            for (int i = 0; i < hn.length; i++) {
                hxor[i] = (byte) (hn[i] ^ hg[i]);
            }
            MessageDigest md = MessageDigest.getInstance("SHA-512");
            md.update(hxor);
            md.update(sha512("Pair-Setup".getBytes())); // H(I)，AirPlay 固定用户名
            md.update(saltRaw);
            md.update(aBytes);
            md.update(pad(bigB));
            md.update(keyK);
            return md.digest();
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private byte[] serverProof(byte[] aBytes, byte[] proofM1) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-512");
            md.update(pad(unsigned(aBytes)));
            md.update(proofM1);
            md.update(keyK);
            return md.digest();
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

    private static BigInteger unsigned(byte[] b) {
        return new BigInteger(1, b);
    }

    private static byte[] pad(BigInteger val) {
        return pad(val.toByteArray());
    }

    /** 大端补零/截高位符号字节至 384 字节。 */
    static byte[] pad(byte[] raw) {
        byte[] out = new byte[PAD_LEN];
        int copyLen = Math.min(raw.length, PAD_LEN);
        int src = raw.length > PAD_LEN ? raw.length - PAD_LEN : 0;
        System.arraycopy(raw, src, out, PAD_LEN - copyLen, copyLen);
        return out;
    }

    static byte[] sha512(byte[] data) {
        try {
            return MessageDigest.getInstance("SHA-512").digest(data);
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private static BigInteger hashInt(byte[] data) {
        return new BigInteger(1, sha512(data));
    }

    private static BigInteger hashInt(byte[] a, byte[] bBytes) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-512");
            md.update(a);
            md.update(bBytes);
            return new BigInteger(1, md.digest());
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }
}
