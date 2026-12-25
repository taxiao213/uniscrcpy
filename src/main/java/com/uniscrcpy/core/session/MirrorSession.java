package com.uniscrcpy.core.session;

import com.uniscrcpy.adapter.ControlChannel;
import com.uniscrcpy.adapter.DeviceConnection;
import com.uniscrcpy.adapter.Platform;
import com.uniscrcpy.adapter.StreamProvider;
import com.uniscrcpy.adapter.TextChannel;
import com.uniscrcpy.core.control.CoordinateMapper;
import com.uniscrcpy.core.decode.DecoderPump;
import com.uniscrcpy.core.decode.StreamStalledException;
import com.uniscrcpy.diag.DiagnosticEvent.Type;
import com.uniscrcpy.diag.DiagnosticRegistry;
import com.uniscrcpy.core.render.FrameRenderer;
import com.uniscrcpy.core.render.RenderScheduler;
import javafx.scene.image.ImageView;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;

/**
 * 一次投屏会话：桥 → 流 → 解码泵 → 渲染调度 + 控制通道。
 * 状态机：IDLE → STREAMING → CLOSED / ERROR。close 幂等，负责全链路清理。
 *
 * @Author: taxiao
 * WeChat：他晓
 * CSDN:http://blog.csdn.net/yin13753884368/article
 * Github:https://github.com/taxiao213
 */

public final class MirrorSession implements AutoCloseable {

    private static final Logger log = LoggerFactory.getLogger(MirrorSession.class);
    /** 断流自动重连：指数退避上限与最大次数；耗尽后转 30s 慢速无限重试（不留僵尸窗口）。 */
    private static final int MAX_RECONNECT_ATTEMPTS = 5;
    private static final long MAX_RECONNECT_DELAY_MS = 10_000;
    private static final long SLOW_RETRY_MS = 30_000;
    /** 设备侧 scrcpy 进程退出需要约 2s，重启前必须等待，防新旧实例冲突。 */
    private static final long RECONNECT_SETTLE_MS = 2_000;
    /** 看门狗间隔：每 tick 请求一次 IDR 保活，并检查本代是否有新帧。 */
    private static final long WATCHDOG_INTERVAL_MS = 10_000;
    /** 首帧宽限：设备侧 daemon 冷启动 + 编码器初始化可能超过 10s，期内只催 IDR 不判死。 */
    static final long STARTUP_GRACE_MS = 30_000;
    /**
     * 零画面输出判定宽限：已喂包、解码零失败、但从未解码出任何帧且超过此时长
     * → 判定「设备侧不出帧」（畅享 70X 类设备缺陷：合成器不向虚拟屏交付帧，
     * 只有 SPS 参数集到达）。只做诚实标注，不断流——OTA 修复后下代流自动恢复。
     */
    static final long NO_VIDEO_OUTPUT_GRACE_MS = 10_000;
    /** 输入预言机窗口：窗口内有触摸/键盘注入却画面不变 → 流大概率真死，快速重连。 */
    static final long INPUT_ACTIVE_WINDOW_MS = 15_000;
    /**
     * 纯静默兜底（tick 数）：静态画面不推帧是 hosScrcpy 1.0.20 的正常行为，
     * 探活成功的静默不再立刻重连（旧逻辑每 ~25s 误杀健康流，见 v1.0.3 修复）；
     * 仅当静默持续约 5 分钟（覆盖真·静默死亡）才兜底重连一次。
     */
    static final int PASSIVE_RECONNECT_TICKS = 30;
    /**
     * 降采样 hint 量化步长（px）。视图 layoutBounds 有亚像素抖动（±1-2px），
     * 直接 ceil(×2) 会在相邻值间高频翻转，导致 sws 缩放器与环形缓冲逐帧重建
     * （每次 ~18MB 分配）拖垮解码；量化 + 迟滞吸收抖动，尺寸真变了才重建。
     *
     * <p>实测教训（2026-12 iOS HEVC 抖动）：±2px 的 bounds 抖动 ×2 后恰跨一个
     * 8px 量子，迟滞 {@code <} 比较在差值恰等于量子时放行 → 780↔776 每帧翻转
     * （5 分钟 685 次 scaler 重建，画面持续抖动）。步长提到 32 且迟滞改 {@code <=}。</p>
     */
    private static final int HINT_QUANTUM = 32;

    public enum State { IDLE, STREAMING, ERROR, CLOSED }

