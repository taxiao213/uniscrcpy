package com.uniscrcpy.ui.spike;

import java.awt.image.BufferedImage;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import javax.imageio.ImageIO;

import javafx.animation.KeyFrame;
import javafx.animation.KeyValue;
import javafx.animation.PauseTransition;
import javafx.animation.Timeline;
import javafx.application.Application;
import javafx.geometry.HPos;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.geometry.Side;
import javafx.scene.Scene;
import javafx.scene.SnapshotParameters;
import javafx.scene.control.Button;
import javafx.scene.control.ComboBox;
import javafx.scene.control.ContentDisplay;
import javafx.scene.control.ContextMenu;
import javafx.scene.control.Label;
import javafx.scene.control.MenuItem;
import javafx.scene.control.ScrollPane;
import javafx.scene.control.SeparatorMenuItem;
import javafx.scene.control.Slider;
import javafx.scene.control.TextField;
import javafx.scene.control.ToggleButton;
import javafx.scene.control.ToggleGroup;
import javafx.scene.control.Tooltip;
import javafx.scene.image.WritableImage;
import javafx.scene.layout.Border;
import javafx.scene.layout.BorderStroke;
import javafx.scene.layout.BorderStrokeStyle;
import javafx.scene.layout.BorderWidths;
import javafx.scene.layout.ColumnConstraints;
import javafx.scene.layout.CornerRadii;
import javafx.scene.layout.FlowPane;
import javafx.scene.layout.GridPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Pane;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.VBox;
import javafx.scene.layout.BorderPane;
import javafx.scene.Cursor;
import javafx.scene.paint.Color;
import javafx.scene.shape.SVGPath;
import javafx.scene.shape.StrokeLineCap;
import javafx.scene.shape.StrokeLineJoin;
import javafx.scene.text.Text;
import javafx.scene.text.TextFlow;
import javafx.stage.Stage;
import javafx.util.Duration;

/**
 * 主题 Spike：用 JavaFX 复刻设计稿（design/ui-mockup-v1.html v4）控制中心第一屏，
 * 验证 unified-theme.css 能否 1:1 呈现 HTML 视觉。可丢弃代码，主题 CSS 是要留下的资产。
 *
 * 运行：
 *   mvn javafx:run -Djavafx.mainClass=com.uniscrcpy.ui.spike.ThemeSpike$ThemeSpikeApp
 *   或 mvn org.codehaus.mojo:exec-maven-plugin:3.1.0:java -Dexec.mainClass=com.uniscrcpy.ui.spike.ThemeSpike
 * 启动 0.8s 后自动把界面快照写到 target/theme-spike.png 供比对。
 *
 * @Author: taxiao
 * Github: https://github.com/taxiao213
 */
public final class ThemeSpike {

    private ThemeSpike() {
    }

    public static void main(String[] args) {
        Application.launch(ThemeSpikeApp.class, args);
    }

    public static class ThemeSpikeApp extends Application {

        /** 验证模式：程序化 arm 若干控件，让快照拍到按压/选中态外观（验证完置 false） */
        private static final boolean DEBUG_ARM = false;

        /** 给 seg 容器的首/末按钮打上圆角样式类 */
        private static void applySeg(HBox seg) {
            List<javafx.scene.Node> kids = seg.getChildren();
            if (kids.isEmpty()) {
                return;
            }
            kids.get(0).getStyleClass().add("seg-first");
            kids.get(kids.size() - 1).getStyleClass().add("seg-last");
        }

        // ================= 简易图标工厂（stroke 2px 圆角 feather 风格；平台标为填充路径） =================
        private record Seg(String path, boolean fill) {
        }

