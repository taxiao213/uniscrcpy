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
    /** iPhone UDID：Apple DeviceIdentifier 格式（8-16，只有 1 个连字符；也兼容标准 UUID 4 连字符格式）。 */
    private static final Pattern UDID_PATTERN = Pattern.compile("[0-9A-F]{8}-[0-9A-F]{16,24}");
    /** 手机行里型号 + iOS 版本：iPhone12,1 iOS 27.2.1 */
    private static final Pattern MODEL_PATTERN = Pattern.compile("(iPhone[^\\s]+)\\s+(iOS\\s+[0-9.]+)");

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
            List<DeviceInfo> devices = new ArrayList<>();
            for (String line : listText.split("\\R")) {
                Matcher um = UDID_PATTERN.matcher(line);
                if (!um.find()) {
                    continue;
                }
                String udid = um.group();
                String model = "iPhone";
                String version = "";
                Matcher mm = MODEL_PATTERN.matcher(line);
                if (mm.find()) {
                    model = mm.group(1);
                    version = mm.group(2);
                }
                devices.add(new DeviceInfo(udid, model + " (USB)", version,
                        Platform.IOS, detectRoute(statusText, udid), 0));
            }
            return devices;
        } catch (Exception e) {
            log.warn("daemon IPC 发现不可用，降级 CLI: {}", e.getMessage());
            return null;
        }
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
            devices.add(new DeviceInfo(udid, model + " (USB)", version,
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
