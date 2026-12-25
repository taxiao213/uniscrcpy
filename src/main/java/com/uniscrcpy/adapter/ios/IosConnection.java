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

            // ⓪ AirPlay 发送端设备独立分类（2026-12-23）：serial=发送端远端地址
            //（"/"前缀，IosDeviceEnumerator 下发），本就不是 USB/UDID 设备——
            // daemon/go-ios 通道对它无从谈起。此前三分探测第一档只要 daemon
            // 在跑就命中 ipc → screen_stream 被拒（iOS16 老机"屏幕媒体流要
            // iOS 27 及以上"）→ 无限重连无画面。AirPlay sender 一律走
            // viewonly（AirPlay 被动镜像流），不影响 USB 设备的 ipc/devicekit
            // 探测路径
            if (remote.startsWith("/") && manager.sessionOf(remote) != null) {
                probeResult = "viewonly";
                caps = DeviceCaps.iosViewOnly();
                control = new NoopControl();
                text = new NoopText();
                screenSize = new int[]{0, 0};
                log.info("iOS AirPlay 发送端 → viewonly（AirPlay 被动镜像，无远控）: {}", remote);
                return caps;
            }
            // ① iphone-control daemon（iOS 27+ 原生，零签名）
            // 视频流 = daemon ctl.sock screen_stream（HEVC 60fps）、控制 = ctl.sock touch 直传，
            // 全部直连 daemon——viewer（HTTP :8200）只是 sock 不可用时的兜底通道，
            // 不再自动启（曾每次投屏弹 Terminal 窗口执行 iphone-control viewer）。
            String token = viewerToken();
            // 多设备路由（2026-12-07）：注册表有该 UDID → 命名实例 socket；无 → 默认
            // 实例（单设备注册表为空，行为与改造前逐字一致）。实例由枚举器在
            // ≥2 台 iOS 设备在线时自动登记（IpcInstances.ensureForDevices）。
            String endpoint = IpcInstances.endpointFor(remote);
            ipcEndpoint = endpoint;
            // 探测双通道：ctl.sock 实测可连（最可靠——sock 由 daemon 创建，可连即原生
            // 通道可用）|| CLI status（daemonReady，PATH 敏感，兜底）。
            // 2026-12-01 真机实锤：仅 CLI 探测时裸命令名找不到（PATH 无 ~/.local/bin）
            // → 误判 ViewOnly（侧边栏只剩截图），而 ctl.sock 视频流实际正常
            boolean daemonReady = IpcHttpControl.sockAvailable(endpoint) || IpcHttpControl.daemonReady();
            if (daemonReady) {
                probeResult = "ipc";
                log.info("iOS iphone-control daemon 就绪（endpoint={}）", endpoint);

                // 默认 daemon 钉住（2026-12-08 黑屏根治）：无实例的路由由默认 daemon
                // 负责，其 PinCurrent 会停留在上次选中/缓存的设备——那台被拔掉后 daemon
                // 对任何请求都报「手机未连接」，新设备的投屏无限重连黑屏（本机实测：
                // 11 拔掉、17e 投屏黑屏）。会话启动前 select 钉住目标设备（尽力而为，
                // 失败不阻断——流若可用照连）。实例路由不动：钉住/释放由 IpcInstances
                // claim 管理（instance add 语义），外部 select 会与它打架。
                if (IpcInstances.forUdid(remote) == null) {
                    pinDefaultDaemon(remote);
                }

                IpcHttpControl ipc = IpcHttpControl.forDevice(token, remote);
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
        //    端点=caps() 时按 UDID 路由的实例 socket（多设备，2026-12-07）
        String endpoint = ipcEndpoint != null ? ipcEndpoint : IpcInstances.endpointFor(remote);
        if ("ipc".equals(pr) && IpcHttpControl.sockAvailable(endpoint)) {
            log.info("iOS video: DaemonVideoStream (ctl.sock screen_stream HEVC 30fps+, endpoint={})", endpoint);
            return new DaemonVideoStream(remote, endpoint);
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
                closed = false; // 重连复用 StreamProvider 时必须复位，否则立刻退出成重连风暴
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
        // 就绪判定：streamReady（GET /stream 升级，反向流模式）**或** frames 非空
        //（mirror TCP 直推模式没有 /stream 升级——streamConnectionID 定位会话后
        // iPhone 直接推帧，帧到达即视为就绪。2026-12-23 实测 TCP 模式下只等
        // streamReady 会 30s 超时误报）
        while (!st.streamReady && st.frames.isEmpty() && !st.ended && !closed
                && System.currentTimeMillis() < deadline) {
            try { Thread.sleep(50); } catch (InterruptedException e) {
                Thread.currentThread().interrupt(); return;
            }
        }
        if (!st.streamReady && st.frames.isEmpty()) {
            sink.onStreamError(new IllegalStateException("AirPlay 镜像流未就绪（等待 iPhone 侧发起）"));
            return;
        }
        try {
            // 打开投屏窗口即恢复 AirPlay 音频播放；关闭投屏窗口时立即静音
            manager.setAudioMuted(false);
            // 原子切换到实时消费并取走从当前会话最新 IDR 起的完整连续 GOP 快照：
            // 严禁用旧 IDR + clear() 跳到最新 P 帧（会导致 H.264 frame_num 断层，
            // FFmpeg 填入全零参考帧 → 绿屏花屏）。
            List<byte[]> snapshot = st.beginConsumeAndSnapshot();
            boolean useWarmRelay = snapshot.isEmpty() && st.shouldUseWarmRelay();
            if (useWarmRelay) {
                // 关窗后重开投屏且 GOP 已超上限：走热备解码器即时续播（零黑屏、零快放、零花屏）
                log.info("AirPlay 重开投屏：启用热备解码器即时续播");
                st.setRelayJpeg(true);
                long lastSeq = -1;
                while (!closed && !st.ended) {
                    long seq = st.latestJpegSeq();
                    if (seq != lastSeq) {
                        byte[] jpg = st.latestJpeg();
                        if (jpg != null) {
                            lastSeq = seq;
                            sink.onJpegFrame(jpg);
                        }
                    }
                    // 若 iPhone 发了新的完整 IDR，自动切回原生 H.264 路径
                    if (!st.shouldUseWarmRelay()) {
                        log.info("AirPlay 收到新 IDR，从热备续播切回原生 H.264");
                        st.setRelayJpeg(false);
                        snapshot = st.beginConsumeAndSnapshot();
                        useWarmRelay = false;
                        break;
                    }
                    Thread.sleep(10);
                }
            }
            if (closed || st.ended) {
                sink.onStreamEnded();
                return;
            }
            boolean haveIdr = !snapshot.isEmpty();
            boolean haveParams = false;
            if (haveIdr) {
                log.info("AirPlay 连续 GOP 冷启动回放: {} 帧（零参考链断层）", snapshot.size());
                int fed = 0;
                for (int i = 0; i < snapshot.size() && !closed && !st.ended; i++) {
                    byte[] f = snapshot.get(i);
                    boolean isParams = com.uniscrcpy.core.decode.H264Decoder.isParameterSets(f);
                    if (isParams) {
                        haveParams = true;
                    }
                    sink.onH264Frame(f);
                    if (isParams && i == 0) {
                        // 给 DecoderPump 留出首次 avcodec_open2 时间，避免后续 IDR 被 cap=8 队列顶掉
                        Thread.sleep(250);
                    } else if (++fed % 4 == 0) {
                        // 分批节流，确保 DecoderPump.pending(cap=8) 不溢出断链
                        Thread.sleep(16);
                    }
                }
            } else if (st.lastParamSets != null) {
                // GOP 已超上限作废：先把最新 SPS/PPS 喂给解码器就绪，等待下一个完整 IDR
                haveParams = true;
                sink.onH264Frame(st.lastParamSets);
            }
            while (!closed && !st.ended) {
                byte[] frame = st.frames.poll(FRAME_DRAIN_INTERVAL_MS, TimeUnit.MILLISECONDS);
                if (frame == null) {
                    continue;
                }
                if (!haveIdr) {
                    if (com.uniscrcpy.core.decode.H264Decoder.isParameterSets(frame)) {
                        haveParams = true;
                        sink.onH264Frame(frame);
                        continue;
                    }
                    if (!com.uniscrcpy.adapter.ios.IosAirPlayManager.containsIdrNal(frame)
                            || !haveParams) {
                        continue; // 无完整 IDR 前压住 P 帧，避免解出全零绿帧
                    }
                    haveIdr = true;
                }
                sink.onH264Frame(frame);
            }
            sink.onStreamEnded();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            sink.onStreamEnded();
        } finally {
            st.setRelayJpeg(false);
            st.endConsume();
            manager.setAudioMuted(true);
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
            // 未知态自愈：daemon「准备手机」有延迟成功窗口（实例 daemon 冷备/AX 服务
            // 慢起），3s 节流后台重探——消费点=MirrorSession 每帧基准校验/displaySize，
            // 探到即下一帧全链收敛（2026-12-08 iPhone17e 黑边自愈环）
            scheduleUnknownProbe();
            return screenSize;
        }
        return new int[]{Math.min(screenSize[0], screenSize[1]),
                Math.max(screenSize[0], screenSize[1])};
    }

    /**
     * 默认 daemon select 钉住目标设备（CLI 走应用自带二进制，与 daemon 版本同源）。
     * 尽力而为：失败仅日志——daemon 恰好已控制目标设备时 select 幂等无害；
     * 15s 超时上限（daemon 切换会重启控制通道，秒级）。
     */
    private void pinDefaultDaemon(String udid) {
        try {
            var bin = IpcLocator.locate();
            var r = com.uniscrcpy.util.ProcessRunner.run(
                    java.util.List.of(bin.toString(), "select", udid), 15,
                    java.util.concurrent.TimeUnit.SECONDS);
            log.info("daemon pin {}: ok={} {}", udid, r.ok(),
                    r.output().isBlank() ? "" : r.output().trim().split("\\R")[0]);
        } catch (RuntimeException e) {
            log.warn("daemon pin {} failed: {}", udid, e.toString());
        }
    }

    /** 未知态节流重探的最小间隔（ms）。 */
    private static final long UNKNOWN_PROBE_INTERVAL_MS = 3000;
    private volatile long lastUnknownProbeMs;
    private final java.util.concurrent.atomic.AtomicBoolean unknownProbeInFlight =
            new java.util.concurrent.atomic.AtomicBoolean();

    /** 后台单飞重探屏幕参数（不占渲染/控制线程）；成功即更新 screenSize。 */
    private void scheduleUnknownProbe() {
        long now = System.currentTimeMillis();
        if (now - lastUnknownProbeMs < UNKNOWN_PROBE_INTERVAL_MS
                || !unknownProbeInFlight.compareAndSet(false, true)) {
            return;
        }
        lastUnknownProbeMs = now;
        Thread t = new Thread(() -> {
            try {
                if (control instanceof IpcHttpControl ipc) {
                    int[] sz = ipc.refreshScreenSize();
                    if (sz != null && sz[0] > 0 && sz[1] > 0) {
                        screenSize = sz;
                        log.info("iOS screen size self-heal probe: {}x{}", sz[0], sz[1]);
                    }
                }
            } catch (RuntimeException e) {
                log.debug("unknown-state screen probe failed: {}", e.toString());
            } finally {
                unknownProbeInFlight.set(false);
            }
        }, "ios-screen-reprobe-" + remote);
        t.setDaemon(true);
        t.start();
    }

    /** 设备逻辑点尺寸（竖放基准）：H265 解码器按实际编码帧自动定标裁切对齐边
     *  （编码倍率设备间不同——12 mini @2x=832x1808、iPhone18,5 @3x=1184x2576，
     *  探针 2026-12-07 实测；旧硬编码 ×2 把 3x 流裁成 66% 放大画面）。 */
    @Override
    public int[] displaySize() {
        caps();
        int[] sz = screenSize;
        if (sz == null || sz[0] <= 0 || sz[1] <= 0) {
            return null;
        }
        return new int[]{sz[0], sz[1]};
    }

    /** 设备原生截屏（daemon screenshot op，原生分辨率 JPEG）。 */
    @Override
    public byte[] nativeScreenshotJpeg() {
        return control instanceof IpcHttpControl ipc ? ipc.screenshotJpeg() : null;
    }

    /** 上次触发重探的 raw 帧尺寸（去重；-1=尚未触发过）。 */
    private volatile int lastProbeFrameW = -1;
    /** caps() 时按 UDID 路由出的 daemon 端点（多设备实例 socket；video() 复用，见 IpcInstances）。 */
    private volatile String ipcEndpoint;
    private volatile int lastProbeFrameH = -1;

    /**
     * 折叠屏适配（2026-12-07）：raw 帧尺寸变化 → screenSize 一次性缓存作废 + 重探。
     * 仅 ipc 路径（daemon 屏幕流）；旋转不改帧尺寸（恒竖屏帧 + rotation 元数据，
     * 2026-12-02 实锤），不会误触发。displaySize/mapper 基准全部派生自 screenSize，
     * MirrorSession.refreshGeometryBasis 在本调用后重读 screenSize/displaySize 联动生效
     * （H265 16 对齐裁切随新显示区自适应，convert 方向交换逻辑已就绪）。
     */
    @Override
    public void onFrameSizeChanged(int videoWidth, int videoHeight) {
        if (!"ipc".equals(probeResult)) {
            return; // viewonly 无控制面；DeviceKit 路线折叠行为未知，维持缓存
        }
        if (videoWidth == lastProbeFrameW && videoHeight == lastProbeFrameH) {
            return; // 同尺寸去重（frameHook 帧级调用，仅真实变化探一次）
        }
        lastProbeFrameW = videoWidth;
        lastProbeFrameH = videoHeight;
        if (control instanceof IpcHttpControl ipc) {
            try {
                int[] sz = ipc.refreshScreenSize();
                if (sz[0] > 0 && sz[1] > 0) {
                    screenSize = sz;
                }
            } catch (RuntimeException e) {
                log.warn("iOS screenSize re-probe failed: {}", e.toString());
            }
        }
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