        private static final Map<String, List<Seg>> ICONS = Map.ofEntries(
                Map.entry("search", List.of(new Seg("M11 4a7 7 0 1 1 0 14 7 7 0 0 1 0-14M16.5 16.5 21 21", false))),
                Map.entry("refresh", List.of(new Seg("M23 4v6h-6M1 20v-6h6M3.51 9a9 9 0 0 1 14.85-3.36L23 10M1 14l4.64 4.36A9 9 0 0 0 20.49 15", false))),
                Map.entry("gear", List.of(new Seg("M12 8.8a3.2 3.2 0 1 0 0 6.4 3.2 3.2 0 0 0 0-6.4M12 2.5v3M12 18.5v3M5 5l2.1 2.1M16.9 16.9 19 19M2.5 12h3M18.5 12h3M5 19l2.1-2.1M16.9 7.1 19 5", false))),
                Map.entry("camera", List.of(new Seg("M23 19a2 2 0 0 1-2 2H3a2 2 0 0 1-2-2V8a2 2 0 0 1 2-2h4l2-3h6l2 3h4a2 2 0 0 1 2 2zM12 9a4 4 0 1 0 0 8 4 4 0 0 0 0-8", false))),
                Map.entry("rec", List.of(new Seg("M12 3a9 9 0 1 0 0 18 9 9 0 0 0 0-18", false), new Seg("M12 8a4 4 0 1 0 0 8 4 4 0 0 0 0-8", true))),
                Map.entry("home", List.of(new Seg("M3 9l9-7 9 7v11a2 2 0 0 1-2 2H5a2 2 0 0 1-2-2zM9 22V12h6v10", false))),
                Map.entry("recents", List.of(new Seg("M3 3h7v7H3zM14 3h7v7h-7zM3 14h7v7H3zM14 14h7v7h-7z", false))),
                Map.entry("volup", List.of(new Seg("M11 5 6 9H2v6h4l5 4zM15.54 8.46a5 5 0 0 1 0 7.07M19.07 4.93a10 10 0 0 1 0 14.14", false))),
                Map.entry("voldown", List.of(new Seg("M11 5 6 9H2v6h4l5 4zM15.54 8.46a5 5 0 0 1 0 7.07", false))),
                Map.entry("more", List.of(new Seg("M5 12h.01M12 12h.01M19 12h.01", false))),
                Map.entry("pin", List.of(new Seg("M12 17v5M9 3h6l1.2 6.8L18.5 12h-13l2.3-2.2z", false))),
                Map.entry("plus", List.of(new Seg("M12 5v14M5 12h14", false))),
                Map.entry("wifi", List.of(new Seg("M1.42 9a16 16 0 0 1 21.16 0M5 12.55a11 11 0 0 1 14.08 0M8.53 16.11a6 6 0 0 1 6.95 0M12 20h.01", false))),
                Map.entry("monitor", List.of(new Seg("M2 3h20v14H2zM8 21h8M12 17v4", false), new Seg("M10 7.5l5 2.8-5 2.8z", true))),
                Map.entry("layers", List.of(new Seg("M12 2 2 7l10 5 10-5zM2 17l10 5 10-5M2 12l10 5 10-5", false))),
                Map.entry("chev", List.of(new Seg("M6 9l6 6 6-6", false))),
                Map.entry("list", List.of(new Seg("M9 6h11M9 12h11M9 18h11M4.5 6h.01M4.5 12h.01M4.5 18h.01", false))),
                Map.entry("android", List.of(new Seg("M5.5 16a6.5 6.5 0 0 1 13 0v.6h-13z", true),
                        new Seg("M7 7.6 5.6 5.2M17 7.6l1.4-2.4", false))),
                Map.entry("harmony", List.of(new Seg("M12 3.3a3.1 3.1 0 1 0 0 6.2 3.1 3.1 0 0 0 0-6.2M12 14.5a3.1 3.1 0 1 0 0 6.2 3.1 3.1 0 0 0 0-6.2M6.4 8.9a3.1 3.1 0 1 0 0 6.2 3.1 3.1 0 0 0 0-6.2M17.6 8.9a3.1 3.1 0 1 0 0 6.2 3.1 3.1 0 0 0 0-6.2", true))),
                Map.entry("apple", List.of(new Seg("M16.36 12.79c.03 2.79 2.44 3.72 2.47 3.73-.02.06-.39 1.32-1.27 2.62-.77 1.12-1.56 2.24-2.82 2.26-1.23.02-1.63-.73-3.04-.73s-1.85.71-3.02.75c-1.21.05-2.14-1.21-2.91-2.32C4.28 16.75 3.02 12.35 4.85 9.4c.91-1.46 2.54-2.39 4.3-2.41 1.19-.02 2.3.8 3.03.8.73 0 2.09-.99 3.52-.84.6.02 2.29.24 3.17 1.83-.08.05-1.89 1.11-1.87 3.3M14.15 5.34c.65-.79 1.09-1.89.97-2.99-.94.04-2.08.63-2.75 1.42-.6.7-1.13 1.82-.99 2.89 1.05.08 2.12-.53 2.77-1.32", true))));

        /**
         * 图标 = 固定尺寸 Pane 内放归一化后的 SVGPath。
         * 对齐策略同 ToolIcons：按全部路径的联合包围盒归一化缩放到目标边长，
         * 再把包围盒中心平移到容器中心——不同图标的墨迹都严格居中且视觉大小一致。
         */
        private static Pane icon(String name, double size, Color color) {
            Pane holder = new Pane();
            holder.setPrefSize(size, size);
            holder.setMinSize(size, size);
            holder.setMaxSize(size, size);
            List<Seg> segs = ICONS.get(name);
            if (segs == null) {
                System.out.println("[ThemeSpike] unknown icon: " + name);
                return holder;
            }
            List<SVGPath> paths = new ArrayList<>();
            double minX = Double.MAX_VALUE, minY = Double.MAX_VALUE;
            double maxX = -Double.MAX_VALUE, maxY = -Double.MAX_VALUE;
            for (Seg s : segs) {
                SVGPath p = new SVGPath();
                p.setContent(s.path());
                p.setStroke(s.fill() ? null : color);
                p.setStrokeWidth(s.fill() ? 0 : 2.0);
                p.setStrokeLineCap(StrokeLineCap.ROUND);
                p.setStrokeLineJoin(StrokeLineJoin.ROUND);
                p.setFill(s.fill() ? color : Color.TRANSPARENT);
                javafx.geometry.Bounds b = p.getLayoutBounds();
                minX = Math.min(minX, b.getMinX());
                minY = Math.min(minY, b.getMinY());
                maxX = Math.max(maxX, b.getMaxX());
                maxY = Math.max(maxY, b.getMaxY());
                paths.add(p);
            }
            double maxDim = Math.max(maxX - minX, maxY - minY);
            if (maxDim <= 0) {
                return holder;
            }
            double k = size / maxDim;
            double cx = (minX + maxX) / 2.0;
            double cy = (minY + maxY) / 2.0;
            for (int i = 0; i < paths.size(); i++) {
                SVGPath p = paths.get(i);
                // 显式 Transform 列表（先缩放、后平移）——不能用 setScaleX 便利方法，
                // 它的缩放中心是节点自身包围盒中心，会让"绕原点缩放+平移居中"的公式失效
                p.getTransforms().setAll(
                        javafx.scene.transform.Transform.scale(k, k),
                        javafx.scene.transform.Transform.translate(size / 2.0 - cx * k,
                                size / 2.0 - cy * k));
                if (!segs.get(i).fill()) {
                    p.setStrokeWidth(2.0 / k);
                }
                holder.getChildren().add(p);
            }
            return holder;
        }

