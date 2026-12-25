package com.uniscrcpy.adapter.ios.session;

import java.io.IOException;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;

/**
 * AirPlay 会话端口束（SETUP 响应回给 iPhone 的全部端口）：
 * <ul>
 *   <li>timing/event：UDP（NTP 时钟同步/事件通道，暂只占端口，NTP 应答待标定）</li>
 *   <li>mirror：TCP ServerSocket——iPhone 连接后发 [128B 头+payload] 镜像流</li>
 *   <li>audio/audioControl：UDP（RAOP 音频，待实现）</li>
 * </ul>
 * 全部系统分配端口（bind 0），由 SETUP 响应告知 iPhone。
 *
 * @Author: taxiao
 * Github: https://github.com/taxiao213
 */
public final class AirPlayUdpPorts implements AutoCloseable, AirPlaySessionHandler.MirrorPorts {

    private final DatagramSocket timing;
    private final DatagramSocket event;
    private final DatagramSocket audio;
    private final DatagramSocket audioControl;
    private final ServerSocket mirror;
    /** mirror UDP（与 mirror TCP 同端口号：UxPlay type 110 协议 iPhone 用 UDP 推流，
     *  每包 [8B streamConnectionID LE][加密视频载荷]；TCP 反向流为 iOS 17+ 模式） */
    private final DatagramSocket mirrorUdp;
    private final AtomicBoolean running = new AtomicBoolean(false);
    private volatile Consumer<Socket> mirrorConsumer;
    private Thread acceptThread;

    public AirPlayUdpPorts() throws IOException {
        timing = new DatagramSocket(0);
        event = new DatagramSocket(0);
        audio = new DatagramSocket(0);
        audioControl = new DatagramSocket(0);
        mirror = new ServerSocket();
        mirror.setReuseAddress(true);
        mirror.bind(new InetSocketAddress(0));
        mirrorUdp = new DatagramSocket(null);
        mirrorUdp.setReuseAddress(true);
        mirrorUdp.bind(new InetSocketAddress(mirror.getLocalPort()));
    }

    /** 启动 mirror accept 循环（iPhone 发起流连接后交给 consumer）。 */
    public void startMirrorAccept() {
        if (!running.compareAndSet(false, true)) {
            return;
        }
        acceptThread = new Thread(this::acceptLoop, "airplay-mirror-accept");
        acceptThread.setDaemon(true);
        acceptThread.start();
    }

    private void acceptLoop() {
        while (running.get()) {
            try {
                Socket s = mirror.accept();
                s.setTcpNoDelay(true);
                Consumer<Socket> c = mirrorConsumer;
                if (c != null) {
                    Thread t = new Thread(() -> {
                        try {
                            c.accept(s);
                        } catch (Exception ignored) {
                            // mirror 会话异常：静默结束（iPhone 侧会重试）
                        }
                    }, "airplay-mirror-stream");
                    t.setDaemon(true);
                    t.start();
                } else {
                    s.close();
                }
            } catch (IOException e) {
                if (running.get()) {
                    // accept 失败：短暂退避继续
                    try {
                        Thread.sleep(100);
                    } catch (InterruptedException ie) {
                        Thread.currentThread().interrupt();
                        return;
                    }
                }
            }
        }
    }

    public void setMirrorConsumer(Consumer<Socket> consumer) {
        this.mirrorConsumer = consumer;
    }

    public int timingUdpPort() {
        return timing.getLocalPort();
    }

    /** timing UDP socket（NTP 客户端主动向 iPhone 发包用）。 */
    public DatagramSocket timingSocket() {
        return timing;
    }

    public int eventUdpPort() {
        return event.getLocalPort();
    }

    public int mirrorTcpPort() {
        return mirror.getLocalPort();
    }

    /** 启动 mirror UDP 收包循环（UxPlay type 110 推流模式），包交 consumer。 */
    public void startMirrorUdpLoop(java.util.function.Consumer<java.net.DatagramPacket> consumer) {
        Thread t = new Thread(() -> {
            byte[] buf = new byte[65536];
            DatagramPacket pkt = new DatagramPacket(buf, buf.length);
            while (running.get()) {
                try {
                    mirrorUdp.receive(pkt);
                    byte[] data = new byte[pkt.getLength()];
                    System.arraycopy(buf, 0, data, 0, pkt.getLength());
                    consumer.accept(new DatagramPacket(data, data.length,
                            pkt.getAddress(), pkt.getPort()));
                } catch (IOException e) {
                    if (running.get()) {
                        try { Thread.sleep(100); } catch (InterruptedException ie) {
                            Thread.currentThread().interrupt();
                            return;
                        }
                    }
                }
            }
        }, "airplay-mirror-udp");
        t.setDaemon(true);
        t.start();
    }

    public int audioUdpPort() {
        return audio.getLocalPort();
    }

    public int audioControlUdpPort() {
        return audioControl.getLocalPort();
    }

    /** 启动音频 RTP 数据与控制（RTCP）UDP 收包循环。 */
    public void startAudioLoops(java.util.function.BiConsumer<byte[], Integer> dataConsumer,
                                java.util.function.BiConsumer<byte[], Integer> controlConsumer) {
        startUdpReader(audio, "airplay-audio-rtp", dataConsumer);
        startUdpReader(audioControl, "airplay-audio-ctrl", controlConsumer);
    }

    private void startUdpReader(DatagramSocket sock, String name,
                                java.util.function.BiConsumer<byte[], Integer> consumer) {
        if (consumer == null) {
            return;
        }
        Thread t = new Thread(() -> {
            byte[] buf = new byte[8192];
            DatagramPacket pkt = new DatagramPacket(buf, buf.length);
            while (running.get()) {
                try {
                    sock.receive(pkt);
                    consumer.accept(buf, pkt.getLength());
                } catch (IOException e) {
                    if (running.get()) {
                        try {
                            Thread.sleep(50);
                        } catch (InterruptedException ie) {
                            Thread.currentThread().interrupt();
                            return;
                        }
                    }
                }
            }
        }, name);
        t.setDaemon(true);
        t.start();
    }

    @Override
    public void close() {
        if (!running.compareAndSet(true, false)) {
            return;
        }
        timing.close();
        event.close();
        audio.close();
        audioControl.close();
        mirrorUdp.close();
        try {
            mirror.close();
        } catch (IOException ignored) {
            // 关闭竞态可忽略
        }
    }
}
