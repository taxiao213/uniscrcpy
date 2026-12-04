package com.uniscrcpy.adapter.ios;

import com.uniscrcpy.adapter.ios.crypto.IosKeys;
import com.uniscrcpy.adapter.ios.http.AirPlayRequest;
import com.uniscrcpy.adapter.ios.http.AirPlayResponse;
import com.uniscrcpy.adapter.ios.mdns.AirPlayAdvertiser;
import com.uniscrcpy.adapter.ios.mdns.DnsResponder;
import com.uniscrcpy.adapter.ios.session.AirPlaySessionHandler;
import com.uniscrcpy.adapter.ios.session.MirroringStreamParser;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.NetworkInterface;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.LocalDateTime;
import java.util.Enumeration;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * iOS 真机联调 harness（烟测/抓包，对标 AndroidSmoke）：
 * <ul>
 *   <li>mDNS 宣告（_airplay/_raop，UxPlay 对齐 TXT）</li>
 *   <li>AirPlay 控制端口监听：每条连接的 c2s/s2c 原始字节落盘 + 每条请求
 *       （method/uri/headers/body 长度 + hex 头部）打印日志</li>
 *   <li>已知路径（/info /pair-setup /pair-verify /fp-setup）走正式
 *       {@link AirPlaySessionHandler} 状态机；其余（RTSP SETUP/RECORD 等）
 *       记日志后 501——先拿 ground truth 再实现</li>
 *   <li>POST /stream 且带 Upgrade: PTTH/1.0 才升级镜像流（帧落盘 video-N.h264）</li>
 * </ul>
 * 用法：
 * <pre>mvn -q compile exec:java -Dexec.mainClass=com.uniscrcpy.adapter.ios.IosSmoke
 *     -Dexec.args="--port 7000 --name uniscrcpy"</pre>
 * 捕获产物：~/uniscrcpy-ios-capture/run-&lt;ts&gt;/（connN-c2s.bin / connN-s2c.bin / connN-req-*.bin / session.log）
 *
 * @Author: taxiao
 * Github: https://github.com/taxiao213
 */
public final class IosSmoke {

    private static final Path CAPTURE_ROOT =
            Path.of(System.getProperty("user.home"), "uniscrcpy-ios-capture");

