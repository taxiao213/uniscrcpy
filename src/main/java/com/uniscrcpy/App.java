package com.uniscrcpy;

import com.uniscrcpy.adapter.AdapterRegistry;
import com.uniscrcpy.adapter.DeviceAdapter;
import com.uniscrcpy.adapter.DeviceEnumerator;
import com.uniscrcpy.adapter.Platform;
import com.uniscrcpy.adapter.android.AdbClient;
import com.uniscrcpy.adapter.android.AdbDeviceMonitor;
import com.uniscrcpy.adapter.android.AndroidDeviceAdapter;
import com.uniscrcpy.adapter.android.AdbLocator;
import com.uniscrcpy.adapter.android.ScrcpyServerLocator;
import com.uniscrcpy.adapter.harmony.DeviceMonitor;
import com.uniscrcpy.adapter.harmony.HarmonyDeviceAdapter;
import com.uniscrcpy.adapter.ios.IosAirPlayManager;
import com.uniscrcpy.adapter.ios.IosDeviceEnumerator;
import com.uniscrcpy.adapter.ios.IosDeviceAdapter;
import com.uniscrcpy.adapter.harmony.HdcLocator;
import com.uniscrcpy.cli.CliOptions;
import com.uniscrcpy.core.session.SessionManager;
import com.uniscrcpy.device.DeviceInfo;
import com.uniscrcpy.ui.ControlCenterView;
import com.uniscrcpy.ui.MirrorWindow;
import com.uniscrcpy.ui.UiLog;
import com.uniscrcpy.util.AppConfig;
import com.uniscrcpy.util.I18n;
import javafx.animation.PauseTransition;
import javafx.application.Application;
import javafx.scene.Scene;
import javafx.scene.SnapshotParameters;
import javafx.stage.Stage;
import javafx.util.Duration;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static com.uniscrcpy.util.I18n.t;

/**
 * uniscrcpy 入口：控制中心（设备 Hub）+ 投屏窗口 ×N。
 * 双平台装配（鸿蒙 hdc/hosScrcpy + Android adb/scrcpy-server），双击设备发起投屏；
 * 支持 CLI 自动连接（--serial）。
 *
 * @Author: taxiao
 * WeChat：他晓
 * CSDN:http://blog.csdn.net/yin13753884368/article
 * Github: https://github.com/taxiao213
 */

public class App extends Application {

    private static final Logger log = LoggerFactory.getLogger(App.class);
    /** 运行时从 app.properties 读取（构建期由 Maven 过滤注入 pom 版本），永远与 tag 一致。 */
    public static final String VERSION = loadVersion();

    private static String loadVersion() {
        try (var in = App.class.getResourceAsStream("/app.properties")) {
            if (in != null) {
                var p = new java.util.Properties();
                p.load(in);
                String v = p.getProperty("app.version");
                // 含 ${ 说明资源过滤未生效（直接跑 classes 目录），按未知版本兜底
                if (v != null && !v.isBlank() && !v.contains("${")) {
                    return v.trim();
                }
            }
        } catch (java.io.IOException e) {
            log.warn("read app.properties failed: {}", e.toString());
        }
        return "0.0.0-dev";
    }

    private static CliOptions cliOptions = CliOptions.defaults();

    private DeviceEnumerator harmonyMonitor;
    private DeviceEnumerator androidMonitor;
    private DeviceEnumerator iosMonitor;
    private IosAirPlayManager iosAirPlay;
    private ControlCenterView controlCenter;
    private AppConfig config;
    private com.uniscrcpy.adapter.harmony.HdcClient hdc;
    /** Android adb 客户端（设备监视与文件推送/安装共用）。 */
    private com.uniscrcpy.adapter.android.AdbClient androidAdb;
    private boolean noControl;
    private boolean autoConnectDone;
    /** 会话注册表（平台:序列号[:槽位] → 会话）。 */
    private final SessionManager sessions = new SessionManager();
    /** 窗口注册表：key = serial[:槽位] → 投屏窗口。 */
    private final Map<String, MirrorWindow> mirrorWindows = new HashMap<>();
    private AdapterRegistry registry;
    /** 最近一次合并的设备列表（合并回调的交叉读取用）。 */
    private volatile List<DeviceInfo> lastDevices = List.of();

