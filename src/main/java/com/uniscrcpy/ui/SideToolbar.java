package com.uniscrcpy.ui;

import com.uniscrcpy.adapter.DeviceCaps;
import com.uniscrcpy.util.AppConfig;
import com.uniscrcpy.util.I18n;
import com.uniscrcpy.util.Platform;
import javafx.geometry.Insets;
import javafx.geometry.Orientation;
import javafx.geometry.Pos;
import javafx.scene.Group;
import javafx.scene.Node;
import javafx.scene.control.Button;
import javafx.scene.control.Separator;
import javafx.scene.input.KeyCode;
import javafx.scene.input.KeyCodeCombination;
import javafx.scene.input.KeyCombination;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.VBox;
import javafx.stage.Popup;
import javafx.stage.Screen;

import java.util.ArrayList;
import java.util.List;

import static com.uniscrcpy.util.I18n.t;

/**
 * 右侧悬浮竖排工具条（深色玻璃圆角胶囊，投屏窗口保持深色）：关闭 / 菜单 / 截图 / 旋转 / 电源 /
 * 音量± / 导航键（返回·主页·最近任务）。菜单键弹出带快捷键标注的下拉菜单。
 *
 * @Author: taxiao
 * WeChat：他晓
 * CSDN:http://blog.csdn.net/yin13753884368/article
 * Github:https://github.com/taxiao213
 */

public final class SideToolbar extends VBox {

    /** 工具条与菜单共用的动作集；topState 供「窗口置顶」菜单项显示勾选状态。 */
    public record Actions(Runnable onClose, Runnable onScreenshot, Runnable onRotate,
                          Runnable onToggleScreenOff, Runnable onPower, Runnable onVolumeUp,
                          Runnable onVolumeDown, Runnable onBack, Runnable onHome,
                          Runnable onRecent, Runnable onPaste, Runnable onTextInput,
                          Runnable onToggleTop, Runnable onAbout,
                          java.util.function.BooleanSupplier topState,
                          java.util.function.BooleanSupplier screenOffState) {
    }

    /** 菜单项：图标 + 文案 + 快捷键（可空）+ 勾选态。MirrorWindow 用 shortcut 注册加速器。 */
    public record MenuEntry(String label, Group icon, KeyCombination shortcut,
                            String shortcutText, Runnable action, boolean checked) {
    }

    private static final double ICON = 15;
    private static final double BTN_SIZE = 29;
    private static final double SEP_LEN = 17.5;
    private static final double MENU_ICON = 15;
    /** 菜单图标统一格宽：图标内容宽度不一，固定格子让文字左对齐 */
    private static final double MENU_ICON_CELL = 20;

    private final Actions actions;
    private final DeviceCaps caps;
    private final com.uniscrcpy.adapter.Platform platform;
    private final AppConfig config;
    private final Popup menu = new Popup();
    /** 语言切换钩子（tooltip 文案重刷；菜单每次打开惰性重建，无需钩子）。窗口关闭必须 dispose。 */
    private final List<Runnable> langHooks = new ArrayList<>();
    private java.util.function.Consumer<I18n.Lang> langListener;
    private java.util.function.Consumer<String> shortcutsListener;
    private Runnable onCustomize;
    private String dockPosition = AppConfig.POS_RIGHT;
    private Orientation orientation = Orientation.VERTICAL;

    /** 全能力工具条（测试便捷入口；实际窗口按设备能力裁剪）。 */
    public SideToolbar(Actions actions) {
        this(actions, DeviceCaps.android(), com.uniscrcpy.adapter.Platform.ANDROID, null);
    }

    /** 按设备能力矩阵渲染：不可用的按钮/菜单项不出现（而非置灰）。 */
    public SideToolbar(Actions actions, DeviceCaps caps) {
        this(actions, caps, inferPlatform(caps), null);
    }

