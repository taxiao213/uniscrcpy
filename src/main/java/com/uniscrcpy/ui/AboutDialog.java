package com.uniscrcpy.ui;

import javafx.scene.control.Alert;
import javafx.stage.Window;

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
        // 2026-12-05 用户定稿：保持原有文案，只删除"视频源"一行，不自增内容
        String deviceLine = deviceText == null ? "" : "\n设备: " + deviceText;
        return "安卓 · iOS · 鸿蒙 NEXT 三端统一投屏远控工具" + deviceLine
                + "\n\n作者: 微信公众号「他晓」"
                + "\nGitHub: https://github.com/taxiao213"
                + "\n邮箱: yin13753884368@163.com";
    }

    private static void show(Window owner, String content) {
        Alert alert = new Alert(Alert.AlertType.INFORMATION);
        alert.setTitle("关于 uniscrcpy");
        alert.setHeaderText("uniscrcpy v" + com.uniscrcpy.App.VERSION);
        alert.setContentText(content);
        alert.initOwner(owner);
        var pane = alert.getDialogPane();
        pane.getStyleClass().add("about-dialog");
        pane.getStylesheets().add(MirrorWindow.toolbarStylesheetUrl());
        alert.showAndWait();
    }
}
