package com.uniscrcpy.ui;

import com.uniscrcpy.adapter.DeviceAdapter;
import com.uniscrcpy.core.control.InputForwarder;
import com.uniscrcpy.device.DeviceInfo;
import com.uniscrcpy.util.AppConfig;
import com.uniscrcpy.util.I18n;
import com.uniscrcpy.core.session.MirrorSession;
import com.uniscrcpy.core.session.SessionManager;
import com.uniscrcpy.adapter.VideoConfig;
import javafx.animation.FadeTransition;
import javafx.animation.PauseTransition;
import javafx.beans.property.DoubleProperty;
import javafx.beans.property.SimpleDoubleProperty;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.Scene;
import javafx.scene.control.Alert;
import javafx.scene.control.Label;
import javafx.scene.image.ImageView;
import javafx.scene.input.KeyEvent;
import javafx.scene.input.MouseEvent;
import javafx.scene.layout.Background;
import javafx.scene.layout.BackgroundFill;
import javafx.scene.layout.CornerRadii;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.StackPane;
import javafx.scene.layout.VBox;
import javafx.scene.paint.Color;
import javafx.stage.Stage;
import javafx.stage.StageStyle;
import javafx.util.Duration;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import static com.uniscrcpy.util.I18n.t;

/**
 * 投屏窗口：深色背景 + 圆角阴影画面（居中）+ 右侧悬浮竖排工具条 + 底部细状态栏。
 * 样式对标 DevEco Testing 远控面板；快捷键见 README（⌘ 在 Windows/Linux 为 Ctrl）。
 *
 * @Author: taxiao
 * WeChat：他晓
 * CSDN:http://blog.csdn.net/yin13753884368/article
 * Github:https://github.com/taxiao213
 */

public final class MirrorWindow {

    private static final Logger log = LoggerFactory.getLogger(MirrorWindow.class);

    private static final Color BG = Color.web("#1b1b1f");
    private static final Color STATUS_BG = Color.web("#FFFFFF");
    private static final Color STATUS_FG = Color.web("#515154");
    /** 画面紧贴窗口四周无留白；伴生控制栏按约 78%（62.5%×1.25）尺寸配套间隙与阴影留白。 */
    private static final double OUTER_PAD = 0;
    static final double PILL_GAP = 7;
    static final double TOOLBAR_SHADOW_PAD = 16;

    private final Stage stage = new Stage();
    private Stage toolbarStage;
    private StackPane toolbarRoot;
    private Scene toolbarScene;
    private boolean toolbarListenersAttached;
    private final Label statusBar = new Label(t("mw.init"));
    /** 最近一次「键控」状态栏消息（切语言立即重译；会话原始消息无键，保持原样）。 */
    private String lastStatusKey;
    private Object[] lastStatusArgs = new Object[0];
    private java.util.function.Consumer<I18n.Lang> langListener;
    private volatile MirrorSession session;
    private volatile boolean windowClosed;
    private DeviceInfo device;
    private boolean alwaysOnTop;
    private Runnable onClosed;
    /** 会话注册表（App 注入；M2 多平台/多开锚点）。可空便于离屏测试。 */
    private SessionManager sessions;
    /** 平台适配器（App 按 device.platform 路由注入）。 */
    private DeviceAdapter adapter;
    /** 零画面判定/首帧确认回调（App 注册 → 控制中心卡片实时更新）。 */
    private volatile Runnable noVideoSink;
    private volatile Runnable videoOkSink;
    /** 会话槽位（""=首会话；Android 多开 "#2"/"#3"…）。 */
    private String slot = "";
    private AppConfig appConfig;
    private java.util.function.Consumer<String> toolbarPosListener;
    private StackPane screenHolder;
    private StackPane toolbarHolder;
    private StackPane stageArea;
    private final DoubleProperty padLR = new SimpleDoubleProperty(OUTER_PAD * 2);
    private final DoubleProperty padTB = new SimpleDoubleProperty(OUTER_PAD * 2);
    private PauseTransition autoHideTimer;
    private FadeTransition toolbarFade;
    private boolean maximizedChromeHidden;
    private boolean resizingByRatio;
    private boolean ratioResizeQueued;
    private double lastLockedW;
    private double lastLockedH;
    private String currentDockPos = AppConfig.POS_RIGHT;
    // 旋转窗口尺寸锚点：以打开时的窗口为竖屏基准，旋转时做绝对交换（非增量），
    // 杜绝「增量 delta + 最小尺寸钳制」造成的宽度单调漂移（真机 bug：连点旋转越拉越宽）
    private double rotateAnchorW;
    private double rotateAnchorH;
    private boolean windowLandscape;

    public void open(DeviceInfo device, VideoConfig config, boolean controlEnabled,
                     SessionManager sessions, DeviceAdapter adapter) {
        open(device, config, controlEnabled, sessions, adapter, "");
    }

    public void open(DeviceInfo device, VideoConfig config, boolean controlEnabled,
                     SessionManager sessions, DeviceAdapter adapter, String sessionSlot) {
        open(device, config, controlEnabled, sessions, adapter, sessionSlot, null);
    }

