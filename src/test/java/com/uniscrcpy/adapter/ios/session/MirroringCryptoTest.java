package com.uniscrcpy.adapter.ios.session;

import org.junit.jupiter.api.Test;

import javax.crypto.Cipher;
import javax.crypto.spec.IvParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Random;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * Mirroring CTR 语义回归：keystream 跨包连续、不按包重置、包间不对齐块边界。
 *
 * <p>2026-11-29 真机实锤（run-20261129-082026）：IDR 13437B（%16=13）之后的 10 个非 IDR 包，
 * 仅「连续 keystream」可全部解析为合法 AVCC 链；「每包重置到 IV」与「每包对齐块边界」
 * 均只解得出首包。</p>
 */
class MirroringCryptoTest {

    private static final byte[] AESKEY = {
        0x05, (byte) 0x9a, (byte) 0xde, (byte) 0xda, 0x39, (byte) 0xa3, (byte) 0xf4, (byte) 0xf2,
        (byte) 0xab, 0x00, 0x72, (byte) 0xbe, 0x70, 0x53, (byte) 0x82, 0x75};

    @Test
    void keystreamIsContinuousAcrossPackets() throws Exception {
        // 真机 streamConnectionID 超 Long.MAX，按无符号十进制派生
        long scid = Long.parseUnsignedLong("1300978827003055827");
        MirroringCrypto crypto = MirroringCrypto.fromAudioKey(AESKEY, scid);
        MirroringCrypto reference = MirroringCrypto.fromAudioKey(AESKEY, scid);

        // 模拟发送端：对「拼接后的明文流」做一次 CTR，再按真机包长切分（13 余数 → 包间不对齐）
        Random rnd = new Random(42);
        int[] sizes = {13437, 1444, 5570, 2530, 2235, 3485, 4106, 4272, 3405, 2957, 2755, 16, 1, 17, 31};
        byte[][] plain = new byte[sizes.length][];
        int total = 0;
        for (int i = 0; i < sizes.length; i++) {
            plain[i] = new byte[sizes[i]];
            rnd.nextBytes(plain[i]);
            total += sizes[i];
        }
        byte[] stream = new byte[total];
        int off = 0;
        for (byte[] p : plain) {
            System.arraycopy(p, 0, stream, off, p.length);
            off += p.length;
        }
        byte[] cipherStream = reference.decryptPacket(stream);
        assertFalse(java.util.Arrays.equals(stream, cipherStream));

        // 逐包解密 == 对拼接流整体解密
        long expectOffset = 0;
        for (int i = 0; i < sizes.length; i++) {
            byte[] cipher = java.util.Arrays.copyOfRange(cipherStream, (int) expectOffset, (int) (expectOffset + sizes[i]));
            byte[] got = crypto.decryptPacket(cipher);
            assertArrayEquals(plain[i], got, "packet #" + i + " (" + sizes[i] + "B) mismatch");
            expectOffset += sizes[i];
            assertEquals(expectOffset, crypto.streamOffset());
        }
    }

    @Test
    void perPacketResetWouldOnlyDecryptFirstPacket() throws Exception {
        // 反例固化：同样的密钥/IV，若每包重置到 IV（旧实现），第 2 包起必错——这就是
        // 真机日志里「解密不可用: AVCC 链解析失败 off=4」的根因。
        byte[] key = sha512First16("AirPlayStreamKey" + Long.toUnsignedString(7L), AESKEY);
        byte[] iv = sha512First16("AirPlayStreamIV" + Long.toUnsignedString(7L), AESKEY);
        byte[] p1 = new byte[13];
        byte[] p2 = new byte[32];
        new Random(1).nextBytes(p1);
        new Random(2).nextBytes(p2);

        Cipher enc = Cipher.getInstance("AES/CTR/NoPadding");
        enc.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(key, "AES"), new IvParameterSpec(iv));
        byte[] c1 = enc.update(p1);
        byte[] c2 = enc.update(p2);

        MirroringCrypto crypto = MirroringCrypto.fromAudioKey(AESKEY, 7L);
        assertArrayEquals(p1, crypto.decryptPacket(c1));
        assertArrayEquals(p2, crypto.decryptPacket(c2));

        Cipher reset = Cipher.getInstance("AES/CTR/NoPadding");
        reset.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(key, "AES"), new IvParameterSpec(iv));
        assertArrayEquals(p1, reset.doFinal(c1));
        assertFalse(java.util.Arrays.equals(p2, reset.doFinal(c2)));
    }

    @Test
    void rejectsBadKeyLength() {
        assertThrows(IllegalArgumentException.class, () -> MirroringCrypto.fromAudioKey(new byte[15], 1L));
        assertThrows(IllegalArgumentException.class, () -> MirroringCrypto.hashWithEcdh(null, new byte[32]));
    }

    @Test
    void hashWithEcdhIsSha512OfConcatenation() throws Exception {
        byte[] ecdh = "0123456789abcdef0123456789abcdef".getBytes(StandardCharsets.US_ASCII);
        MessageDigest md = MessageDigest.getInstance("SHA-512");
        md.update(AESKEY);
        md.update(ecdh);
        assertArrayEquals(java.util.Arrays.copyOf(md.digest(), 16), MirroringCrypto.hashWithEcdh(AESKEY, ecdh));
        // 无 ecdh 时原样
        assertArrayEquals(AESKEY, MirroringCrypto.hashWithEcdh(AESKEY, null));
        assertArrayEquals(AESKEY, MirroringCrypto.hashWithEcdh(AESKEY, new byte[31]));
    }

    private static byte[] sha512First16(String prefix, byte[] k) throws Exception {
        MessageDigest md = MessageDigest.getInstance("SHA-512");
        md.update(prefix.getBytes(StandardCharsets.US_ASCII));
        md.update(k);
        return java.util.Arrays.copyOf(md.digest(), 16);
    }
}
