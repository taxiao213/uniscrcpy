package com.uniscrcpy.adapter.harmony;

import com.uniscrcpy.adapter.AdapterException;
import com.uniscrcpy.adapter.ControlChannel;
import com.uniscrcpy.adapter.DeviceCaps;
import com.uniscrcpy.adapter.DeviceConnection;
import com.uniscrcpy.adapter.Platform;
import com.uniscrcpy.adapter.StreamProvider;
import com.uniscrcpy.adapter.TextChannel;
import com.uniscrcpy.adapter.VideoConfig;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.nio.file.Path;
import java.util.Arrays;
import java.util.concurrent.ConcurrentHashMap;

/**
 * HarmonyOS 会话连接：把 hosScrcpy 桥 + gRPC 流 + uitest/uinput 控制 + hdc 探活
 * 打包成统一的 {@link DeviceConnection}。装配逻辑原样取自 MirrorSession 构造器
 * （M1 收编，零逻辑改动）；设备侧细节见 docs/HOS_SCRCPY_PROTOCOL.md。
 *
 * @Author: taxiao
 * WeChat：他晓
 * Github: https://github.com/taxiao213
 */
public final class HarmonyConnection implements DeviceConnection {

    private static final Logger log = LoggerFactory.getLogger(HarmonyConnection.class);
    /** hdc screenSize 不可得时的兜底分辨率（原 MirrorSession 常量）。 */
    private static final int[] FALLBACK_SCREEN = {1080, 2400};
    /** 按设备序列号缓存原生分辨率（跳过每次投屏 ~1.3s 的 SP_daemon -screen 串行查询）。 */
    private static final ConcurrentHashMap<String, int[]> NATIVE_SIZE_CACHE = new ConcurrentHashMap<>();

    private final HosScrcpyBridge bridge;
    private final HosScrcpyStream stream;
    private final DeviceController controller;
    private final TextInjector textInjector;
    private final HdcClient hdc;
    /** 当前显示物理分辨率（折叠屏展开/收起后由 onFrameSizeChanged 重查更新）。 */
    private volatile int[] screenSize;
    private final String serial;
    /** 粘贴板轮询器（设备 → 宿主剪贴板；hosScrcpy 1.0.20 无剪贴板 API，shell 兜底）。 */
    private java.util.concurrent.ScheduledExecutorService clipboardPoller;
    private volatile String lastClipboardHash = "";

    HarmonyConnection(String sn, VideoConfig config) {
        Path jar = HosScrcpyLocator.locate()
                .orElseThrow(() -> new AdapterException(HosScrcpyLocator.guidance()));
        Path hdcPath = HdcLocator.locate();
        HdcClient hdc = new HdcClient(hdcPath);
        this.hdc = hdc;
        // 先查原生分辨率再把 maxSize 映射成 hosScrcpy 的整数 scale 因子（会话打开一次性生效）。
        // hosScrcpy 无 maxSize API，只有 setScale(int)（设备侧服务参数 -scale N，1=原生）：
        // scale = ceil(原生长边 / maxSize)——取"不超出所选档位"的最小整数分比（档位近似语义，
        // 区别于 Android scrcpy 的精确封顶）。2026-12-04 修复：此前 maxSize 从未传给设备，
        // 分辨率调节对鸿蒙无效（用户实测反馈）。
        // 优先使用按设备序列号缓存的原生分辨率（折叠屏展开/收起后由 onFrameSizeChanged 异步重探兜底）
        int[] nativeSize = resolveNativeSize(hdc, sn);
        int nativeLong = Math.max(nativeSize[0], nativeSize[1]);
        int scale = 1;
        if (config.maxSize() > 0 && nativeLong > 0) {
            scale = Math.max(1, (int) Math.ceil((double) nativeLong / config.maxSize()));
        }
        VideoConfig effective = config.scale() == scale ? config : config.withScale(scale);
        if (scale != 1) {
            log.info("harmony scale mapped: maxSize={} native={}x{} → scale={}（设备编码约 {}x{}）",
                    config.maxSize(), nativeSize[0], nativeSize[1], scale,
                    nativeSize[0] / scale, nativeSize[1] / scale);
        }
        this.bridge = HosScrcpyBridge.open(jar, sn, hdcPath.toString(), effective);
        this.stream = new HosScrcpyStream(bridge, sn);
        // 显示尺寸传给控制器：滚轮手势窗口双端钳制用（手势平移进屏幕，避免越界拒收
        // 与顶缘回弹「反向」观感）
        this.controller = new DeviceController(bridge, hdc, sn,
                new int[]{nativeSize[0], nativeSize[1]});
        this.textInjector = new TextInjector(
                new DeviceShell(
                        (cmd, timeout) -> bridge.executeShellCommand(cmd, timeout), hdc, sn), sn);
        this.screenSize = nativeSize;
        this.serial = sn;
        // 投屏不息屏（后台异步执行，不阻塞 startCaptureScreen 起流 ~160ms）
        holdDeviceAwakeAsync(hdc, sn);
    }

