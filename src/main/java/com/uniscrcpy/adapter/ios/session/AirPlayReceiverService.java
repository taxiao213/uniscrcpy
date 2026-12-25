package com.uniscrcpy.adapter.ios.session;

import com.uniscrcpy.adapter.ios.crypto.IosKeys;
import com.uniscrcpy.adapter.ios.http.AirPlayRequest;
import com.uniscrcpy.adapter.ios.http.AirPlayResponse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.security.PublicKey;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BiConsumer;
import java.util.function.Function;

/**
 * AirPlay Mirroring 接收端 TCP 服务：监听端口、逐连接起
 * {@link AirPlaySessionHandler} 状态机、流升级后向监听器转发视频帧。
 *
 * <p>端口：AirPlay 传统 7000；可配。连接方为 iPhone（发送端主动连接）。</p>
 *
 * @Author: taxiao
 * Github: https://github.com/taxiao213
 */
public final class AirPlayReceiverService implements AutoCloseable {

    private static final Logger log = LoggerFactory.getLogger(AirPlayReceiverService.class);
    private static final int ACCEPT_BACKLOG = 8;

    public interface Listener {
        /** 新发送端连接（remote = 远端地址串）。 */
        void onSenderConnected(String remote);

        void onStreamReady(String remote);

        void onVideo(String remote, byte[] annexB);

        void onStreamEnded(String remote);

        /** 发送端断开。 */
        void onSenderDisconnected(String remoteAddr);
    }

    private final int port;
    private final IosKeys identity;
    private final String deviceName;
    private final com.uniscrcpy.adapter.ios.mdns.AirPlayAdvertiser advertiser;
    private final MirroringStreamParser streamParser;
    private final Listener listener;
    private final AtomicBoolean running = new AtomicBoolean(false);
    private ServerSocket serverSocket;
    private Thread acceptThread;
    private AirPlayUdpPorts udpPorts;
    private volatile java.util.function.Consumer<byte[]> mirrorTap;
    private final Map<String, Socket> activeSenders = new ConcurrentHashMap<>();
    private final Map<String, PublicKey> pairings = new ConcurrentHashMap<>();
    private volatile AirPlayAudioPlayer activeAudio;
    /** 投屏窗口关闭时静音，避免关闭投屏后声音仍在后台播放（默认静音直到投屏窗口打开）。 */
    private volatile boolean audioMuted = true;

    public void setAudioMuted(boolean muted) {
        this.audioMuted = muted;
        AirPlayAudioPlayer ap = activeAudio;
        if (ap != null) {
            ap.setMuted(muted);
        }
    }

    public AirPlayReceiverService(int port, IosKeys identity, String deviceName,
                                  com.uniscrcpy.adapter.ios.mdns.AirPlayAdvertiser advertiser,
                                  MirroringStreamParser streamParser, Listener listener) {
        this.port = port;
        this.identity = identity;
        this.deviceName = deviceName;
        this.advertiser = advertiser;
        this.streamParser = streamParser;
        this.listener = listener;
    }

    public void start() throws IOException {
        if (!running.compareAndSet(false, true)) {
            return;
        }
        serverSocket = new ServerSocket();
        serverSocket.setReuseAddress(true);
        serverSocket.bind(new InetSocketAddress(port), ACCEPT_BACKLOG);
        // 端口束（timing/event/audio UDP + mirror TCP/UDP）：SETUP 响应告知 iPhone
        udpPorts = new AirPlayUdpPorts();
        udpPorts.setMirrorConsumer(this::handleMirror);
        udpPorts.startMirrorAccept();
        // UxPlay type 110 协议：iPhone 对 dataPort 发 UDP 推流（每包
        // [8B streamConnectionID LE][加密视频载荷]）；TCP 反向流为 iOS 17+ 模式。
        // 此前只开 TCP——iOS 16.7.16 真机 UDP 推流收不到，会话卡"未就绪"（实锤）
        udpPorts.startMirrorUdpLoop(this::handleMirrorUdp);
        udpPorts.startAudioLoops(
                (data, len) -> {
                    AirPlayAudioPlayer ap = activeAudio;
                    if (ap != null) {
                        ap.onRtpPacket(data, len);
                    }
                },
                (data, len) -> {
                    // 消费 RTCP 控制/同步包，避免回送 ICMP Port Unreachable
                });
        acceptThread = new Thread(this::acceptLoop, "airplay-receiver-accept");
        acceptThread.setDaemon(true);
        acceptThread.start();
        log.info("AirPlay 接收端已启动 :{} (name={}) mirrorTcp={}", port, deviceName,
                udpPorts.mirrorTcpPort());
    }

