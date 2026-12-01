package com.hnscrcpy.adapter;

/**
 * 平台能力矩阵。UI 层据此裁剪工具条按钮与功能入口（避免"点了没反应"），
 * 语义见 docs/UNIFIED_ARCHITECTURE.md §5 设计规范。
 *
 * <p>三态枚举字段（touchLevel / keysLevel / textLevel）用于<b>细粒度裁剪</b>
 * （iOS 27+ 原生路线：keys=PARTIAL 时隐藏 RecentTasks/Dpad/Enter）；
 * boolean 字段保持向后兼容，与枚举保持同向（枚举=NONE 时 boolean=false）。</p>
 *
 * <h3>TouchLevel —— 触摸注入完整度</h3>
 * <table><tr><td>FULL</td><td>Down + Move + Up 三阶段（Android scrcpy / Harmony hdc）</td></tr>
 * <tr><td>SIMPLIFIED</td><td>只有 tap/swipe/longpress（iPhone 原生 HID / DeviceKit）</td></tr>
 * <tr><td>NONE</td><td>无触摸（只读投屏）</td></tr></table>
 *
 * <h3>KeysLevel —— 按键注入完整度</h3>
 * <table><tr><td>FULL</td><td>所有语义键（Android scrcpy / Harmony hdc 含 KEY_2720 RecentTasks）</td></tr>
 * <tr><td>PARTIAL</td><td>Home/Power/Lock/VolumeUp/Down 可用；RecentTasks/Dpad/Enter/Escape 缺失；
 * 可合成（back→左边缘swipe, recentTasks→底部swipe）</td></tr>
 * <tr><td>NONE</td><td>无按键</td></tr></table>
 *
 * <h3>TextLevel —— 文本注入完整度</h3>
 * <table><tr><td>FULL</td><td>ASCII + 中文 + emoji 全部支持（Android / Harmony / iPhone 原生 type_text）</td></tr>
 * <tr><td>MIXED</td><td>ASCII 快通道 + 中文 emoji 走 TextChannel 整段注入（DeviceKit 路线）</td></tr>
 * <tr><td>NONE</td><td>无文本注入</td></tr></table>
 *
 * @Author: taxiao
 * Github: https://github.com/taxiao213
 */
public record DeviceCaps(
        boolean video, boolean audio,
        boolean touch, TouchLevel touchLevel,
        boolean keys, KeysLevel keysLevel,
        boolean text, TextLevel textLevel,
        boolean clipboardTo, boolean clipboardFrom,
        boolean record, boolean filePush, boolean installApp, boolean multiOpen, boolean displayPower
) {

    // ---- 枚举 ----

    public enum TouchLevel { FULL, SIMPLIFIED, NONE }
    public enum KeysLevel  { FULL, PARTIAL, NONE }
    public enum TextLevel  { FULL, MIXED, NONE }

    // ---- 工厂方法 ----

    /** HarmonyOS（hosScrcpy / hdc）：无音频/录屏/文件推送/应用安装/熄屏；剪贴板单向（设备→电脑轮询 hidumper）。 */
    public static DeviceCaps harmony() {
        return new DeviceCaps(
                true, false,
                true,  TouchLevel.FULL,
                true,  KeysLevel.FULL,           // KEY_RECENT_TASKS=2720 已实现
                true,  TextLevel.FULL,
                true,  false,                    // clipboardFrom ✅，clipboardTo 未实现
                false, false, false, false, false
        );
    }

    /** Android scrcpy：全能力；音频按 SDK 门控（Android 11+ 有 AudioPlaybackCapture）。 */
    public static DeviceCaps android() { return android(Integer.MAX_VALUE); }

    public static DeviceCaps android(int sdkInt) {
        boolean audio = sdkInt >= 30;
        return new DeviceCaps(
                true, audio,
                true,  TouchLevel.FULL,
                true,  KeysLevel.FULL,
                true,  TextLevel.FULL,
                true,  true,
                true,  true, true, true, true
        );
    }

    // ---- iOS：三档 ----

    /**
     * iOS 27+ iphone-control 原生路线（零签名，CoreDevice + HID）。
     * 真实能力（MCP + viewer API 逆向 + README 交叉验证）：
     * <ul>
     *   <li>触摸 SIMPLIFIED —— MCP 只有 tap/swipe/longpress，touchDown/Move/Up 由 TouchSynthesizer 合成</li>
     *   <li>按键 PARTIAL —— press_button enum: home/volume_up/volume_down/lock；
     *       back→左边缘swipe, recentTasks→底部swipe, power→长按lock 合成</li>
     *   <li>文本 FULL —— iphone_type_text README 明确支持中文 emoji</li>
     *   <li>剪贴板 NONE —— MCP + viewer API 都没暴露，iPhone 原生无公开剪贴板注入 API</li>
     *   <li>文件推送/应用安装 NONE —— iphone-control 不提供（需 go-ios 辅助）</li>
     * </ul>
     */
    public static DeviceCaps iosNativeControl() {
        return new DeviceCaps(
                true, true,
                true,  TouchLevel.SIMPLIFIED,
                true,  KeysLevel.PARTIAL,
                true,  TextLevel.FULL,
                false, false,
                false, false, false, false, false
        );
    }

    /**
     * iOS 17-26 go-ios DeviceKit/WDA 路线（需 p12 + provisioning profile 或免费 Apple ID 7天重签）。
     * 能力：
     * <ul>
     *   <li>触摸 SIMPLIFIED —— ios ui tap/swipe/longpress，GoIosControl 内部 TouchSynthesizer 合成 Down/Move/Up</li>
     *   <li>按键 PARTIAL —— go-ios ui button 所有值都接受（含 recent/app_switcher），
     *       但 DeviceKit/WDA 内部可能静默不支持部分值；Dpad 用 swipe 近似</li>
     *   <li>文本 MIXED —— ASCII 走 ui type --text 快通道，中文 emoji 走 TextChannel 整段注入</li>
     *   <li>剪贴板 NONE —— go-ios 1.3.2 无 pasteboard 命令</li>
     *   <li>文件推送/应用安装 ✅ —— ios file push / ios install</li>
     * </ul>
     */
    public static DeviceCaps iosDeviceKitControl() {
        return new DeviceCaps(
                true, true,
                true,  TouchLevel.SIMPLIFIED,
                true,  KeysLevel.PARTIAL,
                true,  TextLevel.MIXED,
                false, false,
                false, true, true, false, false
        );
    }

    /**
     * iOS 任何版本降级为只读投屏（DeviceKit 和 iphone-control 都未就绪时）。
     * 投屏仍可用 AirPlay / GoIosTunnelStream。
     */
    public static DeviceCaps iosViewOnly() {
        return new DeviceCaps(
                true, true,
                false, TouchLevel.NONE,
                false, KeysLevel.NONE,
                false, TextLevel.NONE,
                false, false,
                false, false, false, false, false
        );
    }
}
