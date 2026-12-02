package com.hnscrcpy.adapter;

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
     * 设备旋转角度（0/90/180/270，顺时针）。iOS daemon screen_stream 始终发竖屏帧，
     * 设备方向由 rotation 元数据表达——实现方据此旋转解码帧到有效方向。默认空实现。
     */
    default void onRotation(int degrees) {}

    void onStreamError(Throwable t);

    /** 流正常结束或被对端关闭。 */
    void onStreamEnded();
}
