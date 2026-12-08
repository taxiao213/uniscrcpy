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
 * adb 定位（2026-12-07 定稿：**一律用项目自带的**）：
 * 已提取副本（~/.uniscrcpy/tools/&lt;platform&gt;/，验证可执行）→ 内置资源提取
 * （REPLACE_EXISTING 刷新坏副本）→ ANDROID_ADB 环境变量 → 系统 PATH 兜底。
 * 自带副本经过应用配套测试，PATH/env 上的第三方 adb 不再优先（曾命中无关版本）。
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
        // 定位顺序（2026-12-07 用户定稿：**adb 一律用项目自带的**）——自带副本经过应用
        // 配套测试，PATH/env 上的第三方 adb 可能是无关版本（曾命中 Downloads 里的 3.3.4）；
        // 显式 ANDROID_ADB 与系统 PATH 仅作无内置资源时的兜底
        String binary = Platform.os() == Platform.Os.WINDOWS ? "adb.exe" : "adb";
        String platformDir = Platform.platformDir();
        Path toolsCopy = Path.of(System.getProperty("user.home"), ".uniscrcpy",
                "tools", platformDir, binary);

        // 1. 项目自带的已提取副本（~/.uniscrcpy/tools/<platform>/）：首次提取后常驻；
        // adb server 运行会锁文件（覆盖提取 AccessDenied，michael 机实测），此时优先复用
        if (Files.isRegularFile(toolsCopy) && verify(toolsCopy)) {
            log.info("adb from tools dir: {}", toolsCopy);
            return toolsCopy;
        }

        // 2. 内置资源提取（REPLACE_EXISTING：坏副本被刷新；文件被锁时本步失败，
        //    下次启动 adb server 已随应用关闭退出，提取自动恢复）
        String res = "/adb/" + adbResourceDir() + "/" + binary;
        try (InputStream in = AdbLocator.class.getResourceAsStream(res)) {
            if (in != null) {
                return extractBundled(res, binary);
            }
            log.warn("bundled adb resource missing in jar: {}（安装包可能不含本平台工具，"
                    + "请核对打包 profile）", res);
        } catch (IOException e) {
            // warn 级：公司机的 Defender/文件锁/权限问题原因必须可见（debug 排障不可回溯）
            log.warn("bundled adb extract failed: {}", e.toString());
        }

        // 3. 显式环境变量兜底
        String env = System.getenv("ANDROID_ADB");
        if (env != null && !env.isBlank() && Files.isExecutable(Path.of(env))) {
            log.info("adb from ANDROID_ADB: {}", env);
            return Path.of(env);
        }

        // 4. 系统 PATH 兜底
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

        throw new IllegalStateException("""
                未找到 adb。请任选其一：
                1) 检查 ~/.uniscrcpy/logs/ 里 extract failed 的具体原因
                   （公司安全软件拦截/文件占用时需放行或关闭占用进程）；
                2) 设置环境变量 ANDROID_ADB 指向 adb.exe 完整路径；
                3) 将 adb.exe 与 AdbWinApi.dll、AdbWinUsbApi.dll 放置到
                   ~/.uniscrcpy/tools/windows-x64/（Windows）或 tools/linux-64、tools/mac""");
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
