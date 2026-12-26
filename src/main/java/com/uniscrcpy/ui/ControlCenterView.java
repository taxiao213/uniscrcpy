package com.uniscrcpy.ui;

import com.uniscrcpy.adapter.BatchDirectOps;
import com.uniscrcpy.adapter.DeviceCaps;
import com.uniscrcpy.adapter.Platform;
import com.uniscrcpy.adapter.VideoConfig;
import com.uniscrcpy.util.I18n;
import com.uniscrcpy.core.session.MirrorSession;
import com.uniscrcpy.core.session.SessionManager;
import com.uniscrcpy.device.DeviceInfo;
import com.uniscrcpy.ui.UiLog.Entry;
import javafx.animation.KeyFrame;
import javafx.animation.Timeline;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.Node;
import javafx.scene.control.Button;
import javafx.scene.control.ComboBox;
import javafx.scene.control.ContextMenu;
import javafx.scene.control.Label;
import javafx.scene.control.MenuItem;
import javafx.scene.control.ScrollPane;
import javafx.scene.control.Separator;
import javafx.scene.control.Slider;
import javafx.scene.control.TextField;
import javafx.scene.control.ToggleButton;
import javafx.scene.control.ToggleGroup;
import javafx.scene.control.Tooltip;
import javafx.scene.layout.BorderPane;
import javafx.scene.layout.ColumnConstraints;
import javafx.scene.layout.FlowPane;
import javafx.scene.layout.GridPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Pane;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.StackPane;
import javafx.scene.layout.VBox;
import javafx.scene.paint.Color;
import javafx.scene.text.Text;
import javafx.scene.text.TextFlow;
import javafx.util.Duration;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.BiFunction;
import java.util.function.Consumer;

import static com.uniscrcpy.util.I18n.t;

/**
 * 控制中心主窗口视图（设计稿 design/ui-mockup-v1.html v4 的 JavaFX 实现）：
 * 设备卡片按平台分组（卡片/紧凑列表双视图、分组折叠、平台筛选、搜索）+
 * 右栏（无线连接 / 投屏参数 / 批量控制 / 运行日志）+ 状态栏。
 *
 * <p>样式来自 css/unified-theme.css；功能按钮按平台能力矩阵（DeviceCaps）裁剪；
 * 批量控制作用于当前全部活跃会话（SessionManager）。</p>
 *
 * @Author: taxiao
 * WeChat：他晓
 * Github: https://github.com/taxiao213
 */
public final class ControlCenterView {

    private static final String WEB_TXT = "#000000";
    private static final String WEB_TXT2 = "#515154";
    private static final String WEB_TXT3 = "#8E8E93";
    private static final String WEB_ACCENT = "#0A84FF";
    private static final String WEB_ANDROID = "#34C759";
    private static final String WEB_HARMONY = "#0E7DB8";
    private static final String WEB_IOS = "#8E8E93";
    /** 分组折叠箭头 path（feather chevron，互为 90° 旋转对称）；折叠态切 content 不旋转。 */
    private static final String CHEV_DOWN = "M6 9l6 6 6-6";
    private static final String CHEV_RIGHT = "M9 18l6-6-6-6";
    /** 设备卡片固定尺寸：容器内按 320px 流式排列，自动多列/换行多行。 */
    private static final double CARD_WIDTH = 320;
    private static final double CARD_HEIGHT = 152;

    /**
     * 无线地址校验（自 MainView 移植，纯静态便于单测）。
     * 返回 i18n 资源键（调用方 t() 翻译），null=合法。
     */
    public static String validateAddr(String addr) {
        if (addr == null || addr.isBlank()) {
            return "cc.addrEmpty";
        }
        int idx = addr.lastIndexOf(':');
        if (idx <= 0 || idx == addr.length() - 1) {
            return "cc.addrFormat";
        }
        String host = addr.substring(0, idx);
        String port = addr.substring(idx + 1);
        if (host.isBlank() || host.contains(" ") || !host.matches("[A-Za-z0-9.\\-]+")) {
            return "cc.addrHostBad";
        }
        if (!port.matches("\\d{1,5}") || Integer.parseInt(port) < 1
                || Integer.parseInt(port) > 65535) {
            return "cc.addrPortBad";
        }
        return null;
    }

    private final Consumer<DeviceInfo> onDeviceSelected;
    private final BiFunction<String, Platform, String> connectWireless;
    private final BiFunction<String, Platform, String> disconnectWireless;
    private final Consumer<String> onCloseSessions;
    private final Consumer<String> onFocusSessions;
    private final Consumer<DeviceInfo> onPushFile;
    private final Consumer<DeviceInfo> onInstallApk;
    private final Runnable onStopAllSessions;
    private final Consumer<DeviceInfo> onUsbToWireless;
    private final SessionManager sessions;
    private final com.uniscrcpy.util.AppConfig config;

    private final BorderPane root = new BorderPane();
    private final VBox groupsBox = new VBox(4);
    private final VBox logBox = new VBox(2);
    private final FlowPane batchChips = new FlowPane(6, 6);
    /** 批量动作按钮（无目标会话时置灰）。 */
    private List<Button> batchButtons = List.of();
    private final TextField searchField = new TextField();
    private final TextField wirelessField = new TextField();
    private final Label wirelessResult = new Label();
    private final Label batchHint = new Label();
    private final Label devCounts = new Label();
    private final Label statusCounts = new Label();
    private final Label statusTools = new Label();
    private final ToggleGroup chipGroup = new ToggleGroup();
    private final ToggleGroup viewGroup = new ToggleGroup();
    private final ToggleGroup platGroup = new ToggleGroup();
    private final ToggleGroup langGroup = new ToggleGroup();
    /** 一次性构建的静态文案刷新钩子（切换语言时全部重执行；动态区走 refreshDevices 等既有重建路径）。 */
    private final List<Runnable> langHooks = new ArrayList<>();
    /** 工具状态缓存（setToolStatus 记入；切语言时重渲染状态栏与 tooltip）。 */
    private boolean toolAdb, toolHdc, toolServer;
    private boolean toolStatusSet;
    private javafx.scene.control.ToggleButton multiOpenToggle;
    private final ComboBox<String> resolutionBox = new ComboBox<>();
    private final Slider bitRateSlider = new Slider(2, 40, 30);
    private final Label bitRateValue = new Label("30 Mbps");
    private final ComboBox<String> fpsBox = new ComboBox<>();

    private volatile String filter = "all";
    private volatile boolean listMode;
    private final Map<Platform, Boolean> folded = new LinkedHashMap<>();
    private final Map<Platform, Pane> chevPanes = new LinkedHashMap<>();
    private final Map<Platform, VBox> rowBoxes = new LinkedHashMap<>();
    private volatile List<DeviceInfo> devices = List.of();
    /** 本次运行内「设备侧无画面」实测结论（事件驱动：无画面判定加入/首帧确认移除；
     *  设备离线自动修剪，重插/重启归零——不跨会话持久）。 */
    private final java.util.Set<String> noVideoVerdicts =
            java.util.concurrent.ConcurrentHashMap.newKeySet();
    /** 列表重建去重快照：内容未变则跳过整树重建（3s 定时刷新不再每轮清空重挂）。 */
    private volatile String listSnapshot = "";
    /** 当前展开的设备操作弹窗：展开期间挂起重建（重建会替换 owner 节点把弹窗收走）。 */
    private ContextMenu openDeviceMenu;
    /** 批量控制勾选集（serial；空 = 作用于全部活跃会话）。 */
    private final java.util.Set<String> selectedSerials = new java.util.HashSet<>();

    public ControlCenterView(Consumer<DeviceInfo> onDeviceSelected,
                             BiFunction<String, Platform, String> connectWireless,
                             BiFunction<String, Platform, String> disconnectWireless,
                             Consumer<String> onCloseSessions,
                             Consumer<String> onFocusSessions,
                             Consumer<DeviceInfo> onPushFile,
                             Consumer<DeviceInfo> onInstallApk,
                             Runnable onStopAllSessions,
                             Consumer<DeviceInfo> onUsbToWireless,
                             SessionManager sessions,
                             com.uniscrcpy.util.AppConfig config) {
        this.onDeviceSelected = onDeviceSelected;
        this.connectWireless = connectWireless;
        this.disconnectWireless = disconnectWireless;
        this.onCloseSessions = onCloseSessions;
        this.onFocusSessions = onFocusSessions;
        this.onPushFile = onPushFile;
        this.onInstallApk = onInstallApk;
        this.onStopAllSessions = onStopAllSessions;
        this.onUsbToWireless = onUsbToWireless;
        this.sessions = sessions;
        this.config = config;

        build();
        refreshDevices(); // 初始渲染空分组（监视器仅在列表变化时回调）
        Timeline logTimer = new Timeline(new KeyFrame(Duration.seconds(1.5), e -> refreshLog()));
        logTimer.setCycleCount(Timeline.INDEFINITE);
        logTimer.play();
        Timeline sessionTimer = new Timeline(new KeyFrame(Duration.seconds(3), e -> refreshLive()));
        sessionTimer.setCycleCount(Timeline.INDEFINITE);
        sessionTimer.play();
    }

