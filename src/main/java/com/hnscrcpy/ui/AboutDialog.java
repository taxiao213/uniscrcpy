package com.hnscrcpy.ui;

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

    /** 控制中心用：纯软件介绍。 */
    public static void showSoftware(Window owner) {
        show(owner, softwareContent());
    }

    /** 投屏窗用：软件介绍 + 当前设备行。 */
    public static void showWithDevice(Window owner, String deviceText) {
        show(owner, softwareContent() + "\n设备: " + deviceText);
    }

    static String softwareContent() {
        return """
                安卓 · iOS · 鸿蒙 NEXT 三端统一投屏远控工具

                · 安卓：scrcpy 协议，投屏 + 反控 + 剪贴板同步
                · iOS：iphone-control 原生通道，免签 HID 触摸 + HEVC 投屏
                  （Mac / Windows 双主机平台，iOS 27+）
                · 鸿蒙 NEXT：hosScrcpy 通道，投屏 + 反控 + 横竖屏

                作者: 微信公众号「他晓」
                GitHub: https://github.com/taxiao213
                邮箱: yin13753884368@163.com""";
    }

    private static void show(Window owner, String content) {
        Alert alert = new Alert(Alert.AlertType.INFORMATION);
        alert.setTitle("关于 hnscrcpy");
        alert.setHeaderText("hnscrcpy v" + com.hnscrcpy.App.VERSION);
        alert.setContentText(content);
        alert.initOwner(owner);
        var pane = alert.getDialogPane();
        pane.getStyleClass().add("about-dialog");
        pane.getStylesheets().add(MirrorWindow.toolbarStylesheetUrl());
        alert.showAndWait();
    }
}
