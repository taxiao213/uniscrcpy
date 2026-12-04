package com.uniscrcpy.ui;

import com.uniscrcpy.adapter.DeviceCaps;
import javafx.application.Platform;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 批次 4 回归：投屏窗口工具条/菜单按设备能力矩阵裁剪——
 * 不可用的功能直接不出现（#15），鸿蒙无熄屏投屏，iOS 只读仅观看。
 *
 * @Author: taxiao
 * WeChat：他晓
 * Github: https://github.com/taxiao213
 */
class SideToolbarCapsTest {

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

    private static SideToolbar.Actions noopActions() {
        Runnable noop = () -> {
        };
        return new SideToolbar.Actions(noop, noop, noop, noop, noop, noop,
                noop, noop, noop, noop, noop, noop, noop, noop,
                () -> false, () -> false);
    }

    private static <T> T onFx(java.util.function.Supplier<T> supplier) throws Exception {
        CountDownLatch done = new CountDownLatch(1);
        AtomicReference<T> out = new AtomicReference<>();
        Platform.runLater(() -> {
            try {
                out.set(supplier.get());
            } finally {
                done.countDown();
            }
        });
        done.await();
        return out.get();
    }

    @Test
    @DisplayName("鸿蒙能力：无熄屏投屏按钮/菜单项，粘贴与导航保留")
    void harmonyCaps_hideScreenOff_keepRest() throws Exception {
        SideToolbar toolbar = onFx(() -> new SideToolbar(noopActions(), DeviceCaps.harmony()));
        assertThat(toolbar.lookupAll(".screen-off-btn")).isEmpty();
        List<String> labels = toolbar.menuEntries().stream().map(SideToolbar.MenuEntry::label).toList();
        assertThat(labels).doesNotContain("熄屏投屏")
                .contains("粘贴到输入框", "输入文本…", "返回", "主页", "电源");
    }

    @Test
    @DisplayName("Android 全能力：熄屏投屏按钮/菜单项都在")
    void androidCaps_showAll() throws Exception {
        SideToolbar toolbar = onFx(() -> new SideToolbar(noopActions(), DeviceCaps.android()));
        assertThat(toolbar.lookupAll(".screen-off-btn")).isNotEmpty();
        List<String> labels = toolbar.menuEntries().stream().map(SideToolbar.MenuEntry::label).toList();
        assertThat(labels).contains("熄屏投屏", "旋转", "电源", "音量加", "粘贴到输入框");
    }

    @Test
    @DisplayName("iOS 只读：仅窗口置顶/截图/关于")
    void iosCaps_viewOnly() throws Exception {
        SideToolbar toolbar = onFx(() -> new SideToolbar(noopActions(), DeviceCaps.iosViewOnly()));
        List<String> labels = toolbar.menuEntries().stream().map(SideToolbar.MenuEntry::label).toList();
        assertThat(labels).containsExactlyInAnyOrder("窗口置顶", "截图", "关于 uniscrcpy");
    }
}
