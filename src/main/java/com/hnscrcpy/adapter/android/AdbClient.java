package com.hnscrcpy.adapter.android;

import com.hnscrcpy.device.DeviceInfo;
import com.hnscrcpy.util.ProcessRunner;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * adb 子进程封装（对标 adapter.harmony.HdcClient）。
 * M2 使用面：devices/describe/connect/disconnect/reverse/push/shell/screenSize。
 * push/Install 等文件面在 M3 补齐。
 *
 * @Author: taxiao
 * WeChat：他晓
 * Github: https://github.com/taxiao213
 */
public class AdbClient {

    private static final Logger log = LoggerFactory.getLogger(AdbClient.class);

    /** 可注入的命令执行口（测试用桩替换）。 */
    public interface CommandRunner {
        ProcessRunner.Result run(List<String> command, long timeoutSec);
    }

    private final Path adb;
    private final CommandRunner runner;

    public AdbClient(Path adb) {
        this(adb, (cmd, timeoutSec) -> ProcessRunner.run(cmd, timeoutSec, java.util.concurrent.TimeUnit.SECONDS));
    }

    public AdbClient(Path adb, CommandRunner runner) {
        this.adb = adb;
        this.runner = runner;
    }

    public Path adbPath() {
        return adb;
    }

    // ---- 设备发现 ----

    /** 在线设备序列号（仅 state=device；未授权/离线不含）。 */
    public List<String> listTargets() {
        return listTargetsDetailed().stream()
                .filter(e -> "device".equals(e.state()))
                .map(DeviceEntry::serial)
                .toList();
    }

    public record DeviceEntry(String serial, String state) {
    }

    /** 全部设备条目（含 unauthorized/offline——未授权设备必须可见，否则用户不知道要点授权）。 */
    public List<DeviceEntry> listTargetsDetailed() {
        ProcessRunner.Result r = runner.run(List.of(adb.toString(), "devices"), 30);
        if (!r.ok()) {
            log.warn("adb devices failed: {}", r.output());
            return List.of();
        }
        return parseDevicesStates(r.stdout());
    }

    /** 解析 `adb devices` 输出（serial+state）；包可见便于单测。 */
    static List<DeviceEntry> parseDevicesStates(String output) {
        List<DeviceEntry> out = new ArrayList<>();
        for (String line : output.split("\n")) {
            line = line.trim();
            if (line.isEmpty() || line.startsWith("List of devices") || line.startsWith("*")) {
                continue;
            }
            String[] parts = line.split("\\s+", 2);
            if (parts.length >= 2 && !parts[0].isBlank()) {
                out.add(new DeviceEntry(parts[0].trim(), parts[1].trim()));
            }
        }
        return out;
    }

    /** 型号 + 系统版本 + API 级别（getprop）。 */
    public DeviceInfo describe(String sn) {
        String model = prop(sn, "ro.product.model");
        String version = prop(sn, "ro.build.version.release");
        int sdk = 0;
        try {
            sdk = Integer.parseInt(prop(sn, "ro.build.version.sdk").trim());
        } catch (RuntimeException e) {
            log.debug("read sdk failed: {}", e.toString());
        }
        return new DeviceInfo(sn, model, version, com.hnscrcpy.adapter.Platform.ANDROID,
                "device", sdk);
    }

    /** 设备 Android API 级别（探测失败返回 0）。 */
    public int sdkInt(String sn) {
        try {
            return Integer.parseInt(prop(sn, "ro.build.version.sdk").trim());
        } catch (RuntimeException e) {
            return 0;
        }
    }

    private String prop(String sn, String name) {
        ProcessRunner.Result r = runner.run(
                List.of(adb.toString(), "-s", sn, "shell", "getprop", name), 10);
        return r.ok() ? r.stdout().trim() : "";
    }

    // ---- 无线连接 ----

    public record ConnectResult(boolean ok, String message) {
    }

    /** adb connect IP:端口。成功（含 already connected）返回 ok。 */
    public ConnectResult connect(String addr) {
        ProcessRunner.Result r = runner.run(List.of(adb.toString(), "connect", addr), 15);
        return parseConnect(r.ok() ? r.stdout() : r.stderr() + r.stdout());
    }

    /** 解析 connect 输出；包可见便于单测。 */
    static ConnectResult parseConnect(String output) {
        String msg = output == null ? "" : output.trim();
        if (msg.contains("connected to") || msg.contains("already connected")) {
            return new ConnectResult(true, msg);
        }
        return new ConnectResult(false, msg.isEmpty() ? "无法连接" : msg);
    }

