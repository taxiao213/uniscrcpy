package com.uniscrcpy.adapter.ios;

import com.uniscrcpy.adapter.FrameSink;
import com.uniscrcpy.adapter.StreamProvider;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.SocketChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;

/**
 * iphone-control daemon 实时视频流（USB，零签名，30fps+）。
 *
 * <p>通道：daemon ctl.sock Unix socket，{@code {"op":"screen_stream"}}。
 * 实测协议（2026-11 逆向）：</p>
 * <pre>
 * → {"op":"screen_stream"}\n
 * ← {"kind":"text","text":"streaming"}\n          （首行 JSON 确认）
 * ← 二进制消息流：type(u8) + len(u32 big-endian) + payload
 *      type=0 → codec 元数据 JSON   {"codec":"hvc1.1.6.L123.B0"}
 *      type=1 → HEVC Annex-B access unit（首条含 VPS/SPS/PPS + IDR）
 *      type=3 → rotation JSON       {"rotation":0}
 * </pre>
 *
 * <p>与 go-ios screenshotr（调试截图接口，2fps 物理上限）的本质区别：
 * 这是 daemon 经 CoreDevice tunnel 的实时 HEVC 视频流，与 iphone-control
 * viewer 浏览器控制台的画面同源。</p>
 *
 * <p>start() 幂等；stop() 关闭 socket 使阻塞读抛出以退出读线程。
 * 流断开 → onStreamError → MirrorSession 重连重启本 provider（daemon 重启自愈）。</p>
 *
 * @Author: taxiao
 * Github: https://github.com/taxiao213
 */
public final class DaemonVideoStream implements StreamProvider {

    private static final Logger log = LoggerFactory.getLogger(DaemonVideoStream.class);

    /** daemon 控制接口默认端点（mac/Linux ctl.sock，Windows 回环 TCP，见 IpcEndpoint）。 */
    static final String DEFAULT_ENDPOINT = IpcEndpoint.resolve();

    /** 设备序列号（日志 MDC 用）。 */
    private final String serial;
    private final String endpoint;

    private SocketChannel channel;
    private Thread readerThread;
    private volatile boolean running;

    public DaemonVideoStream(String serial) {
        this(serial, DEFAULT_ENDPOINT);
    }

    public DaemonVideoStream(String serial, String endpoint) {
        this.serial = serial;
        this.endpoint = endpoint;
    }

    @Override
    public synchronized void start(FrameSink sink) {
        if (running) {
            return;
        }
        try {
            channel = IpcEndpoint.open(endpoint);
            channel.write(StandardCharsets.UTF_8.encode("{\"op\":\"screen_stream\"}\n"));
        } catch (IOException e) {
            closeQuietly();
            sink.onStreamError(new IOException("ctl.sock screen_stream 连接失败: " + e.getMessage(), e));
            return;
        }
        running = true;
        if (sink != null) {
            sink.onStreamReady();
        }
        readerThread = new Thread(() -> readLoop(sink), "daemon-video-" + (serial == null ? "" : serial));
        readerThread.setDaemon(true);
        readerThread.start();
        log.info("DaemonVideoStream started (ctl.sock screen_stream HEVC)");
    }

