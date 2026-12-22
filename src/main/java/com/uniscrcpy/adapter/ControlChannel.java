package com.uniscrcpy.adapter;

/**
 * 控制通道 SPI：语义级远控操作（触摸/鼠标/滚轮/按键/旋转/字符注入）。
 * 坐标一律为设备物理分辨率坐标（由 core 层 CoordinateMapper 换算）。
 *
 * <p>方法集即现有鸿蒙 {@code DeviceController} 的公开面——Android 的
 * scrcpy 二进制协议在 M2 按同一语义实现。</p>
 *
 * @Author: taxiao
 * Github: https://github.com/taxiao213
 */
public interface ControlChannel {

    /** 鼠标按钮名（uitest/hosScrcpy 通道的按钮标识；Android 实现映射为 buttons 位）。 */
    String MOUSE_LEFT = "mouseLeft";
    String MOUSE_RIGHT = "mouseRight";
    String MOUSE_MIDDLE = "mouseMiddle";

    // ---- 触摸（左键映射） ----
    void touchDown(int x, int y);

    void touchMove(int x, int y);

    void touchUp(int x, int y);

    // ---- 鼠标（右/中键透传；button 取值见实现类常量） ----
    void mouseDown(String button, int x, int y);

    void mouseMove(String button, int x, int y);

    void mouseUp(String button, int x, int y);

    // ---- 滚轮 ----
    void mouseWheelUp(int x, int y);

    void mouseWheelDown(int x, int y);

    void mouseWheelStop(int x, int y);

    /**
     * 滚轮滚动 ticks 格（带符号：正=滚轮上滚/页面上滚，负=下滚；|ticks| 可为合并值）。
     * 默认逐格转发 mouseWheelUp/Down——Android scrcpy scroll 事件逐格即时（~0ms/条），
     * 保持原语义；手势模拟端（鸿蒙 uitest drag / iOS swipe）**必须 override 合并成一格
     * 大距离受控手势**：同步阻塞命令逐格排队会堆积（滚轮停了还在滚、滚速不跟随、
     * 每格都慢——Pura X/MBH-AN10 实测 2026-12-07）。
     */
    default void mouseWheel(int x, int y, int ticks) {
        int n = Math.abs(ticks);
        for (int i = 0; i < n; i++) {
            if (ticks > 0) {
                mouseWheelUp(x, y);
            } else {
                mouseWheelDown(x, y);
            }
        }
    }

    /**
     * 一个原始滚轮事件（ScrollEvent）折算的格数 |ticks|（方向由调用方按 deltaY 符号处理）。
     * 默认 1：每个事件 1 格——Android scrcpy 逐格即时转发（~0ms/条）的既有语义，保持不变。
     * 手势模拟平台（鸿蒙）可 override 做「滚轮节」归一化并返回 0（该事件并入当前节、不单独计格），
     * 调用方对 0 不入队、不调 {@link #mouseWheel}。
     */
    default int wheelEventTicks(double deltaY) {
        return 1;
    }

    // ---- 语义按键 ----
    void keyHome();

    void keyBack();

    void keyRecentTasks();

    void keyPower();

    void keyVolumeUp();

    void keyVolumeDown();

    void keyEnter();

    void keyBackspace();

    void keyTab();

    void keyEscape();

    void keyDpadUp();

    void keyDpadDown();

    void keyDpadLeft();

    void keyDpadRight();

    // ---- 剪贴板语义键（COPY/CUT 注入后 server 会回推设备剪贴板内容） ----
    /** 复制（Android: AKEYCODE_COPY；平台不支持时默认空实现）。 */
    default void keyCopy() {
    }

    /** 剪切。 */
    default void keyCut() {
    }

    // ---- 熄屏投屏 ----
    /**
     * 显示器电源（熄屏投屏）：false=关物理屏（镜像虚拟显示继续出帧，远控不中断），
     * true=恢复亮屏。仅 Android（scrcpy SET_DISPLAY_POWER）；其他平台默认空实现。
     */
    default void setDisplayPower(boolean on) {
    }

    // ---- 旋转 ----
    /** 横屏（设备旋转 90°）。 */
    void setRotationHorizontal();

    /** 竖屏。 */
    void setRotationVertical();

    /**
     * ASCII 字符快通道（有映射的字符逐键直发，明显快于整段文本注入）。
     *
     * @return false 表示该字符无快通道映射，调用方回退 {@link TextChannel} 整段注入
     */
    boolean typeKeyChar(char c);
}
