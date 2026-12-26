package com.uniscrcpy.util;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;

/**
 * 用户配置持久化：~/.uniscrcpy/config.properties。
 *
 * @Author: taxiao
 * WeChat：他晓
 * CSDN:http://blog.csdn.net/yin13753884368/article
 * Github:https://github.com/taxiao213
 */

public final class AppConfig {

    private static final Logger log = LoggerFactory.getLogger(AppConfig.class);

    private final Path file;
    private String lastSerial = "";
    private String lastWirelessAddr = "";
    /** 分辨率上限（480/720/1080；0=原始分辨率），默认 1080。 */
    private int maxResolution = 1080;
    private int bitRateMbps = 30;
    private int fps = 60;
    private boolean noControl;
    /** 同设备多开会话（三平台通用），默认开启。 */
    private boolean multiOpen = true;
    /** 界面语言（"zh"/"en"），2026-12-16 双语需求；首次启动一律中文（用户定稿）。 */
    private I18n.Lang language = I18n.Lang.ZH;
    /** 投屏控制栏停靠位置（"right"/"left"/"top"/"bottom"，三端统一，默认右侧）。 */
    public static final String POS_RIGHT = "right";
    public static final String POS_LEFT = "left";
    public static final String POS_TOP = "top";
    public static final String POS_BOTTOM = "bottom";
    private String toolbarPosition = POS_RIGHT;
    /** 按平台保存的右侧中间快捷按钮顺序（key=平台小写名，value=逗号分隔 ID；"" 表示用户主动清空）。 */
    private final Map<String, String> toolbarShortcuts = new LinkedHashMap<>();
    /** 快捷按钮变更监听（同平台已打开窗口据此立即刷新）。 */
    private final List<Consumer<String>> toolbarShortcutsListeners = new CopyOnWriteArrayList<>();
    /** 控制栏停靠位置变更监听（三端所有已打开窗口立即同步）。 */
    private final List<Consumer<String>> toolbarPositionListeners = new CopyOnWriteArrayList<>();

    private static final String TOOLBAR_PREFIX = "toolbarShortcuts.";

    private AppConfig(Path file) {
        this.file = file;
    }

    public static AppConfig load() {
        return load(Platform.userHomeDir().resolve("config.properties"));
    }

    /** 路径可注入，便于测试。 */
    public static AppConfig load(Path file) {
        AppConfig cfg = new AppConfig(file);
        if (!Files.isRegularFile(file)) {
            return cfg;
        }
        Properties p = new Properties();
        try (InputStream in = Files.newInputStream(file)) {
            p.load(in);
            cfg.lastSerial = p.getProperty("lastSerial", "");
            cfg.lastWirelessAddr = p.getProperty("lastWirelessAddr", "");
            cfg.maxResolution = parseInt(p.getProperty("maxResolution"), 1080);
            cfg.bitRateMbps = parseInt(p.getProperty("bitRateMbps"), 30);
            cfg.fps = parseInt(p.getProperty("fps"), 60);
            cfg.noControl = Boolean.parseBoolean(p.getProperty("noControl", "false"));
            cfg.multiOpen = Boolean.parseBoolean(p.getProperty("multiOpen", "true"));
            cfg.language = I18n.Lang.parse(p.getProperty("language", "zh"));
            cfg.toolbarPosition = normalizeToolbarPosition(p.getProperty("toolbarPosition", POS_RIGHT));
            for (String key : p.stringPropertyNames()) {
                if (key.startsWith(TOOLBAR_PREFIX) && key.length() > TOOLBAR_PREFIX.length()) {
                    cfg.toolbarShortcuts.put(key.substring(TOOLBAR_PREFIX.length()), p.getProperty(key, ""));
                }
            }
        } catch (IOException e) {
            log.warn("load config failed, using defaults: {}", e.toString());
        }
        return cfg;
    }

    private static int parseInt(String v, int fallback) {
        try {
            return Integer.parseInt(v.trim());
        } catch (Exception e) {
            return fallback;
        }
    }

