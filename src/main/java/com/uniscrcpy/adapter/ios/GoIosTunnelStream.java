package com.uniscrcpy.adapter.ios;

import com.uniscrcpy.adapter.FrameSink;
import com.uniscrcpy.adapter.StreamProvider;
import com.uniscrcpy.util.ProcessRunner;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * iOS 27+ / macOS 27 真实镜像流：go-ios Instruments.screenshotr 实时 MJPEG。
 *
 * <p>macOS 27 上 AppleMobileDevice.kext 永久 claim USB bulk 接口（code -3/-99），
 * 传统 QuickTime 协议路径走不通。go-ios 通过 Lockdown Tunnel 绕过 usbmuxd，
 * 内部连接 {@code com.apple.instruments.screenshotr} DTX 服务推实时 MJPEG，
 * 再挂一个本地 HTTP multipart/x-mixed-replace server（boundary=--BoundaryString）。</p>
 *
 * <p>start() 幂等：每次 start 全量重建 tunnel + screenshotr，与 MirrorSession 断流重连兼容。</p>
 *
 * @Author: taxiao
 * Github: https://github.com/taxiao213
 */
public final class GoIosTunnelStream implements StreamProvider {

    private static final Logger log = LoggerFactory.getLogger(GoIosTunnelStream.class);

    /** MJPEG boundary，由 go-ios screenshotr 硬编码。 */
    static final byte[] BOUNDARY = "--BoundaryString".getBytes(StandardCharsets.US_ASCII);

    /** HTTP server 端口，由 go-ios screenshotr 硬编码（--stream 参数被忽略）。 */
    static final int HTTP_PORT = 3333;

    private final String udid;
    private final Path goIosBin;
    private final int mjpegHttpTimeoutMs;

    private volatile boolean running;
    private Process tunnelProcess;
    private Process screenshotProcess;
    private Thread readerThread;

    public GoIosTunnelStream(String udid, Path goIosBin) {
        this(udid, goIosBin, 15_000);
    }

    /** 默认构造：go-ios 二进制走 {@link GoIosLocator} 自动定位。 */
    public GoIosTunnelStream(String udid) {
        this(udid, GoIosLocator.locate(), 15_000);
    }

    public GoIosTunnelStream(String udid, Path goIosBin, int mjpegHttpTimeoutMs) {
        this.udid = udid;
        this.goIosBin = goIosBin;
        this.mjpegHttpTimeoutMs = mjpegHttpTimeoutMs;
    }

    @Override
    public synchronized void start(FrameSink sink) {
        if (running) return;
        running = true;
        readerThread = new Thread(() -> runLoop(sink), "ios-mjpeg-" + udid);
        readerThread.setDaemon(true);
        readerThread.start();
    }

    @Override
    public synchronized void stop() {
        running = false;
        destroyProcess(screenshotProcess);
        screenshotProcess = null;
        destroyProcess(tunnelProcess);
        tunnelProcess = null;
        if (readerThread != null) {
            readerThread.interrupt();
            readerThread = null;
        }
    }

    @Override
    public boolean isRunning() {
        return running;
    }

    // ---- 进程启动 ----

    private static void destroyProcess(Process p) {
        if (p == null) return;
        p.destroy();
        try {
            if (!p.waitFor(1, TimeUnit.SECONDS)) p.destroyForcibly();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            p.destroyForcibly();
        }
    }