    private final DeviceConnection connection;
    private final StreamProvider stream;
    private final ControlChannel controller;
    private final TextChannel textInjector;
    private final CoordinateMapper mapper;
    private final String serial;
    private final ExecutorService controlExecutor;
    private final DecoderPump pump;
    private final FrameRenderer renderer;
    private final RenderScheduler renderScheduler;
    private final Consumer<String> statusListener;
    private final ScheduledExecutorService reconnectScheduler;
    private final AtomicInteger reconnectAttempts = new AtomicInteger();
    /** 设备 → 宿主剪贴板回调（MirrorWindow 注册；实现方线程调用，消费方自行切线程）。 */
    private volatile java.util.function.Consumer<String> deviceClipboardSink;
    private final AtomicLong watchdogLastDecoded = new AtomicLong(-1);
    private final java.util.concurrent.atomic.AtomicBoolean reconnectPending =
            new java.util.concurrent.atomic.AtomicBoolean();
    private ScheduledFuture<?> watchdogTask;
    /** 当前生效的降采样 hint（量化后）；null 表示尚未初始化。 */
    private volatile int[] currentHint;
    /** 本代流开始时间（看门狗启动宽限用）；仅看门狗线程读写。 */
    private long streamStartedAtMs;
    /** 连续静默 tick 数（无新帧）；仅看门狗线程读写。 */
    private int silentTicks;
    /** 最近一次输入注入时间（nanoTime；0=从未输入）。看门狗"输入预言机"用。 */
    private final AtomicLong lastInputAtNanos = new AtomicLong();
    /** 本代流零画面输出标记（每代重置；设备重插/重连即重测，不按 serial 持久）。 */
    private final java.util.concurrent.atomic.AtomicBoolean noVideoOutput =
            new java.util.concurrent.atomic.AtomicBoolean();
    /** 本代流是否已解码出帧（每代重置；首次出帧即向监听者确认「视频正常」）。 */
    private final java.util.concurrent.atomic.AtomicBoolean videoVerified =
            new java.util.concurrent.atomic.AtomicBoolean();
    /** 零画面判定回调（单次/代；MirrorWindow 注册，实现方线程调用）。 */
    private volatile Runnable noVideoListener;
    /** 首帧解码确认回调（单次/代；MirrorWindow 注册，实现方线程调用）。 */
    private volatile Runnable videoOkListener;
    /** 最近解码帧几何 {w,h}（frameHook 每帧更新；供窗口比例锁定/旋转适配查询）。 */
    private volatile int[] lastGeometry;
    /** 几何比例变化回调（窗口比例锁定用；比例值变化才回调，帧率高频下去重）。 */
    private volatile java.util.function.Consumer<int[]> geometryListener;
    private final java.util.concurrent.atomic.AtomicBoolean geometryNotified =
            new java.util.concurrent.atomic.AtomicBoolean();
    private volatile double lastNotifiedRatio = -1;
    /** 上次做基准刷新时的帧尺寸（折叠屏/分辨率切换去重；0=尚未刷新过）。 */
    private int lastBasisFrameW;
    private int lastBasisFrameH;
    /** 已推送到解码器的 displaySize（每帧比对去重；0=尚未推送）。 */
    private int lastPushedDisplayW;
    private int lastPushedDisplayH;

    private volatile State state = State.IDLE;

    public MirrorSession(DeviceConnection connection, Consumer<String> statusListener) {
        this(connection, statusListener, new FrameRenderer());
    }