        private static Label label(String text, String... classes) {
            Label l = new Label(text);
            for (String c : classes) {
                l.getStyleClass().add(c);
            }
            return l;
        }

        private static Button btn(String text, String cls, String iconName) {
            Button b = new Button(text);
            b.getStyleClass().add("btn");
            for (String c : cls.split(" ")) {
                b.getStyleClass().add(c);
            }
            if (iconName != null) {
                Color ic = cls.contains("primary") ? Color.WHITE : Color.web("#c6cdd9");
                b.setGraphic(icon(iconName, 14, ic));
                b.setContentDisplay(text == null || text.isEmpty()
                        ? ContentDisplay.GRAPHIC_ONLY : ContentDisplay.LEFT);
                b.setGraphicTextGap(6);
            }
            return b;
        }

        private Button iconBtn(String icon, String tip) {
            Button b = new Button();
            b.getStyleClass().add("iconbtn");
            b.setGraphic(icon(icon, 15, Color.web("#9aa3b2")));
            b.setContentDisplay(ContentDisplay.GRAPHIC_ONLY);
            b.setTooltip(new Tooltip(tip));
            return b;
        }

        private Region dot(Color c) {
            Region r = new Region();
            r.setPrefSize(8, 8);
            r.setMaxSize(8, 8);
            r.setStyle("-fx-background-color: " + toHex(c) + "; -fx-background-radius: 999;");
            return r;
        }

        private static String toHex(Color c) {
            return String.format("#%02x%02x%02x", (int) (c.getRed() * 255),
                    (int) (c.getGreen() * 255), (int) (c.getBlue() * 255));
        }

        private record DeviceCard(String platform, String name, String sub, String linkType,
                                  String stateText, boolean live, List<String> tags,
                                  String primary, boolean primaryDisabled, String primaryTip,
                                  String ghost, boolean ghostDisabled, String ghostTip) {
        }

        private final List<Label> pulseNodes = new ArrayList<>();
        private final List<VBox> groups = new ArrayList<>();
        private VBox cardsAndroid;
        private VBox cardsHarmony;
        private VBox cardsIos;
        private VBox rowsAndroid;
        private VBox rowsHarmony;

        @Override
        public void start(Stage stage) {
            VBox top = new VBox(buildTitlebar(), buildToolbar());

            BorderPane root = new BorderPane();
            root.getStyleClass().add("app-bg");
            root.setTop(top);
            root.setCenter(buildBody());
            root.setBottom(buildStatusbar());

            Scene scene = new Scene(root, 1180, 780);
            scene.getStylesheets().add(getClass().getResource("/css/unified-theme.css").toExternalForm());
            stage.setScene(scene);
            stage.setTitle("UniScrcpy 控制中心 — JavaFX 主题 Spike");
            stage.show();
            stage.centerOnScreen();
            switchView(false); // 默认卡片视图：隐藏紧凑列表行

            // 「投屏中」徽标脉冲动画（对应 HTML 的 pulse）
            for (Label l : pulseNodes) {
                Timeline tl = new Timeline(
                        new KeyFrame(Duration.ZERO, new KeyValue(l.opacityProperty(), 1)),
                        new KeyFrame(Duration.millis(800), new KeyValue(l.opacityProperty(), 0.35)),
                        new KeyFrame(Duration.millis(1600), new KeyValue(l.opacityProperty(), 1)));
                tl.setCycleCount(Timeline.INDEFINITE);
                tl.play();
            }

            // 自查快照
            PauseTransition pt = new PauseTransition(Duration.millis(800));
            pt.setOnFinished(e -> {
                try {
                    SnapshotParameters sp = new SnapshotParameters();
                    sp.setTransform(javafx.scene.transform.Transform.scale(2, 2));
                    WritableImage img = root.snapshot(sp, null);
                    int w = (int) img.getWidth();
                    int h = (int) img.getHeight();
                    BufferedImage bi = new BufferedImage(w, h, BufferedImage.TYPE_INT_ARGB);
                    for (int y = 0; y < h; y++) {
                        for (int x = 0; x < w; x++) {
                            bi.setRGB(x, y, img.getPixelReader().getArgb(x, y));
                        }
                    }
                    ImageIO.write(bi, "png", Path.of("target", "theme-spike.png").toFile());
                    System.out.println("[ThemeSpike] snapshot saved to target/theme-spike.png");
                } catch (Exception ex) {
                    System.out.println("[ThemeSpike] snapshot failed: " + ex);
                }
            });
            pt.play();
        }

        // ================= 标题栏 =================
        private HBox buildTitlebar() {
            HBox bar = new HBox();
            bar.getStyleClass().add("titlebar");
            bar.setPrefHeight(40);
            bar.setAlignment(Pos.CENTER_LEFT);
            HBox left = new HBox();
            left.setAlignment(Pos.CENTER_LEFT);
            HBox.setHgrow(left, Priority.ALWAYS);
            HBox center = new HBox(label("UniScrcpy 控制中心", "title"));
            center.setAlignment(Pos.CENTER);
            HBox.setHgrow(center, Priority.ALWAYS);
            HBox right = new HBox(6, iconBtn("pin", "窗口置顶"), iconBtn("gear", "设置"));
            right.setAlignment(Pos.CENTER_RIGHT);
            HBox.setHgrow(right, Priority.ALWAYS);
            bar.getChildren().addAll(left, center, right);
            return bar;
        }

