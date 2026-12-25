package com.uniscrcpy.adapter.android;

import com.uniscrcpy.adapter.AdapterException;
import com.uniscrcpy.adapter.ControlChannel;
import com.uniscrcpy.adapter.DeviceCaps;
import com.uniscrcpy.adapter.DeviceConnection;
import com.uniscrcpy.adapter.Platform;
import com.uniscrcpy.adapter.StreamProvider;
import com.uniscrcpy.adapter.TextChannel;
import com.uniscrcpy.adapter.VideoConfig;
import com.uniscrcpy.adapter.android.scrcpy.ControlMessageWriter;
import com.uniscrcpy.adapter.android.scrcpy.ScrcpyHandshake;
import com.uniscrcpy.adapter.android.scrcpy.ScrcpyProtocol;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.BufferedInputStream;
import java.io.DataInputStream;
import com.uniscrcpy.core.record.Mp4Muxer;
import java.io.IOException;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.concurrent.TimeUnit;

/**
 * Android 会话连接（scrcpy-server v3.3.4）：
 * push server → adb reverse → 宿主 listen → 设备 app_process 启动 server →
 * 设备依次 connect（video→control）→ 握手（64B 名字 + 12B codec 头）。
 *
 * <p>官方协议要点（对照 server 源码 DesktopConnection/Streamer）：
 * reverse 模式设备端主动连接（不传 tunnel_forward）；reverse 无 dummy 字节；
 * video socket 顺序 = 64B 设备名（零填充）+ codecId i32 + 宽 i32 + 高 i32（大端），
 * 之后每帧 12B meta（ptsAndFlags long + size int）+ 裸 Annex B。
 * 触摸/滚轮消息里的 screenWidth/Height 必须传握手拿到的设备分辨率，
 * server 按其做归一化映射（传 0 会导致注入坐标错位）。</p>
 *
 * <p>清理策略：close 时关闭 socket（server 读 EOF 自行退出并 cleanup：自清 reverse），
 * 并显式 reverse --remove 兜底。</p>
 *
 * @Author: taxiao
 * Github: https://github.com/taxiao213
 */
public final class ScrcpyConnection implements DeviceConnection {

    private static final Logger log = LoggerFactory.getLogger(ScrcpyConnection.class);
    private static final String REMOTE_PATH_PREFIX = "/data/local/tmp/uniscrcpy-server-";
    private static final int[] FALLBACK_SCREEN = {1080, 2400};
    private static final int ACCEPT_TIMEOUT_MS = 15_000;
    private static final int FORWARD_CONNECT_RETRIES = 30;
    private static final int HANDSHAKE_MAX_ATTEMPTS = 2; // 失败后重启 server 重试一次

    private final AdbClient adb;
    private final String serial;
    private final Path serverJar;
    private final VideoConfig config;

    private ServerSocket serverSocket;
    private Socket videoSocket;
    private Socket audioSocket;
    private Socket controlSocket;
    private ControlMessageWriter controlWriter;
    private volatile int width;
    private volatile int height;
    private volatile boolean videoLandscape;
    private volatile int videoW;
    private volatile int videoH;
    /** 设备 → 宿主剪贴板推送回调（scrcpy TYPE_CLIPBOARD 设备消息）。 */
    private volatile java.util.function.Consumer<String> clipboardSink;
    /** 控制套接字设备消息读取线程（重连时重建）。 */
    private volatile Thread deviceMsgReader;
    private String scidHex;
    private volatile boolean videoChannelOpen;
    private boolean tunnelForward;
    private volatile boolean audioEnabled;
    private volatile ScrcpyAudioChannel audioChannel;
    private volatile Mp4Muxer recordingMuxer;

    ScrcpyConnection(String sn, VideoConfig config) {
        this(sn, config, new AdbClient(AdbLocator.locate()));
    }

    /** 测试/高级用法：注入预构建的 AdbClient。 */
    ScrcpyConnection(String sn, VideoConfig config, AdbClient adbClient) {
        this.serverJar = ScrcpyServerLocator.locate()
                .orElseThrow(() -> new AdapterException(ScrcpyServerLocator.guidance()));
        this.adb = adbClient;
        this.serial = sn;
        this.config = config;
        this.runner = (cmd, t) -> com.uniscrcpy.util.ProcessRunner.run(cmd, t, java.util.concurrent.TimeUnit.SECONDS);
    }

    private final AdbClient.CommandRunner runner;

    /** 音频能力门槛（官方 AudioEncoder 同款：API 30 / Android 11）。 */
    static boolean audioSupported(int sdkInt) {
        return sdkInt >= 30;
    }

