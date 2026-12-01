package com.hnscrcpy.ui;

import com.hnscrcpy.adapter.DeviceAdapter;
import com.hnscrcpy.core.control.InputForwarder;
import com.hnscrcpy.device.DeviceInfo;
import com.hnscrcpy.core.session.MirrorSession;
import com.hnscrcpy.core.session.SessionManager;
import com.hnscrcpy.adapter.VideoConfig;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.Scene;
import javafx.scene.control.Alert;
import javafx.scene.control.Label;
import javafx.scene.image.ImageView;
import javafx.scene.layout.Background;
import javafx.scene.layout.BackgroundFill;
import javafx.scene.layout.BorderPane;
import javafx.scene.layout.CornerRadii;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.StackPane;
import javafx.scene.paint.Color;
import javafx.scene.shape.Rectangle;
import javafx.stage.Stage;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * 投屏窗口：深色背景 + 深色机身外框圆角画面（悬浮）+ 右侧悬浮竖排工具条 + 底部细状态栏。
 * 深浅分工（用户定稿 2026-12-01）：控制中心浅色 Apple 风，投屏窗口保持深色（黑背景观感更好）。
 * 快捷键见 README（⌘ 在 Windows/Linux 为 Ctrl）。
 *
 * @Author: taxiao
 * WeChat：他晓
 * CSDN:http://blog.csdn.net/yin13753884368/article
 * Github:https://github.com/taxiao213
 */

public final class MirrorWindow {

    private static final Logger log = LoggerFactory.getLogger(MirrorWindow.class);

    private static final Color BG = Color.web("#1b1b1f");
    /** 状态栏：白底（用户定稿 2026-12-01）+ 深灰字保证白底可读。 */
    private static final Color STATUS_BG = Color.web("#FFFFFF");
    private static final Color STATUS_FG = Color.web("#515154");
    /** 机身外框与窗口底色同色融合（用户定稿：去掉画面底部黑色圆角带——
     *  letterbox 黑边透出同色即不可见；深底上外框本就几乎不可见）。 */
    private static final Color BEZEL_BG = Color.web("#1b1b1f");
    private static final double BEZEL_RADIUS = 30;
    private static final double BEZEL_PAD = 10;
    /** 内屏圆角 = 机身圆角 - 边厚（保持同心）。 */
    private static final double SCREEN_RADIUS = 20;

    private final Stage stage = new Stage();
    private final Label statusBar = new Label("初始化…");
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
    // 旋转窗口尺寸锚点：以打开时的窗口为竖屏基准，旋转时做绝对交换（非增量），
    // 杜绝「增量 delta + 最小尺寸钳制」造成的宽度单调漂移（真机 bug：连点旋转越拉越宽）
    private double rotateAnchorW;
    private double rotateAnchorH;
    private boolean windowLandscape;
    /** 画面宽高比（w/h，首帧/几何变化更新）：窗口宽高双向锁定该比例——拖任意边
     *  整体缩放，画面始终填满内容区（用户定稿「随意拉伸即缩放」；scrcpy 同款行为）。 */
    private volatile double videoRatio = -1;
    /** 首帧后窗口贴合画面比例只做一次（用户之后自由拖拽不被抢窗口）。 */
    private volatile boolean windowFitApplied;
    /** 中央内容区（画面+工具条），比例锁定的高度换算基准。 */
    private HBox content;
    /** 画面区（bezel 的宿主），比例锁定以它的实际尺寸为基准（content 含工具条列不可用）。 */
    private StackPane screenHolder;
    /** 比例锁定递归深度：互逆公式一轮收敛，深度上限兜底。 */
    private int ratioLockDepth;
    /** chrome（窗口-画面区固定差：工具条+边距）在 fit 时缓存——listener 同步触发时
     *  layout 未跑，「stage 新值 - screenHolder 旧值」会污染 chrome（实测 110→312）。 */
    private volatile double chromeWCached = -1;
    private volatile double chromeHCached = -1;

    public void open(DeviceInfo device, VideoConfig config, boolean controlEnabled,
                     SessionManager sessions, DeviceAdapter adapter) {
        open(device, config, controlEnabled, sessions, adapter, "");
    }

