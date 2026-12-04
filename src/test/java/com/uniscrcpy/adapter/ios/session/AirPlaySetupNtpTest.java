package com.uniscrcpy.adapter.ios.session;

import com.uniscrcpy.adapter.ios.crypto.IosKeys;
import com.uniscrcpy.adapter.ios.http.AirPlayRequest;
import com.uniscrcpy.adapter.ios.http.AirPlayResponse;
import com.uniscrcpy.adapter.ios.mdns.AirPlayAdvertiser;
import com.uniscrcpy.adapter.ios.plist.BinaryPlistParser;
import com.uniscrcpy.adapter.ios.plist.BinaryPlistWriter;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * RTSP SETUP 分支 + NTP 时钟同步客户端（真机抓包 2026-11-29 回归）。
 *
 * <p>背景：真机 SETUP1 请求（夹具 setup1-iphone.bin）timingPort=53118（0xCFD6），bplist
 * 补码解析为 -12418，旧实现直接 new InetSocketAddress(-12418) 抛 "port out of range"，
 * NTP 客户端从未真正发出过请求。另：请求无 streams，旧实现却回 streams 并合并 info
 * 字典，偏离 UxPlay 已知可行行为。</p>
 */
class AirPlaySetupNtpTest {

    @Test
    void setup1_realIPhoneBytes_unsignedTimingPort_minimalResponse_startsNtp() throws Exception {
        byte[] body = getClass().getResourceAsStream("/ios/setup1-iphone.bin").readAllBytes();
        // 夹具自检：确实是真机的 53118（补码下为负）
        assertThat(((Number) BinaryPlistParser.parseDict(body).get("timingPort")).longValue())
                .isEqualTo(-12418);

        IosKeys keys = IosKeys.ephemeral();
        AirPlayUdpPorts ports = new AirPlayUdpPorts();
        AtomicInteger startedWith = new AtomicInteger(-1);
        AirPlaySessionHandler handler = newHandler(keys, ports, startedWith::set);
        try {
            AirPlayResponse resp = handler.handle(request("SETUP", "rtsp://[fe80::1]/9519333641344533832",
                    "RTSP/1.0", 4, body));

            assertThat(resp.status()).isEqualTo(200);
            // 关键：timingPort 按无符号 16 位解释，NTP 客户端拿到的是 53118 而不是 -12418
            assertThat(startedWith.get()).isEqualTo(53118);
            assertThat(handler.streamConnectionId()).isEqualTo(Long.parseUnsignedLong("9519333641344533832"));
            assertThat(handler.ekey()).hasSize(72);
            assertThat(handler.eiv()).hasSize(16);

            // 响应严格对齐 UxPlay：只有 timingPort + eventPort(0)，没有 streams，不合并 info
            Map<String, Object> dict = BinaryPlistParser.parseDict(resp.body());
            assertThat(dict.keySet()).containsExactly("timingPort", "eventPort");
            // 端口在线上是 2 字节补码（iPhone 自己的 53118 亦然），读方按 uint16 解释
            assertThat(u16(dict.get("timingPort"))).isEqualTo(ports.timingUdpPort());
            assertThat(((Number) dict.get("eventPort")).longValue()).isZero();
            // RTSP 协议行跟随请求 + CSeq 回显
            assertThat(resp.protocol()).isEqualTo("RTSP/1.0");
        } finally {
            ports.close();
        }
    }

    @Test
    void setup2_streams_echoMirrorPortAndConnectionId() throws Exception {
        IosKeys keys = IosKeys.ephemeral();
        AirPlayUdpPorts ports = new AirPlayUdpPorts();
        AtomicInteger ntpStarts = new AtomicInteger();
        AirPlaySessionHandler handler = newHandler(keys, ports, p -> ntpStarts.incrementAndGet());
        try {
            Map<String, Object> stream110 = new java.util.LinkedHashMap<>();
            stream110.put("streamConnectionID", Long.parseUnsignedLong("11833644240746988519"));
            stream110.put("type", 110L);
            Map<String, Object> req = new java.util.LinkedHashMap<>();
            req.put("ekey", new byte[72]);
            req.put("eiv", new byte[16]);
            req.put("streams", List.of(stream110));
            AirPlayResponse resp = handler.handle(request("SETUP", "rtsp://[fe80::1]/1", "RTSP/1.0", 5,
                    new BinaryPlistWriter().write(req)));

            Map<String, Object> dict = BinaryPlistParser.parseDict(resp.body());
            assertThat(dict.keySet()).containsExactly("timingPort", "eventPort", "streams");
            @SuppressWarnings("unchecked")
            List<Map<String, Object>> streams = (List<Map<String, Object>>) dict.get("streams");
            assertThat(streams).hasSize(1);
            assertThat(u16(streams.get(0).get("type"))).isEqualTo(110);
            assertThat(u16(streams.get(0).get("dataPort"))).isEqualTo(ports.mirrorTcpPort());
            // streamConnectionID 来自 stream 条目
            assertThat(handler.streamConnectionId()).isEqualTo(Long.parseUnsignedLong("11833644240746988519"));
            // 本用例未带 timingPort：不应启动 NTP
            assertThat(ntpStarts.get()).isZero();
        } finally {
            ports.close();
        }
    }