    /** server 启动命令（独立静态便于 golden 单测；参数白名单按 v3.3.4 锁定）。 */
    static List<String> serverCommand(String remotePath, String serverVersion,
                                      VideoConfig config, String scidHex,
                                      boolean audioEnabled, boolean tunnelForward) {
        List<String> args = new ArrayList<>();
        args.add("CLASSPATH=" + remotePath + " app_process / com.genymobile.scrcpy.Server "
                + serverVersion);
        args.add("log_level=info");
        if (config.maxSize() > 0) {
            args.add("max_size=" + config.maxSize());
        }
        args.add("video_bit_rate=" + (config.bitRateMbps() * 1_000_000L));
        args.add("max_fps=" + config.fps());
        // GOP 周期参数禁用（2026-12-13 OPPO/MTK 真机）：video_codec_options=
        // i-frame-interval=2 使 MTK 编码器输出全黑帧；录屏 IDR 等待改由
        // TYPE_RESET_VIDEO 重建编码器实现（startRecording，官方 scrcpy 3.3.4 消息）。
        args.add("audio=" + audioEnabled);
        if (audioEnabled) {
            // scrcpy 3.x 默认音频编码为 opus，客户端只有 AAC 解码器
            // → 必须显式请求 aac（真机实锤：Pixel 5 返回 0x6f707573=opus 被拒）
            args.add("audio_codec=aac");
        }
        args.add("scid=" + scidHex);
        args.add("stay_awake=true");
        args.add("show_touches=true");
        // Android 10+ 注册系统剪贴板监听，设备复制即推送 TYPE_CLIPBOARD 设备消息；
        // Android 9 走 COPY/CUT 键注入后 server 回读剪贴板的兜底路径
        args.add("clipboard_autosync=true");
        if (tunnelForward) {
            args.add("tunnel_forward=true");
        }
        return args;
    }

    /**
     * 建立/重建视频通道。MirrorSession 重连循环（stream.stop→start）会多次调用：
     * server 因 EOF 已自杀，本方法重做 push（幂等覆盖）→ reverse → listen →
     * shell 启动 → accept → 握手。
     *
     * <p>健壮性（对齐 QtScrcpy Server 机制）：握手失败自动重启 server 一次
     * （新 scid 全量重跑）；reverse 失败/超时自动降级 forward
     * （tunnel_forward=true，宿主 30×100ms 连接循环，首 socket 1B dummy）。</p>
     */
    VideoChannel establishVideo() throws IOException {
        RuntimeException last = null;
        for (int attempt = 1; attempt <= HANDSHAKE_MAX_ATTEMPTS; attempt++) {
            // scid 清掉最高位：server 用 parseInt(value, 16) 解析，≥0x80000000 的
            // 无符号 hex 会溢出 int 抛 NumberFormatException（真机 Android 9 实锤）
            scidHex = String.format("%08x", new Random().nextInt() & 0x7FFFFFFF);
            try {
                return establishVideoOnce();
            } catch (IOException | RuntimeException e) {
                last = e instanceof RuntimeException re ? re : new RuntimeException(e);
                if (attempt < HANDSHAKE_MAX_ATTEMPTS) {
                    log.warn("handshake attempt {} failed ({}), capturing server output", attempt, e.toString());
                    captureServerOutput();
                    teardownTunnel();
                    closeVideoChannelQuietly();
                }
            }
        }
        throw last;
    }

    /** 失败时前台运行 server 8s 抓真实报错 + jar md5 比对 + logcat 崩溃记录。 */
    private void captureServerOutput() {
        try {
            List<String> cmd = new ArrayList<>(serverCommand("/sdcard/uniscrcpy-server.jar", ScrcpyServerLocator.SERVER_VERSION,
                    config, scidHex, audioEnabled, tunnelForward));
            cmd.add(0, adb.adbPath().toString());
            cmd.add(1, "-s");
            cmd.add(2, serial);
            cmd.add(3, "shell");
            cmd.add(cmd.size() - 1, "2>&1");
            var r = runner.run(cmd, 8);
            log.warn("server process output: exit={} out={}", r.exitCode(),
                    r.output().isBlank() ? "(empty)" : r.output().replace("\n", " | "));
        } catch (RuntimeException ex) {
            log.debug("server output capture failed: {}", ex.toString());
        }
        try {
            String localMd5 = adb.md5sumLocal(serverJar);
            String remoteMd5 = adb.shell(serial, "su -c md5sum /sdcard/uniscrcpy-server.jar", 10)
                    .split("\\s+")[0].trim();
            log.warn("server jar md5: local={} remote={} {}", localMd5, remoteMd5,
                    localMd5.equals(remoteMd5) ? "MATCH" : "MISMATCH!");
        } catch (Exception e) {
            log.debug("md5 check failed: {}", e.toString());
        }
        try {
            var lc = com.uniscrcpy.util.ProcessRunner.run(List.of(adb.adbPath().toString(),
                    "-s", serial, "logcat", "-d", "-t", "400"), 15, java.util.concurrent.TimeUnit.SECONDS);
            for (String line : lc.stdout().split("\n")) {
                String low = line.toLowerCase();
                if (low.contains("scrcpy") || low.contains("app_process") || low.contains("sigabrt")
                        || low.contains("fatal") || low.contains("abort")) {
                    log.warn("logcat: {}", line.trim());
                }
            }
        } catch (RuntimeException e) {
            log.debug("logcat capture failed: {}", e.toString());
        }
    }

