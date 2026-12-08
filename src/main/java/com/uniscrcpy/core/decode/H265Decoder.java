package com.uniscrcpy.core.decode;

import org.bytedeco.ffmpeg.avcodec.AVCodec;
import org.bytedeco.ffmpeg.avcodec.AVCodecContext;
import org.bytedeco.ffmpeg.avcodec.AVPacket;
import org.bytedeco.ffmpeg.avutil.AVFrame;
import org.bytedeco.ffmpeg.avutil.AVDictionary;
import org.bytedeco.ffmpeg.swscale.SwsContext;
import org.bytedeco.javacpp.BytePointer;
import org.bytedeco.javacpp.PointerPointer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.nio.ByteOrder;
import java.nio.IntBuffer;
import java.util.ArrayList;
import java.util.List;

import static org.bytedeco.ffmpeg.global.avcodec.AV_CODEC_ID_HEVC;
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
import static org.bytedeco.ffmpeg.global.avutil.AV_NOPTS_VALUE;
import static org.bytedeco.ffmpeg.global.avutil.av_frame_alloc;
import static org.bytedeco.ffmpeg.global.avutil.av_frame_unref;
import static org.bytedeco.ffmpeg.global.avutil.av_free;
import static org.bytedeco.ffmpeg.global.avutil.av_mallocz;
import static org.bytedeco.ffmpeg.global.swscale.SWS_BILINEAR;
import static org.bytedeco.ffmpeg.global.swscale.sws_freeContext;
import static org.bytedeco.ffmpeg.global.swscale.sws_getContext;
import static org.bytedeco.ffmpeg.global.swscale.sws_scale;

/**
 * H.265 (HEVC) Annex B 解码器，结构与 {@link H264Decoder} 完全对应：
 * iphone-control daemon 的 screen_stream op 推 HEVC Main@L4.1 实时码流
 * （codec 元数据 "hvc1.1.6.L123.B0"，1080x2340 实测 30fps+）。
 *
 * <p>H.265 NAL 与 H.264 的差异：NAL header 2 字节，type = (b0 &gt;&gt; 1) &amp; 0x3F；
 * VPS=32 / SPS=33 / PPS=34；VCL slice 为 0..31（IDR=19/20）。</p>
 *
 * @Author: taxiao
 * Github: https://github.com/taxiao213
 */
public final class H265Decoder implements AutoCloseable {

    private static final Logger log = LoggerFactory.getLogger(H265Decoder.class);

    private final AVCodecContext ctx;
    private final AVPacket packet;
    private final AVFrame frame;
    /** extradata 底层缓冲（av_mallocz 分配，所有权归 ctx，由 avcodec_free_context 释放）。 */
    private BytePointer paramSetsRef;

    private SwsContext sws;
    /** 设备逻辑点基准（竖放，如 iPhone 12 mini 414x896；-1=不裁）。裁切目标由
     *  {@link #alignCrop} 按实际编码帧定标——编码倍率设备间不同（12 mini @2x、
     *  iPhone18,5 @3x），硬编码 ×2 会把 3x 流裁成 66% 放大画面（2026-12-07 实锤）。 */
    private volatile int displayW = -1;
    private volatile int displayH = -1;

    /** 设置逻辑点基准（如 iPhone 12 mini 414x896；须在首帧解码前调用）。 */
    public void setDisplaySize(int w, int h) {
        displayW = w;
        displayH = h;
    }

    /**
     * 显示区裁切目标（纯函数，可测）：按实际编码帧对逻辑点基准定标。
     * 倍率 = round(coded/ref)（对齐 padding 只会抬高比值，round 即真实倍率）；
     * **两轴倍率一致才裁**——不一致说明基准与流几何失配（折叠过渡帧/陈旧点距缓存），
     * 宁可保留对齐边也不切真实内容。返回竖放语义 [裁切宽, 裁切高]（调用方随帧方向
     * 互换）；无法可靠定标返回 null（不裁）。
     */
    static int[] alignCrop(int codedW, int codedH, int refW, int refH) {
        if (refW <= 0 || refH <= 0 || codedW <= 0 || codedH <= 0) {
            return null;
        }
        int scaleW = (int) Math.round((double) codedW / refW);
        int scaleH = (int) Math.round((double) codedH / refH);
        if (scaleW < 1 || scaleW != scaleH) {
            return null;
        }
        return new int[]{refW * scaleW, refH * scaleH};
    }
    /** 零拷贝环形原生缓冲：解码直接写入，VideoFrame 持 IntBuffer 视图（同 H264Decoder 教训）。 */
    private static final int RING_SIZE = 4;
    private BytePointer[] rgbaRing;
    private IntBuffer[] viewRing;
    private PointerPointer<BytePointer>[] dstDataRing;
    private org.bytedeco.javacpp.IntPointer[] dstLinesizeRing;
    private int ringIdx;
    private int imgW;
    private int imgH;
    private int outW;
    private int outH;
    private boolean closed;