    public void open(DeviceInfo device, VideoConfig config, boolean controlEnabled,
                     SessionManager sessions, DeviceAdapter adapter, String sessionSlot) {
        this.device = device;
        this.sessions = sessions;
        this.adapter = adapter;
        this.slot = sessionSlot == null ? "" : sessionSlot;
        // 渲染器预建：窗口立即上屏（状态栏显示连接进度），会话在后台异步建立。
        // 会话构造含 hdc 调用、startCaptureScreen 设备握手最长 5s+，放 FX 线程会
        // 把主窗口一起冻结（v1.0.3 修复「双击后 10 秒黑屏」的观感问题）
        com.hnscrcpy.core.render.FrameRenderer renderer = new com.hnscrcpy.core.render.FrameRenderer();
        ImageView view = renderer.getView();
        view.setPreserveRatio(true);
        // 内屏圆角裁剪（机身内衬同心）；投影挂机身上，画面悬浮
        Rectangle clip = new Rectangle();
        clip.setArcWidth(SCREEN_RADIUS);
        clip.setArcHeight(SCREEN_RADIUS);
        clip.widthProperty().bind(view.layoutBoundsProperty()
                .map(b -> b.getWidth()));
        clip.heightProperty().bind(view.layoutBoundsProperty()
                .map(b -> b.getHeight()));
        view.setClip(clip);

        // 设备机身：与窗口底色同色融合（letterbox 黑边不可见），仅保留内屏圆角。
        // maxSize 拉满：StackPane（screenHolder）对子节点默认居中按 pref 布局不拉伸——
        // 不拉满则窗口缩放时 bezel 保持原尺寸，画面不跟随（2026-12-01 用户报「以前支持缩放」）
        StackPane bezel = new StackPane(view);
        bezel.setMaxSize(Double.MAX_VALUE, Double.MAX_VALUE);
        bezel.setBackground(new Background(new BackgroundFill(BEZEL_BG,
                new CornerRadii(BEZEL_RADIUS), Insets.EMPTY)));
        bezel.setPadding(new Insets(BEZEL_PAD));

        StackPane screenHolder = new StackPane(bezel);
        // 画面与窗口边缘保持 5px（用户定稿 2026-12-01：不能紧贴上下边框）
        screenHolder.setPadding(new Insets(5));
        this.screenHolder = screenHolder;
        // 关键：钉死 min/pref，切断「ImageView 当前大小 → 父级 pref → 更多空间分配」
        // 正反馈，否则窗口逐帧无限放大（实测每脉冲 +512px）
        screenHolder.setMinSize(0, 0);
        screenHolder.setPrefSize(0, 0);
        view.fitWidthProperty().bind(bezel.widthProperty().subtract(BEZEL_PAD * 2));
        view.fitHeightProperty().bind(bezel.heightProperty().subtract(BEZEL_PAD * 2));

        // 工具条按设备能力矩阵裁剪（会话异步建立前就要定 UI：不可用的功能不出现）
        this.toolbar = new SideToolbar(buildActions(), capsFor(device));
        SideToolbar toolbar = this.toolbar;
        StackPane toolbarHolder = new StackPane(toolbar);
        toolbarHolder.setPadding(new Insets(2, 18, 2, 0));
        toolbarHolder.setMinWidth(64);
        toolbarHolder.setMaxWidth(64);

        // 画面卡片与工具条卡片之间留出间隙：两个独立悬浮框的观感
        this.content = new HBox(screenHolder, toolbarHolder);
        content.setAlignment(Pos.CENTER);
        content.setSpacing(18);
        HBox.setHgrow(screenHolder, Priority.ALWAYS);
        content.setBackground(new Background(new BackgroundFill(BG, CornerRadii.EMPTY, Insets.EMPTY)));

        statusBar.setTextFill(STATUS_FG);
        statusBar.setPadding(new Insets(5, 12, 5, 12));
        BorderPane root = new BorderPane();
        root.setCenter(content);
        root.setBottom(statusBar);
        // BorderPane 的 bottom 不拉伸宽度——statusBar 只覆盖文字区，右侧会露出
        // Scene 默认白底（实测像素取证 f4f4f4）；root 整体铺底色兜底。
        // 状态栏白底（用户定稿）：Background 必须铺满整行——maxWidth 拉满 + 白底，
        // 未覆盖区由 root 深色兜底，但白色状态栏条需自身铺满才成「白条」效果
        root.setBackground(new Background(new BackgroundFill(BG, CornerRadii.EMPTY, Insets.EMPTY)));
        statusBar.setMaxWidth(Double.MAX_VALUE);
        statusBar.setBackground(new Background(new BackgroundFill(STATUS_BG, CornerRadii.EMPTY, Insets.EMPTY)));

        Scene scene = new Scene(root, 520, 920);
        scene.getStylesheets().add(getClass().getResource("/css/unified-theme.css").toExternalForm());
        scene.getStylesheets().add(toolbarStylesheetUrl());
        stage.getIcons().add(new javafx.scene.image.Image(
                getClass().getResourceAsStream("/icon.png")));
        stage.setTitle("hnscrcpy — " + device.displayName()
                + " [" + linkType(device) + "]");
        stage.setMinWidth(360);
        stage.setMinHeight(560);
        stage.setScene(scene);
        // 窗口宽高双向比例锁定（scrcpy 同款「拖拽即缩放」）：拖宽度→高度跟随、拖高度→宽度跟随，
        // 公式互逆（g∘f=identity）保证一轮收敛；画面区以 screenHolder 实际尺寸为基准
        // （content 含工具条列不可用）；深度上限兜底递归。
        stage.widthProperty().addListener((obs, o, w) -> applyRatioLock(true));
        stage.heightProperty().addListener((obs, o, h) -> applyRatioLock(false));
        // onCloseRequest 仅拦截标题栏 ✕；工具条关闭走 stage.close() 不触发它。
        // 清理统一挂 setOnHidden（所有关闭路径必经），否则留下僵尸会话无限重连，
        // 与活跃会话互踢设备侧 scrcpy 单例（2026-09-27 卡顿风暴根因）
        stage.setOnCloseRequest(e -> closeSession());
        stage.setOnHidden(e -> closeSession());
        registerAccelerators(scene, toolbar);
        stage.show();
        log.info("mirror window bounds: pos=({}, {}) size={}x{} (automation 定位用)",
                Math.round(stage.getX()), Math.round(stage.getY()),
                Math.round(stage.getWidth()), Math.round(stage.getHeight()));
        rotateAnchorW = stage.getWidth();
        rotateAnchorH = stage.getHeight();
        windowLandscape = false;

        Thread starter = new Thread(
                () -> startSession(device, config, controlEnabled, renderer, view, scene),
                "mirror-start-" + device.serial());
        starter.setDaemon(true);
        starter.start();
    }