    private VideoChannel establishVideoOnce() throws IOException {
        closeVideoChannelQuietly();
        if (scidHex == null) {
            scidHex = String.format("%08x", new Random().nextInt());
        }

        // 推送候选（此 ROM 的 /data/local/tmp 对 shell 创建被 sepolicy 拒绝，
        // /sdcard 走 FUSE+sdcard_rw 通道）：优先 sync 到 /sdcard，逐级回退
        String remotePath = "/sdcard/uniscrcpy-server.jar";
        boolean pushed = adb.push(serial, serverJar, remotePath);
        if (!pushed) {
            remotePath = "/data/local/tmp/uniscrcpy-server-" + scidHex + ".jar";
            pushed = adb.push(serial, serverJar, remotePath);
        }
        if (!pushed) {
            pushed = adb.pushViaShell(serial, serverJar, remotePath);
        }
        if (!pushed) {
            pushed = adb.pushViaSu(serial, serverJar, remotePath);
        }
        if (!pushed) {
            throw new AdapterException("server 推送失败（全部通道）: " + diagnosePush(serial, remotePath));
        }
        log.info("server jar at {}", remotePath);

        // 音频门控：Android 11（API 30）+ 才建音频通道（官方 AudioEncoder 同门槛）
        audioEnabled = adb.sdkInt(serial) >= 30;

        // 拓扑：reverse（默认，adbd 在设备侧监听 localabstract，设备进程连接后
        // 被转发到宿主 tcp:端口，宿主 ServerSocket accept）→ 失败降级 forward
        // （tunnel_forward=true：设备侧 server 监听 localabstract，宿主经 adb forward 主动连接）
        serverSocket = new ServerSocket(0); // 系统分配空闲端口
        serverSocket.setSoTimeout(ACCEPT_TIMEOUT_MS);
        int hostPort = serverSocket.getLocalPort();
        tunnelForward = false;
        if (!adb.reverse(serial, hostPort, "scrcpy_" + scidHex)) {
            // forward 模式由 adb 宿主进程监听 tcp:端口，必须先关闭我们占用的端口，
            // 否则 adb 无法绑定（connect 会连回我们自己的 ServerSocket）
            serverSocket.close();
            tunnelForward = true;
            log.warn("adb reverse failed, falling back to forward mode (port {})", hostPort);
            hostPort = findFreePort();
            if (!adb.forward(serial, hostPort, "scrcpy_" + scidHex)) {
                throw new AdapterException("adb reverse/forward 均失败（设备未授权/已断开）");
            }
        }

        // server 启动：adb shell 阻塞至 server 退出，放 daemon 线程不阻塞本流程；
        // 关闭链路靠 socket EOF 触发 server 自杀（cleanup=true 默认）
        List<String> cmdParts = serverCommand(remotePath, ScrcpyServerLocator.SERVER_VERSION,
                config, scidHex, audioEnabled, tunnelForward);
        StringBuilder cmdSb = new StringBuilder();
        for (String part : cmdParts) {
            if (cmdSb.length() > 0) {
                cmdSb.append(' ');
            }
            cmdSb.append(part);
        }
        final String cmd = cmdSb.toString();
        Thread shellThread = new Thread(() -> adb.shell(serial, cmd, TimeUnit.DAYS.toSeconds(1)),
                "scrcpy-server-proc");
        shellThread.setDaemon(true);
        shellThread.start();

        // 设备端顺序 connect：video → [audio] → control
        boolean dummy = tunnelForward; // forward 模式首连接带 1B dummy；reverse 无
        videoSocket = tunnelForward ? connectForwardLoop(hostPort) : serverSocket.accept();
        videoSocket.setTcpNoDelay(true);
        DataInputStream in = new DataInputStream(new BufferedInputStream(videoSocket.getInputStream()));
        ScrcpyHandshake.Info info = ScrcpyHandshake.read(in, dummy);
        if (!info.isH264()) {
            throw new AdapterException("非 H.264 视频流: 0x" + Integer.toHexString(info.codecId()));
        }
        width = info.width();
        height = info.height();
        // 控制事件坐标空间初始化为当前视频几何（此后由 MirrorSession.frameHook
        // 在旋转/帧尺寸变化时刷新；PositionMapper 要求发送 screenSize == 当前 videoSize）
        videoLandscape = width > height;
        videoW = width;
        videoH = height;

        if (audioEnabled) {
            audioSocket = tunnelForward ? connectForwardLoop(hostPort) : serverSocket.accept();
            audioSocket.setTcpNoDelay(true);
            audioChannel = new ScrcpyAudioChannel(audioSocket);
            audioChannel.start();
        }

        controlSocket = tunnelForward ? connectForwardLoop(hostPort) : serverSocket.accept();
        controlSocket.setTcpNoDelay(true);
        controlWriter = new ControlMessageWriter(controlSocket.getOutputStream());
        startDeviceMessageReader();
        videoChannelOpen = true;
        if (tunnelForward) {
            serverSocket.close(); // forward 模式不再需要监听
        }
        log.info("scrcpy handshake ok: {} ({}x{}) scid={} mode={}", info.deviceName(),
                width, height, scidHex, tunnelForward ? "forward" : "reverse");
        return new VideoChannel(in, info.deviceName(), width, height);
    }

    private static int findFreePort() {
        try (ServerSocket s = new ServerSocket(0)) {
            return s.getLocalPort();
        } catch (IOException e) {
            return 27183 + new Random().nextInt(1000);
        }
    }

