package com.uniscrcpy.adapter;

/**
 * 平台适配层异常。错误码语义（设备丢失/流结束/握手失败等）供统一状态机决策
 * 重连策略；M1 先以消息传递，M2 引入 Android 适配器时再细化为枚举码。
 *
 * @Author: taxiao
 * Github: https://github.com/taxiao213
 */
public class AdapterException extends RuntimeException {

    public AdapterException(String message) {
        super(message);
    }

    public AdapterException(String message, Throwable cause) {
        super(message, cause);
    }
}