    public void open(DeviceInfo device, VideoConfig config, boolean controlEnabled,
                     SessionManager sessions, DeviceAdapter adapter, String sessionSlot,
                     AppConfig appConfig) {
        this.device = device;
        this.sessions = sessions;
        this.adapter = adapter;
        this.slot = sessionSlot == null ? "" : sessionSlot;
        this.appConfig = appConfig;
        // 渲染器预建：窗口立即上屏（状态栏显示连接进度），会话在后台异步建立。
        // 会话构造含 hdc 调用、startCaptureScreen 设备握手最长 5s+，放 FX 线程会
        // 把主窗口一起冻结（v1.0.3 修复「双击后 10 秒黑屏」的观感问题）
        com.uniscrcpy.core.render.FrameRenderer renderer = new com.uniscrcpy.core.render.FrameRenderer();
        // AirPlay 会话绿屏缓解（2026-12-25）：iOS 16 编码器连接后的首 GOP 是渐进
        // 刷新（GDR）——解码输出大面积暗绿（未参考区域）+ 内容交错 = 绿屏/花屏。
        // GDR 暗绿残帧不渲染，首个完整画面出现即恢复（详见 FrameRenderer 注释）
        if (device.serial().startsWith("/")) {
            renderer.enableGreenGate();
        }
        ImageView view = renderer.getView();
        view.setPreserveRatio(true);

        StackPane screenHolder = this.screenHolder = new StackPane(view);
        // 画面紧贴窗口四周，不留间距（最大化与普通模式均为 0）
        screenHolder.setPadding(Insets.EMPTY);
        // 关键：钉死 min/pref，切断「ImageView 当前大小 → 父级 pref → 更多空间分配」
        // 正反馈，否则窗口逐帧无限放大（实测每脉冲 +512px）
        screenHolder.setMinSize(0, 0);
        screenHolder.setPrefSize(0, 0);
        // fit 必须扣除 padding：绑全宽时画面适配盒比可视区大，溢出部分被容器裁切
        view.fitWidthProperty().bind(screenHolder.widthProperty().subtract(padLR));
        view.fitHeightProperty().bind(screenHolder.heightProperty().subtract(padTB));
        // 一次性诊断（画面显示审计 2026-12-01）：首帧后打印 fit 盒与实际显示尺寸，
        // 判定 preserveRatio contain 是否生效（显示宽应=min(fitW, fitH×帧比)）
        view.boundsInParentProperty().addListener((obs, o, b) -> {
            if (b.getWidth() > 10 && !windowClosed) {
                String img = view.getImage() == null ? "none"
                        : view.getImage().getWidth() + "x" + view.getImage().getHeight();
                log.info("picture audit: fitBox={}x{} bounds={}x{} image={} preserveRatio={}",
                        Math.round(view.getFitWidth()), Math.round(view.getFitHeight()),
                        Math.round(b.getWidth()), Math.round(b.getHeight()),
                        img, view.isPreserveRatio());
            }
        });

        // 工具条按设备能力矩阵裁剪（会话异步建立前就要定 UI：不可用的功能不出现）
        this.currentDockPos = appConfig != null ? appConfig.toolbarPosition() : AppConfig.POS_RIGHT;
        this.toolbar = new SideToolbar(buildActions(), capsFor(device), device.platform(), appConfig);
        this.toolbar.setDockPosition(this.currentDockPos);
        this.toolbar.setOnCustomize(() -> ToolbarShortcutDialog.show(stage, device.platform(), appConfig));
        SideToolbar toolbar = this.toolbar;
        StackPane toolbarHolder = this.toolbarHolder = new StackPane(toolbar);
        toolbarHolder.setAlignment(Pos.CENTER);
        toolbarHolder.setMinSize(0, 0);
        toolbarHolder.setPickOnBounds(false);

        StackPane stageArea = this.stageArea = new StackPane(screenHolder);
        stageArea.setBackground(new Background(new BackgroundFill(BG, CornerRadii.EMPTY, Insets.EMPTY)));
        this.content = stageArea;

        statusBar.setTextFill(STATUS_FG);
        statusBar.setPadding(new Insets(6, 12, 8, 12));
        // 中文渲染行高偏高：显式固定高度防缩放后文字下缘被裁（用户实测截图 2026-12-01）
        statusBar.setMinHeight(32);
        statusBar.setPrefHeight(32);
        // VBox 根：画面区 Vgrow ALWAYS 伸缩，状态栏固定 pref 高度永不裁切
        // （BorderPane 结构下窗口高度紧张时状态栏会被内容挤压裁切，白底后显眼）
        VBox root = new VBox(stageArea, statusBar);
        VBox.setVgrow(stageArea, Priority.ALWAYS);
        // 状态栏拉满整行（VBox 子节点默认拉宽；右缘对齐由 HBox 行为兜底）
        root.setBackground(new Background(new BackgroundFill(BG, CornerRadii.EMPTY, Insets.EMPTY)));
        statusBar.setMaxWidth(Double.MAX_VALUE);
        statusBar.setMaxHeight(Double.MAX_VALUE);
        statusBar.setAlignment(javafx.geometry.Pos.CENTER_LEFT);
        statusBar.setBackground(new Background(new BackgroundFill(STATUS_BG, CornerRadii.EMPTY, Insets.EMPTY)));

        Scene scene = new Scene(root, 460, 920);
        installAutoHideControls(scene);
        if (appConfig != null) {
            toolbarPosListener = newPos -> javafx.application.Platform.runLater(() -> {
                if (windowClosed) {
                    return;
                }
                this.currentDockPos = AppConfig.normalizeToolbarPosition(newPos);
                this.toolbar.setDockPosition(this.currentDockPos);
                applyChromeLayout();
            });
            appConfig.addToolbarPositionListener(toolbarPosListener);
        }
        String unifiedCss = getClass().getResource("/css/unified-theme.css").toExternalForm();
        String toolbarCss = toolbarStylesheetUrl();
        scene.getStylesheets().addAll(unifiedCss, toolbarCss);
        initCompanionToolbarStage(unifiedCss, toolbarCss, toolbar);
        stage.getIcons().add(new javafx.scene.image.Image(
                getClass().getResourceAsStream("/icon.png")));
        stage.setTitle("uniscrcpy — " + device.displayName()
                + " [" + linkType(device) + "]");
        stage.setMinWidth(220);
        stage.setMinHeight(320);
        stage.setScene(scene);
        // onCloseRequest 仅拦截标题栏 ✕；工具条关闭走 stage.close() 不触发它。
        // 清理统一挂 setOnHidden（所有关闭路径必经），否则留下僵尸会话无限重连，
        // 与活跃会话互踢设备侧 scrcpy 单例（2026-09-27 卡顿风暴根因）
        stage.setOnCloseRequest(e -> closeSession());
        stage.setOnHidden(e -> closeSession());
        registerAccelerators(scene, toolbar);
        registerAccelerators(toolbarScene, toolbar);
        // 语言跟随控制中心：只刷状态栏/工具条文字层，不触碰视频管线（零花屏风险）
        langListener = lang -> {
            if (windowClosed) {
                return;
            }
            if (lastStatusKey != null) {
                statusBar.setText(t(lastStatusKey, lastStatusArgs));
            } else if (session != null) {
                String s = session.translatedStatus();
                if (s != null) {
                    statusBar.setText(s);
                }
            }
        };
        I18n.addListener(langListener);
        status("mw.init");
        stage.show();
        // Windows 高 DPI 缩放（125%/150%）：JavaFX 逻辑屏高变小（1080p@150% 仅 720），
        // 初始 920 逻辑高的窗口被系统默认定位顶出屏幕外、标题栏不可见（真机反馈
        // 2026-12-07）——show 后立即钳回所在屏幕可视区
        clampIntoVisualBounds(stage);
        applyChromeLayout();
        rotateAnchorW = stage.getWidth();
        rotateAnchorH = stage.getHeight();
        windowLandscape = false;
        iosFirstFitDone = false;

        Thread starter = new Thread(
                () -> startSession(device, config, controlEnabled, renderer, view, scene),
                "mirror-start-" + device.serial());
        starter.setDaemon(true);
        starter.start();
    }

    /** 状态栏键控消息统一入口（FX 线程调用）：记录 key+args，切语言立即重译。 */
    private void status(String key, Object... args) {
        lastStatusKey = key;
        lastStatusArgs = args;
        statusBar.setText(t(key, args));
    }

    /** 后台线程：构造会话（hdc/桥初始化）→ 启动流 → 回 FX 线程挂载输入转发。 */
    private void startSession(DeviceInfo device, VideoConfig config, boolean controlEnabled,
                              com.uniscrcpy.core.render.FrameRenderer renderer, ImageView view, Scene scene) {
        // iOS 多设备（2026-12-07，实例架构）：IosConnection 按 UDID 路由到独立 daemon
        // 实例（IpcInstances.endpointFor/forDevice），会话互不干扰，无需在窗口层
        // select/关会话——钉住与释放由 IpcInstances 的 claim 管理内部处理
        MirrorSession s;
        try {
            s = new MirrorSession(adapter.open(device.serial(), config),
                    msg -> javafx.application.Platform.runLater(() -> {
                        lastStatusKey = null; // 会话原始消息（core 层）无键可重译
                        statusBar.setText(msg);
                    }),
                    renderer);
        } catch (RuntimeException e) {
            log.error("session init failed", e);
            javafx.application.Platform.runLater(() -> status("mw.startFail", e.getMessage()));
            return;
        }
        if (windowClosed) {
            s.close();
            return;
        }
        session = s;
        // 实测结论事件化上报（无画面/首帧确认），控制中心据此维护卡片标签
        s.onNoVideoOutput(() -> {
            Runnable r = noVideoSink;
            if (r != null) {
                javafx.application.Platform.runLater(r);
            }
        });
        s.onVideoVerified(() -> {
            Runnable r = videoOkSink;
            if (r != null) {
                javafx.application.Platform.runLater(r);
            }
        });
        // 几何驱动（帧比例变化去重回调）：videoRatio 更新 + 首次窗口贴合 + 旋转/转向
        // 时窗口跟随（几何方向与窗口方向不一致才交换——设备方向锁定未转时几何不变，
        // 窗口/映射都不动，点击不受影响）；折叠屏同向比例突变（展开/收起）超阈值重贴合
        s.onVideoGeometry(g -> {
            videoRatio = (double) g[0] / g[1];
            if (windowClosed) {
                return;
            }
            // Android 渲染视口（2026-12-15 OPPO PKB110 黑边定案）：编码器把帧尺寸
            // 对齐到 8 的倍数（1080x2374 → 488x1080），比例差 0.7% → 设备端居中适配
            // 把 ~7px 黑条编进帧内（桌面取证：帧顶 3 行 #000002、帧底 4 行 #010100，
            // 与投屏窗所见黑边一致；server 无 video_size 参数可精确指定，官方 dex
            // 核实）。视口只渲染内容矩形 → 画面纯净；贴合改用内容比例（=屏幕比例），
            // 渲染尺寸与视频内容全链路一致。
            int[] scr = s.deviceScreenSize();
            if (s.platform() == com.uniscrcpy.adapter.Platform.ANDROID
                    && scr != null && scr[0] > 0 && scr[1] > 0) {
                double sw = scr[0];
                double sh = scr[1];
                if ((g[0] > g[1]) != (scr[0] > scr[1])) {
                    double t = sw;
                    sw = sh;
                    sh = t;
                }
                double cs = Math.min(g[0] / sw, g[1] / sh);
                double cw = Math.max(sw * cs, 1);
                double ch = Math.max(sh * cs, 1);
                // 通用性保险（兼容任意设备）：黑条只可能是编码对齐产物（≤1% 量级）；
                // 若裁切超 3%，说明屏幕尺寸假设不可靠（如 wm size 探测失败回退假值、
                // 副屏异尺寸）→ 放弃视口整帧渲染（=旧行为），绝不错切真实内容。
                boolean trustworthy = cw >= g[0] * 0.97 && ch >= g[1] * 0.97;
                javafx.geometry.Rectangle2D vp = new javafx.geometry.Rectangle2D(
                        (g[0] - cw) / 2, (g[1] - ch) / 2, cw, ch);
                double contentRatio = cw / ch;
                javafx.application.Platform.runLater(() -> {
                    if (windowClosed) {
                        return;
                    }
                    view.setViewport(trustworthy ? vp : null);
                });
                if (trustworthy) {
                    videoRatio = contentRatio;
                }
            }
            boolean frameLandscape = g[0] > g[1];
            boolean needFit = needsWindowFit(windowFitApplied, windowLandscape,
                    frameLandscape, lastFitRatio, videoRatio);
            if (needFit) {
                windowLandscape = frameLandscape;
                windowFitApplied = true;
                lastFitRatio = videoRatio;
                javafx.application.Platform.runLater(this::fitWindowToRatio);
            }
        });
        try {
            s.start();
        } catch (RuntimeException e) {
            log.error("session start failed", e);
            session = null;
            javafx.application.Platform.runLater(() -> status("mw.startFail", e.getMessage()));
            return;
        }
        if (windowClosed) {
            // 启动期间窗口已关：立刻回收会话，防僵尸互踢
            s.close();
            return;
        }
        if (sessions != null) {
            sessions.register(s, slot);
        }
        javafx.application.Platform.runLater(() -> attachControl(s, view, scene, controlEnabled));
    }