        // ================= 主工具栏 =================
        private HBox buildToolbar() {
            HBox box = new HBox(10);
            box.getStyleClass().add("main-toolbar");
            box.setAlignment(Pos.CENTER_LEFT);

            // 搜索胶囊
            HBox search = new HBox(8);
            search.getStyleClass().add("search-pill");
            search.setAlignment(Pos.CENTER_LEFT);
            search.setPrefWidth(220);
            search.getChildren().add(icon("search", 14, Color.web("#6b7484")));
            TextField q = new TextField();
            q.setPromptText("搜索设备 / 序列号 / IP");
            search.getChildren().add(q);
            box.getChildren().add(search);

            // 平台筛选 chips
            ToggleGroup tg = new ToggleGroup();
            String[][] chipDefs = {{"all", "全部 5"}, {"android", "Android 3"},
                    {"harmony", "HarmonyOS 2"}, {"ios", "iOS 0"}};
            for (int i = 0; i < chipDefs.length; i++) {
                ToggleButton c = new ToggleButton(chipDefs[i][1]);
                c.getStyleClass().add("chip");
                c.setToggleGroup(tg);
                c.setSelected(i == 0);
                String key = chipDefs[i][0];
                c.setOnAction(e -> filter(key));
                if (DEBUG_ARM && i == 1) {
                    c.arm();
                }
                box.getChildren().add(c);
            }

            Region grow = new Region();
            HBox.setHgrow(grow, Priority.ALWAYS);
            Button wireless = btn("无线连接", "btn-ghost accent", "wifi");
            Button refresh = btn("刷新设备", "btn-ghost", "refresh");
            Button batch = btn("一键批量投屏", "btn-primary", "monitor");
            if (DEBUG_ARM) {
                wireless.arm();
                refresh.arm();
                batch.arm();
            }
            box.getChildren().addAll(grow, wireless, refresh, batch);
            return box;
        }

        private void filter(String platform) {
            for (VBox g : groups) {
                String p = (String) g.getUserData();
                boolean show = platform.equals("all") || p.equals(platform);
                g.setVisible(show);
                g.setManaged(show);
            }
        }

        // ================= 主体 =================
        private HBox buildBody() {
            HBox body = new HBox();
            VBox devices = buildDevices();
            devices.setPadding(new Insets(16, 18, 16, 18));
            ScrollPane devScroll = scroll(devices);
            HBox.setHgrow(devScroll, Priority.ALWAYS);

            VBox side = buildSide();
            side.setPrefWidth(340);
            side.setMinWidth(340);
            side.setBorder(new Border(new BorderStroke(Color.web("#ffffff14"),
                    BorderStrokeStyle.SOLID, CornerRadii.EMPTY, new BorderWidths(0, 0, 0, 1))));
            ScrollPane sideScroll = scroll(side);
            sideScroll.setPrefWidth(340);
            sideScroll.setMinWidth(340);

            body.getChildren().addAll(devScroll, sideScroll);
            return body;
        }

        private ScrollPane scroll(javafx.scene.Node content) {
            ScrollPane sp = new ScrollPane(content);
            sp.setFitToWidth(true);
            sp.setHbarPolicy(ScrollPane.ScrollBarPolicy.NEVER);
            sp.getStyleClass().add("surface");
            return sp;
        }

        // ================= 设备区 =================
        private VBox buildDevices() {
            VBox box = new VBox(4);
            box.getChildren().add(buildDevTools());
            box.getChildren().addAll(
                    group("android", "Android", "· 3 台在线", "adb 35.0.2 · scrcpy-server 3.1 内置",
                            androidCards(), androidRows()),
                    group("harmony", "HarmonyOS NEXT", "· 2 台在线", "hdc（四平台内置）· hosScrcpy 1.0.20-beta",
                            harmonyCards(), harmonyRows()),
                    group("ios", "iOS", "· 预留槽位", "AirPlay 只读投屏起步（架构文档 §4.3）",
                            iosCard(), null));
            return box;
        }

        private HBox buildDevTools() {
            HBox box = new HBox(10);
            box.setPadding(new Insets(0, 0, 12, 0));
            box.setAlignment(Pos.CENTER_LEFT);
            box.getChildren().add(label("在线 5 · 投屏中 2", "muted"));
            Label stat = label("分组可折叠 · 列表模式支持数百台（虚拟滚动）", "faint");
            Region grow = new Region();
            HBox.setHgrow(grow, Priority.ALWAYS);
            HBox right = new HBox(stat);
            right.setAlignment(Pos.CENTER_RIGHT);
            HBox.setHgrow(right, Priority.ALWAYS);

            ToggleGroup tg = new ToggleGroup();
            ToggleButton cards = segToggle("recents", "卡片", tg, true);
            ToggleButton list = segToggle("list", "列表", tg, false);
            cards.setOnAction(e -> switchView(false));
            list.setOnAction(e -> switchView(true));
            if (DEBUG_ARM) {
                list.arm();
            }
            HBox seg = new HBox(cards, list);
            seg.getStyleClass().add("seg");
            applySeg(seg);
            box.getChildren().addAll(grow, right, seg);
            return box;
        }

