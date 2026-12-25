package com.uniscrcpy.adapter.ios.session;

import org.bytedeco.ffmpeg.avcodec.AVCodec;
import org.bytedeco.ffmpeg.avcodec.AVCodecContext;
import org.bytedeco.ffmpeg.avcodec.AVPacket;
import org.bytedeco.ffmpeg.avutil.AVDictionary;
import org.bytedeco.ffmpeg.avutil.AVFrame;
import org.bytedeco.javacpp.BytePointer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import javax.crypto.Cipher;
import javax.crypto.spec.IvParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import javax.sound.sampled.AudioFormat;
import javax.sound.sampled.AudioSystem;
import javax.sound.sampled.LineUnavailableException;
import javax.sound.sampled.SourceDataLine;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.FloatBuffer;
import java.nio.ShortBuffer;
import java.util.Arrays;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.bytedeco.ffmpeg.global.avcodec.AV_CODEC_ID_AAC;
import static org.bytedeco.ffmpeg.global.avcodec.AV_CODEC_ID_ALAC;
import static org.bytedeco.ffmpeg.global.avcodec.av_new_packet;
import static org.bytedeco.ffmpeg.global.avcodec.av_packet_alloc;
import static org.bytedeco.ffmpeg.global.avcodec.av_packet_unref;
import static org.bytedeco.ffmpeg.global.avcodec.avcodec_alloc_context3;
import static org.bytedeco.ffmpeg.global.avcodec.avcodec_find_decoder;
import static org.bytedeco.ffmpeg.global.avcodec.avcodec_free_context;
import static org.bytedeco.ffmpeg.global.avcodec.avcodec_open2;
import static org.bytedeco.ffmpeg.global.avcodec.avcodec_receive_frame;
import static org.bytedeco.ffmpeg.global.avcodec.avcodec_send_packet;
import static org.bytedeco.ffmpeg.global.avutil.AVERROR_EAGAIN;
import static org.bytedeco.ffmpeg.global.avutil.AVERROR_EOF;
import static org.bytedeco.ffmpeg.global.avutil.AV_SAMPLE_FMT_FLTP;
import static org.bytedeco.ffmpeg.global.avutil.AV_SAMPLE_FMT_S16;
import static org.bytedeco.ffmpeg.global.avutil.AV_SAMPLE_FMT_S16P;
import static org.bytedeco.ffmpeg.global.avutil.av_frame_alloc;
import static org.bytedeco.ffmpeg.global.avutil.av_frame_unref;
import static org.bytedeco.ffmpeg.global.avutil.av_free;
import static org.bytedeco.ffmpeg.global.avutil.av_mallocz;

/**
 * AirPlay 镜像音频接收解码播放器（RAOP type=96，UDP RTP）：
 * <ul>
 *   <li>解密：AES-128-CBC/NoPadding（每包重置 IV；尾部 {@code len % 16} 字节明文保留）。</li>
 *   <li>解码：复用项目已有的 FFmpeg（avcodec）——支持 AAC-ELD（ct=8，AirPlay 镜像默认）、
 *       AAC-LC（ct=4）、ALAC（ct=2）与 PCM（ct=1）。</li>
 *   <li>播放：{@link SourceDataLine} 16-bit signed LE 立体声，支持 RTSP dB 音量实时缩放。</li>
 * </ul>
 * 仅服务 AirPlay 通道，不影响 iOS USB / Android / 鸿蒙。
 */
public final class AirPlayAudioPlayer implements AutoCloseable {

    private static final Logger log = LoggerFactory.getLogger(AirPlayAudioPlayer.class);

    public static final int CT_PCM = 1;
    public static final int CT_ALAC = 2;
    public static final int CT_AAC_LC = 4;
    public static final int CT_AAC_ELD = 8;

    private static final int RTP_HEADER_LEN = 12;
    private static final int RTP_PT_AUDIO = 96;

