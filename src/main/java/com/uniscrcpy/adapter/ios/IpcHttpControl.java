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

    /** iOS 物理分辨率（daemon status 返回的 width × height，坐标转换用）。 */
    private final int screenWidth;
    private final int screenHeight;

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

    /** daemon 控制接口端点（mac/Linux ctl.sock；Windows 回环 TCP——解析见 IpcEndpoint）。 */
    private static final String ENDPOINT = IpcEndpoint.resolve();

    // ---- 构造 ----

    public IpcHttpControl(String token) { this(DEFAULT_BASE_URL, token); }

    public IpcHttpControl(String baseUrl, String token) {
        this.baseUrl = baseUrl.endsWith("/") ? baseUrl.substring(0, baseUrl.length() - 1) : baseUrl;
        this.token = token;
        this.viewerReady = (token != null) && probeReady(token);
        viewerInstanceReady = this.viewerReady;
        // 端点探测：UDS 查文件 / TCP 直接试连一次（IpcEndpoint.exists 对 TCP 恒真）
        this.sockReady = IpcEndpoint.exists(ENDPOINT) && testSock();
        this.http = HttpClient.newBuilder()
                .connectTimeout(REQ_TIMEOUT)
                .build();
        // 从 daemon status 抓屏幕尺寸；失败时用 iPhone 12 mini 默认值
        int[] sz = fetchScreenSize();
        this.screenWidth = sz[0] > 0 ? sz[0] : 414;
        this.screenHeight = sz[1] > 0 ? sz[1] : 896;
        log.info("IpcHttpControl: sockReady={} viewerReady={}, screen={}×{}",
                sockReady, viewerReady, screenWidth, screenHeight);
    }

    /** 试连 ctl.sock 发一个 status 请求（不抛异常 = 可用）。 */
    private static boolean testSock() {
        try {
            String resp = ctlSockSend("{\"op\":\"status\"}\n");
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
     * 验证路径：HTTP :8200/api/status 返回 JSON 且 route=native（iOS 27+ 原生控制）。
     * 返回 true 时 IpcHttpControl 可安全构造。
     */
    public static boolean probeReady(String token) {
        try {
            HttpClient c = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(2)).build();
            HttpRequest req = HttpRequest.newBuilder()
                    .uri(URI.create(DEFAULT_BASE_URL + "/api/status"))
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
        // 优先 ctl.sock status（daemon 常驻而 viewer HTTP :8200 未启时 HTTP 拒连——
        // 2026-12-01 真机实锤：拒连导致 screen={0,0}，displaySize 裁切链路断）
        try {
            String sockResp = ctlSockSend("{\"op\":\"status\"}\n");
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
            String body = resp.body();
            return parseWidthHeight(body);
        } catch (Exception e) {
            log.debug("fetchScreenSize failed: {}", e.toString());
            return new int[]{0, 0};
        }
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
    private final IosDaemonSock daemonSock = new IosDaemonSock(ENDPOINT);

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

    /** ctl.sock 是否可连（video() 路由用：sock 可用 → DaemonVideoStream 优先）。 */
    public static boolean sockAvailable() {
        return IpcEndpoint.exists(ENDPOINT) && testSock();
    }

    /**
     * daemon ctl.sock Unix socket 客户端（Java 原生 NIO，无进程开销）。
     * 传输经 IpcEndpoint：mac/Linux 走 UDS，Windows 走回环 TCP（协议逐字节一致）。
     * 协议：每行一个 JSON 请求，daemon 回一行 JSON。
     */
    static String ctlSockSend(String jsonLine) throws Exception {
        try (SocketChannel ch = IpcEndpoint.open(ENDPOINT)) {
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

    // ---- 滚轮：touch 三阶段分步模拟（比一步 swipe 更跟手）----

    @Override
    public void mouseWheelUp(int x, int y) {
        wheelSwipe(x, y, true);
    }

    @Override
    public void mouseWheelDown(int x, int y) {
        wheelSwipe(x, y, false);
    }

    @Override public void mouseWheelStop(int x, int y) { /* iOS 无惯性 stop 控制 */ }

    /** 一次滚轮 ≈ 上滑/下滑 120 逻辑点，分 4 步 move 让列表滚动更自然。 */
    private void wheelSwipe(int x, int y, boolean up) {
        int total = 120 * (up ? -1 : 1);
        int steps = 4;
        send("touch", "down", x, y);
        for (int i = 1; i <= steps; i++) {
            send("touch", "move", x, y + total * i / steps);
        }
        send("touch", "up", x, y + total);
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