        private ToggleButton segToggle(String icon, String text, ToggleGroup tg, boolean selected) {
            ToggleButton b = new ToggleButton(text);
            b.setToggleGroup(tg);
            b.setSelected(selected);
            b.setGraphic(icon(icon, 12, Color.web("#c6cdd9")));
            b.setGraphicTextGap(5);
            return b;
        }

        private void switchView(boolean listMode) {
            setView(cardsAndroid, rowsAndroid, listMode);
            setView(cardsHarmony, rowsHarmony, listMode);
            cardsIos.setVisible(!listMode);
            cardsIos.setManaged(!listMode);
        }

        private void setView(VBox cards, VBox rows, boolean listMode) {
            cards.setVisible(!listMode);
            cards.setManaged(!listMode);
            if (rows != null) {
                rows.setVisible(listMode);
                rows.setManaged(listMode);
            }
        }

        private VBox group(String platform, String title, String cnt, String hint,
                           VBox cards, VBox rows) {
            VBox g = new VBox(6);
            g.setUserData(platform);
            g.setPadding(new Insets(0, 0, 10, 0));
            Color pc = Color.web(switch (platform) {
                case "android" -> "#34d399";
                case "harmony" -> "#38bdf8";
                default -> "#d1d5db";
            });

            Pane chevHolder = icon("chev", 13, Color.web("#6b7484"));
            SVGPath chev = (SVGPath) chevHolder.getChildren().get(0);

            HBox head = new HBox(8);
            head.setAlignment(Pos.CENTER_LEFT);
            Label lh = label(hint, "faint");
            Region grow = new Region();
            HBox.setHgrow(grow, Priority.ALWAYS);
            head.getChildren().addAll(chevHolder, dot(pc), label(title, "muted", "group-title"),
                    label(cnt, "faint"), grow, lh);
            head.setPadding(new Insets(2, 0, 2, 0));
            head.setCursor(Cursor.HAND);
            head.setOnMouseClicked(e -> {
                boolean show = !cards.isVisible();
                cards.setVisible(show);
                cards.setManaged(show);
                if (rows != null) {
                    rows.setVisible(show && isListMode());
                    rows.setManaged(rows.isVisible());
                }
                chev.setRotate(show ? 0 : -90);
            });

            g.getChildren().add(head);
            g.getChildren().add(cards);
            if (rows != null) {
                g.getChildren().add(rows);
            }
            groups.add(g);
            return g;
        }

        private boolean isListMode() {
            return !cardsAndroid.isVisible();
        }

        // ================= 卡片 =================
        private VBox androidCards() {
            cardsAndroid = new VBox();
            GridPane grid = new GridPane(10, 10);
            for (int i = 0; i < 3; i++) {
                ColumnConstraints cc = new ColumnConstraints();
                cc.setHgrow(Priority.ALWAYS);
                cc.setHalignment(HPos.LEFT);
                grid.getColumnConstraints().add(cc);
            }
            grid.add(card(new DeviceCard("android", "小米 14", "2201123C", "USB", "投屏中 ×1", true,
                    List.of("H.264 硬编", "音频 AAC"), "再开一窗", false, "同一设备可开多个窗口（独立端口 + scid）",
                    "断开", false, null)), 0, 0);
            grid.add(card(new DeviceCard("android", "Pixel 8", "192.168.1.23:5555", "WLAN", "已连接 · 空闲", false,
                    List.of("空闲"), "投屏", false, null, "断开", false, "adb disconnect 192.168.1.23:5555")), 1, 0);
            grid.add(card(new DeviceCard("android", "Redmi K60", "USB · offline（授权弹窗待确认）", "USB", "离线", false,
                    List.of(), "投屏", true, null, null, true, null)), 2, 0);
            cardsAndroid.getChildren().add(grid);
            return cardsAndroid;
        }

        private VBox harmonyCards() {
            cardsHarmony = new VBox();
            GridPane grid = new GridPane(10, 10);
            for (int i = 0; i < 3; i++) {
                ColumnConstraints cc = new ColumnConstraints();
                cc.setHgrow(Priority.ALWAYS);
                grid.getColumnConstraints().add(cc);
            }
            grid.add(card(new DeviceCard("harmony", "Mate 60 Pro", "5KRUT25421010222", "USB", "投屏中 ×1", true,
                    List.of("H.264", "uitest/uinput 通道", "⚠ 异常 2"), "再开一窗", true,
                    "鸿蒙同设备多开受设备侧单例限制，验证通过后放开", "断开", false, null)), 0, 0);
            grid.add(card(new DeviceCard("harmony", "Pura 70", "192.168.1.36:10123", "WLAN", "已连接 · 空闲", false,
                    List.of(), "投屏", false, null, "断开", false, "hdc tconn 192.168.1.36:10123 -remove")), 1, 0);
            cardsHarmony.getChildren().add(grid);
            return cardsHarmony;
        }

        private VBox iosCard() {
            cardsIos = new VBox();
            HBox c = new HBox(10);
            c.setPadding(new Insets(12, 13, 12, 13));
            c.getStyleClass().addAll("card", "dashed");
            c.setBorder(new Border(new BorderStroke(Color.web("#ffffff22"),
                    BorderStrokeStyle.DASHED, CornerRadii.EMPTY, new BorderWidths(1))));
            VBox text = new VBox(2,
                    label("iOS 适配器 · 规划中", "dev-name"),
                    label("USB 只读投屏（QuickTime over usbmuxd）· 远控无公开 API，届时按能力矩阵仅开放观看", "dev-sub"));
            Button wait = btn("等待适配", "btn-primary", null);
            wait.setDisable(true);
            VBox ops = new VBox(wait);
            ops.setAlignment(Pos.CENTER_LEFT);
            c.getChildren().addAll(icon("apple", 18, Color.web("#d1d5db")), text, ops);
            cardsIos.getChildren().add(c);
            return cardsIos;
        }

