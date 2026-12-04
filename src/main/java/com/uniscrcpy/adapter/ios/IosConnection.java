package com.uniscrcpy.adapter.ios;

import com.uniscrcpy.adapter.ControlChannel;
import com.uniscrcpy.adapter.DeviceCaps;
import com.uniscrcpy.adapter.DeviceConnection;
import com.uniscrcpy.adapter.FrameSink;
import com.uniscrcpy.adapter.Platform;
import com.uniscrcpy.adapter.StreamProvider;
import com.uniscrcpy.adapter.TextChannel;
import com.uniscrcpy.util.ProcessRunner;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * iOS 连接：AirPlay / GoIosTunnelStream 投屏 + 远控（三档自动探测）。
 *
 * <p>能力探测策略（遵循 Experience 100011998：先定义能力矩阵，强制收口入口）：</p>
 * <ol>
 *   <li>{@link #caps()} 是 <b>唯一</b> 探测点，调用时按优先级探测（总预算 5s）。</li>
 *   <li>探测结果一次性缓存到 caps / control / text / screenSize 字段，下游只读，不分支。</li>
 *   <li>UI 层不做探测，只读 {@code caps()} 裁剪工具条按钮。</li>
 * </ol>
 *
 * <p>探测优先级：</p>
 * <pre>
 * ① iphone-control daemon + viewer → iosNativeControl()      [iOS 27+ 零签名]
 * ② go-ios DeviceKit 12004 端口    → iosDeviceKitControl()    [iOS 17-26]
 * ③ 都不行                         → iosViewOnly()             [只读投屏]
 * </pre>
 *
 * @Author: taxiao
 * Github: https://github.com/taxiao213
 */
final class IosConnection implements DeviceConnection {

    private static final Logger log = LoggerFactory.getLogger(IosConnection.class);
    private static final int FRAME_DRAIN_INTERVAL_MS = 5;

    /** iphone-control viewer token 提取 regex（64 位 hex）。 */
    private static final Pattern TOKEN_RE = Pattern.compile("[a-f0-9]{64}");

    private final IosAirPlayManager manager;
    private final String remote;

    // 懒探测缓存（单入口 caps() 触发，双重检查锁）
    /** null=未探测, "ipc"=iphone-control 原生, "devicekit"=go-ios DeviceKit, "viewonly"=都不行 */
    private volatile String probeResult;
    private volatile DeviceCaps caps;
    private volatile ControlChannel control;
    private volatile TextChannel text;
    private volatile int[] screenSize;         // null=未探测, {w,h} 或 {0,0}

    // go-ios 懒构造：GoIosLocator 在二进制缺失时会抛 IllegalStateException（Windows 上
    // go-ios 非必需——daemon 路径覆盖 iOS 27+ 全部能力）。字段急切初始化曾让 IosConnection
    // 构造直接炸掉、连探测①（daemon）都跑不到——黑屏根因（2026-12-04 Win10 实测）。
    // 改为首次使用才构造：仅② devicekit 分支会触碰，异常由级联 try/catch 吸收降级。
    private volatile GoIosControl goIos;
    private volatile GoIosText goIosText;

    private GoIosControl goIos() {
        GoIosControl g = goIos;
        if (g == null) {
            synchronized (this) {
                if (goIos == null) {
                    goIos = new GoIosControl();
                }
                g = goIos;
            }
        }
        return g;
    }

    private GoIosText goIosText() {
        GoIosText g = goIosText;
        if (g == null) {
            synchronized (this) {
                if (goIosText == null) {
                    goIosText = new GoIosText(null, null);
                }
                g = goIosText;
            }
        }
        return g;
    }

    private volatile Thread pumpThread;
    private volatile boolean closed;

    IosConnection(IosAirPlayManager manager, String remote) {
        this.manager = manager;
        this.remote = remote;
    }

    // ---- SPI ----

    @Override
    public String serial() { return remote; }

    @Override
    public Platform platform() { return Platform.IOS; }

    /**
     * iOS HEVC 流固定原生解码输出，禁自适应降采样。DeviceConnection 文档与此处
     * 2026-12 即有此约定，但覆盖此前缺失（默认 true）——窗口尺寸动画期间 hint
     * 逐帧跨越量子边界 → sws 缩放器每帧重建（Win10 实测 13 秒 14 次）→ 泵线程
     * 处理能力骤降 → 队列丢帧 + P 帧缺参考 → 花屏/丢帧（2026-12-04 实测）。
     */
    @Override
    public boolean adaptiveHint() {
        return false;
    }

    /**
     * 唯一探测点：5s 内按优先级探测三档远控通道。
     * 结果决定 caps/control/text/screenSize，后续调用直接返回缓存。
     *
     * <p>优先级：iphone-control 原生 > go-ios DeviceKit > 只读投屏</p>
     */
    @Override
    public DeviceCaps caps() {
        String pr = probeResult;
        if (pr != null) return caps;
        synchronized (this) {
            if (probeResult != null) return caps;

            // ① iphone-control daemon（iOS 27+ 原生，零签名）
            // 视频流 = daemon ctl.sock screen_stream（HEVC 60fps）、控制 = ctl.sock touch 直传，
            // 全部直连 daemon——viewer（HTTP :8200）只是 sock 不可用时的兜底通道，
            // 不再自动启（曾每次投屏弹 Terminal 窗口执行 iphone-control viewer）。
            String token = viewerToken();
            // 探测双通道：CLI status（daemonReady，PATH 敏感）|| ctl.sock 实测可连
            // （sockAvailable，最可靠——sock 由 daemon 创建，可连即原生通道可用）。
            // 2026-12-01 真机实锤：仅 CLI 探测时裸命令名找不到（PATH 无 ~/.local/bin）
            // → 误判 ViewOnly（侧边栏只剩截图），而 ctl.sock 视频流实际正常
            boolean daemonReady = IpcHttpControl.daemonReady() || IpcHttpControl.sockAvailable();
            if (daemonReady) {
                probeResult = "ipc";
                log.info("iOS iphone-control daemon 就绪");

                IpcHttpControl ipc = new IpcHttpControl(token);
                int[] sz = ipc.screenSize();
                caps = DeviceCaps.iosNativeControl();
                control = ipc;
                text = ipc;   // 粘贴/输入文本走 daemon type_text（2026-12-01 接通；此前误接 go-ios GoIosText）
                screenSize = (sz != null && sz[0] > 0) ? sz : new int[]{0, 0};
                log.info("iOS iphone-control 原生就绪：{}×{}（ctl.sock 直连，viewer 不参与）",
                        screenSize[0], screenSize[1]);
                return caps;
            }

            // ② go-ios DeviceKit（iOS 17-26 或 iOS 27+ iphone-control 未启时）
            try {
                if (goIos().uiBackendReady()) {
                    probeResult = "devicekit";
                    caps = DeviceCaps.iosDeviceKitControl();
                    control = goIos();
                    text = goIosText();
                    int[] sz = goIos().screenSize();
                    screenSize = (sz != null && sz[0] > 0) ? sz : new int[]{0, 0};
                    log.info("iOS go-ios DeviceKit 就绪：{}×{} 远控已启用", screenSize[0], screenSize[1]);
                    return caps;
                }
            } catch (Exception e) {
                log.debug("DeviceKit probe exception: {}", e.toString());
            }

            // ③ 都不行 → 只读投屏
            probeResult = "viewonly";
            caps = DeviceCaps.iosViewOnly();
            control = new NoopControl();
            text = new NoopText();
            screenSize = new int[]{0, 0};
            log.info("iOS 远控均未就绪：降级为只读投屏");
            return caps;
        }
    }

    /**
     * 获取 iphone-control viewer token。
     * 优先用 env IPHONE_CONTROL_TOKEN；否则跑 {@code iphone-control viewer token} 提取 64 位 hex。
     * 返回 null 表示不可用。
     */
    /** viewer token（daemon ctl.sock 不可用时 HTTP fallback 通道鉴权用）。 */
    private String viewerToken() {
        String env = System.getenv("IPHONE_CONTROL_TOKEN");
        if (env != null && !env.isBlank()) return env.trim();
        try {
            ProcessRunner.Result r = ProcessRunner.run(
                    List.of("iphone-control", "viewer", "token"), 4, TimeUnit.SECONDS);
            if (!r.ok()) { log.debug("viewer token command failed: {}", r.output().trim()); return null; }
            Matcher m = TOKEN_RE.matcher(r.output());
            return m.find() ? m.group() : null;
        } catch (Exception e) {
            log.debug("viewer token lookup failed: {}", e.toString());
            return null;
        }
    }

    @Override
    public StreamProvider video() {
        // 先触发 caps() 三分探测（懒执行）——video 层根据 probeResult 选投屏通道
        caps();
        String pr = this.probeResult;
        // ① 最优：iphone-control daemon 实时 HEVC 流（ctl.sock screen_stream，30fps+，全 USB）
        //    上一轮用 go-ios screenshotr（调试截图接口）只有 2fps，是选错了工具。
        if ("ipc".equals(pr) && IpcHttpControl.sockAvailable()) {
            log.info("iOS video: DaemonVideoStream (ctl.sock screen_stream HEVC 30fps+)");
            return new DaemonVideoStream(remote);
        }
        // ② 兜底：go-ios screenshotr MJPEG（2fps 物理上限，daemon 不可用时才用）
        if ("ipc".equals(pr) || "devicekit".equals(pr)) {
            log.info("iOS video: GoIosTunnelStream (go-ios screenshot --stream 2fps 兜底), route={}", pr);
            return new GoIosTunnelStream(remote);
        }
        // viewonly → 走 AirPlay 被动镜像（iPhone 控制中心屏幕镜像发起）
        log.info("iOS video: AirPlay 被动镜像（无远控，需用户手动点屏幕镜像）");
        return new StreamProvider() {
            @Override
            public void start(FrameSink sink) {
                pumpThread = new Thread(() -> pumpAirPlay(sink), "ios-frame-pump-" + remote);
                pumpThread.setDaemon(true);
                pumpThread.start();
            }

            @Override
            public void stop() {
                closed = true;
                if (pumpThread != null) pumpThread.interrupt();
            }

            @Override
            public boolean isRunning() {
                return !closed;
            }
        };
    }

    /** AirPlay 被动镜像流（probeResult="viewonly" 时用，无远控）。 */
    private void pumpAirPlay(FrameSink sink) {
        IosAirPlayManager.SessionState st = manager.sessionOf(remote);
        if (st == null) {
            sink.onStreamError(new IllegalStateException("AirPlay 会话不存在: " + remote));
            return;
        }
        long deadline = System.currentTimeMillis() + 30_000;
        while (!st.streamReady && !st.ended && !closed && System.currentTimeMillis() < deadline) {
            try { Thread.sleep(50); } catch (InterruptedException e) {
                Thread.currentThread().interrupt(); return;
            }
        }
        if (!st.streamReady) {
            sink.onStreamError(new IllegalStateException("AirPlay 镜像流未就绪（等待 iPhone 侧发起）"));
            return;
        }
        try {
            while (!closed && !st.ended) {
                byte[] frame = st.frames.poll(FRAME_DRAIN_INTERVAL_MS, TimeUnit.MILLISECONDS);
                if (frame != null) sink.onH264Frame(frame);
            }
            sink.onStreamEnded();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            sink.onStreamEnded();
        }
    }

    @Override
    public void requestKeyFrame() {
        // iPhone 原生/DeviceKit/AirPlay 均无显式催帧通道；
        // daemon HEVC 流自身周期性 IDR，AirPlay 依赖设备侧自行恢复
    }

    @Override
    public boolean probeAlive() {
        IosAirPlayManager.SessionState st = manager.sessionOf(remote);
        return st != null && !st.ended;
    }

    /** 返回已决策的 ControlChannel（caps() 必须先被调用过；SPI 调用顺序有保障）。 */
    @Override
    public ControlChannel control() {
        caps(); // 确保探测完成
        return control;
    }

    /** 返回已决策的 TextChannel（同 control()）。 */
    @Override
    public TextChannel text() {
        caps();
        return text;
    }

    /**
     * DeviceKit 就绪时返回物理像素（DeviceKit ui size），否则返回 {0,0}
     * （屏幕几何由解码首帧决定，UI 侧 overlay 会自动适配）。
     */
    @Override
    public int[] screenSize() {
        caps();
        // 归一化为竖屏基准 {短边, 长边}：CoordinateMapper 的 setHorizontal 互换假设
        // 「竖屏基准」。daemon status 返回的是当前方向（横屏 896x414），若直接用作
        // mapper 基准，横屏探测时 setHorizontal(true) 会二次互换→坐标错乱。归一化后
        // 横竖屏均由 frameHook 的 horizontal 驱动互换，坐标一致（用户实测 2026-12-02）。
        if (screenSize == null || screenSize[0] <= 0 || screenSize[1] <= 0) {
            return screenSize;
        }
        return new int[]{Math.min(screenSize[0], screenSize[1]),
                Math.max(screenSize[0], screenSize[1])};
    }

    /** 真实显示区像素（logical ×2 @2x）：daemon screen_stream 编码 16 对齐帧
     *  （实测 832x1808）大于显示区（828x1792），右/底对齐边需在渲染时裁掉。 */
    @Override
    public int[] displaySize() {
        caps();
        int[] sz = screenSize;
        if (sz == null || sz[0] <= 0 || sz[1] <= 0) {
            return null;
        }
        return new int[]{sz[0] * 2, sz[1] * 2};
    }

    /** 设备原生截屏（daemon screenshot op，原生分辨率 JPEG）。 */
    @Override
    public byte[] nativeScreenshotJpeg() {
        return control instanceof IpcHttpControl ipc ? ipc.screenshotJpeg() : null;
    }

    @Override
    public void close() {
        closed = true;
        if (pumpThread != null) pumpThread.interrupt();
    }

    // ---- Fallback 实现（DeviceKit 未就绪时用） ----

    /** 只读平台的空控制通道：caps.touch=false 时用。 */
    private static final class NoopControl implements ControlChannel {
        @Override public void touchDown(int x, int y) { }
        @Override public void touchMove(int x, int y) { }
        @Override public void touchUp(int x, int y) { }
        @Override public void mouseDown(String button, int x, int y) { }
        @Override public void mouseMove(String button, int x, int y) { }
        @Override public void mouseUp(String button, int x, int y) { }
        @Override public void mouseWheelUp(int x, int y) { }
        @Override public void mouseWheelDown(int x, int y) { }
        @Override public void mouseWheelStop(int x, int y) { }
        @Override public void keyHome() { }
        @Override public void keyBack() { }
        @Override public void keyRecentTasks() { }
        @Override public void keyPower() { }
        @Override public void keyVolumeUp() { }
        @Override public void keyVolumeDown() { }
        @Override public void keyEnter() { }
        @Override public void keyBackspace() { }
        @Override public void keyTab() { }
        @Override public void keyEscape() { }
        @Override public void keyDpadUp() { }
        @Override public void keyDpadDown() { }
        @Override public void keyDpadLeft() { }
        @Override public void keyDpadRight() { }
        @Override public void setRotationHorizontal() { }
        @Override public void setRotationVertical() { }
        @Override public boolean typeKeyChar(char c) { return false; }
    }

    /** 只读平台的空文本通道：caps.text=false 时用。 */
    private static final class NoopText implements TextChannel {
        @Override public void setAnchor(int x, int y) { }
        @Override public void append(String s) { }
        @Override public void injectNow(String s) { }
        @Override public void flushSync() { }
        @Override public void flush() { }
        @Override public void close() { }
    }
}
