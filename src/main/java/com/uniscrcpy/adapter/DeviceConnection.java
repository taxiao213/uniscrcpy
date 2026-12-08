package com.uniscrcpy.adapter;

/**
 * 一次投屏会话的连接面：视频流通道 + 控制通道 + 文本通道 + 会话期探活。
 * 由 {@link DeviceAdapter#open} 创建，生命周期由 core 层 MirrorSession 编排。
 *
 * <p>实现注意：所有方法都可能在重连/看门狗线程被调用；实现需自行保证线程安全
 * （现有 HosScrcpyBridge/HosScrcpyStream 已满足）。</p>
 *
 * @Author: taxiao
 * Github: https://github.com/taxiao213
 */
public interface DeviceConnection extends AutoCloseable {

    String serial();

    Platform platform();

    DeviceCaps caps();

    /** 视频流通道（每平台各自的分帧/传输细节都藏在实现里，吐统一 FrameSink）。 */
    StreamProvider video();

    /** 请求关键帧（看门狗保活/花屏恢复）。 */
    void requestKeyFrame();

    /**
     * 探活：验证设备侧守护进程/通道仍然活着（看门狗静默判死决策用）。
     * 阻塞上限应有限（实现内控制超时）。
     */
    boolean probeAlive();

    ControlChannel control();

    TextChannel text();

    /** 设备屏幕物理分辨率 [宽, 高]（坐标映射初始化）。 */
    int[] screenSize();

    /** 开始录屏（裸 Annex B 落盘）；不支持的平台返回 false。 */
    default boolean startRecording() {
        return false;
    }

    /** 停止录屏；返回文件路径，未在录屏返回 null。 */
    default java.nio.file.Path stopRecording() {
        return null;
    }

    /** 是否正在录屏。 */
    default boolean isRecording() {
        return false;
    }

    /**
     * 解码帧几何更新（旋转自适应）：实现方据此把控制事件坐标缩放到当前视频空间。
     * 仅 Android（scrcpy server 的 PositionMapper 要求 screenSize == 当前 videoSize）
     * 需要；其他平台默认空实现。
     */
    /** 真实显示区像素（宽、高）；null=未知。用于裁切 iOS daemon 编码帧的 16 对齐填充边。 */
    default int[] displaySize() {
        return null;
    }

    /** 设备原生截屏 JPEG 字节（iOS daemon screenshot op）；null=不支持，回退解码帧截屏。 */
    default byte[] nativeScreenshotJpeg() {
        return null;
    }

    default void updateVideoGeometry(boolean landscape, int videoWidth, int videoHeight) {
    }

    /**
     * 解码帧尺寸变化通知（折叠屏展开/收起、分辨率切换；MirrorSession.frameHook
     * 检测到帧尺寸与上次不同时调用一次，渲染线程）。实现方可作废几何缓存并重探
     * （iOS：screenSize 一次性缓存 → 重探 ctl.sock status；鸿蒙：重查 SP_daemon -screen）。
     * 阻塞上限应有限（实现内控制超时），折叠事件低频、允许一次往返延迟。
     */
    default void onFrameSizeChanged(int videoWidth, int videoHeight) {
    }

    /**
     * mapper 基准是否跟随帧尺寸（折叠屏坐标适配 2026-12-07）。
     * Android（scrcpy）：注入空间 == 编码帧空间（server PositionMapper 按 videoSize
     * 直映 display），基准=帧尺寸即坐标自洽，与官方 scrcpy 桌面端「view→视频坐标直注」
     * 同语义；iOS（daemon 逻辑坐标）/鸿蒙（物理坐标）基准取 connection.screenSize()
     * 重查值。默认 false。
     */
    default boolean mapperFollowsFrame() {
        return false;
    }

    /**
     * 是否启用自适应降采样（解码输出尺寸跟随视图）。
     * iOS HEVC 流原生 832x1808 软解毫无压力，且 hint 微抖曾导致 sws 逐帧重建
     * （画面抖动，2026-12 修复）——iOS 固定原生输出，返回 false。
     */
    default boolean adaptiveHint() {
        return true;
    }

    /**
     * 设备 → 宿主剪贴板推送回调（用户在手机上复制文本时触发）。
     * sink 在实现方的后台线程调用，消费方自行切线程；置 null 停止推送。
     */
    default void setClipboardSink(java.util.function.Consumer<String> sink) {
    }

    /** 释放连接与设备端资源；幂等。 */
    @Override
    void close();
}