    private boolean startTunnel() {
        // 先清旧 tunnel 进程（否则端口 60105 会被残留进程占 → bind: address already in use）
        try {
            ProcessRunner.run(java.util.List.of("pkill", "-9", "-f", "go-ios.*tunnel.*start"), 2, java.util.concurrent.TimeUnit.SECONDS);
            Thread.sleep(500);
        } catch (Exception ignored) {}

        try {
            java.util.List<String> cmd = new java.util.ArrayList<>();
            cmd.add(goIosBin.toString());
            cmd.add("tunnel");
            cmd.add("start");
            cmd.add("--userspace");
            if (udid != null && !udid.isBlank()) cmd.add("--udid=" + udid);

            ProcessBuilder pb = new ProcessBuilder(cmd);
            pb.environment().put("ENABLE_GO_IOS_AGENT", "user");
            pb.redirectErrorStream(true);
            tunnelProcess = pb.start();
            // 读前 N 行让 tunnel negotiated
            BufferedReader br = new BufferedReader(new InputStreamReader(tunnelProcess.getInputStream()));
            AtomicBoolean negotiated = new AtomicBoolean(false);
            Thread t = new Thread(() -> {
                String line;
                try {
                    while ((line = br.readLine()) != null) {
                        if (line.contains("userspace tunnel negotiated")) {
                            negotiated.set(true);
                        }
                    }
                } catch (IOException ignored) {}
            });
            t.setDaemon(true);
            t.start();

            long deadline = System.currentTimeMillis() + 15_000;
            while (!negotiated.get() && System.currentTimeMillis() < deadline) {
                if (!tunnelProcess.isAlive()) {
                    log.error("go-ios tunnel exited prematurely (exit={})", tunnelProcess.exitValue());
                    return false;
                }
                Thread.sleep(200);
            }
            if (!negotiated.get()) {
                log.error("go-ios tunnel 协商超时（>15s）");
                return false;
            }
            log.info("✅ userspace tunnel negotiated");
            return true;
        } catch (Exception e) {
            log.error("tunnel start 失败: {}", e.getMessage());
            return false;
        }
    }

    private boolean startScreenshot() {
        try {
            java.util.List<String> cmd = new java.util.ArrayList<>();
            cmd.add(goIosBin.toString());
            if (udid != null && !udid.isBlank()) {
                cmd.add("--udid");
                cmd.add(udid);
            }
            cmd.add("screenshot");
            cmd.add("--stream");

            ProcessBuilder pb = new ProcessBuilder(cmd);
            pb.redirectErrorStream(true);
            screenshotProcess = pb.start();

            // 等 :3333 端口监听
            long deadline = System.currentTimeMillis() + 10_000;
            while (System.currentTimeMillis() < deadline) {
                if (!screenshotProcess.isAlive()) {
                    log.error("screenshot --stream 进程提前退出");
                    return false;
                }
                try (Socket s = new Socket()) {
                    s.connect(new InetSocketAddress("127.0.0.1", HTTP_PORT), 300);
                    log.info("✅ MJPEG HTTP server on :{}", HTTP_PORT);
                    return true;
                } catch (IOException ignored) {
                    Thread.sleep(300);
                }
            }
            log.error("MJPEG server :{} 未监听（>10s）", HTTP_PORT);
            return false;
        } catch (Exception e) {
            log.error("screenshot start 失败: {}", e.getMessage());
            return false;
        }
    }

    // ---- MJPEG 读取 ----

    private void runLoop(FrameSink sink) {
        try {
            if (!startTunnel()) {
                sink.onStreamError(new IOException("go-ios tunnel 启动失败"));
                return;
            }
            if (!startScreenshot()) {
                sink.onStreamError(new IOException("screenshot --stream 启动失败"));
                return;
            }

            // 连接 MJPEG HTTP
            URL url = new URL("http://127.0.0.1:" + HTTP_PORT + "/");
            HttpURLConnection conn = (HttpURLConnection) url.openConnection();
            conn.setConnectTimeout(3_000);
            conn.setReadTimeout(mjpegHttpTimeoutMs);
            conn.setRequestMethod("GET");
            conn.connect();

            int code = conn.getResponseCode();
            if (code != 200) {
                sink.onStreamError(new IOException("MJPEG HTTP " + code));
                return;
            }

            sink.onStreamReady();
            log.info("📺 go-ios MJPEG stream started");

            try (InputStream in = conn.getInputStream()) {
                mjpegReadLoop(in, sink, () -> running);
            }
        } catch (IOException e) {
            if (running) {
                log.warn("MJPEG stream error: {}", e.toString());
                sink.onStreamError(e);
            }
        } finally {
            if (running) {
                sink.onStreamEnded();
            }
            running = false;
            destroyProcess(screenshotProcess);
            destroyProcess(tunnelProcess);
        }
    }

