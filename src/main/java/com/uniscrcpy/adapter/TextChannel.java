package com.uniscrcpy.adapter;

/**
 * 文本通道 SPI：整段文本注入（含中文，走设备 IME 通道）与输入锚点管理。
 *
 * @Author: taxiao
 * Github: https://github.com/taxiao213
 */
public interface TextChannel extends AutoCloseable {

    /** 记录输入焦点锚点（最后触摸点）；注入目标是该位置的输入框。 */
    void setAnchor(int x, int y);

    /** 追加文本到攒批队列（键盘打字路径，攒批间隔由实现决定）。 */
    void append(String text);

    /** 立即整段注入（⌘I 对话框路径）。 */
    void injectNow(String text);

    /** 剪贴板粘贴（⌘V / 粘贴按钮路径）：默认回退整段注入，Android 走 SET_CLIPBOARD+paste。 */
    default void paste(String text) {
        injectNow(text);
    }

    /** 同步冲刷攒批队列（阻塞至注入完成）。 */
    void flushSync();

    /** 异步冲刷攒批队列。 */
    void flush();

    @Override
    void close();
}
