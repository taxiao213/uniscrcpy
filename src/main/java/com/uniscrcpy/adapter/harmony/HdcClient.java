package com.uniscrcpy.adapter.harmony;

import com.uniscrcpy.device.DeviceInfo;

import com.uniscrcpy.util.ProcessRunner;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * hdc 命令封装。所有设备交互（shell / fport / 文件传输）经过这里。
 * 解析逻辑拆为包可见静态方法，便于单测。
 *
 * @Author: taxiao
 * WeChat：他晓
 * CSDN:http://blog.csdn.net/yin13753884368/article
 * Github:https://github.com/taxiao213
 */

public class HdcClient {

    private static final Logger log = LoggerFactory.getLogger(HdcClient.class);
    private static final Pattern SCREEN_SIZE = Pattern.compile("activeMode:\\s*(\\d+)x(\\d+)");
    private static final Pattern REFRESH_RATE = Pattern.compile("refresh[Rr]ate[=:]\\s*(\\d+)");
    /** uitest dumpLayout 根节点 bounds（JSON 头部 `"bounds":"[0,0][W,H]"`）。 */
    private static final Pattern UI_DUMP_BOUNDS =
            Pattern.compile("\"bounds\":\"\\[0,0\\]\\[(\\d+),(\\d+)\\]\"");

    /** 命令执行 seam：测试注入脚本化实现。 */
    @FunctionalInterface
    interface CommandRunner {
        ProcessRunner.Result run(List<String> command, long timeoutSec);
    }

    private final Path hdc;
    private final CommandRunner runner;

    public HdcClient(Path hdc) {
        this(hdc, (cmd, timeoutSec) -> ProcessRunner.run(cmd, timeoutSec, TimeUnit.SECONDS));
    }

    HdcClient(Path hdc, CommandRunner runner) {
        this.hdc = hdc;
        this.runner = runner;
    }

    public HdcClient() {
        this(HdcLocator.locate());
    }

    /** hdc list targets 原始输出 → 序列号列表。 */
    static List<String> parseTargets(String output) {
        List<String> serials = new ArrayList<>();
        for (String line : output.split("\n")) {
            String s = line.trim();
            if (s.isEmpty() || s.contains("[Empty]") || s.equalsIgnoreCase("empty")) {
                continue;
            }
            serials.add(s);
        }
        return serials;
    }

    /** SP_daemon 屏幕输出 → 分辨率。兼容 activeMode 字段缺失时回落到 refreshrate 行的尺寸。 */
    static Optional<int[]> parseScreenSize(String output) {
        Matcher m = SCREEN_SIZE.matcher(output);
        if (m.find()) {
            return Optional.of(new int[]{Integer.parseInt(m.group(1)), Integer.parseInt(m.group(2))});
        }
        return Optional.empty();
    }

    /**
     * uitest dumpLayout 根节点 bounds → 归一化竖屏基准 {短边, 长边}。
     * dumpLayout 与触摸注入使用同一「当前显示方向」坐标空间（横屏实测根节点
     * [0,0][2860,1272]）——折叠屏展开/收起后它是唯一跟随切换的权威基准源
     * （SP_daemon -screen 报外屏面板固定模式，不跟随，Pura X 实测 2026-12-07）。
     */
    static Optional<int[]> parseUiDumpBounds(String jsonHead) {
        Matcher m = UI_DUMP_BOUNDS.matcher(jsonHead);
        if (m.find()) {
            int w = Integer.parseInt(m.group(1));
            int h = Integer.parseInt(m.group(2));
            return Optional.of(new int[]{Math.min(w, h), Math.max(w, h)});
        }
        return Optional.empty();
    }