    /** 镜像流原始字节留存（诊断/playfair 标定用）。 */
    public void setMirrorTap(java.util.function.Consumer<byte[]> tap) {
        this.mirrorTap = tap;
    }

    private final java.util.concurrent.atomic.AtomicBoolean firstUdpLogged =
            new java.util.concurrent.atomic.AtomicBoolean(false);

    /**
     * mirror UDP 端口观测器（真机 iOS 16.7 推流走 TCP，192MB tap 取证零 UDP 帧）。
     * 仅记首包做协议形态监控——**绝不过解密器**：UDP 分帧假设未经证实，一旦误喂
     * 共享 parser 会污染 TCP keystream 造成整段乱码（2026-12-25 修复原则）。
     */
    private void handleMirrorUdp(java.net.DatagramPacket pkt) {
        if (firstUdpLogged.compareAndSet(false, true)) {
            log.info("mirror UDP 首包（{}B，from {}）——真机镜像流经 TCP 接收，此包仅留证不解析",
                    pkt.getLength(), pkt.getAddress());
        }
    }

    private final java.util.concurrent.atomic.AtomicBoolean firstVideoOkLogged =
            new java.util.concurrent.atomic.AtomicBoolean(false);
    private final java.util.concurrent.atomic.AtomicBoolean firstVideoErrLogged =
            new java.util.concurrent.atomic.AtomicBoolean(false);

