package com.uniscrcpy.adapter.harmony;

import com.uniscrcpy.adapter.harmony.HdcClient;
import com.uniscrcpy.adapter.harmony.HosScrcpyBridge;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * 设备远控。触摸/鼠标/滚轮/旋转走 uitest 通道（hosScrcpy 桥）；
 * 按键走 uinput shell（键值表见 docs/HOS_SCRCPY_PROTOCOL.md，真机验证）。
 *
 * @Author: taxiao
 * WeChat：他晓
 * CSDN:http://blog.csdn.net/yin13753884368/article
 * Github:https://github.com/taxiao213
 */

public final class DeviceController implements com.uniscrcpy.adapter.ControlChannel {

    private static final Logger log = LoggerFactory.getLogger(DeviceController.class);

    // HosRemoteDevice 按钮常量
    public static final String MOUSE_LEFT = "mouseLeft";
    public static final String MOUSE_RIGHT = "mouseRight";
    public static final String MOUSE_MIDDLE = "mouseMiddle";

    // uinput 键值（真机验证）
    private static final int KEY_HOME = 1;
    private static final int KEY_BACK = 2;
    private static final int KEY_POWER = 18;
    private static final int KEY_RECENT_TASKS = 2720;
    private static final int KEY_VOLUME_UP = 16;
    private static final int KEY_VOLUME_DOWN = 17;

    /** 滚轮一格的触屏等价 drag 距离（uitest uiInput drag，pt）。 */
    private static final int WHEEL_SWIPE_DISTANCE = 240;
    /** drag 速度（uitest 200-40000，600=240pt/0.4s，压缩单条阻塞时长）。 */
    private static final int WHEEL_SWIPE_VELOCITY = 600;

    // OpenHarmony KeyCode 真机标定值（scripts/spike-keymap.sh，2026-10-26）：
    // TAB=2049 / ENTER=2054 / DEL(退格)=2055 / 方向键=2012-2015（非文档记的 2071-2074！）
    // ESCAPE=2070 与 DPAD_CENTER=2016 未单独验证（编辑器内无可观测效果）
    public static final int KEY_TAB = 2049;
    public static final int KEY_ENTER = 2054;
    public static final int KEY_BACKSPACE = 2055;
    static final int KEY_ESCAPE = 2070;
    static final int KEY_DPAD_UP = 2012;
    static final int KEY_DPAD_DOWN = 2013;
    static final int KEY_DPAD_LEFT = 2014;
    static final int KEY_DPAD_RIGHT = 2015;

    private final HosScrcpyBridge bridge;
    private final DeviceShell shell;
    /** 当前显示尺寸（双端钳制滚轮手势窗口用；可空=不钳底/顶以外边界）。 */
    private final int[] screenSize;
    /**
     * 滚轮手势专用执行器（单线程串行）。**独立于共享控制执行器是关键**：滚轮手势
     * shell 同步阻塞 0.4-1.2s，若占用共享执行器会饿死后退/主页键（Pura X 实测
     * 「按后退/主页都不管用」+ 积压批次乱序执行 =「反向」观感 + 停手后队列继续滚）。
     */
    private volatile java.util.concurrent.ExecutorService wheelExecutor;
    /** 控制器侧滚轮 tick 累计（InputForwarder 已粗合并；此处单飞合并防手势堆积）。 */
    private final java.util.concurrent.atomic.AtomicInteger wheelPending =
            new java.util.concurrent.atomic.AtomicInteger();
    private final java.util.concurrent.atomic.AtomicBoolean wheelRunning =
            new java.util.concurrent.atomic.AtomicBoolean();
    private volatile int lastWheelX;
    private volatile int lastWheelY;

    public DeviceController(HosScrcpyBridge bridge, HdcClient hdc, String sn) {
        this(bridge, hdc, sn, null);
    }

    public DeviceController(HosScrcpyBridge bridge, HdcClient hdc, String sn, int[] screenSize) {
        this.bridge = bridge;
        this.screenSize = screenSize;
        // 按键走桥内 shell（~130ms），桥异常回退 hdc 子进程（~270ms）
        this.shell = new DeviceShell(
                bridge == null ? null : (cmd, timeout) -> bridge.executeShellCommand(cmd, timeout),
                hdc, sn);
    }