    /**
     * @param renderer 调用方预建的渲染器（窗口可先上屏、会话后台异步启动）；
     *                 本会话独占该渲染器。
     */
    public MirrorSession(DeviceConnection connection, Consumer<String> statusListener,
                         FrameRenderer renderer) {
        this.connection = connection;
        this.statusListener = statusListener;
        this.serial = connection.serial();
        this.renderer = renderer;
        // 设备剪贴板推送 → 转发给注册的消费者（MirrorWindow 置系统剪贴板）
        connection.setClipboardSink(text -> {
            var c = deviceClipboardSink;
            if (c != null) {
                c.accept(text);
            }
        });
        this.stream = connection.video();
        this.controller = connection.control();
        this.textInjector = connection.text();
        int[] screen = connection.screenSize();
        this.mapper = new CoordinateMapper(screen[0], screen[1]);
        this.controlExecutor = Executors.newSingleThreadExecutor(r -> {
            Thread t = new Thread(r, "control-channel");
            t.setDaemon(true);
            return t;
        });
        DiagnosticRegistry.record(serial, Type.SESSION_STARTED, null);
        this.pump = new DecoderPump(serial);
        // 真实显示区（iOS daemon 编码 16 对齐帧大于屏幕：渲染裁右/底对齐边）
        int[] ds = connection.displaySize();
        if (ds != null) {
            pump.setDisplaySize(ds[0], ds[1]);
        }
        this.renderScheduler = new RenderScheduler(pump, renderer);
        this.reconnectScheduler = Executors.newSingleThreadScheduledExecutor(r -> {
            Thread t = new Thread(r, "stream-reconnect");
            t.setDaemon(true);
            return t;
        });
        pump.setErrorHandler(this::onStreamFailure);
        // 丢帧破坏参考链 → 泵催 IDR：接流的催帧通道（daemon screen_stream 写 'K'；
        // 其他流来源为默认空实现，接线无副作用）
        pump.setKeyframeRequester(stream::requestKeyframe);
        // 流就绪即催 IDR：hosScrcpy 1.0.20 首帧参数集可能延迟数秒才推，主动催缩短黑屏
        pump.setReadyListener(() -> {
            if (state != State.CLOSED) {
                try {
                    connection.requestKeyFrame();
                } catch (RuntimeException e) {
                    log.debug("IDR request on ready failed: {}", e.toString());
                }
            }
        });
        renderScheduler.setStatsListener(fps -> {
            // 首帧解码即确认本代视频正常（清「黑屏」判定；~1s 级延迟，比等看门狗 tick 快）
            if (pump.decodedCount() > 0 && videoVerified.compareAndSet(false, true)) {
                Runnable r = videoOkListener;
                if (r != null) {
                    r.run();
                }
            }
            statusKey("ms.stats", fps, pump.decodedCount(), pump.droppedCount(),
                    noVideoOutput.get() ? com.uniscrcpy.util.I18n.t("ms.noVideoSuffix") : "");
        });
        // 旋转自适应：解码帧宽高比变化时同步映射器
        renderScheduler.setFrameHook(() -> {
            var f = pump.latestFrame();
            if (f != null) {
                // 折叠屏/分辨率切换：帧尺寸变化 → 坐标基准刷新 + 平台侧缓存重探
                // （去重到尺寸真变；首帧也走一次，把 Android 基准同步到帧尺寸）
                int fw = f.width();
                int fh = f.height();
                if (fw != lastBasisFrameW || fh != lastBasisFrameH) {
                    lastBasisFrameW = fw;
                    lastBasisFrameH = fh;
                    refreshGeometryBasis(fw, fh);
                }
                boolean landscape = f.width() > f.height();
                if (landscape != mapper.isHorizontal()) {
                    // 方向变化日志（旋转坐标错乱定位用：确认 mapper 与帧几何同步时机）
                    log.info("[{}] rotate geometry: video {}x{} -> {}", serial,
                            f.width(), f.height(), landscape ? "landscape" : "portrait");
                }
                mapper.setHorizontal(landscape);
                // 每帧廉价基准校验（iOS/鸿蒙）：平台侧异步重探（鸿蒙 uitest dumpLayout
                // 尾部防抖 / iOS ctl.sock 重探）落地后 screenSize 变化在此自动生效，
                // 下一帧起坐标即按新显示几何映射（读 volatile + 两次 int 比较，帧率无负担）
                if (!connection.mapperFollowsFrame()) {
                    int[] s = connection.screenSize();
                    if (s != null && s[0] > 0 && s[1] > 0
                            && (s[0] != mapper.basisWidth() || s[1] != mapper.basisHeight())) {
                        mapper.setBasis(s[0], s[1]);
                        log.info("[{}] mapper basis synced from screenSize: {}x{}", serial,
                                s[0], s[1]);
                    }
                }
                // displaySize 传播自愈（2026-12-08 iPhone11 黑边根因）：裁切基准此前只经
                // 构造与「帧尺寸变化」两事件下发——未知态自愈环（3s 节流重探/screenshot
                // geometry 兜底）拿到正确参数时帧尺寸不变、事件不触发 → 解码器 display
                // 停 -1 → 对齐边永不裁。每帧比对推送一次（iOS displaySize 非空才生效；
                // Android/鸿蒙 null 跳过），值不变零成本。
                int[] dsz = connection.displaySize();
                if (dsz != null && dsz[0] > 0 && dsz[1] > 0
                        && (dsz[0] != lastPushedDisplayW || dsz[1] != lastPushedDisplayH)) {
                    lastPushedDisplayW = dsz[0];
                    lastPushedDisplayH = dsz[1];
                    pump.setDisplaySize(dsz[0], dsz[1]);
                    log.info("[{}] display size synced to decoder: {}x{}", serial, dsz[0], dsz[1]);
                }
                lastGeometry = new int[]{f.width(), f.height()};
                // 控制事件坐标空间跟随当前视频几何（旋转后 server 要求
                // screenSize == 当前 videoSize，否则注入事件被丢弃）
                connection.updateVideoGeometry(f.width() > f.height(),
                        f.width(), f.height());
                // 几何比例变化 → 通知窗口比例锁定（去重：比例值不变不回调）。
                // ⚠️ 时序：videoVerified（首帧确认）可能早于首个 frameHook——窗口 fit
                // 必须挂这里而不是首帧确认回调，否则读到 null 几何被静默跳过
                double r = (double) f.width() / f.height();
                var l = geometryListener;
                if (l != null && Math.abs(r - lastNotifiedRatio) > 0.001) {
                    lastNotifiedRatio = r;
                    l.accept(lastGeometry);
                }
            }
        });
        // 自适应降采样：解码输出尺寸跟随视图（×2 超采样，封顶原生），
        // 窗口较小时 YUV→ARGB+缩放合并在一次 sws 里，像素搬运量降一个数量级。
        // hint 量化到 HINT_QUANTUM 并带迟滞：亚像素抖动不触发缩放器重建
        renderer.getView().layoutBoundsProperty().addListener((obs, o, b) -> {
            if (!connection.adaptiveHint()) {
                return; // iOS 固定原生解码输出，禁自适应降采样（抖动根因见 HINT_QUANTUM 注释）
            }
            int[] hint = renderer.desiredOutputSize();
            if (hint == null) {
                return;
            }
            int w = hint[0] / HINT_QUANTUM * HINT_QUANTUM;
            int h = hint[1] / HINT_QUANTUM * HINT_QUANTUM;
            int[] cur = currentHint;
            if (cur != null && Math.abs(cur[0] - w) <= HINT_QUANTUM
                    && Math.abs(cur[1] - h) <= HINT_QUANTUM) {
                return;
            }
            currentHint = new int[]{w, h};
            pump.setOutputSizeHint(currentHint);
        });
    }