    @Test
    void ntpClient_sendsUxplayRequestAndParsesResponse() throws Exception {
        try (DatagramSocket fakeTiming = new DatagramSocket(new InetSocketAddress("127.0.0.1", 0));
             DatagramSocket local = new DatagramSocket(new InetSocketAddress("127.0.0.1", 0))) {
            fakeTiming.setSoTimeout(3000);
            List<byte[]> seen = new CopyOnWriteArrayList<>();
            Thread server = new Thread(() -> {
                try {
                    while (true) {
                        byte[] buf = new byte[64];
                        DatagramPacket p = new DatagramPacket(buf, buf.length);
                        fakeTiming.receive(p);
                        seen.add(java.util.Arrays.copyOf(buf, p.getLength()));
                        byte[] r = java.util.Arrays.copyOf(buf, 32);
                        long now = 0xEB0000000L << 32 | 0x40000000L; // iPhone 时钟（1900 纪元）
                        putLongBe(r, 8, getLongBe(buf, 24));          // t1 回显
                        putLongBe(r, 16, now);                        // t2
                        putLongBe(r, 24, now + 0x100000L);            // t3
                        fakeTiming.send(new DatagramPacket(r, r.length, p.getSocketAddress()));
                    }
                } catch (IOException ignored) {
                    // 关闭即退出
                }
            }, "fake-iphone-timing");
            server.setDaemon(true);
            server.start();

            List<String> logs = new ArrayList<>();
            AirPlayNtpClient client = new AirPlayNtpClient(local,
                    new InetSocketAddress("127.0.0.1", fakeTiming.getLocalPort()), logs::add);
            client.start();
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(3);
            while (client.received() < 2 && System.nanoTime() < deadline) {
                Thread.sleep(20);
            }
            client.close();

            assertThat(seen).isNotEmpty();
            byte[] first = seen.get(0);
            assertThat(first).hasSize(32);
            // UxPlay 请求格式：80 d2 00 07 + 零 + 发送时刻 Q32.32 @24
            assertThat(first[0] & 0xFF).isEqualTo(0x80);
            assertThat(first[1] & 0xFF).isEqualTo(0xD2);
            assertThat(first[2] & 0xFF).isZero();
            assertThat(first[3] & 0xFF).isEqualTo(0x07);
            assertThat(first[24] | first[25] | first[26] | first[27]).isNotZero();
            // 首包 client_ref/t4 为零，第二个包回填上一响应的 t3
            if (seen.size() >= 2) {
                assertThat(getLongBe(seen.get(1), 8)).isEqualTo(0xEB0000000L << 32 | 0x40000000L + 0x100000L);
            }
            assertThat(client.isClientTimeReceived()).isTrue();
            assertThat(client.received()).isGreaterThanOrEqualTo(2);
            assertThat(logs).anyMatch(s -> s.contains("NTP 响应 #1"));
        }
    }

    @Test
    void getParameter_volume_returnsTextParameters_jackStatusHeader() throws Exception {
        AirPlayUdpPorts ports = new AirPlayUdpPorts();
        AirPlaySessionHandler handler = newHandler(IosKeys.ephemeral(), ports, p -> { });
        try {
            AirPlayResponse resp = handler.handle(raw("GET_PARAMETER rtsp://[fe80::1]/1 RTSP/1.0\r\n"
                    + "Content-Length: 8\r\nContent-Type: text/parameters\r\nCSeq: 6\r\n\r\nvolume\r\n"));
            assertThat(resp.status()).isEqualTo(200);
            assertThat(resp.header("Content-Type")).isEqualTo("text/parameters");
            assertThat(new String(resp.body(), StandardCharsets.US_ASCII)).isEqualTo("volume:  0.000000\r\n");
            assertThat(resp.header("CSeq")).isEqualTo("6");
            assertThat(resp.header("Audio-Jack-Status")).isEqualTo("connected; type=digital");
            assertThat(resp.protocol()).isEqualTo("RTSP/1.0");
            // RECORD 用 analog 且带 Audio-Latency
            AirPlayResponse rec = handler.handle(raw("RECORD rtsp://[fe80::1]/1 RTSP/1.0\r\nCSeq: 7\r\n\r\n"));
            assertThat(rec.header("Audio-Jack-Status")).isEqualTo("connected; type=analog");
            assertThat(rec.header("Audio-Latency")).isEqualTo("11025");
        } finally {
            ports.close();
        }
    }