    public void touchDown(int x, int y) {
        bridge.invoke("onTouchDown", XY, x, y);
    }

    public void touchMove(int x, int y) {
        bridge.invoke("onTouchMove", XY, x, y);
    }

    public void touchUp(int x, int y) {
        bridge.invoke("onTouchUp", XY, x, y);
    }

    public void mouseDown(String button, int x, int y) {
        bridge.invoke("onMouseDown", XY_STR, button, x, y);
    }

    public void mouseMove(String button, int x, int y) {
        bridge.invoke("onMouseMove", XY_STR, button, x, y);
    }

    public void mouseUp(String button, int x, int y) {
        bridge.invoke("onMouseUp", XY_STR, button, x, y);
    }

    /**
     * 【鸿蒙滚轮暂缓 2026-12-07】用户真机反馈：drag 手势仍反向、停不下、期间按键失效
     * ——专用执行器+latest-wins 修复后仍复现，疑设备侧 uitest drag 行为非预期，
     * **功能先行停用**（no-op），实现与诊断记录保留（drainWheel/executeWheelGesture），
     * 待设备侧标定（uinput 完整 usage / uitest drag 语义抓取）后重开。
     * 历史链路：hosScrcpy onMouseWheelUp 设备侧无效；uinput mouse 无滚轮命令；
     * uitest swipe 自带惯性；drag 语义待查。
     */
    @Override
    public void mouseWheel(int x, int y, int ticks) {
        log.debug("harmony wheel disabled (2026-12-07 暂缓): {} ticks at {},{}", ticks, x, y);
        // ---- 停用前实现（保留待重开）----
        // lastWheelX = x;
        // lastWheelY = y;
        // wheelPending.addAndGet(ticks);
        // if (wheelRunning.compareAndSet(false, true)) {
        //     wheelExecutor().execute(this::drainWheel);
        // }
    }

    /** 单飞合并上限：一次手势最多 3 格（720pt@velocity600≈1.2s），余量下一轮承接。 */
    private static final int WHEEL_MAX_MERGE = 3;

    private java.util.concurrent.ExecutorService wheelExecutor() {
        java.util.concurrent.ExecutorService ex = wheelExecutor;
        if (ex == null) {
            synchronized (this) {
                if (wheelExecutor == null) {
                    wheelExecutor = java.util.concurrent.Executors.newSingleThreadExecutor(r -> {
                        Thread t = new Thread(r, "harmony-wheel");
                        t.setDaemon(true);
                        return t;
                    });
                }
                ex = wheelExecutor;
            }
        }
        return ex;
    }

    /** 专用滚轮线程：取累计 tick → 一条受控 drag → 循环直到排空（手势期间新到 tick 不丢）。 */
    private void drainWheel() {
        try {
            while (true) {
                int ticks = wheelPending.getAndSet(0);
                if (ticks == 0) {
                    return;
                }
                int merged = Math.max(-WHEEL_MAX_MERGE, Math.min(WHEEL_MAX_MERGE, ticks));
                int residue = ticks - merged;
                executeWheelGesture(lastWheelX, lastWheelY, merged);
                if (residue != 0) {
                    wheelPending.addAndGet(residue);
                }
            }
        } catch (RuntimeException e) {
            log.warn("harmony wheel gesture failed: {}", e.toString());
        } finally {
            wheelRunning.set(false);
        }
        // 最后一条手势执行期间又到了 tick → 兜底续一轮（新 mouseWheel 调用同样会起）
        if (wheelPending.get() != 0 && wheelRunning.compareAndSet(false, true)) {
            wheelExecutor().execute(this::drainWheel);
        }
    }

    private void executeWheelGesture(int x, int y, int ticks) {
        boolean up = ticks > 0;
        int distance = WHEEL_SWIPE_DISTANCE * Math.abs(ticks);
        int from = up ? y - distance : y + distance;
        int to = up ? y + distance : y - distance;
        // 手势窗口平移进屏幕边界（越界命令 uitest 拒收；顶缘 0 起点的回弹会造成
        // 「反向」观感）——方向与长度尽量保持
        int lo = 0;
        int hi = screenSize == null ? Integer.MAX_VALUE : screenSize[1] - 1;
        if (from < lo) {
            int shift = lo - from;
            from = lo;
            to += shift;
        }
        if (to > hi) {
            int shift = to - hi;
            to = hi;
            from -= shift;
        }
        if (to < lo) {
            int shift = lo - to;
            to = lo;
            from += shift;
        }
        if (from > hi) {
            from = hi;
        }
        shell.exec("uitest uiInput drag " + x + " " + from + " " + x + " " + to
                + " " + WHEEL_SWIPE_VELOCITY, 10);
    }