    /** push 失败时的设备侧诊断：当前用户、目录权限、实际写入测试（结果进异常消息）。 */
    private String diagnosePush(String sn, String remotePath) {
        var sb = new StringBuilder();
        try {
            sb.append("id=").append(adb.shell(sn, "id", 5).trim()).append(" | ");
            sb.append("tmp权限=").append(adb.shell(sn, "ls -ld /data/local/tmp", 5).trim()).append(" | ");
            String touch = adb.shell(sn, "touch /data/local/tmp/.uniscrcpy-probe 2>&1", 5).trim();
            sb.append("写入测试=").append(touch.isEmpty() ? "OK" : touch).append(" | ");
            adb.shell(sn, "rm -f /data/local/tmp/.uniscrcpy-probe", 5);
            sb.append("磁盘=").append(adb.shell(sn, "df -h /data | tail -1", 5).trim()).append(" | ");
            sb.append("目标文件=").append(adb.shell(sn, "ls -la /sdcard/uniscrcpy-server.jar /data/local/tmp/uniscrcpy-server-* 2>&1", 5).trim()).append(" | ");
            // 逐写入通道探针：定位真正可用的传输方式
            sb.append("stdin-cat=").append(adb.probeStdinWrite(sn,
                    "/data/local/tmp/.uniscrcpy-probe2", "hi".getBytes())).append(" | ");
            String b64 = java.util.Base64.getEncoder().encodeToString("hi".getBytes());
            sb.append("base64写=").append(adb.shell(sn,
                    "echo " + b64 + " | base64 -d > /data/local/tmp/.uniscrcpy-probe3 2>&1; wc -c < /data/local/tmp/.uniscrcpy-probe3 2>&1", 5).trim()).append(" | ");
            sb.append("su=").append(adb.shell(sn, "su -c id 2>&1 | head -1", 5).trim());
        } catch (RuntimeException e) {
            sb.append("诊断失败: ").append(e.getMessage());
        }
        return sb.toString();
    }

    /** forward 模式：宿主主动连接（30×100ms 循环，对齐 QtScrcpy MAX_CONNECT_COUNT）。 */
    private Socket connectForwardLoop(int hostPort) throws IOException {
        IOException last = null;
        for (int i = 0; i < FORWARD_CONNECT_RETRIES; i++) {
            try {
                Socket s = new Socket("127.0.0.1", hostPort);
                s.setTcpNoDelay(true);
                return s;
            } catch (IOException e) {
                last = e;
                try {
                    Thread.sleep(100);
                } catch (InterruptedException ie) {
                    Thread.currentThread().interrupt();
                    throw new IOException("forward connect interrupted", ie);
                }
            }
        }
        throw new IOException("forward connect failed after " + FORWARD_CONNECT_RETRIES + " retries", last);
    }

    private void teardownTunnel() {
        if (scidHex != null) {
            adb.reverseRemove(serial, "scrcpy_" + scidHex);
            adb.forwardRemoveAll(serial);
            // 清理本会话推送的 server jar（壳进程退出亦会自清，此处兜底）+ 全局残留
            adb.shell(serial, "rm -f " + REMOTE_PATH_PREFIX + scidHex + ".jar");
            adb.shell(serial, "rm -f /data/local/tmp/uniscrcpy-server-*.jar");
        }
    }

    void closeVideoChannel() {
        videoChannelOpen = false;
        // 换流即弃旧 config（重开 server 参数集可能不同——旋转后尤其；新流开流
        // 自带 config 重新填充缓存）：防录屏喂入与当前 IDR 不匹配的陈旧参数
        lastConfigPacket = null;
        if (audioChannel != null) {
            audioChannel.stop();
            audioChannel = null;
        }
        try {
            if (videoSocket != null) {
                videoSocket.close();
            }
        } catch (IOException e) {
            log.debug("video socket close failed: {}", e.toString());
        }
        try {
            if (controlSocket != null) {
                controlSocket.close();
            }
        } catch (IOException e) {
            log.debug("control socket close failed: {}", e.toString());
        }
        try {
            if (serverSocket != null) {
                serverSocket.close();
            }
        } catch (IOException e) {
            log.debug("server socket close failed: {}", e.toString());
        }
        deviceMsgReader = null; // 套接字已关，读取线程读到 EOF 自行退出
        videoSocket = null;
        audioSocket = null;
        controlSocket = null;
        serverSocket = null;
        controlWriter = null;
    }

    /** 共享控制消息写出器；video 通道未建立时抛出（调用方都在会话启动后才会触达）。 */
    ControlMessageWriter writer() {
        if (controlWriter == null) {
            throw new AdapterException("control socket 未建立（视频通道尚未握手）");
        }
        return controlWriter;
    }

    private void closeVideoChannelQuietly() {
        closeVideoChannel();
    }