    @Override
    public void start(Stage stage) {
        // FX 线程未捕获异常默认只打印到 stderr（打包后不可见），落盘便于排查闪退
        Thread.currentThread().setUncaughtExceptionHandler((t, e) ->
                log.error("uncaught exception on FX application thread", e));
        config = AppConfig.load();
        applyCliToConfig();
        // 界面语言在视图构建前就位（首启默认中文；此后以用户在控制中心右上角的选择为准）
        I18n.setLang(config.language());

        hdc = new com.uniscrcpy.adapter.harmony.HdcClient();
        // 接收端名称固定 uniscrcpy（中英文一致，2026-12-16 用户定稿——iPhone 投屏列表里的设备名不做双语）
        iosAirPlay = new IosAirPlayManager(IosAirPlayManager.DEFAULT_PORT,
                "uniscrcpy", com.uniscrcpy.adapter.ios.crypto.IosKeys.loadDefault());
        registry = new AdapterRegistry()
                .register(new HarmonyDeviceAdapter())
                .register(new AndroidDeviceAdapter())
                .register(new IosDeviceAdapter(iosAirPlay));

        controlCenter = new ControlCenterView(this::onDeviceSelected,
                this::connectWireless, this::disconnectWireless,
                this::closeSessionsOf, this::focusSessionsOf,
                this::pushFileToDevice, this::installApkOnDevice,
                this::stopAllSessions, this::usbToWireless,
                sessions, config);
        controlCenter.applyConfig(config.maxResolution(), config.bitRateMbps(), config.fps());
        controlCenter.setWirelessAddr(config.lastWirelessAddr());

        // 工具可用性探测（状态栏如实显示 + 日志）
        boolean adbOk = toolAvailable(() -> com.uniscrcpy.adapter.android.AdbLocator.locate());
        boolean hdcOk = toolAvailable(() -> HdcLocator.locate());
        boolean serverOk = ScrcpyServerLocator.locate().isPresent();
        controlCenter.setToolStatus(adbOk, hdcOk, serverOk);
        UiLog.info(t("log.app.start",
                t(adbOk ? "log.app.adbOk" : "log.app.adbMissing"),
                t(serverOk ? "log.app.serverOk" : "log.app.serverMissing")));

        // 双平台设备发现：鸿蒙 2s 轮询 + Android 2s 轮询，合并下发
        harmonyMonitor = new DeviceMonitor(hdc, list -> onPlatformDevices(Platform.HARMONY, list));
        harmonyMonitor.start();
        try {
            androidAdb = new AdbClient(AdbLocator.locate());
            androidMonitor = new AdbDeviceMonitor(androidAdb,
                    list -> onPlatformDevices(Platform.ANDROID, list));
            androidMonitor.start();
        } catch (IllegalStateException e) {
            UiLog.warn(t("log.app.androidUnavailable", e.getMessage()));
        }

        // iOS（Route B：AirPlay 只读接收端）——常驻监听，iPhone 控制中心发起连接
        try {
            iosMonitor = new IosDeviceEnumerator(iosAirPlay,
                    list -> onPlatformDevices(Platform.IOS, list));
            iosMonitor.start();
            UiLog.info(t("log.app.airPlayStarted", IosAirPlayManager.DEFAULT_PORT));
        } catch (Exception e) {
            UiLog.warn(t("log.app.airPlayFailed", e.getMessage()));
        }

        Scene scene = new Scene(controlCenter.getRoot(), 1180, 780);
        scene.getStylesheets().add(getClass().getResource("/css/unified-theme.css").toExternalForm());
        stage.getIcons().add(new javafx.scene.image.Image(
                getClass().getResourceAsStream("/icon.png")));
        stage.setTitle(t("app.titleCc"));
        I18n.addListener(lang -> stage.setTitle(t("app.titleCc")));
        stage.setMinWidth(900);
        stage.setMinHeight(600);
        stage.setScene(scene);
        stage.setOnCloseRequest(e -> {
            stopMonitors();
            sessions.close();
        });
        stage.show();
        stage.centerOnScreen();
        // Windows 高 DPI 缩放（125%/150%）下逻辑屏高小于窗口高（1180×780 固定尺寸），
        // 居中把 y 算成负值、标题栏整条顶出屏幕外（真机反馈 2026-12-07）——钳回可视区
        MirrorWindow.clampIntoVisualBounds(stage);

        // UI 自查快照（写 target/，便于离屏比对）
        PauseTransition pt = new PauseTransition(Duration.seconds(2));
        pt.setOnFinished(e -> snapshotControlCenter());
        pt.play();

        UiLog.info(t("log.app.discoveryOn"));
    }