    static int[] resolveNativeSize(HdcClient hdc, String sn) {
        int[] cached = NATIVE_SIZE_CACHE.get(sn);
        if (cached != null) {
            log.info("harmony native size cache hit for {}: {}x{}", sn, cached[0], cached[1]);
            return Arrays.copyOf(cached, cached.length);
        }
        var probed = hdc.screenSize(sn);
        if (probed.isPresent()) {
            int[] sz = probed.get();
            NATIVE_SIZE_CACHE.put(sn, Arrays.copyOf(sz, sz.length));
            return sz;
        }
        return Arrays.copyOf(FALLBACK_SCREEN, FALLBACK_SCREEN.length);
    }

    private static void holdDeviceAwakeAsync(HdcClient hdc, String sn) {
        Thread t = new Thread(() -> {
            try {
                hdc.shell(sn, "power-shell timeout -o 86400000", 10);
                log.info("harmony wake-lock applied (sleep timeout=24h) for {}", sn);
            } catch (RuntimeException e) {
                log.warn("harmony wake-lock failed (screen may sleep during mirroring): {}", e.toString());
            }
        }, "harmony-wakelock-" + sn);
        t.setDaemon(true);
        t.start();
    }

    @Override
    public String serial() {
        return serial;
    }

    @Override
    public Platform platform() {
        return Platform.HARMONY;
    }

    @Override
    public DeviceCaps caps() {
        return DeviceCaps.harmony();
    }

    @Override
    public StreamProvider video() {
        return stream;
    }

    @Override
    public void requestKeyFrame() {
        stream.requestIDRFrame();
    }

    @Override
    public boolean probeAlive() {
        try {
            long t0 = System.nanoTime();
            bridge.executeShellCommand("param get const.product.name", 5);
            log.debug("watchdog probe ok ({}ms)", (System.nanoTime() - t0) / 1_000_000);
            return true;
        } catch (RuntimeException e) {
            log.warn("watchdog probe failed: {}", e.toString());
            return false;
        }
    }

    @Override
    public ControlChannel control() {
        return controller;
    }

    @Override
    public TextChannel text() {
        return textInjector;
    }

    @Override
    public int[] screenSize() {
        return screenSize;
    }

    /**
     * 折叠屏适配（2026-12-07 真机修正）：raw 帧尺寸变化 → **异步尾部防抖重探**
     * uitest dumpLayout 根节点 bounds（归一化竖屏基准）。
     *
     * <p>基准源实证（Pura X 真机）：SP_daemon -screen 报外屏面板固定模式（980x980），
     * 不跟随折叠切换——首版用它重查，展开后返回值与缓存相同（静默失效），展开态坐标全错；
     * uitest dumpLayout 根节点 bounds 是触摸注入坐标空间的权威来源，展开实测
     * [0,0][1320,2120]（内屏原生）。重查落地后由 MirrorSession.frameHook 每帧基准校验
     * （screenSize ≠ mapper 基准 → setBasis）自动生效。</p>
     *
     * <p>异步防抖原因：展开动画期帧尺寸连续变化（首版日志实测 1.5s 内 3 次事件），
     * 同步探（~1s dump）会阻塞渲染线程且拿到过渡值；尾部防抖拿稳定值、不占渲染线程。
     * hosScrcpy 设备侧对折叠切换还会动态调码率——帧尺寸波动且 ≠ 内屏原生
     * （756x1216 vs 1320x2120），**帧尺寸不能当鸿蒙基准**（与 Android 帧空间注入不同）。</p>
     */
    @Override
    public void onFrameSizeChanged(int videoWidth, int videoHeight) {
        lastFoldFrameW = videoWidth;
        lastFoldFrameH = videoHeight;
        if (foldProbeScheduled.compareAndSet(false, true)) {
            probeExecutor().schedule(this::foldProbe, FOLD_PROBE_DELAY_MS,
                    java.util.concurrent.TimeUnit.MILLISECONDS);
        }
    }