    /** scrcpy 设备消息类型（DeviceMessage.java v3.3.4）。 */
    static final int DEVICE_MSG_TYPE_CLIPBOARD = 0;
    static final int DEVICE_MSG_TYPE_ACK_CLIPBOARD = 1;
    /** 剪贴板内容长度上限（防协议错乱后 OOM）。 */
    static final int CLIPBOARD_MAX_LENGTH = 1 << 20;
    /** 最近一次宿主主动写入设备剪贴板的文本与时间（ms），用于抑制 autosync 回显误提示。 */
    private volatile String lastSentClipboardText;
    private volatile long lastSentClipboardAtMs;
    private static final long CLIPBOARD_ECHO_WINDOW_MS = 1500;

    void noteSentClipboard(String text) {
        lastSentClipboardText = text;
        lastSentClipboardAtMs = System.currentTimeMillis();
    }

    boolean isClipboardEcho(String text) {
        String last = lastSentClipboardText;
        return last != null && last.equals(text)
                && System.currentTimeMillis() - lastSentClipboardAtMs < CLIPBOARD_ECHO_WINDOW_MS;
    }

    /**
     * 启动控制套接字设备消息读取线程：scrcpy server 会在此通道异步推送
     * TYPE_CLIPBOARD（Android 10+ 剪贴板自动同步 / COPY/CUT 注入后回读）与
     * TYPE_ACK_CLIPBOARD。重连时旧线程随旧套接字关闭自然退出。
     */
    private void startDeviceMessageReader() {
        stopDeviceMessageReader();
        Socket sock = controlSocket;
        if (sock == null) {
            return;
        }
        Thread t = new Thread(() -> {
            try (DataInputStream in = new DataInputStream(
                    new BufferedInputStream(sock.getInputStream()))) {
                while (true) {
                    int type = in.readUnsignedByte();
                    if (type == DEVICE_MSG_TYPE_CLIPBOARD) {
                        int len = in.readInt();
                        if (len < 0 || len > CLIPBOARD_MAX_LENGTH) {
                            log.warn("device clipboard length out of range: {}", len);
                            break;
                        }
                        byte[] data = in.readNBytes(len);
                        if (data.length < len) {
                            break;
                        }
                        String text = new String(data, java.nio.charset.StandardCharsets.UTF_8);
                        if (isClipboardEcho(text)) {
                            log.debug("device clipboard echo suppressed ({} chars)", text.length());
                            continue;
                        }
                        var sink = clipboardSink;
                        if (sink != null && !text.isEmpty()) {
                            try {
                                sink.accept(text);
                            } catch (RuntimeException e) {
                                log.warn("clipboard sink failed: {}", e.toString());
                            }
                        }
                    } else if (type == DEVICE_MSG_TYPE_ACK_CLIPBOARD) {
                        // scrcpy 3.x 协议中 ACK sequence 为 8 字节 long（此前误读 4 字节 int 会导致流错位）
                        long seq = in.readLong();
                        log.debug("device clipboard ack seq={}", seq);
                    } else {
                        log.warn("unknown device message type {}, reader stops", type);
                        break; // 未知类型无法重同步
                    }
                }
            } catch (java.io.EOFException | java.net.SocketException e) {
                log.debug("device message reader exit: {}", e.toString());
            } catch (IOException e) {
                log.debug("device message reader error: {}", e.toString());
            }
        }, "scrcpy-device-msg-" + serial);
        t.setDaemon(true);
        deviceMsgReader = t;
        t.start();
    }

    private void stopDeviceMessageReader() {
        Thread t = deviceMsgReader;
        deviceMsgReader = null;
        if (t != null) {
            t.interrupt();
        }
    }

    @Override
    public void setClipboardSink(java.util.function.Consumer<String> sink) {
        this.clipboardSink = sink;
    }

    // ---- DeviceConnection ----

    @Override
    public String serial() {
        return serial;
    }

    @Override
    public Platform platform() {
        return Platform.ANDROID;
    }

    @Override
    public DeviceCaps caps() {
        return DeviceCaps.android(adb.sdkInt(serial));
    }

    @Override
    public StreamProvider video() {
        return new ScrcpyStream(this);
    }

    @Override
    public void requestKeyFrame() {
        // scrcpy 无 IDR 请求消息：Android 持续推流（非按变化推流），看门狗不依赖它。
        // 花屏恢复可发 TYPE_RESET_VIDEO（17），视真机表现接入。
    }

    @Override
    public boolean probeAlive() {
        try {
            long t0 = System.nanoTime();
            String out = adb.shell(serial, "echo ok", 5);
            boolean alive = out.contains("ok");
            log.debug("watchdog probe ok ({}ms)", (System.nanoTime() - t0) / 1_000_000);
            return alive;
        } catch (RuntimeException e) {
            log.warn("watchdog probe failed: {}", e.toString());
            return false;
        }
    }

    @Override
    public ControlChannel control() {
        return new ScrcpyControlChannel();
    }

    @Override
    public TextChannel text() {
        return new ScrcpyTextChannel(this);
    }

    @Override
    public int[] screenSize() {
        return adb.screenSize(serial).orElse(FALLBACK_SCREEN);
    }

    @Override
    public void close() {
        stopRecording();
        closeVideoChannel();
        teardownTunnel();
        // server 进程靠 socket EOF 自行退出（cleanup=true 默认），无需显式 kill
        log.info("scrcpy connection closed: {}", serial);
    }

