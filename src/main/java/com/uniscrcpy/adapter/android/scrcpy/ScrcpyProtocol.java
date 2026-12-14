package com.uniscrcpy.adapter.android.scrcpy;

/**
 * scrcpy 协议常量（对应官方 server v3.3.4 ControlMessage / DeviceMessage /
 * Streamer 中的常量定义，客户端侧镜像）。
 *
 * @Author: taxiao
 * Github: https://github.com/taxiao213
 */
public final class ScrcpyProtocol {

    private ScrcpyProtocol() {
    }

    // ---- 控制消息类型（客户端 → 设备） ----
    public static final int TYPE_INJECT_KEYCODE = 0;
    public static final int TYPE_INJECT_TEXT = 1;
    public static final int TYPE_INJECT_TOUCH_EVENT = 2;
    public static final int TYPE_INJECT_SCROLL_EVENT = 3;
    public static final int TYPE_BACK_OR_SCREEN_ON = 4;
    public static final int TYPE_EXPAND_NOTIFICATION_PANEL = 5;
    public static final int TYPE_EXPAND_SETTINGS_PANEL = 6;
    public static final int TYPE_COLLAPSE_PANELS = 7;
    public static final int TYPE_GET_CLIPBOARD = 8;
    public static final int TYPE_SET_CLIPBOARD = 9;
    public static final int TYPE_SET_DISPLAY_POWER = 10;
    public static final int TYPE_ROTATE_DEVICE = 11;
    /** 重置 video 编码器（scrcpy 3.0+）：server 重建编码器并重新发送 config+IDR。 */
    public static final int TYPE_RESET_VIDEO = 17;

    // ---- 设备 → 客户端消息 ----
    public static final int DEVICE_MSG_TYPE_CLIPBOARD = 0;
    public static final int DEVICE_MSG_TYPE_ACK_CLIPBOARD = 1;

    // ---- 视频流 ----
    /** 视频 codec 标识（ASCII "h264"）。 */
    public static final int CODEC_ID_H264 = 0x68_32_36_34;
    /** 帧首字节：配置包（SPS/PPS）。 */
    public static final int PACKET_TYPE_CONFIG = 0x07;
    /** 帧首字节：关键帧。 */
    public static final int PACKET_TYPE_KEY_FRAME = 0x08;
    /** 帧首字节：非关键帧。 */
    public static final int PACKET_TYPE_INTER_FRAME = 0x09;

    /** 鼠标按钮名（与宿主 InputForwarder 的按钮标识一致）。 */
    public static final String MOUSE_LEFT = "mouseLeft";
    public static final String MOUSE_RIGHT = "mouseRight";
    public static final String MOUSE_MIDDLE = "mouseMiddle";

    private static final int DEVICE_NAME_FIELD_LENGTH = 64;

    /**
     * video socket 握手读缓冲总长（reverse 模式无 dummy 字节）：
     * 64B 设备名（UTF-8 零填充）+ 12B codec 头（codecId i32 + 宽 i32 + 高 i32，大端）。
     * tunnel_forward 模式首个连接另有 1B dummy——本实现只用 reverse。
     */
    public static final int HANDSHAKE_BYTES = DEVICE_NAME_FIELD_LENGTH + 12;

    public static int deviceNameFieldLength() {
        return DEVICE_NAME_FIELD_LENGTH;
    }
}