    /** 后台线程：构造会话（hdc/桥初始化）→ 启动流 → 回 FX 线程挂载输入转发。 */
    private void startSession(DeviceInfo device, VideoConfig config, boolean controlEnabled,
                              com.hnscrcpy.core.render.FrameRenderer renderer, ImageView view, Scene scene) {
        MirrorSession s;
        try {
            s = new MirrorSession(adapter.open(device.serial(), config),
                    msg -> javafx.application.Platform.runLater(() -> statusBar.setText(msg)),
                    renderer);
        } catch (RuntimeException e) {
            log.error("session init failed", e);
            javafx.application.Platform.runLater(() -> statusBar.setText("启动失败: " + e.getMessage()));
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
        // 窗口比例锁定挂「几何就绪」而非「首帧确认」：videoVerified 触发可能早于
        // 首个 frameHook，此时 videoGeometry()==null，fit 会被静默跳过（单次机会
        // 错过后永不生效——2026-12-01 真机实锤 fit 从未执行）。几何回调带去重，
        // 旋转比例翻转时也会同步 videoRatio。
        s.onVideoGeometry(g -> {
            videoRatio = (double) g[0] / g[1];
            if (!windowFitApplied && !windowClosed) {
                windowFitApplied = true;
                javafx.application.Platform.runLater(this::fitWindowToRatio);
            }
        });
        try {
            s.start();
        } catch (RuntimeException e) {
            log.error("session start failed", e);
            session = null;
            javafx.application.Platform.runLater(() -> statusBar.setText("启动失败: " + e.getMessage()));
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
                    s.controlExecutor());
            forwarder.attach(view);
            // 触摸点即输入焦点锚点：键盘打字 / ⌘V 粘贴注入到该位置
            forwarder.setTouchListener(s.textInjector()::setAnchor);
            forwarder.setActivityHook(s::noteInputActivity);
            // 键盘输入：可打印字符攒批注入，控制键走 uinput
            com.hnscrcpy.core.control.KeyInputForwarder keyForwarder =
                    new com.hnscrcpy.core.control.KeyInputForwarder(s.controller(),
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
                () -> run(() -> session.controller().keyPower()),
                () -> run(() -> session.controller().keyVolumeUp()),
                () -> run(() -> session.controller().keyVolumeDown()),
                () -> run(() -> session.controller().keyBack()),
                () -> run(() -> session.controller().keyHome()),
                () -> run(() -> session.controller().keyRecentTasks()),
                this::onPaste,
                this::onTextInput,
                this::onToggleTop,
                this::onAbout,
                this::isAlwaysOnTop,
                () -> screenOff);
    }

    /** 熄屏投屏 toggle：面板灭、虚拟显示继续出帧，触摸/按键远控照常。 */
    private void onToggleScreenOff() {
        MirrorSession s = session;
        if (s == null) {
            statusBar.setText("设备连接中，稍候再试");
            return;
        }
        boolean target = !screenOff;
        run(() -> s.controller().setDisplayPower(target));
        screenOff = target;
        statusBar.setText(target ? "已熄屏投屏（画面继续，触摸/按键仍有效）"
                : "已恢复亮屏");
        com.hnscrcpy.ui.UiLog.info("[" + device.serial() + "] "
                + (target ? "熄屏投屏开启" : "熄屏投屏关闭"));
        toolbar.refreshToggles();
    }

    private boolean isAlwaysOnTop() {
        return alwaysOnTop;
    }

    private static String linkType(DeviceInfo d) {
        return d.serial().matches("\\d+\\.\\d+\\.\\d+\\.\\d+:\\d+") ? "WLAN" : "USB";
    }

    /** 会话建立前按设备平台/SDK 取能力矩阵（与 ControlCenterView.capsFor 同语义）。 */
    private static com.hnscrcpy.adapter.DeviceCaps capsFor(DeviceInfo d) {
        return switch (d.platform()) {
            case ANDROID -> com.hnscrcpy.adapter.DeviceCaps.android(d.sdkInt());
            case IOS -> com.hnscrcpy.adapter.DeviceCaps.iosViewOnly();
            default -> com.hnscrcpy.adapter.DeviceCaps.harmony();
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

    private void onRotate() {
        MirrorSession s = session;
        if (s == null) {
            statusBar.setText("设备连接中，稍候再试");
            return;
        }
        MirrorSession sessionRef = s;
        run(() -> {
            if (sessionRef.mapper().isHorizontal()) {
                sessionRef.controller().setRotationVertical();
                sessionRef.mapper().setHorizontal(false);
            } else {
                sessionRef.controller().setRotationHorizontal();
                sessionRef.mapper().setHorizontal(true);
            }
        });
        // 窗口跟随旋转：以锚点尺寸做绝对交换（短边受 stage 最小尺寸与屏幕可视区钳制），
        // 画面由 ImageView letterbox 适配，窗口形状永不回写锚点 → 无累积漂移。
        javafx.application.Platform.runLater(() -> {
            windowLandscape = !windowLandscape;
            var screen = javafx.stage.Screen.getPrimary().getVisualBounds();
            double[] t = targetSize(windowLandscape, rotateAnchorW, rotateAnchorH,
                    stage.getMinWidth(), stage.getMinHeight(),
                    screen.getWidth(), screen.getHeight());
            stage.setWidth(t[0]);
            stage.setHeight(t[1]);
        });
    }

    /**
     * 窗口宽高双向比例锁定（互逆公式）：画面区（screenHolder 实际尺寸）为基准——
     * 拖宽度 → 高度 = 画面宽/r + chrome；拖高度 → 宽度 = 画面高*r + chrome。
     * g∘f=identity 一轮收敛；差 ≤1.5px 不设防抖动；深度上限兜底。
     *
     * @param widthDriven true=宽度刚被用户改变（调高度）；false=高度刚被改变（调宽度）
     */
    private void applyRatioLock(boolean widthDriven) {
        double r = videoRatio;
        if (r <= 0 || windowClosed || screenHolder == null
                || chromeWCached < 0 || ratioLockDepth >= 4) {
            return; // 未布局完成（首帧前 ratio 本就为 -1）不参与计算，防 chrome 残缺误锁
        }
        ratioLockDepth++;
        try {
            var screen = javafx.stage.Screen.getPrimary().getVisualBounds();
            double[] t = ratioTargetSize(widthDriven, stage.getWidth(), stage.getHeight(),
                    chromeWCached, chromeHCached, r,
                    screen.getWidth() - 40, screen.getHeight() - 40,
                    stage.getMinWidth(), stage.getMinHeight());
            if (widthDriven && Math.abs(stage.getHeight() - t[1]) > 1.5) {
                stage.setHeight(t[1]);
            } else if (!widthDriven && Math.abs(stage.getWidth() - t[0]) > 1.5) {
                stage.setWidth(t[0]);
            }
        } finally {
            ratioLockDepth--;
        }
    }

    /**
     * 比例锁定目标尺寸（纯函数便于单测）：画面区 = 窗口 - chrome；拖宽度 → 画面高 =
     * 画面宽/r（互逆：拖高度 → 画面宽 = 画面高*r）。钳到可用区与最小尺寸。
     * 返回 {targetW, targetH}；非驱动维返回入参原值。
     */
    static double[] ratioTargetSize(boolean widthDriven, double newW, double newH,
                                    double chromeW, double chromeH, double ratio,
                                    double availW, double availH,
                                    double minW, double minH) {
        if (widthDriven) {
            double h = (newW - chromeW) / ratio + chromeH;
            h = Math.min(h, availH);
            h = Math.max(h, minH);
            return new double[]{newW, h};
        }
        double w = (newH - chromeH) * ratio + chromeW;
        w = Math.min(w, availW);
        w = Math.max(w, minW);
        return new double[]{w, newH};
    }

    /** 首帧确认后窗口贴合画面比例（一次）：宽取当前与屏幕/比例上限的较小者，同步旋转锚点。
     *  比例基准=画面区（screenHolder 实际尺寸），chrome=窗口-画面区（含工具条列）。 */
    private void fitWindowToRatio() {
        double r = videoRatio;
        if (r <= 0 || windowClosed || screenHolder == null
                || screenHolder.getWidth() <= 0 || screenHolder.getHeight() <= 0) {
            return;
        }
        var screen = javafx.stage.Screen.getPrimary().getVisualBounds();
        double availW = screen.getWidth() - 60;
        double availH = screen.getHeight() - 60;
        double chromeW = stage.getWidth() - screenHolder.getWidth();
        double chromeH = stage.getHeight() - screenHolder.getHeight();
        double w = Math.min(stage.getWidth(), availW);
        double maxWByH = (availH - chromeH) * r + chromeW;
        w = Math.min(w, maxWByH);
        w = Math.max(w, stage.getMinWidth());
        double h = (w - chromeW) / r + chromeH;
        h = Math.min(h, availH);
        h = Math.max(h, stage.getMinHeight());
        stage.setWidth(w);
        stage.setHeight(h);
        // chrome 缓存（布局稳定值）：listener 拖拽联动用，杜绝「新 stage 值 - 旧画面值」污染
        chromeWCached = chromeW;
        chromeHCached = chromeH;
        // 旋转锚点同步为「比例匹配」尺寸：交换后天然匹配横向画面，杜绝漂移
        rotateAnchorW = w;
        rotateAnchorH = h;
        log.info("window fit to video ratio {}: {}x{} (anchors {}/{})",
                String.format("%.3f", r),
                Math.round(w), Math.round(h),
                Math.round(rotateAnchorW), Math.round(rotateAnchorH));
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

    /** 设备剪贴板推送 → 置宿主系统剪贴板（可直接 ⌘V 粘贴）。实现方线程调用，切 FX。 */
    private void onDeviceClipboard(String text) {
        javafx.application.Platform.runLater(() -> {
            if (text == null || text.isEmpty()) {
                return;
            }
            var content = new javafx.scene.input.ClipboardContent();
            content.putString(text);
            javafx.scene.input.Clipboard.getSystemClipboard().setContent(content);
            statusBar.setText("已同步设备剪贴板（" + text.length()
                    + " 字符），可直接 ⌘V 粘贴");
            com.hnscrcpy.ui.UiLog.info("[" + device.serial() + "] 设备剪贴板已同步到电脑（"
                    + text.length() + " 字符）");
        });
    }

    private void onPaste() {
        if (session == null) {
            return;
        }
        var cb = javafx.scene.input.Clipboard.getSystemClipboard();
        String text = cb == null ? null : cb.getString();
        if (text == null || text.isEmpty()) {
            statusBar.setText("剪贴板没有可粘贴的文本");
            return;
        }
        session.textInjector().injectNow(text);
        statusBar.setText("已发送 " + text.length() + " 个字符到设备输入框（最后点击处）");
    }

    /** 中文/长文本输入对话框：真实 TextArea 完整支持输入法与粘贴，回车整段注入。 */
    private void onTextInput() {
        if (session == null) {
            return;
        }
        javafx.stage.Stage dialog = new javafx.stage.Stage();
        dialog.initOwner(stage);
        dialog.setTitle("输入文本到手机");

        var area = new javafx.scene.control.TextArea();
        area.setPromptText("输入文本（完整支持中文输入法 / ⌘V 粘贴）\n回车发送 · Shift+回车换行");
        area.setWrapText(true);
        area.setPrefRowCount(4);

        var hint = new Label("发送后文本将注入手机当前输入框（最后点击处）");
        hint.setTextFill(STATUS_FG);
        hint.setPadding(new Insets(4, 0, 0, 0));

        var send = new javafx.scene.control.Button("发送到手机");
        send.setDefaultButton(true);
        send.setOnAction(e -> {
            String text = area.getText();
            if (text.isEmpty()) {
                return;
            }
            session.textInjector().injectNow(text);
            statusBar.setText("已发送 " + text.length() + " 个字符到设备输入框（最后点击处）");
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
        var scene = new javafx.scene.Scene(root, 420, 220);
        dialog.setScene(scene);
        dialog.show();
        area.requestFocus();
    }

    private void onToggleTop() {
        alwaysOnTop = !alwaysOnTop;
        stage.setAlwaysOnTop(alwaysOnTop);
        // 状态栏提示是即时的（会被每秒 FPS 统计覆盖）；持久状态见菜单「窗口置顶」的 ✓ 标记
        statusBar.setText(alwaysOnTop ? "窗口已置顶：始终显示在其他窗口上方" : "已取消置顶");
    }

    private void onScreenshot() {
        if (session == null) {
            return;
        }
        session.controlExecutor().execute(() -> {
            String msg;
            try {
                var path = session.saveScreenshot();
                msg = "截图已保存: " + path;
            } catch (Exception ex) {
                msg = "截图失败: " + ex.getMessage();
            }
            String finalMsg = msg;
            javafx.application.Platform.runLater(() -> statusBar.setText(finalMsg));
        });
    }

    private void onAbout() {
        Alert alert = new Alert(Alert.AlertType.INFORMATION);
        alert.setTitle("关于 hnscrcpy");
        alert.setHeaderText("hnscrcpy v" + com.hnscrcpy.App.VERSION);
        // displayName 已包含序列号，不再重复拼接
        String deviceText = device != null ? device.displayName() : "未连接";
        alert.setContentText("鸿蒙 NEXT 投屏远控工具\n设备: " + deviceText
                + "\n\n视频源: hosScrcpy H.264 流 · avcodec 直解渲染"
                + "\n\n作者: 微信公众号「他晓」\nGitHub: https://github.com/taxiao213"
                + "\n邮箱: yin13753884368@163.com");
        alert.initOwner(stage);
        // 弹窗样式与主窗口一致（默认 Modena 蓝按钮与整体风格不搭）
        var pane = alert.getDialogPane();
        pane.getStyleClass().add("about-dialog");
        pane.getStylesheets().add(toolbarStylesheetUrl());
        alert.showAndWait();
    }

    /**
     * 工具条样式表的 data: URL；包可见便于离屏快照验证。
     */
    static String toolbarStylesheetUrl() {
        return UiStyles.dataUrl(toolbarCss());
    }

    /** 工具条 + 菜单样式（深色玻璃拟态——投屏窗口保持深色，与浅色控制中心分工）；包可见便于离屏快照验证。 */
    static String toolbarCss() {
        return """
                .tool-pill {
                    -fx-background-color: rgba(24, 28, 36, 0.88);
                    -fx-background-radius: 18;
                    -fx-border-color: rgba(255, 255, 255, 0.10);
                    -fx-border-radius: 18;
                    -fx-padding: 5 7 5 7;
                    -fx-effect: dropshadow(gaussian, rgba(0,0,0,0.55), 16, 0, 0, 4);
                }
                .tool-btn {
                    -fx-background-color: transparent;
                    -fx-background-radius: 9;
                    -fx-cursor: hand;
                    -fx-padding: 6;
                }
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
                .menu-check { -fx-text-fill: #34d399; -fx-font-size: 13;
                             -fx-font-family: "PingFang SC Semibold"; -fx-font-weight: normal; }
                .menu-sep { -fx-background-color: rgba(255, 255, 255, 0.10); }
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
        windowClosed = true;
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
    }
}