    /** AirPlay audioFormat 位图（公开协议定义）。 */
    static final long FMT_ALAC_44100_16_2 = 0x00040000L;
    static final long FMT_ALAC_44100_24_2 = 0x00080000L;
    static final long FMT_AAC_LC_44100_2 = 0x00400000L;
    static final long FMT_AAC_LC_48000_2 = 0x00800000L;
    static final long FMT_AAC_ELD_44100_2 = 0x01000000L;
    static final long FMT_AAC_ELD_48000_2 = 0x02000000L;

    private final byte[] primaryKey;
    private final byte[] fallbackKey;
    private final byte[] eiv;
    private final int ct;
    private final int sampleRate;
    private final int spf;
    private final int channels;

    private byte[] activeKey;
    private boolean keyLocked;
    private boolean fallbackTried;

    private Cipher cipher;
    private AVCodecContext ctx;
    private AVPacket packet;
    private AVFrame frame;
    private BytePointer extradataRef;
    private SourceDataLine line;

    private volatile float gain = 1.0f;
    private volatile boolean muted;
    private final AtomicBoolean closed = new AtomicBoolean(false);
    private final AtomicBoolean firstPktLogged = new AtomicBoolean(false);
    private final AtomicBoolean firstEncPktLogged = new AtomicBoolean(false);
    private final AtomicBoolean firstDecodedLogged = new AtomicBoolean(false);
    private int highestSeq = -1;
    private int dupDropped;
    private int decodeErrors;

    /**
     * 按 SETUP type=96 参数构造音频播放器。
     *
     * @param videoKeyBase SHA512(aeskey ‖ ecdh)[:16]（已配对）或原始 aeskey（未配对）
     * @param rawAesKey    FairPlay 解出的原始 16B aeskey（可选；首包解密试错回退用）
     * @param eiv          SETUP1 的 16B IV
     * @param ctRaw        compression type（0 时从 audioFormat 推断）
     * @param audioFormat  audioFormat 位图（0 时按 AAC-ELD 44100/2 默认）
     * @param spfRaw       samples per frame（0 时按编码默认）
     * @param srRaw        采样率（0 时从 audioFormat 推断，默认 44100）
     */
    public AirPlayAudioPlayer(byte[] videoKeyBase, byte[] rawAesKey, byte[] eiv,
                              int ctRaw, long audioFormat, int spfRaw, int srRaw) {
        this.primaryKey = videoKeyBase != null && videoKeyBase.length == 16
                ? videoKeyBase.clone() : null;
        this.fallbackKey = rawAesKey != null && rawAesKey.length == 16
                && !Arrays.equals(rawAesKey, this.primaryKey) ? rawAesKey.clone() : null;
        this.activeKey = this.primaryKey != null ? this.primaryKey : this.fallbackKey;
        this.eiv = eiv != null && eiv.length == 16 ? eiv.clone() : null;

        int[] resolved = resolveFormat(ctRaw, audioFormat, srRaw, spfRaw);
        this.ct = resolved[0];
        this.sampleRate = resolved[1];
        this.spf = resolved[2];
        this.channels = 2;
    }

    /** 解析 (ct, sampleRate, spf)。 */
    static int[] resolveFormat(int ctRaw, long audioFormat, int srRaw, int spfRaw) {
        int ct = ctRaw;
        int sr = srRaw;
        if (ct == 0) {
            if ((audioFormat & (FMT_AAC_ELD_44100_2 | FMT_AAC_ELD_48000_2)) != 0) {
                ct = CT_AAC_ELD;
            } else if ((audioFormat & (FMT_AAC_LC_44100_2 | FMT_AAC_LC_48000_2)) != 0) {
                ct = CT_AAC_LC;
            } else if ((audioFormat & (FMT_ALAC_44100_16_2 | FMT_ALAC_44100_24_2)) != 0) {
                ct = CT_ALAC;
            } else {
                ct = CT_AAC_ELD; // AirPlay 屏幕镜像默认 AAC-ELD
            }
        }
        if (sr <= 0) {
            if ((audioFormat & (FMT_AAC_ELD_48000_2 | FMT_AAC_LC_48000_2)) != 0) {
                sr = 48000;
            } else {
                sr = 44100;
            }
        }
        int spf = spfRaw > 0 ? spfRaw : switch (ct) {
            case CT_ALAC -> 352;
            case CT_AAC_LC -> 1024;
            default -> 480;
        };
        return new int[]{ct, sr, spf};
    }