    /** mirror 流连接处理：解析 128B 头分帧 → Annex B；解析失败落原始字节。
     *  每连接独立 parser（keystream 从 IV 重置——iPhone 每条 mirror TCP 连接独立
     *  计数，2026-12-25 tap 取证实锤；共用连接间延续 keystream 是重连后黑屏根因）。 */
    private void handleMirror(Socket socket) {
        MirroringStreamParser p = streamParser.freshConnection();
        try (socket) {
            socket.setTcpNoDelay(true);
            socket.setReceiveBufferSize(4 * 1024 * 1024);
            java.io.InputStream buffered = new java.io.BufferedInputStream(
                    socket.getInputStream(), 256 * 1024);
            java.util.function.Consumer<byte[]> tap = mirrorTap;
            java.io.InputStream in = tap == null ? buffered : new java.io.FilterInputStream(buffered) {
                @Override
                public int read(byte[] b, int off, int len) throws IOException {
                    int n = super.read(b, off, len);
                    if (n > 0) {
                        byte[] chunk = new byte[n];
                        System.arraycopy(b, off, chunk, 0, n);
                        tap.accept(chunk);
                    }
                    return n;
                }
            };
            // AU 合并（2026-12-25 绿屏根因修复）：iPhone 把一幅图像拆成多个 type-0
            // 包（续片 first_mb_in_slice>0），逐包直喂解码器会把续片当新帧、解出
            // 全零帧（YUV 0,0,0=绿）覆盖 IDR——AVFrame 探针实锤 key=1 帧后紧跟
            // key=0 全零帧。以「新图像首切片」为界跨包拼接，整 AU 一次性下发
            java.io.ByteArrayOutputStream pending = new java.io.ByteArrayOutputStream(96 * 1024);
            while (true) {
                Object[] pkt;
                try {
                    pkt = p.readPacket(in);
                } catch (IOException e) {
                    // 头/长度异常（格式与真机流不匹配）——payloadSize insane 时带头 hex
                    log.warn("mirror 流解析异常: {}（原始字节已留存 /tmp/uniscrcpy-mirror-tap.bin）",
                            e.getMessage());
                    break;
                }
                if (pkt == null) {
                    break;
                }
                int pktType = (int) pkt[0];
                byte[] payload = (byte[]) pkt[1];
                if (pktType != MirroringStreamParser.PKT_VIDEO_ENCRYPTED
                        && pktType != MirroringStreamParser.PKT_SPS_PPS_PLAIN) {
                    continue; // type-5 报告等不占 keystream（UxPlay 同款），直丢
                }
                try {
                    byte[] annexB = p.videoPayloadToAnnexB(pktType, payload);
                    if (annexB.length == 0) {
                        continue;
                    }
                    if (pktType == MirroringStreamParser.PKT_VIDEO_ENCRYPTED
                            && pending.size() == 0 && firstVideoOkLogged.compareAndSet(false, true)
                            && annexB.length > 4) {
                        log.info("mirror 首帧视频解密成功: {}B -> annexB {}B, nal0=0x{}",
                                payload.length, annexB.length,
                                Integer.toHexString(annexB[4] & 0xFF));
                    }
                    if (pktType == MirroringStreamParser.PKT_SPS_PPS_PLAIN) {
                        flushAu(pending, listener);
                        listener.onVideo("mirror", annexB);
                        continue;
                    }
                    if (MirroringStreamParser.startsNewPicture(annexB)) {
                        flushAu(pending, listener);
                        pending.reset();
                    }
                    pending.write(annexB, 0, annexB.length);
                } catch (RuntimeException e) {
                    if (firstVideoErrLogged.compareAndSet(false, true)) {
                        log.warn("mirror 首包解析失败 type=0x{} len={}: {}",
                                Integer.toHexString(pktType), payload.length, e.toString());
                    }
                    log.debug("mirror 包解析失败: {}", e.getMessage());
                    pending.reset(); // 错位残片作废，等下一个干净 AU 边界
                }
            }
            // 连接结束的半截 AU 作废（残帧喂新解码器只会再出全零）
        } catch (IOException e) {
            log.debug("mirror 连接结束: {}", e.getMessage());
        }
    }

    private static void flushAu(java.io.ByteArrayOutputStream pending, Listener listener) {
        if (pending.size() > 0) {
            listener.onVideo("mirror", pending.toByteArray());
            pending.reset();
        }
    }

    private void acceptLoop() {
        while (running.get()) {
            try {
                Socket socket = serverSocket.accept();
                socket.setTcpNoDelay(true);
                String remote = socket.getRemoteSocketAddress().toString();
                activeSenders.put(remote, socket);
                listener.onSenderConnected(remote);
                Thread t = new Thread(() -> serve(socket, remote), "airplay-session-" + remote);
                t.setDaemon(true);
                t.start();
            } catch (IOException e) {
                if (running.get()) {
                    log.warn("AirPlay accept 异常: {}", e.getMessage());
                }
            }
        }
    }

