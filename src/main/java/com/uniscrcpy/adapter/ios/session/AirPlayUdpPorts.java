package com.uniscrcpy.adapter.ios.session;

import java.io.IOException;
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

    public int audioUdpPort() {
        return audio.getLocalPort();
    }

    public int audioControlUdpPort() {
        return audioControl.getLocalPort();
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
        try {
            mirror.close();
        } catch (IOException ignored) {
            // 关闭竞态可忽略
        }
    }
}