    public static void main(String[] args) throws Exception {
        int port = 7000;
        String name = "uniscrcpy";
        boolean mdns = true;
        for (int i = 0; i < args.length; i++) {
            if ("--port".equals(args[i]) && i + 1 < args.length) {
                port = Integer.parseInt(args[++i]);
            } else if ("--name".equals(args[i]) && i + 1 < args.length) {
                name = args[++i];
            } else if ("--no-mdns".equals(args[i])) {
                mdns = false;
            }
        }
        Path dir = CAPTURE_ROOT.resolve("run-" + LocalDateTime.now()
                .format(java.time.format.DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss")));
        Files.createDirectories(dir);
        final int smokePort = port;
        final String smokeName = name;
        Log log = new Log(dir.resolve("session.log"));
        log.line("=== IosSmoke 真机抓包 harness ===");
        log.line("捕获目录: " + dir);

        IosKeys identity = IosKeys.loadDefault();
        Inet4Address local = pickLocalIpv4();
        log.line("本机 IPv4: " + local + "  端口: " + port + "  名称: " + name);

        AirPlayAdvertiser advertiser = new AirPlayAdvertiser(name,
                AirPlayAdvertiser.deviceIdFromHost(local, port), port,
                AirPlayAdvertiser.b64(identity.publicKeyRaw()),
                name.toLowerCase().replaceAll("[^a-z0-9-]", "-") + ".local.",
                AirPlayAdvertiser.ipv4Bytes(local));
        for (String t : advertiser.airplayTxt()) {
            log.line("TXT(_airplay) " + t);
        }
        if (mdns) {
            DnsResponder responder = new DnsResponder(
                    q -> advertiser.answerRecords(q.contains("_airplay"), q.contains("_raop")));
            responder.start();
            responder.announce(advertiser.answerRecords(true, true));
            log.line("mDNS 应答器已启动（若 iPhone 搜不到：检查同网段/组播）");
        } else {
            log.line("mDNS 由外部 dns-sd 注册（--no-mdns）：见下方 dns-sd -R 命令");
            StringBuilder c1 = new StringBuilder("dns-sd -R \"" + name + "\" _airplay._tcp . "
                    + port + " " + String.join(" ", advertiser.airplayTxt()) + " &");
            StringBuilder c2 = new StringBuilder("dns-sd -R \"" + advertiser.deviceId()
                    + "@" + name + "\" _raop._tcp . " + port + " " + String.join(" ", advertiser.raopTxt()) + " &");
            log.line(c1.toString());
            log.line(c2.toString());
        }

        MirroringStreamParser parser = new MirroringStreamParser(true); // 真机视频包为 AES-CTR 密文
        AtomicInteger connId = new AtomicInteger(0);
        AtomicInteger videoId = new AtomicInteger(0);
        AtomicInteger mirrorId = new AtomicInteger(0);
        com.uniscrcpy.adapter.ios.session.AirPlayUdpPorts udpPorts =
                new com.uniscrcpy.adapter.ios.session.AirPlayUdpPorts();
        udpPorts.setMirrorConsumer(sock -> {
            try {
                mirrorConsume(sock, dir, log, parser, videoId, mirrorId);
            } catch (Exception e) {
                log.line("mirror 会话异常: " + e);
            }
        });
        udpPorts.startMirrorAccept();
        log.line("端口束就绪 timing=" + udpPorts.timingUdpPort() + " event=" + udpPorts.eventUdpPort()
                + " mirrorTcp=" + udpPorts.mirrorTcpPort());

        try (ServerSocket server = new ServerSocket()) {
            server.setReuseAddress(true);
            server.bind(new java.net.InetSocketAddress(port));
            log.line("AirPlay 控制端口监听中 :" + port + " —— iPhone 控制中心 → 屏幕镜像 → " + name);
            while (true) {
                Socket sock = server.accept();
                int id = connId.incrementAndGet();
                Thread t = new Thread(() -> serve(sock, id, dir, log, identity, smokeName,
                        advertiser, parser, videoId, udpPorts),
                        "ios-smoke-conn" + id);
                t.setDaemon(true);
                t.start();
            }
        }
    }

    /** mirror 流连接处理：原始字节落盘 + 128B 头分帧解析 + 前 N 包整包留存（供后续解密标定）。 */
    private static void mirrorConsume(Socket sock, Path dir, Log log,
                                      MirroringStreamParser parser, AtomicInteger videoId,
                                      AtomicInteger mirrorId) throws Exception {
        int mid = mirrorId.incrementAndGet();
        log.line("[" + mid + "] mirror 流连接进入 " + sock.getRemoteSocketAddress());
        Path mf = dir.resolve("mirror" + mid + "-c2s.bin");
        java.io.InputStream in = new java.io.FilterInputStream(sock.getInputStream()) {
            @Override
            public int read(byte[] b, int off, int len) throws IOException {
                int n = super.read(b, off, len);
                if (n > 0) {
                    new java.io.FileOutputStream(mf.toFile(), true)
                            .write(java.util.Arrays.copyOfRange(b, off, off + n));
                }
                return n;
            }
        };
        int seq = 0;
        int spsPpsSaved = 0;
        int reportCount = 0;
        int decryptCount = 0;
        byte[] lastSpsPps = null;
        int decryptOk = 0;
        int decryptFail = 0;
        long annexBytes = 0;
        // 整段 Annex B 流（SPS/PPS 明文包按到达顺序写入 + 全部解密帧），可直接 ffprobe/ffplay 验证
        java.io.OutputStream allOut = Files.newOutputStream(dir.resolve("mirror" + mid + "-video-all.h264"),
                StandardOpenOption.CREATE, StandardOpenOption.APPEND);
        try (sock; allOut) {
            while (true) {
                Object[] pkt = parser.readPacket(in);
                if (pkt == null) {
                    break;
                }
                seq++;
                int pktType = (int) pkt[0];
                byte[] payload = (byte[]) pkt[1];
                int flags = (int) pkt[3];
                String type = switch (pktType) {
                    case MirroringStreamParser.PKT_VIDEO_ENCRYPTED -> ((flags & 0x10) != 0 ? "加密IDR" : "加密VCL");
                    case MirroringStreamParser.PKT_SPS_PPS_PLAIN -> "SPS+PPS(明文)";
                    case MirroringStreamParser.PKT_STREAM_REPORT -> "stream-report";
                    default -> "0x" + Integer.toHexString(pktType);
                };
                // 加密 VCL 包按 30 包一条节流，其余逐包记录
                boolean throttled = pktType == MirroringStreamParser.PKT_VIDEO_ENCRYPTED && (seq > 5 && seq % 30 != 0);
                if (!throttled) {
                    log.line("[" + mid + "] 包#" + seq + " " + type + " payload=" + payload.length
                            + "B ts=" + Long.toHexString((long) pkt[2]));
                }
                if (seq <= 12) {
                    Files.write(dir.resolve("mirror" + mid + "-pkt" + seq + ".bin"), payload);
                }
                if (pktType == MirroringStreamParser.PKT_SPS_PPS_PLAIN) {
                    // 布局（UxPlay）：6B 头 | BE16 sps_size | SPS | 1B | BE16 pps_size | PPS | 余量
                    // 真机实锤：sps_size=18 pps_size=4 余量 4B（02000000）
                    if (payload.length >= 8) {
                        int spsSize = ((payload[6] & 0xFF) << 8) | (payload[7] & 0xFF);
                        int ppsSizeOff = 8 + spsSize + 1;
                        int ppsSize = ppsSizeOff + 2 <= payload.length
                                ? ((payload[ppsSizeOff] & 0xFF) << 8) | (payload[ppsSizeOff + 1] & 0xFF) : -1;
                        log.line("[" + mid + "]   sps_size=" + spsSize + " pps_size=" + ppsSize
                                + " 余量=" + (payload.length - spsSize - ppsSize - 11) + "B"
                                + " payload[0:32]=" + hex(payload));
                        if (ppsSize > 0 && ppsSizeOff + 2 + ppsSize <= payload.length) {
                            java.io.ByteArrayOutputStream annexB = new java.io.ByteArrayOutputStream();
                            annexB.write(new byte[]{0, 0, 0, 1});
                            annexB.write(payload, 8, spsSize);
                            annexB.write(new byte[]{0, 0, 0, 1});
                            annexB.write(payload, ppsSizeOff + 2, ppsSize);
                            lastSpsPps = annexB.toByteArray();
                            Files.write(dir.resolve("mirror" + mid + "-sps-pps-" + (++spsPpsSaved) + ".h264"),
                                    lastSpsPps);
                            allOut.write(lastSpsPps);
                            annexBytes += lastSpsPps.length;
                        }
                    }
                } else if (pktType == MirroringStreamParser.PKT_STREAM_REPORT) {
                    // UxPlay：前段是 bplist 统计，>25000B 时尾随 25kB 固定内容
                    int plistSize = payload.length > 25000 ? payload.length - 25000 : payload.length;
                    try {
                        Map<String, Object> stats = com.uniscrcpy.adapter.ios.plist.BinaryPlistParser
                                .parseDict(java.util.Arrays.copyOf(payload, plistSize));
                        if (reportCount++ % 10 == 0) {
                            log.line("[" + mid + "]   客户端统计 " + stats);
                        }
                        if (reportCount == 1) {
                            Files.write(dir.resolve("mirror" + mid + "-report.plist"),
                                    java.util.Arrays.copyOf(payload, plistSize));
                        }
                    } catch (RuntimeException e) {
                        log.line("[" + mid + "]   report plist 解析失败: " + e.getMessage());
                    }
                } else if (pktType == MirroringStreamParser.PKT_VIDEO_ENCRYPTED) {
                    decryptCount++;
                    try {
                        byte[] annexB = parser.videoPayloadToAnnexB(pktType, payload);
                        // IDR 前拼上最近一次的 SPS/PPS，单文件即可解码
                        byte[] out = annexB;
                        if ((flags & 0x10) != 0 && lastSpsPps != null) {
                            out = java.util.Arrays.copyOf(lastSpsPps, lastSpsPps.length + annexB.length);
                            System.arraycopy(annexB, 0, out, lastSpsPps.length, annexB.length);
                        }
                        int n = videoId.incrementAndGet();
                        if (n <= 5) {
                            Files.write(dir.resolve("video-" + n + ".h264"), out);
                        }
                        allOut.write(annexB);
                        annexBytes += annexB.length;
                        decryptOk++;
                        if (decryptCount <= 5 || decryptCount % 30 == 0) {
                            log.line("[" + mid + "]   解密OK → video-" + n + ".h264 " + out.length
                                    + "B 首NALU=0x" + Integer.toHexString(annexB[4] & 0x1F)
                                    + " keystreamOff=" + cryptoOffset(parser)
                                    + (videoId.get() == 1 ? " 头=" + java.util.HexFormat.of().formatHex(annexB, 0, Math.min(32, annexB.length)) : ""));
                        }
                    } catch (IllegalStateException e) {
                        decryptFail++;
                        if (decryptFail <= 5) {
                            log.line("[" + mid + "]   解密不可用(#" + decryptCount + "): " + e.getMessage()
                                    + " keystreamOff=" + cryptoOffset(parser));
                        }
                    }
                }
            }
        } catch (IOException e) {
            log.line("[" + mid + "] mirror 会话异常: " + e);
        }
        log.line("[" + mid + "] mirror 流结束（共 " + seq + " 包，解密 OK=" + decryptOk
                + " FAIL=" + decryptFail + "，AnnexB " + annexBytes + "B → mirror" + mid + "-video-all.h264）");
    }

    private static String cryptoOffset(MirroringStreamParser parser) {
        try {
            return String.valueOf(parser.cryptoStreamOffset());
        } catch (RuntimeException e) {
            return "?";
        }
    }

    private static String hex(byte[] b) {
        return java.util.HexFormat.of().formatHex(b, 0, Math.min(b.length, 32));
    }

    private static void serve(Socket sock, int id, Path dir, Log log, IosKeys identity,
                              String name, AirPlayAdvertiser advertiser,
                              MirroringStreamParser parser, AtomicInteger videoId,
                              com.uniscrcpy.adapter.ios.session.AirPlayUdpPorts udpPorts) {
        String remote = String.valueOf(sock.getRemoteSocketAddress());
        log.line("[" + id + "] 连接进入 " + remote);
        java.util.concurrent.atomic.AtomicReference<com.uniscrcpy.adapter.ios.session.AirPlayNtpClient>
                ntp = new java.util.concurrent.atomic.AtomicReference<>();
        Path c2s = dir.resolve("conn" + id + "-c2s.bin");
        Path s2c = dir.resolve("conn" + id + "-s2c.bin");
        try (sock) {
            InputStream rawIn = sock.getInputStream();
            OutputStream rawOut = sock.getOutputStream();
            TeeInputStream in = new TeeInputStream(rawIn, Files.newOutputStream(c2s));
            TeeOutputStream out = new TeeOutputStream(rawOut, Files.newOutputStream(s2c));

            AirPlaySessionHandler.VideoStreamListener vs = new AirPlaySessionHandler.VideoStreamListener() {
                @Override
                public void onStreamReady() {
                    log.line("[" + id + "] 镜像流已升级");
                }

                @Override
                public void onVideo(byte[] annexB) {
                    try {
                        int n = videoId.incrementAndGet();
                        Files.write(dir.resolve("video-" + n + ".h264"), annexB);
                        log.line("[" + id + "] video-" + n + ".h264 " + annexB.length + "B");
                    } catch (IOException e) {
                        log.line("[" + id + "] 帧落盘失败 " + e);
                    }
                }

                @Override
                public void onStreamEnded() {
                    log.line("[" + id + "] 镜像流结束");
                }
            };
            AirPlaySessionHandler handler = new AirPlaySessionHandler(identity,
                    (k, pk) -> { }, k -> null, name, advertiser, parser, vs, udpPorts,
                    timingPort -> {
                        java.net.SocketAddress remoteAddr = sock.getRemoteSocketAddress();
                        if (remoteAddr instanceof java.net.InetSocketAddress isa) {
                            com.uniscrcpy.adapter.ios.session.AirPlayNtpClient client =
                                    new com.uniscrcpy.adapter.ios.session.AirPlayNtpClient(
                                            udpPorts.timingSocket(),
                                            new java.net.InetSocketAddress(isa.getAddress(), timingPort),
                                            msg -> log.line("[" + id + "] " + msg));
                            ntp.set(client);
                            client.start();
                            log.line("[" + id + "] NTP 客户端已启动 → " + isa.getAddress()
                                    + ":" + timingPort + "（本地 timing 口 "
                                    + udpPorts.timingUdpPort() + "）");
                        }
                    });

            while (!sock.isClosed()) {
                AirPlayRequest req = AirPlayRequest.read(in);
                if (req == null) {
                    break;
                }
                logRequest(id, req, dir, log);
                String upgrade = req.header("Upgrade");
                boolean streamUpgrade = "/stream".equals(req.path())
                        && upgrade != null && upgrade.contains("PTTH");
                AirPlayResponse resp;
                if (streamUpgrade) {
                    resp = handler.handle(req);
                    resp.writeTo(out);
                    out.flush();
                    handler.pumpStream(in); // tee 中除写入 c2s 外也自然留存
                    break;
                }
                // 全部交给 handler 路由（未知 RTSP → 501 / 未知路径 → 404，抓包可见）
                resp = handler.handle(req);
                if ("SETUP".equals(req.method())) {
                    logSetupDiag(id, handler, dir, log);
                }
                log.line("[" + id + "] 响应 status=" + resp.status()
                        + " bodyLen=" + resp.body().length
                        + (resp.body().length > 0 && resp.body().length <= 64
                        ? " body=" + new String(resp.body(), java.nio.charset.StandardCharsets.US_ASCII)
                                .replace("\r\n", "\\r\\n")
                        : ""));
                resp.writeTo(out);
                out.flush();
            }
        } catch (Exception e) {
            log.line("[" + id + "] 会话结束/异常: " + e);
        } finally {
            var client = ntp.get();
            if (client != null) {
                client.close();
                log.line("[" + id + "] NTP 客户端已停止（响应 " + client.received() + " 个）");
            }
            log.line("[" + id + "] 连接关闭 " + remote);
        }
    }

    /** SETUP 后落盘密钥链诊断（仅研究用 harness）：ecdh / aeskey / 视频密钥基 / streamConnectionID。 */
    private static void logSetupDiag(int id, AirPlaySessionHandler h, Path dir, Log log) {
        java.util.HexFormat hx = java.util.HexFormat.of();
        StringBuilder sb = new StringBuilder();
        sb.append("ecdh=").append(hex(h.ecdhSecret(), hx)).append('\n');
        sb.append("ekey=").append(hex(h.ekey(), hx)).append('\n');
        sb.append("aeskey=").append(hex(h.aeskey(), hx)).append('\n');
        sb.append("videoKeyBase=").append(hex(h.videoKeyBase(), hx)).append('\n');
        sb.append("streamConnectionID=").append(h.streamConnectionId() < 0 ? "none"
                : Long.toUnsignedString(h.streamConnectionId())).append('\n');
        sb.append("playfairAvailable=").append(h.playfairAvailable()).append('\n');
        sb.append("playfairError=").append(h.playfairError()).append('\n');
        try {
            Files.writeString(dir.resolve("conn" + id + "-diag.txt"), sb.toString(),
                    java.nio.file.StandardOpenOption.CREATE, java.nio.file.StandardOpenOption.APPEND);
        } catch (IOException e) {
            log.line("[" + id + "] diag 落盘失败 " + e);
        }
        log.line("[" + id + "] 诊断 ecdh=" + (h.ecdhSecret() == null ? "null" : "32B")
                + " aeskey=" + hex(h.aeskey(), hx) + " keyBase=" + hex(h.videoKeyBase(), hx)
                + " playfair=" + h.playfairAvailable() + (h.playfairError() == null ? "" : " (" + h.playfairError() + ")"));
    }

    private static String hex(byte[] b, java.util.HexFormat hx) {
        return b == null ? "null" : hx.formatHex(b);
    }

    private static void logRequest(int id, AirPlayRequest req, Path dir, Log log) {
        StringBuilder sb = new StringBuilder();
        sb.append('[').append(id).append("] ").append(req.method()).append(' ')
                .append(req.uri());
        Map<String, String> h = req.headers();
        if (!h.isEmpty()) {
            sb.append("  headers=").append(h);
        }
        byte[] body = req.body();
        sb.append("  bodyLen=").append(body.length);
        log.line(sb.toString());
        if (body.length > 0) {
            StringBuilder hex = new StringBuilder();
            for (int i = 0; i < Math.min(body.length, 160); i++) {
                hex.append(String.format("%02x", body[i] & 0xFF));
            }
            log.line("[" + id + "] bodyHex[" + Math.min(body.length, 160) + "/"
                    + body.length + "]=" + hex);
            try {
                Files.write(dir.resolve("conn" + id + "-req-"
                        + System.nanoTime() + "-" + req.method() + "-"
                        + req.path().replace('/', '_') + ".bin"), body);
            } catch (IOException e) {
                log.line("[" + id + "] body 落盘失败 " + e);
            }
        }
    }

    private static Inet4Address pickLocalIpv4() throws IOException {
        Enumeration<NetworkInterface> nis = NetworkInterface.getNetworkInterfaces();
        Inet4Address fallback = null;
        while (nis.hasMoreElements()) {
            NetworkInterface ni = nis.nextElement();
            if (!ni.isUp() || ni.isLoopback()) {
                continue;
            }
            Enumeration<InetAddress> addrs = ni.getInetAddresses();
            while (addrs.hasMoreElements()) {
                InetAddress a = addrs.nextElement();
                if (a instanceof Inet4Address v4) {
                    if (a.isSiteLocalAddress()) {
                        return v4;
                    }
                    fallback = fallback == null ? v4 : fallback;
                }
            }
        }
        if (fallback == null) {
            throw new IOException("无可用 IPv4 网络接口（AirPlay 需要局域网）");
        }
        return fallback;
    }

    /** 边读边落盘的输入流（c2s 原始字节留存）。 */
    static final class TeeInputStream extends InputStream {
        private final InputStream in;
        private final OutputStream tee;

        TeeInputStream(InputStream in, OutputStream tee) {
            this.in = in;
            this.tee = tee;
        }

        @Override
        public int read() throws IOException {
            int b = in.read();
            if (b >= 0) {
                tee.write(b);
            }
            return b;
        }

        @Override
        public int read(byte[] buf, int off, int len) throws IOException {
            int n = in.read(buf, off, len);
            if (n > 0) {
                tee.write(buf, off, n);
                tee.flush();
            }
            return n;
        }
    }

    /** 边写边落盘的输出流（s2c 原始字节留存）。 */
    static final class TeeOutputStream extends OutputStream {
        private final OutputStream out;
        private final OutputStream tee;

        TeeOutputStream(OutputStream out, OutputStream tee) {
            this.out = out;
            this.tee = tee;
        }

        @Override
        public void write(int b) throws IOException {
            out.write(b);
            tee.write(b);
        }

        @Override
        public void write(byte[] buf, int off, int len) throws IOException {
            out.write(buf, off, len);
            tee.write(buf, off, len);
            tee.flush();
        }

        @Override
        public void flush() throws IOException {
            out.flush();
            tee.flush();
        }
    }

    /** 控制台 + 文件双写日志。 */
    static final class Log {
        private final Path file;

        Log(Path file) {
            this.file = file;
        }

        synchronized void line(String s) {
            System.out.println(s);
            try {
                Files.writeString(file, LocalDateTime.now()
                                .format(java.time.format.DateTimeFormatter.ISO_LOCAL_TIME)
                                + " " + s + "\n",
                        java.nio.file.StandardOpenOption.CREATE,
                        java.nio.file.StandardOpenOption.APPEND);
            } catch (IOException ignored) {
                // 落盘失败不影响抓包主流程
            }
        }
    }
}
