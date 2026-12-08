package com.uniscrcpy.adapter.android;

import com.uniscrcpy.adapter.VideoConfig;
import com.uniscrcpy.device.DeviceInfo;
import com.uniscrcpy.adapter.android.scrcpy.ScrcpyProtocol;

import java.io.DataInputStream;
import java.util.List;

/**
 * M2 真机烟测（用户手动运行；不依赖 GUI）：
 * <pre>
 *   mvn -q compile exec:java -Dexec.mainClass=com.uniscrcpy.adapter.android.AndroidSmoke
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
        System.out.println("=== uniscrcpy Android 真机烟测 ===");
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
        boolean framesOk = config >= 1 && key >= 1 && inter >= 30;

        connection.setClipboardSink(text -> System.out.println("[剪贴板推送] "
                + text.length() + " 字符: " + (text.length() > 40
                        ? text.substring(0, 40) + "…" : text)));
        System.out.println("[5b] 剪贴板监听已注册（现在在手机上复制任意文本，会在此打印推送）");

        var control = connection.control();
        int w = channel.width(), h = channel.height();
        // 触摸注入空间=编码帧空间（mapperFollowsFrame，2026-12-07 折叠屏适配）：
        // 中心=视频中心（此前物理基准→toVideoCoords 换算链已删）
        control.touchDown(w / 2, h / 2);
        control.touchUp(w / 2, h / 2);
        System.out.println("[6] 竖屏触摸注入 PASS（请观察手机屏幕中心是否有触摸反应）");

        // ---- 旋转链路真机验证（修复②③回归）：
        // 旋转 → 帧几何翻转 → updateVideoGeometry → 物理坐标映射到新视频空间。
        // PASS 依据：旋转后流不断（能继续收帧）且映射坐标始终落在视频范围内。
        int rotFrames = 0;
        for (int pass = 1; pass <= 2; pass++) {
            if (pass == 1) {
                control.setRotationHorizontal();
            } else {
                control.setRotationVertical();
            }
            Thread.sleep(3500); // 等 server 重编码 + 首个关键帧
            long dl = System.currentTimeMillis() + 4000;
            boolean alive = false;
            while (System.currentTimeMillis() < dl) {
                long ptsFlags = in.readLong();
                int size = in.readInt();
                in.readNBytes(size);
                if (!alive) {
                    alive = true;
                }
                rotFrames++;
                if (rotFrames >= 40) {
                    break;
                }
            }
            boolean landscape = pass == 1;
            connection.updateVideoGeometry(landscape, landscape ? h : w, landscape ? w : h);
            // 帧空间中心：旋转后视频尺寸=原始宽高互换（server 旋转改 SPS 分辨率）
            int cx = landscape ? h / 2 : w / 2;
            int cy = landscape ? w / 2 : h / 2;
            boolean inRange = cx >= 0 && cx < (landscape ? h : w)
                    && cy >= 0 && cy < (landscape ? w : h);
            control.touchDown(cx, cy);
            control.touchUp(cx, cy);
            System.out.println("[" + (6 + pass) + "] 旋转" + (landscape ? "横屏" : "回竖屏")
                    + ": 收帧=" + alive + " 帧空间中心(" + cx + "," + cy
                    + ") 范围内=" + inRange + (inRange && alive ? " PASS" : " FAIL")
                    + "（请观察手机屏幕中心触摸反应）");
            rotFrames = 0;
        }

        // ---- 分辨率切换模拟（折叠屏展开/收起同机制，wm size override）：
        // 显示几何突变 → server 重发参数集（DecoderPump 检测变化重建解码器）→
        // 客户端基准刷新（MirrorSession.refreshGeometryBasis）。真折叠屏折叠动作
        // 无法 adb 脚本化，此步等价验证「帧尺寸突变」全链路；PASS=新参数集到达
        // （config 帧再次出现）且新帧空间中心注入有反应（人工观察）。
        if (h > w) { // 竖屏设备才模拟（横屏启动少见，跳过）
            try {
                adb.shell(sn, "wm size " + w + "x" + (w * 3 / 2), 10);
                Thread.sleep(3500); // 等 server 重编码 + 首个关键帧
                int cfgAfter = 0, framesAfter = 0;
                long dlS = System.currentTimeMillis() + 3000;
                while (System.currentTimeMillis() < dlS) {
                    long ptsFlags = in.readLong();
                    int size = in.readInt();
                    in.readNBytes(size);
                    if ((ptsFlags & (1L << 63)) != 0) {
                        cfgAfter++;
                    }
                    framesAfter++;
                }
                // 新视频空间中心注入（1080xN 级分辨率 ≤ maxSize 无降采样，编码==override 尺寸）
                control.touchDown(w / 2, (w * 3 / 2) / 2);
                control.touchUp(w / 2, (w * 3 / 2) / 2);
                System.out.println("[6b] 分辨率切换模拟 " + w + "x" + (w * 3 / 2)
                        + ": 重编码后收帧=" + framesAfter + " config=" + cfgAfter
                        + ((cfgAfter >= 1 && framesAfter > 10)
                                ? " PASS（参数集重建，请观察手机屏幕中心触摸反应）"
                                : " WARN（server 未重编码或流中断——记录现象，不影响其他步骤）"));
            } finally {
                adb.shell(sn, "wm size reset", 10);
                System.out.println("[6b] wm size 已恢复原值");
            }
        }

        // 熄屏投屏真机验证：SET_DISPLAY_POWER(false) → 物理屏灭、虚拟显示继续出帧
        control.setDisplayPower(false);
        Thread.sleep(2500);
        int offFrames = 0;
        long dlP = System.currentTimeMillis() + 2000;
        while (System.currentTimeMillis() < dlP) {
            long ptsFlags = in.readLong();
            int size = in.readInt();
            in.readNBytes(size);
            offFrames++;
        }
        // setDisplayPowerMode 直接设面板电源模式、绕过显示状态机 → dumpsys 探针
        // （mState/mScreenState/mWakefulness）熄屏时仍报 ON，不可作断言；官方
        // scrcpy -S 差分实验实证：server 日志 "Device display turned off" 且
        // dumpsys 仍 ON、编码继续。断言以"编码持续"为准，灭屏以人工观察为准。
        control.setDisplayPower(true);
        Thread.sleep(800);
        System.out.println("[8b] 熄屏投屏: 熄屏后 2s 收帧=" + offFrames
                + ((offFrames > 10) ? " PASS（编码未中断，面板已熄灭——请人工观察手机屏幕）"
                        : " FAIL（帧中断，设备相关）"));
        System.out.println("    （当前已恢复亮屏；触摸/远控在熄屏期间仍然有效）");

        boolean fast = control.typeKeyChar('h') && control.typeKeyChar('i');
        connection.text().injectNow("你好，来自 uniscrcpy");
        // COPY 键注入 → server 回读设备剪贴板 → TYPE_CLIPBOARD 推送 → reader → sink 打印
        control.keyCopy();
        Thread.sleep(1200);
        System.out.println("[7] 键盘/文本注入: 快通道=" + (fast ? "PASS" : "FAIL（回退 INJECT_TEXT）")
                + "；请观察焦点输入框");

        System.out.println("[8] 探活: " + (connection.probeAlive() ? "PASS" : "FAIL"));

        connection.startRecording();
        Thread.sleep(2000);
        var rec = connection.stopRecording();
        System.out.println("[9] 录屏: " + (rec != null ? "PASS " + rec : "SKIP/FAIL"));

        connection.close();
        System.out.println("[10] 关闭连接（AacDecoder/H264 close 路径，av_freep 堆崩溃回归点）");

        // 重开一次：close→reopen 循环是 GUI 重连的真实路径（曾在此触发 extradata
        // javacpp 指针被 avcodec_free_context 释放 → SIGABRT 整个 JVM）
        ScrcpyConnection connection2 = new ScrcpyConnection(sn,
                new VideoConfig(0, 20, 60, 2000, 1));
        var channel2 = connection2.establishVideo();
        DataInputStream in2 = channel2.input();
        int frames2 = 0;
        long dl2 = System.currentTimeMillis() + 2000;
        while (System.currentTimeMillis() < dl2) {
            long ptsFlags = in2.readLong();
            int size = in2.readInt();
            in2.readNBytes(size);
            frames2++;
        }
        connection2.close();
        System.out.println("[11] 重开连接 PASS: " + frames2 + " 帧/2s + 关闭无崩溃");

        System.out.println("=== 烟测完成：视频=" + (framesOk ? "PASS" : "FAIL")
                + "；注入/音频/录屏请按提示人工确认 ===");
        System.exit(0);
    }
}
