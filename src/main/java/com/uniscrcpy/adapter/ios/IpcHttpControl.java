package com.uniscrcpy.adapter.ios;

import com.uniscrcpy.adapter.ControlChannel;
import com.uniscrcpy.adapter.TextChannel;
import com.uniscrcpy.util.ProcessRunner;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.ByteBuffer;
import java.nio.channels.SocketChannel;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Base64;
import java.util.concurrent.TimeUnit;

/**
 * iphone-control 原生远控（iOS 27+）——控制通道优先级：
 *   ① daemon ctl.sock Unix socket  ← 永远优先！无 409 "画面已变化" 拒绝
 *   ② viewer HTTP :8200 (Bearer token) ← 有 409 缺陷，只当 fallback
 *
 * 三阶段触摸 (touchDown/Move/Up) → daemon touch op 直传（拖拽跟手）
 * 控制请求 → buildDaemonOp() 拼 ctl.sock JSON → UnixSocketClient 发 JSON line
 */
public final class IpcHttpControl implements ControlChannel, TextChannel {

    private static final Logger log = LoggerFactory.getLogger(IpcHttpControl.class);

    /** viewer 监听地址（默认 localhost；viewer 只开在 127.0.0.1 不对外）。 */
    private static final String DEFAULT_BASE_URL = "http://127.0.0.1:8200";

    /** HTTP 超时（远控命令必须快，超过 3s 视为 daemon 忙）。 */
    private static final Duration REQ_TIMEOUT = Duration.ofSeconds(3);

    /** iOS Home Indicator 区域（iPhone 底部 ~50px）。返回手势：左边缘右滑这段距离。 */
    private static final int BACK_SWIPE_DX = 40;   // 从左边缘 x=5 滑到 x=45
    /** App Switcher 手势：底部上滑这段距离（iOS 底部 80%→70%）。 */
    private static final int RECENT_SWIPE_DY = 100; // 从 y=850 滑到 y=750

    private final String baseUrl;
    private final String token;
    private final HttpClient http;

    /** iOS 逻辑分辨率 pt（daemon status 返回的 width × height；折叠屏展开/收起后
     *  refreshScreenSize 更新——折叠切换显示分辨率，缓存值失效）。 */
    private volatile int screenWidth;
    private volatile int screenHeight;

    /**
     * viewer HTTP :8200 是否就绪。
     * 注意：viewer 有 409 "画面已变化" 拒绝 bug，ctl.sock 永远优先，
     * viewer HTTP 只当 sock 不可用时的 fallback。
     */
    private final boolean viewerReady;

    /**
     * daemon ctl.sock Unix socket 是否可连。
     * 永远优先走 sock（无 409 bug，性能也更好）。
     */
    private final boolean sockReady;

    /** 触摸合成器：记录 touchDown 起点，touchUp 时合成 tap/swipe/longpress。 */
    /** 触摸是否按下（touchMove 在未按下时到达则忽略）。 */
    private volatile boolean touching;

    /** daemon 控制接口端点：默认实例（枚举等全局操作用；解析见 IpcEndpoint）。 */
    private static final String DEFAULT_ENDPOINT = IpcEndpoint.resolve();

    /** 本控制通道绑定的 daemon 端点（多设备：每设备一个命名实例 socket，见 IpcInstances）。 */
    private final String endpoint;

    // ---- 构造 ----

    public IpcHttpControl(String token) { this(DEFAULT_BASE_URL, token); }

    public IpcHttpControl(String baseUrl, String token) { this(baseUrl, token, DEFAULT_ENDPOINT); }

    /**
     * 多设备路由构造（2026-12-07）：注册表有该 UDID → 命名实例 socket + 实例 viewer
     * 端口；无 → 默认端点/端口（单设备行为与改造前逐字一致）。路由表见 {@link IpcInstances}。
     */
    public static IpcHttpControl forDevice(String token, String udid) {
        IpcInstances.Instance inst = IpcInstances.forUdid(udid);
        if (inst == null) {
            return new IpcHttpControl(token);
        }
        String base = inst.port() > 0 ? "http://127.0.0.1:" + inst.port() : DEFAULT_BASE_URL;
        log.info("IpcHttpControl forDevice {}: instance {} -> {} ({})", udid, inst.name(), inst.socket(), base);
        return new IpcHttpControl(base, token, inst.socket());
    }

    public IpcHttpControl(String baseUrl, String token, String endpoint) {
        this.baseUrl = baseUrl.endsWith("/") ? baseUrl.substring(0, baseUrl.length() - 1) : baseUrl;
        this.token = token;
        this.endpoint = endpoint;
        this.viewerReady = (token != null) && probeReady(token);
        viewerInstanceReady = this.viewerReady;
        // 端点探测：UDS 查文件 / TCP 直接试连一次（IpcEndpoint.exists 对 TCP 恒真）
        this.sockReady = IpcEndpoint.exists(endpoint) && testSock(endpoint);
        this.daemonSock = new IosDaemonSock(endpoint);
        this.http = HttpClient.newBuilder()
                .connectTimeout(REQ_TIMEOUT)
                .build();
        // 从 daemon status 抓屏幕尺寸。**探测失败=0（未知），不再回退 414×896**
        // （旧「iPhone 12 mini 默认值」实锤事故：daemon 准备失败窗口注入假参数 →
        // 裁切定标/窗口/点击基准全错，iPhone17e 黑边 2026-12-08）。未知对各消费端
        // 均安全：displaySize→null 不裁（只留对齐细边）、mapper 基准防御跳过、
        // 窗口 first-fit 回退继承尺寸；IosConnection 侧 3s 节流自动重探自愈。
        int[] sz = fetchScreenSize();
        this.screenWidth = sz[0] > 0 ? sz[0] : 0;
        this.screenHeight = sz[1] > 0 ? sz[1] : 0;
        log.info("IpcHttpControl: sockReady={} viewerReady={}, screen={}×{}{}, endpoint={}",
                sockReady, viewerReady, screenWidth, screenHeight,
                screenWidth > 0 ? "" : "（未知，稍后自动重探）", endpoint);
    }

    /** 试连 ctl.sock 发一个 status 请求（不抛异常 = 可用）。 */
    private static boolean testSock(String endpoint) {
        try {
            String resp = ctlSockSend(endpoint, "{\"op\":\"status\"}\n");
            return resp != null && resp.contains("kind");
        } catch (Exception e) {
            return false;
        }
    }

