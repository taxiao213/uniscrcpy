package com.hnscrcpy.adapter.android;

import com.hnscrcpy.util.Platform;
import com.hnscrcpy.util.ProcessRunner;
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

        // 3. 内置资源（按平台释放到 ~/.hnscrcpy/tools/）
        String res = "/tools/" + Platform.platformDir() + "/adb";
        try (InputStream in = AdbLocator.class.getResourceAsStream(res)) {
            if (in != null) {
                return extractBundled(res);
            }
        } catch (IOException e) {
            log.debug("bundled adb extract failed: {}", e.toString());
        }

        throw new IllegalStateException("""
                未找到 adb。请任选其一：
                1) 安装 Android platform-tools 并确保 `adb` 在 PATH 中；
                2) 设置环境变量 ANDROID_ADB 指向 adb 可执行文件；
                3) 将 adb 放置到 ~/.hnscrcpy/tools/adb""");
    }

    static Path extractBundled(String resource) throws IOException {
        Path target = Path.of(System.getProperty("user.home"), ".hnscrcpy", "tools",
                Platform.platformDir(), "adb");
        Files.createDirectories(target.getParent());
        try (InputStream in = AdbLocator.class.getResourceAsStream(resource)) {
            if (in == null) {
                throw new IOException("resource not found: " + resource);
            }
            Files.copy(in, target, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
        }
        target.toFile().setExecutable(true);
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
