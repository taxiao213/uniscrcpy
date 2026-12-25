package com.uniscrcpy.ui;

import com.uniscrcpy.adapter.DeviceCaps;
import com.uniscrcpy.adapter.Platform;
import com.uniscrcpy.util.AppConfig;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.Scene;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.control.ScrollPane;
import javafx.scene.input.ClipboardContent;
import javafx.scene.input.DataFormat;
import javafx.scene.input.Dragboard;
import javafx.scene.input.TransferMode;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.StackPane;
import javafx.scene.layout.VBox;
import javafx.scene.paint.Color;
import javafx.scene.shape.SVGPath;
import javafx.stage.Modality;
import javafx.stage.Stage;
import javafx.stage.Window;

import java.util.ArrayList;
import java.util.List;

import static com.uniscrcpy.util.I18n.t;

/**
 * 右侧快捷按钮自定义弹窗：按平台增删与拖拽排序中间区域按钮，支持一键还原默认，
 * 点击「保存」后持久化并立即同步刷新所有同平台投屏窗口。
 */
public final class ToolbarShortcutDialog {

    private static final DataFormat DRAG_FORMAT = new DataFormat("application/x-uniscrcpy-shortcut-id");
    private static final String FONT_STYLE = com.uniscrcpy.util.Platform.isMac()
            ? "-fx-font-family: \"PingFang SC Semibold\";"
            : "";

    private final Stage dialog = new Stage();
    private final Platform platform;
    private final DeviceCaps editCaps;
    private final AppConfig config;
    private final List<ToolbarShortcut> working;
    private final VBox shownList = new VBox(6);
    private final VBox availableList = new VBox(6);

    private ToolbarShortcutDialog(Window owner, Platform platform, AppConfig config) {
        this.platform = platform;
        this.editCaps = ToolbarShortcut.customizationCaps(platform);
        this.config = config;
        this.working = new ArrayList<>(ToolbarShortcut.loadForEditing(config, platform));

        dialog.initOwner(owner);
        dialog.initModality(Modality.WINDOW_MODAL);
        dialog.setTitle(t("st.customizeTitle"));
        dialog.setMinWidth(520);
        dialog.setMinHeight(460);

        Label title = new Label(t("st.customizeSubtitle", platform.displayName()));
        title.setStyle(FONT_STYLE + " -fx-font-size: 15px; -fx-text-fill: #1d1d1f;");
        Label hint = new Label(t("st.customizeHint"));
        hint.setStyle(FONT_STYLE + " -fx-font-size: 12px; -fx-text-fill: #6e6e73;");
        VBox header = new VBox(4, title, hint);

        VBox leftCol = buildColumn(t("st.customizeShown"), shownList);
        VBox rightCol = buildColumn(t("st.customizeAvailable"), availableList);
        HBox.setHgrow(leftCol, Priority.ALWAYS);
        HBox.setHgrow(rightCol, Priority.ALWAYS);
        HBox columns = new HBox(14, leftCol, rightCol);
        VBox.setVgrow(columns, Priority.ALWAYS);

        // 允许拖拽到「已显示」列表底部空白区域，将按钮移至末尾
        shownList.setOnDragOver(e -> {
            if (e.getDragboard().hasContent(DRAG_FORMAT)) {
                e.acceptTransferModes(TransferMode.MOVE);
                e.consume();
            }
        });
        shownList.setOnDragDropped(e -> {
            Dragboard db = e.getDragboard();
            if (!db.hasContent(DRAG_FORMAT)) {
                e.setDropCompleted(false);
                return;
            }
            String id = String.valueOf(db.getContent(DRAG_FORMAT));
            moveToIndex(id, working.size());
            e.setDropCompleted(true);
            e.consume();
        });

        Label fixedNote = new Label(t("st.customizeFixedNote"));
        fixedNote.setWrapText(true);
        fixedNote.setStyle(FONT_STYLE + " -fx-font-size: 11px; -fx-text-fill: #6e6e73;");

        Button resetBtn = secondaryButton(t("st.customizeDefault"));
        resetBtn.setOnAction(e -> {
            working.clear();
            working.addAll(ToolbarShortcut.defaultOrder(editCaps));
            refreshLists();
        });

        Button cancelBtn = secondaryButton(t("st.customizeCancel"));
        cancelBtn.setCancelButton(true);
        cancelBtn.setOnAction(e -> dialog.close());

        Button saveBtn = primaryButton(t("st.customizeSave"));
        saveBtn.setDefaultButton(true);
        saveBtn.setOnAction(e -> saveAndClose());

        Region spacer = new Region();
        HBox.setHgrow(spacer, Priority.ALWAYS);
        HBox footer = new HBox(10, resetBtn, spacer, cancelBtn, saveBtn);
        footer.setAlignment(Pos.CENTER_LEFT);

        VBox root = new VBox(12, header, columns, fixedNote, footer);
        root.setPadding(new Insets(16));
        root.setStyle("-fx-background-color: #f5f5f7;");

        refreshLists();
        Scene scene = new Scene(root, 580, 500);
        dialog.setScene(scene);
    }