    /**
     * 探测 iphone-control daemon 是否就绪（直接跑 {@code iphone-control status}，
     * 不走 viewer HTTP：daemon 可以 launchd 常驻而 viewer 未启）。
     * 返回 true 时 caps() 选 ipc 分支（iOS 27+ 原生）。
     */
    public static boolean daemonReady() {
        try {
            ProcessRunner.Result r = ProcessRunner.run(
                    java.util.List.of("iphone-control", "status"), 3, java.util.concurrent.TimeUnit.SECONDS);
            if (!r.ok() || r.output() == null) return false;
            // 输出结构：
            //   状态      就绪
            //   手机      UDID iPhone12,1 iOS 27.2.1
            //   控制方式  原生...
            //   自动解锁  未启用
            //   通知      未配置
            //
            // 最近日志：                              ← 下面全是历史日志，不能匹配！
            //   2026-11-30 07:14:36 +08:00 手机离线
            //
            // 只看前 5~6 行（表格区），跳过后面的历史日志
            java.util.Scanner sc = new java.util.Scanner(r.output());
            boolean headReady = false;
            int lines = 0;
            while (sc.hasNextLine() && lines < 6) {
                String line = sc.nextLine();
                if (line.startsWith("最近日志")) break;
                if (line.contains("状态") && line.contains("就绪")) { headReady = true; }
                // 表格区出现 "手机未连接" / "离线"（当前状态） → 直接 false
                if (line.contains("手机") && (line.contains("未连接") || line.contains("离线"))) {
                    return false;
                }
                lines++;
            }
            sc.close();
            return headReady;
        } catch (Exception e) {
            return false;
        }
    }

    /** 返回 viewer HTTP :8200 是否已就绪。 */
    public static boolean isViewerReady() { return viewerInstanceReady; }

    /** 最近一个构造的实例 viewerReady 缓存（caps() 日志用）。 */
    private static volatile boolean viewerInstanceReady = false;

