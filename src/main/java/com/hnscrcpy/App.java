package com.hnscrcpy;

import com.hnscrcpy.adapter.AdapterRegistry;
import com.hnscrcpy.adapter.DeviceEnumerator;
import com.hnscrcpy.adapter.Platform;
import com.hnscrcpy.adapter.android.AdbClient;
import com.hnscrcpy.adapter.android.AdbDeviceMonitor;
import com.hnscrcpy.adapter.android.AndroidDeviceAdapter;
import com.hnscrcpy.adapter.android.AdbLocator;
import com.hnscrcpy.adapter.harmony.DeviceMonitor;
import com.hnscrcpy.adapter.harmony.HarmonyDeviceAdapter;
import com.hnscrcpy.adapter.harmony.HdcClient;
import com.hnscrcpy.cli.CliOptions;
import com.hnscrcpy.device.DeviceInfo;
import com.hnscrcpy.core.session.SessionManager;
import com.hnscrcpy.adapter.VideoConfig;
import com.hnscrcpy.ui.MainView;
import com.hnscrcpy.ui.MirrorWindow;
import com.hnscrcpy.util.AppConfig;
import javafx.application.Application;
import javafx.scene.Scene;
import javafx.stage.Stage;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * hnscrcpy 入口。双击设备启动投屏会话；支持 CLI 自动连接（--serial）。
 *
 * @Author: taxiao
 * WeChat：他晓
 * CSDN:http://blog.csdn.net/yin13753884368/article
 * Github:https://github.com/taxiao213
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

    private DeviceMonitor harmonyMonitor;
    private AdbDeviceMonitor androidMonitor;
    private MainView mainView;
    private AppConfig config;
    private HdcClient hdc;
    private boolean noControl;
    private boolean autoConnectDone;
    /** 各平台设备列表（合并后下发 MainView）。 */
    private final Map<Platform, List<DeviceInfo>> platformDevices = new java.util.EnumMap<>(Platform.class);
    /** 会话注册表（平台:序列号 → 会话）；窗口级"同设备单会话"策略仍由 mirrorWindows 承担。 */
    private final SessionManager sessions = new SessionManager();
    /** 平台适配器注册表（open 路由）。 */
    private AdapterRegistry registry;
    /** serial → 已打开的投屏窗口；同设备只允许一个会话（设备侧 scrcpy 单例）。 */
    private final Map<String, MirrorWindow> mirrorWindows = new HashMap<>();

    @Override
    public void start(Stage stage) {
        // FX 线程未捕获异常默认只打印到 stderr（打包后不可见），落盘便于排查闪退
        Thread.currentThread().setUncaughtExceptionHandler((t, e) ->
                log.error("uncaught exception on FX application thread", e));
        config = AppConfig.load();
        applyCliToConfig();

        HdcClient hdc = new HdcClient();
        this.hdc = hdc;
        mainView = new MainView(this::onDeviceSelected, this::connectWireless, this::disconnectWireless);
        mainView.applyConfig(config.bitRateMbps(), config.fps());
        mainView.setWirelessAddr(config.lastWirelessAddr());

        // 双平台装配：鸿蒙（hdc/hosScrcpy）+ Android（adb/scrcpy-server）
        AdapterRegistry registry = new AdapterRegistry()
                .register(new HarmonyDeviceAdapter())
                .register(new AndroidDeviceAdapter());
        this.registry = registry;

        harmonyMonitor = new DeviceMonitor(hdc, list -> onPlatformDevices(Platform.HARMONY, list));
        harmonyMonitor.start();
        try {
            androidMonitor = new AdbDeviceMonitor(new AdbClient(AdbLocator.locate()),
                    list -> onPlatformDevices(Platform.ANDROID, list));
            androidMonitor.start();
        } catch (IllegalStateException e) {
            log.warn("Android 平台不可用（未找到 adb）：{}", e.getMessage());
        }

        stage.setTitle("hnscrcpy — 鸿蒙 NEXT 投屏");
        stage.getIcons().add(new javafx.scene.image.Image(
                getClass().getResourceAsStream("/icon.png")));
        stage.setScene(new Scene(mainView.getRoot(), 420, 400));
        stage.setOnCloseRequest(e -> stopMonitors());
        stage.show();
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

    /** 各平台设备列表合并下发（鸿蒙在前，Android 在后；仅变化时刷新）。 */
    private void onPlatformDevices(Platform platform, List<DeviceInfo> devices) {
        javafx.application.Platform.runLater(() -> {
            platformDevices.put(platform, devices);
            List<DeviceInfo> merged = new java.util.ArrayList<>(
                    platformDevices.getOrDefault(Platform.HARMONY, List.of()));
            merged.addAll(platformDevices.getOrDefault(Platform.ANDROID, List.of()));
            mainView.setDevices(merged);
            // 仅当 CLI 显式指定 --serial 时自动投屏；普通使用一律由用户双击设备发起，
            // 避免打开 app 就自动连上上次的设备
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
        if (harmonyMonitor != null) {
            harmonyMonitor.stop();
        }
        if (androidMonitor != null) {
            androidMonitor.stop();
        }
    }

    /**
     * 无线连接回调（MainView 后台线程调用）：执行 hdc tconn。
     * 成功返回 null 并记住地址；失败返回错误信息。
     */
    /**
     * 无线连接回调（MainView 后台线程调用）：双栈尝试——先鸿蒙 tconn，失败再 adb connect。
     * 任一成功即刷新列表并记住地址；都失败返回拼接错误信息。
     */
    private String connectWireless(String addr) {
        HdcClient.TconnResult h = hdc.tconn(addr);
        if (h.ok()) {
            config.setLastWirelessAddr(addr);
            config.save();
            harmonyMonitor.refreshNow();
            return null;
        }
        if (androidMonitor != null) {
            String err = androidMonitor.connectWireless(addr);
            if (err == null) {
                config.setLastWirelessAddr(addr);
                config.save();
                androidMonitor.refreshNow();
                return null;
            }
            return "鸿蒙: " + h.message() + "；Android: " + err;
        }
        return h.message();
    }

    /** 无线断开回调（MainView 后台线程调用）：双栈尝试。成功返回 null 并立即刷新列表。 */
    private String disconnectWireless(String addr) {
        HdcClient.TconnResult h = hdc.tdisconnect(addr);
        if (h.ok()) {
            harmonyMonitor.refreshNow();
            return null;
        }
        if (androidMonitor != null) {
            String err = androidMonitor.disconnectWireless(addr);
            if (err == null) {
                androidMonitor.refreshNow();
                return null;
            }
            return "鸿蒙: " + h.message() + "；Android: " + err;
        }
        return h.message();
    }

    private void onDeviceSelected(DeviceInfo device) {
        log.info("opening mirror for {}", device.displayName());
        config.setLastSerial(device.serial());
        config.setBitRateMbps(mainView.videoConfig().bitRateMbps());
        config.setFps(mainView.videoConfig().fps());
        config.save();
        // 设备侧 scrcpy 是单例：同设备第二个会话会把第一个踢断流，两边陷入重连互踢。
        // 已有同设备投屏窗口时只聚焦，不再开会话
        MirrorWindow existing = mirrorWindows.get(device.serial());
        if (existing != null) {
            existing.requestFocus();
            return;
        }
        MirrorWindow window = new MirrorWindow();
        mirrorWindows.put(device.serial(), window);
        window.setOnClosed(() -> mirrorWindows.remove(device.serial()));
        window.open(device, mainView.videoConfig(), !noControl, sessions,
                registry.adapterFor(device.platform()));
    }

    public static void main(String[] args) {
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
            System.out.println("hnscrcpy v" + VERSION);
            System.exit(0);
        }
        launch(args);
    }
}
