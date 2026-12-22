package com.uniscrcpy.adapter.ios;

import com.uniscrcpy.adapter.DeviceEnumerator;
import com.uniscrcpy.adapter.Platform;
import com.uniscrcpy.device.DeviceInfo;
import com.uniscrcpy.util.ProcessRunner;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * iOS 设备发现 —— 双通道合并（同 Android/Harmony 2s 轮询节奏）：
 *
 * <ol>
 *   <li><b>主通道（USB CoreDevice）</b>：每 2 秒跑 {@code iphone-control status}，
 *       解析 UDID / 型号 / iOS 版本 / 控制方式（原生/WDA）。
 *       走 IpcLocator 定位二进制，daemon 已启动（launchd 常驻）。</li>
 *   <li><b>备用通道（WiFi AirPlay）</b>：被动接收 iPhone 控制中心发起的屏幕镜像连接，
 *       同此前 Route B 只读接收端。</li>
 * </ol>
 *
 * 两个通道合并成一个列表回调给 App，按 USB 优先（有 USB 连接时 AirPlay 重复设备去重）。
 *
 * @author taxiao
 */
public final class IosDeviceEnumerator implements DeviceEnumerator {

    private static final Logger log = LoggerFactory.getLogger(IosDeviceEnumerator.class);
    private static final long POLL_INTERVAL_SEC = 2;

    /** ANSI escape code strip（iphone-control 输出带彩色高亮，插在每个汉字中间）。 */
    private static final Pattern ANSI_STRIP = Pattern.compile("\u001B\\[[0-9;?]*[a-zA-Z]");
    /** 表格式手机行（行首，ANSI strip 后）：手机      UDID 型号 iOS 版本 */
    private static final Pattern TABLE_PHONE_ROW = Pattern.compile("^\\s*手机\\s+[0-9A-F]{8}");
    /**
     * iPhone UDID 两种形态：ECID 格式（8 连字符 16-24，如 00008030-0009711E3EF8802E）
     * 与无连字符长 hex 标识（iPhone10,1 iOS 16.7.16 实测 2026-12-22：40-hex
     * ced5660bffd5fd58b4d3c3dbbd4b9a7437a99af9，daemon「另外接着」提示行携带；
     * 24-40 范围覆盖 24-hex ECID 连写与 32/40-hex CoreDevice 标识）。
     * 大小写均收（(?i) 全程生效；连字符分支在前优先命中 ECID 形态）。
     */
    private static final Pattern UDID_PATTERN = Pattern.compile(
            "(?i)[0-9A-F]{8}-[0-9A-F]{16,24}|[0-9A-F]{24,40}");
    /** 手机行里型号 + iOS 版本：iPhone12,1 iOS 27.2.1 */
    /**
     * 型号+版本提取。**必须严格标识符形态 iPhone\\d+,\\d+**——daemon 真实设备行带用户
     * 设备名与括号（实机 raw 2026-12-08：`→ 正在控制 secneo的iPhone(iPhone12,1 iOS 27.2.1,
     * UDID) …`），旧 `iPhone[^\\s]+` 会从外层「iPhone(」起贪婪吃进括号 → group(1) 混入
     * 「iPhone(iPhone12,1」→ 营销名查表 miss、卡片显示带括号原文。严格形态同时杜绝
     * 「自动选(正在控制…」类提示行误匹配（phantom 行防护双保险）。
     */
    private static final Pattern MODEL_PATTERN = Pattern.compile("(iPhone\\d+,[0-9]+)\\s+(iOS\\s+[0-9.]+)");

    private final IosAirPlayManager manager;
    private final DeviceEnumerator.Listener listener;
    private ScheduledExecutorService scheduler;
    /** 上次发出去的设备列表（变化才回调）。 */
    private List<String> lastSerials = List.of();
    /** iphone-control 二进制路径（IpcLocator 定位）。 */
    private String ipcBin;

    public IosDeviceEnumerator(IosAirPlayManager manager, DeviceEnumerator.Listener listener) {
        this.manager = manager;
        this.listener = listener;
    }

    @Override
    public synchronized void start() {
        // 解析 iphone-control 路径（IpcLocator 走 env → PATH → bundled 三级）
        try {
            this.ipcBin = IpcLocator.locate().toString();
            log.info("iphone-control binary at: {}", ipcBin);
        } catch (Exception e) {
            log.warn("iphone-control 未找到，USB CoreDevice 发现不可用: {}", e.getMessage());
            this.ipcBin = null;
        }

        // AirPlay 被动监听始终启动
        try {
            manager.start();
            manager.setOnDevicesChanged(this::emit);
        } catch (Exception e) {
            log.warn("iOS AirPlay 服务启动失败（UI 将如实显示不可用）: {}", e.getMessage());
        }

        // USB CoreDevice 2s 轮询（iphone-control 有才启）
        if (ipcBin != null) {
            scheduler = Executors.newSingleThreadScheduledExecutor(r -> {
                Thread t = new Thread(r, "ios-device-monitor");
                t.setDaemon(true);
                return t;
            });
            scheduler.scheduleWithFixedDelay(this::pollSafely, 0, POLL_INTERVAL_SEC, TimeUnit.SECONDS);
        }
        emit();
    }