    /** 完整构造：按平台读取并监听自定义快捷按钮顺序。 */
    public SideToolbar(Actions actions, DeviceCaps caps,
                       com.uniscrcpy.adapter.Platform platform, AppConfig config) {
        this.actions = actions;
        this.caps = caps;
        this.platform = platform == null ? inferPlatform(caps) : platform;
        this.config = config;
        getStyleClass().add("tool-pill");
        setAlignment(Pos.CENTER);
        setSpacing(3);

        rebuildButtons();
        langListener = lang -> langHooks.forEach(Runnable::run);
        I18n.addListener(langListener);
        if (config != null) {
            String myKey = ToolbarShortcut.configKey(this.platform);
            shortcutsListener = changedKey -> {
                if (myKey.equals(changedKey)) {
                    if (javafx.application.Platform.isFxApplicationThread()) {
                        rebuildButtons();
                    } else {
                        javafx.application.Platform.runLater(this::rebuildButtons);
                    }
                }
            };
            config.addToolbarShortcutsListener(shortcutsListener);
        }
    }

    private static com.uniscrcpy.adapter.Platform inferPlatform(DeviceCaps caps) {
        if (caps.displayPower()) {
            return com.uniscrcpy.adapter.Platform.ANDROID;
        }
        if (caps.keys()) {
            return com.uniscrcpy.adapter.Platform.HARMONY;
        }
        return com.uniscrcpy.adapter.Platform.IOS;
    }

    /** 注册「自定义快捷键」菜单动作（MirrorWindow 注入）。 */
    public void setOnCustomize(Runnable onCustomize) {
        this.onCustomize = onCustomize;
    }

    /** 设置停靠位置（left/right=竖排，top/bottom=横排）；自动重建分隔线并重新布局。 */
    public void setDockPosition(String pos) {
        String normalized = AppConfig.normalizeToolbarPosition(pos);
        Orientation target = AppConfig.isHorizontalToolbar(normalized)
                ? Orientation.HORIZONTAL : Orientation.VERTICAL;
        boolean changed = !normalized.equals(this.dockPosition) || target != this.orientation;
        this.dockPosition = normalized;
        this.orientation = target;
        if (changed) {
            rebuildButtons();
            requestLayout();
        }
    }

    public String dockPosition() {
        return dockPosition;
    }

    public Orientation orientation() {
        return orientation;
    }

    @Override
    protected double computePrefWidth(double height) {
        if (orientation != Orientation.HORIZONTAL) {
            return super.computePrefWidth(height);
        }
        Insets in = getInsets();
        double w = in.getLeft() + in.getRight();
        double sp = getSpacing();
        List<Node> managed = getManagedChildren();
        for (int i = 0; i < managed.size(); i++) {
            Node n = managed.get(i);
            Insets m = getMargin(n);
            if (m != null) {
                w += m.getLeft() + m.getRight();
            }
            w += n.prefWidth(-1);
            if (i > 0) {
                w += sp;
            }
        }
        return w;
    }

    @Override
    protected double computePrefHeight(double width) {
        if (orientation != Orientation.HORIZONTAL) {
            return super.computePrefHeight(width);
        }
        Insets in = getInsets();
        double maxH = 0;
        for (Node n : getManagedChildren()) {
            Insets m = getMargin(n);
            double h = n.prefHeight(-1) + (m == null ? 0 : m.getTop() + m.getBottom());
            if (h > maxH) {
                maxH = h;
            }
        }
        return maxH + in.getTop() + in.getBottom();
    }

    @Override
    protected double computeMinWidth(double height) {
        return computePrefWidth(height);
    }

    @Override
    protected double computeMinHeight(double width) {
        return computePrefHeight(width);
    }

    @Override
    protected double computeMaxWidth(double height) {
        return computePrefWidth(height);
    }

    @Override
    protected double computeMaxHeight(double width) {
        return computePrefHeight(width);
    }

    @Override
    protected void layoutChildren() {
        if (orientation != Orientation.HORIZONTAL) {
            super.layoutChildren();
            return;
        }
        Insets in = getInsets();
        double x = in.getLeft();
        double areaH = getHeight() - in.getTop() - in.getBottom();
        double sp = getSpacing();
        List<Node> managed = getManagedChildren();
        for (int i = 0; i < managed.size(); i++) {
            Node n = managed.get(i);
            Insets m = getMargin(n);
            double ml = m == null ? 0 : m.getLeft();
            double mr = m == null ? 0 : m.getRight();
            double mt = m == null ? 0 : m.getTop();
            double mb = m == null ? 0 : m.getBottom();
            double cw = snapSizeX(n.prefWidth(-1));
            double ch = snapSizeY(n.prefHeight(-1));
            double cy = in.getTop() + mt + Math.max(0, (areaH - mt - mb - ch) / 2.0);
            n.resizeRelocate(snapPositionX(x + ml), snapPositionY(cy), cw, ch);
            x += ml + cw + mr + sp;
        }
    }

