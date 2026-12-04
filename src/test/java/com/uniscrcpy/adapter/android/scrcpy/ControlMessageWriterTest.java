package com.uniscrcpy.adapter.android.scrcpy;

import org.junit.jupiter.api.Test;

import java.io.ByteArrayOutputStream;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 控制消息 golden bytes：字段序与大端序严格对齐官方 server
 * ControlMessageReader（scrcpy-server v3.3.4）的解析逻辑。
 */
class ControlMessageWriterTest {

    @FunctionalInterface
    interface WriterAction {
        void run(ControlMessageWriter w) throws java.io.IOException;
    }

    private byte[] written(WriterAction action) throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        action.run(new ControlMessageWriter(out));
        return out.toByteArray();
    }

    @Test
    void injectKeycode() throws Exception {
        // HOME 按下：type=0 action=0 keycode=3 repeat=0 meta=0
        byte[] b = written(w -> w.writeInjectKeycode(0, 3, 0, 0));
        assertThat(b).containsExactly(
                0x00,                                   // TYPE_INJECT_KEYCODE
                0x00,                                   // ACTION_DOWN
                0x00, 0x00, 0x00, 0x03,                 // keycode=3
                0x00, 0x00, 0x00, 0x00,                 // repeat=0
                0x00, 0x00, 0x00, 0x00);                // metaState=0
    }

    @Test
    void injectTouch() throws Exception {
        byte[] b = written(w -> w.writeInjectTouch(0, -1, 100, 200, 1080, 2400, 65535, 1, 1));
        assertThat(b).containsExactly(
                0x02,                                   // TYPE_INJECT_TOUCH_EVENT
                0x00,                                   // ACTION_DOWN
                (byte) 0xFF, (byte) 0xFF, (byte) 0xFF, (byte) 0xFF,
                (byte) 0xFF, (byte) 0xFF, (byte) 0xFF, (byte) 0xFF, // pointerId=-1
                0x00, 0x00, 0x00, 0x64,                 // x=100
                0x00, 0x00, 0x00, (byte) 0xC8,          // y=200
                0x04, 0x38,                             // w=1080
                0x09, 0x60,                             // h=2400
                (byte) 0xFF, (byte) 0xFF,               // pressure=1.0
                0x00, 0x00, 0x00, 0x01,                 // actionButton=PRIMARY
                0x00, 0x00, 0x00, 0x01);                // buttons=PRIMARY
    }

    @Test
    void injectScroll() throws Exception {
        byte[] b = written(w -> w.writeInjectScroll(50, 60, 1080, 2400, 0, 2048, 0));
        assertThat(b).containsExactly(
                0x03,                                   // TYPE_INJECT_SCROLL_EVENT
                0x00, 0x00, 0x00, 0x32,                 // x=50
                0x00, 0x00, 0x00, 0x3C,                 // y=60
                0x04, 0x38,                             // w=1080
                0x09, 0x60,                             // h=2400
                0x00, 0x00,                             // hScroll=0
                0x08, 0x00,                             // vScroll=2048（向下）
                0x00, 0x00, 0x00, 0x00);                // buttons=0
    }

    @Test
    void injectText() throws Exception {
        byte[] b = written(w -> w.writeInjectText("hi"));
        assertThat(b).containsExactly(0x01, 0x00, 0x00, 0x00, 0x02, 0x68, 0x69);
    }

    @Test
    void injectTextTooLongRejected() {
        String big = "a".repeat(301);
        org.assertj.core.api.Assertions.assertThatThrownBy(() ->
                        written(w -> w.writeInjectText(big)))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void emptyRotate() throws Exception {
        byte[] b = written(w -> w.writeEmpty(ScrcpyProtocol.TYPE_ROTATE_DEVICE));
        assertThat(b).containsExactly(0x0B);
    }

    @Test
    void setClipboard() throws Exception {
        byte[] b = written(w -> w.writeSetClipboard(1, true, "a"));
        assertThat(b).containsExactly(
                0x09,                                   // TYPE_SET_CLIPBOARD
                0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x01, // sequence=1
                0x01,                                   // paste=true
                0x00, 0x00, 0x00, 0x01,                 // len=1
                0x61);                                  // 'a'
    }

    @Test
    void backOrScreenOn() throws Exception {
        byte[] b = written(w -> w.writeBackOrScreenOn(0));
        assertThat(b).containsExactly(0x04, 0x00);
    }
}
