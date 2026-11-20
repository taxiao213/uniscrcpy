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

    @Override
    public void close() {
        bridge.close();
    }
}