    @Override
    public synchronized void stop() {
        if (scheduler != null) {
            scheduler.shutdownNow();
            scheduler = null;
        }
        manager.stop();
    }

    @Override
    public synchronized void refreshNow() {
        pollSafely();
    }

    @Override
    public String connectWireless(String addr) {
        return "iOS USB CoreDevice 自动发现；备用 WiFi AirPlay 需 iPhone 控制中心「屏幕镜像」发起";
    }

    @Override
    public String disconnectWireless(String addr) {
        return "iOS USB 设备由物理插拔决定；AirPlay 发送端由手机侧断开";
    }

    // ---- USB CoreDevice 轮询 ----

    private void pollSafely() {
        try {
            // USB 发现主通道：daemon IPC（list_devices+status，UDS/TCP 同协议，跨平台）；
            // daemon 不可用时降级回 CLI status（旧路径，仅 mac/Linux 有二进制时）
            List<DeviceInfo> usbDevices = pollUsbViaDaemon();
            if (usbDevices == null) {
                usbDevices = ipcBin != null ? pollUsb() : List.of();
            }
            // 多设备（2026-12-07）：≥2 台 iOS 27+ USB 设备在线时，为未登记设备创建
            // 命名实例（一台设备一个 daemon，各自独立 socket；失败降级默认端点路由）
            IpcInstances.ipcBin = ipcBin;
            IpcInstances.ensureForDevices(usbDevices);
            // 内置 DDI 预置（2026-12-07）：发现 iOS 17+ 设备即按主版本播种对应镜像套装
            // 到 daemon 默认缓存（完整则跳过）——「准备手机」挂载不再依赖用户联网下载
            IpcDdiSeed.seedForDevices(usbDevices);
            List<DeviceInfo> airPlayDevices = manager.connectedSenders().stream()
                    .map(remote -> new DeviceInfo(remote, "iPhone (AirPlay)", "",
                            Platform.IOS, "device", 0))
                    .toList();

            // 合并：USB 优先 + UDID 去重（同一个 UDID 同时出现在 USB 和 AirPlay 时，保留 USB 版本）
            Map<String, DeviceInfo> merged = new LinkedHashMap<>();
            for (DeviceInfo d : usbDevices) {
                merged.put(d.serial(), d);
            }
            for (DeviceInfo d : airPlayDevices) {
                // AirPlay serial 是地址（/192.168.1.5:54321），不会和 USB UDID 冲突——全收
                merged.put(d.serial(), d);
            }

            List<DeviceInfo> result = new ArrayList<>(merged.values());
            List<String> serials = result.stream().map(DeviceInfo::serial).sorted().toList();
            if (!serials.equals(lastSerials)) {
                lastSerials = serials;
                listener.onDevicesChanged(result);
            }
        } catch (Exception e) {
            log.warn("iOS device poll error (will retry): {}", e.getMessage());
        }
    }

    /**
     * 主通道：直连 daemon IPC（{@code {"op":"list_devices"}} 拿设备行，
     * {@code {"op":"status"}} 拿控制方式）。传输经 IpcHttpControl.ctlSockSend
     * （macOS/Linux=ctl.sock，Windows=回环 TCP，协议一致）。
     *
     * @return 设备列表（可为空=daemon 在线但没设备）；{@code null}=daemon 不可达，调用方降级 CLI
     */
    private List<DeviceInfo> pollUsbViaDaemon() {
        try {
            String listResp = IpcHttpControl.ctlSockSend("{\"op\":\"list_devices\"}");
            String listText = extractJsonText(listResp);
            if (listText == null) {
                // daemon 回了 error JSON（或空响应）：降级 CLI。error 正文对定位
                // 关键（如"已有任务在运行"），INFO 留痕——正常态不会走到这里
                log.info("daemon list_devices 无 text 响应: {}", listResp == null ? "null"
                        : listResp.substring(0, Math.min(listResp.length(), 200)));
                return null; // 非法/错误响应：daemon 未起或 op 失败
            }
            String statusText = "";
            try {
                String s = extractJsonText(IpcHttpControl.ctlSockSend("{\"op\":\"status\"}"));
                if (s != null) {
                    statusText = s;
                }
            } catch (Exception ignored) {
                // status 拿不到只影响 route 判定，设备列表照常
            }
            return parseDeviceLines(listText, statusText);
        } catch (Exception e) {
            log.warn("daemon IPC 发现不可用，降级 CLI: {}", e.getMessage());
            return null;
        }
    }