    /** FX 线程：会话就绪后挂载触摸/键盘/IME 输入转发。 */
    private void attachControl(MirrorSession s, ImageView view, Scene scene, boolean controlEnabled) {
        if (windowClosed || session != s) {
            return;
        }
        if (controlEnabled) {
            // 挂在 ImageView 上：事件坐标即画面坐标，映射无 padding/居中偏移
            InputForwarder forwarder = new InputForwarder(s.controller(), s.mapper(),
                    () -> view.getLayoutBounds().getWidth(),
                    () -> view.getLayoutBounds().getHeight(),
                    s.controlExecutor(),
                    s::videoGeometry);   // 点击前方向自愈（旋转后渲染停顿期 mapper 停旧值）
            // Android 帧空间注入：基准自愈同步开启（折叠屏展开/收起后 mapper 基准跟随帧尺寸）
            forwarder.setGeometryIsBasis(s.mapperFollowsFrame());
            forwarder.attach(view);
            // 触摸点即输入焦点锚点：键盘打字 / ⌘V 粘贴注入到该位置
            forwarder.setTouchListener(s.textInjector()::setAnchor);
            forwarder.setActivityHook(s::noteInputActivity);
            // 键盘输入：可打印字符攒批注入，控制键走 uinput
            com.uniscrcpy.core.control.KeyInputForwarder keyForwarder =
                    new com.uniscrcpy.core.control.KeyInputForwarder(s.controller(),
                            s.textInjector(), s.controlExecutor());
            keyForwarder.setActivityHook(s::noteInputActivity);
            keyForwarder.attach(scene);
            // 设备复制 → 宿主剪贴板（scrcpy TYPE_CLIPBOARD 设备消息推送）
            s.onDeviceClipboard(this::onDeviceClipboard);
            // IME（中文输入法）需要焦点节点实现 InputMethodRequests 才会向场景提交事件
            view.setFocusTraversable(true);
            view.setInputMethodRequests(new javafx.scene.input.InputMethodRequests() {
                public javafx.geometry.Point2D getTextLocation(int offset) {
                    return new javafx.geometry.Point2D(0, 0);
                }
                public int getLocationOffset(int x, int y) {
                    return 0;
                }
                public void cancelLatestCommittedText() {
                }
                public String getSelectedText() {
                    return null;
                }
            });
            // IME 需要焦点：必须用事件过滤器，不能用 setOnMousePressed（会覆盖 InputForwarder 的按下处理器，
            // 导致触摸注入与输入锚点全部失效——v1.0.2 回归）
            view.addEventFilter(javafx.scene.input.MouseEvent.MOUSE_PRESSED, e -> view.requestFocus());
            // 诊断：scene 级过滤器观察事件实际到达的目标节点
            scene.addEventFilter(javafx.scene.input.MouseEvent.MOUSE_PRESSED, e ->
                    log.debug("scene press target={} at ({},{})",
                            e.getTarget().getClass().getSimpleName(), e.getSceneX(), e.getSceneY()));
            log.debug("InputForwarder attached to view");
        } else {
            log.warn("mirror window opened WITHOUT control (InputForwarder not attached)");
        }
    }

    private volatile boolean screenOff;
    private SideToolbar toolbar;

    private SideToolbar.Actions buildActions() {
        return new SideToolbar.Actions(
                stage::close,
                this::onScreenshot,
                this::onRotate,
                this::onToggleScreenOff,
                this::onPower,
                () -> run(() -> session.controller().keyVolumeUp()),
                () -> run(() -> session.controller().keyVolumeDown()),
                this::onBack,
                () -> run(() -> session.controller().keyHome()),
                this::onRecent,
                this::onPaste,
                this::onTextInput,
                this::onToggleTop,
                this::onAbout,
                this::isAlwaysOnTop,
                () -> screenOff);
    }

    /** iOS：lock 键锁屏后 HID 无法再唤醒（平台限制），状态栏明示。 */
    private void onPower() {
        run(() -> session.controller().keyPower());
        if (device.platform() == com.uniscrcpy.adapter.Platform.IOS) {
            status("mw.iosLock");
            com.uniscrcpy.ui.UiLog.info(t("log.mw.iosLockSent", device.serial()));
        }
    }

    /** iOS：左缘返回手势被 iOS 27 HID 系统过滤（实验定论），状态栏明示替代操作。 */
    private void onBack() {
        run(() -> session.controller().keyBack());
        if (device.platform() == com.uniscrcpy.adapter.Platform.IOS) {
            status("mw.swipeBack");
        }
    }

    /** iOS 最近任务：用户定稿点击提示「功能开发中」（HID 底缘手势区过滤，通道开发中）。 */
    private void onRecent() {
        if (device.platform() == com.uniscrcpy.adapter.Platform.IOS) {
            status("mw.recentsWip");
            com.uniscrcpy.ui.UiLog.info(t("log.mw.recentsClick", device.serial()));
            return;
        }
        run(() -> session.controller().keyRecentTasks());
    }

    /** 熄屏投屏 toggle：面板灭、虚拟显示继续出帧，触摸/按键远控照常。 */
    private void onToggleScreenOff() {
        MirrorSession s = session;
        if (s == null) {
            status("mw.connecting");
            return;
        }
        boolean target = !screenOff;
        run(() -> s.controller().setDisplayPower(target));
        screenOff = target;
        status(target ? "mw.screenOffOn" : "mw.screenOn");
        com.uniscrcpy.ui.UiLog.info(t(target ? "log.mw.screenOffOn" : "log.mw.screenOffOff",
                device.serial()));
        toolbar.refreshToggles();
    }

    private boolean isAlwaysOnTop() {
        return alwaysOnTop;
    }

    private static String linkType(DeviceInfo d) {
        return d.serial().matches("\\d+\\.\\d+\\.\\d+\\.\\d+:\\d+") ? "WLAN" : "USB";
    }

    /** 会话建立前按设备平台/SDK 取能力矩阵（与 ControlCenterView.capsFor 同语义）。 */
    private static com.uniscrcpy.adapter.DeviceCaps capsFor(DeviceInfo d) {
        return switch (d.platform()) {
            case ANDROID -> com.uniscrcpy.adapter.DeviceCaps.android(d.sdkInt());
            // iOS 侧边栏固定全功能按钮集（用户定稿 2026-12-01：不随探测动态变化）——
            // 主页/后退/锁屏/音量±/截图/粘贴固定渲染；此前硬编码 iosViewOnly() 导致
            // 侧边栏永远只有截图按钮
            case IOS -> com.uniscrcpy.adapter.DeviceCaps.iosNativeControl();
            default -> com.uniscrcpy.adapter.DeviceCaps.harmony();
        };
    }

