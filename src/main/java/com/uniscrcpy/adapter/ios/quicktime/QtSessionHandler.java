package com.uniscrcpy.adapter.ios.quicktime;

import java.io.Closeable;
import java.io.IOException;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;

import com.uniscrcpy.adapter.FrameSink;

/**
 * QuickTime AV 会话状态机（USB bulk 端点上跑）。
 * 实现 qvh screencapture/messageprocessor.go 的消息处理流程，喂给 USB bulk 端点的读写器。
 *
 * <p>握手顺序（协议文档 §2.1）：
 * <pre>
 *   1. 启用隐藏 USB 配置 (libusb Control)
 *   2. claim bulk endpoints + 等 PING
 *   3. 收 PING → 回 PING
 *   4. SYNC CWPA → 创建本地 audio clock → 回 CWPA-RPLY（含本地 clockRef）→ 发 HPD1 + HPA1
 *   5. SYNC AFMT → 回 AFMT-RPLY（Error=0）
 *   6. SYNC CVRP → 回 CVRP-RPLY（本地 video clockRef）→ 立即发 NEED(deviceClockRef)
 *   7. ASYN SPRP ×2（忽略）
 *   8. SYNC CLOK → 创建本地 clock2 → 回 CLOK-RPLY
 *   9. SYNC TIME ×2 → 回 TIME-RPLY(CMTime for clock2)
 *  10. 收 ASYN FEED → 解析 CMSampleBuffer → 回 NEED
 *      收 ASYN EAT  → 解析 PCM
 *      ASYN RELS ×2 → 关闭信号
 * </pre>
 *
 * <p>停止顺序：
 * <pre>
 *   1. HPA0(deviceAudioClockRef)
 *   2. HPD0()
 *   3. SYNC STOP → 回 STOP-RPLY
 *   4. ASYN RELS ×2
 *   5. 释放端点 + 切回 usbmux config
 * </pre>
 *
 * @author taxiao
 */
public class QtSessionHandler implements Closeable {

    // State
    public enum Phase { WAIT_PING, CWPA, AFMT, CVRP, CLOK, TIME, STREAMING, SHUTTING_DOWN }

    private final QtUsbAdapter.BulkEndpoint usb;
    private final FrameSink sink;
    private final Consumer<byte[]> audioConsumer;  // 48kHz LPCM 原始 PCM
    private final AtomicBoolean running = new AtomicBoolean(false);
    private final AtomicLong nextClockRef = new AtomicLong(0x1000_0000L);

    // 会话状态（跨请求持久）
    private long localAudioClockRef;
    private long deviceAudioClockRef;   // CWPA 拿到，发 HPA1 用，HPA0 停止音频用
    private long localVideoClockRef;    // CVRP reply 里给 device，FEED 里收到
    private long deviceVideoClockRef;   // CVRP 拿到，NEED 里用
    private long localClockRef2;        // CLOK reply 给 device，TIME reply 用
    private boolean streamStarted;

    // CVRP 字典里的 SPS/PPS（比逐包自寻更可靠）
    private byte[] initialSpsPpsAnnexB;

    // 时钟（TIME reply 用）——用 System.nanoTime() 做 host time
    private QTCodecs.CMTime baseTime;

    // ASYN NEED 帧缓存（内容不变，可复用）
    private byte[] needPacket;
    // HPD1/HPA1 缓存
    private byte[] hpd1Dict;
    private byte[] hpa1Dict;

    /** 最大单帧缓存（FEED 可能很大，CVRP dict 也大）。 */
    private static final int MAX_FRAME = 256 * 1024;

    public QtSessionHandler(QtUsbAdapter.BulkEndpoint usb,
                            FrameSink sink,
                            Consumer<byte[]> audioConsumer) {
        this.usb = usb;
        this.sink = sink;
        this.audioConsumer = audioConsumer;
        this.baseTime = QTCodecs.CMTime.nowNs();
        // 预构造固定帧
        this.hpd1Dict = QTPackets.hpd1DeviceInfoDict(1920, 1080);
        this.hpa1Dict = QTPackets.hpa1DeviceInfoDict();
    }

    /** 启动会话（阻塞 runLoop 直到流结束或 stop）。 */
    public void run() throws IOException {
        running.set(true);
        sink.onStreamReady();
        // 如果已经有 CVRP 的 SPS/PPS，先喂给解码层
        if (initialSpsPpsAnnexB != null) {
            sink.onH264Frame(initialSpsPpsAnnexB);
        }

        try {
            while (running.get()) {
                byte[] frame = usb.readFrame();
                if (frame == null || frame.length == 0) break;
                handleFrame(frame);
            }
        } finally {
            sink.onStreamEnded();
            cleanup();
        }
    }

    /** 外部可调用：主动停止流（发 HPA0 + HPD0 + 等 RELS）。 */
    public void requestStop() {
        running.set(false);
        try {
            usb.writeFrame(QTPackets.newHpa0(deviceAudioClockRef));
            usb.writeFrame(QTPackets.newHpd0());
        } catch (IOException ignored) {}
    }