    /** 构造 AAC-ELD / AAC-LC 的 AudioSpecificConfig。 */
    static byte[] buildAacAsc(int ct, int sampleRate, int channels) {
        int freqIdx = switch (sampleRate) {
            case 96000 -> 0;
            case 88200 -> 1;
            case 64000 -> 2;
            case 48000 -> 3;
            case 44100 -> 4;
            case 32000 -> 5;
            default -> 4;
        };
        int chCfg = Math.max(1, Math.min(2, channels));
        if (ct == CT_AAC_ELD) {
            // 5b esc(31) + 6b ext(7 -> AOT=39 AAC-ELD) + 4b freqIdx + 4b chCfg + 1b frameLen(480=1)
            int bits = (0x1F << 27) | (0x07 << 21) | (freqIdx << 17) | (chCfg << 13) | (1 << 12);
            return new byte[]{
                (byte) (bits >>> 24),
                (byte) (bits >>> 16),
                (byte) (bits >>> 8),
                (byte) bits
            };
        }
        // AAC-LC: 5b AOT(2) + 4b freqIdx + 4b chCfg + 3b zero
        int bits = (2 << 11) | (freqIdx << 7) | (chCfg << 3);
        return new byte[]{(byte) (bits >>> 8), (byte) bits};
    }

    /** 构造 ALAC magic cookie（36B，16-bit 立体声）。 */
    static byte[] buildAlacCookie(int spf, int sampleRate, int channels) {
        ByteBuffer b = ByteBuffer.allocate(36).order(ByteOrder.BIG_ENDIAN);
        b.putInt(36);                    // size
        b.put((byte) 'a').put((byte) 'l').put((byte) 'a').put((byte) 'c');
        b.putInt(0);                     // version/flags
        b.putInt(spf);                   // frameLength
        b.put((byte) 0);                 // compatibleVersion
        b.put((byte) 16);                // bitDepth
        b.put((byte) 40);                // pb
        b.put((byte) 10);                // mb
        b.put((byte) 14);                // kb
        b.put((byte) channels);          // numChannels
        b.putShort((short) 255);         // maxRun
        b.putInt(0);                     // maxFrameBytes
        b.putInt(0);                     // avgBitRate
        b.putInt(sampleRate);            // sampleRate
        return b.array();
    }

    /** 打开解码器与声卡输出行。 */
    public synchronized void start() throws LineUnavailableException {
        if (closed.get()) {
            return;
        }
        if (activeKey != null && eiv != null) {
            try {
                cipher = Cipher.getInstance("AES/CBC/NoPadding");
            } catch (Exception e) {
                throw new IllegalStateException("AES/CBC init failed", e);
            }
        }
        if (ct != CT_PCM) {
            int codecId = (ct == CT_ALAC) ? AV_CODEC_ID_ALAC : AV_CODEC_ID_AAC;
            AVCodec codec = avcodec_find_decoder(codecId);
            if (codec == null) {
                throw new IllegalStateException("FFmpeg 未找到音频解码器: codecId=" + codecId);
            }
            ctx = avcodec_alloc_context3(codec);
            ctx.sample_rate(sampleRate);
            byte[] extradata = (ct == CT_ALAC)
                    ? buildAlacCookie(spf, sampleRate, channels)
                    : buildAacAsc(ct, sampleRate, channels);
            byte[] padded = Arrays.copyOf(extradata, extradata.length + 64);
            extradataRef = new BytePointer(av_mallocz(padded.length));
            extradataRef.capacity(padded.length);
            extradataRef.put(padded, 0, padded.length);
            ctx.extradata(extradataRef);
            ctx.extradata_size(extradata.length);
            if (avcodec_open2(ctx, codec, (AVDictionary) null) < 0) {
                throw new IllegalStateException("音频解码器打开失败: ct=" + ct);
            }
            packet = av_packet_alloc();
            frame = av_frame_alloc();
        }
        AudioFormat fmt = new AudioFormat(sampleRate, 16, channels, true, false);
        line = AudioSystem.getSourceDataLine(fmt);
        // 低延迟播放缓冲（约 200ms），避免大缓冲堆积导致严重延迟
        int bufBytes = Math.max(4096, (sampleRate * channels * 2 * 200) / 1000);
        line.open(fmt, bufBytes);
        line.flush();
        line.start();
        log.info("AirPlay 音频已启动: ct={} {}Hz {}ch spf={} encrypted={}",
                ctName(ct), sampleRate, channels, spf, activeKey != null && eiv != null);
    }

