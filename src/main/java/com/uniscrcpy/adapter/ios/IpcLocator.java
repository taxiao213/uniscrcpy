package com.uniscrcpy.adapter.ios;

import com.uniscrcpy.util.Platform;
import com.uniscrcpy.util.ProcessRunner;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.TimeUnit;

/**
 * iphone-control 定位：IPHONE_CONTROL_BIN 环境变量 → 系统 PATH →
 * 应用内置 resources/iphone-control/&lt;平台&gt;/iphone-control。
 *
 * <p>与 {@link GoIosLocator} / AdbLocator / HdcLocator 同模式，确保三平台开箱即用。</p>
 *
 * <p>iphone-control 作用：iOS 27+ 原生零签名远控（CoreDevice + HID 注入）；
 * iOS 17-26 自动退 WDA 模式（需免费 Apple ID 7 天重签）。</p>
 *
 * <p>二进制来源：<a href="https://github.com/Derrors/iphone-control/releases">
 * github.com/Derrors/iphone-control/releases</a>（MIT）。</p>
 */
public final class IpcLocator {

    private static final Logger log = LoggerFactory.getLogger(IpcLocator.class);
    private static volatile Path cached;

    private IpcLocator() {
    }

    public static Path locate() {
        Path p = cached;
        if (p != null) return p;
        synchronized (IpcLocator.class) {
            if (cached == null) cached = doLocate();
            return cached;
        }
    }

    private static Path doLocate() {
        // 1. 环境变量
        String env = System.getenv("IPHONE_CONTROL_BIN");
        if (env != null && !env.isBlank() && Files.isExecutable(Path.of(env))) {
            log.info("iphone-control from IPHONE_CONTROL_BIN: {}", env);
            return Path.of(env);
        }

        // 2. 系统 PATH
        String name = binaryName();
        if (verify(Path.of(name))) {
            try {
                Path which = Path.of(ProcessRunner.run(
                        List.of("which", name), 5, TimeUnit.SECONDS).stdout().trim());
                if (Files.exists(which)) {
                    log.info("iphone-control from PATH: {}", which);
                    return which;
                }
            } catch (Exception ignored) { /* Windows 无 which */ }
            log.info("iphone-control from PATH (literal)");
            return Path.of(name);
        }

        // 3. 内置资源 → 提取到 ~/.uniscrcpy/tools/<platformDir>/
        String res = "/iphone-control/" + resourceDir() + "/" + name;
        try (InputStream in = IpcLocator.class.getResourceAsStream(res)) {
            if (in != null) {
                Path bin = extractBundled(res, name);
                if (Platform.os() == Platform.Os.WINDOWS) {
                    // wind 是常驻 daemon（回环 TCP 8200）：mac/Linux 常驻由 launchd/systemd
                    // 承担，Windows 没有任何拉起机制——app 必须自己负责，否则 8200 永远不通
                    startBundledDaemon(bin);
                }
                return bin;
            }
        } catch (IOException e) {
            log.debug("bundled iphone-control extract failed: {}", e.toString());
        }

        throw new IllegalStateException("""
                未找到 iphone-control。请任选其一：
                1) 从 https://github.com/Derrors/iphone-control/releases 下载对应平台二进制放入 PATH；
                2) 设置环境变量 IPHONE_CONTROL_BIN 指向 iphone-control 可执行文件；
                3) 将 iphone-control 放置到 ~/.uniscrcpy/tools/iphone-control/<平台>/""");
    }

    /** 资源目录：与 hdc/adb 完全对齐的架构目录约定（mac-arm64 / mac-x64 / linux-64 / windows-x64）。
     *  2026-12-05 改版：此前 mac 单目录 + universal 二进制——现按架构分发 fork Release 对应资产。 */
    static String resourceDir() {
        return Platform.platformDir();
    }

