package com.uniscrcpy.adapter.ios;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.function.UnaryOperator;

/**
 * Route C（RemoteXPC/CoreDevice 远控）铺底：go-ios 外部二进制封装。
 * go-ios（MIT）以进程外二进制随包分发（与内置 adb/hdc 同模式），隧道规避
 * Java 侧 QUIC 冲突。本类当前提供设备探测（`ios list`），隧道/配对接口
 * 待 M4b 真机验证后接入（需要 iPhone 17+ + Developer Mode + 管理员建隧道）。
 *
 * @Author: taxiao
 * Github: https://github.com/taxiao213
 */
public final class GoIosClient {

    /** go-ios 设备条目（list 输出子集）。 */
    public record IosDevice(String udid, String name, String osVersion) {
    }

    private final Path binary;
    private final UnaryOperator<String> runner; // 测试注入：命令 → stdout

    public GoIosClient(Path binary, UnaryOperator<String> runner) {
        this.binary = binary;
        this.runner = runner;
    }

    /** 默认实例：走 {@link GoIosLocator}（env → PATH → bundled）。 */
    public static GoIosClient locate() {
        Path binary = GoIosLocator.locate();
        return new GoIosClient(binary, null);
    }

    public boolean available() {
        return Files.isExecutable(binary);
    }

    /** 列出 USB 连接的 iPhone。go-ios 不可用/无设备时返回空列表（不抛错）。 */
    public List<IosDevice> listDevices() {
        try {
            String stdout = runner != null ? runner.apply("list")
                    : run(binary.toString(), "list", "--json");
            return parseList(stdout);
        } catch (Exception e) {
            return List.of();
        }
    }

    /** 解析 `ios list` 输出（JSON 或文本形态，宽裕解析）。 */
    static List<IosDevice> parseList(String stdout) {
        List<IosDevice> out = new ArrayList<>();
        if (stdout == null || stdout.isBlank()) {
            return out;
        }
        // go-ios list 输出 JSON 数组形态：{"deviceList":[{...}]}；宽松提取 udid/ProductType
        java.util.regex.Matcher block = java.util.regex.Pattern.compile(
                "\\{[^{}]*?\"udid\"\\s*:\\s*\"([^\"]+)\"[^{}]*?\\}").matcher(stdout);
        while (block.find()) {
            String obj = block.group();
            String udid = block.group(1);
            String name = extractString(obj, "DeviceName");
            String os = extractString(obj, "ProductVersion");
            out.add(new IosDevice(udid, name == null ? "" : name, os == null ? "" : os));
        }
        return out;
    }

    private static String extractString(String json, String key) {
        java.util.regex.Matcher m = java.util.regex.Pattern.compile(
                "\"" + key + "\"\\s*:\\s*\"([^\"]*)\"").matcher(json);
        return m.find() ? m.group(1) : null;
    }

    private static String run(String... cmd) throws IOException, InterruptedException {
        ProcessBuilder pb = new ProcessBuilder(cmd);
        pb.redirectErrorStream(true);
        Process p = pb.start();
        String out = new String(p.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        p.waitFor(10, java.util.concurrent.TimeUnit.SECONDS);
        return out;
    }
}
