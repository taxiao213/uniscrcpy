package com.uniscrcpy.adapter.ios.session;

import com.uniscrcpy.adapter.ios.crypto.IosKeys;
import com.uniscrcpy.adapter.ios.pair.PairVerifyHandler;
import com.uniscrcpy.adapter.ios.pair.SrpTestClient;

import javax.crypto.Cipher;
import javax.crypto.KeyAgreement;
import javax.crypto.spec.IvParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.Socket;
import java.security.KeyFactory;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.MessageDigest;
import java.security.PrivateKey;
import java.security.Signature;
import java.security.spec.X509EncodedKeySpec;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * AirPlay 接收端全链路回环（真机裸二进制协议，2026-11-29 抓包实锤）：
 * 伪 iPhone（裸 socket）驱动 pair-setup(32B↔32B) → pair-verify M1(68B→96B) /
 * M2(68B→200) → fp-setup(16B→142B FPLY) → /stream 升级 → 视频帧（128B 头分帧）。
 * 全程真实 TCP，最终 FrameSink 收到 Annex B H.264。
 */
class AirPlayLoopbackE2eTest {

    private static final int PORT = 47191; // 回环专用端口

    @Test
    void fullSession_deliversVideoFrames() throws Exception {
        IosKeys receiverKeys = IosKeys.ephemeral();
        KeyPair senderEd = SrpTestClient.ed25519KeyPair();
        PrivateKey senderPriv = senderEd.getPrivate();
        byte[] senderLtpk = raw32(senderEd.getPublic());

        ConcurrentLinkedQueue<byte[]> frames = new ConcurrentLinkedQueue<>();
        CountDownLatch ready = new CountDownLatch(1);
        CountDownLatch ended = new CountDownLatch(1);
        List<String> events = new ArrayList<>();

        MirroringStreamParser parser = new MirroringStreamParser(false); // 回环：未加密明文包
        com.uniscrcpy.adapter.ios.mdns.AirPlayAdvertiser advertiser =
                new com.uniscrcpy.adapter.ios.mdns.AirPlayAdvertiser("uniscrcpy-loopback",
                        "64E3ED05804F", PORT,
                        java.util.Base64.getEncoder().encodeToString(receiverKeys.publicKeyRaw()),
                        "uniscrcpy-loopback.local.", new byte[]{(byte) 192, (byte) 168, 1, 30});
        com.uniscrcpy.adapter.ios.session.AirPlayUdpPorts udpPorts =
                new com.uniscrcpy.adapter.ios.session.AirPlayUdpPorts();
        AirPlayReceiverService service = new AirPlayReceiverService(PORT, receiverKeys,
                "uniscrcpy-loopback", advertiser, parser,                new AirPlayReceiverService.Listener() {
                    @Override
                    public void onSenderConnected(String remote) {
                        events.add("connected:" + remote);
                    }

                    @Override
                    public void onStreamReady(String remote) {
                        ready.countDown();
                    }

                    @Override
                    public void onVideo(String remote, byte[] annexB) {
                        frames.offer(annexB);
                    }

                    @Override
                    public void onStreamEnded(String remote) {
                        ended.countDown();
                    }

                    @Override
                    public void onSenderDisconnected(String remote) {
                        events.add("disconnected");
                    }
                });
        service.start();

        try (Socket sock = new Socket("127.0.0.1", PORT)) {
            sock.setTcpNoDelay(true);
            InputStream in = sock.getInputStream();
            OutputStream out = sock.getOutputStream();

            // —— pair-setup（真机协议：32B 客户端 Ed25519 公钥 → 32B 接收端公钥）——
            byte[] setupResp = post(in, out, "/pair-setup", senderLtpk);
            assertThat(setupResp).hasSize(32);
            assertThat(setupResp).isEqualTo(receiverKeys.publicKeyRaw());

            // —— pair-verify（真机协议：M1 68B → 96B，M2 68B → 200 无 body）——
            KeyPair clientX = KeyPairGenerator.getInstance("X25519").generateKeyPair();
            byte[] clientXRaw = raw32(clientX.getPublic());
            byte[] m1 = new byte[68];
            m1[0] = 1;
            System.arraycopy(clientXRaw, 0, m1, 4, 32);
            System.arraycopy(senderLtpk, 0, m1, 36, 32);
            byte[] vResp = post(in, out, "/pair-verify", m1);
            assertThat(vResp).hasSize(96);
            byte[] serverX = java.util.Arrays.copyOf(vResp, 32);
            byte[] encSig = java.util.Arrays.copyOfRange(vResp, 32, 96);

            // 客户端侧解密并校验服务端签名（serverX || clientX）
            KeyAgreement ka = KeyAgreement.getInstance("XDH");
            ka.init(clientX.getPrivate());
            ka.doPhase(x25519Public(serverX), true);
            byte[] shared = ka.generateSecret();
            byte[] key = sha512First16("Pair-Verify-AES-Key".getBytes(), shared);
            byte[] iv = sha512First16("Pair-Verify-AES-IV".getBytes(), shared);
            byte[] plainSig = freshCtr(key, iv, encSig); // M1 响应 = fresh keystream（无 fake round）
            assertThat(IosKeys.verifyWith(IosKeys.publicFromRaw32(setupResp),
                    concat(serverX, clientXRaw), plainSig)).isTrue();

            // M2：客户端签名 (clientX || serverX)，fake-round CTR 加密
            byte[] clientSig = sign(concat(clientXRaw, serverX), senderPriv);
            byte[] encClientSig = uxplayStyleClientEncrypt(key, iv, clientSig);
            byte[] m2 = new byte[68];
            m2[0] = 0;
            System.arraycopy(encClientSig, 0, m2, 4, 64);
            assertThat(post(in, out, "/pair-verify", m2)).isEmpty();

            // —— fp-setup（裸二进制 16B：FPLY 头 + type=3 + mode=0）→ 142B FPLY 静态应答 ——
            byte[] fpReq = new byte[16];
            fpReq[0] = 0x46; fpReq[1] = 0x50; fpReq[2] = 0x4C; fpReq[3] = 0x59; // FPLY
            fpReq[4] = 0x03;
            fpReq[14] = 0x00;
            byte[] fpRespBody = post(in, out, "/fp-setup", fpReq);
            assertThat(fpRespBody).hasSize(142);
            assertThat(new String(fpRespBody, 0, 4, java.nio.charset.StandardCharsets.US_ASCII))
                    .isEqualTo("FPLY");
            assertThat(fpRespBody[13]).isEqualTo((byte) 0x00); // mode 回显

            // —— /stream 升级 + 视频流（128B 头 + AVCC 链）——
            post(in, out, "/stream", new byte[0]);
            assertThat(ready.await(2, TimeUnit.SECONDS)).isTrue();
            sendStream(out, annexBWrap(0x67, new byte[]{0x11, 0x22}));
            sendStream(out, annexBWrap(0x41, new byte[]{0x33}));
            sendStream(out, streamReport());

            long deadline = System.currentTimeMillis() + 3000;
            while (frames.size() < 2 && System.currentTimeMillis() < deadline) {
                Thread.sleep(20);
            }
            assertThat(frames).hasSize(2);
            byte[] f0 = frames.poll();
            byte[] f1 = frames.poll();
            assertThat(f0).startsWith(new byte[]{0, 0, 0, 1, (byte) 0x67});
            assertThat(f1).startsWith(new byte[]{0, 0, 0, 1, (byte) 0x41});

            sock.close();
            assertThat(ended.await(2, TimeUnit.SECONDS)).isTrue();
        } finally {
            service.close();
        }
    }