    private void registerAccelerators(Scene scene, SideToolbar toolbar) {
        for (var entry : toolbar.menuEntries()) {
            if (entry.shortcut() != null) {
                scene.getAccelerators().put(entry.shortcut(), entry.action());
            }
        }
    }

    private void run(Runnable action) {
        if (session != null) {
            session.controlExecutor().execute(action);
        }
    }

    /** 旋转请求时间戳：用于检测「设备方向锁定，旋转未生效」（3s 内几何无变化则提示）。 */
    private volatile long rotateRequestAt;
    /** 旋转期望方向（请求后等待帧几何确认；确认前窗口/映射都不动）。 */
    private volatile boolean rotateExpectLandscape;
    /** 画面宽高比（w/h，帧几何驱动）：窗口贴合与旋转跟随用。 */
    private volatile double videoRatio = -1;
    /** 首帧后窗口贴合画面比例只做一次（用户自由拖拽不被抢窗口）。 */
    private volatile boolean windowFitApplied;
    /** iOS 首次「设备尺寸 1:1 直通」是否已执行（每窗一次；布局落定后的二次校正不算）。 */
    private volatile boolean iosFirstFitDone;
    /** 最近一次贴合时的画面比例；比例突变（折叠屏展开/收起）超阈值再次贴合。 */
    private volatile double lastFitRatio = -1;
    /**
     * 比例突变重贴合阈值：折叠屏展开/收起是同方向的巨变（如 0.45 → 0.89），
     * 只靠「方向翻转」判据无法覆盖；超过 0.12 视为显示几何切换触发重贴合。
     * 用户手动拖拽引起的比例漂移远小于该值，不会被抢窗口。
     */
    static final double RATIO_REFIT_DELTA = 0.12;
    /** 中央内容区（画面+工具条），窗口贴合的 chrome 换算基准。 */
    private Region content;

    private boolean isMaximizedView() {
        return stage.isMaximized() || stage.isFullScreen();
    }

    /** 创建独立透明伴生控制栏窗口：紧贴主投屏窗口外侧，尺寸固定不随画面拉伸而变化。 */
    private void initCompanionToolbarStage(String unifiedCss, String toolbarCss, SideToolbar toolbar) {
        toolbarRoot = new StackPane();
        toolbarRoot.setAlignment(Pos.CENTER);
        toolbarRoot.setPadding(new Insets(TOOLBAR_SHADOW_PAD));
        toolbarRoot.setStyle("-fx-background-color: transparent;");
        toolbarRoot.setPickOnBounds(false);

        toolbarScene = new Scene(toolbarRoot);
        toolbarScene.setFill(Color.TRANSPARENT);
        toolbarScene.getStylesheets().addAll(unifiedCss, toolbarCss);

        toolbarStage = new Stage(StageStyle.TRANSPARENT);
        toolbarStage.initOwner(stage);
        toolbarStage.setResizable(false);
        toolbarStage.setAlwaysOnTop(alwaysOnTop);
        toolbarStage.setScene(toolbarScene);
        toolbarStage.setOnCloseRequest(e -> {
            e.consume();
            closeSession();
        });

        // 快捷按钮增删/重排时自动重新适配伴生窗口尺寸与锚点位置
        toolbar.getChildren().addListener((javafx.collections.ListChangeListener<javafx.scene.Node>) c -> {
            if (!windowClosed && !isMaximizedView()) {
                javafx.application.Platform.runLater(() -> {
                    if (!windowClosed && !isMaximizedView()) {
                        updateToolbarStageSize();
                        positionToolbarStage();
                    }
                });
            }
        });

        if (!toolbarListenersAttached) {
            toolbarListenersAttached = true;
            stage.xProperty().addListener((o, ov, nv) -> positionToolbarStage());
            stage.yProperty().addListener((o, ov, nv) -> positionToolbarStage());
            stage.widthProperty().addListener((o, ov, nv) -> {
                positionToolbarStage();
                onStageResized();
            });
            stage.heightProperty().addListener((o, ov, nv) -> {
                positionToolbarStage();
                onStageResized();
            });
            stage.iconifiedProperty().addListener((o, ov, nv) -> applyChromeLayout());
        }
    }

    /**
     * 等比缩放目标窗口尺寸（纯函数便于单测）：严格保持视频比例 r，并同时满足最小与屏幕可视区限制，
     * 避免拉伸或触发最小/最大尺寸钳制时出现黑边。
     */
    static double[] aspectLockedStageSize(double reqW, double reqH, double r,
                                          double chromeW, double chromeH,
                                          double minW, double minH,
                                          double maxW, double maxH,
                                          boolean driveWidth) {
        double safeR = Math.max(r, 0.05);
        double minCW = Math.max(1, minW - chromeW);
        double minCH = Math.max(1, minH - chromeH);
        double maxCW = Math.max(minCW, maxW - chromeW);
        double maxCH = Math.max(minCH, maxH - chromeH);
        double loW = Math.max(minCW, minCH * safeR);
        double hiW = Math.min(maxCW, maxCH * safeR);
        if (loW > hiW) {
            double fitW = Math.max(1, Math.min(maxCW, maxCH * safeR));
            loW = fitW;
            hiW = fitW;
        }
        double cw = driveWidth ? (reqW - chromeW) : (reqH - chromeH) * safeR;
        cw = Math.min(Math.max(cw, loW), hiW);
        double ch = cw / safeR;
        return new double[]{Math.round(cw + chromeW), Math.round(ch + chromeH)};
    }

    private void setStageSizeLocked(double w, double h) {
        resizingByRatio = true;
        try {
            stage.setWidth(w);
            stage.setHeight(h);
            lastLockedW = w;
            lastLockedH = h;
        } finally {
            resizingByRatio = false;
        }
    }

    private void onStageResized() {
        if (resizingByRatio || windowClosed || isMaximizedView() || videoRatio <= 0 || content == null) {
            return;
        }
        if (ratioResizeQueued) {
            return;
        }
        ratioResizeQueued = true;
        javafx.application.Platform.runLater(() -> {
            ratioResizeQueued = false;
            if (resizingByRatio || windowClosed || isMaximizedView() || videoRatio <= 0 || content == null) {
                return;
            }
            double curW = stage.getWidth();
            double curH = stage.getHeight();
            double chromeW = curW - content.getWidth();
            double chromeH = curH - content.getHeight();
            if (chromeW < 0 || chromeH < 0 || content.getWidth() <= 0 || content.getHeight() <= 0) {
                return;
            }
            double dw = lastLockedW > 0 ? Math.abs(curW - lastLockedW) / lastLockedW : 0;
            double dh = lastLockedH > 0 ? Math.abs(curH - lastLockedH) / lastLockedH : 0;
            boolean driveWidth = dw >= dh;
            var screens = javafx.stage.Screen.getScreensForRectangle(stage.getX(), stage.getY(), curW, curH);
            var vis = (screens.isEmpty() ? javafx.stage.Screen.getPrimary()
                    : screens.get(0)).getVisualBounds();
            double[] target = aspectLockedStageSize(curW, curH, videoRatio,
                    chromeW, chromeH,
                    stage.getMinWidth(), stage.getMinHeight(),
                    vis.getWidth(), vis.getHeight(),
                    driveWidth);
            if (Math.abs(target[0] - curW) > 1.5 || Math.abs(target[1] - curH) > 1.5) {
                setStageSizeLocked(target[0], target[1]);
                positionToolbarStage();
            } else {
                lastLockedW = curW;
                lastLockedH = curH;
            }
        });
    }