    /** 测试辅助：等待滚轮手势队列排空（StubJar 日志断言前置；手势线程异步写日志）。 */
    public void drainWheelForTest() {
        long deadline = System.currentTimeMillis() + 15_000;
        while ((wheelPending.get() != 0 || wheelRunning.get())
                && System.currentTimeMillis() < deadline) {
            try {
                Thread.sleep(20);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return;
            }
        }
    }

    @Override
    public void mouseWheelUp(int x, int y) {
        mouseWheel(x, y, 1);
    }

    @Override
    public void mouseWheelDown(int x, int y) {
        mouseWheel(x, y, -1);
    }

    @Override
    public void mouseWheelStop(int x, int y) { /* uitest drag 无 stop 语义 */ }

    public void keyHome() {
        pressKey(KEY_HOME);
    }

    public void keyBack() {
        pressKey(KEY_BACK);
    }

    public void keyRecentTasks() {
        pressKey(KEY_RECENT_TASKS);
    }

    public void keyPower() {
        pressKey(KEY_POWER);
    }

    public void keyVolumeUp() {
        pressKey(KEY_VOLUME_UP);
    }

    public void keyVolumeDown() {
        pressKey(KEY_VOLUME_DOWN);
    }

    // ---- 文本编辑特殊键（键盘输入支持，键值待真机标定） ----

    public void keyEnter() {
        pressKey(KEY_ENTER);
    }

    public void keyBackspace() {
        pressKey(KEY_BACKSPACE);
    }

    public void keyTab() {
        pressKey(KEY_TAB);
    }

    public void keyEscape() {
        pressKey(KEY_ESCAPE);
    }

    public void keyDpadUp() {
        pressKey(KEY_DPAD_UP);
    }

    public void keyDpadDown() {
        pressKey(KEY_DPAD_DOWN);
    }

    public void keyDpadLeft() {
        pressKey(KEY_DPAD_LEFT);
    }

    public void keyDpadRight() {
        pressKey(KEY_DPAD_RIGHT);
    }

    /** 横屏（设备旋转 90°）。 */
    public void setRotationHorizontal() {
        bridge.invoke("setRotationHorizontal", NONE);
    }

    public void setRotationVertical() {
        bridge.invoke("setRotationVertical", NONE);
    }

    private void pressKey(int code) {
        String out = shell.exec("uinput -K -d " + code + " -u " + code, 10);
        log.debug("uinput key {} -> {}", code, out);
    }

    /**
     * ASCII 快通道：字符直接发 uinput 键盘事件（~130ms/字符，远低于 inputText ~900ms）。
     * 无需焦点坐标、不经设备 IME 文本接口。Shift 组合键依赖单命令多段 -d/-u 支持
     * （KeyCharMap.COMBINED_SEQUENCE_OK，spike 标定）。
     *
     * @return false 表示该字符无快通道映射，调用方回退 inputText 批量注入
     */
    public boolean typeKeyChar(char c) {
        if (!KeyCharMap.isFast(c)) {
            return false;
        }
        int code = KeyCharMap.keyCode(c);
        String cmd = KeyCharMap.needsShift(c)
                ? "uinput -K -d " + KeyCharMap.KEY_SHIFT_LEFT + " -d " + code
                        + " -u " + code + " -u " + KeyCharMap.KEY_SHIFT_LEFT
                : "uinput -K -d " + code + " -u " + code;
        String out = shell.exec(cmd, 10);
        log.debug("uinput char '{}' (code={}) -> {}", c, code, out);
        return true;
    }

    private static final Class<?>[] XY = {int.class, int.class};
    private static final Class<?>[] XY_STR = {String.class, int.class, int.class};
    private static final Class<?>[] NONE = {};
}