    public static void show(Window owner, Platform platform, AppConfig config) {
        if (config == null) {
            return;
        }
        new ToolbarShortcutDialog(owner, platform, config).dialog.showAndWait();
    }

    private VBox buildColumn(String heading, VBox listContainer) {
        Label lbl = new Label(heading);
        lbl.setStyle(FONT_STYLE + " -fx-font-size: 12px; -fx-text-fill: #515154;");
        listContainer.setPadding(new Insets(8));
        listContainer.setFillWidth(true);

        ScrollPane scroll = new ScrollPane(listContainer);
        scroll.setFitToWidth(true);
        scroll.setHbarPolicy(ScrollPane.ScrollBarPolicy.NEVER);
        scroll.setStyle("-fx-background: #ffffff; -fx-background-color: #ffffff;"
                + " -fx-border-color: #d2d2d7; -fx-border-radius: 10; -fx-background-radius: 10;");
        VBox.setVgrow(scroll, Priority.ALWAYS);

        VBox col = new VBox(6, lbl, scroll);
        col.setMinWidth(220);
        col.setPrefWidth(260);
        return col;
    }

    private void refreshLists() {
        shownList.getChildren().clear();
        if (working.isEmpty()) {
            Label empty = new Label(t("st.customizeEmpty"));
            empty.setWrapText(true);
            empty.setPadding(new Insets(16, 8, 16, 8));
            empty.setStyle(FONT_STYLE + " -fx-font-size: 12px; -fx-text-fill: #86868b;");
            shownList.getChildren().add(empty);
        } else {
            for (int i = 0; i < working.size(); i++) {
                shownList.getChildren().add(shownRow(working.get(i), i));
            }
        }

        availableList.getChildren().clear();
        List<ToolbarShortcut> available = new ArrayList<>();
        for (ToolbarShortcut item : ToolbarShortcut.availableFor(editCaps)) {
            if (!working.contains(item)) {
                available.add(item);
            }
        }
        if (available.isEmpty()) {
            Label all = new Label(t("st.customizeAllAdded"));
            all.setWrapText(true);
            all.setPadding(new Insets(16, 8, 16, 8));
            all.setStyle(FONT_STYLE + " -fx-font-size: 12px; -fx-text-fill: #86868b;");
            availableList.getChildren().add(all);
        } else {
            for (ToolbarShortcut item : available) {
                availableList.getChildren().add(availableRow(item));
            }
        }
    }