    /**
     * MJPEG multipart/x-mixed-replace 解析循环。
     * 格式：--BoundaryString\r\nContent-type: image/jpg\r\nContent-Length: N\r\n\r\n<JPEG>\r\n
     */
    static void mjpegReadLoop(InputStream in, FrameSink sink, java.util.function.BooleanSupplier running) throws IOException {
        byte[] buf = new byte[1024 * 1024];
        int total = 0;

        // 先读足够数据定位第一个 boundary
        while (running.getAsBoolean() && total < 4096) {
            int n = in.read(buf, total, buf.length - total);
            if (n < 0) break;
            total += n;
            if (findBoundary(buf, 0, total, BOUNDARY) >= 0) break;
        }

        int pos = 0;
        while (running.getAsBoolean()) {
            // 保证有足够数据
            while (total - pos < 8192 && running.getAsBoolean()) {
                if (total >= buf.length) {
                    // 缓冲满，找最后一个 boundary，把尾部移到头部
                    int lastBnd = findBoundary(buf, 0, total - BOUNDARY.length, BOUNDARY);
                    if (lastBnd < 0) {
                        pos = total = 0;
                    } else {
                        int keep = total - lastBnd;
                        System.arraycopy(buf, lastBnd, buf, 0, keep);
                        pos = 0;
                        total = keep;
                    }
                }
                int n = in.read(buf, total, buf.length - total);
                if (n < 0) return;
                total += n;
            }

            // 找 boundary
            int bi = findBoundary(buf, pos, total, BOUNDARY);
            if (bi < 0) { pos = Math.max(0, total - BOUNDARY.length); continue; }
            pos = bi + BOUNDARY.length;
            if (pos + 1 < total && buf[pos] == '\r') pos += 2;

            // 找 \r\n\r\n 结束 header
            int headerEnd = findBytes(buf, pos, total, new byte[]{'\r', '\n', '\r', '\n'});
            if (headerEnd < 0) { pos = bi + BOUNDARY.length; continue; }

            // 解析 Content-Length
            int jpegSize = -1;
            int headerLimit = headerEnd - pos;
            String header = new String(buf, pos, headerLimit, StandardCharsets.US_ASCII);
            for (String line : header.split("\r\n")) {
                if (line.toLowerCase().startsWith("content-length:")) {
                    try {
                        jpegSize = Integer.parseInt(line.substring(line.indexOf(':') + 1).trim());
                    } catch (NumberFormatException ignored) {}
                }
            }

            if (jpegSize > 0) {
                int jpegStart = headerEnd + 4;
                if (jpegStart + jpegSize > total) {
                    // 数据不够，把 boundary 前的丢掉
                    pos = bi + BOUNDARY.length;
                    continue;
                }
                // 验证 FFD8 FFD9
                if (buf[jpegStart] == (byte) 0xFF && buf[jpegStart + 1] == (byte) 0xD8
                        && buf[jpegStart + jpegSize - 2] == (byte) 0xFF
                        && buf[jpegStart + jpegSize - 1] == (byte) 0xD9) {
                    byte[] frame = new byte[jpegSize];
                    System.arraycopy(buf, jpegStart, frame, 0, jpegSize);
                    sink.onJpegFrame(frame);
                }
                pos = jpegStart + jpegSize + 2; // 跳过 JPEG + trailing \r\n
            } else {
                pos = headerEnd + 4;
            }
        }
    }

    static int findBoundary(byte[] hay, int from, int len, byte[] needle) {
        return findBytes(hay, from, len, needle);
    }

    static int findBytes(byte[] hay, int from, int len, byte[] needle) {
        outer:
        for (int i = from; i <= len - needle.length; i++) {
            for (int j = 0; j < needle.length; j++) {
                if (hay[i + j] != needle[j]) continue outer;
            }
            return i;
        }
        return -1;
    }
}
