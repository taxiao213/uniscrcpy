package com.uniscrcpy.adapter.android.scrcpy;

import java.io.BufferedOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;

/**
 * scrcpy 控制消息编码（客户端 → 设备，control socket）。
 * 字段序与大端序严格对应官方 server ControlMessageReader（v3.3.4）；
 * 消息类型常量见 {@link ScrcpyProtocol}。
 *
 * <p>线程安全：写操作以实例为锁串行（控制消息必须整条原子写出）。</p>
 *
 * @Author: taxiao
 * Github: https://github.com/taxiao213
 */
public final class ControlMessageWriter {

    /** INJECT_TEXT 单条 UTF-8 上限（server INJECT_TEXT_MAX_LENGTH=300）。 */
    public static final int INJECT_TEXT_MAX_BYTES = 300;

    private final DataOutputStream out;

    public ControlMessageWriter(OutputStream raw) {
        this.out = new DataOutputStream(new BufferedOutputStream(raw));
    }

    /** type(u8) action(u8) keycode(i32) repeat(i32) metaState(i32)。 */
    public synchronized void writeInjectKeycode(int action, int keycode, int repeat, int metaState)
            throws IOException {
        out.writeByte(ScrcpyProtocol.TYPE_INJECT_KEYCODE);
        out.writeByte(action);
        out.writeInt(keycode);
        out.writeInt(repeat);
        out.writeInt(metaState);
        out.flush();
    }

    /** type(u8) len(i32) UTF-8（单条 ≤300 字节，超长由调用方分段）。 */
    public synchronized void writeInjectText(String text) throws IOException {
        byte[] data = text.getBytes(StandardCharsets.UTF_8);
        if (data.length > INJECT_TEXT_MAX_BYTES) {
            throw new IllegalArgumentException("text segment too long: " + data.length);
        }
        out.writeByte(ScrcpyProtocol.TYPE_INJECT_TEXT);
        out.writeInt(data.length);
        out.write(data);
        out.flush();
    }

    /**
     * type(u8) action(u8) pointerId(i64) x(i32) y(i32) w(u16) h(u16)
     * pressure(u16 fixed) actionButton(i32) buttons(i32)。
     */
    public synchronized void writeInjectTouch(int action, long pointerId, int x, int y,
                                              int screenWidth, int screenHeight,
                                              int pressure, int actionButton, int buttons)
            throws IOException {
        out.writeByte(ScrcpyProtocol.TYPE_INJECT_TOUCH_EVENT);
        out.writeByte(action);
        out.writeLong(pointerId);
        out.writeInt(x);
        out.writeInt(y);
        out.writeShort(screenWidth);
        out.writeShort(screenHeight);
        out.writeShort(pressure);
        out.writeInt(actionButton);
        out.writeInt(buttons);
        out.flush();
    }

    /** type(u8) x(i32) y(i32) w(u16) h(u16) hScroll(i16) vScroll(i16) buttons(i32)。 */
    public synchronized void writeInjectScroll(int x, int y, int screenWidth, int screenHeight,
                                               int hScroll, int vScroll, int buttons)
            throws IOException {
        out.writeByte(ScrcpyProtocol.TYPE_INJECT_SCROLL_EVENT);
        out.writeInt(x);
        out.writeInt(y);
        out.writeShort(screenWidth);
        out.writeShort(screenHeight);
        out.writeShort(hScroll);
        out.writeShort(vScroll);
        out.writeInt(buttons);
        out.flush();
    }

    /** type(u8) action(u8)（返回或点亮屏幕）。 */
    public synchronized void writeBackOrScreenOn(int action) throws IOException {
        out.writeByte(ScrcpyProtocol.TYPE_BACK_OR_SCREEN_ON);
        out.writeByte(action);
        out.flush();
    }

    /** 仅 type 一字节的空消息（通知面板/旋转等）。 */
    public synchronized void writeEmpty(int type) throws IOException {
        out.writeByte(type);
        out.flush();
    }

    /** 重置 video 编码器（TYPE_RESET_VIDEO=17）：server 重建编码器并重发 config+IDR——
     *  录屏启动时触发，使录屏文件以关键帧开头（中断的 GOP 无法作为文件起点）。 */
    public synchronized void writeResetVideo() throws IOException {
        out.writeByte(ScrcpyProtocol.TYPE_RESET_VIDEO);
        out.flush();
    }

    /** type(u8) sequence(i64) paste(u8) len(i32) UTF-8。 */
    public synchronized void writeSetClipboard(long sequence, boolean paste, String text)
            throws IOException {
        byte[] data = text.getBytes(StandardCharsets.UTF_8);
        out.writeByte(ScrcpyProtocol.TYPE_SET_CLIPBOARD);
        out.writeLong(sequence);
        out.writeByte(paste ? 1 : 0);
        out.writeInt(data.length);
        out.write(data);
        out.flush();
    }

    /** type(u8) copyKey(u8)。 */
    public synchronized void writeGetClipboard(int copyKey) throws IOException {
        out.writeByte(ScrcpyProtocol.TYPE_GET_CLIPBOARD);
        out.writeByte(copyKey);
        out.flush();
    }

    /** type(u8) on(u8)。熄屏投屏：物理屏灭，虚拟显示继续编码出帧（官方 -S 机制）。 */
    public synchronized void writeSetDisplayPower(boolean on) throws IOException {
        out.writeByte(ScrcpyProtocol.TYPE_SET_DISPLAY_POWER);
        out.writeByte(on ? 1 : 0);
        out.flush();
    }
}