    /** 设置 RTSP 音量（dB，-144 静音，0 最大）。 */
    public void setVolumeDb(float db) {
        if (db <= -144.0f) {
            gain = 0.0f;
        } else if (db >= 0.0f) {
            gain = 1.0f;
        } else {
            gain = (float) Math.pow(10.0, db / 20.0);
        }
    }

    /** 静音开关：关闭投屏窗口时立即静音并清空播放缓冲（不中断 AirPlay 会话）。 */
    public void setMuted(boolean muted) {
        this.muted = muted;
        SourceDataLine l = this.line;
        if (muted && l != null) {
            try {
                l.flush();
            } catch (RuntimeException ignored) {
                // 声卡并发关闭忽略
            }
        }
        if (!muted) {
            highestSeq = -1;
        }
    }

    /** 处理一个收到的 UDP RTP 音频包。 */
    public synchronized void onRtpPacket(byte[] data, int length) {
        if (closed.get() || line == null || muted || length <= RTP_HEADER_LEN) {
            return;
        }
        int pt = data[1] & 0x7F;
        if (pt != RTP_PT_AUDIO) {
            return;
        }
        // iOS AirPlay 镜像音频会交错重发冗余包（实测 seq 25397,25397,25398,25397,25399,25398...），
        // 不过滤会把每帧播 2-3 遍 → 慢速、杂音、延迟越滚越大（2026-12-25 日志实锤）。
        int seq = ((data[2] & 0xFF) << 8) | (data[3] & 0xFF);
        if (highestSeq >= 0) {
            int diff = (short) (seq - highestSeq);
            if (diff <= 0 && diff > -1000) {
                dupDropped++;
                if (dupDropped <= 5 || dupDropped % 500 == 0) {
                    log.debug("AirPlay 音频丢弃冗余/旧包 #{}: seq={} (highest={})",
                            dupDropped, seq, highestSeq);
                }
                return;
            }
        }
        highestSeq = seq;
        byte[] payload = Arrays.copyOfRange(data, RTP_HEADER_LEN, length);
        boolean isEncrypted = payload.length >= 16 && activeKey != null && eiv != null;
        if (firstPktLogged.compareAndSet(false, true)) {
            log.info("AirPlay 收到首包音频 RTP: pt={} len={}B seq={} encrypted={}",
                    pt, payload.length, seq, activeKey != null && eiv != null);
        }
        byte[] plain = decryptPayload(payload, activeKey);
        if (ct == CT_PCM) {
            playBigEndianPcm(plain);
            return;
        }
        boolean ok = decodeAndPlay(plain);
        if (isEncrypted) {
            if (firstEncPktLogged.compareAndSet(false, true)) {
                log.info("AirPlay 首包加密音频尝试: len={}B key=primary ok={}", payload.length, ok);
            }
            // 仅在真正经过 AES 解密（len >= 16）的包上判定/锁定密钥：
            // 此前首包是 4B 未加密静音帧，跳过解密却直接 keyLocked=true，
            // 导致若真机需原始 aeskey 则永久用错密钥 → 慢速杂音（2026-12-25 实锤）
            if (!ok && !keyLocked && !fallbackTried && fallbackKey != null) {
                fallbackTried = true;
                byte[] altPlain = decryptPayload(payload, fallbackKey);
                if (decodeAndPlay(altPlain)) {
                    activeKey = fallbackKey;
                    keyLocked = true;
                    log.info("AirPlay 音频密钥自动回退至原始 aeskey 成功");
                } else {
                    log.warn("AirPlay 加密音频两种密钥均解码失败（len={}B）", payload.length);
                }
            } else if (ok) {
                keyLocked = true;
            }
        }
    }