    /** 尾部防抖窗口：最后一次帧尺寸变化后静默此时长才重探（避开展开动画过渡值）。 */
    private static final long FOLD_PROBE_DELAY_MS = 1200;
    /** 尾部防抖重探调度器（懒建；close 时关闭）。 */
    private volatile java.util.concurrent.ScheduledExecutorService foldProbeExecutor;
    private final java.util.concurrent.atomic.AtomicBoolean foldProbeScheduled =
            new java.util.concurrent.atomic.AtomicBoolean();
    /** 最近一次帧尺寸变化事件的尺寸（诊断日志用）。 */
    private volatile int lastFoldFrameW;
    private volatile int lastFoldFrameH;

    /** 尾部防抖重探：uitest dumpLayout 根 bounds → 更新 screenSize（frameHook 每帧校验联动）。 */
    private void foldProbe() {
        foldProbeScheduled.set(false);
        try {
            hdc.uiDumpBounds(serial).ifPresent(b -> {
                int[] cur = screenSize;
                if (b[0] != cur[0] || b[1] != cur[1]) {
                    screenSize = b;
                    log.info("harmony screen size re-probed (uitest dumpLayout, frame {}x{}): {}x{}",
                            lastFoldFrameW, lastFoldFrameH, b[0], b[1]);
                }
            });
        } catch (RuntimeException e) {
            log.warn("harmony fold probe failed: {}", e.toString());
        }
    }

    private java.util.concurrent.ScheduledExecutorService probeExecutor() {
        java.util.concurrent.ScheduledExecutorService ex = foldProbeExecutor;
        if (ex == null) {
            synchronized (this) {
                if (foldProbeExecutor == null) {
                    foldProbeExecutor = java.util.concurrent.Executors
                            .newSingleThreadScheduledExecutor(r -> {
                                Thread t = new Thread(r, "harmony-fold-probe-" + serial);
                                t.setDaemon(true);
                                return t;
                            });
                }
                ex = foldProbeExecutor;
            }
        }
        return ex;
    }

    /**
     * 设备 → 宿主剪贴板（轮询兜底）：hosScrcpy 1.0.20-beta 无剪贴板 API，
     * 也没有剪贴板变更事件 → 借 {@code executeShellCommand} 读系统粘贴板服务，
     * 每 2s 比对内容变化推送。hidumper 输出格式待鸿蒙真机标定——解析不出文本时
     * 静默降级（不会误推垃圾）；标定后调 {@link HarmonyClipboard#parsePasteboardText}。
     */
    @Override
    public void setClipboardSink(java.util.function.Consumer<String> sink) {
        stopClipboardPoller();
        if (sink == null) {
            return;
        }
        lastClipboardHash = "";
        clipboardPoller = java.util.concurrent.Executors.newSingleThreadScheduledExecutor(r -> {
            Thread t = new Thread(r, "harmony-clipboard-" + serial);
            t.setDaemon(true);
            return t;
        });
        clipboardPoller.scheduleWithFixedDelay(() -> {
            try {
                String dump = bridge.executeShellCommand(
                        HarmonyClipboard.DUMP_COMMAND, 5);
                String text = HarmonyClipboard.parsePasteboardText(dump);
                if (text == null || text.isEmpty()) {
                    return;
                }
                String hash = Integer.toHexString(text.hashCode()) + ":" + text.length();
                if (hash.equals(lastClipboardHash)) {
                    return;
                }
                lastClipboardHash = hash;
                log.info("device clipboard changed ({} chars)", text.length());
                sink.accept(text);
            } catch (RuntimeException e) {
                log.debug("clipboard poll failed: {}", e.toString());
            }
        }, 1, 2, java.util.concurrent.TimeUnit.SECONDS);
    }

    private void stopClipboardPoller() {
        if (clipboardPoller != null) {
            clipboardPoller.shutdownNow();
            clipboardPoller = null;
        }
    }

    @Override
    public void close() {
        stopClipboardPoller();
        var probe = foldProbeExecutor;
        if (probe != null) {
            probe.shutdownNow();
        }
        bridge.close();
    }
}