    public Region getRoot() {
        return root;
    }

    // ================= 多语言（中英切换） =================

    private void onLang(Runnable r) {
        langHooks.add(r);
    }

    /** 按 key 创建 Label（切语言自动刷新）。动态内容处仍走 label(t(key, args), …)。 */
    private Label labelKey(String key, String... classes) {
        Label l = label(t(key), classes);
        onLang(() -> l.setText(t(key)));
        return l;
    }

    private Tooltip tipOf(String key, Object... args) {
        Tooltip tp = new Tooltip(t(key, args));
        onLang(() -> tp.setText(t(key, args)));
        return tp;
    }

    private Button primaryBtnKey(String key, String icon) {
        Button b = primaryBtn(t(key), icon);
        onLang(() -> b.setText(t(key)));
        return b;
    }

    private Button ghostBtnKey(String key, String icon, String extraClass) {
        Button b = ghostBtn(t(key), icon, extraClass);
        onLang(() -> b.setText(t(key)));
        return b;
    }

    private ToggleButton segToggleKey(String icon, String key, ToggleGroup tg, boolean selected) {
        ToggleButton b = segToggle(icon, t(key), tg, selected);
        onLang(() -> b.setText(t(key)));
        return b;
    }

    /** 面板头（标题 + 右侧 hint 均按 key 绑定，null=无 hint）。 */
    private VBox panelKey(String icon, String titleKey, String hintKey) {
        return panel(icon, labelKey(titleKey, "panel-title"),
                hintKey == null ? null : labelKey(hintKey, "panel-hint"));
    }

    private HBox paramRowKey(String nameKey, Node control) {
        HBox row = new HBox(10);
        row.setAlignment(Pos.CENTER_LEFT);
        Label l = labelKey(nameKey, "muted");
        Region grow = new Region();
        HBox.setHgrow(grow, Priority.ALWAYS);
        row.getChildren().addAll(l, grow, control);
        return row;
    }

    /** 语言切换（右上角分段）：全局生效——静态文案走刷新钩子，动态区强制重建。 */
    private void switchLanguage(I18n.Lang lang) {
        if (lang == I18n.lang()) {
            return;
        }
        I18n.setLang(lang);
        config.setLanguage(lang);
        config.save();
        for (Runnable hook : langHooks) {
            hook.run();
        }
        listSnapshot = ""; // 设备卡片区绕过快照去重，立即按新文案重建
        refreshDevices();
    }

    // ================= 骨架 =================

    private void build() {
        root.getStyleClass().add("app-bg");
        root.setTop(buildToolbar());

        VBox devColumn = new VBox(6, buildDevTools(), groupsBox);
        devColumn.setPadding(new Insets(14, 16, 14, 16));
        ScrollPane devScroll = wrap(devColumn);
        HBox.setHgrow(devScroll, Priority.ALWAYS);

        VBox side = buildSide();
        side.setPrefWidth(340);
        side.setMinWidth(340);
        side.setBorder(new javafx.scene.layout.Border(new javafx.scene.layout.BorderStroke(
                Color.web("#E5E5EA"), javafx.scene.layout.BorderStrokeStyle.SOLID,
                null, new javafx.scene.layout.BorderWidths(0, 0, 0, 1))));
        ScrollPane sideScroll = wrap(side);
        sideScroll.setPrefWidth(340);
        sideScroll.setMinWidth(340);

        HBox body = new HBox(devScroll, sideScroll);
        root.setCenter(body);
        root.setBottom(buildStatusbar());
    }

    private ScrollPane wrap(Node content) {
        ScrollPane sp = new ScrollPane(content);
        sp.setFitToWidth(true);
        sp.setHbarPolicy(ScrollPane.ScrollBarPolicy.NEVER);
        sp.getStyleClass().add("surface");
        return sp;
    }

    // ================= 工具栏 =================

    private HBox buildToolbar() {
        HBox box = new HBox(10);
        box.getStyleClass().add("main-toolbar");
        box.setAlignment(Pos.CENTER_LEFT);

        HBox search = new HBox(8);
        search.getStyleClass().add("search-pill");
        search.setAlignment(Pos.CENTER_LEFT);
        search.setPrefWidth(220);
        search.getChildren().add(Icons.icon("search", 14, WEB_TXT3));
        searchField.setPromptText(t("cc.searchPrompt"));
        onLang(() -> searchField.setPromptText(t("cc.searchPrompt")));
        search.getChildren().add(searchField);
        searchField.textProperty().addListener((o, ov, nv) -> refreshDevices());
        box.getChildren().add(search);

        String[][] chips = {{"all", "cc.chipAll"}, {"android", "Android"},
                {"harmony", "HarmonyOS"}, {"ios", "iOS"}};
        for (int i = 0; i < chips.length; i++) {
            ToggleButton c = new ToggleButton(chips[i][1].startsWith("cc.")
                    ? t(chips[i][1]) : chips[i][1]);
            if (chips[i][1].startsWith("cc.")) {
                final String ck = chips[i][1];
                onLang(() -> c.setText(t(ck)));
            }
            c.getStyleClass().add("chip");
            c.setToggleGroup(chipGroup);
            c.setSelected(i == 0);
            String key = chips[i][0];
            c.setOnAction(e -> {
                filter = key;
                refreshDevices();
            });
            box.getChildren().add(c);
        }

        Region grow = new Region();
        HBox.setHgrow(grow, Priority.ALWAYS);
        Button wireless = ghostBtnKey("cc.btnWireless", "wifi", "accent");
        wireless.setOnAction(e -> wirelessField.requestFocus());
        Button refresh = ghostBtnKey("cc.btnRefresh", "refresh", "");
        refresh.setOnAction(e -> UiLog.info(t("log.cc.manualRefresh")));
        Button batch = primaryBtnKey("cc.btnBatchMirror", "monitor");
        batch.setOnAction(e -> openAllIdleDevices());
        box.getChildren().addAll(grow, wireless, refresh, batch, buildLangSwitch());
        return box;
    }

    /**
     * 右上角语言切换（中 / EN 分段，复用现有 seg 样式，2026-12-16 用户需求——
     * 控制中心唯一允许的界面增量，其余一律不改）。语言持久化在 AppConfig，
     * 投屏窗口经 I18n 监听器立即跟随。
     */
    private HBox buildLangSwitch() {
        HBox seg = new HBox();
        seg.getStyleClass().add("seg");
        // 与左侧 .btn 按钮等高（5 内边距+12px 字+1 边框 ≈ 28px 总高=2 轨道+24 段落）、
        // 文字垂直居中：仅此分段内联覆盖，不动共享 css（卡片/列表等分段不受影响）
        seg.setStyle("-fx-alignment: center;");
        for (I18n.Lang lang : I18n.Lang.values()) {
            ToggleButton b = new ToggleButton(lang == I18n.Lang.ZH ? "中" : "EN");
            b.setContentDisplay(javafx.scene.control.ContentDisplay.CENTER);
            b.setStyle("-fx-padding: 4 10 4 10; -fx-font-size: 12px;");
            b.setToggleGroup(langGroup);
            b.setSelected(lang == I18n.lang());
            b.setOnAction(e -> switchLanguage(lang));
            seg.getChildren().add(b);
        }
        applySegEnds(seg);
        return seg;
    }

    /** 一键批量投屏：对每台空闲设备发起会话（跨平台）。 */
    private void openAllIdleDevices() {
        int opened = 0;
        for (DeviceInfo d : devices) {
            if (sessions.countBy(d.platform(), d.serial()) == 0) {
                onDeviceSelected.accept(d);
                opened++;
            }
        }
        UiLog.info(opened > 0 ? t("log.cc.batchOpened", opened) : t("log.cc.noIdle"));
    }

    // ================= 设备区 =================

    private HBox buildDevTools() {
        HBox box = new HBox(10);
        box.setPadding(new Insets(0, 0, 10, 0));
        box.setAlignment(Pos.CENTER_LEFT);
        devCounts.getStyleClass().add("muted");
        box.getChildren().add(devCounts);
        Label stat = labelKey("cc.listHint", "faint");
        Region grow = new Region();
        HBox.setHgrow(grow, Priority.ALWAYS);
        HBox right = new HBox(stat);
        right.setAlignment(Pos.CENTER_RIGHT);
        HBox.setHgrow(right, Priority.ALWAYS);

        ToggleButton cards = segToggleKey("recents", "cc.viewCards", viewGroup, true);
        ToggleButton list = segToggleKey("list", "cc.viewList", viewGroup, false);
        cards.setOnAction(e -> {
            listMode = false;
            refreshDevices();
        });
        list.setOnAction(e -> {
            listMode = true;
            refreshDevices();
        });
        HBox seg = new HBox(cards, list);
        seg.getStyleClass().add("seg");
        applySegEnds(seg);
        box.getChildren().addAll(grow, right, seg);
        return box;
    }

    private ToggleButton segToggle(String icon, String text, ToggleGroup tg, boolean selected) {
        ToggleButton b = new ToggleButton(text);
        b.setToggleGroup(tg);
        b.setSelected(selected);
        if (icon != null) {
            b.setGraphic(Icons.icon(icon, 12, WEB_TXT2));
            b.setGraphicTextGap(5);
        }
        return b;
    }