    /** AES-128-CBC/NoPadding 解密，每包重置 IV；尾部不足 16B 保持明文。 */
    byte[] decryptPayload(byte[] payload, byte[] key) {
        if (key == null || eiv == null || cipher == null) {
            return payload;
        }
        int blockBytes = (payload.length / 16) * 16;
        if (blockBytes == 0) {
            return payload;
        }
        try {
            cipher.init(Cipher.DECRYPT_MODE,
                    new SecretKeySpec(key, "AES"), new IvParameterSpec(eiv));
            byte[] out = Arrays.copyOf(payload, payload.length);
            byte[] dec = cipher.doFinal(payload, 0, blockBytes);
            System.arraycopy(dec, 0, out, 0, dec.length);
            return out;
        } catch (Exception e) {
            log.debug("AirPlay 音频解密失败: {}", e.toString());
            return payload;
        }
    }

    private boolean decodeAndPlay(byte[] payload) {
        if (ctx == null || packet == null || frame == null || payload.length == 0) {
            return false;
        }
        av_packet_unref(packet);
        if (av_new_packet(packet, payload.length) < 0) {
            return false;
        }
        packet.data().position(0).put(payload, 0, payload.length);
        int sendRet = avcodec_send_packet(ctx, packet);
        av_packet_unref(packet);
        if (sendRet < 0) {
            if (++decodeErrors <= 5 || decodeErrors % 200 == 0) {
                log.debug("AirPlay 音频 send_packet 失败 #{}: {}", decodeErrors, sendRet);
            }
            return false;
        }
        boolean produced = false;
        while (true) {
            av_frame_unref(frame);
            int ret = avcodec_receive_frame(ctx, frame);
            if (ret == AVERROR_EAGAIN() || ret == AVERROR_EOF()) {
                break;
            }
            if (ret < 0) {
                if (++decodeErrors <= 5 || decodeErrors % 200 == 0) {
                    log.debug("AirPlay 音频 receive_frame 失败 #{}: {}", decodeErrors, ret);
                }
                break;
            }
            byte[] pcmLe = frameToS16Le(frame);
            if (pcmLe.length > 0) {
                applyGain(pcmLe, gain);
                line.write(pcmLe, 0, pcmLe.length);
                produced = true;
                if (firstDecodedLogged.compareAndSet(false, true)) {
                    log.info("AirPlay 首帧音频播放成功: {} samples fmt={} {}Hz {}ch",
                            frame.nb_samples(), frame.format(), sampleRate,
                            frame.ch_layout().nb_channels());
                }
            }
        }
        return produced;
    }

    private void playBigEndianPcm(byte[] be) {
        int n = be.length & ~1;
        if (n <= 0) {
            return;
        }
        byte[] le = new byte[n];
        for (int i = 0; i < n; i += 2) {
            le[i] = be[i + 1];
            le[i + 1] = be[i];
        }
        applyGain(le, gain);
        line.write(le, 0, n);
    }

