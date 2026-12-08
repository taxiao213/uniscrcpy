package com.uniscrcpy.adapter.android;

import com.uniscrcpy.device.DeviceInfo;
import com.uniscrcpy.util.ProcessRunner;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.TimeUnit;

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

        /** 携带 stdin 数据执行（sync push 被拒时的 shell 通道兜底）。 */
        default ProcessRunner.Result runWithStdin(List<String> command, byte[] stdinBytes,
                                                  long timeoutSec) {
            return ProcessRunner.runWithStdin(command, stdinBytes, timeoutSec, TimeUnit.SECONDS);
        }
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
        return new DeviceInfo(sn, model, version, com.uniscrcpy.adapter.Platform.ANDROID,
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

    /**
     * adb connect IP:端口。措辞判成功后**必须以 devices 出现该目标为最终证据**：
     * `already connected` 陷阱（真机实锤 2026-12-08）——历史失败尝试会让 adb 表残留
     * 记录，之后对**错误 IP** connect 永远立即返回 already connected + exit 0 而通道
     * 根本没建立；devices 里目标不存在是唯一可靠识破手段。3 次×1s 容忍真实成功
     * 瞬间的枚举滞后（connectWireless 由后台线程调用，可阻塞）。
     */
    public ConnectResult connect(String addr) {
        ProcessRunner.Result r = runner.run(List.of(adb.toString(), "connect", addr), 15);
        ConnectResult parsed = parseConnect(r.ok() ? r.stdout() : r.stderr() + r.stdout());
        if (!parsed.ok()) {
            return parsed;
        }
        for (int i = 0; i < connectVerifyTries; i++) {
            if (listTargets().contains(addr)) {
                return parsed;
            }
            if (i + 1 < connectVerifyTries) {
                try {
                    Thread.sleep(CONNECT_VERIFY_INTERVAL_MS);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    break;
                }
            }
        }
        return new ConnectResult(false, "目标通道未建立（" + addr + "）：connect 措辞称成功"
                + "但设备未上线——多为 adb 残留记录；请核对手机无线调试页的地址与端口"
                + "（手机重启后端口会变），确认后重试");
    }

    /** connect 措辞判成功后向 devices 核验的次数/间隔（测试可缩短）。 */
    int connectVerifyTries = 3;
    static final long CONNECT_VERIFY_INTERVAL_MS = 1000;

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

    // ---- USB 转无线引导（USB 取 IP + 一键 tcpip）----

    /** 引导步骤②：adb -s sn tcpip 5555（adbd 重启到 TCP 监听模式）。 */
    public ConnectResult tcpip(String sn) {
        ProcessRunner.Result r = runner.run(tcpipCommand(adb.toString(), sn), 15);
        return parseTcpip((r.stdout() + r.stderr()).trim());
    }

    /** tcpip 命令构造（静态便于 golden 单测）。 */
    public static List<String> tcpipCommand(String adbPath, String sn) {
        return List.of(adbPath, "-s", sn, "tcpip", "5555");
    }

    /** 解析 tcpip 输出：成功形如 "restarting in TCP mode port: 5555"。 */
    static ConnectResult parseTcpip(String output) {
        String msg = output == null ? "" : output.trim();
        boolean ok = msg.contains("TCP mode") || msg.contains("restarting");
        return new ConnectResult(ok, ok ? msg : (msg.isEmpty() ? "tcpip 未确认" : msg));
    }

    /** 引导步骤①：读设备 Wi-Fi IP（adb shell ip route → wlan0 行的 src 地址）。 */
    public String wifiIp(String sn) {
        ProcessRunner.Result r = runner.run(ipRouteCommand(adb.toString(), sn), 15);
        return parseWifiIp(r.stdout());
    }

    /** ip route 命令构造（静态便于 golden 单测）。 */
    public static List<String> ipRouteCommand(String adbPath, String sn) {
        return List.of(adbPath, "-s", sn, "shell", "ip", "route");
    }

    /**
     * 解析 ip route 输出：取 {@code dev wlan0} 行的 {@code src <IPv4>}。
     * 多接口只认 wlan0；无 wlan0/无 src 返回 null。
     */
    static String parseWifiIp(String output) {
        if (output == null || output.isBlank()) {
            return null;
        }
        java.util.regex.Matcher m = java.util.regex.Pattern.compile(
                "^.*\\bdev wlan0\\b.*\\bsrc\\s+(\\d{1,3}(?:\\.\\d{1,3}){3}).*$",
                java.util.regex.Pattern.MULTILINE).matcher(output);
        return m.find() ? m.group(1) : null;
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

    /**
     * 安装 APK（adb install -r 覆盖安装）。安装耗时随包体积，超时给足 300s。
     * 返回 null = 成功；否则返回失败原因（adb 的 Failure 输出）。
     */
    public String installApk(String sn, Path apk) {
        ProcessRunner.Result r = runner.run(List.of(adb.toString(), "-s", sn,
                "install", "-r", apk.toString()), 300);
        if (r.ok() && r.stdout().contains("Success")) {
            log.info("adb install ok: {} -> {}", apk, sn);
            return null;
        }
        String reason = r.output().isBlank() ? "exit=" + r.exitCode() : r.output().trim();
        log.warn("adb install failed: {} -> {} : {}", apk, sn, reason);
        return reason;
    }

    /**
     * 推送任意文件到设备（shell 协议 push，目标一般为 /sdcard/Download/）。
     * 返回 null = 成功；否则返回失败原因。
     */
    public String pushFile(String sn, Path local, String remotePath) {
        boolean ok = push(sn, local, remotePath);
        if (ok) {
            log.info("adb push ok: {} -> {}:{}", local, sn, remotePath);
            return null;
        }
        return "adb push 失败（详见应用日志）";
    }

    public String shell(String sn, String command) {
        return shell(sn, command, 10);
    }

    private List<String> shellCmd(String sn, String deviceCommand) {
        return List.of(adb.toString(), "-s", sn, "shell", deviceCommand);
    }

    /**
     * sync push 被设备拒绝时的兜底：base64 分块经 shell 通道写入
     * （绕过 adbd sync 协议——部分定制 ROM 的 sepolicy 拒绝 sync create）。
     * 完成后按 wc -c 校验大小。
     */
    /**
     * shell 通道推送兜底：stdin 管道 `adb shell cat &gt; file`，绕过 adbd sync 协议，
     * 无命令行长度限制（91KB 一次到位），完成后按 wc -c 校验大小。
     */
    /**
     * 探针：stdin-cat 写入 + wc -c 校验，返回校验结果字符串（"2"=成功）。
     */
    public String probeStdinWrite(String sn, String remotePath, byte[] data) {
        ProcessRunner.Result r = runner.runWithStdin(shellCmd(sn,
                "cat > '" + remotePath + "'"), data, 10);
        if (!r.ok()) {
            return "写入失败 exit=" + r.exitCode() + " err=" + r.output();
        }
        return runner.run(shellCmd(sn, "wc -c < '" + remotePath + "'"), 5).stdout().trim();
    }

    /**
     * su 通道推送（Magisk root 设备）：部分定制 ROM 的 sepolicy 拒绝 shell 用户
     * 在 /data/local/tmp 创建文件（sync 与 shell 重定向均被拒），但 su（uid=0，
     * magisk context）不受限。要求 Magisk 对 shell 放行 su。
     */
    /** 本地文件 MD5（与设备端 su md5sum 比对用）。 */
    public String md5sumLocal(Path file) throws Exception {
        var md = java.security.MessageDigest.getInstance("MD5");
        try (var in = java.nio.file.Files.newInputStream(file)) {
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) > 0) {
                md.update(buf, 0, n);
            }
        }
        var hex = new StringBuilder();
        for (byte b : md.digest()) {
            hex.append(String.format("%02x", b));
        }
        return hex.toString();
    }

    public boolean pushViaSu(String sn, Path local, String remotePath) {
        try {
            byte[] data = java.nio.file.Files.readAllBytes(local);
            ProcessRunner.Result r = runner.runWithStdin(shellCmd(sn,
                    "su -c 'cat > '" + remotePath + "''"), data, 60);
            if (!r.ok()) {
                log.warn("pushViaSu failed (exit={}, timedOut={}): {}",
                        r.exitCode(), r.timedOut(), r.output());
                return false;
            }
            ProcessRunner.Result size = runner.run(shellCmd(sn,
                    "su -c 'wc -c < \"" + remotePath + "\"'"), 15);
            boolean ok = size.ok() && size.stdout().trim().equals(String.valueOf(data.length));
            if (!ok) {
                log.warn("pushViaSu size mismatch: expect={} got={}", data.length, size.stdout());
            }
            return ok;
        } catch (IOException e) {
            log.warn("pushViaSu read local failed: {}", e.toString());
            return false;
        }
    }

    public boolean pushViaShell(String sn, Path local, String remotePath) {
        try {
            byte[] data = java.nio.file.Files.readAllBytes(local);
            ProcessRunner.Result r = runner.runWithStdin(shellCmd(sn,
                    "cat > '" + remotePath + "'"), data, 60);
            if (!r.ok()) {
                log.warn("pushViaStdin failed (exit={}, timedOut={}): {}",
                        r.exitCode(), r.timedOut(), r.output());
                return false;
            }
            ProcessRunner.Result size = runner.run(shellCmd(sn,
                    "wc -c < '" + remotePath + "'"), 15);
            boolean ok = size.ok() && size.stdout().trim().equals(String.valueOf(data.length));
            if (!ok) {
                log.warn("pushViaStdin size mismatch: expect={} got={}", data.length, size.stdout());
            }
            return ok;
        } catch (IOException e) {
            log.warn("pushViaStdin read local failed: {}", e.toString());
            return false;
        }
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