        private VBox card(DeviceCard d) {
            VBox card = new VBox(8);
            card.getStyleClass().add("card");
            if (d.live()) {
                card.getStyleClass().add("live");
            }
            if (d.stateText().startsWith("离线")) {
                card.getStyleClass().add("off");
            }
            card.setMaxWidth(Double.MAX_VALUE);
            Color pc = Color.web(d.platform().equals("android") ? "#34d399" : "#38bdf8");

            HBox top = new HBox(9);
            top.setAlignment(Pos.CENTER_LEFT);
            VBox names = new VBox(2, label(d.name(), "dev-name"), label(d.linkType() + " · " + d.sub(), "dev-sub"));
            top.getChildren().addAll(icon(d.platform(), 18, pc), names);

            HBox meta = new HBox(6);
            meta.setAlignment(Pos.CENTER_LEFT);
            String variant = d.live() ? "badge-live"
                    : (d.stateText().startsWith("离线") ? "badge-off" : "badge-idle");
            Label state = label(d.stateText(), "badge", variant);
            if (d.live()) {
                pulseNodes.add(state);
            }
            meta.getChildren().add(state);
            for (String t : d.tags()) {
                Label tag = label(t, "tag");
                if (t.startsWith("⚠")) {
                    tag.getStyleClass().add("tag-warn");
                }
                meta.getChildren().add(tag);
            }

            // 操作行（三层级：主操作唯一 → 次操作描边 → ⋯ 菜单）
            HBox ops = new HBox(8);
            ops.setAlignment(Pos.CENTER_LEFT);
            Button p = btn(d.primary(), "btn-primary", d.primary().contains("开") ? "plus" : "monitor");
            p.setDisable(d.primaryDisabled());
            if (d.primaryTip() != null) {
                p.setTooltip(new Tooltip(d.primaryTip()));
            }
            ops.getChildren().add(p);
            if (d.ghost() != null) {
                Button g = btn(d.ghost(), "btn-ghost", null);
                g.setDisable(d.ghostDisabled());
                if (d.ghostTip() != null) {
                    g.setTooltip(new Tooltip(d.ghostTip()));
                }
                ops.getChildren().add(g);
            }
            Region grow = new Region();
            HBox.setHgrow(grow, Priority.ALWAYS);
            Button more = iconBtn("more", "更多操作");
            more.setOnAction(e -> moreMenu().show(more, Side.BOTTOM, 0, 4));
            ops.getChildren().addAll(grow, more);

            card.getChildren().addAll(top, meta, ops);
            return card;
        }

        /** 卡片 ⋯ 菜单（验证 ContextMenu 深色样式） */
        private ContextMenu moreMenu() {
            ContextMenu menu = new ContextMenu();
            MenuItem pin = item("pin", "窗口置顶");
            MenuItem rename = item("pin", "重命名…");
            MenuItem diag = item("rec", "诊断日志导出");
            Label badge = label("2", "tag", "tag-warn");
            HBox diagG = new HBox(6, icon("rec", 13, Color.web("#9aa3b2")), badge);
            diagG.setAlignment(Pos.CENTER_LEFT);
            diag.setGraphic(diagG);
            MenuItem push = item("clip", "推送文件…");
            MenuItem apk = item("plus", "安装 APK…");
            MenuItem keymap = item("layers", "键鼠映射脚本…");
            MenuItem close = item("x", "结束全部会话");
            menu.getItems().addAll(pin, rename, diag, new SeparatorMenuItem(), push, apk, keymap, new SeparatorMenuItem(), close);
            return menu;
        }

        private MenuItem item(String icon, String text) {
            MenuItem mi = new MenuItem(text);
            mi.setGraphic(icon(icon, 13, Color.web("#9aa3b2")));
            return mi;
        }

        // ================= 紧凑列表 =================
        private VBox androidRows() {
            rowsAndroid = new VBox(6);
            rowsAndroid.getChildren().addAll(
                    drow("android", "小米 14", "2201123C · H.264 硬编 · 音频 AAC", "USB",
                            "投屏中 ×1 · 59fps", true, "再开一窗", false),
                    drow("android", "Pixel 8", "192.168.1.23:5555", "WLAN",
                            "已连接 · 空闲", false, "投屏", false),
                    drow("android", "Redmi K60", "USB · offline（授权弹窗待确认）", "USB",
                            "离线", false, "投屏", true));
            return rowsAndroid;
        }

        private VBox harmonyRows() {
            rowsHarmony = new VBox(6);
            rowsHarmony.getChildren().addAll(
                    drow("harmony", "Mate 60 Pro", "5KRUT25421010222 · H.264 · uitest/uinput", "USB",
                            "投屏中 ×1 · 57fps", true, "再开一窗", true),
                    drow("harmony", "Pura 70", "192.168.1.36:10123", "WLAN",
                            "已连接 · 空闲", false, "投屏", false));
            return rowsHarmony;
        }