    // ---- 录屏（Annex B → MP4 封装；旋转时 Mp4Muxer 自动分段，返回最后一段） ----

    @Override
    public synchronized boolean startRecording() {
        if (recordingMuxer != null) {
            return true;
        }
        try {
            Path dir = Path.of(System.getProperty("user.home"), "Movies", "uniscrcpy");
            java.nio.file.Files.createDirectories(dir);
            String ts = new java.text.SimpleDateFormat("yyyyMMdd-HHmmss")
                    .format(new java.util.Date());
            // 文件名带 serial：多设备同秒批量录屏互不覆盖（与截图同教训）
            String tag = serial.replaceAll("[^A-Za-z0-9._-]", "-");
            Path file = dir.resolve("record-" + tag + "-" + ts + ".mp4");
            recordingMuxer = Mp4Muxer.open(file, () -> new int[]{videoW, videoH},
                    config.fps());
            // **IDR 门控**（官方 scrcpy 录屏语义；两阶段真机修复 2026-12-09）：
            // 阶段1「未录取到画面」= SPS/PPS 仅开流发一次、muxer 干等参数集 → 缓存
            // config 解决；阶段2 Pixel 4a 报「文件无法播放」=立即开录从 GOP 中段 P 帧
            // 写起，全文件无 IDR，播放器无法同步（实时流嗅探铁证：12s/173 包 config=1
            // key=1，该编码器 GOP 巨大且 IDR 不带参数）。正确语义：启动后丢弃 IDR 之前
            // 的 P 帧（recordingWaitKey，writeRecording 内放行），等首个关键帧包再开写；
            // 参数集用缓存 config 喂 avcC。IDR 催发用官方 TYPE_RESET_VIDEO（2026-12-13
            // 官方源码核实，scrcpy 3.3.4 起支持）：server 重建编码器 → 立刻重发
            // config+IDR，门控秒级放行（此前的 i-frame-interval 参数会让 OPPO/MTK
            // 编码器出全黑帧，已废弃）。
            recordingWaitKey = true;
            try {
                writer().writeResetVideo();
                log.info("reset video sent (awaiting IDR for recording)");
            } catch (IOException e) {
                log.warn("reset video failed: {}", e.toString());
            }
            log.info("recording started (awaiting IDR): {}", file);
            return true;
        } catch (IOException | RuntimeException e) {
            log.warn("recording start failed: {}", e.toString());
            return false;
        }
    }

    @Override
    public synchronized boolean isRecording() {
        return recordingMuxer != null;
    }

    @Override
    public synchronized Path stopRecording() {
        if (recordingMuxer == null) {
            return null;
        }
        Path last = recordingMuxer.close();
        recordingMuxer = null;
        if (last == null) {
            log.warn("recording stopped with no frames (no SPS/PPS arrived)");
        } else {
            log.info("recording stopped: {}", last);
        }
        return last;
    }

    /**
     * 解码帧几何更新（MirrorSession.frameHook 调用）：控制通道据此把物理坐标
     * 缩放到当前视频空间——旋转后 videoSize 与物理尺寸的映射关系随之变化。
     */
    @Override
    public void updateVideoGeometry(boolean landscape, int videoWidth, int videoHeight) {
        videoLandscape = landscape;
        videoW = videoWidth;
        videoH = videoHeight;
    }

    /**
     * 关闭自适应降采样（与 iOS 一致）。**横屏/拉伸点击失效的根因修复**：
     * 降采样使解码输出尺寸 ≠ 编码尺寸，而注入事件的 screenSize 必须 == server
     * videoSize（编码尺寸），否则被 PositionMapper 丢弃。竖屏窗口够大时 fitOut
     * 不降采样（输出==编码）故正常；横屏/缩小窗口触发降采样→尺寸不等→点击全失效。
     * 关闭后输出恒==编码==server videoSize，横竖屏/任意拉伸坐标一致。
     */
    @Override
    public boolean adaptiveHint() {
        return false;
    }

    /**
     * mapper 基准跟随帧尺寸（折叠屏坐标适配 2026-12-07）：注入空间 == 编码帧空间
     * （server PositionMapper 按 videoSize 直映 display），基准=帧尺寸即坐标自洽，
     * 折叠屏展开/收起切换显示分辨率时基准由 MirrorSession.frameHook/点击自愈同步。
     */
    @Override
    public boolean mapperFollowsFrame() {
        return true;
    }

    /**
     * 流内最近一次 config 包（SPS/PPS，帧循环更新；换流清空）——录屏中途启动立即
     * 喂入 muxer（「未录取到画面」修复，startRecording 注释含完整根因）。
     */
    private volatile byte[] lastConfigPacket;
    private volatile long lastConfigPtsAndFlags;
    /** scrcpy 帧 meta 的 config 标志位（与 ScrcpyStream.PACKET_FLAG_CONFIG 同源）。 */
    private static final long PACKET_FLAG_CONFIG = 1L << 63;

    /** 录屏启动后等待首个 IDR（true=丢弃 P 帧门控中），IDR 到达放行。 */
    private volatile boolean recordingWaitKey;