    /** 计算伴生控制栏窗口坐标（纯函数便于单测）：紧贴目标边外侧，越界时翻转到对侧并钳回屏幕可视区。 */
    static double[] companionOrigin(String pos,
                                    double sx, double sy, double sw, double sh,
                                    double tw, double th,
                                    double gap, double shadowPad,
                                    double visX, double visY, double visW, double visH) {
        String p = AppConfig.normalizeToolbarPosition(pos);
        double visMaxX = visX + visW;
        double visMaxY = visY + visH;
        double tx;
        double ty;
        switch (p) {
            case AppConfig.POS_LEFT -> {
                tx = sx - tw - gap + shadowPad;
                if (tx < visX && sx + sw + gap - shadowPad + tw <= visMaxX) {
                    tx = sx + sw + gap - shadowPad;
                }
                ty = sy + (sh - th) / 2.0;
            }
            case AppConfig.POS_TOP -> {
                tx = sx + (sw - tw) / 2.0;
                ty = sy - th - gap + shadowPad;
                if (ty < visY && sy + sh + gap - shadowPad + th <= visMaxY) {
                    ty = sy + sh + gap - shadowPad;
                }
            }
            case AppConfig.POS_BOTTOM -> {
                tx = sx + (sw - tw) / 2.0;
                ty = sy + sh + gap - shadowPad;
                if (ty + th > visMaxY && sy - th - gap + shadowPad >= visY) {
                    ty = sy - th - gap + shadowPad;
                }
            }
            default -> { // POS_RIGHT
                tx = sx + sw + gap - shadowPad;
                if (tx + tw > visMaxX && sx - tw - gap + shadowPad >= visX) {
                    tx = sx - tw - gap + shadowPad;
                }
                ty = sy + (sh - th) / 2.0;
            }
        }
        double maxX = Math.max(visX, visMaxX - tw);
        double maxY = Math.max(visY, visMaxY - th);
        return new double[]{
                Math.min(Math.max(tx, visX), maxX),
                Math.min(Math.max(ty, visY), maxY)
        };
    }

    private void updateToolbarStageSize() {
        if (toolbarStage == null || toolbarRoot == null || toolbar == null) {
            return;
        }
        toolbarRoot.applyCss();
        toolbarRoot.layout();
        double w = Math.ceil(toolbar.prefWidth(-1) + TOOLBAR_SHADOW_PAD * 2);
        double h = Math.ceil(toolbar.prefHeight(-1) + TOOLBAR_SHADOW_PAD * 2);
        toolbarStage.setWidth(w);
        toolbarStage.setHeight(h);
        toolbarStage.sizeToScene();
    }

    private void positionToolbarStage() {
        if (windowClosed || toolbarStage == null || isMaximizedView() || stage.isIconified()) {
            return;
        }
        double sx = stage.getX();
        double sy = stage.getY();
        double sw = stage.getWidth();
        double sh = stage.getHeight();
        double tw = toolbarStage.getWidth();
        double th = toolbarStage.getHeight();
        if (sw <= 0 || sh <= 0 || tw <= 0 || th <= 0
                || Double.isNaN(sx) || Double.isNaN(sy)) {
            return;
        }
        var screens = javafx.stage.Screen.getScreensForRectangle(sx, sy, sw, sh);
        var vis = (screens.isEmpty() ? javafx.stage.Screen.getPrimary()
                : screens.get(0)).getVisualBounds();
        double[] xy = companionOrigin(currentDockPos,
                sx, sy, sw, sh, tw, th,
                PILL_GAP, TOOLBAR_SHADOW_PAD,
                vis.getMinX(), vis.getMinY(), vis.getWidth(), vis.getHeight());
        toolbarStage.setX(xy[0]);
        toolbarStage.setY(xy[1]);
    }

    /** 按停靠位置（left/right/top/bottom）与最大化状态重排控制栏与画面留白。 */
    private void applyChromeLayout() {
        if (stageArea == null || screenHolder == null || toolbarHolder == null) {
            return;
        }
        boolean max = isMaximizedView();
        // 先解除旧父级挂载，避免 JavaFX duplicate children 异常
        stageArea.getChildren().clear();
        if (toolbarRoot != null) {
            toolbarRoot.getChildren().clear();
        }

        if (max) {
            // 最大化模式：画面 100% 铺满按真实比例延伸，控制栏移入画面边缘悬浮并可自动隐藏
            if (toolbarStage != null && toolbarStage.isShowing()) {
                toolbarStage.hide();
            }
            screenHolder.setPadding(Insets.EMPTY);
            padLR.set(0);
            padTB.set(0);
            toolbarHolder.setMaxWidth(Region.USE_PREF_SIZE);
            toolbarHolder.setMaxHeight(Region.USE_PREF_SIZE);
            switch (currentDockPos) {
                case AppConfig.POS_LEFT -> {
                    toolbarHolder.setPadding(new Insets(0, 0, 0, 18));
                    StackPane.setAlignment(toolbarHolder, Pos.CENTER_LEFT);
                }
                case AppConfig.POS_TOP -> {
                    toolbarHolder.setPadding(new Insets(18, 0, 0, 0));
                    StackPane.setAlignment(toolbarHolder, Pos.TOP_CENTER);
                }
                case AppConfig.POS_BOTTOM -> {
                    toolbarHolder.setPadding(new Insets(0, 0, 18, 0));
                    StackPane.setAlignment(toolbarHolder, Pos.BOTTOM_CENTER);
                }
                default -> {
                    toolbarHolder.setPadding(new Insets(0, 18, 0, 0));
                    StackPane.setAlignment(toolbarHolder, Pos.CENTER_RIGHT);
                }
            }
            stageArea.getChildren().setAll(screenHolder, toolbarHolder);
            showMaximizedChrome();
            scheduleAutoHide();
        } else {
            // 普通窗口模式：画面独占主窗口，控制栏放入独立伴生悬浮窗贴合外侧（宽高恒定，跟随移动/缩放）
            stopAutoHide();
            maximizedChromeHidden = false;
            screenHolder.setPadding(new Insets(OUTER_PAD));
            padLR.set(OUTER_PAD * 2);
            padTB.set(OUTER_PAD * 2);
            statusBar.setVisible(true);
            statusBar.setManaged(true);
            stageArea.getChildren().setAll(screenHolder);

            toolbarHolder.setOpacity(1.0);
            toolbarHolder.setVisible(true);
            toolbarHolder.setManaged(true);
            toolbarHolder.setAlignment(Pos.CENTER);
            toolbarHolder.setPadding(Insets.EMPTY);
            toolbarHolder.setMaxWidth(Region.USE_PREF_SIZE);
            toolbarHolder.setMaxHeight(Region.USE_PREF_SIZE);

            if (toolbarStage != null && toolbarRoot != null) {
                if (stage.isIconified() || windowClosed || !stage.isShowing()) {
                    if (toolbarStage.isShowing()) {
                        toolbarStage.hide();
                    }
                    return;
                }
                toolbarRoot.getChildren().setAll(toolbarHolder);
                updateToolbarStageSize();
                positionToolbarStage();
                if (!toolbarStage.isShowing()) {
                    toolbarStage.show();
                    updateToolbarStageSize();
                    positionToolbarStage();
                }
            }
        }
    }

    private void installAutoHideControls(Scene scene) {
        autoHideTimer = new PauseTransition(Duration.seconds(2.5));
        autoHideTimer.setOnFinished(e -> {
            if (!isMaximizedView() || windowClosed) {
                return;
            }
            if ((toolbar != null && (toolbar.isHover() || toolbar.isMenuShowing()))
                    || (toolbarHolder != null && toolbarHolder.isHover())) {
                scheduleAutoHide();
                return;
            }
            hideMaximizedChrome();
        });
        Runnable onUserActivity = () -> {
            if (!isMaximizedView() || windowClosed) {
                return;
            }
            showMaximizedChrome();
            scheduleAutoHide();
        };
        scene.addEventFilter(MouseEvent.MOUSE_MOVED, e -> onUserActivity.run());
        scene.addEventFilter(MouseEvent.MOUSE_PRESSED, e -> onUserActivity.run());
        scene.addEventFilter(MouseEvent.MOUSE_DRAGGED, e -> onUserActivity.run());
        scene.addEventFilter(KeyEvent.KEY_PRESSED, e -> onUserActivity.run());
        stage.maximizedProperty().addListener((obs, oldV, newV) -> applyChromeLayout());
        stage.fullScreenProperty().addListener((obs, oldV, newV) -> applyChromeLayout());
    }

    private void scheduleAutoHide() {
        if (autoHideTimer != null && isMaximizedView()) {
            autoHideTimer.playFromStart();
        }
    }

    private void stopAutoHide() {
        if (autoHideTimer != null) {
            autoHideTimer.stop();
        }
        if (toolbarFade != null) {
            toolbarFade.stop();
        }
    }

