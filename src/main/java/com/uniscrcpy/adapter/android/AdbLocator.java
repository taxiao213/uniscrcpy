package com.uniscrcpy.adapter.android;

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
 * adb 定位：ANDROID_ADB 环境变量 → 系统 PATH（adb -v 可执行即认）→
 * 应用内置 resources/tools/&lt;平台&gt;/adb（打包时随包分发，M2 资源暂缺则跳过）。
 * 与 HdcLocator 同模式；定位失败抛 IllegalStateException 带引导文案。
 *
 * @Author: taxiao
 * Github: https://github.com/taxiao213
 */
public final class AdbLocator {

    private static final Logger log = LoggerFactory.getLogger(AdbLocator.class);
    private static volatile Path cached;

    private AdbLocator() {
    }

    public static Path locate() {
        Path p = cached;
        if (p != null) {
            return p;
        }
        synchronized (AdbLocator.class) {
            if (cached == null) {
                cached = doLocate();
            }
            return cached;
        }
    }

    private static Path doLocate() {
        // 1. 环境变量
        String env = System.getenv("ANDROID_ADB");
        if (env != null && !env.isBlank() && Files.isExecutable(Path.of(env))) {
            log.info("adb from ANDROID_ADB: {}", env);
            return Path.of(env);
        }

        // 2. 系统 PATH
        if (verify(Path.of("adb"))) {
            try {
                Path which = Path.of(ProcessRunner.run(List.of("which", "adb"), 5,
                        TimeUnit.SECONDS).stdout().trim());
                if (Files.exists(which)) {
                    log.info("adb from PATH: {}", which);
                    cached = which;
                    return which;
                }
            } catch (Exception e) {
                log.debug("which adb failed: {}", e.toString());
            }
            // which 失败但 adb -v 可用（Windows 场景无 which）：退回字面量 "adb"
            log.info("adb from PATH (literal)");
            return Path.of("adb");
        }

        // 3. 内置资源（按 OS 分类：mac=universal 双架构共用；释放到 ~/.uniscrcpy/tools/<platformDir>/）
        String binary = Platform.os() == Platform.Os.WINDOWS ? "adb.exe" : "adb";
        String res = "/adb/" + adbResourceDir() + "/" + binary;
        try (InputStream in = AdbLocator.class.getResourceAsStream(res)) {
            if (in != null) {
                return extractBundled(res, binary);
            }
        } catch (IOException e) {
            log.debug("bundled adb extract failed: {}", e.toString());
        }

        throw new IllegalStateException("""
                未找到 adb。请任选其一：
                1) 安装 Android platform-tools 并确保 `adb` 在 PATH 中；
                2) 设置环境变量 ANDROID_ADB 指向 adb 可执行文件；
                3) 将 adb 放置到 ~/.uniscrcpy/tools/adb""");
    }

    /**
     * adb 内置资源目录（按 OS 分类）：mac = universal 二进制（arm64+x86_64 单文件共用，
     * 区别于按架构拆分的 hdc）；windows-x64 含 adb.exe 与 AdbWinApi/AdbWinUsbApi DLL；
     * linux-64 = ELF x86_64。
     */
    private static String adbResourceDir() {
        return switch (Platform.os()) {
            case WINDOWS -> "windows-x64";
            case MACOS -> "mac";
            case LINUX -> "linux-64";
            default -> throw new IllegalStateException("unsupported OS: " + System.getProperty("os.name"));
        };
    }

    static Path extractBundled(String resource, String binaryName) throws IOException {
        Path targetDir = Path.of(System.getProperty("user.home"), ".uniscrcpy", "tools",
                Platform.platformDir());
        Files.createDirectories(targetDir);
        Path target = targetDir.resolve(binaryName);
        try (InputStream in = AdbLocator.class.getResourceAsStream(resource)) {
            if (in == null) {
                throw new IOException("resource not found: " + resource);
            }
            Files.copy(in, target, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
        }
        target.toFile().setExecutable(true);
        // Windows：adb.exe 必须与 AdbWinApi/AdbWinUsbApi DLL 同目录
        if (Platform.os() == Platform.Os.WINDOWS) {
            for (String dll : new String[]{"AdbWinApi.dll", "AdbWinUsbApi.dll"}) {
                String dllRes = resource.replace("adb.exe", dll);
                Path dllTarget = targetDir.resolve(dll);
                try (InputStream in = AdbLocator.class.getResourceAsStream(dllRes)) {
                    if (in != null) {
                        Files.copy(in, dllTarget, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
                    }
                }
            }
        }
        log.info("adb extracted to {}", target);
        return target;
    }

    private static boolean verify(Path adb) {
        try {
            ProcessRunner.Result r = ProcessRunner.run(
                    List.of(adb.toString(), "version"), 5, TimeUnit.SECONDS);
            return r.ok() && r.stdout().contains("Android Debug Bridge");
        } catch (Exception e) {
            return false;
        }
    }
}