    /** 按当前配置重建工具条按钮与分隔线；中间为空时自动合并分隔线。 */
    public void rebuildButtons() {
        langHooks.clear();
        List<Node> kids = new ArrayList<>();

        Button close = iconButton(ToolIcons.svg(ToolIcons.CLOSE, ICON), "st.close");
        close.setUserData("close");
        close.setOnAction(e -> actions.onClose().run());
        Button menuBtn = iconButton(ToolIcons.svg(ToolIcons.MENU, ICON), "st.menu");
        menuBtn.setUserData("menu");
        menuBtn.setOnAction(e -> showMenu(menuBtn));
        kids.add(close);
        kids.add(menuBtn);

        List<ToolbarShortcut> middle = ToolbarShortcut.loadFor(config, platform, caps);
        boolean hasMiddle = !middle.isEmpty();
        boolean hasBottom = caps.keys();

        if (hasMiddle || hasBottom) {
            kids.add(makeSep());
        }
        for (ToolbarShortcut item : middle) {
            Button btn = iconButton(item.icon(ICON), item.labelKey());
            btn.setUserData(item.id());
            if (item == ToolbarShortcut.SCREEN_OFF) {
                btn.getStyleClass().add("screen-off-btn");
            } else if (item == ToolbarShortcut.TOP) {
                btn.getStyleClass().add("top-btn");
            }
            btn.setOnAction(e -> actionFor(item).run());
            kids.add(btn);
        }
        if (hasMiddle && hasBottom) {
            kids.add(makeSep());
        }
        if (hasBottom) {
            Button back = iconButton(ToolIcons.navBack(ICON), "st.back");
            back.setUserData("back");
            back.setOnAction(e -> actions.onBack().run());
            kids.add(back);
            Button home = iconButton(ToolIcons.navHome(ICON), "st.home");
            home.setUserData("home");
            home.setOnAction(e -> actions.onHome().run());
            kids.add(home);
            // 最近任务仅在有真实通道的平台渲染（iOS 27 HID 底缘手势区过滤——无通道不出现）
            if (caps.recentTasks()) {
                Button recent = iconButton(ToolIcons.navRecent(ICON), "st.recent");
                recent.setUserData("recent");
                recent.setOnAction(e -> actions.onRecent().run());
                kids.add(recent);
            }
        }
        getChildren().setAll(kids);
        refreshToggles();
    }

    private Runnable actionFor(ToolbarShortcut item) {
        return switch (item) {
            case SHOT -> actions.onScreenshot();
            case ROTATE -> actions.onRotate();
            case SCREEN_OFF -> actions.onToggleScreenOff();
            case POWER -> actions.onPower();
            case VOL_UP -> actions.onVolumeUp();
            case VOL_DOWN -> actions.onVolumeDown();
            case PASTE -> actions.onPaste();
            case TOP -> actions.onToggleTop();
            case TEXT_INPUT -> actions.onTextInput();
        };
    }

    /** 窗口销毁时注销监听（MirrorWindow.closeSession 调用），防监听器泄漏。 */
    public void dispose() {
        I18n.removeListener(langListener);
        if (config != null && shortcutsListener != null) {
            config.removeToolbarShortcutsListener(shortcutsListener);
        }
        langHooks.clear();
    }