    /** 帧封装（ScrcpyStream 帧循环调用；config 与帧都送 muxer，Annex B + scrcpy meta）。 */
    void writeRecording(byte[] annexB, long ptsAndFlags) {
        if ((ptsAndFlags & PACKET_FLAG_CONFIG) != 0) {
            // config 仅开流一次（催帧 IDR 依设备可能不带参数）——缓存供后启动的录屏
            lastConfigPtsAndFlags = ptsAndFlags;
            lastConfigPacket = annexB.clone();
        }
        Mp4Muxer muxer = recordingMuxer;
        if (muxer == null) {
            return;
        }
        try {
            if (recordingWaitKey) {
                // IDR 门控（startRecording 注释含完整两阶段根因）：录屏启动后的
                // GOP 中段 P 帧全部丢弃——文件必须以关键帧开头，播放器才能同步
                if ((ptsAndFlags & Mp4Muxer.FLAG_KEY_FRAME) == 0) {
                    return;
                }
                recordingWaitKey = false;
                // 先喂缓存的参数集（开流写 avcC），再写本 IDR。设备 IDR 自带 inband
                // 参数时此处双喂同内容，sameParams 判断吸收，无副作用
                byte[] cfg = lastConfigPacket;
                if (cfg != null) {
                    muxer.writePacket(cfg, lastConfigPtsAndFlags);
                }
            }
            muxer.writePacket(annexB, ptsAndFlags);
        } catch (RuntimeException e) {
            log.warn("recording write failed: {}", e.toString());
        }
    }

    boolean isVideoChannelOpen() {
        return videoChannelOpen;
    }

    /** 握手结果（帧读入口 + 设备信息）。 */
    record VideoChannel(DataInputStream input, String deviceName, int width, int height) {
    }

    /**
     * ControlChannel 的 scrcpy 实现：语义动作 → 二进制控制消息。
     * 坐标为当前视频（编码帧）空间坐标（mapperFollowsFrame，折叠屏适配 2026-12-07）。
     * 写操作由 {@link ControlMessageWriter} 内部锁串行化。
     */
    private final class ScrcpyControlChannel implements ControlChannel {

        private ControlMessageWriter writer() {
            return ScrcpyConnection.this.writer();
        }

        private void key(int action, int keycode, int metaState) {
            try {
                writer().writeInjectKeycode(action, keycode, 0, metaState);
                log.debug("INJECT_KEYCODE action={} code={} meta={}", action, keycode, metaState);
            } catch (IOException e) {
                throw new RuntimeException("key inject failed: " + e.getMessage(), e);
            }
        }

        /**
         * 折叠屏坐标适配（2026-12-07）：mapper 基准跟随帧尺寸（mapperFollowsFrame=true），
         * mapper 输出即视频（编码）坐标，直接注入；事件 screenSize=videoW/H（==帧尺寸，
         * adaptiveHint=false 保证输出==编码==server videoSize）。与官方 scrcpy 桌面端
         * 「view→视频坐标直注」同语义；server 端 PositionMapper 按 videoSize 直映 display。
         * 旋转用系统级 settings 旋转（见 setRotationHorizontal）——注入与 display
         * 旋转天然一致，无虚拟旋转的注入丢弃问题。
         */

        /** adb shell 执行（旋转 settings 写入等；失败仅日志——旋转失败不影响流）。 */
        private void adbShell(String cmd) {
            try {
                adb.shell(serial, cmd, 10);
            } catch (Exception e) {
                log.warn("adb shell [{}] failed: {}", cmd, e.toString());
            }
        }

        private void tap(int action, int x, int y, int pressure, int buttons) {
            try {
                writer().writeInjectTouch(action, AndroidKeycodes.POINTER_ID_GENERIC,
                        x, y, videoW, videoH, pressure, AndroidKeycodes.BUTTON_PRIMARY, buttons);
            } catch (IOException e) {
                throw new RuntimeException("touch inject failed: " + e.getMessage(), e);
            }
        }

        @Override
        public void touchDown(int x, int y) {
            tap(AndroidKeycodes.ACTION_DOWN, x, y, AndroidKeycodes.PRESSURE_FULL,
                    AndroidKeycodes.BUTTON_PRIMARY);
        }

        @Override
        public void touchMove(int x, int y) {
            tap(AndroidKeycodes.ACTION_MOVE, x, y, AndroidKeycodes.PRESSURE_FULL,
                    AndroidKeycodes.BUTTON_PRIMARY);
        }

        @Override
        public void touchUp(int x, int y) {
            tap(AndroidKeycodes.ACTION_UP, x, y, 0, 0);
        }

        @Override
        public void mouseDown(String button, int x, int y) {
            // scrcpy 官方惯例：右键=返回、中键=主页
            if (ScrcpyProtocol.MOUSE_RIGHT.equals(button)) {
                keyBack();
                return;
            }
            if (ScrcpyProtocol.MOUSE_MIDDLE.equals(button)) {
                keyHome();
                return;
            }
            tap(AndroidKeycodes.ACTION_DOWN, x, y, AndroidKeycodes.PRESSURE_FULL,
                    AndroidKeycodes.BUTTON_PRIMARY);
        }