    private void snapshotControlCenter() {
        try {
            SnapshotParameters sp = new SnapshotParameters();
            sp.setTransform(javafx.scene.transform.Transform.scale(2, 2));
            var img = controlCenter.getRoot().snapshot(sp, null);
            int w = (int) img.getWidth();
            int h = (int) img.getHeight();
            var bi = new java.awt.image.BufferedImage(w, h,
                    java.awt.image.BufferedImage.TYPE_INT_ARGB);
            for (int y = 0; y < h; y++) {
                for (int x = 0; x < w; x++) {
                    bi.setRGB(x, y, img.getPixelReader().getArgb(x, y));
                }
            }
            javax.imageio.ImageIO.write(bi, "png",
                    Path.of("target", "control-center.png").toFile());
            log.info("control-center snapshot saved to target/control-center.png");
        } catch (Exception ex) {
            log.debug("snapshot failed: {}", ex.toString());
        }
    }

    private boolean toolAvailable(java.util.function.Supplier<Path> locator) {
        try {
            locator.get();
            return true;
        } catch (RuntimeException e) {
            return false;
        }
    }

    private void applyCliToConfig() {
        if (cliOptions.bitRate() != null) {
            config.setBitRateMbps(cliOptions.bitRate());
        }
        if (cliOptions.fps() != null) {
            config.setFps(cliOptions.fps());
        }
        if (cliOptions.serial() != null) {
            config.setLastSerial(cliOptions.serial());
        }
        noControl = cliOptions.noControl() || config.noControl();
    }

    /** 各平台设备列表合并下发（回调顺序即合并顺序：鸿蒙在前、Android 在后）。 */
    private void onPlatformDevices(Platform platform, List<DeviceInfo> devices) {
        javafx.application.Platform.runLater(() -> {
            List<DeviceInfo> merged = new ArrayList<>();
            for (DeviceInfo d : lastDevices) {
                if (d.platform() != platform) {
                    merged.add(d);
                }
            }
            merged.addAll(devices);
            // 设备下线联动关窗（2026-12-09 用户要求）：USB 拔掉/无线断开后枚举列表
            // 消失是权威信号——该设备的投屏会话与窗口主动关闭（closeSessionsOf 覆盖
            // 多开槽位 serial#N；closeSession 自带关窗），不留僵尸重连窗口。
            // 瞬态 offline（设备重启）同样触发：此刻流已死，关窗语义正确。
            List<DeviceInfo> previous = lastDevices;
            for (DeviceInfo d : previous) {
                if (merged.stream().noneMatch(m -> m.serial().equals(d.serial()))) {
                    closeSessionsOf(d.serial());
                }
            }
            lastDevices = merged;
            controlCenter.setDevices(merged);
            // 仅当 CLI 显式指定 --serial 时自动投屏；普通使用一律由用户双击设备发起
            String want = cliOptions.serial();
            if (!autoConnectDone && want != null && !want.isEmpty()) {
                merged.stream().filter(d -> d.serial().equals(want)).findFirst()
                        .ifPresent(d -> {
                            autoConnectDone = true;
                            onDeviceSelected(d);
                        });
            }
        });
    }

    private void stopMonitors() {
        if (iosMonitor != null) {
            iosMonitor.stop();
        }
        if (harmonyMonitor != null) {
            harmonyMonitor.stop();
        }
        if (androidMonitor != null) {
            androidMonitor.stop();
        }
        UiLog.info(t("log.app.discoveryOff"));
    }