    private void showMaximizedChrome() {
        if (toolbarHolder == null) {
            return;
        }
        if (toolbarFade != null) {
            toolbarFade.stop();
        }
        maximizedChromeHidden = false;
        toolbarHolder.setVisible(true);
        toolbarHolder.setManaged(true);
        statusBar.setVisible(true);
        statusBar.setManaged(true);
        if (toolbarHolder.getOpacity() < 0.99) {
            toolbarFade = new FadeTransition(Duration.millis(180), toolbarHolder);
            toolbarFade.setToValue(1.0);
            toolbarFade.play();
        }
    }

    private void hideMaximizedChrome() {
        if (toolbarHolder == null || maximizedChromeHidden) {
            return;
        }
        if (toolbarFade != null) {
            toolbarFade.stop();
        }
        maximizedChromeHidden = true;
        // 隐藏底部状态栏使画面延伸按真实比例充满整屏
        statusBar.setVisible(false);
        statusBar.setManaged(false);
        toolbarFade = new FadeTransition(Duration.millis(260), toolbarHolder);
        toolbarFade.setToValue(0.0);
        toolbarFade.setOnFinished(e -> {
            if (maximizedChromeHidden && isMaximizedView()) {
                toolbarHolder.setVisible(false);
            }
        });
        toolbarFade.play();
    }

    private void onRotate() {
        MirrorSession s = session;
        if (s == null) {
            status("mw.connecting");
            return;
        }
        MirrorSession sessionRef = s;
        // 只发旋转请求——**不乐观切换 mapper、不立即交换窗口**（用户实测 2026-12-02：
        // 设备方向锁定时实际未旋转，乐观切换导致点击全错）。
        // mapper 方向由帧驱动（frameHook+点击自愈）；窗口跟随由 onVideoGeometry
        // （帧几何与窗口方向不一致时才交换——设备真转了窗口才跟随）。
        boolean expect = !windowLandscape;
        rotateExpectLandscape = expect;
        rotateRequestAt = System.currentTimeMillis();
        boolean target = sessionRef.mapper().isHorizontal();
        run(() -> {
            if (target) {
                sessionRef.controller().setRotationVertical();
            } else {
                sessionRef.controller().setRotationHorizontal();
            }
        });
        status("mw.rotateSent");
        // 3s 后检查帧几何是否跟随：未跟随 = 设备方向锁定（旋转未生效，画面与点击均不受影响）。
        // 独立线程检查——不占 controlExecutor（单线程池，sleep 会阻塞后续所有控制 op）
        Thread checker = new Thread(() -> {
            try {
                Thread.sleep(3000);
            } catch (InterruptedException e) {
                return;
            }
            javafx.application.Platform.runLater(() -> {
                if (windowClosed || videoRatio <= 0) {
                    return;
                }
                boolean nowLandscape = videoRatio > 1;
                if (rotateExpectLandscape != nowLandscape) {
                    status("mw.rotateLocked");
                    com.uniscrcpy.ui.UiLog.info(t("log.mw.rotateNoEffect", device.serial()));
                } else {
                    status("mw.rotated");
                }
            });
        }, "rotate-check");
        checker.setDaemon(true);
        checker.start();
    }

    /**
     * 旋转目标窗口尺寸（纯函数便于单测）：竖屏锚点 ↔ 横屏交换，钳到
     * stage 最小尺寸与屏幕可视区之内（屏幕 bounds 由 FX 线程调用方传入，0 表示不钳）。
     */
    static double[] targetSize(boolean landscape, double anchorW, double anchorH,
                               double minW, double minH, double maxW, double maxH) {
        double w = landscape ? anchorH : anchorW;
        double h = landscape ? anchorW : anchorH;
        if (minW > 0) {
            w = Math.max(w, minW);
        }
        if (minH > 0) {
            h = Math.max(h, minH);
        }
        if (maxW > 0) {
            w = Math.min(w, maxW);
        }
        if (maxH > 0) {
            h = Math.min(h, maxH);
        }
        return new double[]{w, h};
    }

    /**
     * 窗口原点钳制（纯函数便于单测）：把窗口左上角 (x, y) 钳进可视区——顶缘/左缘
     * 不越出（标题栏必须可见），右/下缘越出时整体左移/上移；窗口比可视区还大时
     * 钉在可视区左上角。返回 [x, y]。
     *
     * <p>背景（Windows 真机反馈 2026-12-07）：Windows 显示缩放 125%/150% 下
     * JavaFX 用逻辑坐标，逻辑屏高变小（1080p@150% 仅 720 逻辑像素），主窗口 780 /
     * 投屏窗口 920 逻辑高超过屏高，居中/默认定位把 y 算成负值，标题栏恰好整条
     * 顶出屏幕外；macOS 屏幕逻辑尺寸大不触发。</p>
     */
    static double[] clampedOrigin(double x, double y, double w, double h,
                                  double visX, double visY, double visW, double visH) {
        double maxX = Math.max(visX, visX + visW - w);
        double maxY = Math.max(visY, visY + visH - h);
        return new double[]{
                Math.min(Math.max(x, visX), maxX),
                Math.min(Math.max(y, visY), maxY)};
    }

    /**
     * FX 线程：把窗口钳回其所在屏幕的可视区（show 后 / 位置或尺寸变化后调用）。
     * 用窗口实际覆盖的屏幕，不硬编码 primary（多屏/混合 DPI 下 primary 不可靠）；
     * 窗口完全在屏外查不到所属屏幕时退回 primary。
     */
    public static void clampIntoVisualBounds(javafx.stage.Window window) {
        double w = window.getWidth();
        double h = window.getHeight();
        double x = window.getX();
        double y = window.getY();
        if (w <= 0 || h <= 0 || Double.isNaN(x) || Double.isNaN(y)) {
            return;
        }
        var screens = javafx.stage.Screen.getScreensForRectangle(x, y, w, h);
        var vis = (screens.isEmpty() ? javafx.stage.Screen.getPrimary()
                : screens.get(0)).getVisualBounds();
        double[] xy = clampedOrigin(x, y, w, h,
                vis.getMinX(), vis.getMinY(), vis.getWidth(), vis.getHeight());
        if (xy[0] != x) {
            window.setX(xy[0]);
        }
        if (xy[1] != y) {
            window.setY(xy[1]);
        }
    }

    /** 窗口贴合画面比例（几何驱动调用：首次/旋转跟随）：宽取当前与屏幕/比例上限的较小者。 */
    /** 窗口贴合判定（纯函数，可测）：首帧 / 方向翻转 / 同向比例突变（折叠屏展开收起）。 */
    static boolean needsWindowFit(boolean fitApplied, boolean windowLandscape,
                                  boolean frameLandscape, double lastFitRatio, double frameRatio) {
        if (!fitApplied || frameLandscape != windowLandscape) {
            return true;
        }
        return lastFitRatio > 0 && Math.abs(frameRatio - lastFitRatio) > RATIO_REFIT_DELTA;
    }

    /**
     * iOS 首次贴合的阶段尺寸（纯函数，可测）：内容区=设备逻辑尺寸（帧=逻辑×2 精确对应），
     * 加 chrome 后钳回可视区——超限时内容区等比缩小保持设备比例；内容区下限防御。
     */
    static double[] iosFirstFitStageSize(double devW, double devH, double chromeW, double chromeH,
                                         double availW, double availH) {
        double cw = Math.max(devW, 120);
        double ch = Math.max(devH, 240);
        double maxCW = Math.max(availW - chromeW, 120);
        double maxCH = Math.max(availH - chromeH, 240);
        double scale = Math.min(1.0, Math.min(maxCW / cw, maxCH / ch));
        cw *= scale;
        ch *= scale;
        return new double[]{cw + chromeW, ch + chromeH};
    }