    private static void applySegEnds(HBox seg) {
        List<Node> kids = seg.getChildren();
        if (kids.isEmpty()) {
            return;
        }
        kids.get(0).getStyleClass().add("seg-first");
        kids.get(kids.size() - 1).getStyleClass().add("seg-last");
    }

    // ---- 设备列表重建（筛选 + 分组 + 卡片/列表） ----

    public void setDevices(List<DeviceInfo> devices) {
        this.devices = List.copyOf(devices);
        if (javafx.application.Platform.isFxApplicationThread()) {
            refreshDevices();
        } else {
            javafx.application.Platform.runLater(this::refreshDevices);
        }
    }

    private void refreshDevices() {
        String q = searchField.getText() == null ? "" : searchField.getText().trim().toLowerCase();
        // 修剪已离线设备的实测结论（重插/重启即重测，不按 serial 跨会话持久）
        noVideoVerdicts.removeIf(sn -> devices.stream().noneMatch(d -> d.serial().equals(sn)));
        StringBuilder snapBuf = new StringBuilder();
        for (DeviceInfo d : devices) {
            snapBuf.append(d.serial()).append('\u0001').append(d.state()).append('\u0001')
                    .append((int) sessions.countBy(d.platform(), d.serial())).append('\u0001')
                    .append(noVideoVerdicts.contains(d.serial())).append('\u0002');
        }
        snapBuf.append(filter).append('\u0001').append(q).append('\u0001').append(listMode)
                .append('\u0001').append(folded).append('\u0001').append(selectedSerials);
        String snap = snapBuf.toString();
        if (snap.equals(listSnapshot) && !groupsBox.getChildren().isEmpty()) {
            return;
        }
        // 有弹窗展开时挂起重建；弹窗关闭回调会立即补刷（在此期间 UI 最多滞后一轮）
        if (openDeviceMenu != null && openDeviceMenu.isShowing()) {
            return;
        }
        listSnapshot = snap;
        groupsBox.getChildren().clear();
        chevPanes.clear();
        rowBoxes.clear();

        Map<Platform, List<DeviceInfo>> byPlatform = new LinkedHashMap<>();
        int live = 0;
        for (DeviceInfo d : devices) {
            if (!platformMatches(d.platform()) || !searchMatches(d, q)) {
                continue;
            }
            byPlatform.computeIfAbsent(d.platform(), k -> new ArrayList<>()).add(d);
            live += sessions.countBy(d.platform(), d.serial());
        }
        devCounts.setText(t("cc.onlineMirroring", devices.size(), live));

        addGroup(Platform.HARMONY, byPlatform.getOrDefault(Platform.HARMONY, List.of()),
                "HarmonyOS NEXT");
        addGroup(Platform.ANDROID, byPlatform.getOrDefault(Platform.ANDROID, List.of()),
                "Android");
        addIosGroup(byPlatform.getOrDefault(Platform.IOS, List.of()));

        refreshBatchChips();
    }

    private boolean platformMatches(Platform p) {
        return filter.equals("all") || filter.equals(p.name().toLowerCase());
    }

    private boolean searchMatches(DeviceInfo d, String q) {
        return q.isEmpty() || (d.model() + " " + d.serial()).toLowerCase().contains(q);
    }

    private void addGroup(Platform platform, List<DeviceInfo> devs, String title) {
        boolean foldedNow = Boolean.TRUE.equals(folded.get(platform));
        HBox head = groupHead(platform, title, devs.size(), foldedNow);
        VBox cardBox = new VBox();
        VBox rowBox = new VBox(6);
        rowBox.setVisible(false);
        rowBox.setManaged(false);

        if (!devs.isEmpty()) {
            // 固定宽度卡片流式布局：容器变宽自动多列、变窄换行成多行（替代固定 3 列拉伸）
            FlowPane grid = new FlowPane(10, 10);
            grid.getStyleClass().add("card-flow");
            grid.setMaxWidth(Double.MAX_VALUE);
            for (DeviceInfo d : devs) {
                grid.getChildren().add(deviceCard(d));
                rowBox.getChildren().add(deviceRow(d));
            }
            cardBox.getChildren().add(grid);
        }

        VBox group = new VBox(6, head, cardBox, rowBox);
        group.setPadding(new Insets(0, 0, 12, 0));
        head.setOnMouseClicked(e -> {
            boolean show = !cardBox.isVisible();
            cardBox.setVisible(show);
            cardBox.setManaged(show);
            rowBox.setVisible(show && listMode);
            rowBox.setManaged(rowBox.isVisible());
            folded.put(platform, !show);
            Node chev = chevPanes.get(platform).getChildren().isEmpty()
                    ? null : chevPanes.get(platform).getChildren().get(0);
            if (chev instanceof javafx.scene.shape.SVGPath svg) {
                svg.setContent(show ? CHEV_DOWN : CHEV_RIGHT);
            }
        });

        // 视图模式（卡片/列表）与折叠态在重建时一并应用。此前 listMode 只在点击
        // 折叠头时生效，导致切换到列表后任何整树重建（定时刷新/搜索）都回落成卡片。
        boolean showCards = !foldedNow && !listMode;
        boolean showRows = !foldedNow && listMode;
        cardBox.setVisible(showCards);
        cardBox.setManaged(showCards);
        rowBox.setVisible(showRows);
        rowBox.setManaged(showRows);
        if (foldedNow) {
            Node chev = chevPanes.get(platform).getChildren().isEmpty()
                    ? null : chevPanes.get(platform).getChildren().get(0);
            if (chev instanceof javafx.scene.shape.SVGPath svg) {
                svg.setContent(CHEV_RIGHT);
            }
        }
        groupsBox.getChildren().add(group);
    }

    private HBox groupHead(Platform platform, String title, int count, boolean foldedNow) {
        HBox head = new HBox(8);
        head.setAlignment(Pos.CENTER_LEFT);
        Pane chev = Icons.icon("chev", 13, WEB_TXT3);
        chevPanes.put(platform, chev);
        Node chevPath = chev.getChildren().isEmpty() ? null : chev.getChildren().get(0);
        if (chevPath instanceof javafx.scene.shape.SVGPath svg && foldedNow) {
            svg.setContent(CHEV_RIGHT);
        }
        // 固定格子容器：折叠态直接切右向箭头 path（与下向 90° 对称），工厂归一化
        // 天然居中——不再用 setRotate（pivot 是原始几何中心≠视觉墨迹中心，会跑偏）
        StackPane chevCell = new StackPane(chev);
        chevCell.setMinSize(16, 16);
        chevCell.setPrefSize(16, 16);
        chevCell.setMaxSize(16, 16);
        Pane dot = coloredDot(platformColor(platform));
        head.getChildren().addAll(chevCell, dot, label(title, "muted", "group-title"),
                label(t("cc.groupOnline", count), "faint"));
        head.setPadding(new Insets(2, 0, 2, 0));
        head.setCursor(javafx.scene.Cursor.HAND);
        return head;
    }

    /**
     * iOS 分组。设备发现两条路径：
     *
     * <ul>
     *   <li><b>主通道（USB CoreDevice）</b>：插 USB + 开发者模式 + 信任 → uniscrcpy 自动探测
     *       go-ios tunnel（投屏）+ iphone-control daemon（远控），零签名、全功能。</li>
     *   <li><b>备用通道（WiFi AirPlay）</b>：iPhone 下拉控制中心 → 屏幕镜像 → 选 uniscrcpy 接收端
     *       → mDNS 自动发现 → ViewOnly 只读投屏（无远控）。</li>
     * </ul>
     *
     * 有设备时渲染正常卡片（同 Android/Harmony）；无设备时渲染引导卡。
     */
    private void addIosGroup(List<DeviceInfo> iosDevices) {
        boolean foldedNow = Boolean.TRUE.equals(folded.get(Platform.IOS));
        HBox head = groupHead(Platform.IOS, "iOS", iosDevices.size(), foldedNow);
        VBox cardBox = new VBox();
        VBox rowBox = new VBox(6);
        rowBox.setVisible(false);
        rowBox.setManaged(false);

        if (!iosDevices.isEmpty()) {
            FlowPane grid = new FlowPane(10, 10);
            grid.getStyleClass().add("card-flow");
            grid.setMaxWidth(Double.MAX_VALUE);
            for (DeviceInfo d : iosDevices) {
                grid.getChildren().add(deviceCard(d));
                rowBox.getChildren().add(deviceRow(d));
            }
            cardBox.getChildren().add(grid);
        } else {
            HBox guide = new HBox(10);
            guide.setPadding(new Insets(14, 16, 14, 16));
            guide.getStyleClass().addAll("card", "dashed");

            // 主通道（USB CoreDevice，推荐）——三行简明文案（用户定稿 2026-12-04；
            // 英文版用 iOS 真机实际菜单名，卡片随 refreshDevices 重建取当前语言）
            VBox main = new VBox(4,
                    label(t("cc.iosGuide1"), "dev-sub"),
                    label(t("cc.iosGuide2"), "dev-sub"),
                    label(t("cc.iosGuide3"), "dev-sub"));
            // 精简卡片（2026-12-04 用户定稿）：只留标题 + ①②③ 三步，
            // 删除「推荐：USB CoreDevice 通道」「— 或 —」「备用：WiFi AirPlay」三行
            guide.getChildren().addAll(
                    Icons.icon("apple", 22, WEB_IOS),
                    new VBox(4,
                            label(t("cc.iosReady"), "dev-name"),
                            main));
            cardBox.getChildren().add(guide);
        }

        VBox group = new VBox(6, head, cardBox, rowBox);
        group.setPadding(new Insets(0, 0, 12, 0));
        head.setOnMouseClicked(e -> {
            boolean show = !cardBox.isVisible();
            cardBox.setVisible(show);
            cardBox.setManaged(show);
            rowBox.setVisible(show && listMode);
            rowBox.setManaged(rowBox.isVisible());
            folded.put(Platform.IOS, !show);
            Node chev = chevPanes.get(Platform.IOS).getChildren().isEmpty()
                    ? null : chevPanes.get(Platform.IOS).getChildren().get(0);
            if (chev instanceof javafx.scene.shape.SVGPath svg) {
                svg.setContent(show ? CHEV_DOWN : CHEV_RIGHT);
            }
        });

        boolean showCards = !foldedNow && !listMode;
        boolean showRows = !foldedNow && listMode;
        cardBox.setVisible(showCards);
        cardBox.setManaged(showCards);
        rowBox.setVisible(showRows);
        rowBox.setManaged(showRows);
        if (foldedNow) {
            Node chev = chevPanes.get(Platform.IOS).getChildren().isEmpty()
                    ? null : chevPanes.get(Platform.IOS).getChildren().get(0);
            if (chev instanceof javafx.scene.shape.SVGPath svg) {
                svg.setContent(CHEV_RIGHT);
            }
        }
        groupsBox.getChildren().add(group);
    }

