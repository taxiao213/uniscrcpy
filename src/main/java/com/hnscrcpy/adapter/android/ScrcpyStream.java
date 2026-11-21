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
        byte[] pendingConfig = null;
        try {
            ScrcpyConnection.VideoChannel channel = connection.establishVideo();
            DataInputStream in = new DataInputStream(new BufferedInputStream(channel.input()));
            sink.onStreamReady();
            log.info("scrcpy video stream: {} ({}x{})", channel.deviceName(),
                    channel.width(), channel.height());
            while (running) {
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
                if (config) {
                    // SPS/PPS：缓存，与下一关键帧拼接（官方 demuxer pending 策略）
                    pendingConfig = data;
                    connection.writeRecording(data);
                    continue;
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
                connection.writeRecording(data);
            }
            // stop() 主动退出：不触发回调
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
                if (pendingConfig != null) {
                    log.debug("pending config dropped on stream end");
                }
                sink.onStreamEnded();
            }
            running = false;
        }
    }
}
