package com.uniscrcpy.ui;

import com.uniscrcpy.adapter.DeviceCaps;
import com.uniscrcpy.adapter.Platform;
import com.uniscrcpy.util.AppConfig;
import com.uniscrcpy.util.I18n;
import javafx.scene.Node;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.control.Separator;
import javafx.scene.layout.HBox;
import javafx.scene.layout.VBox;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;

class ToolbarShortcutTest {

    @BeforeAll
    static void initToolkit() {
        try {
            javafx.application.Platform.runLater(() -> {
            });
        } catch (IllegalStateException e) {
            javafx.application.Platform.startup(() -> {
            });
        }
    }

    @AfterEach
    void restoreLanguage() {
        I18n.setLang(I18n.Lang.ZH);
    }

    private static SideToolbar.Actions noopActions() {
        return noopActions(() -> false);
    }

    private static SideToolbar.Actions noopActions(java.util.function.BooleanSupplier topState) {
        Runnable noop = () -> {
        };
        return new SideToolbar.Actions(noop, noop, noop, noop, noop, noop,
                noop, noop, noop, noop, noop, noop, noop, noop,
                topState, () -> false);
    }

    private static <T> T onFx(Callable<T> call) throws Exception {
        AtomicReference<T> ref = new AtomicReference<>();
        AtomicReference<Exception> err = new AtomicReference<>();
        CountDownLatch latch = new CountDownLatch(1);
        javafx.application.Platform.runLater(() -> {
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

    private static List<String> buttonIds(SideToolbar toolbar) {
        return toolbar.getChildren().stream()
                .filter(Button.class::isInstance)
                .map(n -> String.valueOf(n.getUserData()))
                .toList();
    }

    private static long sepCount(SideToolbar toolbar) {
        return toolbar.getChildren().stream()
                .filter(Separator.class::isInstance)
                .count();
    }

    private static String firstLabel(HBox row) {
        return row.getChildren().stream()
                .filter(Label.class::isInstance)
                .map(Label.class::cast)
                .findFirst().orElseThrow().getText();
    }

    @Test
    @DisplayName("default and available lists respect platform capabilities and place top first with textInput")
    void defaultAndAvailable_perPlatform() {
        assertThat(ToolbarShortcut.defaultOrder(ToolbarShortcut.customizationCaps(Platform.ANDROID)))
                .containsExactly(
                        ToolbarShortcut.TOP,
                        ToolbarShortcut.SHOT, ToolbarShortcut.ROTATE, ToolbarShortcut.SCREEN_OFF,
                        ToolbarShortcut.POWER, ToolbarShortcut.VOL_UP, ToolbarShortcut.VOL_DOWN,
                        ToolbarShortcut.PASTE, ToolbarShortcut.TEXT_INPUT);
        assertThat(ToolbarShortcut.availableFor(ToolbarShortcut.customizationCaps(Platform.ANDROID)))
                .contains(ToolbarShortcut.TOP, ToolbarShortcut.TEXT_INPUT)
                .hasSize(9);

        assertThat(ToolbarShortcut.defaultOrder(ToolbarShortcut.customizationCaps(Platform.HARMONY)))
                .doesNotContain(ToolbarShortcut.SCREEN_OFF)
                .startsWith(ToolbarShortcut.TOP)
                .contains(ToolbarShortcut.PASTE, ToolbarShortcut.TEXT_INPUT)
                .hasSize(8);
        assertThat(ToolbarShortcut.availableFor(ToolbarShortcut.customizationCaps(Platform.HARMONY)))
                .doesNotContain(ToolbarShortcut.SCREEN_OFF)
                .contains(ToolbarShortcut.TOP, ToolbarShortcut.TEXT_INPUT)
                .hasSize(8);

        assertThat(ToolbarShortcut.defaultOrder(ToolbarShortcut.customizationCaps(Platform.IOS)))
                .containsExactly(
                        ToolbarShortcut.TOP,
                        ToolbarShortcut.SHOT, ToolbarShortcut.POWER,
                        ToolbarShortcut.VOL_UP, ToolbarShortcut.VOL_DOWN,
                        ToolbarShortcut.PASTE, ToolbarShortcut.TEXT_INPUT);
        assertThat(ToolbarShortcut.availableFor(ToolbarShortcut.customizationCaps(Platform.IOS)))
                .doesNotContain(ToolbarShortcut.ROTATE, ToolbarShortcut.SCREEN_OFF)
                .contains(ToolbarShortcut.TOP, ToolbarShortcut.TEXT_INPUT)
                .hasSize(7);
    }

    @Test
    @DisplayName("parse distinguishes null default, empty list, dedup, and unknown IDs")
    void parse_edgeCases() {
        assertThat(ToolbarShortcut.parse(null, DeviceCaps.android()))
                .isEqualTo(ToolbarShortcut.defaultOrder(DeviceCaps.android()));
        assertThat(ToolbarShortcut.parse("", DeviceCaps.android())).isEmpty();
        assertThat(ToolbarShortcut.parse("top,unknown,shot,top,screenOff", DeviceCaps.iosNativeControl()))
                .containsExactly(ToolbarShortcut.TOP, ToolbarShortcut.SHOT);
    }

    @Test
    @DisplayName("iOS USB and AirPlay share config while AirPlay filters unsupported buttons")
    void iosSharedConfig_airPlayFilters(@TempDir Path dir) throws Exception {
        AppConfig cfg = AppConfig.load(dir.resolve("config.properties"));
        cfg.setToolbarShortcuts("ios", "top,textInput,shot,power");

        SideToolbar usbBar = onFx(() -> new SideToolbar(noopActions(), DeviceCaps.iosNativeControl(), Platform.IOS, cfg));
        SideToolbar airPlayBar = onFx(() -> new SideToolbar(noopActions(), DeviceCaps.iosViewOnly(), Platform.IOS, cfg));

        assertThat(buttonIds(usbBar))
                .containsExactly("close", "menu", "top", "textInput", "shot", "power", "back", "home", "recent");
        assertThat(buttonIds(airPlayBar))
                .containsExactly("close", "menu", "top", "shot");
        assertThat(sepCount(usbBar)).isEqualTo(2);
        assertThat(sepCount(airPlayBar)).isEqualTo(1);
    }

    @Test
    @DisplayName("empty middle section merges separators cleanly")
    void emptyMiddle_mergesSeparators(@TempDir Path dir) throws Exception {
        AppConfig cfg = AppConfig.load(dir.resolve("config.properties"));
        cfg.setToolbarShortcuts("android", "");
        cfg.setToolbarShortcuts("ios", "");

        SideToolbar androidBar = onFx(() -> new SideToolbar(noopActions(), DeviceCaps.android(), Platform.ANDROID, cfg));
        SideToolbar airPlayBar = onFx(() -> new SideToolbar(noopActions(), DeviceCaps.iosViewOnly(), Platform.IOS, cfg));

        assertThat(buttonIds(androidBar)).containsExactly("close", "menu", "back", "home", "recent");
        assertThat(sepCount(androidBar)).isEqualTo(1);
        assertThat(buttonIds(airPlayBar)).containsExactly("close", "menu");
        assertThat(sepCount(airPlayBar)).isEqualTo(0);
    }

    @Test
    @DisplayName("saving updates all open windows of the same platform only")
    void syncAcrossSamePlatformWindows(@TempDir Path dir) throws Exception {
        AppConfig cfg = AppConfig.load(dir.resolve("config.properties"));
        SideToolbar a1 = onFx(() -> new SideToolbar(noopActions(), DeviceCaps.android(), Platform.ANDROID, cfg));
        SideToolbar a2 = onFx(() -> new SideToolbar(noopActions(), DeviceCaps.android(), Platform.ANDROID, cfg));
        SideToolbar h1 = onFx(() -> new SideToolbar(noopActions(), DeviceCaps.harmony(), Platform.HARMONY, cfg));

        onFx(() -> {
            cfg.setToolbarShortcuts("android", "textInput,top");
            cfg.notifyToolbarShortcutsChanged("android");
            return null;
        });

        assertThat(buttonIds(a1)).containsExactly("close", "menu", "textInput", "top", "back", "home", "recent");
        assertThat(buttonIds(a2)).containsExactly("close", "menu", "textInput", "top", "back", "home", "recent");
        assertThat(buttonIds(h1)).containsExactly(
                "close", "menu", "top", "shot", "rotate", "power", "volUp", "volDown", "paste", "textInput", "back", "home", "recent");

        // dispose 后不再响应变更
        onFx(() -> {
            a2.dispose();
            cfg.setToolbarShortcuts("android", "shot");
            cfg.notifyToolbarShortcutsChanged("android");
            return null;
        });
        assertThat(buttonIds(a1)).containsExactly("close", "menu", "shot", "back", "home", "recent");
        assertThat(buttonIds(a2)).containsExactly("close", "menu", "textInput", "top", "back", "home", "recent");
    }

    @Test
    @DisplayName("menu places Customize Shortcuts directly before separator above About in ZH and EN")
    void menuContainsCustomizeBeforeSeparator() throws Exception {
        AtomicBoolean invoked = new AtomicBoolean();
        SideToolbar toolbar = onFx(() -> {
            SideToolbar tb = new SideToolbar(noopActions());
            tb.setOnCustomize(() -> invoked.set(true));
            return tb;
        });

        VBox zhBox = onFx(toolbar::buildMenuContent);
        List<Node> zhKids = zhBox.getChildren();
        int zhSize = zhKids.size();
        assertThat(zhKids.get(zhSize - 2)).isInstanceOf(Separator.class);
        HBox zhCustomizeRow = (HBox) zhKids.get(zhSize - 3);
        Label zhLabel = zhCustomizeRow.getChildren().stream()
                .filter(Label.class::isInstance).map(Label.class::cast).findFirst().orElseThrow();
        assertThat(zhLabel.getText()).isEqualTo("自定义快捷键");
        // 返回、主页、最近任务排在「自定义快捷键」前面
        List<String> labelsBeforeCustomize = List.of(
                firstLabel((HBox) zhKids.get(zhSize - 6)),
                firstLabel((HBox) zhKids.get(zhSize - 5)),
                firstLabel((HBox) zhKids.get(zhSize - 4)));
        assertThat(labelsBeforeCustomize).containsExactly("返回", "主页", "最近任务");
        Label zhAbout = ((HBox) zhKids.get(zhSize - 1)).getChildren().stream()
                .filter(Label.class::isInstance).map(Label.class::cast).findFirst().orElseThrow();
        assertThat(zhAbout.getText()).isEqualTo("关于 uniscrcpy");

        I18n.setLang(I18n.Lang.EN);
        VBox enBox = onFx(toolbar::buildMenuContent);
        List<Node> enKids = enBox.getChildren();
        HBox enCustomizeRow = (HBox) enKids.get(enKids.size() - 3);
        Label enLabel = enCustomizeRow.getChildren().stream()
                .filter(Label.class::isInstance).map(Label.class::cast).findFirst().orElseThrow();
        assertThat(enLabel.getText()).isEqualTo("Customize Shortcuts");
    }

    @Test
    @DisplayName("top button added to toolbar reflects active highlight state")
    void topButton_reflectsActiveState(@TempDir Path dir) throws Exception {
        AppConfig cfg = AppConfig.load(dir.resolve("config.properties"));
        cfg.setToolbarShortcuts("android", "top");
        AtomicBoolean top = new AtomicBoolean(true);

        SideToolbar toolbar = onFx(() -> new SideToolbar(noopActions(top::get), DeviceCaps.android(), Platform.ANDROID, cfg));
        assertThat(onFx(() -> toolbar.lookupAll(".top-btn.active"))).isNotEmpty();

        top.set(false);
        onFx(() -> {
            toolbar.refreshToggles();
            return null;
        });
        assertThat(onFx(() -> toolbar.lookupAll(".top-btn.active"))).isEmpty();
    }
}
