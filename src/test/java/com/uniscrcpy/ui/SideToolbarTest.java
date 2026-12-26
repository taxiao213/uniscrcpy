package com.uniscrcpy.ui;

import javafx.application.Platform;
import javafx.scene.input.KeyCode;
import javafx.scene.input.KeyCodeCombination;
import javafx.scene.input.KeyCombination;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * @Author: taxiao
 * WeChat：他晓
 * CSDN:http://blog.csdn.net/yin13753884368/article
 * Github:https://github.com/taxiao213
 */

class SideToolbarTest {

    @BeforeAll
    static void initToolkit() {
        if (!isToolkitRunning()) {
            Platform.startup(() -> {
            });
        }
    }

    private static boolean isToolkitRunning() {
        try {
            Platform.runLater(() -> {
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

    private static <T> T onFx(java.util.concurrent.Callable<T> call) throws Exception {
        AtomicReference<T> ref = new AtomicReference<>();
        AtomicReference<Exception> err = new AtomicReference<>();
        CountDownLatch latch = new CountDownLatch(1);
        Platform.runLater(() -> {
            try {
                ref.set(call.call());
            } catch (Exception e) {
                err.set(e);
            } finally {
                latch.countDown();
            }
        });
        latch.await();
        if (err.get() != null) {
            throw err.get();
        }
        return ref.get();
    }

    @Test
    @DisplayName("toolbar builds 14 icon buttons and 2 separators")
    void toolbar_hasExpectedChildren() throws Exception {
        var toolbar = onFx(() -> new SideToolbar(noopActions()));
        long buttons = toolbar.getChildren().stream()
                .filter(c -> c instanceof javafx.scene.control.Button).count();
        long seps = toolbar.getChildren().stream()
                .filter(c -> c instanceof javafx.scene.control.Separator).count();
        assertThat(buttons).isEqualTo(14);
        assertThat(seps).isEqualTo(2);
    }

    @Test
    @DisplayName("menu entries expose shortcuts consistent with display text")
    void menuEntries_shortcutsHaveDisplayText() throws Exception {
        var entries = onFx(() -> new SideToolbar(noopActions()).menuEntries());
        assertThat(entries).hasSize(13);
        for (var e : entries) {
            if (e.shortcut() != null) {
                assertThat(e.shortcutText()).isNotBlank();
            }
        }
        // 截图必须是 ⇧⌘S / Ctrl+Shift+S，防止快捷键与展示漂移
        var shot = entries.stream().filter(e -> e.label().equals("截图")).findFirst().orElseThrow();
        var shotCombo = (KeyCodeCombination) shot.shortcut();
        assertThat(shotCombo.getCode()).isEqualTo(KeyCode.S);
        assertThat(shotCombo.getShift()).isEqualTo(KeyCombination.ModifierValue.DOWN);
        assertThat(shotCombo.getShortcut()).isEqualTo(KeyCombination.ModifierValue.DOWN);
    }

    @Test
    @DisplayName("menu entry action invokes the injected runnable")
    void menuEntry_actionRuns() throws Exception {
        AtomicBoolean fired = new AtomicBoolean();
        Runnable noop = () -> {
        };
        var actions = new SideToolbar.Actions(noop, noop, noop, noop, noop, noop,
                noop, noop, noop, noop, noop, noop, () -> fired.set(true), noop,
                () -> false, () -> false);
        var entries = onFx(() -> new SideToolbar(actions).menuEntries());
        var top = entries.stream().filter(e -> e.label().equals("窗口置顶")).findFirst().orElseThrow();
        top.action().run();
        assertThat(fired).isTrue();
    }

    @Test
    @DisplayName("top entry checked state follows topState supplier and renders a ✓ mark")
    void topEntry_checkedStateFollowsSupplier() throws Exception {
        Runnable noop = () -> {
        };
        AtomicBoolean top = new AtomicBoolean(true);
        var actions = new SideToolbar.Actions(noop, noop, noop, noop, noop, noop,
                noop, noop, noop, noop, noop, noop, noop, noop,
                top::get, () -> false);
        var toolbar = onFx(() -> new SideToolbar(actions));

        var entries = onFx(toolbar::menuEntries);
        var topEntry = entries.stream()
                .filter(e -> e.label().equals("窗口置顶")).findFirst().orElseThrow();
        assertThat(topEntry.checked()).isTrue();
        // 勾选态渲染出 ✓ 标记（menu-check 样式），取消置顶后消失
        var content = onFx(toolbar::buildMenuContent);
        assertThat(onFx(() -> content.lookupAll(".menu-check"))).isNotEmpty();

        top.set(false);
        var entriesOff = onFx(toolbar::menuEntries);
        assertThat(entriesOff.stream().filter(e -> e.label().equals("窗口置顶"))
                .findFirst().orElseThrow().checked()).isFalse();
        var contentOff = onFx(toolbar::buildMenuContent);
        assertThat(onFx(() -> contentOff.lookupAll(".menu-check"))).isEmpty();
    }

    @Test
    @DisplayName("displayText renders platform-appropriate modifier glyphs")
    void displayText_platformGlyphs() {
        var combo = new KeyCodeCombination(KeyCode.S, KeyCombination.SHIFT_DOWN,
                KeyCombination.SHORTCUT_DOWN);
        String text = SideToolbar.displayText(combo);
        if (com.uniscrcpy.util.Platform.isMac()) {
            assertThat(text).isEqualTo("⇧⌘S");
        } else {
            assertThat(text).isEqualTo("Ctrl+Shift+S");
        }
    }

    @Test
    @DisplayName("icons produce non-empty bounds at requested size")
    void icons_haveBounds() throws Exception {
        var group = onFx(() -> ToolIcons.svg(ToolIcons.POWER, 19));
        assertThat(group.getBoundsInLocal().getWidth()).isPositive();
        var nav = onFx(() -> ToolIcons.navBack(19));
        assertThat(nav.getBoundsInLocal().getHeight()).isPositive();
    }

    @Test
    @DisplayName("toolbar tooltips apply transparent popup scene fill and root style to avoid white square corners")
    void tooltip_usesTransparentPopupAndRoundedClass() throws Exception {
        var toolbar = onFx(() -> new SideToolbar(noopActions()));
        var btn = (javafx.scene.control.Button) toolbar.getChildren().get(0);
        var tp = btn.getTooltip();
        assertThat(tp).isNotNull();
        assertThat(tp.getStyleClass()).contains("tool-tip");
        assertThat(MirrorWindow.toolbarCss())
                .contains(".tooltip.tool-tip")
                .contains("-fx-background-radius: 8");
        onFx(() -> {
            javafx.event.Event.fireEvent(tp,
                    new javafx.stage.WindowEvent(tp, javafx.stage.WindowEvent.WINDOW_SHOWING));
            return null;
        });
        assertThat(tp.getScene().getFill()).isEqualTo(javafx.scene.paint.Color.TRANSPARENT);
        assertThat(tp.getScene().getRoot().getStyle()).contains("-fx-background-color: transparent");
    }

    @Test
    @DisplayName("dock position switches toolbar and separator orientation and clamps pill size on both axes")
    void dockPosition_switchesOrientation() throws Exception {
        var toolbar = onFx(() -> new SideToolbar(noopActions()));
        assertThat(toolbar.orientation()).isEqualTo(javafx.geometry.Orientation.VERTICAL);
        assertThat(toolbar.getChildren().stream()
                .filter(javafx.scene.control.Separator.class::isInstance)
                .map(n -> ((javafx.scene.control.Separator) n).getOrientation())
                .toList()).containsOnly(javafx.geometry.Orientation.HORIZONTAL);
        double vPrefH = onFx(() -> toolbar.prefHeight(-1));
        double vMaxH = onFx(() -> toolbar.maxHeight(-1));
        double vPrefW = onFx(() -> toolbar.prefWidth(-1));
        double vMaxW = onFx(() -> toolbar.maxWidth(-1));
        assertThat(vMaxH).isEqualTo(vPrefH);
        assertThat(vMaxW).isEqualTo(vPrefW);

        for (String horizPos : new String[]{
                com.uniscrcpy.util.AppConfig.POS_TOP,
                com.uniscrcpy.util.AppConfig.POS_BOTTOM}) {
            onFx(() -> {
                toolbar.setDockPosition(horizPos);
                return null;
            });
            assertThat(toolbar.dockPosition()).isEqualTo(horizPos);
            assertThat(toolbar.orientation()).isEqualTo(javafx.geometry.Orientation.HORIZONTAL);
            assertThat(toolbar.getChildren().stream()
                    .filter(javafx.scene.control.Separator.class::isInstance)
                    .map(n -> ((javafx.scene.control.Separator) n).getOrientation())
                    .toList()).containsOnly(javafx.geometry.Orientation.VERTICAL);
            double pw = onFx(() -> toolbar.prefWidth(-1));
            double ph = onFx(() -> toolbar.prefHeight(-1));
            assertThat(pw).isGreaterThan(ph);
        }

        onFx(() -> {
            toolbar.setDockPosition(com.uniscrcpy.util.AppConfig.POS_LEFT);
            return null;
        });
        assertThat(toolbar.orientation()).isEqualTo(javafx.geometry.Orientation.VERTICAL);
        assertThat(toolbar.dockPosition()).isEqualTo(com.uniscrcpy.util.AppConfig.POS_LEFT);
        assertThat(onFx(() -> toolbar.maxHeight(-1))).isEqualTo(onFx(() -> toolbar.prefHeight(-1)));
    }
}
