package com.hnscrcpy.adapter.android.scrcpy;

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

    /** extradata = AudioSpecificConfig（来自流的 config 包）。 */
    public void open(byte[] asc) {
        ctx = avcodec_alloc_context3(avcodec_find_decoder(AV_CODEC_ID_AAC));
        ctx.extradata(new BytePointer(asc));
        ctx.extradata_size(asc.length);
        if (avcodec_open2(ctx, avcodec_find_decoder(AV_CODEC_ID_AAC),
                (org.bytedeco.ffmpeg.avutil.AVDictionary) null) < 0) {
            throw new IllegalStateException("AAC decoder open failed");
        }
        opened = true;
        packet = av_packet_alloc();
        frame = av_frame_alloc();
        log.info("AAC decoder opened: {}Hz {}ch", ctx.sample_rate(), ctx.ch_layout().nb_channels());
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
            for (int ch = 0; ch < channels; ch++) {
                FloatBuffer fb = frame.data(ch).asBuffer().asFloatBuffer();
                float[] tmp = new float[samples];
                fb.get(tmp, 0, samples);
                for (int i = 0; i < samples; i++) {
                    float v = Math.max(-1f, Math.min(1f, tmp[i]));
                    out[i * 2 + ch] = (short) Math.round(v * 32767);
                }
            }
            chunks.add(out);
            av_frame_unref(frame);
        }
        return chunks;
    }

    public int sampleRate() {
        return opened ? ctx.sample_rate() : 48000;
    }

    public int channels() {
        return opened ? Math.min(ctx.ch_layout().nb_channels(), 2) : 2;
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
            avcodec_free_context(ctx);
            ctx = null;
        }
        opened = false;
    }
}
