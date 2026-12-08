package com.uniscrcpy.core.record;

import org.bytedeco.ffmpeg.avcodec.AVPacket;
import org.bytedeco.ffmpeg.avformat.AVFormatContext;
import org.bytedeco.ffmpeg.avformat.AVIOContext;
import org.bytedeco.ffmpeg.avformat.AVStream;
import org.bytedeco.ffmpeg.avutil.AVDictionary;
import org.bytedeco.ffmpeg.avutil.AVRational;
import org.bytedeco.javacpp.BytePointer;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import org.bytedeco.ffmpeg.global.avformat;

import static org.bytedeco.ffmpeg.global.avcodec.AV_CODEC_ID_H264;
import static org.bytedeco.ffmpeg.global.avcodec.AV_PKT_FLAG_KEY;
import static org.bytedeco.ffmpeg.global.avcodec.av_new_packet;
import static org.bytedeco.ffmpeg.global.avcodec.av_packet_alloc;
import static org.bytedeco.ffmpeg.global.avcodec.av_packet_free;
import static org.bytedeco.ffmpeg.global.avcodec.av_packet_unref;
import static org.bytedeco.ffmpeg.global.avformat.AVFMT_GLOBALHEADER;
import static org.bytedeco.ffmpeg.global.avformat.AVFMT_NOFILE;
import static org.bytedeco.ffmpeg.global.avformat.av_interleaved_write_frame;
import static org.bytedeco.ffmpeg.global.avformat.av_write_trailer;
import static org.bytedeco.ffmpeg.global.avformat.avformat_alloc_output_context2;
import static org.bytedeco.ffmpeg.global.avformat.avformat_free_context;
import static org.bytedeco.ffmpeg.global.avformat.avformat_new_stream;
import static org.bytedeco.ffmpeg.global.avformat.avformat_write_header;
import static org.bytedeco.ffmpeg.global.avformat.avio_close;
import static org.bytedeco.ffmpeg.global.avformat.avio_open;
import static org.bytedeco.ffmpeg.global.avutil.AVMEDIA_TYPE_VIDEO;
import static org.bytedeco.ffmpeg.global.avutil.av_dict_free;
import static org.bytedeco.ffmpeg.global.avutil.av_dict_set;
import static org.bytedeco.ffmpeg.global.avutil.av_mallocz;
import static org.bytedeco.ffmpeg.global.avutil.av_rescale_q;

/**
 * H.264 Annex B → MP4 封装器（javacpp avformat 7.1，无转码）。
 *
 * <p>设计要点：</p>
 * <ul>
 * <li>参数集（SPS/PPS）就绪才写 header——录制中途启动时其前的包缓冲（64MB 上限）；
 *     scrcpy 客户端看门狗周期性 requestIDR，参数集很快到达。</li>
 * <li>时间戳：scrcpy 帧 meta 低 62 位 = 微秒 pts（config=1&lt;&lt;63、keyframe=1&lt;&lt;62），
 *     stream time_base 1/1_000_000 直接对齐；首帧 pts==0（部分 server 不给 pts）时
 *     整段退化为 fps 计数器模式。dts=pts（MediaCodec 无 B 帧）。</li>
 * <li>参数集变化（旋转后编码器重建、SPS 尺寸变化）→ 与官方 scrcpy 同语义：
 *     封当前文件自动开新段继续录（否则 moov 内维度与帧不符 = 播放损坏）；
 *     {@link #close()} 返回最后一段路径。</li>
 * <li>铁律：extradata 必须 av_mallocz + 64B padding（avformat_free_context 会对
 *     codecpar.extradata 调 av_free，JavaCPP malloc 指针会堆破坏 abort——
 *     同 H264Decoder/AacDecoder 的既有教训）。</li>
 * </ul>
 *
 * @Author: taxiao
 * WeChat：他晓
 * Github: https://github.com/taxiao213
 */
public final class Mp4Muxer {

    private static final org.slf4j.Logger log =
            org.slf4j.LoggerFactory.getLogger(Mp4Muxer.class);

