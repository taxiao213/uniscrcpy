package com.hnscrcpy.ui;

import com.hnscrcpy.adapter.Platform;
import com.hnscrcpy.device.DeviceInfo;
import javafx.scene.Node;
import javafx.scene.layout.VBox;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 批次 2 行为回归：
 * ① 设备列表内容未变时跳过整树重建（节点身份保持）——3s 定时刷新不得收走展开中的弹窗；
 * ② 状态栏全就绪只显示一颗绿点，异常才红点+点名。
 *
 * @Author: taxiao
 * WeChat：他晓
 * Github: https://github.com/taxiao213
 */
class ControlCenterViewBehaviorTest {

    @BeforeAll
    static void initToolkit() {
        if (!isToolkitRunning()) {
            javafx.application.Platform.startup(() -> {
            });
        }
    }

    private static boolean isToolkitRunning() {
        try {
            javafx.application.Platform.runLater(() -> {
            });
            return true;
        } catch (IllegalStateException e) {
            return false;
        }
    }

    private interface ThrowingRunnable {
        void run() throws Exception;
    }

    private static void syncFx(ThrowingRunnable r) throws Exception {
        CountDownLatch done = new CountDownLatch(1);
        AtomicReference<Exception> err = new AtomicReference<>();
        javafx.application.Platform.runLater(() -> {
            try {
                r.run();
            } catch (Exception e) {
                err.set(e);
            } finally {
                done.countDown();
            }
        });
        done.await();
        if (err.get() != null) {
            throw err.get();
        }
    }

    private static ControlCenterView newView() {
        return new ControlCenterView(d -> { }, (addr, p) -> null, (sn, p) -> null,
                sn -> { }, sn -> { }, d -> { }, d -> { },
                new com.hnscrcpy.core.session.SessionManager(),
                com.hnscrcpy.util.AppConfig.load(Path.of("/tmp/hnscrcpy-tests/config.properties")));
    }

    private static VBox groupsBox(ControlCenterView view) throws Exception {
        var f = view.getClass().getDeclaredField("groupsBox");
        f.setAccessible(true);
        return (VBox) f.get(view);
    }

    @Test
    @DisplayName("设备列表内容未变时重复刷新不重建（节点身份不变）")
    void refreshDevices_skipsRebuildWhenUnchanged() throws Exception {
        ControlCenterView view = newView();
        List<DeviceInfo> devices = List.of(
                new DeviceInfo("SN1", "Pixel 5", "15", Platform.ANDROID, "device", 35),
                new DeviceInfo("1.2.3.4:5555", "畅享 70X", "5.0.0", Platform.HARMONY, "device", 0));

        syncFx(() -> view.setDevices(devices));
        AtomicReference<Node> before = new AtomicReference<>();
        syncFx(() -> before.set(groupsBox(view).getChildren().get(0)));

        // 相同内容重复推送（模拟 3s 定时刷新）→ 不得整树重建
        syncFx(() -> view.setDevices(devices));
        AtomicReference<Node> after = new AtomicReference<>();
        syncFx(() -> after.set(groupsBox(view).getChildren().get(0)));
        assertThat(after.get()).isSameAs(before.get());

        // 内容变化（设备移除）→ 必须重建
        List<DeviceInfo> changed = List.of(devices.get(0));
        syncFx(() -> view.setDevices(changed));
        AtomicReference<Node> rebuilt = new AtomicReference<>();
        syncFx(() -> rebuilt.set(groupsBox(view).getChildren().get(0)));
        assertThat(rebuilt.get()).isNotSameAs(before.get());
    }

    @Test
    @DisplayName("状态栏：全就绪=单绿点无文字；异常=红点+点名")
    void setToolStatus_dotOnlyWhenAllOk() throws Exception {
        ControlCenterView view = newView();
        var field = view.getClass().getDeclaredField("statusTools");
        field.setAccessible(true);
        javafx.scene.control.Label statusTools = (javafx.scene.control.Label) field.get(view);

        syncFx(() -> view.setToolStatus(true, true, true));
        assertThat(statusTools.getText()).isEqualTo("●");
        assertThat(statusTools.getStyleClass()).contains("dot-ok").doesNotContain("dot-bad");

        syncFx(() -> view.setToolStatus(true, false, true));
        assertThat(statusTools.getText()).isEqualTo("● hdc 未就绪");
        assertThat(statusTools.getStyleClass()).contains("dot-bad").doesNotContain("dot-ok");
    }

    @Test
    @DisplayName("实测结论生命周期：无画面标记加入 / 首帧确认移除 / 设备离线修剪")
    void noVideoVerdict_lifecycle() throws Exception {
        ControlCenterView view = newView();
        var f = view.getClass().getDeclaredField("noVideoVerdicts");
        f.setAccessible(true);
        @SuppressWarnings("unchecked")
        java.util.Set<String> verdicts = (java.util.Set<String>) f.get(view);

        // 前置：设备在线（结论只对在列表内的设备保留）
        syncFx(() -> view.setDevices(List.of(
                new DeviceInfo("SN-BAD", "畅享 70X", "5.0.0", Platform.HARMONY, "device", 0),
                new DeviceInfo("SN-OK", "Pixel 5", "15", Platform.ANDROID, "device", 35))));

        syncFx(() -> view.markNoVideoDevice("SN-BAD"));
        assertThat(verdicts).contains("SN-BAD");

        // 首帧确认 → 清除结论（重试成功场景）
        syncFx(() -> view.markVideoOkDevice("SN-BAD"));
        assertThat(verdicts).doesNotContain("SN-BAD");

        // 设备离线（重插/列表变化）→ 修剪，不跨会话持久
        syncFx(() -> view.markNoVideoDevice("SN-BAD"));
        syncFx(() -> view.setDevices(List.of(
                new DeviceInfo("SN-OK", "Pixel 5", "15", Platform.ANDROID, "device", 35))));
        assertThat(verdicts).doesNotContain("SN-BAD");
    }
}
