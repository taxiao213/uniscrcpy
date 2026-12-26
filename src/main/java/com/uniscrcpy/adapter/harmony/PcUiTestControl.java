package com.uniscrcpy.adapter.harmony;

import com.uniscrcpy.adapter.ControlChannel;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * 鸿蒙 PC（2in1 / HarmonyOS 7.0+）控制通道：走系统自带的
 * {@code uitest uiInput} 注入，无需 hosScrcpy 投屏库。
 *
 * <p>语义映射：</p>
 * <ul>
 *   <li>触摸：按下记起点，移动只更新终点，抬起时按位移判定 → {@code click} 或 {@code swipe}
 *       （每次注入都是一次 hdc shell 子进程，无法逐 move 透传，故“跟手”退化为一次性点击/滑动）。</li>
 *   <li>按键：Home/Back/Power 走 {@code uitest uiInput keyEvent}；其余走 {@code uinput}。</li>
 *   <li>文本：由 {@link TextInjector}（{@code uitest uiInput inputText}）负责。</li>
 * </ul>
 *
 * @Author: taxiao
 * Github: https://github.com/taxiao213
 */
public final class PcUiTestControl implements ControlChannel {

    private static final Logger log = LoggerFactory.getLogger(PcUiTestControl.class);
    /** 位移小于该值视为点击（屏幕物理像素）。 */
    private static final int TAP_THRESHOLD_PX = 10;

    private final DeviceShell shell;

    private int startX;
    private int startY;
    private int lastX;
    private int lastY;
    private boolean touching;

    public PcUiTestControl(HdcClient hdc, String sn) {
        this.shell = DeviceShell.overHdc(hdc, sn);
    }

    private void exec(String cmd, int timeoutSec) {
        try {
            String out = shell.exec(cmd, timeoutSec);
            if (out != null && out.contains("[Fail]")) {
                log.warn("uitest inject failed: {} -> {}", cmd, out.trim());
            }
        } catch (RuntimeException e) {
            log.warn("uitest inject exception: {} -> {}", cmd, e.toString());
        }
    }

    /** 触摸开始：记录起点。 */
    @Override
    public synchronized void touchDown(int x, int y) {
        startX = x;
        startY = y;
        lastX = x;
        lastY = y;
        touching = true;
    }

    @Override
    public synchronized void touchMove(int x, int y) {
        lastX = x;
        lastY = y;
    }

    @Override
    public synchronized void touchUp(int x, int y) {
        lastX = x;
        lastY = y;
        if (!touching) {
            return;
        }
        touching = false;
        long dx = (long) lastX - startX;
        long dy = (long) lastY - startY;
        if (Math.hypot(dx, dy) < TAP_THRESHOLD_PX) {
            exec("uitest uiInput click " + startX + " " + startY, 10);
        } else {
            exec("uitest uiInput swipe " + startX + " " + startY + " "
                    + lastX + " " + lastY + " 600", 10);
        }
    }

    // 鼠标三键统一按触摸处理（PC 上 uitest 不区分按键；右键/中键暂不支持）
    @Override
    public void mouseDown(String button, int x, int y) {
        touchDown(x, y);
    }

    @Override
    public void mouseMove(String button, int x, int y) {
        touchMove(x, y);
    }

    @Override
    public void mouseUp(String button, int x, int y) {
        touchUp(x, y);
    }

    // 滚轮：用短滑动近似
    @Override
    public void mouseWheelUp(int x, int y) {
        exec("uitest uiInput swipe " + x + " " + y + " " + x + " " + Math.max(0, y - 300) + " 800", 10);
    }

    @Override
    public void mouseWheelDown(int x, int y) {
        exec("uitest uiInput swipe " + x + " " + y + " " + x + " " + (y + 300) + " 800", 10);
    }

    @Override
    public void mouseWheelStop(int x, int y) {
        // 一次性滑动，无需停止
    }

    // ---- 语义按键 ----
    private void keyEvent(String name) {
        exec("uitest uiInput keyEvent " + name, 10);
    }

    private void pressKey(int code) {
        exec("uinput -K -d " + code + " -u " + code, 10);
    }

    @Override
    public void keyHome() {
        keyEvent("Home");
    }

    @Override
    public void keyBack() {
        keyEvent("Back");
    }

    @Override
    public void keyRecentTasks() {
        // 鸿蒙 PC 无“最近任务”语义键，忽略
    }

    @Override
    public void keyPower() {
        keyEvent("Power");
    }

    @Override
    public void keyVolumeUp() {
        pressKey(16);
    }

    @Override
    public void keyVolumeDown() {
        pressKey(17);
    }

    @Override
    public void keyEnter() {
        pressKey(DeviceController.KEY_ENTER);
    }

    @Override
    public void keyBackspace() {
        pressKey(DeviceController.KEY_BACKSPACE);
    }

    @Override
    public void keyTab() {
        pressKey(DeviceController.KEY_TAB);
    }

    @Override
    public void keyEscape() {
        pressKey(DeviceController.KEY_ESCAPE);
    }

    @Override
    public void keyDpadUp() {
        pressKey(DeviceController.KEY_DPAD_UP);
    }

    @Override
    public void keyDpadDown() {
        pressKey(DeviceController.KEY_DPAD_DOWN);
    }

    @Override
    public void keyDpadLeft() {
        pressKey(DeviceController.KEY_DPAD_LEFT);
    }

    @Override
    public void keyDpadRight() {
        pressKey(DeviceController.KEY_DPAD_RIGHT);
    }

    @Override
    public void setRotationHorizontal() {
        // PC 端不做旋转投屏
    }

    @Override
    public void setRotationVertical() {
        // PC 端不做旋转投屏
    }

    @Override
    public boolean typeKeyChar(char c) {
        // 无 uinput 逐字符快通道；文本统一走 TextChannel 的 inputText
        return false;
    }
}