    /** 保存当前画面截图到 ~/Pictures/uniscrcpy/，返回文件路径。 */
    /** 最近视频几何 {w,h}（首帧后有值；窗口比例锁定用）。 */
    public int[] videoGeometry() {
        return lastGeometry;
    }

    /** mapper 基准是否跟随帧尺寸（Android 帧空间注入；InputForwarder 基准自愈开关用）。 */
    public boolean mapperFollowsFrame() {
        return connection.mapperFollowsFrame();
    }

    /** 设备逻辑屏幕尺寸 [宽, 高]（iOS=逻辑点；MirrorWindow 首次贴合按设备尺寸定窗用）。 */
    public int[] deviceScreenSize() {
        return connection.screenSize();
    }

    /**
     * 帧尺寸变化（折叠屏展开/收起、分辨率切换）→ 坐标基准刷新（渲染线程调用；
     * 折叠事件低频，允许一次往返延迟）：
     * <ol>
     * <li>平台侧缓存重探：iOS screenSize 一次性缓存 → 重探 ctl.sock status；
     *     鸿蒙重查 SP_daemon -screen（实现方各自挂在 onFrameSizeChanged）。</li>
     * <li>mapper 基准刷新：Android（mapperFollowsFrame）基准=帧尺寸（注入空间==帧空间，
     *     与官方 scrcpy 桌面端 view→视频坐标直注同语义）；其他平台基准=
     *     connection.screenSize() 重查值（鸿蒙静态值时为 no-op）。</li>
     * <li>displaySize 重推：iOS H265 对齐边裁切随新点距基准自适应（displaySize=逻辑点，
     *     H265Decoder.alignCrop 按实际编码帧定标——编码倍率设备间不同 @2x/@3x，
     *     方向交换逻辑已就绪，尺寸变化自动生效）。</li>
     * </ol>
     */
    private void refreshGeometryBasis(int frameWidth, int frameHeight) {
        try {
            connection.onFrameSizeChanged(frameWidth, frameHeight);
        } catch (RuntimeException e) {
            log.warn("[{}] frame size changed re-probe failed: {}", serial, e.toString());
        }
        if (connection.mapperFollowsFrame()) {
            // 基准必须归一化竖屏姿态（{min,max}）：CoordinateMapper 约定「基准存竖屏、
            // 方向由 setHorizontal 互换」。旋转后帧是横屏（如 1600x716），若把横屏原始
            // 尺寸直接存基准，紧接着的 setHorizontal(true) 会二次互换 → 显示尺寸变
            // 716x1600 与画面脱节 → 旋转后点击全错（MBH-AN10 真机实锤 2026-12-07）
            mapper.setBasis(Math.min(frameWidth, frameHeight), Math.max(frameWidth, frameHeight));
        } else {
            int[] s = connection.screenSize();
            if (s != null && s[0] > 0 && s[1] > 0) {
                mapper.setBasis(s[0], s[1]);
            }
        }
        int[] ds = connection.displaySize();
        if (ds != null && ds[0] > 0 && ds[1] > 0) {
            pump.setDisplaySize(ds[0], ds[1]);
        }
        log.info("[{}] frame size changed: {}x{} → mapper basis refreshed", serial,
                frameWidth, frameHeight);
    }