    /**
     * 无线连接回调（控制中心后台线程调用）：按所选平台路由。
     * 成功返回 null 并记住地址；失败返回错误信息。
     */
    private String connectWireless(String addr, Platform platform) {
        String result;
        if (platform == Platform.ANDROID) {
            result = androidMonitor != null ? androidMonitor.connectWireless(addr)
                    : t("log.app.adbNotReady");
            if (result == null) {
                androidMonitor.refreshNow();
            }
        } else {
            var r = hdc.tconn(addr);
            result = r.ok() ? null : r.message();
            if (result == null) {
                harmonyMonitor.refreshNow();
            }
        }
        if (result == null) {
            config.setLastWirelessAddr(addr);
            config.save();
            if (platform == Platform.HARMONY) {
                // hdc tconn 语义=发起：手机息屏/无线调试配对未确认时通道不会就绪，
                // 而 hdc list targets 不列未就绪设备——「提示成功但设备不出现」的真相。
                // 文案不承诺成功，给就绪路径（真机实测 2026-12-08；就绪后设备自动出现，
                // 断开即消失——枚举/展示沿用 hdc 原生可见性，不做离线态特判）
                UiLog.info(t("log.app.wirelessInitiated", platform.displayName(), addr));
            } else {
                UiLog.info(t("log.app.wirelessOk", platform.displayName(), addr));
            }
        } else {
            UiLog.warn(t("log.app.wirelessFail", platform.displayName(), addr, result));
        }
        return result;
    }

    /** 无线断开回调：按所选平台路由。成功返回 null。 */
    private String disconnectWireless(String addr, Platform platform) {
        // 断开联动会话与窗口（2026-12-09 用户要求）：WiFi 设备「断开」/「断开无线连接」
        // 掐的是通道本身——若该设备有投屏会话，不断会话会成僵尸（看门狗对着已不可达
        // 的通道反复重连 + 残窗）。先关会话（MirrorWindow.closeSession 自带关窗与重入
        // 守卫，2026-12-08 修复）再断通道：反序会留看门狗抢重连的竞态窗口。
        closeSessionsOf(addr);
        String result;
        if (platform == Platform.ANDROID) {
            result = androidMonitor != null ? androidMonitor.disconnectWireless(addr)
                    : t("log.app.adbNotReady");
            if (result == null) {
                androidMonitor.refreshNow();
            }
        } else {
            var r = hdc.tdisconnect(addr);
            result = r.ok() ? null : r.message();
            if (result == null) {
                harmonyMonitor.refreshNow();
            }
        }
        UiLog.info(result == null
                ? t("log.app.wirelessDisc", platform.displayName(), addr)
                : t("log.app.wirelessDiscFail", platform.displayName(), addr));
        return result;
    }

    private void onDeviceSelected(DeviceInfo device) {
        log.info("opening mirror for {}", device.displayName());
        config.setLastSerial(device.serial());
        config.setMaxResolution(controlCenter.videoConfig().maxSize());
        config.setBitRateMbps(controlCenter.videoConfig().bitRateMbps());
        config.setFps(controlCenter.videoConfig().fps());
        config.save();

        Platform platform = device.platform();
        String serial = device.serial();
        DeviceAdapter adapter = registry.adapterFor(platform);

        // 同设备多开：Android 专属（用户开关 + 平台双重门控）。iOS daemon 任务独占、
        // 鸿蒙设备侧单例——第二会话握手必败，非 Android 平台一律聚焦现有窗口
        if (!config.multiOpen() || platform != Platform.ANDROID) {
            MirrorWindow existing = findWindow(serial);
            if (existing != null) {
                existing.requestFocus();
                return;
            }
        }
        String slot = nextSlot(serial, platform);
        String windowKey = serial + slot;

        MirrorWindow window = new MirrorWindow();
        mirrorWindows.put(windowKey, window);
        window.setOnClosed(() -> mirrorWindows.remove(windowKey));
        // 实测结论事件化 → 控制中心卡片（无画面判定/首帧确认，FX 线程回调）
        window.setOnNoVideoOutput(() -> controlCenter.markNoVideoDevice(serial));
        window.setOnVideoVerified(() -> controlCenter.markVideoOkDevice(serial));
        window.open(device, controlCenter.videoConfig(), !noControl, sessions, adapter, slot, config);
        UiLog.info(slot.isEmpty()
                ? t("log.app.mirrorStart", platform.displayName(), serial)
                : t("log.app.mirrorStartSlot", platform.displayName(), serial, slot));
        if (platform == Platform.IOS) {
            // iOS 平台限制：自动锁定设置不对外部工具开放（无 API，fork daemon 亦无
            // sleep 类 op）——息屏会暂停 screen_stream，只能引导用户手动设置
            UiLog.info(t("log.app.iosHint"));
        }
    }