    // ---- 卡片 ----

    private Node deviceCard(DeviceInfo d) {
        int liveCount = (int) sessions.countBy(d.platform(), d.serial());
        boolean live = liveCount > 0;
        boolean wireless = isWireless(d);

        VBox card = new VBox(8);
        card.getStyleClass().add("card");
        if (live) {
            card.getStyleClass().add("live");
        }
        card.setPrefSize(CARD_WIDTH, CARD_HEIGHT);
        card.setMaxSize(CARD_WIDTH, CARD_HEIGHT);

        HBox top = new HBox(9);
        top.setAlignment(Pos.CENTER_LEFT);
        top.getChildren().addAll(
                Icons.icon(platformIcon(d.platform()), 18, platformColor(d.platform())),
                new VBox(2, copyableText(d.model().isBlank() ? d.serial() : d.model(), "dev-name"),
                        copyableText(linkType(d) + " · " + d.serial(), "dev-sub")));

        HBox meta = new HBox(6);
        meta.setAlignment(Pos.CENTER_LEFT);
        Label state;
        if (d.unauthorized()) {
            state = label(t("cc.badgeUnauthorized"), "badge", "badge-warn");
            state.setTooltip(new Tooltip(t("cc.tipAllowUsb")));
        } else {
            state = label(live ? t("cc.badgeLive", liveCount) : t("cc.badgeIdle"),
                    "badge", live ? "badge-live" : "badge-idle");
            if (live) {
                // 脉冲动画由 App 层统一挂（这里不加，保持视图无状态）
            }
        }
        meta.getChildren().add(state);
        if (noVideoVerdicts.contains(d.serial())) {
            Label noVideo = label(t("cc.tagNoVideo"), "tag", "tag-warn");
            noVideo.setTooltip(new Tooltip(t("cc.tipNoVideo")));
            meta.getChildren().add(noVideo);
        }
        DeviceCaps caps = capsFor(d);
        if (d.unauthorized()) {
            meta.getChildren().add(label(t("cc.tagAllowUsb"), "tag", "tag-warn"));
        } else {
            if (caps.audio()) {
                meta.getChildren().add(label(t("cc.tagAudio"), "tag"));
            } else if (d.platform() == Platform.ANDROID && d.sdkInt() > 0) {
                // 系统级限制：Android 10 及以下无音频捕获 API，如实标注
                meta.getChildren().add(label(t("cc.tagAudioNeed11"), "tag", "tag-warn"));
            }
            if (!caps.multiOpen()) {
                meta.getChildren().add(label(t("cc.tagSingleSession"), "tag"));
            }
        }

        HBox ops = new HBox(8);
        ops.setAlignment(Pos.CENTER_LEFT);
        if (d.unauthorized()) {
            Button p = primaryBtn(t("cc.btnAwaitAuth"), null);
            p.setDisable(true);
            p.setTooltip(new Tooltip(t("cc.tipAwaitAuth")));
            ops.getChildren().add(p);
        } else if (live && caps.multiOpen()) {
            Button p = primaryBtn(t("cc.btnNewWindow"), "plus");
            p.setTooltip(new Tooltip(t("cc.tipNewWindow")));
            p.setOnAction(e -> onDeviceSelected.accept(d));
            ops.getChildren().add(p);
        } else if (!live) {
            boolean noVideo = noVideoVerdicts.contains(d.serial());
            Button p = primaryBtn(noVideo ? t("cc.btnRetryMirror") : t("cc.btnMirror"),
                    "monitor");
            if (noVideo) {
                p.setTooltip(new Tooltip(t("cc.tipRetryNoVideo")));
            }
            p.setOnAction(e -> onDeviceSelected.accept(d));
            ops.getChildren().add(p);
        }
        if (live && !d.unauthorized()) {
            Button focus = ghostBtn(t("cc.btnFocus"), "pin", "");
            focus.setOnAction(e -> onFocusSessions.accept(d.serial()));
            ops.getChildren().add(focus);
        }
        if (wireless && !d.unauthorized()) {
            Button disconnect = ghostBtn(t("cc.btnDisconnect"), "x", "");
            disconnect.setTooltip(new Tooltip(t("cc.tipDisconnect")));
            disconnect.setOnAction(e -> disconnectWireless.apply(d.serial(), d.platform()));
            ops.getChildren().add(disconnect);
        }
        Region grow = new Region();
        HBox.setHgrow(grow, Priority.ALWAYS);
        ops.getChildren().addAll(grow, selectToggle(d, card), moreButton(d, live, wireless));

        card.getChildren().addAll(top, meta, ops);
        if (selectedSerials.contains(d.serial())) {
            card.getStyleClass().add("selected");
        }
        // 双击发起投屏已禁用（用户定稿 2026-12-02：三平台统一，只保留「投屏」按钮入口）
        card.setOnMouseClicked(e -> { });
        return card;
    }

    private ContextMenu deviceMenu(DeviceInfo d, boolean live, boolean wireless) {
        ContextMenu menu = new ContextMenu();
        MirrorSession session = live ? sessions.get(d.platform(), d.serial()) : null;
        if (live && session != null && session.caps().record()) {
            boolean recording = session.isRecording();
            MenuItem rec = menuItem("rec", t(recording ? "cc.menuRecStop" : "cc.menuRecStart"));
            rec.setOnAction(e -> {
                if (recording) {
                    java.nio.file.Path f = session.stopRecording();
                    if (f == null) {
                        UiLog.warn(t("log.cc.recDoneEmpty", d.serial()));
                    } else {
                        UiLog.info(t("log.cc.recDone", d.serial(), f));
                    }
                } else if (session.startRecording()) {
                    UiLog.info(t("log.cc.recStart", d.serial()));
                } else {
                    UiLog.warn(t("log.cc.recFail", d.serial()));
                }
            });
            menu.getItems().add(rec);
        }
        if (live) {
            MenuItem focus = menuItem("pin", t("cc.menuFocus"));
            focus.setOnAction(e -> onFocusSessions.accept(d.serial()));
            MenuItem close = menuItem("x", t("cc.menuEndSession"));
            close.setOnAction(e -> onCloseSessions.accept(d.serial()));
            menu.getItems().addAll(focus, close);
        }
        if (d.platform() == Platform.ANDROID && !d.unauthorized()) {
            MenuItem push = menuItem("file", t("cc.menuPushFile"));
            push.setOnAction(e -> onPushFile.accept(d));
            MenuItem apk = menuItem("install", t("cc.menuInstallApk"));
            apk.setOnAction(e -> onInstallApk.accept(d));
            menu.getItems().addAll(push, apk);
        }
        if (d.platform() == Platform.ANDROID && !d.unauthorized() && !wireless) {
            MenuItem usbWifi = menuItem("wifi", t("cc.menuUsbToWireless"));
            usbWifi.setOnAction(e -> onUsbToWireless.accept(d));
            menu.getItems().add(usbWifi);
        }
        if (wireless) {
            MenuItem disc = menuItem("wifi", t("cc.menuDiscWireless"));
            disc.setOnAction(e -> disconnectWireless.apply(d.serial(), d.platform()));
            menu.getItems().add(disc);
        }
        if (menu.getItems().isEmpty()) {
            MenuItem none = new MenuItem(t("cc.menuNone"));
            none.setDisable(true);
            menu.getItems().add(none);
        }
        return menu;
    }