    /**
     * uitest dumpLayout 根节点尺寸（折叠屏基准重查源）。dump 落设备临时文件再读头部
     * （根节点 bounds 在前 ~300 字节）。耗时 ~1s（uitest 快照），仅折叠事件后防抖调用。
     */
    public Optional<int[]> uiDumpBounds(String sn) {
        try {
            shell(sn, "uitest dumpLayout -p /data/local/tmp/uniscrcpy_uidump.json", 10);
            String head = shell(sn, "head -c 400 /data/local/tmp/uniscrcpy_uidump.json", 10);
            Optional<int[]> bounds = parseUiDumpBounds(head);
            if (bounds.isEmpty()) {
                log.warn("uitest dumpLayout bounds parse failed for {}: {}", sn,
                        head.length() > 80 ? head.substring(0, 80) : head);
            }
            return bounds;
        } catch (RuntimeException e) {
            log.warn("uitest dumpLayout failed for {}: {}", sn, e.toString());
            return Optional.empty();
        }
    }

    static Optional<Integer> parseRefreshRate(String output) {
        Matcher m = REFRESH_RATE.matcher(output);
        if (m.find()) {
            return Optional.of(Integer.parseInt(m.group(1)));
        }
        return Optional.empty();
    }

    public List<String> listTargets() {
        ProcessRunner.Result r = runner.run(List.of(hdc.toString(), "list", "targets"), 30);
        if (!r.ok()) {
            log.warn("hdc list targets failed: {}", r.output().trim());
            return List.of();
        }
        return parseTargets(r.stdout());
    }

    /** 在指定设备执行 shell 命令（命令字符串由设备端 shell 解析，支持管道）。 */
    public String shell(String sn, String command) {
        return shell(sn, command, 30);
    }

    public String shell(String sn, String command, long timeoutSec) {
        ProcessRunner.Result r = runner.run(
                List.of(hdc.toString(), "-t", sn, "shell", command), timeoutSec);
        return r.output().trim();
    }

    /**
     * 与 {@link #shell(String, String, long)} 相同，但返回完整执行结果（退出码/输出），
     * 供需要区分成功失败的场景（如截图是否真正落盘）使用。
     */
    public ProcessRunner.Result shellResult(String sn, String command, long timeoutSec) {
        return runner.run(List.of(hdc.toString(), "-t", sn, "shell", command), timeoutSec);
    }

    /** 无线调试连接结果：ok 为 hdc 退出码，message 为输出或兜底提示。 */
    public record TconnResult(boolean ok, String message) { }

    /**
     * 无线调试连接：hdc tconn &lt;ip:port&gt;。
     * 成功后设备会以 ip:port 形式出现在 list targets，由设备轮询自动发现。
     */
    public TconnResult tconn(String addr) {
        ProcessRunner.Result r = runner.run(List.of(hdc.toString(), "tconn", addr), 15);
        String out = r.output().trim();
        boolean ok = acceptConnOutput(r.ok(), out);
        String message = out.isEmpty() ? (ok ? "已发起连接" : "连接失败") : out;
        log.info("tconn {}: {}", addr, message);
        return new TconnResult(ok, message);
    }

    /**
     * hdc tconn 家族结果判定——**退出码不可信**：真机实锤 `tconn 错误IP` 输出
     * `[Fail]Connect failed` 但**退出码=0**（hdc 3.2.0c），旧实现按 r.ok() 判
     * → 错误 IP 也「连接成功」（用户实测 2026-12-08）。成功输出=`Connect OK`；
     * 重复连接同一地址=`[Info]Target is connected`（目标已连上，按成功）；
     * 其余（空/未知版本措辞）退回退出码。
     */
    private static boolean acceptConnOutput(boolean exitOk, String out) {
        if (out.contains("[Fail]")) {
            return false;
        }
        if (out.contains("Connect OK") || out.contains("Target is connected")) {
            return true;
        }
        return exitOk;
    }

