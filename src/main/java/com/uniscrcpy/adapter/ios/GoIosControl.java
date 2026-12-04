package com.uniscrcpy.adapter.ios;

import com.uniscrcpy.adapter.ControlChannel;
import com.uniscrcpy.util.ProcessRunner;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.TimeUnit;

/**
 * iOS 远控：go-ios {@code ui} 子命令（DeviceKit backend）。
 *
 * <p>依赖：
 * <ol>
 *   <li>go-ios tunnel 已启动（GoIosTunnelStream / GoIosClient 确保）。</li>
 *   <li>DeviceKit ipa 已安装到 iPhone（一次性：{@code ios ui install} → iOS 信任开发者）。</li>
 * </ol>
 *
 * <p>设计与 {@code DeviceController}（鸿蒙，uitest 命令行）同模式：
 * 每个 SPI 方法 = 一次 {@code ProcessRunner.run(List.of(ios, "ui", ...), 5s)}。
 *
 * @Author: taxiao
 * Github: https://github.com/taxiao213
 */
public final class GoIosControl implements ControlChannel {

    private static final Logger log = LoggerFactory.getLogger(GoIosControl.class);

    /** go-ios 子命令超时（命令行 RPC，5s 够了；超时直接返回，不阻塞 UI 线程）。 */
    private static final long CMD_TIMEOUT_SEC = 5;

    /** go-ios 二进制路径（GoIosLocator 自动：env → PATH → bundled → ~/.uniscrcpy/tools/）。 */
    private final Path iosBin;

    /** 设备 UDID（可 null，go-ios 自动用第一台）。 */
    private final String udid;

    /** 构造：用 {@link GoIosLocator} 自动定位 go-ios，不指定 UDID。 */
    public GoIosControl() {
        this(null, null);
    }

    public GoIosControl(Path iosBin, String udid) {
        this.iosBin = iosBin != null ? iosBin : GoIosLocator.locate();
        this.udid = udid;
    }

    // ---- Helpers ----

    private List<String> cmd(String... parts) {
        java.util.ArrayList<String> a = new java.util.ArrayList<>(parts.length + 2);
        a.add(iosBin.toString());
        if (udid != null && !udid.isBlank()) {
            a.add("--udid");
            a.add(udid);
        }
        for (String p : parts) a.add(p);
        return a;
    }

    /**
     * 执行 go-ios ui 命令，记录失败但不阻塞。
     * go-ios DeviceKit 在 tunnel 未就绪时返回 error JSON，不 exit 非 0，
     * 所以我们用 stderr 关键字 + exitCode 双重判断。
     */
    private void runUi(String... parts) {
        List<String> c = cmd(parts);
        ProcessRunner.Result r = ProcessRunner.run(c, CMD_TIMEOUT_SEC, TimeUnit.SECONDS);
        String what = String.join(" ", parts);
        if (!r.ok() || r.stderr().contains("ERROR") || r.stderr().contains("failed")) {
            log.warn("go-ios {} failed: {}", what, r.output().trim());
        } else {
            log.debug("go-ios {} -> {}", what, r.stdout().trim());
        }
    }

    // ---- 触摸 ----

    @Override
    public void touchDown(int x, int y) {
        runUi("ui", "tap", "--x", String.valueOf(x), "--y", String.valueOf(y));
    }

    @Override
    public void touchMove(int x, int y) {
        // iOS 没有 touch-drag 单命令，用 longpress+swipe 近似：长按起点 + 短距离滑动到终点
        // 但 DeviceKit 可能有 swipe API，这里先用 swipe --x1 --y1 --x2 --y2
        runUi("ui", "swipe",
                "--x1", String.valueOf(x), "--y1", String.valueOf(y),
                "--x2", String.valueOf(x), "--y2", String.valueOf(y));
    }

    @Override
    public void touchUp(int x, int y) {
        // iOS tap 是 down+up 合成的，单独 up 无意义
        // 保持空实现（和 Android/Harmony 的 touch 语义一致：go-ios 单 tap=完整点击）
    }

    @Override
    public void mouseDown(String button, int x, int y) {
        runUi("ui", "longpress", "--x", String.valueOf(x), "--y", String.valueOf(y));
    }

    @Override
    public void mouseMove(String button, int x, int y) {
        runUi("ui", "swipe",
                "--x1", String.valueOf(x), "--y1", String.valueOf(y),
                "--x2", String.valueOf(x), "--y2", String.valueOf(y));
    }

    @Override
    public void mouseUp(String button, int x, int y) {
        // iOS 无单独 up 事件，swipe 终点自然抬指
    }

    @Override
    public void mouseWheelUp(int x, int y) {
        // iOS 滚轮 → 上滑手势（两指 swipe 模拟滚轮滚动）
        runUi("ui", "swipe",
                "--x1", String.valueOf(x), "--y1", String.valueOf(y + 100),
                "--x2", String.valueOf(x), "--y2", String.valueOf(y - 100));
    }

    @Override
    public void mouseWheelDown(int x, int y) {
        runUi("ui", "swipe",
                "--x1", String.valueOf(x), "--y1", String.valueOf(y - 100),
                "--x2", String.valueOf(x), "--y2", String.valueOf(y + 100));
    }