    // ---- 卡片/列表共用操作件 ----

    /** 批量勾选开关（勾选后批量控制只作用于勾选设备；shape 勾选时加 .selected 外观类）。 */
    private ToggleButton selectToggle(DeviceInfo d, Region shape) {
        ToggleButton select = new ToggleButton();
        select.getStyleClass().addAll("btn", "btn-ghost");
        select.setGraphic(Icons.icon("check", 13, selectedSerials.contains(d.serial())
                ? WEB_ACCENT : WEB_TXT2));
        select.setContentDisplay(javafx.scene.control.ContentDisplay.GRAPHIC_ONLY);
        select.setTooltip(new Tooltip(t("cc.tipBatchCheck")));
        select.setSelected(selectedSerials.contains(d.serial()));
        if (shape != null && selectedSerials.contains(d.serial())) {
            shape.getStyleClass().add("selected");
        }
        select.setOnAction(e -> {
            if (select.isSelected()) {
                selectedSerials.add(d.serial());
                select.setGraphic(Icons.icon("check", 13, WEB_ACCENT));
                if (shape != null) {
                    shape.getStyleClass().add("selected");
                }
            } else {
                selectedSerials.remove(d.serial());
                select.setGraphic(Icons.icon("check", 13, WEB_TXT2));
                if (shape != null) {
                    shape.getStyleClass().remove("selected");
                }
            }
            refreshBatchChips();
        });
        return select;
    }

    /** 更多操作按钮（弹窗展开期挂起整树重建，防止弹窗被定时刷新收走）。 */
    private Button moreButton(DeviceInfo d, boolean live, boolean wireless) {
        Button more = iconBtn("more", t("cc.tipMore"));
        more.setOnAction(e -> {
            ContextMenu menu = deviceMenu(d, live, wireless);
            openDeviceMenu = menu;
            menu.setOnHidden(ev -> {
                if (openDeviceMenu == menu) {
                    openDeviceMenu = null;
                }
                listSnapshot = ""; // 展开期间被挂起的变更，关闭后立即补刷一轮
                refreshDevices();
            });
            menu.show(more, javafx.geometry.Side.BOTTOM, 0, 4);
        });
        return more;
    }

    private MenuItem menuItem(String icon, String text) {
        MenuItem mi = new MenuItem(text);
        mi.setGraphic(Icons.icon(icon, 13, WEB_TXT2));
        return mi;
    }

    private String platformIcon(Platform platform) {
        return switch (platform) {
            case ANDROID -> "android";
            case HARMONY -> "harmony";
            default -> "apple";
        };
    }

    private boolean isWireless(DeviceInfo d) {
        return d.serial().matches("\\d+\\.\\d+\\.\\d+\\.\\d+:\\d+");
    }

    private String linkType(DeviceInfo d) {
        return isWireless(d) ? "WLAN" : "USB";
    }

    /** 按设备实际能力取 caps（Android 按设备 SDK 门控音频，而非平台一刀切）。 */
    private DeviceCaps capsFor(DeviceInfo d) {
        return switch (d.platform()) {
            case ANDROID -> DeviceCaps.android(d.sdkInt());
            // iOS 卡片能力：用 iosNativeControl（multiOpen=true）→ 去掉「同设备单会话」标签、
            // live 时与 Android 一样出现「再开一窗」；实际多开会话数受 AppConfig.multiOpen 开关约束
            case IOS -> DeviceCaps.iosNativeControl();
            default -> DeviceCaps.harmony();
        };
    }

    // ---- 紧凑列表行 ----

    /** 紧凑列表行：操作集与卡片完全一致（勾选/更多菜单/重试投屏语义同源）。 */
    private Node deviceRow(DeviceInfo d) {
        int liveCount = (int) sessions.countBy(d.platform(), d.serial());
        boolean live = liveCount > 0;
        boolean wireless = isWireless(d);
        HBox row = new HBox(10);
        row.getStyleClass().add("drow");
        if (live) {
            row.getStyleClass().add("live");
        }
        row.setAlignment(Pos.CENTER_LEFT);
        row.setPrefHeight(44);
        row.setMaxHeight(44);
        TextField name = copyableText(d.model().isBlank() ? d.serial() : d.model(), "dev-name");
        name.setPrefWidth(104);
        name.setMinWidth(104);
        TextField addr = copyableText(d.serial(), "addr");
        addr.setMaxWidth(Double.MAX_VALUE);
        HBox.setHgrow(addr, Priority.ALWAYS);
        Label state = label(live ? t("cc.badgeLive", liveCount) : t("cc.badgeIdle"),
                "badge", live ? "badge-live" : "badge-idle");
        row.getChildren().addAll(coloredDot(platformColor(d.platform())), name, addr,
                label(linkType(d), "faint"), state);

        HBox ops = new HBox(6);
        ops.setAlignment(Pos.CENTER_RIGHT);
        if (d.unauthorized()) {
            Button p = primaryBtn(t("cc.btnAwaitAuth"), null);
            p.setDisable(true);
            p.setTooltip(new Tooltip(t("cc.tipAwaitAuth")));
            ops.getChildren().add(p);
        } else if (live && capsFor(d).multiOpen()) {
            Button p = primaryBtn(t("cc.btnNewWindow"), "plus");
            p.setTooltip(new Tooltip(t("cc.tipNewWindow")));
            p.setOnAction(e -> onDeviceSelected.accept(d));
            ops.getChildren().add(p);
        } else if (!live) {
            boolean noVideo = noVideoVerdicts.contains(d.serial());
            Button p = primaryBtn(noVideo ? t("cc.btnRetryMirror") : t("cc.btnMirror"),
                    "monitor");
            if (noVideo) {
                p.setTooltip(new Tooltip(t("cc.tipRetryNoVideo")));
            }
            p.setOnAction(e -> onDeviceSelected.accept(d));
            ops.getChildren().add(p);
        }
        if (live && !d.unauthorized()) {
            Button focus = ghostBtn(t("cc.btnFocus"), "pin", "");
            focus.setOnAction(e -> onFocusSessions.accept(d.serial()));
            ops.getChildren().add(focus);
        }
        if (wireless && !d.unauthorized()) {
            Button disc = ghostBtn(t("cc.btnDisconnect"), "x", "");
            disc.setTooltip(new Tooltip(t("cc.tipDisconnect")));
            disc.setOnAction(e -> disconnectWireless.apply(d.serial(), d.platform()));
            ops.getChildren().add(disc);
        }
        ops.getChildren().addAll(selectToggle(d, row), moreButton(d, live, wireless));
        row.getChildren().add(ops);
        return row;
    }

    // ================= 右栏 =================

    private VBox buildSide() {
        VBox side = new VBox(12);
        side.setPadding(new Insets(12));
        side.setFillWidth(true);
        side.getChildren().addAll(wirelessPanel(), paramsPanel(), batchPanel(), logPanel());
        return side;
    }

    private VBox panel(String icon, Label title, Label hint) {
        VBox p = new VBox(9);
        p.getStyleClass().add("panel");
        p.setPadding(new Insets(12, 14, 12, 14));
        HBox head = new HBox(7);
        head.setAlignment(Pos.CENTER_LEFT);
        head.getChildren().addAll(Icons.icon(icon, 14, WEB_ACCENT), title);
        if (hint != null) {
            Region grow = new Region();
            HBox.setHgrow(grow, Priority.ALWAYS);
            head.getChildren().addAll(grow, hint);
        }
        p.getChildren().add(head);
        return p;
    }

    private Button primaryBtn(String text, String icon) {
        Button b = new Button(text);
        b.getStyleClass().addAll("btn", "btn-primary");
        if (icon != null) {
            b.setGraphic(Icons.icon(icon, 14, Color.WHITE));
            b.setGraphicTextGap(6);
        }
        return b;
    }

    private Button ghostBtn(String text, String icon, String extraClass) {
        Button b = new Button(text);
        b.getStyleClass().addAll("btn", "btn-ghost");
        if (extraClass != null && !extraClass.isEmpty()) {
            b.getStyleClass().add(extraClass);
        }
        if (icon != null) {
            b.setGraphic(Icons.icon(icon, 14,
                    extraClass.contains("accent") ? WEB_ACCENT : WEB_TXT2));
            b.setGraphicTextGap(6);
        }
        return b;
    }

    private Button iconBtn(String icon, String tip) {
        Button b = new Button();
        b.getStyleClass().add("iconbtn");
        b.setGraphic(Icons.icon(icon, 15, WEB_TXT2));
        b.setContentDisplay(javafx.scene.control.ContentDisplay.GRAPHIC_ONLY);
        b.setTooltip(new Tooltip(tip));
        return b;
    }

    private Label label(String text, String... classes) {
        Label l = new Label(text);
        for (String c : classes) {
            l.getStyleClass().add(c);
        }
        return l;
    }

