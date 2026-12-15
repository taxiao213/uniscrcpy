package com.uniscrcpy.util;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Properties;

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
}