    // —— HTTP/流工具 ——

    private static byte[] post(InputStream in, OutputStream out, String path, byte[] body)
            throws Exception {
        StringBuilder head = new StringBuilder("POST " + path + " HTTP/1.1\r\n");
        head.append("Content-Length: ").append(body.length).append("\r\n\r\n");
        out.write(head.toString().getBytes());
        out.write(body);
        out.flush();
        return readResponseBody(in);
    }

    private static byte[] readResponseBody(InputStream in) throws Exception {
        int contentLength = -1;
        StringBuilder header = new StringBuilder();
        while (true) {
            String line = readLine(in);
            if (line == null || line.isBlank()) {
                break;
            }
            header.append(line).append('\n');
            String lower = line.toLowerCase();
            if (lower.startsWith("content-length:")) {
                contentLength = Integer.parseInt(line.substring(15).trim());
            }
        }
        if (contentLength <= 0) {
            return new byte[0];
        }
        byte[] body = new byte[contentLength];
        int off = 0;
        while (off < contentLength) {
            int n = in.read(body, off, contentLength - off);
            if (n < 0) {
                throw new IllegalStateException("body truncated");
            }
            off += n;
        }
        return body;
    }

    private static String readLine(InputStream in) throws Exception {
        ByteArrayOutputStream buf = new ByteArrayOutputStream();
        int c;
        while ((c = in.read()) >= 0 && c != '\n') {
            buf.write(c);
        }
        String s = buf.toString();
        return s.endsWith("\r") ? s.substring(0, s.length() - 1) : s;
    }