    /** 注册几何比例变化回调（实现方渲染线程调用；去重至比例值变化）。 */
    public void onVideoGeometry(java.util.function.Consumer<int[]> listener) {
        this.geometryListener = listener;
    }

    /** 保存当前画面截图到 ~/Pictures/uniscrcpy/，返回文件路径。 */
    /** 保存当前画面截图到 ~/Pictures/uniscrcpy/，返回文件路径。
     *  优先设备原生截屏（iOS daemon screenshot op：原生分辨率）；回退解码管线当前帧。 */
    public java.nio.file.Path saveScreenshot() throws java.io.IOException {
        java.nio.file.Path dir = java.nio.file.Path.of(
                System.getProperty("user.home"), "Pictures", "uniscrcpy");
        java.nio.file.Files.createDirectories(dir);
        String ts = new java.text.SimpleDateFormat("yyyyMMdd-HHmmss").format(new java.util.Date());
        // 文件名带 serial：多设备同秒批量截图互不覆盖（实测：同秒两台后写覆盖先写，只留一个文件）
        String tag = serial.replaceAll("[^A-Za-z0-9._-]", "-");
        java.nio.file.Path out = dir.resolve("screenshot-" + tag + "-" + ts + ".png");
        // 原生截屏优先（iOS daemon screenshot op——原生分辨率 JPEG）
        try {
            byte[] jpeg = connection.nativeScreenshotJpeg();
            if (jpeg != null && jpeg.length > 0) {
                var img = javax.imageio.ImageIO.read(new java.io.ByteArrayInputStream(jpeg));
                if (img != null) {
                    javax.imageio.ImageIO.write(img, "png", out.toFile());
                    log.info("screenshot (native) saved: {}", out);
                    return out;
                }
            }
        } catch (Exception e) {
            log.debug("native screenshot failed, fallback to decoded frame: {}", e.toString());
        }
        var f = pump.latestFrame();
        if (f == null) {
            throw new SessionException("尚无画面可截图");
        }
        var img = new java.awt.image.BufferedImage(f.width(), f.height(),
                java.awt.image.BufferedImage.TYPE_INT_ARGB);
        int[] px = new int[f.width() * f.height()];
        f.pixels().get(px);
        img.setRGB(0, 0, f.width(), f.height(), px, 0, f.width());
        javax.imageio.ImageIO.write(img, "png", out.toFile());
        log.info("screenshot saved: {}", out);
        return out;
    }

    /**
     * 启动会话；失败抛 SessionException。synchronized：异步启动期间窗口被关时
     * close() 会等待本方法完成（最长为 startCaptureScreen 的设备握手时间），
     * 随后由 close() 正常清理，不泄漏会话。
     */
    public synchronized void start() {
        if (state != State.IDLE) {
            throw new IllegalStateException("session already started: " + state);
        }
        statusKey("ms.connecting");
        pump.start();
        try {
            stream.start(pump);
        } catch (RuntimeException e) {
            state = State.ERROR;
            pump.close();
            statusKey("ms.connectFail", e.getMessage());
            throw e instanceof SessionException se ? se : new SessionException(e.getMessage(), e);
        }
        if (state == State.CLOSED) {
            // 理论上到不了（close 会等本方法），防御性回滚刚建立的流
            log.info("session closed while starting, rolling back");
            try {
                stream.stop();
            } catch (RuntimeException e) {
                log.debug("rollback stream stop failed: {}", e.toString());
            }
            pump.close();
            return;
        }
        renderScheduler.start();
        state = State.STREAMING;
        statusKey("ms.streaming");
        startWatchdog();
        log.info("mirror session started, state=STREAMING");
    }

    public ImageView getView() {
        return renderer.getView();
    }

    public ControlChannel controller() {
        return controller;
    }