    private HBox shownRow(ToolbarShortcut item, int index) {
        Label handle = new Label("⋮⋮");
        handle.setStyle("-fx-text-fill: #86868b; -fx-font-size: 14px; -fx-padding: 0 2 0 2;");

        Label name = new Label(displayLabel(item));
        name.setStyle(FONT_STYLE + " -fx-font-size: 13px; -fx-text-fill: #1d1d1f;");
        Region spacer = new Region();
        HBox.setHgrow(spacer, Priority.ALWAYS);

        Button removeBtn = rowActionButton("×", "#ff3b30", t("st.customizeRemove"));
        removeBtn.setOnAction(e -> {
            working.remove(item);
            refreshLists();
        });

        HBox row = new HBox(8, handle, darkIcon(item), name, spacer, removeBtn);
        row.setAlignment(Pos.CENTER_LEFT);
        row.setPadding(new Insets(8, 10, 8, 10));
        row.setStyle(baseRowStyle());

        row.setOnDragDetected(e -> {
            Dragboard db = row.startDragAndDrop(TransferMode.MOVE);
            ClipboardContent content = new ClipboardContent();
            content.put(DRAG_FORMAT, item.id());
            db.setContent(content);
            row.setOpacity(0.45);
            e.consume();
        });
        row.setOnDragDone(e -> {
            row.setOpacity(1.0);
            row.setStyle(baseRowStyle());
            e.consume();
        });
        row.setOnDragOver(e -> {
            Dragboard db = e.getDragboard();
            if (db.hasContent(DRAG_FORMAT) && !item.id().equals(db.getContent(DRAG_FORMAT))) {
                e.acceptTransferModes(TransferMode.MOVE);
                boolean topHalf = e.getY() < row.getHeight() / 2.0;
                row.setStyle(dropRowStyle(topHalf));
                e.consume();
            }
        });
        row.setOnDragExited(e -> row.setStyle(baseRowStyle()));
        row.setOnDragDropped(e -> {
            Dragboard db = e.getDragboard();
            row.setStyle(baseRowStyle());
            if (!db.hasContent(DRAG_FORMAT)) {
                e.setDropCompleted(false);
                return;
            }
            String draggedId = String.valueOf(db.getContent(DRAG_FORMAT));
            boolean topHalf = e.getY() < row.getHeight() / 2.0;
            int targetIdx = topHalf ? index : index + 1;
            moveToIndex(draggedId, targetIdx);
            e.setDropCompleted(true);
            e.consume();
        });
        return row;
    }

    private HBox availableRow(ToolbarShortcut item) {
        Label name = new Label(displayLabel(item));
        name.setStyle(FONT_STYLE + " -fx-font-size: 13px; -fx-text-fill: #1d1d1f;");
        Region spacer = new Region();
        HBox.setHgrow(spacer, Priority.ALWAYS);

        Button addBtn = rowActionButton("+", "#0A84FF", t("st.customizeAdd"));
        addBtn.setOnAction(e -> {
            if (!working.contains(item)) {
                working.add(item);
                refreshLists();
            }
        });

        HBox row = new HBox(8, darkIcon(item), name, spacer, addBtn);
        row.setAlignment(Pos.CENTER_LEFT);
        row.setPadding(new Insets(8, 10, 8, 10));
        row.setStyle(baseRowStyle());
        return row;
    }

    /** 将列表中 id 对应的元素移动到目标索引（支持向上/向下拖拽与移到末尾）。 */
    private void moveToIndex(String draggedId, int targetIndex) {
        int from = -1;
        for (int i = 0; i < working.size(); i++) {
            if (working.get(i).id().equals(draggedId)) {
                from = i;
                break;
            }
        }
        if (from < 0) {
            return;
        }
        ToolbarShortcut item = working.remove(from);
        int to = targetIndex > from ? targetIndex - 1 : targetIndex;
        to = Math.max(0, Math.min(to, working.size()));
        working.add(to, item);
        refreshLists();
    }

    private void saveAndClose() {
        String key = ToolbarShortcut.configKey(platform);
        config.setToolbarShortcuts(key, ToolbarShortcut.serialize(working));
        config.save();
        config.notifyToolbarShortcutsChanged(key);
        dialog.close();
    }

    private static String displayLabel(ToolbarShortcut item) {
        return t(item.labelKey()).replace("…", "");
    }