    private void fitWindowToRatio() {
        double r = videoRatio;
        if (r <= 0 || windowClosed || content == null || isMaximizedView()) {
            return;
        }
        var screen = javafx.stage.Screen.getPrimary().getVisualBounds();
        double availW = screen.getWidth() - 60;
        double availH = screen.getHeight() - 60;
        double chromeW = stage.getWidth() - content.getWidth();
        double chromeH = stage.getHeight() - content.getHeight();
        boolean land = r > 1;
        // 方向感知最小尺寸：伴生控制栏已独立在画面窗外，缩小下限避免 20:9 等细长竖屏被钳宽产生左右黑边
        stage.setMinWidth(land ? 320 : 220);
        stage.setMinHeight(land ? 220 : 360);
        // 长边取当前窗口较大维（旋转时体量守恒），按方向铺到长边
        double longSide = Math.max(stage.getWidth(), stage.getHeight());
        // iOS 首次贴合直通（2026-12-07）：内容区=设备逻辑尺寸 1:1，绕开 longSide→比例
        // 回算（chrome 测量与布局赛跑：实测内容高读到 630（应 798）→ 窗宽 362（应 440），
        // 画面 180px 浪费）。布局落定后二次校正 chrome 收敛。
        var s0 = session;
        if (!iosFirstFitDone && s0 != null
                && s0.platform() == com.uniscrcpy.adapter.Platform.IOS) {
            int[] dev = s0.deviceScreenSize();
            if (dev != null && dev[0] > 0 && dev[1] > 0) {
                iosFirstFitDone = true;
                double devW = land ? Math.max(dev[0], dev[1]) : Math.min(dev[0], dev[1]);
                double devH = land ? Math.min(dev[0], dev[1]) : Math.max(dev[0], dev[1]);
                double cw0 = stage.getWidth() - content.getWidth();
                double ch0 = stage.getHeight() - content.getHeight();
                double[] s1 = iosFirstFitStageSize(devW, devH, cw0, ch0,
                        screen.getWidth() - 60, screen.getHeight() - 60);
                setStageSizeLocked(s1[0], s1[1]);
                rotateAnchorW = s1[0];
                rotateAnchorH = s1[1];
                log.info("ios first fit: device {}x{} -> stage {}x{}", Math.round(devW),
                        Math.round(devH), Math.round(s1[0]), Math.round(s1[1]));
                // 布局落定后校正一次：内容已固定为设备尺寸 → chrome 复测收敛
                javafx.application.Platform.runLater(() -> {
                    if (windowClosed || content == null || session == null) {
                        return;
                    }
                    var scr2 = javafx.stage.Screen.getPrimary().getVisualBounds();
                    double[] s2 = iosFirstFitStageSize(devW, devH,
                            stage.getWidth() - content.getWidth(),
                            stage.getHeight() - content.getHeight(),
                            scr2.getWidth() - 60, scr2.getHeight() - 60);
                    setStageSizeLocked(s2[0], s2[1]);
                    clampIntoVisualBounds(stage);
                });
                return;
            }
        }
        double w, h;
        // Android 缩放尺寸修正（2026-12-14，OPPO PKB110 黑边定案）：旧式把画面比例套在
        // 「整个内容区」上，但画面卡片比内容区窄一个工具条列(64+18)与左右留白(24)、
        // 矮一个上下留白(48)——卡片比例永远≠画面比例，contain 居中必在卡片内留下上下
        // 黑边。修正：比例约束加在「画面卡片盒」上（盒比例≡画面比例 → 画面恰好铺满
        // 卡片，卡片外观/留白/圆角/投影全部维持原样）。iOS/鸿蒙沿用旧式（禁改区）。
        boolean boxFit = session != null
                && session.platform() == com.uniscrcpy.adapter.Platform.ANDROID;
        double extraW = boxFit ? OUTER_PAD * 2 : 0;
        double extraH = boxFit ? OUTER_PAD * 2 : 0;
        if (land) {
            double cw = Math.min(Math.max(longSide, 720), availW) - chromeW - extraW;
            double ch = cw / r;
            h = ch + extraH + chromeH;
            w = cw + extraW + chromeW;
            if (h > availH) {
                ch = availH - chromeH - extraH;
                cw = ch * r;
                h = ch + extraH + chromeH;
                w = cw + extraW + chromeW;
            }
        } else {
            double ch = Math.min(Math.max(longSide, 760), availH) - chromeH - extraH;
            double cw = ch * r;
            w = cw + extraW + chromeW;
            h = ch + extraH + chromeH;
            if (w > availW) {
                cw = availW - chromeW - extraW;
                ch = cw / r;
                w = cw + extraW + chromeW;
                h = ch + extraH + chromeH;
            }
        }
        double[] locked = aspectLockedStageSize(w, h, r, chromeW, chromeH,
                stage.getMinWidth(), stage.getMinHeight(),
                availW, availH, land);
        w = locked[0];
        h = locked[1];
        setStageSizeLocked(w, h);
        // 旋转锚点同步为「比例匹配」尺寸
        rotateAnchorW = w;
        rotateAnchorH = h;
        log.info("window fit to video ratio {}: {}x{} ({})",
                String.format("%.3f", r), Math.round(w), Math.round(h), land ? "landscape" : "portrait");
        // 尺寸变化后窗口原点仍须在可视区内（贴合变大时右/下缘可能越出）
        clampIntoVisualBounds(stage);
    }

    /** 设备剪贴板推送 → 置宿主系统剪贴板（可直接 ⌘V 粘贴）。实现方线程调用，切 FX。 */
    private void onDeviceClipboard(String text) {
        javafx.application.Platform.runLater(() -> {
            if (text == null || text.isEmpty()) {
                return;
            }
            var content = new javafx.scene.input.ClipboardContent();
            content.putString(text);
            javafx.scene.input.Clipboard.getSystemClipboard().setContent(content);
            // 数字以字符串传入：MessageFormat 的 {0} 对 Integer 做千分位分组（1,234）
            status("mw.clipSync", String.valueOf(text.length()));
            com.uniscrcpy.ui.UiLog.info(t("log.mw.clipSync", device.serial(),
                    String.valueOf(text.length())));
        });
    }

    private void onPaste() {
        if (session == null) {
            return;
        }
        var cb = javafx.scene.input.Clipboard.getSystemClipboard();
        String text = cb == null ? null : cb.getString();
        if (text == null || text.isEmpty()) {
            status("mw.clipEmpty");
            return;
        }
        session.textInjector().paste(text);
        status("mw.textSent", String.valueOf(text.length()));
    }

    /** 中文/长文本输入对话框：真实 TextArea 完整支持输入法与粘贴，回车整段注入。
     *  样式与控制中心一致（黑字 + 蓝底圆角主按钮，用户定稿 2026-12-01）。 */
    private void onTextInput() {
        if (session == null) {
            return;
        }
        javafx.stage.Stage dialog = new javafx.stage.Stage();
        dialog.initOwner(stage);
        dialog.setTitle(t("mw.textTitle"));

        var area = new javafx.scene.control.TextArea();
        area.setPromptText(t("mw.textPrompt"));
        area.setWrapText(true);
        area.setPrefRowCount(4);
        // 苹方必须用具体字重家族（同 unified-theme.css .root 注释：裸 "PingFang SC"
        // 走 JavaFX 合成路径在 macOS 26 触发字形图集乱码）
        area.setStyle("-fx-text-fill: #000000; -fx-font-size: 13px; -fx-font-family: \"PingFang SC Semibold\";");

        var hint = new Label(t("mw.textHint"));
        hint.setTextFill(Color.web("#515154"));
        hint.setStyle("-fx-font-size: 11px;");
        hint.setPadding(new Insets(4, 0, 0, 0));

        var send = new javafx.scene.control.Button(t("mw.textSend"));
        send.setDefaultButton(true);
        send.getStyleClass().addAll("btn", "btn-primary");
        send.setStyle("-fx-background-color: #0A84FF; -fx-text-fill: #ffffff;"
                + " -fx-background-radius: 8; -fx-padding: 7 26 7 26; -fx-font-size: 12px;"
                + " -fx-font-family: \"PingFang SC Semibold\"; -fx-font-weight: normal; -fx-cursor: hand;");
        send.setOnMouseEntered(e -> send.setStyle(send.getStyle()
                + "-fx-background-color: #0071E3;"));
        send.setOnMouseExited(e -> send.setStyle(send.getStyle()
                .replace("-fx-background-color: #0071E3;", "-fx-background-color: #0A84FF;")));
        send.setOnAction(e -> {
            String text = area.getText();
            if (text.isEmpty()) {
                return;
            }
            session.textInjector().injectNow(text);
            status("mw.textSent", text.length());
            area.clear();
            area.requestFocus();
        });
        area.setOnKeyPressed(e -> {
            if (e.getCode() == javafx.scene.input.KeyCode.ENTER
                    && !e.isShiftDown()) {
                send.fire();
                e.consume();
            }
        });

        var root = new javafx.scene.layout.VBox(8, area, send, hint);
        root.setPadding(new Insets(12));
        root.setStyle("-fx-background-color: #FFFFFF;");
        var scene = new javafx.scene.Scene(root, 420, 230);
        dialog.setScene(scene);
        dialog.show();
        area.requestFocus();
    }