    /**
     * 探测 iphone-control daemon + viewer 是否就绪。
     * 验证路径：HTTP viewer /api/status 返回 JSON 且 route=native（iOS 27+ 原生控制）。
     * 实例方法：用本通道 baseUrl（多设备实例各有端口，见 IpcInstances）。
     */
    private boolean probeReady(String token) {
        try {
            HttpClient c = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(2)).build();
            HttpRequest req = HttpRequest.newBuilder()
                    .uri(URI.create(baseUrl + "/api/status"))
                    .header("Authorization", "Bearer " + token)
                    .header("Accept", "application/json")
                    .timeout(Duration.ofSeconds(5))
                    .GET()
                    .build();
            HttpResponse<String> resp = c.send(req, HttpResponse.BodyHandlers.ofString());
            return resp.statusCode() == 200 && resp.body().contains("\"route\":\"native\"");
        } catch (Exception e) {
            return false;
        }
    }

    // ---- 屏幕尺寸 ----

    /** 返回 iOS 原生点坐标（pt）；UI 层 CoordinateMapper 会把窗口坐标换算到这里。 */
    public int[] screenSize() { return new int[]{screenWidth, screenHeight}; }

    /**
     * 强制重探屏幕尺寸（ctl.sock status 优先、HTTP 兜底）并更新缓存。
     * 折叠屏展开/收起切换显示分辨率后由 IosConnection.onFrameSizeChanged 调用；
     * IosConnection.screenSize → MirrorSession.refreshGeometryBasis 刷新 mapper
     * 基准联动生效。返回新尺寸；重探失败返回旧缓存（不抛异常）。
     */
    public int[] refreshScreenSize() {
        int[] sz = fetchScreenSize();
        if (sz[0] > 0 && sz[1] > 0) {
            screenWidth = sz[0];
            screenHeight = sz[1];
            log.info("screen size refreshed: {}x{}", sz[0], sz[1]);
        }
        return new int[]{screenWidth, screenHeight};
    }

    /** 设备原生截屏（daemon screenshot op）：JPEG 字节（原生分辨率）；失败返回 null。
     *  响应格式：{"kind":"image","jpeg_base64":"..."}（实测 ~50K 字符）。 */
    public byte[] screenshotJpeg() {
        try {
            return parseJpegBase64(ctlSockSend("{\"op\":\"screenshot\"}\n"));
        } catch (Exception e) {
            log.debug("screenshot failed: {}", e.toString());
            return null;
        }
    }

    // ---- 批量直连（无投屏会话；daemon 常驻即可用，2026-12-04 iOS 批量修复）----

    /** 直发一行 op JSON 并取回应答（不经会话控制通道，daemon 独立常驻）。 */
    public static String directSendRaw(String opJson) throws Exception {
        return ctlSockSend(opJson);
    }

    /** 直连原生截屏（批量面板未投屏路径）；daemon 不在/锁屏拒绝 → null。 */
    public static byte[] directScreenshotJpeg() {
        try {
            return parseJpegBase64(ctlSockSend("{\"op\":\"screenshot\"}\n"));
        } catch (Exception e) {
            return null;
        }
    }

    /** 从 screenshot op 响应提取 jpeg_base64 并解码；格式不符返回 null。 */
    static byte[] parseJpegBase64(String resp) {
        if (resp == null) {
            return null;
        }
        int i = resp.indexOf("\"jpeg_base64\":\"");
        if (i < 0) {
            return null;
        }
        int start = i + 15;
        int end = resp.indexOf('"', start);
        if (end < 0) {
            return null;
        }
        try {
            return Base64.getDecoder().decode(resp.substring(start, end));
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    private int[] fetchScreenSize() {
        int[] sz = fetchScreenSizeViaStatus();
        if (sz[0] > 0 && sz[1] > 0) {
            return sz;
        }
        // **screenshot geometry 兜底（2026-12-08 真机实锤通道）**：status 的宽高经
        // remoteAXService（读界面）——手机无障碍服务挂死窗口（daemon「准备手机失败」
        // 持续重试）宽高=None，而 screenshot op 的 geometry 来自 CoreDevice **媒体服务**
        // （响应 caption 自证「经 CoreDevice」），不依赖 AX，挂死期照常给 390x844。
        // 没有这层兜底，裁切只能停在未知态（对齐灰边外露）直到手机侧恢复。
        try {
            String resp = ctlSockSend(endpoint, "{\"op\":\"screenshot\"}\n");
            int[] geo = parseGeometrySize(resp);
            if (geo[0] > 0 && geo[1] > 0) {
                log.info("screen size via screenshot geometry（媒体通道，不依赖读界面）: {}x{}",
                        geo[0], geo[1]);
                return geo;
            }
        } catch (Exception e) {
            log.debug("screenshot geometry probe failed: {}", e.toString());
        }
        return new int[]{0, 0};
    }

    /** status 双通道（ctl.sock 优先、HTTP 兜底——实例 socket 必须走 this.endpoint，
     *  曾误用静态 DEFAULT_ENDPOINT 拿成别的手机参数，2026-12-08 污染事故注释见 git）。 */
    private int[] fetchScreenSizeViaStatus() {
        try {
            String sockResp = ctlSockSend(endpoint, "{\"op\":\"status\"}\n");
            int[] viaSock = parseWidthHeight(sockResp);
            if (viaSock[0] > 0) {
                log.debug("screen size via ctl.sock: {}x{}", viaSock[0], viaSock[1]);
                return viaSock;
            }
        } catch (Exception e) {
            log.debug("screenSize via sock failed: {}", e.toString());
        }
        try {
            HttpRequest req = HttpRequest.newBuilder()
                    .uri(URI.create(baseUrl + "/api/status"))
                    .header("Authorization", "Bearer " + token)
                    .header("Accept", "application/json")
                    .timeout(REQ_TIMEOUT).GET().build();
            HttpResponse<String> resp = http.send(req, HttpResponse.BodyHandlers.ofString());
            if (resp.statusCode() != 200) return new int[]{0, 0};
            return parseWidthHeight(resp.body());
        } catch (Exception e) {
            log.debug("fetchScreenSize(status) failed: {}", e.toString());
            return new int[]{0, 0};
        }
    }

    /**
     * screenshot op 响应 → geometry 逻辑尺寸 {w,h}（点，与 status 同语义）。
     * **只认 "geometry" 段内**的 width/height（base64 段极长且不应误吞；caption 无键）。
     * 找不到/非法返回 {0,0}。
     */
    static int[] parseGeometrySize(String resp) {
        if (resp == null) {
            return new int[]{0, 0};
        }
        int g = resp.indexOf("\"geometry\"");
        if (g < 0) {
            return new int[]{0, 0};
        }
        return parseWidthHeight(resp.substring(g));
    }

    /** 从 JSON 提取 "width"/"height"（status 与 /api/status 同结构；找不到返回 {0,0}）。 */
    private static int[] parseWidthHeight(String body) {
        if (body == null) return new int[]{0, 0};
        int wIdx = body.indexOf("\"width\":");
        int hIdx = body.indexOf("\"height\":");
        if (wIdx < 0 || hIdx < 0) return new int[]{0, 0};
        int wStart = wIdx + 8;
        int wEnd = endOfNumber(body, wStart);
        int hStart = hIdx + 9;
        int hEnd = endOfNumber(body, hStart);
        try {
            double w = Double.parseDouble(body.substring(wStart, wEnd));
            double h = Double.parseDouble(body.substring(hStart, hEnd));
            return new int[]{(int) w, (int) h};
        } catch (NumberFormatException e) {
            return new int[]{0, 0};
        }
    }

    /** 找 JSON number 字段值的结束位置：遇到逗号、}、空格或结束都算结束。 */
    private static int endOfNumber(String s, int start) {
        int i = start;
        while (i < s.length()) {
            char c = s.charAt(i);
            if (c == ',' || c == '}' || c == ']' || c == ' ' || c == '\n') break;
            i++;
        }
        return i;
    }

    // ---- HTTP / CLI fallback ----

    /**
     * 发送控制命令。通道优先级：
     *   ① daemon ctl.sock Unix socket  ← 永远优先，无 viewer 409 bug
     *   ② viewer HTTP :8200 (Bearer token) ← fallback，有 "画面已变化" 拒绝
     *   ③ CLI fallback (基本不可用——iphone-control 没有 tap/swipe CLI)
     *
     * @param action viewer 风格 action：tap / swipe / long_press / button / type
     */
    /** 持久 ctl.sock 控制连接（对齐 Android 直写模式：入队快返回，内部串行发送 + move 合并）。 */
    /** daemon 控制接口持久连接（触摸/按键直传队列；本通道绑定端点，构造器赋值）。 */
    private final IosDaemonSock daemonSock;

    /** 队列诊断快照（自测/日志观测积压用）。 */
    String stats() {
        return daemonSock.stats();
    }

    private void send(String action, Object... args) {
        String opJson = buildDaemonOp(action, args);
        log.debug("control → action={} sockReady={} viewerReady={}", action, sockReady, viewerReady);
        if (sockReady) {
            // 触摸手势（touch/swipe）走队列：合并收敛 60Hz 采样、保手势时序（直发会
            // 阻塞拖拽线程）；控制类单发 op（后退/音量/电源/主页/输入等）直发不排队
            // ——用户定稿 2026-12-01：立即执行，响应由 reader 线程独立消费
            if (isTouchAction(action)) {
                daemonSock.enqueue(opJson);
            } else {
                daemonSock.sendDirect(opJson);
            }
            return;
        }
        if (viewerReady) {
            String httpJson = buildHttpJson(action, args);
            postHttp("/api/" + action, httpJson);
            return;
        }
        cli(action, args);
    }

    /** 触摸手势类 op（需要队列合并与时序保序；其余控制 op 直发）。 */
    private static boolean isTouchAction(String action) {
        return "touch".equals(action) || "swipe".equals(action);
    }

    // ---- viewer HTTP + CLI fallback（ctl.sock 不可用时兜底）----

    private void postHttp(String path, String jsonBody) {
        try {
            HttpRequest req = HttpRequest.newBuilder()
                    .uri(URI.create(baseUrl + path))
                    .header("Authorization", "Bearer " + token)
                    .header("Content-Type", "application/json")
                    .header("Accept", "application/json")
                    .timeout(REQ_TIMEOUT)
                    .POST(HttpRequest.BodyPublishers.ofString(jsonBody))
                    .build();
            HttpResponse<String> resp = http.send(req, HttpResponse.BodyHandlers.ofString());
            if (resp.statusCode() != 200) {
                log.warn("viewer {} -> HTTP {}: {}", path, resp.statusCode(), resp.body().trim());
            }
        } catch (IOException e) {
            log.warn("viewer {} I/O: {}", path, e.toString());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private void cli(String action, Object... args) {
        java.util.List<String> cmd = new java.util.ArrayList<>();
        cmd.add("iphone-control");
        cmd.add(action);
        for (Object a : args) cmd.add(String.valueOf(a));
        try {
            ProcessRunner.Result r = ProcessRunner.run(cmd, 5, java.util.concurrent.TimeUnit.SECONDS);
            if (!r.ok()) {
                log.warn("iphone-control {} CLI failed: exit={}, stderr={}", action, r.exitCode(), r.stderr().trim());
            }
        } catch (Exception e) {
            log.warn("iphone-control {} CLI exception: {}", action, e.toString());
        }
    }

    private static String escapeJson(String s) {
        return s.replace("\\", "\\\\").replace("\"", "\\\"");
    }

    /**
     * 把 action 映射到 daemon ctl.sock 的 op JSON。
     * daemon 协议（实测 2026-11）：
     *   touch        → {"op":"touch","phase":"down|move|up","x":int,"y":int}  ← 三阶段直传，拖拽跟手
     *   tap          → {"op":"tap","x":int,"y":int}
     *   swipe        → {"op":"swipe","from":[x,y],"to":[x,y],"seconds":float}
     *   long_press   → {"op":"long_press","x":int,"y":int,"seconds":float}
     *   button       → {"op":"press_button","button":"home|volume_up|..."}
     *   type         → {"op":"type_text","text":"...","submit":false}
     */
    private static String buildDaemonOp(String action, Object... args) {
        return switch (action) {
            case "touch"      -> "{\"op\":\"touch\",\"phase\":\"" + args[0] + "\",\"x\":" + args[1] + ",\"y\":" + args[2] + "}";
            case "tap"        -> "{\"op\":\"tap\",\"x\":" + args[0] + ",\"y\":" + args[1] + "}";
            case "swipe"      -> "{\"op\":\"swipe\",\"from\":[" + args[0] + "," + args[1] + "],\"to\":[" + args[2] + "," + args[3] + "],\"seconds\":" + args[4] + "}";
            case "long_press" -> "{\"op\":\"long_press\",\"x\":" + args[0] + ",\"y\":" + args[1] + ",\"seconds\":" + args[2] + "}";
            case "button"     -> "{\"op\":\"press_button\",\"button\":\"" + args[0] + "\"}";
            case "type"       -> "{\"op\":\"type_text\",\"text\":\"" + escapeJson(String.valueOf(args[0])) + "\",\"submit\":false}";
            case "enter"      -> "{\"op\":\"type_text\",\"text\":\"\",\"submit\":true}";
            case "launch_app" -> "{\"op\":\"launch_app\",\"app\":\"" + args[0] + "\"}";
            default           -> "{}";
        };
    }

    /** viewer HTTP 风格 JSON（fallback 用；touch 三阶段 viewer 无对应端点，转合成 swipe）。 */
    private static String buildHttpJson(String action, Object... args) {
        return switch (action) {
            case "touch" -> "{\"x1\":" + args[1] + ",\"y1\":" + args[2] + ",\"x2\":" + args[1] + ",\"y2\":" + args[2] + ",\"seconds\":0.05}";
            case "tap"        -> "{\"x\":" + args[0] + ",\"y\":" + args[1] + "}";
            case "swipe"      -> "{\"x1\":" + args[0] + ",\"y1\":" + args[1] + ",\"x2\":" + args[2] + ",\"y2\":" + args[3] + ",\"seconds\":" + args[4] + "}";
            case "long_press" -> "{\"x\":" + args[0] + ",\"y\":" + args[1] + ",\"seconds\":" + args[2] + "}";
            case "button"     -> "{\"button\":\"" + args[0] + "\"}";
            case "type"       -> "{\"text\":\"" + escapeJson(String.valueOf(args[0])) + "\"}";
            default           -> "{}";
        };
    }

    /** ctl.sock 是否可连（video() 路由用：sock 可用 → DaemonVideoStream 优先）。默认实例端点。 */
    public static boolean sockAvailable() {
        return sockAvailable(DEFAULT_ENDPOINT);
    }

    /** 同上，按指定端点（多设备：各设备实例 socket 各自探测）。 */
    public static boolean sockAvailable(String endpoint) {
        return IpcEndpoint.exists(endpoint) && testSock(endpoint);
    }

    /** 默认实例端点发送（设备枚举等全局操作用）。 */
    static String ctlSockSend(String jsonLine) throws Exception {
        return ctlSockSend(DEFAULT_ENDPOINT, jsonLine);
    }

    /**
     * daemon ctl.sock Unix socket 客户端（Java 原生 NIO，无进程开销）。
     * 传输经 IpcEndpoint：mac/Linux 走 UDS，Windows 走回环 TCP（协议逐字节一致）。
     * 协议：每行一个 JSON 请求，daemon 回一行 JSON。
     */
    static String ctlSockSend(String endpoint, String jsonLine) throws Exception {
        try (SocketChannel ch = IpcEndpoint.open(endpoint)) {
            ch.write(StandardCharsets.UTF_8.encode(jsonLine.endsWith("\n") ? jsonLine : jsonLine + "\n"));
            // 读到行尾（daemon 每请求回一行 JSON）。收原始字节后整体 UTF-8 解码——
            // 逐字节 (char)(b&0xFF) 拼串曾把 daemon 中文应答（"已按 volume_up"等）
            // 炸成 Latin-1 乱码（2026-12-04 批量直连实测现形）
            java.io.ByteArrayOutputStream buf = new java.io.ByteArrayOutputStream(256);
            ByteBuffer one = ByteBuffer.allocate(1);
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(3);
            while (System.nanoTime() < deadline) {
                one.clear().limit(1);
                int n = ch.read(one);
                if (n < 0) {
                    break;
                }
                byte b = one.get(0);
                if (b == '\n') {
                    break;
                }
                buf.write(b);
                if (buf.size() > 4_000_000) {
                    break; // 防御上限：须容纳 screenshot 的大 base64（65536 会截断致解析失败）
                }
            }
            return buf.toString(StandardCharsets.UTF_8);
        }
    }

    // ---- 触摸：daemon touch op 三阶段直传（down/move/up，拖拽跟手）----
    // 对比 Android（scrcpy 注入 MotionEvent 多指序列）：iOS 27 原生 HID 走单指三阶段，
    // down→up 同点 = tap；down 后按住 = 长按；down→move×N→up = 拖拽/滚动。
    // 旧实现（TouchSynthesizer up 时合成 tap/swipe）有 Action 构造器参数错位 bug：
    // TAP/LONG_PRESS 的 x,y 落到 (0,0)，且拖拽被压成 0.3s 快滑不跟手——已废弃。

    /** 当前触摸起点（底缘手势增强判定用）。 */
    private int downX, downY;
    private long downAtMs;
    /** 最后一条 move 的到达时刻（停顿判定：up 与它间隔 >400ms = 按住停顿）。 */
    private volatile long lastMoveAtMs;

    /** 底缘手势判定阈值：起源 y ≥ 屏高 92%。 */
    private static final double BOTTOM_EDGE_RATIO = 0.92;

    @Override
    public void touchDown(int x, int y) {
        touching = true;
        downX = x;
        downY = y;
        downAtMs = System.currentTimeMillis();
        send("touch", "down", x, y);
    }

    @Override
    public void touchMove(int x, int y) {
        if (!touching) {
            return; // 未按下的孤立 move：daemon 会当单击/拖拽起点，防御性忽略
        }
        lastMoveAtMs = System.currentTimeMillis();
        send("touch", "move", x, y);
    }

    /**
     * 抬起：底缘起源的上滑 → <b>press_button home</b>（等效回主屏）。
     * 实验定论（2026-12）：iOS 27 对 HID 注入的底缘系统手势区触摸有安全过滤——
     * swipe op / touch 序列 / 高报点率全部无效（应用内触摸正常），系统手势
     * 只能走离散按钮通道。窗口里底缘上滑的意图就是回主屏，直接映射。
     */
    @Override
    public void touchUp(int x, int y) {
        touching = false;
        boolean fromBottom = downY >= screenHeight * BOTTOM_EDGE_RATIO;
        if (fromBottom && y < downY) {
            long sinceLastMove = System.currentTimeMillis() - lastMoveAtMs;
            int travel = downY - y;
            log.debug("bottom-edge gesture → press home (travel={}pt, sinceLastMove={}ms, paused={})",
                    travel, sinceLastMove, sinceLastMove > 400);
            send("button", "home");
            return;
        }
        // tap 语义：同点短按在 down/up 之间插 80ms HID 间隔（真机手指 ~80-120ms）。
        // 读写分离后 write 零阻塞，无间隔的瞬时 down→up 会被 iOS 判为无效触摸。
        int travel = (int) Math.hypot(x - downX, y - downY);
        long dur = System.currentTimeMillis() - downAtMs;
        if (travel <= 6 && dur <= 300) {
            daemonSock.enqueuePause(80);
        }
        send("touch", "up", x, y);
    }

    @Override
    public void mouseDown(String button, int x, int y) {
        // iOS 无右键/中键概念：统一映射单指触摸
        send("touch", "down", x, y);
    }

    @Override
    public void mouseMove(String button, int x, int y) {
        send("touch", "move", x, y);
    }

    @Override
    public void mouseUp(String button, int x, int y) {
        send("touch", "up", x, y);
    }

    // ---- 滚轮：分段平滑触摸拖动手势（见下方 WHEEL_* 注释），tick 由 InputForwarder 合并后到达 ----

    @Override
    public void mouseWheelUp(int x, int y) {
        mouseWheel(x, y, 1);
    }

    @Override
    public void mouseWheelDown(int x, int y) {
        mouseWheel(x, y, -1);
    }

    @Override
    public void mouseWheelStop(int x, int y) {
        // 停止信号：忽略与新滚轮事件竞态到达的零增量事件（deltaY==0），避免误清待播滑动
        long at = lastWheelAtMs;
        if (at != 0 && System.currentTimeMillis() - at <= WHEEL_STOP_GRACE_MS) {
            return;
        }
        lastWheelAtMs = 0;
        wheelPendingTicks.set(0);
    }

    /**
     * 一格滚轮对应的内容位移（pt）。2026-12-22 受控页（scrollY 遥测）标定：注入手指拖动
     * 约 1:1 位移（扣除每次手势起步被系统吃掉的阈值）。取 64pt 与 Android / 鸿蒙一格 ≈ 64vp
     * 对齐，同时摊薄每段约 0.16s 的 daemon 固定开销（48pt 时平均内容速度明显低于滚轮输入）。
     */
    private static final int WHEEL_TICK_PT = 64;
    /**
     * 每次触摸手势起步损耗补偿（pt）：手指前 12-15pt 被 UIScrollView 起步判定吃掉，
     * 不补偿每段少滚一截。受控页实测（每格 48pt 时）：手指 63/111/159pt → 内容 43-48/94-99/143pt。
     */
    private static final int WHEEL_START_LOSS_PT = 15;
    /** 基准手势速度（pt/s）：慢滚零惯性安全值；快滚经 {@link #wheelVelocity()} 放大（正比动量有界）。 */
    private static final double WHEEL_PT_PER_SEC = 250.0;
    /** 单段最短时长（秒）：距离极小时避免退化。 */
    private static final double WHEEL_MIN_SECONDS = 0.08;
    /**
     * 单段格数上限（绝对值）；实际取 {@link #wheelMaxTicks()}——随速度缩放收缩，
     * 保证单段手指路径 ≤ {@link #WHEEL_MAX_SEGMENT_PT}（约 1.2s 含开销），停手收尾有界。
     * 超出部分由 carry（≤1 段）结转到下一段。
     */
    private static final int WHEEL_MAX_TICKS = 3;
    /**
     * 手势与停止判定间隔（ms）：段结束时输入已空闲超过该值，判定用户已停止，丢弃未开始的积压。
     * 取 500ms：段本身耗时 0.25-1.0s（含 daemon 固定开销），阈值须大于此才不会把「快速拨了
     * 几下、手势还在播」的待播格数误丢；同时在没有显式 stop 事件时兜底收尾（最多再补一段）。
     */
    private static final long WHEEL_IDLE_CLEAR_MS = 500;
    /** 忽略刚收到滚轮输入后短暂窗口内的 deltaY==0 停止信号，避免竞态误清在途/待播滑动。 */
    private static final long WHEEL_STOP_GRACE_MS = 120;
    /**
     * 滚轮节归一化（与鸿蒙 DeviceController 同语义）：macOS 把一格滚轮拆成 6–8 个 ScrollEvent，
     * 此前逐事件计格导致单格触发两段 ~1s swipe，快/慢滚均严重滞后不同步。
     */
    private static final long WHEEL_NOTCH_GAP_MS = 100;
    private static final int WHEEL_NOTCH_MAX_EVENTS = 16;
    private int wheelNotchEvents = 1;
    private boolean wheelNotchLearned;
    private int wheelNotchCluster;
    private int wheelNotchAccum;
    private long wheelNotchLastAtMs;
    private int wheelNotchLastDir;

    @Override
    public int wheelEventTicks(double deltaY) {
        long now = System.currentTimeMillis();
        int dir = deltaY > 0 ? 1 : -1;
        boolean sameNotch = wheelNotchLastAtMs != 0 && dir == wheelNotchLastDir
                && now - wheelNotchLastAtMs <= WHEEL_NOTCH_GAP_MS;
        int ticks = 0;
        boolean reversed = false;
        if (sameNotch) {
            wheelNotchCluster++;
        } else {
            if (dir == wheelNotchLastDir && wheelNotchLastAtMs != 0
                    && wheelNotchCluster <= WHEEL_NOTCH_MAX_EVENTS) {
                wheelNotchEvents = wheelNotchLearned
                        ? Math.max(1, (wheelNotchCluster + wheelNotchEvents) / 2)
                        : Math.max(1, wheelNotchCluster);
                wheelNotchLearned = true;
            } else if (dir != wheelNotchLastDir && wheelNotchLastAtMs != 0) {
                wheelNotchAccum = 0;
                reversed = true;
            }
            wheelNotchCluster = 1;
        }
        boolean idleResume = wheelNotchLastAtMs != 0 && now - wheelNotchLastAtMs > WHEEL_IDLE_CLEAR_MS;
        wheelNotchLastAtMs = now;
        wheelNotchLastDir = dir;
        if (reversed || idleResume) {
            wheelNotchAccum = 0;
            return 1;
        }
        wheelNotchAccum++;
        if (wheelNotchAccum >= wheelNotchEvents) {
            ticks += wheelNotchAccum / wheelNotchEvents;
            wheelNotchAccum %= wheelNotchEvents;
        }
        return ticks;
    }
    /**
     * 滚轮速度跟随（2026-12-22 第五/六轮）：此前每格 64pt 固定、手势速度固定 250pt/s，快滚慢滚
     * 观感同速（吞吐封死在 ~200pt/s）。现按 tick 到达间隔的 EWMA 估速率 scale：
     * ≤{@link #WHEEL_BASE_RATE_TPS} 时每格 64pt、速度 250pt/s（零惯性安全区）；
     * 速率越高「每格位移」放大至 {@link #WHEEL_DIST_SCALE_MAX} 倍、「手势速度」放大至
     * {@link #WHEEL_MAX_SCALE} 倍（250→1000pt/s）。速度超过 250 会带出正比、有界的抬手
     * 动量（真机标定 2026-12-22：271pt 手势 v350→365pt、v500→435pt、v1000→590-660pt，
     * 连续两段 927pt 有界不失控；慢速区不受影响）。
     */
    private static final double WHEEL_BASE_RATE_TPS = 2.5;
    /** 每格位移放大上限（快滚时每格最多 2×64=128pt）。 */
    private static final double WHEEL_DIST_SCALE_MAX = 2.0;
    /** 手势速度放大上限（快滚时 250×4=1000pt/s；快滚提速主要靠它）。 */
    private static final double WHEEL_MAX_SCALE = 4.0;
    /** tick 间隔 EWMA 基准（ms），对应基准速率 2.5 tick/s。 */
    private static final double WHEEL_TICK_INTERVAL_MS = 400;
    /** 单段手指路径上限（pt）：控制段时长与停手收尾（scale≥2 时 3×128+15≈399pt/1000pt/s≈0.56s）。 */
    private static final int WHEEL_MAX_SEGMENT_PT = 384;
    /**
     * 手势路径距屏幕四边的安全距离（pt）。取 72（> 顶部安全区 59 与底部 Home 区域 34），
     * 避免手势起点滑进状态栏/灵动岛或底部 Home 区而拉下通知中心、触发回主屏/多任务；
     * 8pt 时向上滚（手指下滑）起点会落入顶部状态栏区域。安全区高度 844-1-144=699pt ≥ 单段 3 格路径 207pt。
     */
    private static final int WHEEL_EDGE_PAD = 72;

    /**
     * 滚轮 = 受控触摸拖动（daemon swipe op：按下 → 20ms 节拍匀速移动 → 抬起），逐段同步派发。
     *
     * <p>iOS 没有原生滚轮事件通道，只能用手指拖动模拟。2026-12-22 受控长页（scrollY
     * 60Hz 回传）多轮标定结论：</p>
     * <ul>
     *   <li>内容位移 ≈ 手指位移 − 起步损耗（约 12-15pt），1:1 线性；旧标定「1.9 倍」是被惯性污染。</li>
     *   <li>抬手惯性由最后的移动速度决定，静止等待不清零；手指流速度 ≥280pt/s（或单步 ≥8pt）
     *       会随机触发数千 px 甩动，250pt/s 稳定（1/2/3 格 = 43-48 / 94-99 / 143pt）。
     *       客户端自行 sleep 逐条发 touch 受调度抖动影响也会偶发甩动（实测 1 格甩出 6261px），
     *       因此改走 daemon 内部节拍的 swipe op（带 watched 跳过滑动后等列表停的 0.2s）。</li>
     *   <li>停手要在段结束时丢弃未开始的积压（{@link #WHEEL_IDLE_CLEAR_MS}），只让当前
     *       最长 {@link #WHEEL_MAX_TICKS} 格的小段收尾。</li>
     * </ul>
     * 派发：{@code lastWheelX/Y = x/y → wheelPendingTicks 累加 → 单飞 drainWheel}。
     */
    @Override
    public void mouseWheel(int x, int y, int ticks) {
        if (ticks == 0) {
            return;
        }
        long now = System.currentTimeMillis();
        lastWheelX = x;
        lastWheelY = y;
        lastWheelAtMs = now;
        updateWheelScale(now);
        enqueueWheelTicks(ticks);
        if (wheelPaceRunning.compareAndSet(false, true)) {
            wheelPacer().execute(this::drainWheel);
        }
    }

    /** 最近 tick 到达时刻（ms）与间隔 EWMA（速度跟随用；非停止信号）。 */
    private volatile long lastWheelTickAtMs;
    private volatile double wheelIntervalEwmaMs = WHEEL_TICK_INTERVAL_MS;
    /** 当前每格位移缩放（≥1；速率越高越大）。 */
    private volatile double wheelScale = 1.0;

    /**
     * 速度跟随：tick 间隔 <50ms 视为同一拨动（已并入 pending 合并，不参与估速），
     * >1200ms 视为重新开始（重置）。EWMA 平滑后按基准速率折算缩放，夹在 [1, MAX]。
     */
    private void updateWheelScale(long now) {
        long prev = lastWheelTickAtMs;
        lastWheelTickAtMs = now;
        if (prev == 0) {
            return;
        }
        long dt = now - prev;
        if (dt < 50) {
            return;
        }
        if (dt > 1200) {
            wheelIntervalEwmaMs = WHEEL_TICK_INTERVAL_MS;
            return;
        }
        double ewma = 0.4 * dt + 0.6 * wheelIntervalEwmaMs;
        wheelIntervalEwmaMs = ewma;
        double rate = 1000.0 / Math.max(25.0, ewma);
        wheelScale = Math.max(1.0, Math.min(WHEEL_MAX_SCALE, rate / WHEEL_BASE_RATE_TPS));
    }

    /** 每格位移（pt）：基准 64pt × 位移缩放（封顶 {@link #WHEEL_DIST_SCALE_MAX}）。 */
    private int wheelTickPt() {
        double distScale = Math.min(WHEEL_DIST_SCALE_MAX, wheelScale);
        return Math.max(WHEEL_TICK_PT, (int) Math.round(WHEEL_TICK_PT * distScale));
    }

    /** 手势速度（pt/s）：250 × 速度缩放（封顶 {@link #WHEEL_MAX_SCALE}，快滚最高 1000pt/s）。 */
    private double wheelVelocity() {
        return WHEEL_PT_PER_SEC * Math.max(1.0, wheelScale);
    }

    /** 单段格数上限：路径不超过 {@link #WHEEL_MAX_SEGMENT_PT}，不超过 {@link #WHEEL_MAX_TICKS}。 */
    private int wheelMaxTicks() {
        return Math.max(1, Math.min(WHEEL_MAX_TICKS, WHEEL_MAX_SEGMENT_PT / wheelTickPt()));
    }

    /**
     * 有界入队：方向反转时立即丢弃旧方向积压（否则向上滚要先抵消掉向下滚的积压，表现为失效）；
     * 同向封顶 2 段，防止高速连滚无限积压导致停手后长时间还在滚。
     */
    private void enqueueWheelTicks(int ticks) {
        int cap = Math.max(2, wheelMaxTicks() * 2);
        int add = Math.max(-cap, Math.min(cap, ticks));
        while (true) {
            int cur = wheelPendingTicks.get();
            int next = (cur != 0 && (cur > 0) != (add > 0)) ? add : cur + add;
            next = Math.max(-cap, Math.min(cap, next));
            if (wheelPendingTicks.compareAndSet(cur, next)) {
                return;
            }
        }
    }

    private volatile java.util.concurrent.ExecutorService wheelPacer;
    private final java.util.concurrent.atomic.AtomicInteger wheelPendingTicks =
            new java.util.concurrent.atomic.AtomicInteger();
    private final java.util.concurrent.atomic.AtomicBoolean wheelPaceRunning =
            new java.util.concurrent.atomic.AtomicBoolean();
    private volatile int lastWheelX;
    private volatile int lastWheelY;
    /** 最近一次滚轮输入的到达时刻（ms）；0 = 已收到停止信号。 */
    private volatile long lastWheelAtMs;

    private java.util.concurrent.ExecutorService wheelPacer() {
        java.util.concurrent.ExecutorService ex = wheelPacer;
        if (ex == null) {
            synchronized (this) {
                if (wheelPacer == null) {
                    wheelPacer = java.util.concurrent.Executors.newSingleThreadExecutor(r -> {
                        Thread t = new Thread(r, "ios-wheel-pacer");
                        t.setDaemon(true);
                        return t;
                    });
                }
                ex = wheelPacer;
            }
        }
        return ex;
    }

    /**
     * 逐段播放积压：每轮取有界批次（≤2 段），单段 ≤{@link #WHEEL_MAX_TICKS} 格，余量（≤1 段）
     * 结转到下一轮。每轮都检查停止/反向/空闲，不再把大批次一次性无限播完（曾因 carry 循环绕过
     * 停止判定，多次滚动后界面长时间不停上滑、控制无响应）。
     */
    private void drainWheel() {
        try {
            int carry = 0;
            long segStart = System.currentTimeMillis();
            while (true) {
                if (carry != 0) {
                    int cur = wheelPendingTicks.get();
                    if (cur != 0 && (cur > 0) != (carry > 0)) {
                        carry = 0; // 用户已反向：旧方向余量作废，立即改播新方向
                    }
                }
                int ticks;
                if (carry != 0) {
                    if (lastWheelAtMs == 0) {
                        wheelPendingTicks.set(0);
                        break;
                    }
                    ticks = carry;
                    carry = 0;
                } else {
                    ticks = wheelPendingTicks.getAndSet(0);
                    if (ticks == 0) {
                        break;
                    }
                    long at = lastWheelAtMs;
                    // 空闲丢弃只针对「本段开始前已到达」的旧输入；段执行期间到达的输入（at>segStart）
                    // 必须执行——否则上滚 tick 落在上滚手势前段时会在段末被误判空闲丢弃（偶尔不动）
                    if (at == 0 || (at <= segStart && System.currentTimeMillis() - at > WHEEL_IDLE_CLEAR_MS)) {
                        wheelPendingTicks.set(0);
                        break;
                    }
                }
                int maxTicks = wheelMaxTicks();
                int merged = Math.max(-maxTicks, Math.min(maxTicks, ticks));
                int residue = ticks - merged;
                if (residue != 0) {
                    carry = residue;
                }
                segStart = System.currentTimeMillis();
                playWheelDrag(merged);
            }
        } catch (RuntimeException e) {
            log.warn("ios wheel drain failed: {}", e.toString());
        } finally {
            wheelPaceRunning.set(false);
        }
        // 注意不能写在 try 内 return 之后（finally 后不会再执行）：否则临界窗口新到的 tick 会丢唤醒
        if (lastWheelAtMs != 0 && wheelPendingTicks.get() != 0
                && wheelPaceRunning.compareAndSet(false, true)) {
            wheelPacer().execute(this::drainWheel);
        }
    }

    /**
     * 播一段滚轮滑动（同步等待 daemon 完成）：位移 = |ticks| × 64pt 内容 + 15pt 起步补偿，
     * 速度 250pt/s；路径以光标为中点并夹进屏幕安全区。
     */
    private void playWheelDrag(int ticks) {
        if (ticks == 0) {
            return;
        }
        int n = Math.abs(ticks);
        int tickPt = wheelTickPt();
        int fingerDist = n * tickPt + WHEEL_START_LOSS_PT;
        int x = lastWheelX;
        int fromY;
        int toY;
        if (screenWidth > 0 && screenHeight > 0) {
            int lo = WHEEL_EDGE_PAD;
            int hi = Math.max(lo + 1, screenHeight - 1 - WHEEL_EDGE_PAD);
            fingerDist = Math.min(fingerDist, hi - lo);
            int half = fingerDist / 2;
            // 滚轮向下（ticks>0）= 手指上滑：from 在下、to 在上
            fromY = ticks > 0 ? lastWheelY + half : lastWheelY - half;
            toY = ticks > 0 ? lastWheelY - half : lastWheelY + half;
            if (Math.min(fromY, toY) < lo) {
                int d = lo - Math.min(fromY, toY);
                fromY += d;
                toY += d;
            }
            if (Math.max(fromY, toY) > hi) {
                int d = Math.max(fromY, toY) - hi;
                fromY -= d;
                toY -= d;
            }
            int xHi = Math.max(lo, screenWidth - 1 - WHEEL_EDGE_PAD);
            x = Math.max(lo, Math.min(xHi, x));
        } else {
            int half = fingerDist / 2;
            fromY = ticks > 0 ? lastWheelY + half : lastWheelY - half;
            toY = ticks > 0 ? lastWheelY - half : lastWheelY + half;
        }
        double seconds = Math.max(WHEEL_MIN_SECONDS, fingerDist / wheelVelocity());
        String op = String.format(java.util.Locale.ROOT,
                "{\"op\":\"swipe\",\"from\":[%d,%d],\"to\":[%d,%d],\"seconds\":%.3f,\"watched\":true}",
                x, fromY, x, toY, seconds);
        if (sockReady) {
            try {
                String resp = ctlSockSend(endpoint, op);
                if (resp != null && resp.contains("\"kind\":\"error\"")) {
                    log.debug("ios wheel swipe rejected: {}", resp);
                }
            } catch (Exception e) {
                log.debug("ios wheel swipe failed: {}", e.toString());
            }
        } else if (viewerReady) {
            postHttp("/api/swipe", buildHttpJson("swipe", x, fromY, x, toY, seconds));
        } else {
            cli("swipe", x, fromY, x, toY, seconds);
        }
    }

    // ---- 语义按键 ----

    @Override public void keyHome()      { send("button", "home"); }
    @Override public void keyVolumeUp()  { send("button", "volume_up"); }
    @Override public void keyVolumeDown(){ send("button", "volume_down"); }

    /**
     * iOS 无物理 back 键 → 左边缘右滑返回手势（用户定稿 2026-12-01：滑动 1/3 屏幕距离，
     * 部分应用有效）。touch 序列直传：从左缘 x=6 中线向右滑 screenWidth/3。
     */
    @Override
    public void keyBack() {
        int midY = Math.max(1, screenHeight / 2);
        int toX = Math.max(46, screenWidth / 3);
        send("touch", "down", 6, midY);
        // 分段 move 模拟真实手指轨迹（两段直角折线会被识别为非连续手势）
        int seg1 = 6 + (toX - 6) / 2;
        send("touch", "move", seg1, midY);
        send("touch", "move", toX, midY);
        send("touch", "up", toX, midY);
    }

    /**
     * iOS App Switcher：iOS 27 HID 底缘手势区过滤（实验定论），touch 通道无法触发
     * 系统手势——由 MirrorWindow 在点击时状态栏提示（用户定稿文案），此处不发送无效序列。
     */
    @Override
    public void keyRecentTasks() {
        log.info("keyRecentTasks: iOS 暂不支持（功能开发中），可在手机上从底部上滑操作");
    }

    /**
     * 锁屏：press_button lock（按一下电源/锁屏键语义，2026-12-01 改）。
     * 旧实现「长按屏幕中部」实际触发的是内容长按菜单而非电源——press_button 枚举
     * 无时长参数，长按 lock 弹电源菜单不可达，锁屏语义优先。
     */
    @Override
    public void keyPower() {
        send("button", "lock");
    }

    /**
     * ctl.sock press_button 枚举只有 home/volume_up/volume_down/lock——没有 enter/tab。
     * Enter 替代：type_text + submit:true（需屏幕键盘已获焦点）。
     */
    @Override public void keyEnter()    { send("enter"); }

    /** iOS 无 Tab 键概念（键盘导航用 touch 交互），空实现。 */
    @Override public void keyTab()      { log.debug("keyTab: iOS 无对应通道，忽略"); }

    @Override public void keyBackspace(){ /* iPhone type_text 退格需要特殊编码，暂用空实现 */ }
    @Override public void keyEscape()   { /* iOS 无 Escape */ }

    @Override public void keyDpadUp()   { int cx = screenWidth/2, cy = screenHeight/2; send("swipe", cx, cy+100, cx, cy-100, 0.1); }
    @Override public void keyDpadDown() { int cx = screenWidth/2, cy = screenHeight/2; send("swipe", cx, cy-100, cx, cy+100, 0.1); }
    @Override public void keyDpadLeft() { int cx = screenWidth/2, cy = screenHeight/2; send("swipe", cx+100, cy, cx-100, cy, 0.1); }
    @Override public void keyDpadRight(){ int cx = screenWidth/2, cy = screenHeight/2; send("swipe", cx-100, cy, cx+100, cy, 0.1); }

    // ---- 旋转 ----

    @Override public void setRotationHorizontal() { /* viewer 暂无 rotation API，跳过 */ }
    @Override public void setRotationVertical()   { /* 同上 */ }

    // ---- ASCII 字符快通道（iphone_type_text 支持中文，快通道和整段注入都走 type_text） ----

    @Override
    public boolean typeKeyChar(char c) {
        send("type", String.valueOf(c));
        return true;
    }

    // ---- TextChannel（粘贴/输入文本对话框路径，2026-12-01 接通 daemon type_text——
    //      此前 daemon 路线误接 GoIosText(null,null)（go-ios CLI 封装），粘贴按钮点了没反应） ----

    @Override public void setAnchor(int x, int y) { /* daemon 注入全局，无锚点概念 */ }

    @Override
    public void append(String text) {
        if (text == null || text.isEmpty()) {
            return;
        }
        send("type", text);
    }

    @Override
    public void injectNow(String text) {
        append(text);
    }

    @Override public void flushSync() { /* type_text 同步执行 */ }
    @Override public void flush()     { /* 同上 */ }
    @Override public void close()     { /* 无状态 */ }

    private static String escape(char c) {
        return switch (c) {
            case '\\' -> "\\\\";
            case '"'  -> "\\\"";
            case '\n' -> "\\n";
            case '\t' -> "\\t";
            case '\r' -> "\\r";
            default -> String.valueOf(c);
        };
    }
}
