package com.uniscrcpy.adapter.ios;

import com.uniscrcpy.device.DeviceInfo;
import com.uniscrcpy.util.ProcessRunner;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

/**
 * iphone-control daemon 多实例路由（2026-12-07 多设备支持）。
 *
 * <p>daemon 是单设备架构（Inner.device/tunnel 单数，admission 切设备撤销在流），
 * 但上游多实例机制现成：{@code instance add} 一台设备一个 daemon
 * （注册表 {@code ~/.config/iphone-control/instances/<name>.env}，各自独立
 * socket/data_dir/viewer 端口，默认实例被 PinCurrent 固定在其当前设备）。
 * 本类负责 Java 侧的路由与实例生命周期：</p>
 *
 * <ul>
 * <li><b>路由</b>：注册表里有该 UDID → 实例 socket；没有 → 默认实例
 * （{@link IpcEndpoint#resolve()}）。单设备场景注册表为空 → 行为与改造前逐字一致。</li>
 * <li><b>确保实例</b>：≥2 台 iOS 27+ USB 设备在线时，为不在注册表的设备跑
 * {@code instance add --device <udid> --yes}（daemon 自动装 launchd 服务并等待就绪，
 * 失败自动回滚登记）；默认实例恰好控制着目标设备时报错 → 先 {@code select} 别的
 * 在线设备再重试一次。任何失败都降级回默认端点路由（不致命）。</li>
 * </ul>
 *
 * <p>实例的 viewer 令牌与默认实例相同（daemon 侧约定）；viewer 端口取注册表
 * （add 自动从 FIRST_PORT 起挑空位）。</p>
 */
public final class IpcInstances {

    private static final Logger log = LoggerFactory.getLogger(IpcInstances.class);

    /** 注册表目录（instance.rs config_dir()/instances）。 */
    private static Path registryDir() {
        if (registryDirOverride != null) {
            return registryDirOverride;
        }
        return Path.of(System.getProperty("user.home"), ".config", "iphone-control", "instances");
    }

    /** 测试注入点：非 null 时替代真实注册表目录（生产恒 null，@AfterEach 必须清理）。 */
    static volatile Path registryDirOverride;

    /** CLI 执行 seam（测试注入脚本化实现；生产 = ProcessRunner 跑定位到的 iphone-control）。 */
    @FunctionalInterface
    interface Cli {
        Result run(List<String> cmd);
    }

    record Result(boolean ok, String output) {
    }

    /** 生产 CLI：null = 不可用（无二进制；ensure 直接降级）。 */
    static volatile Cli cliOverride;

    private IpcInstances() {
    }

    /** 一个命名实例的托管键（instance.rs Managed：注册表 <name>.env 头部五键）。 */
    record Instance(String name, String udid, String socket, String dataDir, int port) {
    }

    // ---- 注册表扫描与路由 ----

    /**
     * 扫描注册表：UDID(小写) → Instance。文件缺失/目录不存在 = 空表（单设备常态）。
     * 解析 KEY=VALUE（envfmt::quote 的值可能是引号包裹的，剥掉）。
     */
    static Map<String, Instance> scan() {
        Map<String, Instance> out = new LinkedHashMap<>();
        Path dir = registryDir();
        if (!Files.isDirectory(dir)) {
            return out;
        }
        try (Stream<Path> files = Files.list(dir)) {
            files.filter(p -> p.getFileName().toString().endsWith(".env")).forEach(p -> {
                Instance inst = parseEnv(p);
                if (inst != null) {
                    out.put(inst.udid().toLowerCase(), inst);
                }
            });
        } catch (IOException e) {
            log.warn("instance registry scan failed: {}", e.toString());
        }
        return out;
    }

    private static Instance parseEnv(Path file) {
        String socket = null;
        String dataDir = null;
        String udid = null;
        int port = -1;
        try {
            for (String line : Files.readAllLines(file)) {
                int i = line.indexOf('=');
                if (i <= 0 || line.startsWith("#")) {
                    continue;
                }
                String k = line.substring(0, i).trim();
                String v = unquote(line.substring(i + 1).trim());
                switch (k) {
                    case "ICTL_SOCKET" -> socket = v;
                    case "ICTL_DATA_DIR" -> dataDir = v;
                    case "IPHONE_UDID" -> udid = v;
                    case "IPHONE_CONTROL_VIEWER_PORT" -> port = Integer.parseInt(v);
                    default -> { }
                }
            }
        } catch (IOException | RuntimeException e) {
            log.warn("instance registry parse failed {}: {}", file, e.toString());
            return null;
        }
        if (udid == null || udid.isBlank() || socket == null || socket.isBlank()) {
            return null; // 托管键不全（半截文件/pending 残留）——跳过
        }
        String fileName = file.getFileName().toString();
        String name = fileName.substring(0, fileName.length() - ".env".length());
        return new Instance(name, udid, socket, dataDir == null ? "" : dataDir, port);
    }