    static String binaryName() {
        // Windows 打包的是常驻 daemon 形态 iphone-control-wind.exe（名字必须对齐
        // 资源目录里的实际文件，否则 getResourceAsStream 落空 → iOS 发现整体失效）；
        // mac/Linux 是 CLI+常驻 daemon 同体，名为 iphone-control
        return Platform.os() == Platform.Os.WINDOWS ? "iphone-control-wind.exe" : "iphone-control";
    }

    static Path extractBundled(String resource, String binaryName) throws IOException {
        Path targetDir = Path.of(System.getProperty("user.home"), ".uniscrcpy", "tools",
                Platform.platformDir());
        Files.createDirectories(targetDir);
        Path target = targetDir.resolve(binaryName);
        try (InputStream in = IpcLocator.class.getResourceAsStream(resource)) {
            if (in == null) throw new IOException("resource not found: " + resource);
            Files.copy(in, target, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
        }
        target.toFile().setExecutable(true);
        log.info("iphone-control extracted to {}", target);
        return target;
    }

    /** 验证 iphone-control 二进制可用（status 命令能正常输出）。 */
    public static boolean verify(Path bin) {
        if (Platform.os() == Platform.Os.WINDOWS) {
            // wind 是常驻 daemon：可用性由 8200 端口连通性决定（startBundledDaemon
            // 已负责拉起），不吃 status CLI 子命令——按 CLI 验证会误杀
            return Files.isRegularFile(bin);
        }
        try {
            ProcessRunner.Result r = ProcessRunner.run(
                    List.of(bin.toString(), "status"), 5, TimeUnit.SECONDS);
            return r.ok() && (r.stdout().contains("状态") || r.stdout().contains("daemon") || r.stdout().contains("就绪"));
        } catch (Exception e) {
            return false;
        }
    }

    /** Windows daemon 控制端口——与 IpcEndpoint.WINDOWS_DEFAULT（127.0.0.1:27042）锁定同源，
     *  勿写死 8200（那是 viewer HTTP 兜底口，daemon 不监听）。 */
    private static final int WIND_PORT = Integer.parseInt(
            IpcEndpoint.WINDOWS_DEFAULT.substring(IpcEndpoint.WINDOWS_DEFAULT.lastIndexOf(':') + 1));

    /**
     * 拉起 wind 常驻 daemon 并等待控制端口就绪（已在跑则跳过，幂等）。
     * 输出重定向到日志文件（daemon 常写 stdout，管道不读会填塞子进程）。
     */
    private static void startBundledDaemon(Path windExe) {
        if (daemonPortOpen()) {
            log.info("wind daemon already listening on {}", WIND_PORT);
            return;
        }
        try {
            Path out = Path.of(System.getProperty("user.home"), ".uniscrcpy", "logs", "wind-daemon.log");
            Files.createDirectories(out.getParent());
            ProcessBuilder pb = new ProcessBuilder(windExe.toString())
                    .redirectErrorStream(true)
                    .redirectOutput(ProcessBuilder.Redirect.appendTo(out.toFile()));
            pb.start();
            log.info("wind daemon launched: {} (out -> {})", windExe, out);
        } catch (IOException e) {
            log.warn("wind daemon launch failed: {}", e.toString());
            return;
        }
        for (int i = 0; i < 20; i++) { // 最多等 10s 控制端口就绪
            if (daemonPortOpen()) {
                log.info("wind daemon ready on {} (waited {}ms)", WIND_PORT, (i + 1) * 500L);
                return;
            }
            try {
                Thread.sleep(500);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return;
            }
        }
        log.warn("wind daemon did not open {} in 10s (may still be booting)", WIND_PORT);
    }

    private static boolean daemonPortOpen() {
        try (java.net.Socket s = new java.net.Socket()) {
            s.connect(new java.net.InetSocketAddress("127.0.0.1", WIND_PORT), 300);
            return true;
        } catch (IOException e) {
            return false;
        }
    }
}