        private HBox drow(String platform, String name, String addr, String link,
                          String state, boolean live, String primary, boolean primaryDisabled) {
            HBox row = new HBox(10);
            row.getStyleClass().add("drow");
            if (live) {
                row.getStyleClass().add("live");
            }
            row.setAlignment(Pos.CENTER_LEFT);
            Color pc = Color.web(platform.equals("android") ? "#34d399" : "#38bdf8");
            Label n = label(name, "dev-name");
            n.setPrefWidth(104);
            n.setMinWidth(104);
            Label a = label(addr, "addr");
            a.setMaxWidth(Double.MAX_VALUE);
            HBox.setHgrow(a, Priority.ALWAYS);
            Label s = label(state, "badge", live ? "badge-live" : "badge-idle");
            if (live) {
                pulseNodes.add(s);
            }
            HBox ops = new HBox(6);
            ops.setAlignment(Pos.CENTER_RIGHT);
            Button p = btn(primary, "btn-primary", primary.contains("开") ? "plus" : "monitor");
            p.setDisable(primaryDisabled);
            ops.getChildren().addAll(p, btn("断开", "btn-ghost", null), iconBtn("more", "更多操作"));
            row.getChildren().addAll(dot(pc), n, a, label(link, "faint"), s, ops);
            return row;
        }

        // ================= 右栏 =================
        private VBox buildSide() {
            VBox side = new VBox(12);
            side.setPadding(new Insets(14));
            side.setFillWidth(true);

            // ① 连接设备
            VBox p1 = panel("wifi", "连接设备", "USB 插线自动发现");
            GridPane g1 = new GridPane(10, 8);
            ColumnConstraints cc = new ColumnConstraints();
            cc.setHgrow(Priority.ALWAYS);
            g1.getColumnConstraints().add(cc);
            ToggleGroup platTg = new ToggleGroup();
            ToggleButton tbAndroid = segTxt("Android", true);
            ToggleButton tbHarmony = segTxt("HarmonyOS", false);
            ToggleButton tbIos = segTxt("iOS", false);
            tbAndroid.setToggleGroup(platTg);
            tbHarmony.setToggleGroup(platTg);
            tbIos.setToggleGroup(platTg);
            HBox seg1 = new HBox(tbAndroid, tbHarmony, tbIos);
            seg1.getStyleClass().add("seg");
            applySeg(seg1);
            g1.add(label("设备平台", "muted"), 0, 0);
            g1.add(seg1, 1, 0);
            TextField ip = new TextField("192.168.1.36:10123");
            ip.getStyleClass().add("ip-field");
            ip.setPromptText("IP:端口（手机无线调试页显示）");
            ip.setMaxWidth(Double.MAX_VALUE);
            HBox.setHgrow(ip, Priority.ALWAYS);
            HBox ipRow = new HBox(8, ip, btn("连接", "btn-primary", null));
            ipRow.setAlignment(Pos.CENTER_LEFT);
            g1.add(ipRow, 0, 1, 2, 1);
            p1.getChildren().add(g1);
            FlowPane chips = new FlowPane(6, 6);
            chips.getChildren().addAll(label("192.168.1.23:5555 · Pixel 8", "addr-chip"),
                    label("192.168.1.36:10123 · Pura 70", "addr-chip"));
            p1.getChildren().add(chips);
            p1.getChildren().add(new TextFlow(
                    text("按所选平台自动选择命令：Android 走 adb connect，鸿蒙走 hdc tconn（两套协议不做自动猜测）。连接成功即出现在对应分组；不再使用时在设备卡片上点「断开」，地址自动记忆供下次使用。", "panel-hint-t")));

            // ② 投屏参数
            VBox p2 = panel("gear", "投屏参数", "新会话生效 · 双平台共用");
            p2.getChildren().add(label("通用（Android / HarmonyOS）", "subhead"));
            p2.getChildren().add(paramRow("分辨率上限", comboBox("480p", "720p", "1080p", "原始")));
            Slider slider = new Slider(2, 40, 12);
            Label slv = label("12 Mbps", "h-num", "muted");
            slider.valueProperty().addListener((o, ov, nv) -> slv.setText((int) (double) nv + " Mbps"));
            slider.setMaxWidth(130);
            p2.getChildren().add(paramRow("码率", new HBox(8, slider, slv)));
            p2.getChildren().add(paramRow("帧率上限", comboBox("30", "60", "120")));
            p2.getChildren().add(paramRow("解码器", segOf("自动", "软解", "硬解")));
            p2.getChildren().add(label("● Android 专属", "subhead"));
            p2.getChildren().add(paramRow("连接通道", segOf("reverse", "forward")));
            p2.getChildren().add(paramRow("同设备多开", segOf("允许", "单实例")));
            p2.getChildren().add(label("● HarmonyOS 专属", "subhead"));
            p2.getChildren().add(paramRow("ASCII 打字快通道", segOf("开", "关")));
            p2.getChildren().add(paramRow("键码表", label("内置 · 真机标定", "tag")));
            Button save = btn("保存为默认配置", "btn-ghost", null);
            save.setMaxWidth(Double.MAX_VALUE);
            p2.getChildren().add(save);

            // ③ 批量控制
            VBox p3 = panel("layers", "批量控制", "全选 / 清除");
            p3.getChildren().add(new HBox(6, label("小米 14", "sel-chip"), label("Mate 60 Pro", "sel-chip")));
            GridPane batch = new GridPane(4, 4);
            String[][] batchBtns = {{"camera", "截图"}, {"pin", "返回"}, {"home", "主页"},
                    {"recents", "任务"}, {"volup", "音量+"}, {"voldown", "音量-"}};
            for (int i = 0; i < batchBtns.length; i++) {
                VBox b = new VBox(2);
                b.setAlignment(Pos.CENTER);
                b.setPadding(new Insets(3, 4, 3, 4));
                b.getChildren().addAll(icon(batchBtns[i][0], 13, Color.web("#9aa3b2")),
                        label(batchBtns[i][1], "faint"));
                b.setOnMouseEntered(e -> b.setStyle("-fx-background-color: rgba(91,140,255,0.14); -fx-background-radius: 8;"));
                b.setOnMouseExited(e -> b.setStyle(""));
                b.setCursor(Cursor.HAND);
                batch.add(b, i % 6, 0);
            }
            p3.getChildren().add(batch);
            p3.getChildren().add(label("主机模式：跟随主控设备的键鼠事件流，按各设备分辨率独立换算注入。", "panel-hint"));

            // ④ 运行日志
            VBox p4 = panel("rec", "运行日志", null);
            VBox.setVgrow(p4, Priority.ALWAYS);
            TextFlow log = new TextFlow(
                    logLine("09:40:56", "INFO", "[harmony] hdc tconn 192.168.1.36:10123 → Connect OK", false),
                    logLine("09:40:58", "INFO", "[android] adb connect 192.168.1.23:5555 → connected", false),
                    logLine("09:41:02", "INFO", "[android:2201123C] 会话 #1 建立 · reverse tcp:27183", false),
                    logLine("09:41:05", "INFO", "[harmony:5KRUT…] 会话 #2 建立 · fport → scrcpy_grpc_socket", false),
                    logLine("09:41:07", "WARN", "[harmony:5KRUT…] 静态画面无帧 · 属正常（按变化推流）", true),
                    logLine("09:42:11", "INFO", "[android:2201123C] FPS 59 · 12.8 Mbps · 延迟 41ms", false));
            log.setMaxWidth(Double.MAX_VALUE);
            VBox.setVgrow(log, Priority.ALWAYS);
            p4.getChildren().add(log);

            side.getChildren().addAll(p1, p2, p3, p4);
            return side;
        }

