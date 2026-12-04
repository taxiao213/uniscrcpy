package com.uniscrcpy.adapter.android.scrcpy;

import org.bytedeco.ffmpeg.avcodec.AVCodecContext;
import org.bytedeco.ffmpeg.avcodec.AVPacket;
import org.bytedeco.ffmpeg.avutil.AVFrame;
import org.bytedeco.javacpp.BytePointer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.nio.FloatBuffer;
import java.nio.ShortBuffer;
import java.util.ArrayList;
import java.util.List;

import static org.bytedeco.ffmpeg.global.avcodec.AV_CODEC_ID_AAC;
import static org.bytedeco.ffmpeg.global.avcodec.avcodec_alloc_context3;
import static org.bytedeco.ffmpeg.global.avcodec.avcodec_find_decoder;
import static org.bytedeco.ffmpeg.global.avcodec.avcodec_free_context;
import static org.bytedeco.ffmpeg.global.avcodec.avcodec_open2;
import static org.bytedeco.ffmpeg.global.avcodec.avcodec_receive_frame;
import static org.bytedeco.ffmpeg.global.avcodec.avcodec_send_packet;
import static org.bytedeco.ffmpeg.global.avcodec.av_new_packet;
import static org.bytedeco.ffmpeg.global.avcodec.av_packet_alloc;
import static org.bytedeco.ffmpeg.global.avcodec.av_packet_unref;
import static org.bytedeco.ffmpeg.global.avutil.AVERROR_EAGAIN;
import static org.bytedeco.ffmpeg.global.avutil.AVERROR_EOF;
import static org.bytedeco.ffmpeg.global.avutil.av_frame_alloc;
import static org.bytedeco.ffmpeg.global.avutil.av_mallocz;
import static org.bytedeco.ffmpeg.global.avutil.av_frame_unref;
import static org.bytedeco.ffmpeg.global.avutil.av_free;

/**
 * AAC（raw，无 ADTS，AudioSpecificConfig 作为 extradata）解码器 →
 * 交错 S16LE 立体声 PCM（javax.sound 直接可播）。
 * AAC 解码输出为 FLTP（平面浮点），此处手动下混/交错到 S16，不依赖 swr
 * （FFmpeg 7.1 的 AVChannelLayout API 变动大，手转更稳）。
 *
 * @Author: taxiao
 * Github: https://github.com/taxiao213
 */
public final class AacDecoder implements AutoCloseable {

    private static final Logger log = LoggerFactory.getLogger(AacDecoder.class);

    private AVCodecContext ctx;
    private AVPacket packet;
    private AVFrame frame;
    private boolean opened;
    /** ASC extradata 底层缓冲（av_mallocz 分配，所有权归 ctx，avcodec_free_context 释放）。 */
    private BytePointer extradataRef;
    /** 自解析值（FFmpeg 7.1 对 raw AAC + extradata 不回填 ctx.sample_rate，实测 0）。 */
    private int parsedRate;
    private int parsedChannels;
    private static final int[] ASC_FREQS = {96000, 88200, 64000, 48000, 44100,
        32000, 24000, 22050, 16000, 12000, 11025, 8000, 7350};

    /** extradata = AudioSpecificConfig（来自流的 config 包）。 */
    public void open(byte[] asc) {
        int[] fmt = parseAsc(asc);
        parsedRate = fmt[0];
        parsedChannels = fmt[1];
        ctx = avcodec_alloc_context3(avcodec_find_decoder(AV_CODEC_ID_AAC));
        ctx.sample_rate(parsedRate); // 提示解码器（raw AAC 场景 FFmpeg 不自动回填）
        if (asc != null && asc.length > 0) {
            // extradata 必须 av_mallocz 分配（FFmpeg 要求尾部 64B 零填充；且
            // avcodec_free_context 会对 extradata 调 av_free——给 JavaCPP
            // Unsafe 分配的指针会在释放时 "POINTER_BEING_FREED_WAS_NOT_ALLOCATED"
            // SIGABRT，真机实测崩掉整个 GUI。模式与 H264Decoder 一致）
            byte[] padded = java.util.Arrays.copyOf(asc, asc.length + 64);
            extradataRef = new BytePointer(av_mallocz(padded.length));
            extradataRef.capacity(padded.length);
            extradataRef.put(padded, 0, padded.length);
            ctx.extradata(extradataRef);
            ctx.extradata_size(asc.length);
        }
        if (avcodec_open2(ctx, avcodec_find_decoder(AV_CODEC_ID_AAC),
                (org.bytedeco.ffmpeg.avutil.AVDictionary) null) < 0) {
            throw new IllegalStateException("AAC decoder open failed");
        }
        opened = true;
        packet = av_packet_alloc();
        frame = av_frame_alloc();
        log.info("AAC decoder opened: {}Hz {}ch (ffmpeg ctx {}Hz)",
                parsedRate, parsedChannels, ctx.sample_rate());
    }