    /** 菜单项列表（与下拉菜单、场景加速器共用同一定义）；按设备能力过滤 + 每次打开重建勾选态。 */
    public List<MenuEntry> menuEntries() {
        boolean top = actions.topState().getAsBoolean();
        List<MenuEntry> entries = new ArrayList<>();
        // 菜单每次打开重建（惰性），文案恒为当前语言
        entries.add(new MenuEntry(t("st.top"), ToolIcons.svg(ToolIcons.PIN, MENU_ICON),
                sc(KeyCode.T), null, actions.onToggleTop(), top));
        if (caps.video()) {
            entries.add(new MenuEntry(t("st.shot"), ToolIcons.svg(ToolIcons.CAMERA, MENU_ICON, true),
                    sc(KeyCode.S, KeyCombination.SHIFT_DOWN), null, actions.onScreenshot(), false));
        }
        if (caps.keys() && caps.rotation()) {
            entries.add(new MenuEntry(t("st.rotate"), ToolIcons.svg(ToolIcons.ROTATE, MENU_ICON),
                    sc(KeyCode.R), null, actions.onRotate(), false));
        }
        if (caps.displayPower()) {
            entries.add(new MenuEntry(t("st.screenOff"), ToolIcons.svg(ToolIcons.DARK_MODE, MENU_ICON),
                    null, null, actions.onToggleScreenOff(), actions.screenOffState().getAsBoolean()));
        }
        if (caps.keys()) {
            entries.add(new MenuEntry(t("st.volUp"), ToolIcons.svg(ToolIcons.VOL_UP, MENU_ICON),
                    sc(KeyCode.EQUALS, KeyCombination.SHIFT_DOWN), null, actions.onVolumeUp(), false));
            entries.add(new MenuEntry(t("st.volDown"), ToolIcons.svg(ToolIcons.VOL_DOWN, MENU_ICON),
                    sc(KeyCode.MINUS), null, actions.onVolumeDown(), false));
            entries.add(new MenuEntry(t("st.power"), ToolIcons.svg(ToolIcons.POWER, MENU_ICON),
                    null, null, actions.onPower(), false));
        }
        if (caps.text()) {
            entries.add(new MenuEntry(t("st.paste"), ToolIcons.svg(ToolIcons.PASTE, MENU_ICON),
                    sc(KeyCode.V), null, actions.onPaste(), false));
            entries.add(new MenuEntry(t("st.textInput"), ToolIcons.svg(ToolIcons.KEYBOARD, MENU_ICON),
                    sc(KeyCode.I), null, actions.onTextInput(), false));
        }
        // 导航键固定排在「自定义快捷键」前
        if (caps.keys()) {
            entries.add(new MenuEntry(t("st.back"), ToolIcons.navBack(MENU_ICON),
                    sc(KeyCode.BACK_SPACE), null, actions.onBack(), false));
            entries.add(new MenuEntry(t("st.home"), ToolIcons.navHome(MENU_ICON),
                    sc(KeyCode.H, KeyCombination.SHIFT_DOWN), null, actions.onHome(), false));
            if (caps.recentTasks()) {
                entries.add(new MenuEntry(t("st.recent"), ToolIcons.navRecent(MENU_ICON),
                        sc(KeyCode.O, KeyCombination.SHIFT_DOWN), null, actions.onRecent(), false));
            }
        }
        entries.add(new MenuEntry(t("st.about"), ToolIcons.svg(ToolIcons.INFO, MENU_ICON),
                null, null, actions.onAbout(), false));
        // 快捷键展示文本由 KeyCombination 生成，保持与注册一致
        return entries.stream()
                .map(e -> new MenuEntry(e.label(), e.icon(), e.shortcut(),
                        e.shortcut() != null ? displayText((KeyCodeCombination) e.shortcut()) : null,
                        e.action(), e.checked()))
                .toList();
    }

    /** 熄屏/置顶按钮 active 高亮同步（toggle 后由 MirrorWindow 在 FX 线程调用）。 */
    public void refreshToggles() {
        markActive(".screen-off-btn", actions.screenOffState().getAsBoolean());
        markActive(".top-btn", actions.topState().getAsBoolean());
    }

    private void markActive(String styleClass, boolean active) {
        for (var node : lookupAll(styleClass)) {
            if (active) {
                node.getStyleClass().add("active");
            } else {
                node.getStyleClass().remove("active");
            }
        }
    }