    /** 外观同标签但支持左键拖选 + ⌘C 复制的文本（TextField 伪装，样式见 .copyable）。 */
    private TextField copyableText(String text, String... classes) {
        TextField t = new TextField(text);
        t.setEditable(false);
        t.getStyleClass().add("copyable");
        // TextField 默认 prefColumnCount=12 会把长文本（IP:端口）截到约 12 字符宽，
        // 按内容长度放开，父容器再钳到卡片宽度内
        t.setPrefColumnCount(Math.max(8, text.length()));
        t.setAlignment(javafx.geometry.Pos.CENTER_LEFT);
        for (String c : classes) {
            t.getStyleClass().add(c);
        }
        return t;
    }

    private Pane coloredDot(String color) {
        Pane r = new Pane();
        r.setPrefSize(8, 8);
        r.setMaxSize(8, 8);
        r.setStyle("-fx-background-color: " + color + "; -fx-background-radius: 999;");
        return r;
    }

    private String platformColor(Platform platform) {
        return switch (platform) {
            case ANDROID -> WEB_ANDROID;
            case HARMONY -> WEB_HARMONY;
            default -> WEB_IOS;
        };
    }

    // ---- 无线连接面板 ----

    private VBox wirelessPanel() {
        VBox p = panelKey("wifi", "cc.panelConnect", "cc.panelConnectHint");
        GridPane g = new GridPane(10, 8);
        ColumnConstraints cc = new ColumnConstraints();
        cc.setHgrow(Priority.ALWAYS);
        g.getColumnConstraints().add(cc);

        HBox platSeg = new HBox();
        platSeg.getStyleClass().add("seg");
        Map<Platform, ToggleButton> platButtons = new LinkedHashMap<>();
        String[][] plats = {{"ANDROID", "Android"}, {"HARMONY", "HarmonyOS"}, {"IOS", "iOS"}};
        for (int i = 0; i < plats.length; i++) {
            ToggleButton b = segToggle(null, plats[i][1], platGroup, i == 0);
            if ("IOS".equals(plats[i][0])) {
                b.setDisable(true);
                b.setTooltip(tipOf("cc.tipIosPlat"));
            }
            platButtons.put(Platform.valueOf(plats[i][0]), b);
            platSeg.getChildren().add(b);
        }
        applySegEnds(platSeg);
        g.add(labelKey("cc.labelPlatform", "muted"), 0, 0);
        g.add(platSeg, 1, 0);

        wirelessField.getStyleClass().add("ip-field");
        wirelessField.setPromptText(t("cc.wirelessPrompt"));
        onLang(() -> wirelessField.setPromptText(t("cc.wirelessPrompt")));
        wirelessField.setMaxWidth(Double.MAX_VALUE);
        HBox.setHgrow(wirelessField, Priority.ALWAYS);
        Button connect = primaryBtnKey("cc.btnConnect", null);
        HBox ipRow = new HBox(8, wirelessField, connect);
        ipRow.setAlignment(Pos.CENTER_LEFT);
        g.add(ipRow, 0, 1, 3, 1);
        p.getChildren().add(g);

        FlowPane chips = new FlowPane(6, 6);
        if (config.lastWirelessAddr() != null && !config.lastWirelessAddr().isBlank()) {
            Label chip = label(config.lastWirelessAddr(), "addr-chip");
            chip.setOnMouseClicked(e -> wirelessField.setText(config.lastWirelessAddr()));
            chips.getChildren().add(chip);
        }
        p.getChildren().add(chips);
        wirelessResult.getStyleClass().add("panel-hint");
        p.getChildren().add(wirelessResult);

        connect.setOnAction(e -> {
            String addr = wirelessField.getText();
            String err = validateAddr(addr);
            if (err != null) {
                wirelessResult.setText("⚠ " + t(err));
                return;
            }
            Platform plat = platGroup.getToggles().indexOf(platGroup.getSelectedToggle()) == 1
                    ? Platform.HARMONY : Platform.ANDROID;
            connect.setDisable(true);
            wirelessResult.setText(t("cc.wirelessConnecting"));
            Thread worker = new Thread(() -> {
                String result = connectWireless.apply(addr, plat);
                javafx.application.Platform.runLater(() -> {
                    connect.setDisable(false);
                    if (result == null) {
                        wirelessResult.setText(t("cc.wirelessOk"));
                        UiLog.info(t("log.app.wirelessOk", plat.displayName(), addr));
                    } else {
                        wirelessResult.setText(t("cc.wirelessFail", result));
                        UiLog.warn(t("log.app.wirelessFailShort", plat.displayName(), addr));
                    }
                });
            }, "wireless-connect");
            worker.setDaemon(true);
            worker.start();
        });

        Label wirelessNote = labelKey("cc.wirelessNote");
        wirelessNote.setWrapText(true);
        wirelessNote.getStyleClass().add("panel-hint");
        wirelessNote.setMaxWidth(Double.MAX_VALUE);
        p.getChildren().add(wirelessNote);
        return p;
    }

    private Text text(String s, String... classes) {
        Text t = new Text(s);
        t.getStyleClass().addAll(classes);
        return t;
    }

    // ---- 投屏参数面板 ----

    private VBox paramsPanel() {
        VBox p = panelKey("gear", "cc.panelParams", "cc.panelParamsHint");
        p.getChildren().add(labelKey("cc.paramsGeneral", "subhead"));
        fillResolutionItems();
        resolutionBox.getSelectionModel().select(2); // 默认 1080p
        onLang(this::refreshResolutionItems); // 「原始」项需换语言，其余为字面量
        resolutionBox.getStyleClass().add("combo");
        // 固定三件套宽（用户整改 #8：展开/选中时宽度会变长）
        resolutionBox.setPrefWidth(130);
        resolutionBox.setMinWidth(130);
        resolutionBox.setMaxWidth(130);
        p.getChildren().add(paramRowKey("cc.paramsResolution", resolutionBox));
        bitRateSlider.setMaxWidth(130);
        bitRateValue.getStyleClass().addAll("h-num", "muted");
        bitRateSlider.valueProperty().addListener((o, ov, nv) ->
                bitRateValue.setText((int) (double) nv + " Mbps"));
        p.getChildren().add(paramRowKey("cc.paramsBitrate", new HBox(8, bitRateSlider, bitRateValue)));
        fpsBox.getItems().addAll("30", "60", "120");
        fpsBox.getSelectionModel().select(1);
        fpsBox.getStyleClass().add("combo");
        fpsBox.setPrefWidth(120);
        fpsBox.setMinWidth(120);
        fpsBox.setMaxWidth(120);
        p.getChildren().add(paramRowKey("cc.paramsFps", fpsBox));
        // 解码器行删除：软/硬解切换未实现（占位），不误导用户

        // 三端通用设置：明确标明适用于 Android / HarmonyOS / iOS
        p.getChildren().add(labelKey("cc.paramsAllPlatforms", "subhead"));
        javafx.scene.control.ToggleGroup posGroup = new javafx.scene.control.ToggleGroup();
        var posLeft = new javafx.scene.control.ToggleButton(t("cc.posLeft"));
        var posRight = new javafx.scene.control.ToggleButton(t("cc.posRight"));
        var posTop = new javafx.scene.control.ToggleButton(t("cc.posTop"));
        var posBottom = new javafx.scene.control.ToggleButton(t("cc.posBottom"));
        for (var entry : java.util.List.of(
                new java.util.AbstractMap.SimpleEntry<>(posLeft, com.uniscrcpy.util.AppConfig.POS_LEFT),
                new java.util.AbstractMap.SimpleEntry<>(posRight, com.uniscrcpy.util.AppConfig.POS_RIGHT),
                new java.util.AbstractMap.SimpleEntry<>(posTop, com.uniscrcpy.util.AppConfig.POS_TOP),
                new java.util.AbstractMap.SimpleEntry<>(posBottom, com.uniscrcpy.util.AppConfig.POS_BOTTOM))) {
            var btn = entry.getKey();
            String pos = entry.getValue();
            btn.getStyleClass().add("chip");
            btn.setToggleGroup(posGroup);
            btn.setMaxWidth(Double.MAX_VALUE);
            HBox.setHgrow(btn, Priority.ALWAYS);
            btn.setSelected(pos.equals(config.toolbarPosition()));
            btn.setOnAction(e -> {
                if (!btn.isSelected()) {
                    btn.setSelected(true);
                    return;
                }
                config.setToolbarPosition(pos);
                config.save();
                config.notifyToolbarPositionChanged();
                UiLog.info(t("log.cc.toolbarPos", btn.getText()));
            });
        }
        onLang(() -> {
            posLeft.setText(t("cc.posLeft"));
            posRight.setText(t("cc.posRight"));
            posTop.setText(t("cc.posTop"));
            posBottom.setText(t("cc.posBottom"));
        });
        HBox posBox = new HBox(6, posLeft, posRight, posTop, posBottom);
        posBox.setAlignment(javafx.geometry.Pos.CENTER_LEFT);
        VBox posSection = new VBox(6, labelKey("cc.paramsToolbarPos", "muted"), posBox);
        p.getChildren().add(posSection);

        p.getChildren().add(labelKey("cc.paramsAndroidOnly", "subhead"));
        p.getChildren().add(paramRowKey("cc.paramsChannel", segOf("reverse")));
        // 同设备多开：Android 专属能力（iOS daemon 任务独占、鸿蒙设备侧单例——
        // 2026-12-04 定稿从通用区挪入 Android 专属区；开关读写 AppConfig，
        // App.openDevice 侧对非 Android 平台一律聚焦现有窗口）
        multiOpenToggle = new javafx.scene.control.ToggleButton();
        multiOpenToggle.getStyleClass().add("chip");
        multiOpenToggle.setSelected(config.multiOpen());
        multiOpenToggle.setText(multiOpenToggle.isSelected() ? t("cc.paramsAllow") : t("cc.paramsDeny"));
        onLang(() -> multiOpenToggle.setText(
                multiOpenToggle.isSelected() ? t("cc.paramsAllow") : t("cc.paramsDeny")));
        multiOpenToggle.setOnAction(e -> {
            boolean on = multiOpenToggle.isSelected();
            config.setMultiOpen(on);
            multiOpenToggle.setText(on ? t("cc.paramsAllow") : t("cc.paramsDeny"));
            config.save();
            UiLog.info(t(on ? "log.cc.multiOn" : "log.cc.multiOff"));
        });
        p.getChildren().add(paramRowKey("cc.paramsMultiOpen", multiOpenToggle));

        HBox saveRow = new HBox(8);
        Button save = ghostBtnKey("cc.btnSaveDefaults", null, "");
        save.setMaxWidth(Double.MAX_VALUE);
        HBox.setHgrow(save, Priority.ALWAYS);
        save.setOnAction(e -> {
            config.setMaxResolution(selectedMaxSize());
            config.setBitRateMbps((int) bitRateSlider.getValue());
            config.setFps(Integer.parseInt(fpsBox.getValue()));
            config.save();
            UiLog.info(t("log.cc.paramsSaved", resolutionBox.getValue(),
                    (int) bitRateSlider.getValue(), fpsBox.getValue()));
        });
        Button reset = ghostBtnKey("cc.btnReset", null, "");
        reset.setMaxWidth(Double.MAX_VALUE);
        HBox.setHgrow(reset, Priority.ALWAYS);
        reset.setTooltip(tipOf("cc.tipReset"));
        reset.setOnAction(e -> applyConfig(1080, 30, 60));
        saveRow.getChildren().addAll(save, reset);
        p.getChildren().add(saveRow);
        return p;
    }