    private static byte[] frameToS16Le(AVFrame f) {
        int samples = f.nb_samples();
        int srcCh = Math.max(1, f.ch_layout().nb_channels());
        int fmt = f.format();
        byte[] out = new byte[samples * 4]; // 立体声 S16LE
        if (fmt == AV_SAMPLE_FMT_FLTP) {
            float[] left = new float[samples];
            float[] right = srcCh >= 2 ? new float[samples] : left;
            FloatBuffer lb = f.data(0).capacity((long) samples * 4)
                    .asByteBuffer().order(ByteOrder.nativeOrder()).asFloatBuffer();
            lb.get(left, 0, samples);
            if (srcCh >= 2) {
                FloatBuffer rb = f.data(1).capacity((long) samples * 4)
                        .asByteBuffer().order(ByteOrder.nativeOrder()).asFloatBuffer();
                rb.get(right, 0, samples);
            }
            for (int i = 0; i < samples; i++) {
                short l = (short) Math.round(Math.max(-1f, Math.min(1f, left[i])) * 32767f);
                short r = (short) Math.round(Math.max(-1f, Math.min(1f, right[i])) * 32767f);
                writeS16Le(out, i * 4, l, r);
            }
            return out;
        }
        if (fmt == AV_SAMPLE_FMT_S16P) {
            short[] left = new short[samples];
            short[] right = srcCh >= 2 ? new short[samples] : left;
            ShortBuffer lb = f.data(0).capacity((long) samples * 2)
                    .asByteBuffer().order(ByteOrder.nativeOrder()).asShortBuffer();
            lb.get(left, 0, samples);
            if (srcCh >= 2) {
                ShortBuffer rb = f.data(1).capacity((long) samples * 2)
                        .asByteBuffer().order(ByteOrder.nativeOrder()).asShortBuffer();
                rb.get(right, 0, samples);
            }
            for (int i = 0; i < samples; i++) {
                writeS16Le(out, i * 4, left[i], right[i]);
            }
            return out;
        }
        if (fmt == AV_SAMPLE_FMT_S16) {
            ShortBuffer sb = f.data(0).capacity((long) samples * srcCh * 2)
                    .asByteBuffer().order(ByteOrder.nativeOrder()).asShortBuffer();
            for (int i = 0; i < samples; i++) {
                short l = sb.get(i * srcCh);
                short r = srcCh >= 2 ? sb.get(i * srcCh + 1) : l;
                writeS16Le(out, i * 4, l, r);
            }
            return out;
        }
        return new byte[0];
    }

    private static void writeS16Le(byte[] out, int off, short l, short r) {
        out[off] = (byte) l;
        out[off + 1] = (byte) (l >>> 8);
        out[off + 2] = (byte) r;
        out[off + 3] = (byte) (r >>> 8);
    }

    private static void applyGain(byte[] pcmLe, float g) {
        if (g >= 0.999f) {
            return;
        }
        if (g <= 0.001f) {
            Arrays.fill(pcmLe, (byte) 0);
            return;
        }
        for (int i = 0; i + 1 < pcmLe.length; i += 2) {
            int s = (short) ((pcmLe[i] & 0xFF) | (pcmLe[i + 1] << 8));
            int scaled = Math.max(Short.MIN_VALUE, Math.min(Short.MAX_VALUE, Math.round(s * g)));
            pcmLe[i] = (byte) scaled;
            pcmLe[i + 1] = (byte) (scaled >>> 8);
        }
    }

    private static String ctName(int ct) {
        return switch (ct) {
            case CT_PCM -> "PCM";
            case CT_ALAC -> "ALAC";
            case CT_AAC_LC -> "AAC-LC";
            case CT_AAC_ELD -> "AAC-ELD";
            default -> "ct=" + ct;
        };
    }

    @Override
    public synchronized void close() {
        if (!closed.compareAndSet(false, true)) {
            return;
        }
        if (line != null) {
            try {
                line.stop();
                line.close();
            } catch (RuntimeException ignored) {
                // 声卡关闭竞态忽略
            }
            line = null;
        }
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
            avcodec_free_context(ctx); // 同时释放 extradata
            ctx = null;
        }
        extradataRef = null;
    }
}