    /** 同设备多开槽位（Android 专属；开关关闭或非 Android 平台时上层已聚焦返回，不会到这里开第二槽）。 */
    private String nextSlot(String serial, Platform platform) {
        int n = 1;
        while (mirrorWindows.containsKey(serial + (n == 1 ? "" : "#" + n))) {
            n++;
        }
        return n == 1 ? "" : "#" + n;
    }

    private MirrorWindow findWindow(String serial) {
        MirrorWindow w = mirrorWindows.get(serial);
        if (w != null) {
            return w;
        }
        int n = 2;
        while (mirrorWindows.containsKey(serial + "#" + n)) {
            w = mirrorWindows.get(serial + "#" + n);
            if (w != null) {
                return w;
            }
            n++;
        }
        return null;
    }

    /** 结束该设备的全部投屏会话（关闭对应窗口 → 触发会话清理）。 */
    /** 全部断开（批量面板）：停止所有活跃投屏会话（含同设备多开槽位）。 */
    private void stopAllSessions() {
        List<String> serials = sessions.active().stream()
                .map(s -> s.serial() != null ? s.serial() : "")
                .distinct()
                .toList();
        serials.forEach(this::closeSessionsOf);
        UiLog.info(t("log.app.stopAll", serials.size()));
    }

    /** USB 转无线引导（卡片 ⋯ 菜单）：取 Wi-Fi IP → tcpip 5555 → adb connect。 */
    private void usbToWireless(DeviceInfo d) {
        if (androidAdb == null) {
            UiLog.warn(t("log.app.u2wAdbNotReady", d.serial()));
            return;
        }
        String ip = androidAdb.wifiIp(d.serial());
        if (ip == null) {
            UiLog.warn(t("log.app.u2wNoIp", d.serial()));
            return;
        }
        var tcpip = androidAdb.tcpip(d.serial());
        if (!tcpip.ok()) {
            UiLog.warn(t("log.app.u2wTcpipFail", d.serial(), tcpip.message()));
            return;
        }
        String msg = androidMonitor != null
                ? androidMonitor.connectWireless(ip + ":5555") : t("log.app.adbMonitorNotReady");
        if (msg == null) {
            UiLog.info(t("log.app.u2wOk", d.serial(), ip));
        } else {
            UiLog.warn(t("log.app.u2wConnectFail", d.serial(), ip, msg));
        }
    }

    private void closeSessionsOf(String serial) {
        for (Map.Entry<String, MirrorWindow> e : new ArrayList<>(mirrorWindows.entrySet())) {
            String key = e.getKey();
            if (key.equals(serial) || key.startsWith(serial + "#")) {
                e.getValue().closeSession();
            }
        }
        UiLog.info(t("log.app.endSession", serial));
    }

    /** 聚焦该设备的投屏窗口。 */
    /** 推送文件到设备 /sdcard/Download/（控制中心 ⋯ 菜单 → 推送文件）。 */
    private void pushFileToDevice(DeviceInfo device) {
        javafx.stage.FileChooser fc = new javafx.stage.FileChooser();
        fc.setTitle(t("app.fcPush"));
        java.io.File file = fc.showOpenDialog(null);
        if (file == null) {
            return;
        }
        String sn = device.serial();
        UiLog.info(t("log.app.pushStart", sn, file.getName()));
        new Thread(() -> {
            String err = androidAdb.pushFile(sn, file.toPath(), "/sdcard/Download/");
            javafx.application.Platform.runLater(() -> {
                if (err == null) {
                    UiLog.info(t("log.app.pushDone", sn, file.getName()));
                } else {
                    UiLog.warn(t("log.app.pushFail", sn, err));
                }
            });
        }, "push-file").start();
    }

