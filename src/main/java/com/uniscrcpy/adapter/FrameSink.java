package com.uniscrcpy.adapter;

/**
 * 编码帧回调。onH264Frame 在 gRPC 线程上调用，实现方必须快速返回。
 *
 * @Author: taxiao
 * WeChat：他晓
 * CSDN:http://blog.csdn.net/yin13753884368/article
 * Github:https://github.com/taxiao213
 */

public interface FrameSink {

    /** 流就绪（首帧配置完成，可以开始解码）。 */
    void onStreamReady();

    /** 一个 Annex B H.264 帧（含起始码；首条消息含 SPS/PPS）。 */
    void onH264Frame(byte[] data);

    /**
     * 一个完整 JPEG 帧（含 FFD8…FFD9）。
     * 实时 MJPEG 流（如 go-ios Instruments screenshot）走这个通道。
     * 默认空实现：DecoderPump 负责 H.264 → JPEG 两条路径。
     */
    default void onJpegFrame(byte[] data) {}

    /**
     * 一个 Annex B H.265/HEVC access unit（含起始码；首条消息含 VPS/SPS/PPS）。
     * iphone-control daemon screen_stream 实时 HEVC 流走这个通道。
     * 默认空实现：仅 DecoderPump 实现。
     */
    default void onH265Frame(byte[] data) {}

    /**
     * 同上，附带 daemon 分帧层的关键帧标记（type=1 IDR / type=2 delta）。
     * 消费方据此在丢帧后跳过 P 帧直到 IDR（参考链已断，照解必花屏）。
     * 默认委托 {@link #onH265Frame(byte[])}（未知关键帧性）。
     */
    default void onH265Frame(byte[] data, boolean keyframe) {
        onH265Frame(data);
    }

    /**
     * 已解码的实时视频帧（AirPlay 单解码器直通路径：避免双份 H.264 软解与 JPEG 往返编解码）。
     * 默认空实现：仅 DecoderPump 实现。
     */
    default void onDecodedFrame(com.uniscrcpy.core.decode.VideoFrame frame) {}

    /**
     * 设备旋转角度（0/90/180/270，顺时针）。iOS daemon screen_stream 始终发竖屏帧，
     * 设备方向由 rotation 元数据表达——实现方据此旋转解码帧到有效方向。默认空实现。
     */
    default void onRotation(int degrees) {}

    void onStreamError(Throwable t);

    /** 流正常结束或被对端关闭。 */
    void onStreamEnded();
}