    private void cleanup() {
        running.set(false);
    }

    // ---- 帧分发 ----

    private void handleFrame(byte[] frame) throws IOException {
        int magic = QTLittleEndian.u32(frame, 4); // 跳过 4B len
        switch (magic) {
            case QTPackets.MAGIC_PING:
                handlePing();
                break;
            case QTPackets.MAGIC_SYNC:
                handleSync(frame);
                break;
            case QTPackets.MAGIC_ASYN:
                handleAsyn(frame);
                break;
            default:
                // RPLY 是我们发出去的 reply，device 应该不会回 RPLY
        }
    }

    private void handlePing() throws IOException {
        usb.writeFrame(QTPackets.newPing());
    }

    private void handleSync(byte[] frame) throws IOException {
        int sub = QTPackets.parseSubType(frame);
        long corr = QTPackets.parseCorrelationID(frame);
        switch (sub) {
            case QTPackets.SUB_CWPA:    handleCwpa(frame, corr); break;
            case QTPackets.SUB_AFMT:    handleAfmt(corr); break;
            case QTPackets.SUB_CVRP:    handleCvrp(frame, corr); break;
            case QTPackets.SUB_CLOK:    handleClok(corr); break;
            case QTPackets.SUB_TIME:    handleTime(corr); break;
            case QTPackets.SUB_OG:      handleOg(corr); break;
            case QTPackets.SUB_SKEW:    handleSkew(corr); break;
            case QTPackets.SUB_STOP:    handleStop(corr); break;
            default:
                // 未知 SYNC 类型，忽略
        }
    }

    private void handleAsyn(byte[] frame) throws IOException {
        int sub = QTPackets.parseSubType(frame);
        switch (sub) {
            case QTPackets.SUB_FEED:    handleFeed(frame); break;
            case QTPackets.SUB_EAT:     handleEat(frame); break;
            case QTPackets.SUB_SPRP:    // SetProperty，忽略
            case QTPackets.SUB_TJMP:    // TimeJump，忽略
            case QTPackets.SUB_SRAT:    // SetRateAnchor，忽略
            case QTPackets.SUB_TBAS:    // SetTimeBase，忽略
                break;
            case QTPackets.SUB_RELS:    // 时钟释放 → 关闭信号
                running.set(false);
                break;
            default:
                // 未知 ASYN
        }
    }

    // ---- SYNC 处理 ----

    private void handleCwpa(byte[] frame, long corr) throws IOException {
        deviceAudioClockRef = QTLittleEndian.u64(frame, 28); // SYNC header = 28B, payload 从 28 起（参考 fixture cwpa-request1）
        localAudioClockRef = nextClockRef.incrementAndGet() + 0x1000;
        // CWPA RPLY
        usb.writeFrame(QTPackets.newClockRefReply(corr, localAudioClockRef));
        // 立即发 HPD1（开启视频）+ HPA1（开启音频，带 device audio clockRef）
        usb.writeFrame(QTPackets.newHpd1(QTPackets.EMPTY_CF_TYPE, hpd1Dict));
        usb.writeFrame(QTPackets.newHpa1(deviceAudioClockRef, hpa1Dict));
    }

    private void handleAfmt(long corr) throws IOException {
        usb.writeFrame(QTPackets.newAfmtReply(corr));
    }

    private void handleCvrp(byte[] frame, long corr) throws IOException {
        // CVRP body 从 offset 24 开始：deviceClockRef(8B) + dictBody(剩余)
        deviceVideoClockRef = QTLittleEndian.u64(frame, 28);

        // body 里有 dict，包含 SPS/PPS，尝试提取
        int dictOff = 32;
        try {
            byte[] dictBytes = new byte[frame.length - dictOff];
            System.arraycopy(frame, dictOff, dictBytes, 0, dictBytes.length);
            Map<String, Object> cvrpDict = QTDictCodec.decodeStringKeyDict(dictBytes);
            // cvrpDict 里有 Extension/CVFormatDescription 等嵌套
            // 简化：尝试找 "SampleDescriptionExtensionAtoms" → "avcC"
            Object ext = cvrpDict.get("CVFormatDescription");
            if (ext instanceof Map) {
                Object atoms = ((Map<?, ?>) ext).get("SampleDescriptionExtensionAtoms");
                if (atoms instanceof Map) {
                    Object avcC = ((Map<?, ?>) atoms).get("avcC");
                    if (avcC instanceof byte[]) {
                        byte[] annexB = QTCodecs.FormatDescriptorExtractor.extractSpsPpsAnnexB((byte[]) avcC);
                        if (annexB != null) initialSpsPpsAnnexB = annexB;
                    }
                }
            }
        } catch (Exception ignored) {
            // CVRP dict 嵌套很深，可能有 IndexKeyDict 混合 —— 解码失败就靠 FEED 里自寻 SPS/PPS
        }

        // 本地 video clock
        localVideoClockRef = nextClockRef.incrementAndGet() + 0x1000AF;

        // 立即发 NEED + CVRP RPLY
        needPacket = QTPackets.newNeed(deviceVideoClockRef);
        usb.writeFrame(needPacket);
        usb.writeFrame(QTPackets.newClockRefReply(corr, localVideoClockRef));
    }