    /**
     * daemon list_devices 文本 → 设备列表。**设备行判据 = UDID 与「iPhoneX iOS y」
     * 型号段同时命中**（fork devices.rs 实锤：只有在线设备行含型号+版本，
     * `→ 正在控制 <udid> iPhone12,1 iOS 27.2.1`）。仅 UDID 命中的行是提示文案——
     * 空态「USB 上没有接着设备(选定的是 X)」与表头「接着 N 台,选定了 X:」——
     * daemon 持久化 selected_udid 后无设备时也会带 UDID（幽灵设备根因，
     * 真机实测 2026-12-08：手机未插、控制台出现 00008030）。
     */
    List<DeviceInfo> parseDeviceLines(String listText, String statusText) {
        List<DeviceInfo> devices = new ArrayList<>();
        for (String line : listText.split("\\R")) {
            Matcher mm = MODEL_PATTERN.matcher(line);
            if (!mm.find()) {
                continue;
            }
            Matcher um = UDID_PATTERN.matcher(line);
            if (!um.find()) {
                continue;
            }
            String udid = um.group();
            // 营销名显示（iPhone18,5→iPhone 17e，表见 IosModelNames；未知标识符原样）
            devices.add(new DeviceInfo(udid, IosModelNames.displayName(mm.group(1)) + " (USB)",
                    mm.group(2), Platform.IOS, detectRoute(statusText, udid), 0));
        }
        return devices;
    }

    /**
     * 从 daemon 行 JSON 响应里提取 {@code "text"} 字段（处理换行、引号、unicode 等转义；
     * 顶层 kind 非 text 或无该字段返回 null）。项目无 JSON 库，逐字符扫描。
     */
    static String extractJsonText(String json) {
        if (json == null) {
            return null;
        }
        int i = json.indexOf("\"text\":\"");
        if (i < 0) {
            return null;
        }
        StringBuilder sb = new StringBuilder();
        for (int p = i + 8; p < json.length(); p++) {
            char c = json.charAt(p);
            if (c == '"') {
                break;
            }
            if (c == '\\' && p + 1 < json.length()) {
                char n = json.charAt(++p);
                switch (n) {
                    case 'n' -> sb.append('\n');
                    case 'r' -> sb.append('\r');
                    case 't' -> sb.append('\t');
                    case '"' -> sb.append('"');
                    case '\\' -> sb.append('\\');
                    case '/' -> sb.append('/');
                    case 'u' -> {
                        if (p + 4 < json.length()) {
                            try {
                                sb.append((char) Integer.parseInt(json.substring(p + 1, p + 5), 16));
                                p += 4;
                            } catch (NumberFormatException ignored) {
                                // 坏转义：跳过
                            }
                        }
                    }
                    default -> sb.append(n);
                }
            } else {
                sb.append(c);
            }
        }
        return sb.toString();
    }

    /** 跑 iphone-control status 解析 USB CoreDevice 设备列表（CLI 降级通道）。 */
    private List<DeviceInfo> pollUsb() {
        ProcessRunner.Result r = ProcessRunner.run(
                java.util.List.of(ipcBin, "status"), 4, TimeUnit.SECONDS);
        if (r.exitCode() != 0 || r.output() == null || r.output().isBlank()) {
            return List.of();
        }

        // iphone-control status 带 ANSI 彩色 codes（插在每个汉字中间，
        // 如 "\x1b[XXm 手 \x1b[XXm 机"），必须先 strip 再解析。
        String clean = ANSI_STRIP.matcher(r.output()).replaceAll("");
        if (log.isDebugEnabled()) {
            log.debug("iphone-control status raw({}B) -> clean({}B)", r.output().length(), clean.length());
        }

        // iphone-control status 输出示例（单行，strip 后）：
        //   状态      就绪
        //   手机      00008030-0009711E3EF8802E iPhone12,1 iOS 27.2.1
        //   控制方式  原生（iOS 27 起不用 WDA...）
        // 多行里"手机离线"/"手机在线"等日志行也含"手机"字样 → 必须 TABLE_PHONE_ROW 精确过滤
        List<DeviceInfo> devices = new ArrayList<>();
        for (String line : clean.split("\\R")) {
            if (!TABLE_PHONE_ROW.matcher(line).find()) continue;
            Matcher um = UDID_PATTERN.matcher(line);
            if (!um.find()) continue;
            String udid = um.group();
            Matcher mm = MODEL_PATTERN.matcher(line);
            String model = "iPhone";
            String version = "";
            if (mm.find()) {
                model = mm.group(1);
                version = mm.group(2);
            }
            String route = detectRoute(clean, udid);
            devices.add(new DeviceInfo(udid, IosModelNames.displayName(model) + " (USB)", version,
                    Platform.IOS, route, 0));
            log.info("iOS USB 发现：{} route={} version={}", model, route, version);
        }
        return devices;
    }

    /**
     * 从 status 输出里找"控制方式"行（原生 / WDA）。
     * iphone-control 多设备时每台有独立的状态块，这里简化：输出里含"原生"即原生。
     */
    private String detectRoute(String output, String udid) {
        // 原生 iOS 27+ → "原生" 字样；WDA 兼容模式 → 通常不提或提 WDA
        if (output.contains("原生") && !output.contains(udid + "  离线")) {
            return "coredevice";
        }
        if (output.contains("WDA") || output.contains("wda")) {
            return "wda";
        }
        // 离线或未知：标 device，caps() 三分探测时会再判断
        return "device";
    }

    void emit() {
        // 轮询线程已经在 merge 两个通道；emit 留作 AirPlay 变化时的兜底（只走 pollSafely 统一合并）
        pollSafely();
    }
}
