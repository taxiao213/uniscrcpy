package com.uniscrcpy.adapter.harmony;

import com.uniscrcpy.adapter.FrameSink;
import com.uniscrcpy.adapter.StreamProvider;
import com.uniscrcpy.util.ProcessRunner;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.TimeUnit;

/**
 * 鸿蒙 PC（2in1 / HarmonyOS 7.0+）截图式视频流。
 *
 * <p>背景：hosScrcpy 的设备端投屏库（libscrcpy_server_unix_6.x）在 HarmonyOS 7.0 上
 * 因 Rosen DisplayManager 的 ABI 变更（{@code SetVirtualScreenSecurityExemption} 符号缺失）
 * 无法 dlopen，实时 H.264 通道不可用。此实现改用系统自带的
 * {@code snapshot_display -f} 截图 + {@code hdc file recv} 拉取，产出一张张完整 JPEG，
 * 交给 {@link FrameSink#onJpegFrame(byte[])}（DecoderPump 已有 ImageIO 解码路径）。</p>
 *
 * <p>限制：约 1~2 fps，仅用于“看得见、能操作”的降级预览，不是真正的实时投屏。
 * 一旦设备端投屏库支持 7.0，应优先走 {@link HarmonyConnection}（H.264）。</p>
 *
 * @Author: taxiao
 * Github: https://github.com/taxiao213
 */
public final class ScreenshotStream implements StreamProvider {

    private static final Logger log = LoggerFactory.getLogger(ScreenshotStream.class);
    /** 两次抓屏之间的最小间隔，避免把设备 hdc 打满。 */
    private static final long MIN_INTERVAL_MS = 100;
    /** 连续失败多少次后判定流断开。 */
    private static final int MAX_CONSECUTIVE_FAILURES = 5;

    private final String sn;
    private final HdcClient hdc;
    private final String remotePath;
    private final String localName = "shot.jpeg";

    private volatile boolean running;
    private Thread worker;
    private Path tempDir;

    public ScreenshotStream(String sn, HdcClient hdc) {
        this.sn = sn;
        this.hdc = hdc;
        String safe = sn == null ? "dev" : sn.replaceAll("[^A-Za-z0-9._-]", "_");
        this.remotePath = "/data/local/tmp/.uniscrcpy_" + safe + ".jpeg";
    }

    @Override
    public synchronized void start(FrameSink sink) {
        if (running) {
            throw new IllegalStateException("screenshot stream already running");
        }
        try {
            tempDir = Files.createTempDirectory("uniscrcpy-pc-");
        } catch (IOException e) {
            throw new IllegalStateException("创建截图临时目录失败: " + e, e);
        }
        running = true;
        worker = new Thread(() -> loop(sink), "harmony-pc-screenshot-" + sn);
        worker.setDaemon(true);
        worker.start();
        log.info("screenshot stream started for {} (remote={})", sn, remotePath);
    }

    private void loop(FrameSink sink) {
        sink.onStreamReady();
        int failures = 0;
        while (running) {
            long t0 = System.currentTimeMillis();
            try {
                byte[] jpeg = captureOnce();
                if (jpeg == null || jpeg.length == 0) {
                    throw new IOException("empty screenshot");
                }
                failures = 0;
                sink.onJpegFrame(jpeg);
            } catch (Exception e) {
                failures++;
                log.warn("screenshot capture failed ({}/{}): {}", failures,
                        MAX_CONSECUTIVE_FAILURES, e.toString());
                if (failures >= MAX_CONSECUTIVE_FAILURES) {
                    if (running) {
                        running = false;
                        sink.onStreamError(e);
                    }
                    break;
                }
            }
            long elapsed = System.currentTimeMillis() - t0;
            if (elapsed < MIN_INTERVAL_MS) {
                sleep(MIN_INTERVAL_MS - elapsed);
            }
        }
        log.info("screenshot loop ended for {}", sn);
    }

    /** 抓一张：设备端 snapshot_display 落盘 → hdc file recv 拉到临时目录 → 读字节。 */
    private byte[] captureOnce() throws IOException {
        ProcessRunner.Result shot = hdc.shellResult(sn, "snapshot_display -f " + remotePath, 10);
        if (!shot.ok()) {
            throw new IOException("snapshot_display failed: " + shot.output().trim());
        }
        ProcessRunner.Result recv = ProcessRunner.run(
                List.of(hdc.hdcPath().toString(), "-t", sn, "file", "recv", remotePath, localName),
                15, TimeUnit.SECONDS, tempDir.toFile());
        if (!recv.ok()) {
            throw new IOException("file recv failed: " + recv.output().trim());
        }
        Path local = tempDir.resolve(localName);
        if (!Files.isRegularFile(local)) {
            throw new IOException("local screenshot missing: " + local);
        }
        byte[] bytes = Files.readAllBytes(local);
        Files.deleteIfExists(local);
        return bytes;
    }

    private static void sleep(long ms) {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    @Override
    public synchronized void stop() {
        running = false;
        if (worker != null) {
            worker.interrupt();
            try {
                worker.join(1500);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            worker = null;
        }
        // 清理设备端临时文件（尽力而为）
        try {
            hdc.shell(sn, "rm -f " + remotePath, 5);
        } catch (RuntimeException ignored) {
            // 设备已断开时忽略
        }
        if (tempDir != null) {
            try {
                Files.deleteIfExists(tempDir.resolve(localName));
                Files.deleteIfExists(tempDir);
            } catch (IOException ignored) {
                // 临时文件清理失败不影响
            }
            tempDir = null;
        }
        log.info("screenshot stream stopped for {}", sn);
    }

    @Override
    public boolean isRunning() {
        return running;
    }
}
