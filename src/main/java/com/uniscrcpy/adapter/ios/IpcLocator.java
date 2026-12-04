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
                return extractBundled(res, name);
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

    /** 资源目录（与 adb/go-ios 风格一致）：mac=universal，linux-64，windows-x64。 */
    static String resourceDir() {
        return switch (Platform.os()) {
            case WINDOWS -> "windows-x64";
            case MACOS   -> "mac";
            case LINUX   -> "linux-64";
            default -> throw new IllegalStateException("unsupported OS: " + System.getProperty("os.name"));
        };
    }

    static String binaryName() {
        return Platform.os() == Platform.Os.WINDOWS ? "iphone-control.exe" : "iphone-control";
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
        try {
            ProcessRunner.Result r = ProcessRunner.run(
                    List.of(bin.toString(), "status"), 5, TimeUnit.SECONDS);
            return r.ok() && (r.stdout().contains("状态") || r.stdout().contains("daemon") || r.stdout().contains("就绪"));
        } catch (Exception e) {
            return false;
        }
    }
}
