package com.uniscrcpy.ui;

import javafx.scene.control.Alert;
import javafx.stage.Window;

import static com.uniscrcpy.util.I18n.t;

/**
 * 关于弹窗共享构件（控制中心状态栏 + 投屏窗菜单同源，2026-12-05）。
 *
 * <p>样式与主窗口一致（about-dialog 类 + 工具条同款深色玻璃 css），
 * 内容 = 软件介绍（三端定位/作者/GitHub/邮箱），投屏窗场景可追加设备行。</p>
 *
 * @Author: taxiao
 * Github: https://github.com/taxiao213
 */
public final class AboutDialog {

    private AboutDialog() {
    }

    /** 控制中心用：软件介绍（与投屏窗同源，无设备行）。 */
    public static void showSoftware(Window owner) {
        show(owner, body(null));
    }

    /** 投屏窗用：与旧版 about 逐字一致，仅删"视频源"一行（设备行位置保持第二行）。 */
    public static void showWithDevice(Window owner, String deviceText) {
        show(owner, body(deviceText));
    }

    static String body(String deviceText) {
        // 2026-12-05 用户定稿（中文）：保持原有文案，只删除"视频源"一行，不自增内容；
        // 2026-12-16 双语：文案迁入 i18n 资源键，中文版逐字保持定稿原文
        String deviceLine = deviceText == null ? "" : "\n" + t("ab.device", deviceText);
        return t("ab.tagline") + deviceLine
                + "\n\n" + t("ab.author")
                + "\n" + t("ab.github")
                + "\n" + t("ab.email");
    }

    private static void show(Window owner, String content) {
        Alert alert = new Alert(Alert.AlertType.INFORMATION);
        alert.setTitle(t("st.about"));
        alert.setHeaderText("uniscrcpy v" + com.uniscrcpy.App.VERSION);
        alert.setContentText(content);
        alert.initOwner(owner);
        var pane = alert.getDialogPane();
        pane.getStyleClass().add("about-dialog");
        pane.getStylesheets().add(MirrorWindow.toolbarStylesheetUrl());
        alert.showAndWait();
    }
}