    private void showMenu(Button anchor) {
        if (menu.isShowing()) {
            menu.hide();
            return;
        }
        VBox panel = buildMenuContent();
        menu.getContent().setAll(panel);
        menu.setAutoHide(true);
        var bounds = anchor.localToScreen(anchor.getLayoutBounds());
        double x = bounds.getMaxX() + 6;
        double y = bounds.getMinY();
        menu.show(anchor.getScene().getWindow(), x, y);
        // Popup 有自己的 Scene，不继承主场景样式表——必须显式拷贝，否则菜单完全无样式
        menu.getScene().getStylesheets().setAll(anchor.getScene().getStylesheets());
        // Popup 场景默认白底：圆角面板四角外露出白色直角残边——场景与根节点双双透明化
        menu.getScene().setFill(javafx.scene.paint.Color.TRANSPARENT);
        menu.getScene().getRoot().setStyle("-fx-background-color: transparent;");
        // 按停靠位置智能定位并钳回屏幕可视区（底栏向上弹出、顶栏向下弹出、右栏若靠屏幕右缘则向左弹出）
        panel.applyCss();
        panel.layout();
        double mw = panel.prefWidth(-1);
        double mh = panel.prefHeight(-1);
        var screens = Screen.getScreensForRectangle(bounds.getMinX(), bounds.getMinY(),
                Math.max(1, bounds.getWidth()), Math.max(1, bounds.getHeight()));
        var vb = (screens.isEmpty() ? Screen.getPrimary() : screens.get(0)).getVisualBounds();
        if (AppConfig.POS_BOTTOM.equals(dockPosition)) {
            x = bounds.getMinX();
            y = bounds.getMinY() - mh - 6;
        } else if (AppConfig.POS_TOP.equals(dockPosition)) {
            x = bounds.getMinX();
            y = bounds.getMaxY() + 6;
        } else if (AppConfig.POS_RIGHT.equals(dockPosition) && x + mw > vb.getMaxX()) {
            x = bounds.getMinX() - mw - 6;
        }
        x = Math.max(vb.getMinX() + 4, Math.min(x, vb.getMaxX() - mw - 4));
        y = Math.max(vb.getMinY() + 4, Math.min(y, vb.getMaxY() - mh - 4));
        menu.setX(x);
        menu.setY(y);
    }

    /** 菜单面板内容（分隔线只用于"关于"前的分组）；包可见便于离屏快照验证样式。 */
    VBox buildMenuContent() {
        VBox box = new VBox();
        box.getStyleClass().add("menu-panel");
        List<MenuEntry> entries = menuEntries();
        for (int i = 0; i < entries.size(); i++) {
            if (i == entries.size() - 1) {
                MenuEntry customize = new MenuEntry(t("st.customize"),
                        ToolIcons.svg(ToolIcons.TUNE, MENU_ICON),
                        null, null,
                        () -> {
                            if (onCustomize != null) {
                                onCustomize.run();
                            }
                        }, false);
                box.getChildren().add(menuRow(customize));
                Separator sep = new Separator();
                sep.getStyleClass().add("menu-sep");
                VBox.setMargin(sep, new Insets(6, 10, 6, 10));
                box.getChildren().add(sep);
            }
            box.getChildren().add(menuRow(entries.get(i)));
        }
        return box;
    }

    private HBox menuRow(MenuEntry entry) {
        var label = new javafx.scene.control.Label(entry.label());
        label.getStyleClass().add("menu-label");
        Region spacer = new Region();
        HBox.setHgrow(spacer, Priority.ALWAYS);
        HBox row = new HBox(iconCell(entry.icon()), label, spacer);
        row.setAlignment(Pos.CENTER_LEFT);
        row.setSpacing(10);
        row.getStyleClass().add("menu-row");
        if (entry.checked()) {
            var check = new javafx.scene.control.Label("✓");
            check.getStyleClass().add("menu-check");
            row.getChildren().add(check);
        }
        if (entry.shortcutText() != null) {
            var sc = new javafx.scene.control.Label(entry.shortcutText());
            sc.getStyleClass().add("menu-shortcut");
            row.getChildren().add(sc);
        }
        row.setOnMouseClicked(e -> {
            menu.hide();
            entry.action().run();
        });
        return row;
    }

    /** 菜单图标外套固定宽度格子（内容居中），保证各行文字起点一致。 */
    private static javafx.scene.layout.StackPane iconCell(javafx.scene.Node icon) {
        var cell = new javafx.scene.layout.StackPane(icon);
        cell.setMinWidth(MENU_ICON_CELL);
        cell.setPrefWidth(MENU_ICON_CELL);
        cell.setMaxWidth(MENU_ICON_CELL);
        return cell;
    }