    /** scrcpy server 帧 meta 标志位（与官方协议一致）。 */
    public static final long FLAG_CONFIG = 1L << 63;
    public static final long FLAG_KEY_FRAME = 1L << 62;
    /** 参数集就绪前的缓冲上限（约 4s 高码率流），超出丢弃最早的包。 */
    private static final int PENDING_CAP_BYTES = 64 * 1024 * 1024;
    private static final int EXTRADATA_PADDING = 64;

    private final Path baseFile;
    private final java.util.function.Supplier<int[]> dims;
    private final int fps;

    private AVFormatContext ctx;
    /** avio 持有者：javacpp @ByPtrPtr 对 null 字段回填会 SIGSEGV，必须显式持有（实测崩溃）。 */
    private AVIOContext io;
    private AVPacket pkt;
    private BytePointer extradataRef;
    /** write_header 后 muxer 实际采用的 stream time_base（pts 换算目标）。 */
    private AVRational streamTb;
    private List<byte[]> curSps = List.of();
    private List<byte[]> curPps = List.of();
    /** 参数集就绪前的待缓冲包（annexB + ptsAndFlags）。 */
    private final List<long[]> pendingMeta = new ArrayList<>();
    private final List<byte[]> pendingData = new ArrayList<>();
    private long pendingBytes;
    /** true = server 不提供 pts，整段退化为 fps 计数器模式。 */
    private boolean counterMode;
    private long frameIdx;
    private final List<Path> segments = new ArrayList<>();
    private Path currentPath;

    private Mp4Muxer(Path baseFile, java.util.function.Supplier<int[]> dims, int fps) {
        this.baseFile = baseFile;
        this.dims = dims;
        this.fps = fps > 0 ? fps : 60;
    }

    /** 创建封装器（此时不落盘；首个参数集到达才打开输出文件）。 */
    public static Mp4Muxer open(Path file, java.util.function.Supplier<int[]> dims, int fps) {
        return new Mp4Muxer(file, dims, fps);
    }

    /**
     * 写入一包 Annex B（config 包或视频帧包，scrcpy 逐包透传语义）。
     * 线程模型：仅帧读线程调用（ScrcpyStream 帧循环）， synchronized 防御 stopRecording 并发。
     */
    public synchronized void writePacket(byte[] annexB, long ptsAndFlags) {
        List<H264AnnexB.Nalu> nalus = H264AnnexB.parse(annexB);
        H264AnnexB.Params params = H264AnnexB.splitParams(nalus);
        boolean hasParams = !params.sps().isEmpty() || !params.pps().isEmpty();

        if (ctx == null) {
            if (params.sps().isEmpty() || params.pps().isEmpty()) {
                bufferPending(annexB, ptsAndFlags);
                return;
            }
            openStream(params.sps(), params.pps());
            flushPending();
        } else if (hasParams && !sameParams(params)) {
            // 参数集变化（旋转 → 编码器重建）：封当前段，开新段继续
            log.info("recording segment rotated: {} -> new file", currentPath.getFileName());
            finalizeSegment();
            openStream(params.sps(), params.pps());
        }
        if (!params.rest().isEmpty()) {
            writeFrame(H264AnnexB.toAvcc(params.rest()), ptsAndFlags, params.rest());
        }
    }

    /** 结束封装（写 trailer + faststart），返回最后一段路径；未录到任何画面返回 null。 */
    public synchronized Path close() {
        finalizeSegment();
        releasePending();
        return segments.isEmpty() ? null : segments.get(segments.size() - 1);
    }

    /** 已写出的段文件（日志/测试用）。 */
    public synchronized List<Path> segments() {
        return List.copyOf(segments);
    }

    // ---- 内部 ----

    private boolean sameParams(H264AnnexB.Params params) {
        return listEquals(params.sps(), curSps) && listEquals(params.pps(), curPps);
    }