    /** envfmt::quote 剥引号（成对双引号才剥；裸值原样）。 */
    private static String unquote(String v) {
        if (v.length() >= 2 && v.startsWith("\"") && v.endsWith("\"")) {
            return v.substring(1, v.length() - 1);
        }
        return v;
    }

    /** 路由：注册表有该 UDID → 实例 socket；没有 → 默认端点（改造前行为）。 */
    static String endpointFor(String udid) {
        Instance inst = forUdid(udid);
        return inst != null ? inst.socket() : IpcEndpoint.resolve();
    }

    /** 按 UDID 查实例（大小写不敏感）；未登记返回 null。 */
    static Instance forUdid(String udid) {
        if (udid == null || udid.isBlank()) {
            return null;
        }
        return scan().get(udid.toLowerCase());
    }

    // ---- 实例确保（枚举轮询驱动） ----

    /** 「默认实例正在服务该设备」记忆（PinCurrent 语义下无需实例；注册表命中时清除）。 */
    private static final java.util.Set<String> skippedPinned =
            java.util.concurrent.ConcurrentHashMap.newKeySet();
    /** 登记失败退避（udid → 上次尝试 ms）：防轮询反复跑 CLI（一次 add 可达数十秒）。 */
    private static final Map<String, Long> lastFailure = new java.util.concurrent.ConcurrentHashMap<>();
    /** 失败重试退避窗口。 */
    static final long RETRY_BACKOFF_MS = 5 * 60_000;

    /** 测试清理静态记忆（生产进程级幂等，无需清理）。 */
    static void resetStateForTest() {
        skippedPinned.clear();
        lastFailure.clear();
    }

    /** 确保任务单飞（add 含服务启动等待可至 120s——不占设备轮询线程，不并发跑）。 */
    private static final java.util.concurrent.atomic.AtomicBoolean ensureRunning =
            new java.util.concurrent.atomic.AtomicBoolean();

    /**
     * ≥2 台 iOS 27+ USB 设备在线时，为不在注册表的设备创建实例并启动其 daemon
     * （单设备不触发——保持改造前行为，默认实例 auto-select 照旧）。
     * 每次设备轮询调用；实际登记在单飞后台线程（add 慢），本方法即时返回不卡轮询。
     */
    static void ensureForDevices(List<DeviceInfo> usbDevices) {
        List<DeviceInfo> targets = ios27Plus(usbDevices);
        if (targets.size() < 2) {
            return; // 单设备：默认实例足够，不动
        }
        if (!ensureRunning.compareAndSet(false, true)) {
            return; // 上轮登记仍在进行
        }
        List<DeviceInfo> snapshot = List.copyOf(targets);
        Thread t = new Thread(() -> {
            try {
                runEnsure(snapshot);
            } finally {
                ensureRunning.set(false);
            }
        }, "ios-instance-ensure");
        t.setDaemon(true);
        t.start();
    }

    /** 同步执行入口（测试用；生产走 ensureForDevices 的后台单飞）。 */
    static void ensureForDevicesSync(List<DeviceInfo> usbDevices) {
        runEnsure(ios27Plus(usbDevices));
    }

    private static List<DeviceInfo> ios27Plus(List<DeviceInfo> devices) {
        List<DeviceInfo> out = new ArrayList<>();
        for (DeviceInfo d : devices) {
            if (d.platform() == com.uniscrcpy.adapter.Platform.IOS && majorOf(d.osVersion()) >= 27) {
                out.add(d);
            }
        }
        return out;
    }

    /** 幂等（已登记/已知由默认实例服务/退避窗口内跳过），失败降级不抛异常。 */
    private static void runEnsure(List<DeviceInfo> targets) {
        if (targets.size() < 2) {
            return;
        }
        Cli cli = cliOverride != null ? cliOverride : defaultCli();
        if (cli == null) {
            log.warn("多设备在线（{} 台）但 iphone-control 二进制不可用：走默认实例路由", targets.size());
            return;
        }
        Map<String, Instance> reg = scan();
        long now = System.currentTimeMillis();
        for (DeviceInfo d : targets) {
            String key = d.serial().toLowerCase();
            if (reg.containsKey(key)) {
                skippedPinned.remove(key);
                continue;
            }
            if (skippedPinned.contains(key)) {
                continue; // 默认实例正在服务它（无需实例）
            }
            Long last = lastFailure.get(key);
            if (last != null && now - last < RETRY_BACKOFF_MS) {
                continue;
            }
            ensureInstance(cli, d.serial());
        }
    }