    public H265Decoder() {
        this(null);
    }

    /**
     * @param annexBParams Annex B 形态的 VPS/SPS/PPS（可为 null）。
     *                     同 H264Decoder：参数集以 extradata 在 open 前注入，
     *                     规避帧级多线程下带内参数集传播竞态（紧随 IDR 会 INVALIDDATA）。
     */
    public H265Decoder(byte[] annexBParams) {
        AVCodec codec = avcodec_find_decoder(AV_CODEC_ID_HEVC);
        if (codec == null) {
            throw new IllegalStateException("ffmpeg 中未找到 H.265/HEVC 解码器");
        }
        ctx = avcodec_alloc_context3(codec);
        // thread_count=1：帧级多线程会缓冲 3-4 帧才吐首帧（首帧延迟/静止画面卡顿根因）。
        // 投屏要低延迟，单线程解码首帧即出（iOS HEVC 软解压力小，用户实测 2026-12-02）。
        ctx.thread_count(1);
        if (annexBParams != null && annexBParams.length > 0) {
            // FFmpeg 要求 extradata 尾部带 AV_INPUT_BUFFER_PADDING_SIZE(64) 个零字节；
            // 必须用 av_mallocz 分配（avcodec_free_context 会对 extradata 调 av_free）
            byte[] padded = java.util.Arrays.copyOf(annexBParams, annexBParams.length + 64);
            paramSetsRef = new BytePointer(av_mallocz(padded.length));
            paramSetsRef.capacity(padded.length);
            paramSetsRef.put(padded, 0, padded.length);
            ctx.extradata(paramSetsRef);
            ctx.extradata_size(annexBParams.length);
        }
        if (avcodec_open2(ctx, codec, (AVDictionary) null) < 0) {
            throw new IllegalStateException("avcodec_open2 失败 (HEVC)");
        }
        packet = av_packet_alloc();
        frame = av_frame_alloc();
        log.debug("avcodec h265 decoder opened, extradata={}",
                annexBParams == null ? 0 : annexBParams.length);
    }

    /** 投喂一个完整 access unit；解出一帧则返回，否则返回 null。 */
    public synchronized VideoFrame decode(byte[] annexB) {
        return decode(annexB, 0, 0);
    }

    /** 同上，但限制输出尺寸上限（同 H264Decoder 语义）。 */
    public synchronized VideoFrame decode(byte[] annexB, int maxOutW, int maxOutH) {
        if (closed) {
            return null;
        }
        av_packet_unref(packet);
        if (av_new_packet(packet, annexB.length) < 0) {
            throw new IllegalStateException("av_new_packet 失败");
        }
        packet.data().position(0).put(annexB, 0, annexB.length);
        packet.pts(AV_NOPTS_VALUE);
        VideoFrame drained = null;
        int ret = avcodec_send_packet(ctx, packet);
        if (ret == AVERROR_EAGAIN()) {
            drained = receiveOne(maxOutW, maxOutH);
            ret = avcodec_send_packet(ctx, packet);
        }
        av_packet_unref(packet);
        if (ret < 0) {
            if (hasVclNal(annexB)) {
                log.warn("send_packet failed (HEVC): {}", ret);
            } else {
                log.debug("parameter-only packet consumed (HEVC): {}", ret);
            }
            return drained;
        }
        VideoFrame f = receiveOne(maxOutW, maxOutH);
        return f != null ? f : drained;
    }

    /** 是否含 VCL NAL（H.265：type 0..31）。 */
    static boolean hasVclNal(byte[] data) {
        return findNal(data, t -> t >= 0 && t <= 31);
    }

    /** 是否为纯参数集（含 VPS/SPS/PPS 且无 VCL slice）。 */
    public static boolean isParameterSets(byte[] data) {
        boolean[] hasParams = {false};
        boolean vcl = findNal(data, t -> {
            if (t == 32 || t == 33 || t == 34) {
                hasParams[0] = true;
            }
            return t >= 0 && t <= 31;
        });
        return hasParams[0] && !vcl;
    }