        private VBox panel(String icon, String title, String right) {
            VBox p = new VBox(9);
            p.getStyleClass().add("panel");
            p.setPadding(new Insets(12, 14, 12, 14));
            HBox head = new HBox(7);
            head.setAlignment(Pos.CENTER_LEFT);
            head.getChildren().addAll(icon(icon, 14, Color.web("#5b8cff")), label(title, "panel-title"));
            if (right != null) {
                Region grow = new Region();
                HBox.setHgrow(grow, Priority.ALWAYS);
                head.getChildren().addAll(grow, label(right, "panel-hint"));
            }
            p.getChildren().add(head);
            return p;
        }

        private HBox paramRow(String name, javafx.scene.Node control) {
            HBox row = new HBox(10);
            row.setAlignment(Pos.CENTER_LEFT);
            Label l = label(name, "muted");
            Region grow = new Region();
            HBox.setHgrow(grow, Priority.ALWAYS);
            row.getChildren().addAll(l, grow, control);
            return row;
        }

        private ToggleButton segTxt(String text, boolean selected) {
            ToggleButton b = new ToggleButton(text);
            b.setSelected(selected);
            return b;
        }

        private HBox segOf(String... options) {
            ToggleGroup tg = new ToggleGroup();
            HBox box = new HBox();
            box.getStyleClass().add("seg");
            for (int i = 0; i < options.length; i++) {
                ToggleButton b = segTxt(options[i], i == 0);
                b.setToggleGroup(tg);
                if (DEBUG_ARM && i == 1) {
                    b.arm();
                }
                box.getChildren().add(b);
            }
            applySeg(box);
            return box;
        }

        private ComboBox<String> comboBox(String... items) {
            ComboBox<String> cb = new ComboBox<>();
            cb.getItems().addAll(items);
            cb.getSelectionModel().select(1);
            cb.getStyleClass().add("combo");
            cb.setMaxWidth(120);
            return cb;
        }

        private Text text(String s, String... classes) {
            Text t = new Text(s);
            t.getStyleClass().addAll(classes);
            return t;
        }

        private TextFlow logLine(String time, String level, String msg, boolean warn) {
            Text t1 = new Text(time + "  ");
            t1.getStyleClass().add("log-t");
            Text t2 = new Text(level + "  ");
            t2.getStyleClass().add(warn ? "log-w" : "log-i");
            Text t3 = new Text(msg + "\n");
            t3.getStyleClass().add(warn ? "log-m-w" : "log-m");
            return new TextFlow(t1, t2, t3);
        }

        // ================= 状态栏 =================
        private HBox buildStatusbar() {
            HBox bar = new HBox(16);
            bar.getStyleClass().add("statusbar");
            bar.setAlignment(Pos.CENTER_LEFT);
            bar.getChildren().addAll(label("● adb 内置 ✓", "dot-ok"),
                    label("● hdc 四平台内置 ✓", "dot-ok"),
                    label("● scrcpy-server 内置 ✓", "dot-ok"));
            Region grow = new Region();
            HBox.setHgrow(grow, Priority.ALWAYS);
            bar.getChildren().addAll(grow,
                    label("在线 5 · 会话 2 · 批量选择 2", "faint"),
                    label("UniScrcpy v1.1.0 · JavaFX 21 主题 Spike", "faint"));
            return bar;
        }
    }
}