    /** 分辨率下拉项：480p/720p/1080p 字面量 + 「原始/Native」走资源键。 */
    private void fillResolutionItems() {
        resolutionBox.getItems().addAll("480p", "720p", "1080p", t("cc.paramsNative"));
    }

    /** 切语言重灌分辨率下拉项（保持选中索引；selectedMaxSize 按字面量匹配，Native 走 default=原始）。 */
    private void refreshResolutionItems() {
        int idx = resolutionBox.getSelectionModel().getSelectedIndex();
        resolutionBox.getItems().setAll("480p", "720p", "1080p", t("cc.paramsNative"));
        if (idx >= 0) {
            resolutionBox.getSelectionModel().select(idx);
        }
    }

    private HBox segOf(String... options) {
        ToggleGroup tg = new ToggleGroup();
        HBox box = new HBox();
        box.getStyleClass().add("seg");
        for (String option : options) {
            ToggleButton b = new ToggleButton(option);
            b.setToggleGroup(tg);
            b.setSelected(true);
            box.getChildren().add(b);
        }
        applySegEnds(box);
        return box;
    }

    // ---- 批量控制面板 ----

    private VBox batchPanel() {
        VBox p = panelKey("layers", "cc.panelBatch", null);
        HBox headOps = new HBox(8);
        // 全选/清除与「全部断开」同款按钮（形状高度一致，用户整改 #6；此前是 Label 伪装 chip）
        Button all = ghostBtnKey("cc.batchSelectAll", null, "");
        all.setTooltip(tipOf("cc.tipSelectAll"));
        all.setOnAction(e -> {
            for (DeviceInfo d : devices) {
                selectedSerials.add(d.serial());
            }
            refreshDevices();
            refreshBatchChips();
        });
        Button clear = ghostBtnKey("cc.batchClear", null, "");
        clear.setTooltip(tipOf("cc.tipClear"));
        clear.setOnAction(e -> {
            selectedSerials.clear();
            refreshDevices();
            refreshBatchChips();
        });
        Button stopAll = ghostBtnKey("cc.batchDiscAll", "x", "");
        stopAll.setOnAction(e -> onStopAllSessions.run());
        stopAll.setTooltip(tipOf("cc.tipDiscAll"));
        headOps.getChildren().addAll(all, clear, stopAll);
        p.getChildren().add(headOps);
        p.getChildren().add(batchChips);
        // 3 列 × 2 行网格：按钮与投屏参数控件区等宽，不再单行挤压
        GridPane batch = new GridPane(6, 6);
        for (int c = 0; c < 3; c++) {
            ColumnConstraints cc = new ColumnConstraints();
            cc.setPercentWidth(100.0 / 3);
            cc.setHgrow(Priority.ALWAYS);
            batch.getColumnConstraints().add(cc);
        }
        String[][] batchBtns = {{"camera", "act.shot"}, {"back", "st.back"}, {"home", "st.home"},
                {"recents", "act.task"}, {"volup", "act.volUp"}, {"voldown", "act.volDown"},
                {"screenoff", "act.screenOff"}};
        // 横屏/竖屏按钮已删除（2026-12-04 用户定稿：旋转语义绑定各投屏窗口，批量下发无意义；
        // 单窗旋转仍在投屏窗工具栏）。broadcast 的 rotate- 分支保留为防御。
        for (int i = 0; i < batchBtns.length; i++) {
            final String[] def = batchBtns[i];
            Button b = ghostBtnKey(def[1], def[0], "");
            b.setMaxWidth(Double.MAX_VALUE);
            b.setUserData(def[0]); // 动作 key（刷新时按目标能力独立置灰/备注）
            b.setOnAction(e -> broadcast(def[0]));
            batch.add(b, i % 3, i / 3);
        }
        p.getChildren().add(batch);
        batchButtons = new ArrayList<>();
        for (javafx.scene.Node n : batch.getChildren()) {
            batchButtons.add((Button) n);
        }
        batchHint.getStyleClass().add("panel-hint");
        batchHint.setWrapText(true);
        batchHint.setMaxWidth(Double.MAX_VALUE);
        p.getChildren().add(batchHint);
        refreshBatchChips();
        return p;
    }

    private void refreshBatchChips() {
        batchChips.getChildren().clear();
        // 目标 = 勾选设备（不依赖投屏状态：未投屏设备走系统直连通道）
        List<DeviceInfo> targets = devices.stream()
                .filter(d -> selectedSerials.contains(d.serial()))
                .toList();
        int sessionsInTargets = 0;
        for (DeviceInfo d : targets) {
            Label chip = label(shortSerial(d.serial()), "sel-chip");
            chip.setGraphic(Icons.icon(d.platform() == Platform.ANDROID ? "android" : "harmony",
                    11, d.platform() == Platform.ANDROID ? WEB_ANDROID : WEB_HARMONY));
            batchChips.getChildren().add(chip);
            if (sessions.get(d.platform(), d.serial()) != null) {
                sessionsInTargets++;
            }
        }
        batchHint.setText(targets.isEmpty()
                ? t("cc.batchHintEmpty")
                : t("cc.batchHintTargets", targets.size(), sessionsInTargets,
                        targets.size() - sessionsInTargets));
        // 每个按钮按目标能力独立置灰/备注：未投屏鸿蒙仅支持 返回/主页/截图
        for (Button b : batchButtons) {
            String actionKey = (String) b.getUserData();
            boolean capable = hasCapableTarget(actionKey, targets);
            b.setDisable(!capable);
            b.setTooltip(new Tooltip(actionTooltip(actionKey, targets, capable)));
        }
        statusCounts.setText(t("cc.statusCounts", devices.size(), sessions.active().size(),
                selectedSerials.size()));
    }

    /** 目标中是否存在该动作的可执行通道（投屏会话或该平台未投屏支持）。 */
    private boolean hasCapableTarget(String actionKey, List<DeviceInfo> targets) {
        if (targets.isEmpty()) {
            return false;
        }
        boolean rotate = actionKey.startsWith("rotate-");
        BatchDirectOps.Action a = rotate ? null : directAction(actionKey);
        for (DeviceInfo d : targets) {
            if (sessions.get(d.platform(), d.serial()) != null
                    || (a != null && BatchDirectOps.supportsIdle(d.platform(), a))) {
                return true;
            }
        }
        return false;
    }

    private String actionTooltip(String actionKey, List<DeviceInfo> targets, boolean capable) {
        if (!capable && (actionKey.equals("rotate-h") || actionKey.equals("rotate-v"))) {
            return t("cc.tipRotateNeedSession");
        }
        if (!capable) {
            boolean hasIdleHarmony = targets.stream().anyMatch(d ->
                    sessions.get(d.platform(), d.serial()) == null && d.platform() == Platform.HARMONY);
            return hasIdleHarmony
                    ? t("cc.tipHarmonyIdle")
                    : t("cc.tipPickFirst");
        }
        return t("cc.tipBatchSend");
    }

