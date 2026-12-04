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
        // 端口束（timing/event/audio UDP + mirror TCP）：SETUP 响应告知 iPhone
        udpPorts = new AirPlayUdpPorts();
        udpPorts.setMirrorConsumer(this::handleMirror);
        udpPorts.startMirrorAccept();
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

    /** mirror 流连接处理：解析 128B 头分帧 → Annex B；解析失败落原始字节。 */
    private void handleMirror(Socket socket) {
        try (socket) {
            java.io.InputStream in = new java.io.FilterInputStream(socket.getInputStream()) {
                @Override
                public int read(byte[] b, int off, int len) throws IOException {
                    int n = super.read(b, off, len);
                    if (n > 0) {
                        java.util.function.Consumer<byte[]> tap = mirrorTap;
                        if (tap != null) {
                            byte[] chunk = new byte[n];
                            System.arraycopy(b, off, chunk, 0, n);
                            tap.accept(chunk);
                        }
                    }
                    return n;
                }
            };
            while (true) {
                Object[] pkt = streamParser.readPacket(in);
                if (pkt == null) {
                    break;
                }
                int pktType = (int) pkt[0];
                byte[] payload = (byte[]) pkt[1];
                if (pktType == MirroringStreamParser.PKT_VIDEO_ENCRYPTED
                        || pktType == MirroringStreamParser.PKT_SPS_PPS_PLAIN) {
                    try {
                        byte[] annexB = streamParser.videoPayloadToAnnexB(pktType, payload);
                        if (annexB.length > 0) {
                            listener.onVideo("mirror", annexB);
                        }
                    } catch (RuntimeException e) {
                        // 解密密钥未就绪（playfair 待移植）：原始字节已由 tap 留存
                        log.debug("mirror 包解析失败（预期：解密未启用）: {}", e.getMessage());
                    }
                }
            }
        } catch (IOException e) {
            log.debug("mirror 连接结束: {}", e.getMessage());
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