        @Override
        public void mouseMove(String button, int x, int y) {
            // 按住态移动：ACTION_MOVE + buttons=PRIMARY
            tap(AndroidKeycodes.ACTION_MOVE, x, y, AndroidKeycodes.PRESSURE_FULL,
                    AndroidKeycodes.BUTTON_PRIMARY);
        }

        @Override
        public void mouseUp(String button, int x, int y) {
            tap(AndroidKeycodes.ACTION_UP, x, y, 0, 0);
        }

        @Override
        public void mouseWheelUp(int x, int y) {
            scroll(x, y, 1);
        }

        @Override
        public void mouseWheelDown(int x, int y) {
            scroll(x, y, -1);
        }

        private void scroll(int x, int y, int dir) {
            try {
                // i16 fixed-point：[-16,16] 全量 → 编码值 = dir * 32767 / 16
                int v = (int) Math.round((double) dir * 32767 / 16);
                // mapper 基准=帧尺寸（mapperFollowsFrame）：坐标即视频空间，直接注入
                writer().writeInjectScroll(x, y, videoW, videoH, 0, v, 0);
            } catch (IOException e) {
                throw new RuntimeException("scroll inject failed: " + e.getMessage(), e);
            }
        }

        @Override
        public void mouseWheelStop(int x, int y) {
            // scrcpy 滚轮无 stop 语义（每次滚动独立事件），no-op
        }

        @Override
        public void keyCopy() {
            // server 收到 COPY 键注入后回读设备剪贴板并推送 TYPE_CLIPBOARD
            tapKey(AndroidKeycodes.AKEYCODE_COPY, 0);
        }

        @Override
        public void keyCut() {
            tapKey(AndroidKeycodes.AKEYCODE_CUT, 0);
        }

        @Override
        public void keyHome() {
            tapKey(AndroidKeycodes.AKEYCODE_HOME, 0);
        }

        @Override
        public void keyBack() {
            tapKey(AndroidKeycodes.AKEYCODE_BACK, 0);
        }

        @Override
        public void keyRecentTasks() {
            tapKey(AndroidKeycodes.AKEYCODE_APP_SWITCH, 0);
        }

        @Override
        public void keyPower() {
            tapKey(AndroidKeycodes.AKEYCODE_POWER, 0);
        }

        @Override
        public void keyVolumeUp() {
            tapKey(AndroidKeycodes.AKEYCODE_VOLUME_UP, 0);
        }

        @Override
        public void keyVolumeDown() {
            tapKey(AndroidKeycodes.AKEYCODE_VOLUME_DOWN, 0);
        }

        @Override
        public void keyEnter() {
            tapKey(AndroidKeycodes.AKEYCODE_ENTER, 0);
        }

        @Override
        public void keyBackspace() {
            tapKey(AndroidKeycodes.AKEYCODE_DEL, 0);
        }

        @Override
        public void keyTab() {
            tapKey(AndroidKeycodes.AKEYCODE_TAB, 0);
        }

        @Override
        public void keyEscape() {
            tapKey(AndroidKeycodes.AKEYCODE_ESCAPE, 0);
        }

        @Override
        public void keyDpadUp() {
            tapKey(AndroidKeycodes.AKEYCODE_DPAD_UP, 0);
        }

        @Override
        public void keyDpadDown() {
            tapKey(AndroidKeycodes.AKEYCODE_DPAD_DOWN, 0);
        }

        @Override
        public void keyDpadLeft() {
            tapKey(AndroidKeycodes.AKEYCODE_DPAD_LEFT, 0);
        }

        @Override
        public void keyDpadRight() {
            tapKey(AndroidKeycodes.AKEYCODE_DPAD_RIGHT, 0);
        }

        private void tapKey(int keycode, int metaState) {
            key(AndroidKeycodes.ACTION_DOWN, keycode, metaState);
            key(AndroidKeycodes.ACTION_UP, keycode, metaState);
        }

        @Override
        public void setDisplayPower(boolean on) {
            try {
                writer().writeSetDisplayPower(on);
            } catch (IOException e) {
                throw new RuntimeException("set display power failed: " + e.getMessage(), e);
            }
        }

        @Override
        public void setRotationHorizontal() {
            // 系统级旋转（settings user_rotation）——**不采用 scrcpy TYPE_ROTATE_DEVICE
            // 虚拟旋转**：探针实锤（RotateTouchProbe 差分）虚拟旋转状态下触摸注入被
            // 系统/server 丢弃（NO_DIFF），且方向锁定也拦不住系统级旋转。
            adbShell("settings put system accelerometer_rotation 0");
            adbShell("settings put system user_rotation 1");
        }

        @Override
        public void setRotationVertical() {
            adbShell("settings put system accelerometer_rotation 0");
            adbShell("settings put system user_rotation 0");
        }

        @Override
        public boolean typeKeyChar(char c) {
            Integer keycode = AndroidKeycodes.keyCodeFor(c);
            if (keycode == null) {
                return false;
            }
            int meta = AndroidKeycodes.needsShift(c) ? AndroidKeycodes.META_SHIFT_ON : 0;
            tapKey(keycode, meta);
            return true;
        }
    }
}