    @Override
    public void mouseWheelStop(int x, int y) {
        // go-ios 滚轮手势无 stop 概念
    }

    // ---- 语义按键（go-ios ui button <name>） ----

    /** button 名 → DeviceKit button constant 映射（真机校准）。 */
    private static String goIosButton(String sem) {
        return switch (sem) {
            case "home", "enter"        -> "home";
            case "back"                 -> "back";       // iOS 15+ DeviceKit 支持
            case "power"                -> "power";
            case "volume_up", "vol_up"  -> "volumeUp";
            case "volume_down", "vol_dn"-> "volumeDown";
            default                     -> sem;
        };
    }

    @Override
    public void keyHome()            { runUi("ui", "button", goIosButton("home")); }
    @Override
    public void keyBack()            { runUi("ui", "button", goIosButton("back")); }
    @Override
    public void keyRecentTasks() {
        // iOS 最近任务 = Home 双击：go-ios 无直接命令，暂用 home 近似
        runUi("ui", "button", "home");
    }
    @Override
    public void keyPower()           { runUi("ui", "button", goIosButton("power")); }
    @Override
    public void keyVolumeUp()        { runUi("ui", "button", goIosButton("volume_up")); }
    @Override
    public void keyVolumeDown()      { runUi("ui", "button", goIosButton("volume_down")); }
    @Override
    public void keyEnter()           { runUi("ui", "button", goIosButton("enter")); }
    @Override
    public void keyBackspace() {
        // go-ios 无直接 backspace button，用 type 注入退格符（或 raw API）
        runUi("ui", "type", "--text", "\b");
    }
    @Override
    public void keyTab()             { runUi("ui", "type", "--text", "\t"); }
    @Override
    public void keyEscape() {
        // iOS 键盘无 Escape，DeviceKit 可能不支持。静默忽略。
        log.debug("iOS: no Escape key, ignoring");
    }

    @Override
    public void keyDpadUp() {
        // iOS 无 DPAD，用 swipe 手势近似
        runUi("ui", "swipe", "--x1", "500", "--y1", "600", "--x2", "500", "--y2", "400");
    }
    @Override
    public void keyDpadDown() {
        runUi("ui", "swipe", "--x1", "500", "--y1", "400", "--x2", "500", "--y2", "600");
    }
    @Override
    public void keyDpadLeft() {
        runUi("ui", "swipe", "--x1", "600", "--y1", "500", "--x2", "400", "--y2", "500");
    }
    @Override
    public void keyDpadRight() {
        runUi("ui", "swipe", "--x1", "400", "--y1", "500", "--x2", "600", "--y2", "500");
    }

    // ---- 旋转 ----

    @Override
    public void setRotationHorizontal() {
        runUi("ui", "orientation", "--state", "landscape");
    }

    @Override
    public void setRotationVertical() {
        runUi("ui", "orientation", "--state", "portrait");
    }

    // ---- ASCII 字符快通道 ----

    @Override
    public boolean typeKeyChar(char c) {
        // go-ios ui type 支持单字符
        // 对于 ASCII 直接走 type --text，快通道
        // 非 ASCII（中文等）返回 false 让调用方走 TextChannel 整段注入
        if (c < 128) {
            runUi("ui", "type", "--text", String.valueOf(c));
            return true;
        }
        return false;
    }

    // ---- 诊断 ----

    /** 探测 DeviceKit backend 是否就绪（5s 内返回非 error JSON）。 */
    public boolean uiBackendReady() {
        ProcessRunner.Result r = ProcessRunner.run(
                cmd("ui", "status", "--nojson"), 5, TimeUnit.SECONDS);
        if (r.ok() && !r.stderr().contains("error") && !r.stderr().contains("refused")) {
            return true;
        }
        log.warn("DeviceKit not ready: {}", r.output().trim());
        return false;
    }

    /** 查询设备屏幕物理尺寸（DeviceKit ui size）。 */
    public int[] screenSize() {
        ProcessRunner.Result r = ProcessRunner.run(cmd("ui", "size"), 5, TimeUnit.SECONDS);
        if (!r.ok()) return null;
        try {
            // go-ios 默认 JSON 输出：{"width":1170,"height":2532}
            String s = r.stdout().trim();
            int wIdx = s.indexOf("width");
            int hIdx = s.indexOf("height");
            if (wIdx < 0 || hIdx < 0) return null;
            int wStart = s.indexOf(':', wIdx) + 1;
            int wEnd = s.indexOf(',', wStart);
            if (wEnd < 0) wEnd = s.indexOf('}', wStart);
            int hStart = s.indexOf(':', hIdx) + 1;
            int hEnd = s.indexOf('}', hStart);
            int w = Integer.parseInt(s.substring(wStart, wEnd).trim());
            int h = Integer.parseInt(s.substring(hStart, hEnd).trim());
            return new int[]{w, h};
        } catch (Exception e) {
            log.debug("parse ui size failed: {}", e.toString());
            return null;
        }
    }
}
