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

    /**
     * 单段手势最多承接的滚轮格数：单条 {@code uinput} 命令含固定进程开销（实测 ~0.36s / 段），
     * 段内合并越多、单位时间能吞吐的格数越高。3 格封顶时吞吐被锁死在 ~1000px/s，用户快速
     * 滚轮时积压排队 →「加速页面不跟随」+ 停手后队列继续执行 →「停后还在滑」（2026-12-22）。
     * 12 格 ≈ 2376px 仍落在 2860px 屏的可用高度（2780px）内，实测 8 格大步长仍零惯性。
     */
    private static final int WHEEL_MAX_TICKS = 12;
    /** 内核拖动的移动时长（ms）。 */
    private static final int WHEEL_MOVE_MS = 120;
    /**
     * 手指到达终点后的停留时长（ms）——抬起前必须停住：不停留时释放速度会带出惯性
     * （真机 400px 位移实际滚动 748px），停留 ≥120ms 实测位移严格等于手指位移。
     */
    private static final int WHEEL_HOLD_MS = 120;
    /**
     * 手势路径距屏幕四边的安全距离（px）。取 340（≈110vp）以避开系统手势热区与应用首尾栏：
     * 顶缘下拉通知栏 / 底部上滑回桌面、多任务或缩成小窗 / 左右边缘返回；同时避免拖动落进
     * 应用底部导航栏（如手机百度底部麦克风，落入会唤起语音助手）。40px 时路径起点会落进
     * 状态栏或底部手势区，滚动会拉下通知栏甚至让应用进入小窗（2026-12-22 真机反馈）。
     * 安全区高度 2860-1-680=2179 ≥ 11 格 × 198=2178，单段自动收敛为 11 格。
     */
    private static final int WHEEL_EDGE_PAD = 340;
    /**
     * 手势与停止判定间隔（ms）：上一段结束到下一段开始之间输入已空闲超过该值，判定已停手，
     * 丢弃尚未开始的积压。取 500ms：单条 uinput 命令约 0.55s，阈值须大于它才不会把「快速
     * 拨了几下、手势还在播」的待播格数误丢；同时在没有显式 stop 事件时兜底收尾。
     */
    private static final long WHEEL_IDLE_CLEAR_MS = 500;
    /** 忽略刚收到滚轮输入后短暂窗口内的 deltaY==0 停止信号，避免竞态误清在途/待播滑动。 */
    private static final long WHEEL_STOP_GRACE_MS = 120;
    /**
     * 滚轮速度跟随（2026-12-22 第五/六轮）：此前每格位移固定（198px）、单段时长固定，快滚与慢滚
     * 观感同速。现按输入 tick 到达间隔的 EWMA 估速率：≤{@link #WHEEL_BASE_RATE_TPS} 时步长
     * 基准不变，速率越高步长放大至 {@link #WHEEL_MAX_SCALE} 倍——快滚单段位移/速度成倍提升。
     * 第六轮基准速率 2.5→2.0（用户反馈快滚提感更早生效；2-3 格/s 即开始温和加速）。
     */
    private static final double WHEEL_BASE_RATE_TPS = 2.0;
    /** 步长放大上限（快滚时每格最多 2.5×198≈495px，maxWheelTicks 随之自动收缩）。 */
    private static final double WHEEL_MAX_SCALE = 2.5;
    /** tick 间隔 EWMA 基准（ms），对应基准速率 2.5 tick/s。 */
    private static final double WHEEL_TICK_INTERVAL_MS = 400;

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
     * 滚轮 = 内核级受控拖动（{@code uinput -T -m … -k 停留 时长}），在专用线程串行执行。
     *
     * <p>真机标定（nova 14 Ultra / HarmonyOS 7.0 / 手机百度，2026-12-21）推翻了此前停用的
     * 三条依据，据此重开：</p>
     * <ul>
     *   <li>「停不下」——旧实现 {@code uitest uiInput drag} 一条手势阻塞 3.3s 且释放带惯性，
     *       逐格排队后停手仍在滚。新命令单条约 0.3s，且<b>移动到终点停住再抬起</b>，
     *       实测零惯性（200px → 200px，像素级吻合）。</li>
     *   <li>「方向反了」——旧实现滚轮向下时手指下滑。已按实测改正：向下滚 = 手指上滑。</li>
     *   <li>「速度对不上」——每格位移按输入速率缩放（1.0-2.5×，见 updateWheelScale），
     *       快滚单段位移成倍放大；格数与位移仍保持线性。</li>
     *   <li>「期间按键失效」——旧手势占用设备侧 uitest 进程；内核拖动不经过 uitest。</li>
     * </ul>
     * 补充：{@code uinput -M -s} 原生滚轮仅在 HarmonyOS 6.1 设备上有效，7.0 设备无效
     * （无鼠标设备时不派发），故不采用。
     */
    @Override
    public void mouseWheel(int x, int y, int ticks) {
        if (ticks == 0) {
            return;
        }
        long now = wheelClock.getAsLong();
        lastWheelX = x;
        lastWheelY = y;
        lastWheelAtMs = now;
        updateWheelScale(now);
        enqueueWheelTicks(ticks);
        if (wheelRunning.compareAndSet(false, true)) {
            wheelExecutor().execute(this::drainWheel);
        }
    }

    /**
     * 滚轮节归一化（2026-12-22 第七轮）。macOS 把滚轮<b>一格</b>（节）拆成多个 ScrollEvent 下发
     * （真机日志：每节 6–8 个事件、间隔 10–55ms，节间 ≥ 200ms；快滚时节首尾相接，事件间隔 6–10ms）。
     * 此前「每个事件 = 1 格」：慢滚 3 节/s 也等于 18–24 格/s，已达到甚至超过手势管线的吞吐上限
     * （单段 ≤ 2179px、约 0.5s/段 → ≤ 22 格/s），于是任何滚速下页面都是同一个最大速度、
     * 队列始终满载，反向/停手只能排在整段手势之后——表现为「快滚不跟随」「上下快速滑动不同步」。
     * 现按「节」计格：1 节 = 1 格（基准 198px，随滚速放大），节内其余事件折算后并入。
     */
    private static final long WHEEL_NOTCH_GAP_MS = 100;
    /** 可用于校准「每节事件数」的最大节长；更长的连续流（快滚）不参与校准。 */
    private static final int WHEEL_NOTCH_MAX_EVENTS = 16;
    /** 估计的每节事件数 K（≥1；1 = 未知/每节单事件的鼠标，退化为每事件 1 格）。 */
    private int wheelNotchEvents = 1;
    /** K 是否已由一个完整节校准过。 */
    private boolean wheelNotchLearned;
    /** 当前节（同向、间隔 ≤ {@link #WHEEL_NOTCH_GAP_MS} 的事件串）已收事件数。 */
    private int wheelNotchCluster;
    /** 节内事件折算余数（< K），跨节结转，保证长时间格数守恒。 */
    private int wheelNotchAccum;
    /** 最近一个滚轮事件的到达时刻（ms；0 = 尚无）与方向。 */
    private long wheelNotchLastAtMs;
    private int wheelNotchLastDir;
    /** 滚轮输入计时（节归一化、速度跟随、空闲判定；测试可替换）。 */
    java.util.function.LongSupplier wheelClock = System::currentTimeMillis;

    /** 测试桩：固定滚轮输入时钟。 */
    void setWheelClockForTest(java.util.function.LongSupplier clock) {
        wheelClock = clock;
    }

    /** 测试桩：当前每格位移与单段可承接格数。 */
    int wheelStepPxForTest() {
        return wheelStepPx();
    }

    int maxWheelTicksForTest() {
        return maxWheelTicks();
    }

    /**
     * 事件→格数折算：同一节内的事件累计到 K 个才出 1 格；同向且间隔足够时视为新一节的开始，
     * 并用刚结束的完整节校准 K。方向反转的第一事件立即出 1 格（余数清零）——反向必须即时可见，
     * 否则短促的反向拨动可能一格都不出（「上滚偶尔不动」）。
     */
    @Override
    public int wheelEventTicks(double deltaY) {
        long now = wheelClock.getAsLong();
        int dir = deltaY > 0 ? 1 : -1;
        boolean sameNotch = wheelNotchLastAtMs != 0 && dir == wheelNotchLastDir
                && now - wheelNotchLastAtMs <= WHEEL_NOTCH_GAP_MS;
        int ticks = 0;
        boolean reversed = false;
        if (sameNotch) {
            wheelNotchCluster++;
        } else {
            if (dir == wheelNotchLastDir && wheelNotchLastAtMs != 0
                    && wheelNotchCluster <= WHEEL_NOTCH_MAX_EVENTS) {
                // 同向的新节：上一节已完整结束，用它的长度校准 K（未知时直接采用，之后 EWMA）
                wheelNotchEvents = wheelNotchLearned
                        ? Math.max(1, (wheelNotchCluster + wheelNotchEvents) / 2)
                        : Math.max(1, wheelNotchCluster);
                wheelNotchLearned = true;
            } else if (dir != wheelNotchLastDir && wheelNotchLastAtMs != 0) {
                // 反向：旧方向余数作废，本事件直接出 1 格
                wheelNotchAccum = 0;
                reversed = true;
            }
            wheelNotchCluster = 1;
        }
        boolean idleResume = wheelNotchLastAtMs != 0 && now - wheelNotchLastAtMs > WHEEL_IDLE_CLEAR_MS;
        wheelNotchLastAtMs = now;
        wheelNotchLastDir = dir;
        if (reversed || idleResume) {
            wheelNotchAccum = 0;
            return 1;
        }
        wheelNotchAccum++;
        if (wheelNotchAccum >= wheelNotchEvents) {
            ticks += wheelNotchAccum / wheelNotchEvents;
            wheelNotchAccum %= wheelNotchEvents;
        }
        return ticks;
    }

    /** 最近 tick 到达时刻（ms）与间隔 EWMA（速度跟随用；非停止信号）。 */
    private volatile long lastWheelTickAtMs;
    private volatile double wheelIntervalEwmaMs = WHEEL_TICK_INTERVAL_MS;
    /** 当前步长缩放（≥1；速率越高越大）。测试可固定（pinned）。 */
    private volatile double wheelScale = 1.0;
    private volatile Double wheelScalePinnedForTest;

    /**
     * 速度跟随：tick 间隔 <50ms 视为同一拨动（已并入 pending 合并，不参与估速），
     * >1200ms 视为重新开始（重置）。EWMA 平滑后按基准速率折算缩放，夹在 [1, MAX]。
     */
    private void updateWheelScale(long now) {
        if (wheelScalePinnedForTest != null) {
            wheelScale = wheelScalePinnedForTest;
            return;
        }
        long prev = lastWheelTickAtMs;
        lastWheelTickAtMs = now;
        if (prev == 0) {
            return;
        }
        long dt = now - prev;
        if (dt < 50) {
            return;
        }
        if (dt > 1200) {
            wheelIntervalEwmaMs = WHEEL_TICK_INTERVAL_MS;
            return;
        }
        double ewma = 0.4 * dt + 0.6 * wheelIntervalEwmaMs;
        wheelIntervalEwmaMs = ewma;
        double rate = 1000.0 / Math.max(25.0, ewma);
        double scale = Math.max(1.0, Math.min(WHEEL_MAX_SCALE, rate / WHEEL_BASE_RATE_TPS));
        // 同步约束（2026-12-22 第七轮）：步长放大后单段可承接的格数变少（路径受安全区高度限制），
        // 高速输入时吞吐反而不足 → 积压/丢格/反向迟滞（「快滚跟不上」）。这里保证
        // 「单段格数 ≥ 输入速率 × 单段实际耗时」，高速时步长自动回落到 1×，优先把每一格都及时送达；
        // 页面速度仍随输入速率线性提升（速率 × 步长）。
        int w = screenSize == null ? 0 : screenSize[0];
        int h = screenSize == null ? 0 : screenSize[1];
        if (w > 0 && h > 0) {
            int base = com.uniscrcpy.core.control.WheelGesture.stepPx(w, h);
            int avail = Math.max(1, (h - 1 - WHEEL_EDGE_PAD) - WHEEL_EDGE_PAD);
            double gestureSec = Math.max(0.2, lastGestureMs / 1000.0);
            int need = (int) Math.ceil(rate * gestureSec) + 1;
            double syncCap = (double) avail / (base * need);
            scale = Math.max(1.0, Math.min(scale, syncCap));
        }
        wheelScale = scale;
    }

    /** 最近一次手势命令的实际耗时（ms，含 shell 进程开销），用于吞吐同步约束。 */
    volatile long lastGestureMs = 450;

    /** 测试桩：固定步长缩放（null 恢复自动速度跟随）。 */
    void pinWheelScaleForTest(Double scale) {
        wheelScalePinnedForTest = scale;
        if (scale != null) {
            wheelScale = scale;
            lastWheelTickAtMs = 0;
            wheelIntervalEwmaMs = WHEEL_TICK_INTERVAL_MS;
        }
    }

    /** 每格位移（px）：基准 64vp × 速度缩放（1.0–2.5）。 */
    private int wheelStepPx() {
        int w = screenSize == null ? 0 : screenSize[0];
        int h = screenSize == null ? 0 : screenSize[1];
        int base = com.uniscrcpy.core.control.WheelGesture.stepPx(w, h);
        return Math.max(base, (int) Math.round(base * wheelScale));
    }

    /**
     * 有界入队：方向反转时立即丢弃旧方向积压（否则向上滚要先抵消掉向下滚积压，表现为失效）；
     * 同向封顶 2 段，防止高速连滚无限积压导致停手后长时间还在滚。
     */
    private void enqueueWheelTicks(int ticks) {
        int cap = Math.max(1, maxWheelTicks() * 2);
        int add = Math.max(-cap, Math.min(cap, ticks));
        while (true) {
            int cur = wheelPending.get();
            int next = (cur != 0 && (cur > 0) != (add > 0)) ? add : cur + add;
            next = Math.max(-cap, Math.min(cap, next));
            if (wheelPending.compareAndSet(cur, next)) {
                return;
            }
        }
    }

    /** 最近一次滚轮输入的到达时刻（ms）；0 = 已收到停止信号。 */
    private volatile long lastWheelAtMs;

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

    /**
     * 专用滚轮线程：每轮取有界批次（≤2 段）合成一条手势，单段上限见 maxWheelTicks()，
     * 余量（≤1 段）结转到下一轮。每轮检查停止/反向/空闲：反向立即作废旧方向余量；停手后
     * 尚未开始的积压直接丢弃，避免「停后还在滑」；余量有界，不会无限续播。
     */
    private void drainWheel() {
        try {
            int carry = 0;
            long segStart = wheelClock.getAsLong();
            while (true) {
                if (carry != 0) {
                    int cur = wheelPending.get();
                    if (cur != 0 && (cur > 0) != (carry > 0)) {
                        carry = 0; // 用户已反向：旧方向余量作废，立即改播新方向
                    }
                }
                int ticks;
                if (carry != 0) {
                    if (lastWheelAtMs == 0) {
                        wheelPending.set(0);
                        break;
                    }
                    ticks = carry;
                    carry = 0;
                } else {
                    ticks = wheelPending.getAndSet(0);
                    if (ticks == 0) {
                        break;
                    }
                    long at = lastWheelAtMs;
                    // 空闲丢弃只针对「本段开始前已到达」的旧输入；段执行期间到达的输入（at>segStart）
                    // 必须执行——否则上滚 tick 落在下滚手势前段时会在段末被误判空闲丢弃（上滚偶尔不动）
                    if (at == 0 || (at <= segStart && wheelClock.getAsLong() - at > WHEEL_IDLE_CLEAR_MS)) {
                        wheelPending.set(0);
                        break;
                    }
                }
                int maxTicks = maxWheelTicks();
                int merged = Math.max(-maxTicks, Math.min(maxTicks, ticks));
                int residue = ticks - merged;
                if (residue != 0) {
                    carry = residue;
                }
                segStart = wheelClock.getAsLong();
                executeWheelGesture(lastWheelX, lastWheelY, merged, maxTicks);
            }
        } catch (RuntimeException e) {
            log.warn("harmony wheel gesture failed: {}", e.toString());
        } finally {
            wheelRunning.set(false);
        }
        // 注意不能写在 try 内 return 之后（finally 后不会再执行）：否则临界窗口新到的 tick 会丢唤醒
        if (lastWheelAtMs != 0 && wheelPending.get() != 0
                && wheelRunning.compareAndSet(false, true)) {
            wheelExecutor().execute(this::drainWheel);
        }
    }

    /** 单段可承接的格数：不超过 {@link #WHEEL_MAX_TICKS}，且路径长度不超过屏幕可用高度。 */
    private int maxWheelTicks() {
        int w = screenSize == null ? 0 : screenSize[0];
        int h = screenSize == null ? 0 : screenSize[1];
        if (w <= 0 || h <= 0) {
            return WHEEL_MAX_TICKS;
        }
        int step = wheelStepPx();
        int avail = Math.max(1, (h - 1 - WHEEL_EDGE_PAD) - WHEEL_EDGE_PAD);
        return Math.max(1, Math.min(WHEEL_MAX_TICKS, avail / Math.max(1, step)));
    }

    private void executeWheelGesture(int x, int y, int ticks, int maxTicks) {
        int w = screenSize == null ? 0 : screenSize[0];
        int h = screenSize == null ? 0 : screenSize[1];
        int[] g = com.uniscrcpy.core.control.WheelGesture.plan(x, y, ticks,
                wheelStepPx(), maxTicks, w, h, WHEEL_EDGE_PAD);
        String cmd = "uinput -T -m " + g[0] + " " + g[1] + " " + g[0] + " " + g[2]
                + " -k " + WHEEL_HOLD_MS + " " + WHEEL_MOVE_MS;
        long g0 = System.currentTimeMillis();
        String out = shell.exec(cmd, 10);
        lastGestureMs = System.currentTimeMillis() - g0;
        if (out != null && (out.contains("unrecognized") || out.contains("invalid"))) {
            // 旧系统不认 -k 停留参数：退回桥接触摸三步（同样停住再抬起，无惯性）
            log.debug("uinput -k unsupported ({}), fallback to bridge touch", out.trim());
            bridge.invoke("onTouchDown", XY, g[0], g[1]);
            bridge.invoke("onTouchMove", XY, g[0], g[2]);
            try {
                Thread.sleep(WHEEL_HOLD_MS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            bridge.invoke("onTouchUp", XY, g[0], g[2]);
            return;
        }
        log.debug("harmony wheel {} ticks at {},{} -> drag y {}→{} -> {}", ticks, x, y, g[1], g[2], out);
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
    public void mouseWheelStop(int x, int y) {
        // 停止信号：忽略与新滚轮事件竞态到达的零增量事件（deltaY==0），避免误清待播滑动
        long at = lastWheelAtMs;
        if (at != 0 && wheelClock.getAsLong() - at <= WHEEL_STOP_GRACE_MS) {
            return;
        }
        lastWheelAtMs = 0;
        wheelPending.set(0);
    }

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