    private void handleClok(long corr) throws IOException {
        localClockRef2 = nextClockRef.incrementAndGet() + 0x10000;
        usb.writeFrame(QTPackets.newClockRefReply(corr, localClockRef2));
    }

    private void handleTime(long corr) throws IOException {
        long elapsedNs = System.nanoTime() - baseTime.value;
        QTCodecs.CMTime t = new QTCodecs.CMTime(Math.max(0, elapsedNs), (int) QTCodecs.TIME_NS_SCALE);
        usb.writeFrame(QTPackets.newTimeReply(corr, t));
    }

    private void handleOg(long corr) throws IOException {
        usb.writeFrame(QTPackets.newOgReply(corr));
    }

    private void handleSkew(long corr) throws IOException {
        usb.writeFrame(QTPackets.newSkewReply(corr, 48000.0)); // 暂时固定返回 48000
    }

    private void handleStop(long corr) throws IOException {
        usb.writeFrame(QTPackets.newStopReply(corr));
    }

    // ---- ASYN 处理 ----

    private void handleFeed(byte[] asynFrame) throws IOException {
        // ASYN FEED = [4B len][4B ASYN][8B clockRef][4B FEED][4B sbufLen][4B sbuf magic][body...]
        // QTPackets.findSampleBufferStart 返回 sbufLen 起始 offset = 20
        int sbufOff = 20;
        int sbufLen = QTLittleEndian.u32(asynFrame, sbufOff);
        // 构造完整 CMSampleBuffer data（[4B len][4B sbuf][body]）便于 parse
        byte[] sbufWithHeader = new byte[sbufLen];
        System.arraycopy(asynFrame, sbufOff, sbufWithHeader, 0, sbufLen);

        try {
            QTCodecs.CMSampleBuffer buf = QTCodecs.CMSampleBuffer.parse(sbufWithHeader, 0);
            if (buf.sampleData != null) {
                // FEED body 是 NALU 列表，转成 Annex B
                byte[] annexB = toAnnexB(buf.sampleData, buf.sampleSizes);
                if (annexB != null && annexB.length > 0) {
                    sink.onH264Frame(annexB);
                }
            }
        } catch (Exception e) {
            // CMSampleBuffer 解析失败，忽略这一帧
        }

        // 每收一个 FEED 回一个 NEED
        if (needPacket != null) usb.writeFrame(needPacket);
    }

    private void handleEat(byte[] asynFrame) {
        // EAT! = audio CMSampleBuffer (48kHz LPCM, 交错 PCM)
        int sbufOff = 20;
        int sbufLen = QTLittleEndian.u32(asynFrame, sbufOff);
        byte[] sbufWithHeader = new byte[sbufLen];
        System.arraycopy(asynFrame, sbufOff, sbufWithHeader, 0, sbufLen);

        try {
            QTCodecs.CMSampleBuffer buf = QTCodecs.CMSampleBuffer.parse(sbufWithHeader, 0);
            if (audioConsumer != null && buf.sampleData != null) {
                audioConsumer.accept(buf.sampleData);
            }
        } catch (Exception ignored) {}
    }

    /** 把 CMSampleBuffer.sampleData（多个 NALU 连续存放，sampleSizes 给每个 NALU 长度）转成 Annex B。 */
    private static byte[] toAnnexB(byte[] sampleData, int[] sampleSizes) {
        if (sampleSizes == null || sampleSizes.length == 0) {
            // 没有 sizes，就当整个都是一个 NALU（AVCC 格式：4B BE length + NALU）
            if (sampleData.length < 4) return null;
            int naluLen = ((sampleData[0] & 0xFF) << 24) | ((sampleData[1] & 0xFF) << 16)
                    | ((sampleData[2] & 0xFF) << 8) | (sampleData[3] & 0xFF);
            byte[] out = new byte[4 + naluLen];
            out[0] = out[1] = out[2] = 0; out[3] = 1;
            System.arraycopy(sampleData, 4, out, 4, naluLen);
            return out;
        }

        int totalLen = 0;
        for (int s : sampleSizes) totalLen += 4 + s;
        byte[] out = new byte[totalLen];
        int pos = 0;
        int srcOff = 0;
        for (int size : sampleSizes) {
            out[pos++] = 0; out[pos++] = 0; out[pos++] = 0; out[pos++] = 1;
            System.arraycopy(sampleData, srcOff, out, pos, size);
            pos += size;
            srcOff += size;
        }
        return out;
    }

    @Override
    public void close() {
        requestStop();
    }
}