    public void save() {
        Properties p = new Properties();
        p.setProperty("lastSerial", lastSerial);
        p.setProperty("lastWirelessAddr", lastWirelessAddr);
        p.setProperty("maxResolution", String.valueOf(maxResolution));
        p.setProperty("bitRateMbps", String.valueOf(bitRateMbps));
        p.setProperty("fps", String.valueOf(fps));
        p.setProperty("noControl", String.valueOf(noControl));
        p.setProperty("multiOpen", String.valueOf(multiOpen));
        p.setProperty("language", language.code());
        p.setProperty("toolbarPosition", toolbarPosition);
        for (var entry : toolbarShortcuts.entrySet()) {
            p.setProperty(TOOLBAR_PREFIX + entry.getKey(), entry.getValue());
        }
        try {
            Files.createDirectories(file.getParent());
            try (OutputStream out = Files.newOutputStream(file)) {
                p.store(out, "uniscrcpy config");
            }
        } catch (IOException e) {
            log.warn("save config failed: {}", e.toString());
        }
    }

    public String lastSerial() {
        return lastSerial;
    }

    public void setLastSerial(String sn) {
        this.lastSerial = sn == null ? "" : sn;
    }

    public String lastWirelessAddr() {
        return lastWirelessAddr;
    }

    public void setLastWirelessAddr(String addr) {
        this.lastWirelessAddr = addr == null ? "" : addr;
    }

    public int maxResolution() {
        return maxResolution;
    }

    public void setMaxResolution(int v) {
        this.maxResolution = v;
    }

    public int bitRateMbps() {
        return bitRateMbps;
    }

    public void setBitRateMbps(int v) {
        this.bitRateMbps = v;
    }

    public int fps() {
        return fps;
    }

    public void setFps(int v) {
        this.fps = v;
    }

    public boolean noControl() {
        return noControl;
    }

    public void setNoControl(boolean v) {
        this.noControl = v;
    }

    public boolean multiOpen() {
        return multiOpen;
    }

    public void setMultiOpen(boolean v) {
        this.multiOpen = v;
    }

    public I18n.Lang language() {
        return language;
    }

    public void setLanguage(I18n.Lang v) {
        this.language = v == null ? I18n.Lang.ZH : v;
    }

    /** 读取指定平台的自定义快捷按钮原始配置；未配置返回 null，已清空返回 ""。 */
    public String toolbarShortcuts(String platformKey) {
        if (platformKey == null || platformKey.isBlank()) {
            return null;
        }
        return toolbarShortcuts.get(platformKey);
    }

    /** 设置指定平台的自定义快捷按钮配置（传 null 移除并回到默认）。 */
    public void setToolbarShortcuts(String platformKey, String csv) {
        if (platformKey == null || platformKey.isBlank()) {
            return;
        }
        if (csv == null) {
            toolbarShortcuts.remove(platformKey);
        } else {
            toolbarShortcuts.put(platformKey, csv);
        }
    }

    /** 通知同平台窗口刷新工具条（通常在 save() 之后调用）。 */
    public void notifyToolbarShortcutsChanged(String platformKey) {
        for (Consumer<String> listener : toolbarShortcutsListeners) {
            listener.accept(platformKey);
        }
    }

    public void addToolbarShortcutsListener(Consumer<String> listener) {
        if (listener != null) {
            toolbarShortcutsListeners.add(listener);
        }
    }

    public void removeToolbarShortcutsListener(Consumer<String> listener) {
        toolbarShortcutsListeners.remove(listener);
    }

    public static String normalizeToolbarPosition(String pos) {
        if (pos == null) {
            return POS_RIGHT;
        }
        return switch (pos.trim().toLowerCase(java.util.Locale.ROOT)) {
            case POS_LEFT -> POS_LEFT;
            case POS_TOP -> POS_TOP;
            case POS_BOTTOM -> POS_BOTTOM;
            default -> POS_RIGHT;
        };
    }

    /** 是否为横向控制栏（上侧/下侧）。 */
    public static boolean isHorizontalToolbar(String pos) {
        String normalized = normalizeToolbarPosition(pos);
        return POS_TOP.equals(normalized) || POS_BOTTOM.equals(normalized);
    }

    public String toolbarPosition() {
        return toolbarPosition;
    }

    public void setToolbarPosition(String pos) {
        this.toolbarPosition = normalizeToolbarPosition(pos);
    }

    public void notifyToolbarPositionChanged() {
        String pos = this.toolbarPosition;
        for (Consumer<String> listener : toolbarPositionListeners) {
            listener.accept(pos);
        }
    }

    public void addToolbarPositionListener(Consumer<String> listener) {
        if (listener != null) {
            toolbarPositionListeners.add(listener);
        }
    }

    public void removeToolbarPositionListener(Consumer<String> listener) {
        toolbarPositionListeners.remove(listener);
    }
}