    private static StackPane darkIcon(ToolbarShortcut item) {
        var group = item.icon(16);
        group.getChildren().forEach(n -> {
            if (n instanceof SVGPath p) {
                p.setFill(Color.web("#3a3a3c"));
            }
        });
        StackPane cell = new StackPane(group);
        cell.setMinWidth(20);
        cell.setPrefWidth(20);
        cell.setMaxWidth(20);
        return cell;
    }

    private static String baseRowStyle() {
        return "-fx-background-color: #f5f5f7; -fx-background-radius: 8;"
                + " -fx-border-color: transparent; -fx-border-width: 2 0 2 0;"
                + " -fx-cursor: hand;";
    }

    private static String dropRowStyle(boolean top) {
        String border = top ? "#0A84FF transparent transparent transparent"
                : "transparent transparent #0A84FF transparent";
        return "-fx-background-color: #eaf2ff; -fx-background-radius: 8;"
                + " -fx-border-color: " + border + "; -fx-border-width: 2 0 2 0;";
    }

    private static Button rowActionButton(String symbol, String color, String tip) {
        Button b = new Button(symbol);
        b.setTooltip(new javafx.scene.control.Tooltip(tip));
        b.setMinSize(26, 26);
        b.setPrefSize(26, 26);
        b.setStyle("-fx-background-color: transparent; -fx-text-fill: " + color + ";"
                + " -fx-font-size: 16px; -fx-font-weight: bold; -fx-padding: 0; -fx-cursor: hand;");
        b.setOnMouseEntered(e -> b.setStyle(
                "-fx-background-color: rgba(0,0,0,0.06); -fx-background-radius: 6;"
                        + " -fx-text-fill: " + color + "; -fx-font-size: 16px;"
                        + " -fx-font-weight: bold; -fx-padding: 0; -fx-cursor: hand;"));
        b.setOnMouseExited(e -> b.setStyle(
                "-fx-background-color: transparent; -fx-text-fill: " + color + ";"
                        + " -fx-font-size: 16px; -fx-font-weight: bold; -fx-padding: 0; -fx-cursor: hand;"));
        return b;
    }

    private static Button secondaryButton(String label) {
        Button b = new Button(label);
        b.setStyle(FONT_STYLE + " -fx-background-color: #e5e5ea; -fx-text-fill: #1d1d1f;"
                + " -fx-background-radius: 8; -fx-padding: 7 18 7 18; -fx-font-size: 12px; -fx-cursor: hand;");
        b.setOnMouseEntered(e -> b.setStyle(FONT_STYLE
                + " -fx-background-color: #d7d7dd; -fx-text-fill: #1d1d1f;"
                + " -fx-background-radius: 8; -fx-padding: 7 18 7 18; -fx-font-size: 12px; -fx-cursor: hand;"));
        b.setOnMouseExited(e -> b.setStyle(FONT_STYLE
                + " -fx-background-color: #e5e5ea; -fx-text-fill: #1d1d1f;"
                + " -fx-background-radius: 8; -fx-padding: 7 18 7 18; -fx-font-size: 12px; -fx-cursor: hand;"));
        return b;
    }

    private static Button primaryButton(String label) {
        Button b = new Button(label);
        b.setStyle(FONT_STYLE + " -fx-background-color: #0A84FF; -fx-text-fill: #ffffff;"
                + " -fx-background-radius: 8; -fx-padding: 7 22 7 22; -fx-font-size: 12px; -fx-cursor: hand;");
        b.setOnMouseEntered(e -> b.setStyle(FONT_STYLE
                + " -fx-background-color: #0071E3; -fx-text-fill: #ffffff;"
                + " -fx-background-radius: 8; -fx-padding: 7 22 7 22; -fx-font-size: 12px; -fx-cursor: hand;"));
        b.setOnMouseExited(e -> b.setStyle(FONT_STYLE
                + " -fx-background-color: #0A84FF; -fx-text-fill: #ffffff;"
                + " -fx-background-radius: 8; -fx-padding: 7 22 7 22; -fx-font-size: 12px; -fx-cursor: hand;"));
        return b;
    }
}
