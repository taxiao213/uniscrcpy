package com.uniscrcpy.adapter.android;

import com.uniscrcpy.adapter.AdapterException;
import com.uniscrcpy.adapter.android.scrcpy.AacDecoder;
import com.uniscrcpy.adapter.android.scrcpy.ScrcpyProtocol;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import javax.sound.sampled.AudioFormat;
import javax.sound.sampled.AudioSystem;
import javax.sound.sampled.DataLine;
import javax.sound.sampled.SourceDataLine;
import java.io.BufferedInputStream;
import java.io.DataInputStream;
import java.io.IOException;
import java.net.Socket;

/**
 * Android 音频通道（scrcpy audio socket，AAC）：
 * 4B codec 头（AAC=0x00616163；否则为 4B disable-code：0=音频不可用仅视频继续，
 * 1=配置错误须停止）→ 帧循环（12B meta + AAC 裸包）→ AAC 解码 → 宿主扬声器播放。
 *
 * <p>Android 11（API 30）以下不应建此通道（连接层已按 SDK 门控 audio=false）。</p>
 *
 * @Author: taxiao
 * Github: https://github.com/taxiao213
 */
final class ScrcpyAudioChannel {

    private static final Logger log = LoggerFactory.getLogger(ScrcpyAudioChannel.class);

    private static final int AUDIO_CODEC_AAC = 0x00_61_61_63;
    private static final long PACKET_FLAG_CONFIG = 1L << 63;

    private final Socket socket;
    private volatile boolean running;
    private Thread thread;
    private SourceDataLine line;
    private AacDecoder decoder;

    ScrcpyAudioChannel(Socket socket) {
        this.socket = socket;
    }

    void start() {
        running = true;
        thread = new Thread(this::readLoop, "scrcpy-audio");
        thread.setDaemon(true);
        thread.start();
    }

    void stop() {
        running = false;
        try {
            socket.close(); // 触发读阻塞退出
        } catch (IOException e) {
            log.debug("audio socket close failed: {}", e.toString());
        }
        if (thread != null) {
            thread.interrupt();
            try {
                thread.join(1000);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            thread = null;
        }
        if (line != null) {
            line.stop();
            line.close();
            line = null;
        }
        if (decoder != null) {
            decoder.close();
            decoder = null;
        }
    }

    private void readLoop() {
        try {
            DataInputStream in = new DataInputStream(
                    new BufferedInputStream(socket.getInputStream()));
            int codecId = in.readInt();
            if (codecId != AUDIO_CODEC_AAC) {
                // 4B disable-code：0=音频不可用（继续仅视频）；1=错误（须停止会话）
                if (codecId == 0) {
                    log.info("audio disabled by device (continue video only)");
                    UiLogBridge.info("设备音频不可用，已降级为仅视频");
                    return;
                }
                if (codecId == 1) {
                    throw new AdapterException("音频配置错误（device audio setup failed）");
                }
                log.warn("unknown audio codec 0x{}, audio disabled", Integer.toHexString(codecId));
                return;
            }
            log.info("audio channel: AAC");

            byte[] meta = new byte[12];
            while (running) {
                in.readFully(meta);
                long ptsAndFlags = readLong(meta, 0);
                int size = readInt(meta, 8);
                if (size <= 0 || size > (1 << 22)) {
                    throw new IOException("invalid audio frame size: " + size);
                }
                byte[] data = in.readNBytes(size);
                if (data.length < size) {
                    throw new IOException("audio frame truncated");
                }
                boolean config = (ptsAndFlags & PACKET_FLAG_CONFIG) != 0;
                if (config) {
                    openPlayback(data);
                } else if (decoder != null && line != null) {
                    for (short[] pcm : decoder.decode(data)) {
                        line.write(toBytes(pcm), 0, pcm.length * 2);
                    }
                }
            }
        } catch (java.io.InterruptedIOException e) {
            // 主动停止
        } catch (IOException | RuntimeException | javax.sound.sampled.LineUnavailableException e) {
            if (running) {
                log.warn("audio channel error: {}", e.toString());
                UiLogBridge.warn("音频通道异常（视频不受影响）: " + e.getMessage());
            }
        }
    }

    private void openPlayback(byte[] asc) throws javax.sound.sampled.LineUnavailableException {
        decoder = new AacDecoder();
        decoder.open(asc);
        AudioFormat format = new AudioFormat(decoder.sampleRate(), 16,
                decoder.channels(), true, false);
        line = AudioSystem.getSourceDataLine(format);
        line.open(format);
        line.start();
        log.info("audio playback started: {}Hz {}ch", decoder.sampleRate(), decoder.channels());
        UiLogBridge.info("音频转发已开启（AAC → 宿主播放）");
    }

    private static long readLong(byte[] b, int off) {
        return ((long) (b[off] & 0xFF) << 56) | ((long) (b[off + 1] & 0xFF) << 48)
                | ((long) (b[off + 2] & 0xFF) << 40) | ((long) (b[off + 3] & 0xFF) << 32)
                | ((long) (b[off + 4] & 0xFF) << 24) | ((long) (b[off + 5] & 0xFF) << 16)
                | ((long) (b[off + 6] & 0xFF) << 8) | (b[off + 7] & 0xFF);
    }

    private static int readInt(byte[] b, int off) {
        return (b[off] & 0xFF) << 24 | (b[off + 1] & 0xFF) << 16
                | (b[off + 2] & 0xFF) << 8 | b[off + 3] & 0xFF;
    }

    private static byte[] toBytes(short[] pcm) {
        byte[] out = new byte[pcm.length * 2];
        for (int i = 0; i < pcm.length; i++) {
            out[i * 2] = (byte) pcm[i];
            out[i * 2 + 1] = (byte) (pcm[i] >> 8);
        }
        return out;
    }

    /** 转发到控制中心日志（避免每平台各自实现）。 */
    private static final class UiLogBridge {
        private static void info(String msg) {
            com.uniscrcpy.ui.UiLog.info(msg);
        }

        private static void warn(String msg) {
            com.uniscrcpy.ui.UiLog.warn(msg);
        }
    }
}