    /** 读循环：首行 JSON 确认 → type/len/payload 帧解析 → type=1 喂 sink。 */
    private void readLoop(FrameSink sink) {
        if (serial != null) {
            org.slf4j.MDC.put("serial", serial);
        }
        try {
            // 1. 读首行 JSON（"streaming" 确认；error JSON 则直接失败）
            String firstLine = readLine();
            if (firstLine == null) {
                sink.onStreamError(new IOException("screen_stream 无响应"));
                return;
            }
            if (firstLine.contains("\"error\"")) {
                sink.onStreamError(new IOException("screen_stream 被拒: " + firstLine.trim()));
                return;
            }
            log.info("screen_stream confirmed: {}", firstLine.trim());

            // 2. 二进制帧循环
            ByteBuffer head = ByteBuffer.allocate(5);
            ByteBuffer lenBuf = ByteBuffer.allocate(4);
            while (running) {
                head.clear().limit(1);
                readFully(head);
                int type = head.get(0) & 0xFF;

                lenBuf.clear().limit(4);
                readFully(lenBuf);
                int len = ((lenBuf.get(0) & 0xFF) << 24) | ((lenBuf.get(1) & 0xFF) << 16)
                        | ((lenBuf.get(2) & 0xFF) << 8) | (lenBuf.get(3) & 0xFF);
                if (len < 0 || len > 8_000_000) {
                    throw new IOException("非法帧长度 " + len + "，流错位");
                }

                ByteBuffer payload = ByteBuffer.allocate(len);
                readFully(payload);
                byte[] data = new byte[len];
                payload.get(0, data);

                switch (type) {
                    // type=1 关键帧（VPS/SPS/PPS+IDR），type=2 P 帧——都是 HEVC Annex-B；
                    // 关键帧标记随帧传递，消费方丢帧后可据此跳帧等 IDR（防花屏）
                    case 1 -> sink.onH265Frame(data, true);
                    case 2 -> sink.onH265Frame(data, false);
                    case 0 -> log.debug("codec meta: {}", new String(data, StandardCharsets.UTF_8).trim());
                    case 3 -> {
                        String meta = new String(data, StandardCharsets.UTF_8).trim();
                        log.debug("rotation meta: {}", meta);
                        try {
                            int deg = Integer.parseInt(meta.replaceAll("[^0-9]", ""));
                            sink.onRotation(deg);
                        } catch (NumberFormatException ignored) {
                            // 非数字 rotation 忽略
                        }
                    }
                    default -> log.debug("frame type={} len={} (ignored)", type, len);
                }
            }
            sink.onStreamEnded();
        } catch (Exception e) {
            if (running) {
                sink.onStreamError(new IOException("screen_stream 读中断: " + e.getMessage(), e));
            }
        } finally {
            closeQuietly();
            running = false;
        }
    }

    /** 读到 '\n'（不含）为止，返回 UTF-8 行；EOF 返回 null。 */
    private String readLine() throws IOException {
        ByteBuffer one = ByteBuffer.allocate(1);
        StringBuilder sb = new StringBuilder(64);
        while (true) {
            one.clear().limit(1);
            int n = channel.read(one);
            if (n < 0) {
                return sb.length() == 0 ? null : sb.toString();
            }
            byte b = one.get(0);
            if (b == '\n') {
                return sb.toString();
            }
            sb.append((char) (b & 0xFF));
        }
    }

    private void readFully(ByteBuffer buf) throws IOException {
        while (buf.hasRemaining()) {
            int n = channel.read(buf);
            if (n < 0) {
                throw new IOException("EOF（daemon 关闭流）");
            }
        }
    }

    @Override
    public synchronized void stop() {
        running = false;
        closeQuietly();
        if (readerThread != null) {
            readerThread.interrupt();
            try {
                readerThread.join(1000);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            readerThread = null;
        }
        log.info("DaemonVideoStream stopped");
    }

    @Override
    public boolean isRunning() {
        return running;
    }

    /**
     * 请求设备端立即出关键帧：向流写单字节 {@code 'K'}（daemon screen_stream 协议）。
     * 泵线程丢帧破坏 P 帧参考链后调用，daemon 转催手机出 IDR，1-2 帧内恢复干净画面。
     * 读线程同时在读（SocketChannel 读写两侧并发安全）；写失败只记日志不中断流。
     */
    @Override
    public void requestKeyframe() {
        SocketChannel ch = channel;
        if (ch == null || !running) {
            return;
        }
        try {
            synchronized (this) {
                ch.write(StandardCharsets.UTF_8.encode("K"));
            }
            log.debug("keyframe requested ('K' written)");
        } catch (IOException e) {
            log.debug("keyframe request failed: {}", e.getMessage());
        }
    }

    private void closeQuietly() {
        if (channel != null) {
            try {
                channel.close();
            } catch (IOException ignored) {
                // 关闭失败无需处理
            }
            channel = null;
        }
    }
}