    private static boolean listEquals(List<byte[]> a, List<byte[]> b) {
        if (a.size() != b.size()) {
            return false;
        }
        for (int i = 0; i < a.size(); i++) {
            if (!Arrays.equals(a.get(i), b.get(i))) {
                return false;
            }
        }
        return true;
    }

    private void bufferPending(byte[] annexB, long ptsAndFlags) {
        pendingData.add(annexB);
        pendingMeta.add(new long[]{ptsAndFlags});
        pendingBytes += annexB.length;
        while (pendingBytes > PENDING_CAP_BYTES && !pendingData.isEmpty()) {
            pendingBytes -= pendingData.get(0).length;
            pendingData.remove(0);
            pendingMeta.remove(0);
        }
    }

    private void flushPending() {
        List<byte[]> data = new ArrayList<>(pendingData);
        List<long[]> meta = new ArrayList<>(pendingMeta);
        releasePending();
        for (int i = 0; i < data.size(); i++) {
            writePacket(data.get(i), meta.get(i)[0]);
        }
    }

    private void releasePending() {
        pendingData.clear();
        pendingMeta.clear();
        pendingBytes = 0;
    }

    private void openStream(List<byte[]> sps, List<byte[]> pps) {
        curSps = List.copyOf(sps);
        curPps = List.copyOf(pps);
        try {
            currentPath = segments.isEmpty()
                    ? baseFile : baseFile.resolveSibling(insertSegmentTag(baseFile));
            ctx = new AVFormatContext(null);
            if (avformat_alloc_output_context2(ctx, null, "mp4",
                    currentPath.toString()) < 0 || ctx.oformat() == null) {
                throw new IOException("avformat_alloc_output_context2(mp4) 失败");
            }
            AVStream st = avformat_new_stream(ctx, null);
            if (st == null) {
                throw new IOException("avformat_new_stream 失败");
            }
            st.time_base().num(1).den(1_000_000);
            int[] wh = dims.get();
            var par = st.codecpar();
            par.codec_type(AVMEDIA_TYPE_VIDEO);
            par.codec_id(AV_CODEC_ID_H264);
            par.width(wh[0]);
            par.height(wh[1]);
            byte[] record = H264AnnexB.avcCRecord(sps, pps);
            // 铁律：av_mallocz + 64B 零 padding（释放方 av_free 对齐堆行为）
            byte[] padded = Arrays.copyOf(record, record.length + EXTRADATA_PADDING);
            extradataRef = new BytePointer(av_mallocz(padded.length));
            extradataRef.capacity(padded.length);
            extradataRef.put(padded, 0, padded.length);
            par.extradata(extradataRef);
            par.extradata_size(record.length);
            // mp4 (mov muxer) 是全局头格式：extradata 即 avcC，无需 codec flags
            if ((ctx.oformat().flags() & AVFMT_NOFILE) == 0) {
                io = new AVIOContext(null);
                if (avio_open(io, currentPath.toString(), avformat.AVIO_FLAG_WRITE) < 0) {
                    throw new IOException("avio_open 失败: " + currentPath);
                }
                ctx.pb(io);
            }
            AVDictionary opts = new AVDictionary(null);
            av_dict_set(opts, "movflags", "+faststart", 0);
            if (avformat_write_header(ctx, opts) < 0) {
                av_dict_free(opts);
                throw new IOException("avformat_write_header 失败");
            }
            av_dict_free(opts);
            // muxer 可能改写 time_base（mov 按 timescale 定）；之后 pts 全部换算到它
            streamTb = new AVRational().num(st.time_base().num()).den(st.time_base().den());
            if (pkt == null) {
                pkt = av_packet_alloc();
            }
            counterMode = false;
            frameIdx = 0;
            ptsBaseUs = -1;   // 分段后新文件时间轴各自归零
            segments.add(currentPath);
            log.info("recording segment opened: {}", currentPath);
        } catch (IOException e) {
            log.warn("mp4 muxer open failed: {}", e.toString());
            teardownContext();
        }
    }

