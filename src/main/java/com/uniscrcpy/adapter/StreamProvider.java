package com.uniscrcpy.adapter;

/**
 * 编码视频流来源。
 *
 * @Author: taxiao
 * WeChat：他晓
 * CSDN:http://blog.csdn.net/yin13753884368/article
 * Github:https://github.com/taxiao213
 */

public interface StreamProvider {

    /** 启动流；就绪/帧/错误通过 sink 异步回调。 */
    void start(FrameSink sink);

    /** 停止流并释放设备端资源；幂等。 */
    void stop();

    boolean isRunning();

    /**
     * 请求设备端立即出关键帧（丢帧破坏参考链后恢复画面用）。
     * daemon screen_stream 协议：客户端写单字节 {@code 'K'}；其他来源默认空实现。
     */
    default void requestKeyframe() {}
}
