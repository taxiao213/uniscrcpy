package com.uniscrcpy.util;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * @Author: taxiao
 * WeChat：他晓
 * CSDN:http://blog.csdn.net/yin13753884368/article
 * Github:https://github.com/taxiao213
 */

class AppConfigTest {

    @Test
    @DisplayName("round-trips all fields through save/load")
    void saveLoad_roundTrips(@TempDir Path dir) {
        Path file = dir.resolve("config.properties");
        AppConfig cfg = AppConfig.load(file);
        cfg.setLastSerial("SN42");
        cfg.setMaxResolution(480);
        cfg.setBitRateMbps(20);
        cfg.setFps(90);
        cfg.setNoControl(true);
        cfg.save();

        AppConfig loaded = AppConfig.load(file);
        assertThat(loaded.lastSerial()).isEqualTo("SN42");
        assertThat(loaded.maxResolution()).isEqualTo(480);
        assertThat(loaded.bitRateMbps()).isEqualTo(20);
        assertThat(loaded.fps()).isEqualTo(90);
        assertThat(loaded.noControl()).isTrue();
    }

    @Test
    @DisplayName("missing file yields defaults")
    void load_missing_defaults(@TempDir Path dir) {
        AppConfig cfg = AppConfig.load(dir.resolve("nope.properties"));
        assertThat(cfg.lastSerial()).isEmpty();
        assertThat(cfg.maxResolution()).isEqualTo(1080);
        assertThat(cfg.bitRateMbps()).isEqualTo(30);
        assertThat(cfg.fps()).isEqualTo(60);
        assertThat(cfg.noControl()).isFalse();
    }

    @Test
    @DisplayName("corrupt values fall back to defaults")
    void load_corrupt_defaults(@TempDir Path dir) throws Exception {
        Path file = dir.resolve("config.properties");
        java.nio.file.Files.writeString(file, "bitRateMbps=abc\nfps=\n");
        AppConfig cfg = AppConfig.load(file);
        assertThat(cfg.bitRateMbps()).isEqualTo(30);
        assertThat(cfg.fps()).isEqualTo(60);
    }

    @Test
    @DisplayName("persists per-platform toolbar shortcuts including explicit empty value")
    void toolbarShortcuts_roundTripAndEmpty(@TempDir Path dir) {
        Path file = dir.resolve("config.properties");
        AppConfig cfg = AppConfig.load(file);
        assertThat(cfg.toolbarShortcuts("android")).isNull();

        cfg.setToolbarShortcuts("android", "top,shot,power");
        cfg.setToolbarShortcuts("ios", "");
        cfg.setToolbarShortcuts("harmony", "paste,textInput");
        cfg.save();

        AppConfig loaded = AppConfig.load(file);
        assertThat(loaded.toolbarShortcuts("android")).isEqualTo("top,shot,power");
        assertThat(loaded.toolbarShortcuts("ios")).isEqualTo("");
        assertThat(loaded.toolbarShortcuts("harmony")).isEqualTo("paste,textInput");
    }

    @Test
    @DisplayName("toolbar shortcuts listeners notify and can be removed")
    void toolbarShortcuts_listeners(@TempDir Path dir) {
        AppConfig cfg = AppConfig.load(dir.resolve("config.properties"));
        java.util.List<String> events = new java.util.ArrayList<>();
        java.util.function.Consumer<String> listener = events::add;
        cfg.addToolbarShortcutsListener(listener);
        cfg.notifyToolbarShortcutsChanged("ios");
        cfg.removeToolbarShortcutsListener(listener);
        cfg.notifyToolbarShortcutsChanged("android");
        assertThat(events).containsExactly("ios");
    }

    @Test
    @DisplayName("persists toolbar position with normalization and listener dispatch")
    void toolbarPosition_roundTripAndListeners(@TempDir Path dir) {
        Path file = dir.resolve("config.properties");
        AppConfig cfg = AppConfig.load(file);
        assertThat(cfg.toolbarPosition()).isEqualTo(AppConfig.POS_RIGHT);

        cfg.setToolbarPosition("TOP");
        assertThat(cfg.toolbarPosition()).isEqualTo(AppConfig.POS_TOP);
        assertThat(AppConfig.isHorizontalToolbar(AppConfig.POS_TOP)).isTrue();
        assertThat(AppConfig.isHorizontalToolbar(AppConfig.POS_BOTTOM)).isTrue();
        assertThat(AppConfig.isHorizontalToolbar(AppConfig.POS_LEFT)).isFalse();
        assertThat(AppConfig.isHorizontalToolbar(AppConfig.POS_RIGHT)).isFalse();
        cfg.save();
        assertThat(AppConfig.load(file).toolbarPosition()).isEqualTo(AppConfig.POS_TOP);

        cfg.setToolbarPosition("BOTTOM");
        assertThat(cfg.toolbarPosition()).isEqualTo(AppConfig.POS_BOTTOM);
        cfg.save();
        assertThat(AppConfig.load(file).toolbarPosition()).isEqualTo(AppConfig.POS_BOTTOM);

        cfg.setToolbarPosition("invalid");
        assertThat(cfg.toolbarPosition()).isEqualTo(AppConfig.POS_RIGHT);

        java.util.List<String> posEvents = new java.util.ArrayList<>();
        java.util.function.Consumer<String> l = posEvents::add;
        cfg.addToolbarPositionListener(l);
        cfg.setToolbarPosition(AppConfig.POS_LEFT);
        cfg.notifyToolbarPositionChanged();
        cfg.removeToolbarPositionListener(l);
        cfg.setToolbarPosition(AppConfig.POS_BOTTOM);
        cfg.notifyToolbarPositionChanged();
        assertThat(posEvents).containsExactly(AppConfig.POS_LEFT);
    }
}