    private void serve(Socket socket, String remote) {
        java.util.concurrent.atomic.AtomicReference<AirPlayNtpClient> ntp =
                new java.util.concurrent.atomic.AtomicReference<>();
        try (socket) {
            InputStream in = socket.getInputStream();
            OutputStream out = socket.getOutputStream();
            AirPlaySessionHandler.VideoStreamListener perSession = new AirPlaySessionHandler.VideoStreamListener() {
                @Override
                public void onStreamReady() {
                    listener.onStreamReady(remote);
                }

                @Override
                public void onVideo(byte[] annexB) {
                    listener.onVideo(remote, annexB);
                }

                @Override
                public void onStreamEnded() {
                    listener.onStreamEnded(remote);
                }
            };
            AirPlaySessionHandler handler = new AirPlaySessionHandler(
                    identity,
                    (id, key) -> pairings.put(java.util.HexFormat.of().formatHex(id), key),
                    id -> pairings.get(java.util.HexFormat.of().formatHex(id)),
                    deviceName, advertiser, streamParser, perSession, udpPorts,
                    timingPort -> {
                        java.net.SocketAddress remoteAddr = socket.getRemoteSocketAddress();
                        if (remoteAddr instanceof java.net.InetSocketAddress isa) {
                            AirPlayNtpClient client = new AirPlayNtpClient(udpPorts.timingSocket(),
                                    new java.net.InetSocketAddress(isa.getAddress(), timingPort),
                                    msg -> log.debug("AirPlay NTP {}: {}", remote, msg));
                            ntp.set(client);
                            client.start();
                        }
                    });
            java.util.concurrent.atomic.AtomicReference<AirPlayAudioPlayer> sessionAudio =
                    new java.util.concurrent.atomic.AtomicReference<>();
            handler.setAudioListener(new AirPlaySessionHandler.AudioListener() {
                @Override
                public void onAudioSetup(byte[] videoKeyBase, byte[] rawAesKey, byte[] eiv,
                                         int ct, long audioFormat, int spf, int sr) {
                    AirPlayAudioPlayer prev = sessionAudio.getAndSet(null);
                    if (prev != null) {
                        prev.close();
                    }
                    try {
                        AirPlayAudioPlayer ap = new AirPlayAudioPlayer(
                                videoKeyBase, rawAesKey, eiv, ct, audioFormat, spf, sr);
                        ap.setMuted(audioMuted);
                        ap.start();
                        sessionAudio.set(ap);
                        activeAudio = ap;
                    } catch (Throwable t) {
                        // 音频异常不阻断视频镜像
                        log.warn("AirPlay 音频启动失败（继续仅视频）: {}", t.toString());
                    }
                }

                @Override
                public void onVolumeDb(float db) {
                    AirPlayAudioPlayer ap = sessionAudio.get();
                    if (ap != null) {
                        ap.setVolumeDb(db);
                    }
                }

                @Override
                public void onTeardown() {
                    AirPlayAudioPlayer ap = sessionAudio.getAndSet(null);
                    if (ap != null) {
                        if (activeAudio == ap) {
                            activeAudio = null;
                        }
                        ap.close();
                    }
                }
            });
            try {
                while (!socket.isClosed() && !handler.isStreamUpgraded()) {
                    AirPlayRequest req = AirPlayRequest.read(in);
                    if (req == null) {
                        return;
                    }
                    AirPlayResponse resp = handler.handle(req);
                    resp.writeTo(out);
                }
                if (handler.isStreamUpgraded()) {
                    handler.pumpStream(in);
                }
            } finally {
                AirPlayAudioPlayer ap = sessionAudio.getAndSet(null);
                if (ap != null) {
                    if (activeAudio == ap) {
                        activeAudio = null;
                    }
                    ap.close();
                }
            }
        } catch (IOException e) {
            log.debug("AirPlay 会话 {} 结束: {}", remote, e.getMessage());
        } finally {
            AirPlayNtpClient client = ntp.get();
            if (client != null) {
                client.close();
            }
            activeSenders.remove(remote);
            listener.onSenderDisconnected(remote);
        }
    }

    public boolean isRunning() {
        return running.get();
    }

    public int port() {
        return port;
    }

    @Override
    public void close() {
        if (!running.compareAndSet(true, false)) {
            return;
        }
        if (udpPorts != null) {
            udpPorts.close();
            udpPorts = null;
        }
        AirPlayAudioPlayer ap = activeAudio;
        activeAudio = null;
        if (ap != null) {
            ap.close();
        }
        try {
            serverSocket.close();
        } catch (IOException ignored) {
            // 关闭竞态可忽略
        }
        for (Socket s : activeSenders.values()) {
            try {
                s.close();
            } catch (IOException ignored) {
                // 并发关闭竞态可忽略
            }
        }
        activeSenders.clear();
    }
}