    /** 定位到的 iphone-control 二进制（由枚举器注入；null = 不可用）。 */
    static volatile String ipcBin;

    private static Cli defaultCli() {
        String bin = ipcBin;
        if (bin == null) {
            return null;
        }
        return cmd -> {
            ProcessRunner.Result r = ProcessRunner.run(cmd, 120, java.util.concurrent.TimeUnit.SECONDS);
            return new Result(r.ok(), r.output() == null ? "" : r.output());
        };
    }

    /**
     * 为一台设备登记并启动实例：{@code iphone-control --socket <默认> instance add
     * <name> --device <udid> --yes}。默认实例正控制着该设备时它已由默认实例服务
     * （add 的 PinCurrent 语义）——直接记为跳过，绝不 select 抢设备。
     * 其他失败退避 {@link #RETRY_BACKOFF_MS} 后重试（降级默认端点路由期间可用）。
     */
    private static void ensureInstance(Cli cli, String udid) {
        String name = nameFor(udid);
        String defEndpoint = IpcEndpoint.resolve();
        List<String> add = List.of(cliBin(), "--socket", defEndpoint,
                "instance", "add", name, "--device", udid, "--yes");
        log.info("为设备 {} 登记实例 {}（多设备模式）", udid, name);
        Result r = cli.run(add);
        String key = udid.toLowerCase();
        if (r.ok()) {
            skippedPinned.remove(key);
            lastFailure.remove(key);
            log.info("实例 {} 已登记并启动：{}", name, r.output().trim());
            return;
        }
        // pinned 判定：上游报错「默认实例正在控制 <udid>」/ "The default instance controls <udid>"
        boolean pinned = r.output().contains(udid)
                && (r.output().contains("正在控制") || r.output().contains("controls"));
        if (pinned) {
            skippedPinned.add(key);
            log.info("默认实例正在服务设备 {}：不配实例，由默认端点路由承接", udid);
            return;
        }
        lastFailure.put(key, System.currentTimeMillis());
        log.warn("实例 {} 登记失败（设备走默认端点降级，{} 分钟后重试）：{}", name,
                RETRY_BACKOFF_MS / 60_000,
                r.output().length() > 300 ? r.output().substring(0, 300) : r.output());
    }

    private static String cliBin() {
        return ipcBin != null ? ipcBin : "iphone-control";
    }

    /** 实例名：dev-<UDID 小写、非 [a-z0-9] 段转 -、≤32 字符、字母/数字开头（valid_name 规则）。 */
    static String nameFor(String udid) {
        String n = udid.toLowerCase().replaceAll("[^a-z0-9]+", "-");
        while (!n.isEmpty() && !Character.isLetterOrDigit(n.charAt(n.length() - 1))) {
            n = n.substring(0, n.length() - 1);
        }
        while (!n.isEmpty() && !Character.isLetterOrDigit(n.charAt(0))) {
            n = n.substring(1);
        }
        if (n.length() > 28) {
            n = n.substring(0, 28);
        }
        return "dev-" + n;
    }

    /**
     * iOS 主版本解析：枚举器 version 字段实锤格式带 "iOS " 前缀（MODEL_PATTERN
     * group(2)="iOS 27.2.1"）或裸版本 "27.2.1"——优先取 "iOS <数字>"，否则串首数字；
     * 解析失败 0（2026-12-08 修复：旧实现 parseInt 直接炸 "iOS 27" → 恒 0，
     * 多设备触发与 DDI 播种双双静默失效）。
     */
    static int majorOf(String osVersion) {
        if (osVersion == null || osVersion.isBlank()) {
            return 0;
        }
        String s = osVersion.trim();
        java.util.regex.Matcher m = java.util.regex.Pattern.compile("iOS\\s*(\\d+)").matcher(s);
        if (m.find()) {
            return Integer.parseInt(m.group(1));
        }
        m = java.util.regex.Pattern.compile("^(\\d+)").matcher(s);
        return m.find() ? Integer.parseInt(m.group(1)) : 0;
    }
}
