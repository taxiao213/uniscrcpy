package com.uniscrcpy.adapter.harmony;

import com.uniscrcpy.adapter.ControlChannel;
import com.uniscrcpy.adapter.DeviceCaps;
import com.uniscrcpy.adapter.DeviceConnection;
import com.uniscrcpy.adapter.Platform;
import com.uniscrcpy.adapter.StreamProvider;
import com.uniscrcpy.adapter.TextChannel;
import com.uniscrcpy.adapter.VideoConfig;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * 鸿蒙 PC（2in1 / HarmonyOS 7.0+）会话连接。
 *
 * <p>当前 hosScrcpy 设备端投屏库在 7.0 上 ABI 不兼容，故本连接采用
 * <b>截图轮询</b> 视频通道（{@link ScreenshotStream}）+ {@code uitest uiInput}
 * 控制/文本通道，实现“能在 Windows 上看到并操作鸿蒙 PC”的降级能力。</p>
 *
 * <p>能力：视频≈1~2fps、触摸（点击/滑动）、Home/Back/Power、文本输入；
 * 无音频/录屏/剪贴板/旋转。待设备端投屏库支持 7.0 后应改回
 * {@link HarmonyConnection}（H.264 实时）。</p>
 *
 * @Author: taxiao
 * Github: https://github.com/taxiao213
 */
public final class HarmonyPcConnection implements DeviceConnection {

    private static final Logger log = LoggerFactory.getLogger(HarmonyPcConnection.class);
    private static final int[] FALLBACK_SCREEN = {1920, 1080};

    private final String serial;
    private final HdcClient hdc;
    private final ScreenshotStream stream;
    private final ControlChannel control;
    private final TextChannel text;
    private final int[] screenSize;

    public HarmonyPcConnection(String sn, VideoConfig config) {
        this.serial = sn;
        this.hdc = new HdcClient();
        this.screenSize = hdc.screenSize(sn).orElse(FALLBACK_SCREEN);
        this.stream = new ScreenshotStream(sn, hdc);
        this.control = new PcUiTestControl(hdc, sn);
        this.text = new TextInjector(hdc, sn);
        log.info("HarmonyOS PC connection (screenshot mode) for {}: {}x{}",
                sn, screenSize[0], screenSize[1]);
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
        return DeviceCaps.harmonyPc();
    }

    @Override
    public StreamProvider video() {
        return stream;
    }

    @Override
    public void requestKeyFrame() {
        // 截图模式无关键帧概念
    }

    @Override
    public boolean probeAlive() {
        try {
            String out = hdc.shell(serial, "param get const.product.name", 5);
            return !out.isBlank() && !out.contains("[Fail]");
        } catch (RuntimeException e) {
            log.warn("harmony pc probe failed: {}", e.toString());
            return false;
        }
    }

    @Override
    public ControlChannel control() {
        return control;
    }

    @Override
    public TextChannel text() {
        return text;
    }

    @Override
    public int[] screenSize() {
        return screenSize;
    }

    @Override
    public boolean adaptiveHint() {
        // 截图本身已是固定分辨率，交给 DecoderPump 的 JPEG 路径，无需 sws 降采样提示
        return false;
    }

    @Override
    public void close() {
        try {
            stream.stop();
        } catch (RuntimeException e) {
            log.debug("stop screenshot stream failed: {}", e.toString());
        }
        try {
            text.close();
        } catch (RuntimeException e) {
            log.debug("close text channel failed: {}", e.toString());
        }
    }
}
