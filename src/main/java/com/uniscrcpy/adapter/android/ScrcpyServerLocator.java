package com.uniscrcpy.adapter.android;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Optional;

/**
 * scrcpy-server 定位（对标 HosScrcpyLocator 模式）：
 * SCRCPY_SERVER_PATH 环境变量 → ~/.uniscrcpy/lib/scrcpy-server.jar → 应用内置
 * resources/scrcpy-server.jar（Apache-2.0，打包时随包分发）。
 *
 * <p>M2 锁定官方 scrcpy-server <b>v3.3.4</b>（协议字段见
 * docs/UNIFIED_ARCHITECTURE.md §4.1；版本号随启动参数一起下发，参数白名单
 * 与该版本 Options.java 一一对应，升级 server 必须同步 AdbClient/ScrcpyConnection）。</p>
 *
 * @Author: taxiao
 * Github: https://github.com/taxiao213
 */
public final class ScrcpyServerLocator {

    private static final Logger log = LoggerFactory.getLogger(ScrcpyServerLocator.class);
    /** 锁定的 server 版本（与启动参数第一条一致）。 */
    public static final String SERVER_VERSION = "3.3.4";
    private static final String BUNDLED_RESOURCE = "/scrcpy-server.jar";

    private ScrcpyServerLocator() {
    }

    public static Optional<Path> locate() {
        // 1. 环境变量
        String env = System.getenv("SCRCPY_SERVER_PATH");
        if (env != null && !env.isBlank() && Files.isRegularFile(Path.of(env))) {
            log.info("scrcpy-server from SCRCPY_SERVER_PATH: {}", env);
            return Optional.of(Path.of(env));
        }

        // 2. 用户目录
        Path userLib = Path.of(System.getProperty("user.home"), ".uniscrcpy", "lib",
                "scrcpy-server.jar");
        if (Files.isRegularFile(userLib)) {
            log.info("scrcpy-server from {}", userLib);
            return Optional.of(userLib);
        }

        // 3. 应用内置
        try (InputStream in = ScrcpyServerLocator.class.getResourceAsStream(BUNDLED_RESOURCE)) {
            if (in != null) {
                Path target = Path.of(System.getProperty("user.home"), ".uniscrcpy", "lib",
                        "scrcpy-server-" + SERVER_VERSION + ".jar");
                Files.createDirectories(target.getParent());
                Files.copy(in, target, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
                log.info("scrcpy-server extracted to {}", target);
                return Optional.of(target);
            }
        } catch (IOException e) {
            log.debug("bundled scrcpy-server extract failed: {}", e.toString());
        }

        return Optional.empty();
    }

    public static String guidance() {
        return """
                未找到 scrcpy-server.jar（Android 投屏服务端，Apache-2.0）。请任选其一：
                1) 从 https://github.com/Genymobile/scrcpy/releases 下载 scrcpy-server-v%s，
                   放置到 ~/.uniscrcpy/lib/scrcpy-server.jar；
                2) 设置环境变量 SCRCPY_SERVER_PATH 指向该 jar。
                版本必须为 %s（参数白名单按此版本锁定）""".formatted(SERVER_VERSION, SERVER_VERSION);
    }
}