    /** 文本通道（键盘输入 / 剪贴板粘贴共用）。 */
    public TextChannel textInjector() {
        return textInjector;
    }

    /** 会话序列号。 */
    public String serial() {
        return serial;
    }

    public CoordinateMapper mapper() {
        return mapper;
    }

    /** 记录一次输入注入（触摸/键盘/粘贴）；看门狗据此判断"有输入却画面不变"。 */
    public void noteInputActivity() {
        lastInputAtNanos.set(System.nanoTime());
    }

    public ExecutorService controlExecutor() {
        return controlExecutor;
    }

    public State state() {
        return state;
    }

    /** 所属平台（会话注册表 key / UI 平台徽标用）。 */
    public Platform platform() {
        return connection.platform();
    }

    /** 平台能力矩阵（UI 按此裁剪功能入口）。 */
    public com.uniscrcpy.adapter.DeviceCaps caps() {
        return connection.caps();
    }

    /** 注册设备剪贴板推送回调（用户在手机上复制文本时触发，任意线程）。 */
    public void onDeviceClipboard(java.util.function.Consumer<String> sink) {
        this.deviceClipboardSink = sink;
    }

    /** 开始录屏（裸 Annex B；不支持的平台返回 false）。 */
    public boolean startRecording() {
        return connection.startRecording();
    }

    /** 停止录屏；返回文件路径，未在录屏返回 null。 */
    public java.nio.file.Path stopRecording() {
        return connection.stopRecording();
    }

    /** 是否正在录屏。 */
    public boolean isRecording() {
        return connection.isRecording();
    }

    /** 累计解码帧数（状态栏/浸泡测试用）。 */
    public long decodedCount() {
        return pump.decodedCount();
    }

    /** 累计丢帧数。 */
    public long droppedCount() {
        return pump.droppedCount();
    }

    private volatile String lastStatusKey;
    private volatile Object[] lastStatusArgs = new Object[0];
    private volatile boolean lastStatusNoVideo;

    private void statusKey(String key, Object... args) {
        if ("ms.stats".equals(key) && args.length == 4) {
            lastStatusKey = key;
            lastStatusArgs = new Object[]{args[0], args[1], args[2]};
            lastStatusNoVideo = noVideoOutput.get();
            status(com.uniscrcpy.util.I18n.t(key, lastStatusArgs)
                    + (lastStatusNoVideo ? com.uniscrcpy.util.I18n.t("ms.noVideoSuffix") : ""));
            return;
        }
        lastStatusKey = key;
        lastStatusArgs = args;
        lastStatusNoVideo = false;
        status(com.uniscrcpy.util.I18n.t(key, args));
    }

    /** 切换语言时立即重译当前状态栏文案（无需等待下一秒 FPS 刷新）。 */
    public String translatedStatus() {
        String k = lastStatusKey;
        if (k == null) {
            return null;
        }
        String base = com.uniscrcpy.util.I18n.t(k, lastStatusArgs);
        if ("ms.stats".equals(k) && lastStatusNoVideo) {
            return base + com.uniscrcpy.util.I18n.t("ms.noVideoSuffix");
        }
        return base;
    }

    private void status(String msg) {
        // 流回调/重连线程上触发时也安全：统一回到 FX 线程更新状态栏
        if (javafx.application.Platform.isFxApplicationThread()) {
            statusListener.accept(msg);
        } else {
            javafx.application.Platform.runLater(() -> statusListener.accept(msg));
        }
    }

    /** 流异常/结束（gRPC 线程）：进入 ERROR 并排队指数退避重连；并发失败合并为一次重连。 */
    private void onStreamFailure(Throwable t) {
        if (serial != null) {
            org.slf4j.MDC.put("serial", serial);
        }
        if (state != State.STREAMING && state != State.ERROR) {
            return;
        }
        if (!reconnectPending.compareAndSet(false, true)) {
            log.debug("reconnect already scheduled, coalescing: {}", t.toString());
            return;
        }
        state = State.ERROR;
        int attempt = reconnectAttempts.incrementAndGet();
        long delay = attempt <= MAX_RECONNECT_ATTEMPTS
                ? Math.min(1000L << (attempt - 1), MAX_RECONNECT_DELAY_MS)
                : SLOW_RETRY_MS;
        statusKey("ms.reconnecting", delay / 1000, attempt);
        log.info("stream failure, reconnect attempt {} in {}ms: {}", attempt, delay, t.toString());
        DiagnosticRegistry.record(serial, Type.STREAM_ERROR, t.toString());
        DiagnosticRegistry.record(serial, Type.RECONNECT_SCHEDULED,
                "第 " + attempt + " 次重连，" + delay + "ms 后");
        try {
            reconnectScheduler.schedule(() -> {
                reconnectPending.set(false);
                reconnect();
            }, delay, TimeUnit.MILLISECONDS);
        } catch (java.util.concurrent.RejectedExecutionException e) {
            // close() 已关闭调度器：竞态窗口内的失败回调直接丢弃
            reconnectPending.set(false);
            log.debug("reconnect discarded, scheduler shut down");
        }
    }

