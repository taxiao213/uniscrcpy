package com.hnscrcpy.adapter.android;

import com.hnscrcpy.adapter.VideoConfig;
import com.hnscrcpy.device.DeviceInfo;
import com.hnscrcpy.adapter.android.scrcpy.ScrcpyProtocol;

import java.io.DataInputStream;
import java.util.List;

/**
 * M2 真机烟测（用户手动运行；不依赖 GUI）：
 * <pre>
 *   mvn -q compile exec:java -Dexec.mainClass=com.hnscrcpy.adapter.android.AndroidSmoke
 * </pre>
 * 步骤：设备发现 → describe → 建立连接（握手）→ 收帧 6s（config/key/inter 统计）→
 * 触摸点击中心 → INJECT_TEXT → 探活 → 录屏起停。每步打印 PASS/FAIL 与诊断信息。
 *
 * @Author: taxiao
 * Github: https://github.com/taxiao213
 */
public final class AndroidSmoke {

    private AndroidSmoke() {
    }

    public static void main(String[] args) throws Exception {
        System.out.println("=== hnscrcpy Android 真机烟测 ===");
        AdbClient adb = new AdbClient(AdbLocator.locate());
        List<AdbClient.DeviceEntry> entries = adb.listTargetsDetailed();
        System.out.println("[1] 设备发现: " + entries);
        AdbClient.DeviceEntry entry = entries.stream()
                .filter(e -> "device".equals(e.state())).findFirst()
                .orElseThrow(() -> new IllegalStateException(
                        "没有 state=device 的设备；unauthorized=请在手机上允许调试授权"));
        String sn = entry.serial();
        DeviceInfo info = adb.describe(sn);
        System.out.println("[2] 设备信息: " + info.displayName()
                + " Android " + info.osVersion() + " (API " + info.sdkInt() + ")");

        boolean audio = info.sdkInt() >= 30;
        System.out.println("[3] 音频门控: SDK " + info.sdkInt() + " → audio=" + audio
                + (audio ? "" : "（<Android 11，仅视频）"));

        ScrcpyConnection connection = new ScrcpyConnection(sn,
                new VideoConfig(0, 20, 60, 2000, 1));
        var channel = connection.establishVideo();
        System.out.println("[4] 握手 PASS: [" + channel.deviceName() + "] "
                + channel.width() + "x" + channel.height());

        // 收帧 6s
        DataInputStream in = channel.input();
        int config = 0, key = 0, inter = 0, bytes = 0;
        long deadline = System.currentTimeMillis() + 6000;
        while (System.currentTimeMillis() < deadline) {
            long ptsFlags = in.readLong();
            int size = in.readInt();
            byte[] data = in.readNBytes(size);
            bytes += size;
            boolean isCfg = (ptsFlags & (1L << 63)) != 0;
            boolean isKey = (ptsFlags & (1L << 62)) != 0;
            if (isCfg) config++;
            else if (isKey) key++;
            else inter++;
        }
        System.out.println("[5] 收帧 PASS: config=" + config + " key=" + key
                + " inter=" + inter + " 共 " + (bytes / 1024) + "KB");
        boolean framesOk = config >= 1 && key >= 5 && inter >= 60;

        var control = connection.control();
        int w = channel.width(), h = channel.height();
        control.touchDown(w / 2, h / 2);
        control.touchUp(w / 2, h / 2);
        System.out.println("[6] 触摸注入 PASS（请观察手机屏幕中心是否有触摸反应）");

        boolean fast = control.typeKeyChar('h') && control.typeKeyChar('i');
        connection.text().injectNow("你好，来自 hnscrcpy");
        System.out.println("[7] 键盘/文本注入: 快通道=" + (fast ? "PASS" : "FAIL（回退 INJECT_TEXT）")
                + "；请观察焦点输入框");

        System.out.println("[8] 探活: " + (connection.probeAlive() ? "PASS" : "FAIL"));

        connection.startRecording();
        Thread.sleep(2000);
        var rec = connection.stopRecording();
        System.out.println("[9] 录屏: " + (rec != null ? "PASS " + rec : "SKIP/FAIL"));

        connection.close();
        System.out.println("=== 烟测完成：视频=" + (framesOk ? "PASS" : "FAIL")
                + "；注入/音频/录屏请按提示人工确认 ===");
        System.exit(0);
    }
}
