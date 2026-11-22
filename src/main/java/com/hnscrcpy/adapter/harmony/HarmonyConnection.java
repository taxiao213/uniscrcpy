package com.hnscrcpy.adapter.harmony;

import com.hnscrcpy.adapter.AdapterException;
import com.hnscrcpy.adapter.ControlChannel;
import com.hnscrcpy.adapter.DeviceCaps;
import com.hnscrcpy.adapter.DeviceConnection;
import com.hnscrcpy.adapter.Platform;
import com.hnscrcpy.adapter.StreamProvider;
import com.hnscrcpy.adapter.TextChannel;
import com.hnscrcpy.adapter.VideoConfig;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.nio.file.Path;

/**
 * HarmonyOS 会话连接：把 hosScrcpy 桥 + gRPC 流 + uitest/uinput 控制 + hdc 探活
 * 打包成统一的 {@link DeviceConnection}。装配逻辑原样取自 MirrorSession 构造器
 * （M1 收编，零逻辑改动）；设备侧细节见 docs/HOS_SCRCPY_PROTOCOL.md。
 *
 * @Author: taxiao
 * WeChat：他晓
 * Github: https://github.com/taxiao213
 */
public final class HarmonyConnection implements DeviceConnection {

    private static final Logger log = LoggerFactory.getLogger(HarmonyConnection.class);
    /** hdc screenSize 不可得时的兜底分辨率（原 MirrorSession 常量）。 */
    private static final int[] FALLBACK_SCREEN = {1080, 2400};

    private final HosScrcpyBridge bridge;
    private final HosScrcpyStream stream;
    private final DeviceController controller;
    private final TextInjector textInjector;
    private final int[] screenSize;
    private final String serial;
    /** 粘贴板轮询器（设备 → 宿主剪贴板；hosScrcpy 1.0.20 无剪贴板 API，shell 兜底）。 */
    private java.util.concurrent.ScheduledExecutorService clipboardPoller;
    private volatile String lastClipboardHash = "";

    HarmonyConnection(String sn, VideoConfig config) {
        Path jar = HosScrcpyLocator.locate()
                .orElseThrow(() -> new AdapterException(HosScrcpyLocator.guidance()));
        Path hdcPath = HdcLocator.locate();
        this.bridge = HosScrcpyBridge.open(jar, sn, hdcPath.toString(), config);
        this.stream = new HosScrcpyStream(bridge, sn);
        HdcClient hdc = new HdcClient(hdcPath);
        this.controller = new DeviceController(bridge, hdc, sn);
        this.textInjector = new TextInjector(
                new DeviceShell(
                        (cmd, timeout) -> bridge.executeShellCommand(cmd, timeout), hdc, sn), sn);
        this.screenSize = hdc.screenSize(sn).orElse(FALLBACK_SCREEN);
        this.serial = sn;
    }

    @Override
    public String serial() {
        return serial;
    }

    @Override
    public Platform platform() {
        return Platform.HARMONY;
    }

    @Override
    public DeviceCaps caps() {
        return DeviceCaps.harmony();
    }

    @Override
    public StreamProvider video() {
        return stream;
    }

    @Override
    public void requestKeyFrame() {
        stream.requestIDRFrame();
    }

    @Override
    public boolean probeAlive() {
        try {
            long t0 = System.nanoTime();
            bridge.executeShellCommand("param get const.product.name", 5);
            log.debug("watchdog probe ok ({}ms)", (System.nanoTime() - t0) / 1_000_000);
            return true;
        } catch (RuntimeException e) {
            log.warn("watchdog probe failed: {}", e.toString());
            return false;
        }
    }

    @Override
    public ControlChannel control() {
        return controller;
    }

    @Override
    public TextChannel text() {
        return textInjector;
    }

    @Override
    public int[] screenSize() {
        return screenSize;
    }

    /**
     * 设备 → 宿主剪贴板（轮询兜底）：hosScrcpy 1.0.20-beta 无剪贴板 API，
     * 也没有剪贴板变更事件 → 借 {@code executeShellCommand} 读系统粘贴板服务，
     * 每 2s 比对内容变化推送。hidumper 输出格式待鸿蒙真机标定——解析不出文本时
     * 静默降级（不会误推垃圾）；标定后调 {@link HarmonyClipboard#parsePasteboardText}。
     */
    @Override
    public void setClipboardSink(java.util.function.Consumer<String> sink) {
        stopClipboardPoller();
        if (sink == null) {
            return;
        }
        lastClipboardHash = "";
        clipboardPoller = java.util.concurrent.Executors.newSingleThreadScheduledExecutor(r -> {
            Thread t = new Thread(r, "harmony-clipboard-" + serial);
            t.setDaemon(true);
            return t;
        });
        clipboardPoller.scheduleWithFixedDelay(() -> {
            try {
                String dump = bridge.executeShellCommand(
                        HarmonyClipboard.DUMP_COMMAND, 5);
                String text = HarmonyClipboard.parsePasteboardText(dump);
                if (text == null || text.isEmpty()) {
                    return;
                }
                String hash = Integer.toHexString(text.hashCode()) + ":" + text.length();
                if (hash.equals(lastClipboardHash)) {
                    return;
                }
                lastClipboardHash = hash;
                log.info("device clipboard changed ({} chars)", text.length());
                sink.accept(text);
            } catch (RuntimeException e) {
                log.debug("clipboard poll failed: {}", e.toString());
            }
        }, 1, 2, java.util.concurrent.TimeUnit.SECONDS);
    }

    private void stopClipboardPoller() {
        if (clipboardPoller != null) {
            clipboardPoller.shutdownNow();
            clipboardPoller = null;
        }
    }

    @Override
    public void close() {
        stopClipboardPoller();
        bridge.close();
    }
}