    /** iconButton 的 tooltip 参数现为 i18n 资源键；钩子按实例收集，切语言即时重刷。 */
    private Button iconButton(Group icon, String tipKey) {
        Button b = new Button();
        b.setGraphic(icon);
        b.getStyleClass().add("tool-btn");
        javafx.scene.control.Tooltip tp = new javafx.scene.control.Tooltip(t(tipKey));
        prepareTooltip(tp, b);
        b.setTooltip(tp);
        langHooks.add(() -> tp.setText(t(tipKey)));
        b.setMinSize(BTN_SIZE, BTN_SIZE);
        b.setPrefSize(BTN_SIZE, BTN_SIZE);
        return b;
    }

    /** Tooltip 是独立 PopupWindow：清除场景白底及 unified-theme.css .root 矩形背景，保留圆角。 */
    static void prepareTooltip(javafx.scene.control.Tooltip tp, Node owner) {
        tp.getStyleClass().add("tool-tip");
        Runnable apply = () -> {
            javafx.scene.Scene tipScene = tp.getScene();
            if (tipScene == null) {
                return;
            }
            if (owner != null && owner.getScene() != null) {
                tipScene.getStylesheets().setAll(owner.getScene().getStylesheets());
            }
            tipScene.setFill(javafx.scene.paint.Color.TRANSPARENT);
            if (tipScene.getRoot() != null) {
                tipScene.getRoot().setStyle("-fx-background-color: transparent;");
            }
        };
        tp.setOnShowing(e -> apply.run());
        tp.setOnShown(e -> apply.run());
    }

    private Separator makeSep() {
        Separator sep = new Separator();
        sep.getStyleClass().add("tool-sep");
        if (orientation == Orientation.HORIZONTAL) {
            sep.setOrientation(Orientation.VERTICAL);
            sep.setPrefHeight(SEP_LEN);
            sep.setMinHeight(SEP_LEN);
            sep.setMaxHeight(SEP_LEN);
            VBox.setMargin(sep, new Insets(0, 2.5, 0, 2.5));
        } else {
            sep.setOrientation(Orientation.HORIZONTAL);
            sep.setPrefWidth(SEP_LEN);
            VBox.setMargin(sep, new Insets(2.5, 0, 2.5, 0));
        }
        return sep;
    }

    /** 所有菜单快捷键都以 Shortcut（⌘/Ctrl）为基 modifier，与截图样式一致。 */
    private static KeyCombination sc(KeyCode code, KeyCombination.Modifier... mods) {
        KeyCombination.Modifier[] all = new KeyCombination.Modifier[mods.length + 1];
        all[0] = KeyCombination.SHORTCUT_DOWN;
        System.arraycopy(mods, 0, all, 1, mods.length);
        return new KeyCodeCombination(code, all);
    }

    /** macOS 用 ⌘⇧⌫ 符号，其他平台用 Ctrl+Shift 文本。 */
    static String displayText(KeyCodeCombination kc) {
        boolean mac = Platform.isMac();
        StringBuilder sb = new StringBuilder();
        if (mac) {
            if (kc.getShift() == KeyCombination.ModifierValue.DOWN) sb.append('⇧');
            if (kc.getShortcut() == KeyCombination.ModifierValue.DOWN) sb.append('⌘');
            if (kc.getAlt() == KeyCombination.ModifierValue.DOWN) sb.append('⌥');
        } else {
            if (kc.getShortcut() == KeyCombination.ModifierValue.DOWN) sb.append("Ctrl+");
            if (kc.getShift() == KeyCombination.ModifierValue.DOWN) sb.append("Shift+");
            if (kc.getAlt() == KeyCombination.ModifierValue.DOWN) sb.append("Alt+");
        }
        sb.append(switch (kc.getCode()) {
            case BACK_SPACE -> mac ? "⌫" : "Backspace";
            case EQUALS -> "=";
            case MINUS -> "-";
            default -> kc.getCode().getName();
        });
        return sb.toString();
    }

    /** 供测试与外部查询：当前菜单是否弹出。 */
    public boolean isMenuShowing() {
        return menu.isShowing();
    }
}