    /** 批量目标 = 勾选设备（不依赖投屏状态）。 */
    private List<DeviceInfo> batchTargetDevices() {
        return devices.stream()
                .filter(d -> selectedSerials.contains(d.serial()))
                .toList();
    }

    private void broadcast(String action) {
        List<DeviceInfo> targets = batchTargetDevices();
        if (targets.isEmpty()) {
            UiLog.warn(t("log.cc.batchNoSel", action));
            return;
        }
        int sessionUsed = 0;
        for (DeviceInfo d : targets) {
            MirrorSession s = sessions.get(d.platform(), d.serial());
            if (s != null) {
                sessionUsed++;
                s.controlExecutor().execute(() -> {
                    try {
                        switch (action) {
                            case "camera" -> UiLog.info(t("log.cc.batchShot", d.serial(), s.saveScreenshot()));
                            case "back" -> s.controller().keyBack();
                            case "home" -> s.controller().keyHome();
                            case "recents" -> s.controller().keyRecentTasks();
                            case "volup" -> s.controller().keyVolumeUp();
                            case "voldown" -> s.controller().keyVolumeDown();
                            // 熄屏：三平台统一 keyPower（iOS=press_button lock 锁屏语义，
                            // Android/鸿蒙=电源键）。2026-12-04 修复：此前无此 case，
                            // 投屏中的设备点熄屏被 default 静默丢弃
                            case "screenoff" -> s.controller().keyPower();
                            default -> {
                            }
                        }
                    } catch (Exception e) {
                        UiLog.warn(t("log.cc.batchFail", action, d.serial(), e.getMessage()));
                    }
                });
            } else if (action.startsWith("rotate-")) {
                UiLog.warn(t("log.cc.batchNoRotate", action, d.serial()));
            } else {
                BatchDirectOps.executeAsync(d.platform(), d.serial(), directAction(action),
                        (ok, msg) -> {
                            if (ok) {
                                UiLog.info(t("log.cc.batchDirect", action, d.serial(), msg));
                            } else {
                                UiLog.warn(t("log.cc.batchDirectFail", action, d.serial(), msg));
                            }
                        });
            }
        }
        UiLog.info(t("log.cc.batchSummary", action, targets.size(), sessionUsed,
                targets.size() - sessionUsed));
    }

    private static BatchDirectOps.Action directAction(String action) {
        return switch (action) {
            case "camera" -> BatchDirectOps.Action.SCREENSHOT;
            case "back" -> BatchDirectOps.Action.BACK;
            case "home" -> BatchDirectOps.Action.HOME;
            case "recents" -> BatchDirectOps.Action.RECENTS;
            case "volup" -> BatchDirectOps.Action.VOLUME_UP;
            case "voldown" -> BatchDirectOps.Action.VOLUME_DOWN;
            case "screenoff" -> BatchDirectOps.Action.SCREEN_OFF;
            default -> throw new IllegalArgumentException("unknown action: " + action);
        };
    }

    private String shortSerial(String serial) {
        return serial.length() <= 14 ? serial : serial.substring(0, 11) + "…";
    }

    // ---- 日志面板 ----

    private VBox logPanel() {
        VBox p = panelKey("rec", "cc.panelLog", null);
        logBox.getStyleClass().add("log");
        VBox.setVgrow(logBox, Priority.ALWAYS);
        p.getChildren().add(logBox);
        refreshLog();
        return p;
    }

    private void refreshLog() {
        List<Entry> entries = UiLog.snapshot();
        if (entries.size() == logBox.getChildren().size()) {
            return;
        }
        logBox.getChildren().clear();
        List<Entry> last = entries.size() > 60
                ? entries.subList(entries.size() - 60, entries.size()) : entries;
        for (Entry e : last) {
            Text t1 = new Text(e.timeText() + "  ");
            t1.getStyleClass().add("log-t");
            Text t2 = new Text(switch (e.level()) {
                case WARN -> "WARN ";
                case ERROR -> "ERROR ";
                default -> "INFO ";
            });
            t2.getStyleClass().add(e.level() == UiLog.Level.WARN ? "log-w" : "log-i");
            Text t3 = new Text(e.message() + "\n");
            t3.getStyleClass().add(e.level() == UiLog.Level.ERROR ? "log-m-w" : "log-m");
            logBox.getChildren().add(new TextFlow(t1, t2, t3));
        }
    }

    // ---- 状态栏 ----

    private HBox buildStatusbar() {
        HBox bar = new HBox(16);
        bar.getStyleClass().add("statusbar");
        bar.setAlignment(Pos.CENTER_LEFT);
        statusTools.setText(t("cc.toolsDetecting"));
        onLang(() -> {
            if (!toolStatusSet) {
                statusTools.setText(t("cc.toolsDetecting"));
            }
        });
        bar.getChildren().addAll(statusTools);
        Region grow = new Region();
        HBox.setHgrow(grow, Priority.ALWAYS);
        // 版本行可点击 → 关于弹窗（桌面惯例落位：状态栏右下角，不新增区块；
        // 2026-12-05 用户需求：控制中心加软件介绍入口）
        Label about = label(t("cc.aboutLine", com.uniscrcpy.App.VERSION), "faint");
        onLang(() -> about.setText(t("cc.aboutLine", com.uniscrcpy.App.VERSION)));
        about.setTooltip(tipOf("cc.aboutTip"));
        about.setCursor(javafx.scene.Cursor.HAND);
        about.setOnMouseClicked(e -> AboutDialog.showSoftware(root.getScene() == null
                ? null : root.getScene().getWindow()));
        bar.getChildren().addAll(grow, statusCounts, about);
        return bar;
    }

    /** 工具可用性如实显示（App 启动时探测）：全部就绪只显示一颗绿点，异常才红点+点名。 */
    public void setToolStatus(boolean adbOk, boolean hdcOk, boolean serverOk) {
        toolAdb = adbOk;
        toolHdc = hdcOk;
        toolServer = serverOk;
        toolStatusSet = true;
        onLang(this::renderToolStatus);
        renderToolStatus();
    }

    private void renderToolStatus() {
        statusTools.getStyleClass().removeAll("dot-ok", "dot-bad");
        statusTools.setTooltip(new Tooltip(t("cc.toolsTip",
                (toolAdb ? t("cc.toolsAdbOk") : t("cc.toolsAdbBad")) + " · "
                        + (toolHdc ? t("cc.toolsHdcOk") : t("cc.toolsHdcBad")) + " · "
                        + (toolServer ? t("cc.toolsServerOk") : t("cc.toolsServerBad")))));
        if (toolAdb && toolHdc && toolServer) {
            statusTools.setText("●");
            statusTools.getStyleClass().add("dot-ok");
        } else {
            StringBuilder sb = new StringBuilder("● ");
            if (!toolAdb) {
                sb.append("adb ");
            }
            if (!toolHdc) {
                sb.append("hdc ");
            }
            if (!toolServer) {
                sb.append("scrcpy-server ");
            }
            sb.append(t("cc.toolsNotReady"));
            statusTools.setText(sb.toString());
            statusTools.getStyleClass().add("dot-bad");
        }
    }

    // ================= 外部接口 =================

    /** 实测判定：设备侧无画面输出（MirrorWindow 事件回调，FX 线程）。 */
    public void markNoVideoDevice(String serial) {
        noVideoVerdicts.add(serial);
        refreshDevices();
    }

    /** 实测判定：本代流首帧解码成功（清除无画面结论）。 */
    public void markVideoOkDevice(String serial) {
        noVideoVerdicts.remove(serial);
        refreshDevices();
    }

    public VideoConfig videoConfig() {
        int fps = Integer.parseInt(fpsBox.getValue());
        int mbps = (int) bitRateSlider.getValue();
        return new VideoConfig(selectedMaxSize(), mbps, fps, 2000, 1);
    }

    /** 分辨率下拉当前值 → maxSize（480/720/1080；0=原始分辨率）。 */
    private int selectedMaxSize() {
        return switch (resolutionBox.getValue()) {
            case "480p" -> 480;
            case "720p" -> 720;
            case "1080p" -> 1080;
            default -> 0; // 原始分辨率
        };
    }

    /** 应用持久化参数（App 启动时）。maxResolution：480/720/1080，0=原始，非法值回落 1080。 */
    public void applyConfig(int maxResolution, int bitRateMbps, int fps) {
        int resIdx = switch (maxResolution) {
            case 480 -> 0;
            case 720 -> 1;
            case 1080 -> 2;
            case 0 -> 3;
            default -> 2;
        };
        resolutionBox.getSelectionModel().select(resIdx);
        bitRateSlider.setValue(bitRateMbps);
        bitRateValue.setText((int) bitRateSlider.getValue() + " Mbps");
        int idx = switch (fps) {
            case 30 -> 0;
            case 120 -> 2;
            default -> 1;
        };
        fpsBox.getSelectionModel().select(idx);
    }

    public void setWirelessAddr(String addr) {
        if (addr != null && !addr.isBlank()) {
            wirelessField.setText(addr);
        }
    }

    private void refreshLive() {
        refreshDevices();
    }
}