    /**
     * 从一条消息中切出 VPS/SPS/PPS（含起始码，拼接返回）。
     * daemon screen_stream 首条视频消息是 参数集+IDR 合体：
     * 先用本方法提取参数集建解码器（extradata），整条消息再照常喂入。
     * 无参数集时返回 null。
     */
    public static byte[] extractParams(byte[] data) {
        List<int[]> ranges = new ArrayList<>();
        int n = data.length;
        int i = 0;
        while (i + 4 < n) {
            if (data[i] == 0 && data[i + 1] == 0 && (data[i + 2] == 1
                    || (data[i + 2] == 0 && data[i + 3] == 1))) {
                int scLen = data[i + 2] == 1 ? 3 : 4;
                int nalPos = i + scLen;
                if (nalPos + 1 < n) {
                    int nalType = (data[nalPos] >> 1) & 0x3F;
                    if (nalType == 32 || nalType == 33 || nalType == 34) {
                        // 该 NAL 的结束 = 下一个 start code 或流尾
                        int next = findNextStart(data, nalPos);
                        ranges.add(new int[]{i, next});
                    }
                }
                i = nalPos + 1;
            } else {
                i++;
            }
        }
        if (ranges.isEmpty()) {
            return null;
        }
        int total = 0;
        for (int[] r : ranges) {
            total += r[1] - r[0];
        }
        byte[] out = new byte[total];
        int off = 0;
        for (int[] r : ranges) {
            System.arraycopy(data, r[0], out, off, r[1] - r[0]);
            off += r[1] - r[0];
        }
        return out;
    }

    /**
     * 剥掉消息里的 VPS/SPS/PPS（返回仅剩 IDR/普通帧部分）。
     * 带内参数集与帧级多线程解码器有传播竞态（H264Decoder 教训：紧随 IDR 会
     * INVALIDDATA/花屏）——参数集一律走 extradata，消息内参数集喂入前剥除。
     * 无参数集时返回原数组引用；剥完为空时返回 null（无需喂入）。
     *
     * <p>实现教训：区间切割再 arraycopy 的两遍扫描会因起始码匹配歧义产生
     * 负长度（泵线程 ArrayIndexOutOfBoundsException 崩死 → 全部丢帧），
     * 必须用单遍顺序复制——跳过参数集区间、其余逐字节落盘，不可能越界。</p>
     */
    public static byte[] stripParams(byte[] data) {
        int n = data.length;
        byte[] out = new byte[n];
        int w = 0;
        int i = 0;
        boolean found = false;
        while (i < n) {
            int scLen = 0;
            if (i + 2 < n && data[i] == 0 && data[i + 1] == 0 && data[i + 2] == 1) {
                scLen = 3;
            } else if (i + 3 < n && data[i] == 0 && data[i + 1] == 0
                    && data[i + 2] == 0 && data[i + 3] == 1) {
                scLen = 4;
            }
            if (scLen == 0) {
                out[w++] = data[i++];
                continue;
            }
            int nalPos = i + scLen;
            if (nalPos + 1 >= n) {
                // 不完整 NAL（截断流尾）：原样保留剩余字节
                while (i < n) {
                    out[w++] = data[i++];
                }
                break;
            }
            int nalType = (data[nalPos] >> 1) & 0x3F;
            int next = findNextStart(data, nalPos);
            if (nalType == 32 || nalType == 33 || nalType == 34) {
                found = true;      // 跳过参数集 NAL（连同其起始码）
                i = next;
            } else {
                while (i < next) {
                    out[w++] = data[i++];
                }
            }
        }
        if (!found) {
            return data;
        }
        return w == 0 ? null : java.util.Arrays.copyOf(out, w);
    }

    /** 从 from 起找下一个 Annex B 起始码；找不到返回 data.length。 */
    private static int findNextStart(byte[] data, int from) {
        int n = data.length;
        for (int i = from; i + 3 < n; i++) {
            if (data[i] == 0 && data[i + 1] == 0 && (data[i + 2] == 1
                    || (data[i + 2] == 0 && i + 4 < n && data[i + 3] == 0 && data[i + 4] == 1))) {
                return i;
            }
        }
        return n;
    }

    /** 通用 NAL 遍历：对每个 NAL type 调 matcher，返回是否命中。 */
    private static boolean findNal(byte[] data, java.util.function.IntPredicate matcher) {
        int n = data.length;
        int i = 0;
        while (i + 4 < n) {
            if (data[i] == 0 && data[i + 1] == 0 && (data[i + 2] == 1
                    || (data[i + 2] == 0 && data[i + 3] == 1))) {
                int nalPos = data[i + 2] == 1 ? i + 3 : i + 4;
                if (nalPos + 1 < n) {
                    int nalType = (data[nalPos] >> 1) & 0x3F;
                    if (matcher.test(nalType)) {
                        return true;
                    }
                }
                i = nalPos + 1;
            } else {
                i++;
            }
        }
        return false;
    }