    /**
     * 真实分帧（2026-11-29 真机实锤）：128B 头（[0:4]=<strong>LE32</strong> payload size、
     * [4]=0x01 未加密、[5]=flags、[6:8]=0x1601、[8:16]=<strong>LE64</strong> 时间戳）+ AVCC 链。
     */
    private static byte[] annexBWrap(int naluType, byte[] payload) throws Exception {
        ByteArrayOutputStream nalu = new ByteArrayOutputStream();
        nalu.write(naluType);
        nalu.write(payload, 0, payload.length);
        ByteArrayOutputStream avcc = new ByteArrayOutputStream();
        writeInt32(avcc, nalu.size()); // AVCC NAL 长度：大端
        avcc.write(nalu.toByteArray(), 0, nalu.size());

        ByteArrayOutputStream hdr = new ByteArrayOutputStream();
        writeInt32LE(hdr, avcc.size());
        hdr.write(MirroringStreamParser.PKT_SPS_PPS_PLAIN);
        hdr.write(0x00);
        hdr.write(0x16);
        hdr.write(0x01);
        long ntp = System.currentTimeMillis() * 1_000_000L;
        for (int i = 0; i < 8; i++) {
            hdr.write((int) ((ntp >>> (i * 8)) & 0xFF));
        }
        while (hdr.size() < 128) {
            hdr.write(0);
        }
        ByteArrayOutputStream pkt = new ByteArrayOutputStream();
        pkt.write(hdr.toByteArray(), 0, 128);
        pkt.write(avcc.toByteArray(), 0, avcc.size());
        return pkt.toByteArray();
    }

    private static byte[] streamReport() {
        ByteArrayOutputStream pkt = new ByteArrayOutputStream();
        writeInt32LE(pkt, 0);
        pkt.write(MirroringStreamParser.PKT_STREAM_REPORT);
        for (int i = 0; i < 15; i++) {
            pkt.write(0);
        }
        return pkt.toByteArray();
    }

    private static void writeInt32LE(ByteArrayOutputStream out, int v) {
        out.write(v & 0xFF);
        out.write((v >>> 8) & 0xFF);
        out.write((v >>> 16) & 0xFF);
        out.write((v >>> 24) & 0xFF);
    }

    private static void sendStream(OutputStream out, byte[] packet) throws Exception {
        out.write(packet);
        out.flush();
    }

    private static void writeInt32(ByteArrayOutputStream out, int v) {
        out.write((v >>> 24) & 0xFF);
        out.write((v >>> 16) & 0xFF);
        out.write((v >>> 8) & 0xFF);
        out.write(v & 0xFF);
    }

    // —— 客户端侧加密工具（与接收端 UxPlay 语义同源） ——

    private static byte[] freshCtr(byte[] key, byte[] iv, byte[] data) throws Exception {
        Cipher c = Cipher.getInstance("AES/CTR/NoPadding");
        c.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(key, "AES"), new IvParameterSpec(iv));
        return c.doFinal(data);
    }

    private static byte[] uxplayStyleClientEncrypt(byte[] key, byte[] iv, byte[] data64)
            throws Exception {
        Cipher c = Cipher.getInstance("AES/CTR/NoPadding");
        c.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(key, "AES"), new IvParameterSpec(iv));
        c.update(new byte[64]); // fake round
        return c.doFinal(data64);
    }

    private static byte[] sha512First16(byte[] prefix, byte[] secret) throws Exception {
        MessageDigest md = MessageDigest.getInstance("SHA-512");
        md.update(prefix);
        md.update(secret);
        byte[] full = md.digest();
        byte[] out = new byte[16];
        System.arraycopy(full, 0, out, 0, 16);
        return out;
    }

    private static java.security.PublicKey x25519Public(byte[] raw32) throws Exception {
        byte[] prefix = {0x30, 0x2A, 0x30, 0x05, 0x06, 0x03, 0x2B, 0x65, 0x6E, 0x03, 0x21, 0x00};
        byte[] der = new byte[prefix.length + 32];
        System.arraycopy(prefix, 0, der, 0, prefix.length);
        System.arraycopy(raw32, 0, der, prefix.length, 32);
        return KeyFactory.getInstance("XDH").generatePublic(new X509EncodedKeySpec(der));
    }

    private static byte[] sign(byte[] data, PrivateKey key) throws Exception {
        Signature sig = Signature.getInstance("Ed25519");
        sig.initSign(key);
        sig.update(data);
        return sig.sign();
    }

    private static byte[] concat(byte[] a, byte[] b) {
        byte[] out = new byte[a.length + b.length];
        System.arraycopy(a, 0, out, 0, a.length);
        System.arraycopy(b, 0, out, a.length, b.length);
        return out;
    }

    private static byte[] raw32(java.security.Key key) {
        byte[] der = key.getEncoded();
        byte[] out = new byte[32];
        System.arraycopy(der, der.length - 32, out, 0, 32);
        return out;
    }
}