    private void onToggleTop() {
        alwaysOnTop = !alwaysOnTop;
        stage.setAlwaysOnTop(alwaysOnTop);
        if (toolbarStage != null) {
            toolbarStage.setAlwaysOnTop(alwaysOnTop);
        }
        if (toolbar != null) {
            toolbar.refreshToggles();
        }
        // 状态栏提示是即时的（会被每秒 FPS 统计覆盖）；持久状态见菜单「窗口置顶」的 ✓ 标记
        status(alwaysOnTop ? "mw.pinned" : "mw.unpinned");
    }

    private void onScreenshot() {
        if (session == null) {
            return;
        }
        session.controlExecutor().execute(() -> {
            boolean ok;
            String detail;
            try {
                detail = String.valueOf(session.saveScreenshot());
                ok = true;
            } catch (Exception ex) {
                detail = ex.getMessage();
                ok = false;
            }
            boolean finalOk = ok;
            String finalDetail = detail;
            javafx.application.Platform.runLater(() ->
                    status(finalOk ? "mw.shotSaved" : "mw.shotFail", finalDetail));
        });
    }

    private void onAbout() {
        // displayName 已包含序列号，不再重复拼接；内容/样式走共享 AboutDialog
        // （视频源实现细节行已删，2026-12-05 用户定稿）
        String deviceText = device != null ? device.displayName() : t("mw.notConnected");
        AboutDialog.showWithDevice(stage, deviceText);
    }

    /**
     * 工具条样式表的 data: URL；包可见便于离屏快照验证。
     */
    static String toolbarStylesheetUrl() {
        return UiStyles.dataUrl(toolbarCss());
    }

    /** 工具条 + 菜单样式（深色玻璃拟态，与控制中心主题一致）；包可见便于离屏快照验证。 */
    static String toolbarCss() {
        return """
                .tool-pill {
                    -fx-background-color: rgba(24, 28, 36, 0.88);
                    -fx-background-radius: 14;
                    -fx-border-color: rgba(255, 255, 255, 0.10);
                    -fx-border-radius: 14;
                    -fx-padding: 4 5.5 4 5.5;
                    -fx-effect: dropshadow(gaussian, rgba(0,0,0,0.55), 12.5, 0, 0, 3);
                }
                .tool-btn {
                    -fx-background-color: transparent;
                    -fx-background-radius: 7;
                    -fx-cursor: hand;
                    -fx-padding: 5;
                }
                .tool-btn .glyph, .tool-btn Label { -fx-text-fill: #c6cdd9; }
                .tool-btn:hover { -fx-background-color: rgba(91, 140, 255, 0.18); }
                .tool-btn:pressed { -fx-background-color: rgba(91, 140, 255, 0.28); }
                .tool-btn.active { -fx-background-color: rgba(91, 140, 255, 0.30); }
                .tool-sep { -fx-background-color: rgba(255, 255, 255, 0.14); }
                /* Separator 的亮线是内部 .line（Modena 默认白线），必须盖 .line 才生效 */
                .tool-sep .line, .menu-sep .line {
                    -fx-background-color: rgba(255, 255, 255, 0.16);
                    -fx-border-color: transparent;
                    -fx-border-insets: 0;
                    -fx-background-insets: 0;
                }
                .menu-panel {
                    -fx-background-color: #1b202b;
                    -fx-background-radius: 12;
                    -fx-padding: 8;
                    -fx-effect: dropshadow(gaussian, rgba(0,0,0,0.55), 18, 0, 0, 4);
                    -fx-border-color: rgba(255, 255, 255, 0.12);
                    -fx-border-radius: 12;
                }
                .menu-row {
                    -fx-padding: 9 14 9 12;
                    -fx-cursor: hand;
                    -fx-min-width: 230;
                    -fx-background-radius: 8;
                }
                .menu-row:hover { -fx-background-color: rgba(91, 140, 255, 0.14); }
                .menu-label { -fx-text-fill: #e8eaf0; -fx-font-size: 13; }
                .menu-shortcut { -fx-text-fill: #a9b3c4; -fx-font-size: 12; }
                .menu-check { -fx-text-fill: #34d399; -fx-font-size: 13; -fx-font-weight: bold; }
                .menu-sep { -fx-background-color: rgba(255, 255, 255, 0.10); }
                .tooltip.tool-tip {
                    -fx-background-color: rgba(27, 32, 43, 0.96);
                    -fx-background-radius: 8;
                    -fx-background-insets: 0;
                    -fx-border-color: rgba(255, 255, 255, 0.14);
                    -fx-border-radius: 8;
                    -fx-border-width: 1;
                    -fx-text-fill: #e8eaf0;
                    -fx-font-size: 12px;
                    -fx-padding: 6 10 6 10;
                    -fx-effect: dropshadow(gaussian, rgba(0, 0, 0, 0.45), 10, 0, 0, 2);
                }
                .about-dialog { -fx-background-color: #FFFFFF; }
                .about-dialog .button {
                    -fx-background-color: #5b8cff;
                    -fx-text-fill: #ffffff;
                    -fx-background-radius: 8;
                    -fx-padding: 6 22 6 22;
                    -fx-cursor: hand;
                }
                .about-dialog .button:hover { -fx-background-color: #3e6ee0; }
                .about-dialog .button:pressed { -fx-background-color: #315bbf; }
                .statusbar-label { -fx-text-fill: #9a9aa2; }
                """;
    }

    /**
     * 关窗清理。会话清理（stopCaptureScreen 等 RPC）放到后台线程：会话可能仍在
     * 同步启动中（设备握手最长数秒），FX 线程不能跟着阻塞。onClosed 必须总是
     * 触发——否则 App 的 serial→窗口映射残留，同设备再也无法重开。
     */
    public void closeSession() {
        if (windowClosed) {
            // 重入去重（2026-12-08）：标题栏 ✕ 路径会 onCloseRequest→closeSession→
            // 系统 hide→setOnHidden→closeSession 双触发，清理只认第一次入口
            return;
        }
        windowClosed = true;
        stopAutoHide();
        if (langListener != null) {
            I18n.removeListener(langListener); // 语言监听随窗口销毁，防跨窗口泄漏
        }
        if (appConfig != null && toolbarPosListener != null) {
            appConfig.removeToolbarPositionListener(toolbarPosListener);
        }
        SideToolbar tb = toolbar;
        if (tb != null) {
            tb.dispose();
        }
        MirrorSession s = session;
        session = null;
        if (s != null) {
            if (sessions != null) {
                sessions.unregister(s.platform(), s.serial(), slot);
            }
            Thread cleaner = new Thread(s::close, "mirror-close-" + (device != null ? device.serial() : ""));
            cleaner.setDaemon(false); // 非守护：应用退出也要把设备侧流停干净
            cleaner.start();
        }
        if (onClosed != null) {
            onClosed.run();
        }
        // **窗口随之关闭**（bug 修复 2026-12-08：设备卡片「结束投屏会话」/批量「全部断开」
        // 直接调本方法时只清会话没人关窗，留下无会话残窗）。hide 对所有入口幂等安全：
        // 标题栏 ✕ 路径窗口已先由系统关闭（hide no-op）；本路径的 hide 触发 OnHidden
        // 链再入本方法，被上方入口守卫吸收
        javafx.application.Platform.runLater(() -> {
            if (toolbarStage != null) {
                toolbarStage.hide();
            }
            stage.hide();
        });
    }

    /** 注册会话清理完成回调（App 据此维护 serial→窗口映射）。 */
    public void setOnClosed(Runnable onClosed) {
        this.onClosed = onClosed;
    }

    /** 注册零画面实测回调（App → 控制中心卡片；FX 线程回调）。 */
    public void setOnNoVideoOutput(Runnable sink) {
        this.noVideoSink = sink;
    }

    /** 注册首帧确认回调（App → 控制中心卡片；FX 线程回调）。 */
    public void setOnVideoVerified(Runnable sink) {
        this.videoOkSink = sink;
    }

    /** 已有同设备窗口时置前并聚焦，避免重复开会话互踢。 */
    public void requestFocus() {
        if (stage.isIconified()) {
            stage.setIconified(false);
        }
        stage.toFront();
        stage.requestFocus();
        if (toolbarStage != null && toolbarStage.isShowing()) {
            toolbarStage.toFront();
        }
    }
}