    /** synchronized：与 close() 互斥，避免关窗竞态里把流重新拉活成僵尸会话。 */
    private synchronized void reconnect() {
        if (state == State.CLOSED || state == State.STREAMING) {
            return;
        }
        try {
            stream.stop();
            Thread.sleep(RECONNECT_SETTLE_MS);
            pump.restart();
            stream.start(pump);
            reconnectAttempts.set(0);
            state = State.STREAMING;
            statusKey("ms.streaming");
            startWatchdog();
            log.info("stream reconnected");
            DiagnosticRegistry.record(serial, Type.RECONNECTED, null);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch (RuntimeException e) {
            log.warn("reconnect attempt failed: {}", e.toString());
            onStreamFailure(e);
        }
    }

    private void startWatchdog() {
        watchdogLastDecoded.set(-1);
        silentTicks = 0;
        noVideoOutput.set(false); // 每代流重新实测（重连/重插后不沿用旧结论）
        videoVerified.set(false);
        streamStartedAtMs = System.currentTimeMillis();
        if (watchdogTask != null) {
            watchdogTask.cancel(false);
        }
        watchdogTask = reconnectScheduler.scheduleWithFixedDelay(this::watchdogTick,
                WATCHDOG_INTERVAL_MS, WATCHDOG_INTERVAL_MS, TimeUnit.MILLISECONDS);
    }

    /**
     * 看门狗 tick。hosScrcpy 1.0.20 静态画面不推帧、IDR 请求也不强制推，
     * 「无新帧」≠「流已死」——先探活/看输入活动再决定是否重连：
     * 1. 有新帧 → 清零静默计数，IDR 保活；
     * 2. 首帧未到 → 宽限期内只催 IDR，超宽限重连；
     * 3. 首帧后静默 → {@link #shouldReconnectOnSilence}（探活 + 输入预言机 + 兜底）。
     */
    private void watchdogTick() {
        if (state != State.STREAMING) {
            watchdogLastDecoded.set(-1);
            return;
        }
        long decoded = pump.decodedCount();
        if (decoded != watchdogLastDecoded.get()) {
            watchdogLastDecoded.set(decoded);
            silentTicks = 0;
            requestIdr();
            return;
        }
        silentTicks++;
        if (decoded == 0) {
            // 流已喂入解码器（config/key 到达）且解码零失败：静态画面 + 帧级多线程
            // 延迟（thread_count=4 需 3-4 包才吐首帧）导致输出为 0，不是流死——
            // 只探活，探活成功就一直等（真机：锁屏静止画面曾触发 30s 循环重连）
            if (pump.consumedCount() > 0 && pump.decodeFailedCount() == 0) {
                if (!probeAlive()) {
                    log.warn("stream fed ({} pkts) but no decoded output, probe dead -> reconnect",
                            pump.consumedCount());
                    DiagnosticRegistry.record(serial, Type.WATCHDOG_STALL,
                            "已喂包 " + pump.consumedCount() + " 但零输出且探活失败");
                    onStreamFailure(new StreamStalledException());
                    return;
                }
                if (shouldMarkNoVideoOutput(
                        System.currentTimeMillis() - streamStartedAtMs,
                        decoded, pump.consumedCount(), pump.decodeFailedCount())) {
                    // CAS 守卫：每代流只记一次告警（状态栏常驻提示由 FPS 统计行携带）
                    if (noVideoOutput.compareAndSet(false, true)) {
                        DiagnosticRegistry.record(serial, Type.WATCHDOG_STALL,
                                "会话已 " + (System.currentTimeMillis() - streamStartedAtMs)
                                        + "ms、已喂包 " + pump.consumedCount()
                                        + "，但从未解码出帧 → 设备侧无画面输出");
                        statusKey("ms.noVideo");
                        log.warn("no video output: fed {} pkts, 0 decoded in generation",
                                pump.consumedCount());
                        Runnable r = noVideoListener;
                        if (r != null) {
                            r.run();
                        }
                    }
                }
                log.debug("stream fed ({} pkts) but no decoded output (static screen?), keep waiting",
                        pump.consumedCount());
                requestIdr();
                return;
            }
            if (System.currentTimeMillis() - streamStartedAtMs < STARTUP_GRACE_MS) {
                log.debug("awaiting first frame ({}ms), requesting IDR",
                        System.currentTimeMillis() - streamStartedAtMs);
                requestIdr();
                return;
            }
            log.warn("no frame within startup grace {}ms, reconnecting", STARTUP_GRACE_MS);
            DiagnosticRegistry.record(serial, Type.WATCHDOG_STALL, "启动宽限 " + STARTUP_GRACE_MS + "ms 内零帧");
            onStreamFailure(new StreamStalledException());
            return;
        }
        long lastInput = lastInputAtNanos.get();
        boolean inputActive = lastInput != 0
                && (System.nanoTime() - lastInput) / 1_000_000 < INPUT_ACTIVE_WINDOW_MS;
        boolean probeAlive = probeAlive();
        if (shouldReconnectOnSilence(probeAlive, silentTicks, inputActive)) {
            log.warn("stream silent: probeAlive={}, silentTicks={}, inputActive={} -> reconnect",
                    probeAlive, silentTicks, inputActive);
            DiagnosticRegistry.record(serial, Type.WATCHDOG_STALL,
                    "静默判死：探活=" + probeAlive + " 静默轮=" + silentTicks + " 有输入=" + inputActive);
            onStreamFailure(new StreamStalledException());
            return;
        }
        log.debug("static screen (probe alive, {} silent ticks), keep waiting", silentTicks);
        requestIdr();
    }

    /**
     * 零画面输出判定（纯函数，便于单测）：已喂包且解码零失败（流活着）、
     * 但超宽限仍 0 解码输出 → 设备侧不出帧（区别于 Android 静态画面：
     * 那种情况首帧早已解码、decoded>0，走不到这里）。
     */
    static boolean shouldMarkNoVideoOutput(long generationElapsedMs, long decodedCount,
                                           long consumedCount, long decodeFailedCount) {
        return consumedCount > 0 && decodeFailedCount == 0
                && decodedCount == 0 && generationElapsedMs >= NO_VIDEO_OUTPUT_GRACE_MS;
    }

    /** 本代流是否判定为设备侧零画面输出（控制中心据此在设备卡片上打警示标签）。 */
    public boolean isNoVideoOutput() {
        return noVideoOutput.get();
    }

    /** 注册零画面判定回调（单次/代；实现方线程调用，消费方自行切线程）。 */
    public void onNoVideoOutput(Runnable listener) {
        this.noVideoListener = listener;
    }

    /** 注册首帧解码确认回调（单次/代；实现方线程调用，消费方自行切线程）。 */
    public void onVideoVerified(Runnable listener) {
        this.videoOkListener = listener;
    }

    /**
     * 静默判死决策（纯函数，便于单测）：
     * - 有输入活动且连续 2 轮无帧 → 死（输入本应改变画面）；
     * - 探活失败 → 死（守护进程/通道异常）；
     * - 探活正常 = 静态画面，仅静默累计到兜底轮数才重连（覆盖真·静默死亡）。
     */
    static boolean shouldReconnectOnSilence(boolean probeAlive, int silentTicks, boolean inputActive) {
        if (inputActive && silentTicks >= 2) {
            return true;
        }
        if (!probeAlive) {
            return true;
        }
        return silentTicks >= PASSIVE_RECONNECT_TICKS;
    }

    /** 探活：验证设备侧守护进程仍然活着（实现见各平台 DeviceConnection）。 */
    private boolean probeAlive() {
        return connection.probeAlive();
    }

    private void requestIdr() {
        try {
            connection.requestKeyFrame();
        } catch (RuntimeException e) {
            log.warn("requestIDRFrame failed: {}", e.toString());
            onStreamFailure(e);
        }
    }

    /** synchronized：与异步 start() 互斥，启动中关窗会等启动完成后再清理。 */
    @Override
    public synchronized void close() {
        if (state == State.CLOSED) {
            return;
        }
        state = State.CLOSED;
        DiagnosticRegistry.record(serial, Type.SESSION_CLOSED, null);
        renderScheduler.stop();
        if (watchdogTask != null) {
            watchdogTask.cancel(false);
        }
        reconnectScheduler.shutdownNow();
        stream.stop();
        pump.close();
        textInjector.close();
        controlExecutor.shutdownNow();
        connection.close();
        statusKey("ms.disconnected");
        log.info("mirror session closed");
    }
}