    public ConnectResult disconnect(String addr) {
        ProcessRunner.Result r = runner.run(List.of(adb.toString(), "disconnect", addr), 15);
        return new ConnectResult(r.ok(), r.ok() ? "已断开" : r.output().trim());
    }

    // ---- 隧道 / 传输 ----

    /**
     * adb -s sn reverse localabstract:name tcp:localPort。
     * 参数序对齐官方 scrcpy adb.c（remote=设备侧 localabstract 在前，
     * local=宿主侧 tcp 在后）：adbd 在设备侧监听 localabstract:name，
     * 设备进程连接它时被转发到宿主 tcp:localPort（宿主 ServerSocket accept）。
     * 发反了会导致宿主永远收不到连接（表现为投屏黑屏 15s 超时）。
     */
    public boolean reverse(String sn, int localPort, String abstractName) {
        ProcessRunner.Result r = runner.run(reverseCommand(adb.toString(), sn,
                abstractName, localPort), 15);
        if (!r.ok()) {
            log.warn("adb reverse failed: {}", r.output());
        }
        return r.ok();
    }

    /** reverse 命令构造（独立静态便于 golden 顺序单测）。 */
    public static List<String> reverseCommand(String adbPath, String sn,
                                              String abstractName, int localPort) {
        return List.of(adbPath, "-s", sn, "reverse",
                "localabstract:" + abstractName, "tcp:" + localPort);
    }

    /** forward 命令构造（local 在前、remote 在后，与 reverse 相反）。 */
    public static List<String> forwardCommand(String adbPath, String sn,
                                              String abstractName, int localPort) {
        return List.of(adbPath, "-s", sn, "forward",
                "tcp:" + localPort, "localabstract:" + abstractName);
    }

    /** adb -s sn forward tcp:localPort localabstract:name（forward 回退模式用）。 */
    public boolean forward(String sn, int localPort, String abstractName) {
        ProcessRunner.Result r = runner.run(List.of(adb.toString(), "-s", sn,
                "forward", "tcp:" + localPort, "localabstract:" + abstractName), 15);
        if (!r.ok()) {
            log.warn("adb forward failed: {}", r.output());
        }
        return r.ok();
    }

    public boolean forwardRemoveAll(String sn) {
        ProcessRunner.Result r = runner.run(List.of(adb.toString(), "-s", sn, "forward", "--remove-all"), 15);
        return r.ok();
    }

    public boolean reverseRemove(String sn, String abstractName) {
        ProcessRunner.Result r = runner.run(List.of(adb.toString(), "-s", sn,
                "reverse", "--remove", "localabstract:" + abstractName), 15);
        return r.ok();
    }

    public boolean push(String sn, Path local, String remotePath) {
        ProcessRunner.Result r = runner.run(List.of(adb.toString(), "-s", sn,
                "push", local.toString(), remotePath), 60);
        if (!r.ok()) {
            log.warn("adb push failed (exit={}, timedOut={}): {}", r.exitCode(), r.timedOut(), r.output());
        }
        return r.ok();
    }

    public String shell(String sn, String command) {
        return shell(sn, command, 10);
    }

    public String shell(String sn, String command, long timeoutSec) {
        ProcessRunner.Result r = runner.run(
                List.of(adb.toString(), "-s", sn, "shell", command), timeoutSec);
        return r.ok() ? r.stdout() : "";
    }

    /** 屏幕物理分辨率（wm size，Override 优先于 Physical）。 */
    public Optional<int[]> screenSize(String sn) {
        ProcessRunner.Result r = runner.run(
                List.of(adb.toString(), "-s", sn, "shell", "wm", "size"), 10);
        return r.ok() ? parseWmSize(r.stdout()) : Optional.empty();
    }

    /** 解析 `wm size` 输出；包可见便于单测。 */
    static Optional<int[]> parseWmSize(String output) {
        String override = null;
        String physical = null;
        for (String line : output.split("\n")) {
            line = line.trim();
            if (line.startsWith("Physical size:")) {
                physical = line.substring("Physical size:".length()).trim();
            } else if (line.startsWith("Override size:")) {
                override = line.substring("Override size:".length()).trim();
            }
        }
        String v = override != null ? override : physical;
        if (v == null || !v.matches("\\d+x\\d+")) {
            return Optional.empty();
        }
        String[] wh = v.split("x");
        return Optional.of(new int[]{Integer.parseInt(wh[0]), Integer.parseInt(wh[1])});
    }
}