    /** 安装 APK 到设备（控制中心 ⋯ 菜单 → 安装 APK）。 */
    private void installApkOnDevice(DeviceInfo device) {
        javafx.stage.FileChooser fc = new javafx.stage.FileChooser();
        fc.setTitle(t("app.fcApk"));
        fc.getExtensionFilters().add(new javafx.stage.FileChooser.ExtensionFilter(
                t("app.fcApkFilter"), "*.apk"));
        java.io.File file = fc.showOpenDialog(null);
        if (file == null) {
            return;
        }
        String sn = device.serial();
        UiLog.info(t("log.app.apkStart", sn, file.getName()));
        new Thread(() -> {
            String err = androidAdb.installApk(sn, file.toPath());
            javafx.application.Platform.runLater(() -> {
                if (err == null) {
                    UiLog.info(t("log.app.apkOk", sn, file.getName()));
                } else {
                    UiLog.warn(t("log.app.apkFail", sn, err));
                }
            });
        }, "install-apk").start();
    }

    private void focusSessionsOf(String serial) {
        MirrorWindow w = findWindow(serial);
        if (w != null) {
            w.requestFocus();
        }
    }

    /**
     * macOS 26 (Tahoe) 判定：os.name 含 Mac 且内核版本 ≥25（Java os.version 在 mac
     * 上返回 Darwin 内核版本：macOS 26.x=Darwin 25.x，27.x=26/27）。纯函数便于单测。
     */
    static boolean isMacKernel25OrNewer(String osName, String osVersion) {
        if (osName == null || !osName.contains("Mac") || osVersion == null) {
            return false;
        }
        int dot = osVersion.indexOf('.');
        String major = dot > 0 ? osVersion.substring(0, dot) : osVersion;
        try {
            return Integer.parseInt(major.trim()) >= 25;
        } catch (NumberFormatException e) {
            return false;
        }
    }

    public static void main(String[] args) {
        // macOS 26.x Tahoe 中文乱码修复（2026-12-09 首诊 t2k → 客户 26.6.2 复现，
        // 2026-12-15 定案）：截图指纹=同一界面「半好半坏」且乱成 Latin 重音字母——
        // 缺字会是豆腐块，换字母是 **Metal 管线字形图集(glyph atlas)缓存错位**。
        // t2k 只换字体光栅化器、图集上传路径不变，因此治不了（但保留：对 Mojave
        // 系 CoreText 漂移 JDK-8226663 仍有效，无害）。定案处方：macOS 26+（内核
        // Darwin 25+）强制软件渲染管线 prism.order=sw，整体绕开 Metal 字形缓存；
        // lcdtext=false 顺带消除子像素缓存变体。所有设置必须在 JavaFX toolkit
        // 初始化前——放 main 首行覆盖 Launcher/jpackage/exec:java 全部入口，且必须
        // 在任何日志输出前（日志会初始化 AWT 文本栈）。
        System.setProperty("prism.text", "t2k");
        // macOS 26+/27 中文乱码的真正根因已在 v1.0.2 通过显式 "PingFang SC Semibold" 字重家族根治；
        // 此前保留的 prism.order=sw 会把全应用（含 1080p60 投屏）强制切到 CPU 软件渲染导致严重掉帧卡顿。
        // 默认恢复 GPU 硬件渲染（Windows D3D / Linux OpenGL / macOS ES2/Metal），
        // 仅在显式传 -Duniscrcpy.prism.sw=true 时回退软件管线。
        if (Boolean.getBoolean("uniscrcpy.prism.sw")
                && isMacKernel25OrNewer(System.getProperty("os.name", ""),
                System.getProperty("os.version", ""))) {
            System.setProperty("prism.order", "sw");
            System.setProperty("prism.lcdtext", "false");
            System.err.println("[uniscrcpy] prism.order=sw enabled via -Duniscrcpy.prism.sw=true");
        }
        try {
            cliOptions = CliOptions.parse(args);
        } catch (IllegalArgumentException e) {
            System.err.println(e.getMessage());
            System.err.println(CliOptions.usage());
            System.exit(2);
        }
        if (cliOptions.help()) {
            System.out.println(CliOptions.usage());
            System.exit(0);
        }
        if (cliOptions.version()) {
            System.out.println("uniscrcpy v" + VERSION);
            System.exit(0);
        }
        launch(args);
    }
}