    /**
     * 解析 AudioSpecificConfig（ISO 14496-3 §1.6.2.1 固定布局）：
     * 5bit objectType + 4bit freqIdx + 4bit chCfg（freqIdx=0xF 时跟 24bit 显式频率）。
     * 返回 {sampleRate, channels}。
     */
    static int[] parseAsc(byte[] asc) {
        if (asc == null || asc.length < 2) {
            throw new IllegalStateException("AudioSpecificConfig 太短: "
                    + (asc == null ? 0 : asc.length) + "B");
        }
        int v = (asc[0] & 0xFF) << 8 | (asc[1] & 0xFF);
        int freqIdx = (v >> 7) & 0x0F;
        int chCfg = (v >> 3) & 0x0F;
        int rate;
        if (freqIdx == 0x0F) {
            if (asc.length < 5) {
                throw new IllegalStateException("显式频率 ASC 需 5B，实际 " + asc.length + "B");
            }
            rate = ((asc[1] & 0x07) << 17) | (asc[2] & 0xFF) << 10
                    | (asc[3] & 0xFF) << 2 | (asc[4] & 0xFF) >> 6;
        } else {
            if (freqIdx >= ASC_FREQS.length) {
                throw new IllegalStateException("非法 freqIdx: " + freqIdx);
            }
            rate = ASC_FREQS[freqIdx];
        }
        int ch = chCfg == 7 ? 8 : Math.max(chCfg, 1); // chCfg 0=未指定，按 1 处理
        return new int[]{rate, ch};
    }

    /** 喂入一包 AAC，返回解码出的 S16LE 交错立体声帧；无输出返回空列表。 */
    public java.util.List<short[]> decode(byte[] data) {
        if (!opened) {
            throw new IllegalStateException("decoder not opened");
        }
        if (av_new_packet(packet, data.length) < 0) {
            throw new IllegalStateException("av_new_packet failed");
        }
        packet.data().put(data, 0, data.length);
        packet.size(data.length);
        if (avcodec_send_packet(ctx, packet) < 0) {
            av_packet_unref(packet);
            throw new IllegalStateException("avcodec_send_packet failed");
        }
        av_packet_unref(packet);

        List<short[]> chunks = new ArrayList<>();
        while (true) {
            int ret = avcodec_receive_frame(ctx, frame);
            if (ret == AVERROR_EAGAIN() || ret == AVERROR_EOF()) {
                break;
            }
            if (ret < 0) {
                throw new IllegalStateException("avcodec_receive_frame failed: " + ret);
            }
            int samples = frame.nb_samples();
            int channels = Math.min(frame.ch_layout().nb_channels(), 2);
            short[] out = new short[samples * 2];
            // FLTP 平面：每平面 samples×4B；javacpp 指针须显式 capacity
            // （不设 capacity 的 asBuffer() 剩余为 0 → BufferUnderflowException）
            for (int ch = 0; ch < channels; ch++) {
                FloatBuffer fb = frame.data(ch).capacity(samples * 4)
                        .asBuffer().asFloatBuffer();
                float[] tmp = new float[samples];
                fb.get(tmp, 0, samples);
                for (int i = 0; i < samples; i++) {
                    float v = Math.max(-1f, Math.min(1f, tmp[i]));
                    short s16 = (short) Math.round(v * 32767);
                    out[i * 2 + ch] = s16;
                    if (channels == 1) {
                        out[i * 2 + 1] = s16; // 单声道复制到右声道
                    }
                }
            }
            chunks.add(out);
            av_frame_unref(frame);
        }
        return chunks;
    }

    public int sampleRate() {
        return opened ? parsedRate : 48000;
    }

    public int channels() {
        return opened ? Math.min(parsedChannels, 2) : 2;
    }

    @Override
    public void close() {
        if (frame != null) {
            av_frame_unref(frame);
            av_free(frame);
            frame = null;
        }
        if (packet != null) {
            av_packet_unref(packet);
            av_free(packet);
            packet = null;
        }
        if (ctx != null) {
            avcodec_free_context(ctx); // 同时 av_free 掉 extradata（不得自行释放）
            ctx = null;
        }
        extradataRef = null;
        opened = false;
    }
}
