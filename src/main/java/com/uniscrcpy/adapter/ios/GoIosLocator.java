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
 * go-ios 定位：GO_IOS_BIN 环境变量 → 系统 PATH（ios version 可执行即认）→
 * 应用内置 resources/go-ios/&lt;平台&gt;/ios（打包时随包分发）。
 *
 * <p>与 {@code AdbLocator} / {@code HdcLocator} 同模式，确保三平台开箱即用。</p>
 *
 * <p>二进制目录对齐 adb：mac/（universal arm64+x86_64 单文件）、linux-64/、windows-x64/。</p>
 */
public final class GoIosLocator {

    private static final Logger log = LoggerFactory.getLogger(GoIosLocator.class);
    private static volatile Path cached;

    private GoIosLocator() {
    }

    public static Path locate() {
        Path p = cached;
        if (p != null) return p;
        synchronized (GoIosLocator.class) {
            if (cached == null) cached = doLocate();
            return cached;
        }
    }

    private static Path doLocate() {
        // 1. 环境变量
        String env = System.getenv("GO_IOS_BIN");
        if (env != null && !env.isBlank() && Files.isExecutable(Path.of(env))) {
            log.info("go-ios from GO_IOS_BIN: {}", env);
            return Path.of(env);
        }

        // 2. 系统 PATH
        String name = binaryName();
        if (verify(Path.of(name))) {
            try {
                // unix: which
                Path which = Path.of(ProcessRunner.run(List.of("which", name), 5, TimeUnit.SECONDS)
                        .stdout().trim());
                if (Files.exists(which)) {
                    log.info("go-ios from PATH: {}", which);
                    return which;
                }
            } catch (Exception ignored) { /* Windows 无 which */ }
            log.info("go-ios from PATH (literal)");
            return Path.of(name);
        }

        // 3. 内置资源 → 提取到 ~/.uniscrcpy/tools/<platformDir>/
        String res = "/go-ios/" + resourceDir() + "/" + name;
        try (InputStream in = GoIosLocator.class.getResourceAsStream(res)) {
            if (in != null) {
                return extractBundled(res, name);
            }
        } catch (IOException e) {
            log.debug("bundled go-ios extract failed: {}", e.toString());
        }

        throw new IllegalStateException("""
                未找到 go-ios。请任选其一：
                1) 从 https://github.com/danielpaulus/go-ios/releases 下载对应平台二进制放入 PATH；
                2) 设置环境变量 GO_IOS_BIN 指向 ios 可执行文件；
                3) 将 ios 放置到 ~/.uniscrcpy/tools/go-ios/<平台>/""");
    }

    /** 资源目录（与 adb 风格一致）：mac=universal，linux-64，windows-x64。 */
    static String resourceDir() {
        return switch (Platform.os()) {
            case WINDOWS -> "windows-x64";
            case MACOS   -> "mac";
            case LINUX   -> "linux-64";
            default -> throw new IllegalStateException("unsupported OS: " + System.getProperty("os.name"));
        };
    }

    static String binaryName() {
        return Platform.os() == Platform.Os.WINDOWS ? "ios.exe" : "ios";
    }

    static Path extractBundled(String resource, String binaryName) throws IOException {
        Path targetDir = Path.of(System.getProperty("user.home"), ".uniscrcpy", "tools",
                Platform.platformDir());
        Files.createDirectories(targetDir);
        Path target = targetDir.resolve(binaryName);
        try (InputStream in = GoIosLocator.class.getResourceAsStream(resource)) {
            if (in == null) throw new IOException("resource not found: " + resource);
            Files.copy(in, target, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
        }
        target.toFile().setExecutable(true);
        log.info("go-ios extracted to {}", target);
        return target;
    }

    /** 验证 go-ios 二进制可用（ios version 能正常输出 version 字段）。 */
    public static boolean verify(Path bin) {
        try {
            ProcessRunner.Result r = ProcessRunner.run(
                    List.of(bin.toString(), "version"), 5, TimeUnit.SECONDS);
            return r.ok() && r.stdout().contains("version");
        } catch (Exception e) {
            return false;
        }
    }
}