    /**
     * 无线调试断开：hdc tconn &lt;ip:port&gt; -remove。
     * 实测 hdc 无独立 tdisconnect 子命令（或无效），断开走 tconn -remove。
     */
    public TconnResult tdisconnect(String addr) {
        ProcessRunner.Result r = runner.run(
                List.of(hdc.toString(), "tconn", addr, "-remove"), 15);
        String out = r.output().trim();
        // 同 tconn：[Fail] 措辞优先于退出码（hdc 失败也返回 0，见 acceptConnOutput 注释）
        boolean ok = acceptConnOutput(r.ok(), out);
        String message = out.isEmpty() ? (ok ? "已断开" : "断开失败") : out;
        log.info("tconn {} -remove: {}", addr, message);
        return new TconnResult(ok, message);
    }

    public boolean fport(String sn, int localPort, String remote) {
        ProcessRunner.Result r = runner.run(
                List.of(hdc.toString(), "-t", sn, "fport", "tcp:" + localPort, remote), 15);
        if (!r.ok()) {
            log.warn("fport tcp:{} -> {} failed: {}", localPort, remote, r.output().trim());
        }
        return r.ok();
    }

    public boolean fportRemove(String sn, int localPort) {
        ProcessRunner.Result r = runner.run(
                List.of(hdc.toString(), "-t", sn, "fport", "rm", "tcp:" + localPort), 15);
        return r.ok();
    }

    public boolean fileSend(String sn, Path local, String remotePath) {
        ProcessRunner.Result r = runner.run(
                List.of(hdc.toString(), "-t", sn, "file", "send", local.toString(), remotePath), 60);
        if (!r.ok()) {
            log.warn("file send {} -> {} failed: {}", local, remotePath, r.output().trim());
        }
        return r.ok();
    }

    /** 读取设备参数（param get），返回去除换行的值。 */
    public String getParam(String sn, String name) {
        return shell(sn, "param get " + name).trim();
    }

    /** hdc 瞬时错误串（如 [Fail][E000004] 通道建立中）与空值都不算有效参数值。 */
    private static boolean invalidParam(String v) {
        return v.isBlank() || v.equals("null") || v.contains("[Fail]");
    }

    /** 填充设备详情（型号 / 系统版本）。 */
    public DeviceInfo describe(String sn) {
        String model = getParam(sn, "const.product.name");
        if (invalidParam(model)) {
            model = getParam(sn, "const.product.model");
        }
        if (invalidParam(model)) {
            // 设备刚上线时 hdc 报 [Fail][E000004]（communication channel is being
            // established），属瞬时态：等 2s 重试一次；仍失败则留空，不把错误串当型号
            try {
                Thread.sleep(2000);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            model = getParam(sn, "const.product.name");
            if (invalidParam(model)) {
                model = getParam(sn, "const.product.model");
            }
        }
        if (invalidParam(model)) {
            model = "";
        }
        String os = getParam(sn, "const.product.software.version");
        if (invalidParam(os)) {
            os = "";
        }
        return new DeviceInfo(sn, model, os);
    }

    /**
     * 查询屏幕分辨率与刷新率。SP_daemon 输出格式见 HOS_SCRCPY_PROTOCOL.md。
     * 返回 int[]{width, height, refreshRate}，解析失败返回 empty。
     */
    public Optional<int[]> screenSize(String sn) {
        String out = shell(sn, "SP_daemon -screen");
        Optional<int[]> size = parseScreenSize(out);
        if (size.isEmpty()) {
            log.warn("parse screen size failed for {}: {}", sn, out);
            return Optional.empty();
        }
        int[] wh = size.get();
        int rate = parseRefreshRate(out).orElse(60);
        return Optional.of(new int[]{wh[0], wh[1], rate});
    }

    /** 设备是否在线（带一次重试，规避 hdc 偶发超时）。 */
    public boolean isOnline(String sn) {
        if (listTargets().contains(sn)) {
            return true;
        }
        return listTargets().contains(sn);
    }

    public Path hdcPath() {
        return hdc;
    }
}