    private VideoFrame receiveOne(int maxOutW, int maxOutH) {
        VideoFrame result = null;
        while (true) {
            av_frame_unref(frame);
            int ret = avcodec_receive_frame(ctx, frame);
            if (ret == AVERROR_EAGAIN() || ret == AVERROR_EOF()) {
                break;
            }
            if (ret < 0) {
                log.warn("receive_frame failed (HEVC): {}", ret);
                break;
            }
            // 按流原样展示（用户定稿 2026-12-01）：daemon screen_stream 的 832x1808
            // 就是完整画面（iPhone 12 mini logical 416x904×2），不做 conformance
            // window 裁切——此前裁切导致 iPhone 屏幕圆角弧被裁成直角观感
            result = convert(frame, maxOutW, maxOutH);
        }
        return result;
    }

    private VideoFrame convert(AVFrame f, int maxOutW, int maxOutH) {
        int w = f.width();
        int h = f.height();
        // 显示区裁切：去掉编码对齐填充边（右/底、左上锚定——2026-12-07 探针实测）。
        // **裁切目标须随帧方向自适应**：基准以竖放点距传入（如 390x844），横屏帧
        // （raw 2576x1184）先交换基准为 844x390 再定标——否则竖屏基准把横屏宽帧 chop
        // 成方形，投屏不跟随旋转（用户实测 2026-12-02 iOS 横屏错乱根因）。
        int dw = displayW, dh = displayH;
        if (dw > 0 && dh > 0 && (w > h) != (dw > dh)) {
            int t = dw; dw = dh; dh = t;
        }
        // 逻辑点基准 → 按实际编码帧定标裁切（编码倍率设备间不同：12 mini @2x、
        // iPhone18,5 @3x；硬编码 ×2 把 3x 流裁成 66% 放大画面——2026-12-07 实锤）。
        // 定标失败（两轴倍率不一致/基准无效）→ 不裁（宁留对齐边不切内容），
        // 绝不拿裸点值当裁切像素用
        int[] crop = alignCrop(w, h, dw, dh);
        if (crop != null) {
            if (crop[0] < w) {
                w = crop[0];
            }
            if (crop[1] < h) {
                h = crop[1];
            }
        }
        int[] out = H264Decoder.fitOut(w, h, maxOutW, maxOutH);
        ensureScaler(w, h, f.format(), out[0], out[1]);
        ringIdx = (ringIdx + 1) % RING_SIZE;
        sws_scale(sws, f.data(), f.linesize(), 0, h, dstDataRing[ringIdx], dstLinesizeRing[ringIdx]);
        long pts = f.pts() == AV_NOPTS_VALUE ? -1 : f.pts();
        return new VideoFrame(out[0], out[1], viewRing[ringIdx], pts, -1);
    }

    private void ensureScaler(int w, int h, int srcFormat, int ow, int oh) {
        if (sws != null && imgW == w && imgH == h && outW == ow && outH == oh) {
            return;
        }
        if (sws != null) {
            sws_freeContext(sws);
        }
        // 旧环形缓冲不主动 deallocate（渲染线程可能仍持有旧帧视图，use-after-free）
        rgbaRing = null;
        viewRing = null;
        dstDataRing = null;
        dstLinesizeRing = null;
        imgW = w;
        imgH = h;
        outW = ow;
        outH = oh;
        sws = sws_getContext(w, h, srcFormat, ow, oh,
                org.bytedeco.ffmpeg.global.avutil.AV_PIX_FMT_ARGB, SWS_BILINEAR, null, null,
                (org.bytedeco.javacpp.DoublePointer) null);
        if (sws == null) {
            throw new IllegalStateException("sws_getContext 失败");
        }
        rgbaRing = new BytePointer[RING_SIZE];
        viewRing = new IntBuffer[RING_SIZE];
        dstDataRing = new PointerPointer[RING_SIZE];
        dstLinesizeRing = new org.bytedeco.javacpp.IntPointer[RING_SIZE];
        for (int i = 0; i < RING_SIZE; i++) {
            rgbaRing[i] = new BytePointer((long) ow * oh * 4);
            viewRing[i] = rgbaRing[i].asByteBuffer().order(ByteOrder.BIG_ENDIAN).asIntBuffer();
            dstDataRing[i] = new PointerPointer<>(rgbaRing[i], null);
            dstLinesizeRing[i] = new org.bytedeco.javacpp.IntPointer(1);
            dstLinesizeRing[i].put(0, ow * 4);
        }
        ringIdx = -1;
        log.info("h265 decoder scaler ready {}x{} -> {}x{}", w, h, ow, oh);
    }

    @Override
    public synchronized void close() {
        if (closed) {
            return;
        }
        closed = true;
        if (sws != null) {
            sws_freeContext(sws);
            sws = null;
        }
        rgbaRing = null;
        viewRing = null;
        dstDataRing = null;
        dstLinesizeRing = null;
        if (ctx != null) {
            avcodec_free_context(ctx);
        }
    }
}