    private static Path insertSegmentTag(Path base) {
        String name = base.getFileName().toString();
        int dot = name.lastIndexOf('.');
        int seg = 2;
        // 递增查找可用段名（同名文件已存在时 -3/-4…）
        Path candidate;
        do {
            String tagged = dot < 0 ? name + "-" + seg
                    : name.substring(0, dot) + "-" + seg + name.substring(dot);
            candidate = base.resolveSibling(tagged);
            if (!java.nio.file.Files.exists(candidate)) {
                return candidate.getFileName();
            }
            seg++;
        } while (seg < 100);
        return base.getFileName();
    }

    /**
     * 录屏时间轴 rebase 基准（-1=未设；openStream 分段时重置）。**必须 rebase**：
     * scrcpy 的帧 pts 是设备开机单调时钟微秒（实测 Pixel 4a 录 12s 文件 mvhd=1895s
     * ——正是开机偏移；播放器时间轴起点=开机时刻，进度条直接跳到最后，2026-12-09）。
     * 首样本 pts 作基准、全体减基准（官方 scrcpy 录屏同语义）；分段后各自归零。
     */
    private long ptsBaseUs = -1;

    private void writeFrame(byte[] avccData, long ptsAndFlags, List<H264AnnexB.Nalu> rest) {
        if (ctx == null) {
            return;
        }
        long ptsUs;
        if (counterMode) {
            ptsUs = frameIdx * 1_000_000L / fps;
        } else {
            ptsUs = ptsAndFlags & ~((1L << 63) | FLAG_KEY_FRAME);
            if (ptsUs == 0 && frameIdx == 0) {
                log.info("server 无 pts，录屏时间轴退化为 {}fps 计数器", fps);
                counterMode = true;
                ptsUs = 0;
            } else {
                if (ptsBaseUs < 0) {
                    ptsBaseUs = ptsUs;
                }
                ptsUs = Math.max(0, ptsUs - ptsBaseUs);
            }
        }
        frameIdx++;
        boolean key = (ptsAndFlags & FLAG_KEY_FRAME) != 0;
        for (H264AnnexB.Nalu n : rest) {
            if (n.type() == 5) {
                key = true;
            }
        }
        // 微秒 pts → muxer 实际 time_base（avformat_write_header 可能已改写）
        AVRational usBase = new AVRational().num(1).den(1_000_000);
        long ptsTicks = streamTb.num() == 1 && streamTb.den() == 1_000_000
                ? ptsUs : av_rescale_q(ptsUs, usBase, streamTb);
        try {
            if (av_new_packet(pkt, avccData.length) < 0) {
                throw new IOException("av_new_packet 失败");
            }
            pkt.data().position(0).put(avccData, 0, avccData.length);
            pkt.stream_index(0);
            pkt.pts(ptsTicks);
            pkt.dts(ptsTicks);
            pkt.duration(counterMode
                    ? av_rescale_q(1_000_000L / fps, usBase, streamTb) : 0);
            pkt.flags(key ? AV_PKT_FLAG_KEY : 0);
            if (av_interleaved_write_frame(ctx, pkt) < 0) {
                throw new IOException("av_interleaved_write_frame 失败");
            }
        } catch (IOException e) {
            log.warn("recording frame write failed: {}", e.toString());
        } finally {
            av_packet_unref(pkt);
        }
    }

    private void finalizeSegment() {
        if (ctx == null) {
            return;
        }
        try {
            av_write_trailer(ctx);
        } catch (RuntimeException e) {
            log.warn("av_write_trailer failed: {}", e.toString());
        }
        teardownContext();
    }

    private void teardownContext() {
        if (ctx != null) {
            if (io != null) {
                try {
                    avio_close(io);
                } catch (RuntimeException e) {
                    log.debug("avio_close failed: {}", e.toString());
                }
                io = null;
            }
            avformat_free_context(ctx); // 连同 codecpar.extradata（av_mallocz）一起释放
            ctx = null;
            extradataRef = null;
            streamTb = null;
        }
        if (pkt != null) {
            av_packet_free(pkt);
            pkt = null;
        }
    }
}
