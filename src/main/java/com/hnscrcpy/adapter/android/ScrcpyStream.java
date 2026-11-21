package com.hnscrcpy.adapter.android;

import com.hnscrcpy.adapter.FrameSink;
import com.hnscrcpy.adapter.StreamProvider;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.BufferedInputStream;
import java.io.DataInputStream;
import java.io.IOException;

/**
 * Android 视频流（scrcpy video socket 读帧循环），实现平台无关的
 * {@link StreamProvider}。start 幂等可重入：每次 start 走
 * {@link ScrcpyConnection#establishVideo()} 全量重建（push→reverse→server→握手），
 * 与 MirrorSession 的断流重连循环天然兼容。
 *
 * <p>帧格式（v3.3.4）：12B meta（ptsAndFlags long BE：config=1&lt;&lt;63、
 * keyframe=1&lt;&lt;62，低 62 位 PTS 微秒；后 4B size int BE）+ size 字节裸 Annex B。
 * config 帧（SPS/PPS）缓存，与下一关键帧拼接后整体下发（对应官方 demuxer 的
 * pending-config 合并策略，保证 DecoderPump 每 send_packet 一个完整 AU）。</p>
 *
 * @Author: taxiao
 * Github: https://github.com/taxiao213
 */
public final class ScrcpyStream implements StreamProvider {

    private static final Logger log = LoggerFactory.getLogger(ScrcpyStream.class);

    private static final long PACKET_FLAG_CONFIG = 1L << 63;
    private static final long PACKET_FLAG_KEY_FRAME = 1L << 62;

    private final ScrcpyConnection connection;
    private volatile boolean running;
    private Thread readerThread;

    public ScrcpyStream(ScrcpyConnection connection) {
        this.connection = connection;
    }

    @Override
    public synchronized void start(FrameSink sink) {
        if (running) {
            return;
        }
        running = true;
        readerThread = new Thread(() -> readLoop(sink), "scrcpy-video-" + connection.serial());
        readerThread.setDaemon(true);
        readerThread.start();
    }

    @Override
    public synchronized void stop() {
        running = false;
        connection.closeVideoChannel();
        if (readerThread != null) {
            readerThread.interrupt();
            try {
                readerThread.join(1000);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            readerThread = null;
        }
    }

    @Override
    public boolean isRunning() {
        return running;
    }

    private void readLoop(FrameSink sink) {
        try {
            ScrcpyConnection.VideoChannel channel = connection.establishVideo();
            DataInputStream in = new DataInputStream(new BufferedInputStream(channel.input()));
            sink.onStreamReady();
            log.info("scrcpy video stream: {} ({}x{})", channel.deviceName(),
                    channel.width(), channel.height());
            frameLoop(in, sink, () -> running, connection::writeRecording);
        } catch (java.io.InterruptedIOException e) {
            // 主动停止（socket close 触发）
        } catch (IOException e) {
            if (running) {
                log.warn("video stream error: {}", e.toString());
                sink.onStreamError(e);
            }
        } catch (RuntimeException e) {
            if (running) {
                log.warn("video stream error: {}", e.toString());
                sink.onStreamError(e);
            }
        } finally {
            if (running) {
                // 非主动停止（EOF/错误）：通知流结束，交给 MirrorSession 重连
                sink.onStreamEnded();
            }
            running = false;
        }
    }

    /**
     * 帧循环（独立静态便于伪造字节流单测）。
     * EOF（对端关闭）→ onStreamEnded；其余 IO/协议错误 → onStreamError；
     * config 帧缓存并与下一关键帧拼接（官方 demuxer pending 策略）；全帧送录屏钩子。
     */
    static void frameLoop(DataInputStream in, FrameSink sink,
                          java.util.function.BooleanSupplier running,
                          java.util.function.Consumer<byte[]> recorder) throws IOException {
        byte[] pendingConfig = null;
        try {
            boolean first = true;
            while (running.getAsBoolean()) {
                long ptsAndFlags = in.readLong();
                int size = in.readInt();
                if (size <= 0 || size > (1 << 26)) {
                    throw new IOException("invalid frame size: " + size);
                }
                byte[] data = in.readNBytes(size);
                if (data.length < size) {
                    throw new IOException("frame truncated");
                }
                boolean config = (ptsAndFlags & PACKET_FLAG_CONFIG) != 0;
                boolean keyFrame = (ptsAndFlags & PACKET_FLAG_KEY_FRAME) != 0;
                recorder.accept(data);
                if (config) {
                    pendingConfig = data;
                    continue;
                }
                if (first) {
                    sink.onStreamReady();
                    first = false;
                }
                if (keyFrame && pendingConfig != null) {
                    byte[] joined = new byte[pendingConfig.length + data.length];
                    System.arraycopy(pendingConfig, 0, joined, 0, pendingConfig.length);
                    System.arraycopy(data, 0, joined, pendingConfig.length, data.length);
                    sink.onH264Frame(joined);
                    pendingConfig = null;
                } else {
                    sink.onH264Frame(data);
                }
            }
        } catch (java.io.EOFException e) {
            sink.onStreamEnded(); // 对端关闭
        } finally {
            if (pendingConfig != null) {
                // 录屏场景：残留 config 已单独落盘，无需处理
            }
        }
    }
}