    @Test
    void info_fullDict_hasDisplaysAndAudioFormats() throws Exception {
        AirPlayUdpPorts ports = new AirPlayUdpPorts();
        AirPlaySessionHandler handler = newHandler(IosKeys.ephemeral(), ports, p -> { });
        handler.setDisplay(1280, 720, 60);
        try {
            AirPlayResponse resp = handler.handle(raw("GET /info RTSP/1.0\r\nCSeq: 5\r\n\r\n"));
            Map<String, Object> dict = BinaryPlistParser.parseDict(resp.body());
            assertThat(dict).containsKeys("deviceID", "pk", "features", "name", "pi", "vv", "statusFlags",
                    "initialVolume", "audioLatencies", "audioFormats", "displays", "model");
            @SuppressWarnings("unchecked")
            List<Map<String, Object>> displays = (List<Map<String, Object>>) dict.get("displays");
            assertThat(((Number) displays.get(0).get("width")).longValue()).isEqualTo(1280L);
            assertThat(((Number) displays.get(0).get("height")).longValue()).isEqualTo(720L);
            assertThat(((Number) displays.get(0).get("maxFPS")).longValue()).isEqualTo(60L);
            assertThat((double) displays.get(0).get("refreshRate")).isCloseTo(1.0 / 60, org.assertj.core.data.Offset.offset(1e-9));
        } finally {
            ports.close();
        }
    }

    @Test
    void mirrorHeader_realIPhoneBytes_isLittleEndian() throws Exception {
        byte[] h = getClass().getResourceAsStream("/ios/mirror-header1-iphone.bin").readAllBytes();
        assertThat(h).hasSize(128);
        // 真机首包：SPS+PPS，payload 37B（大端读会得到 620756992 → 旧实现 "size insane"）
        assertThat(MirroringStreamParser.payloadSize(h)).isEqualTo(37);
        assertThat(MirroringStreamParser.packetType(h)).isEqualTo(MirroringStreamParser.PKT_SPS_PPS_PLAIN);
        assertThat(MirroringStreamParser.option(h)).isEqualTo(0x1601);
        assertThat(MirroringStreamParser.timestampRaw(h)).isEqualTo(0x000016785d872b02L);
        // [16:128] 图像尺寸数据：小端 float（[16]=500.0 [20]=1080.0，[52]=705.0）
        assertThat(Float.intBitsToFloat(le32(h, 16))).isEqualTo(500.0f);
        assertThat(Float.intBitsToFloat(le32(h, 20))).isEqualTo(1080.0f);
    }

    private static int le32(byte[] b, int off) {
        return (b[off] & 0xFF) | ((b[off + 1] & 0xFF) << 8) | ((b[off + 2] & 0xFF) << 16)
                | ((b[off + 3] & 0xFF) << 24);
    }

    private static AirPlayRequest raw(String s) throws IOException {
        return AirPlayRequest.read(new ByteArrayInputStream(s.getBytes(StandardCharsets.US_ASCII)));
    }

    private static AirPlaySessionHandler newHandler(IosKeys keys, AirPlayUdpPorts ports,
                                                    java.util.function.IntConsumer ntpStarter) {
        AirPlayAdvertiser advertiser = new AirPlayAdvertiser("uniscrcpy-test", "64E3ED05804F", 7100,
                java.util.Base64.getEncoder().encodeToString(keys.publicKeyRaw()),
                "uniscrcpy-test.local.", new byte[]{(byte) 192, (byte) 168, 1, 30});
        AirPlaySessionHandler.VideoStreamListener noop = new AirPlaySessionHandler.VideoStreamListener() {
            @Override
            public void onStreamReady() {
            }

            @Override
            public void onVideo(byte[] annexB) {
            }

            @Override
            public void onStreamEnded() {
            }
        };
        return new AirPlaySessionHandler(keys, (k, pk) -> { }, k -> null, "uniscrcpy-test", advertiser,
                new MirroringStreamParser(false), noop, ports, ntpStarter::accept);
    }

    private static AirPlayRequest request(String method, String uri, String protocol, int cseq,
                                          byte[] body) throws IOException {
        String head = method + " " + uri + " " + protocol + "\r\n"
                + "CSeq: " + cseq + "\r\n"
                + "Content-Type: application/x-apple-binary-plist\r\n"
                + "Content-Length: " + body.length + "\r\n\r\n";
        byte[] all = java.util.Arrays.copyOf(head.getBytes(StandardCharsets.US_ASCII),
                head.length() + body.length);
        System.arraycopy(body, 0, all, head.length(), body.length);
        return AirPlayRequest.read(new ByteArrayInputStream(all));
    }

    private static int u16(Object v) {
        return (int) (((Number) v).longValue() & 0xFFFFL);
    }

    private static void putLongBe(byte[] b, int off, long v) {
        for (int i = 0; i < 8; i++) {
            b[off + i] = (byte) (v >>> (56 - 8 * i));
        }
    }

    private static long getLongBe(byte[] b, int off) {
        long v = 0;
        for (int i = 0; i < 8; i++) {
            v = (v << 8) | (b[off + i] & 0xFFL);
        }
        return v;
    }
}
