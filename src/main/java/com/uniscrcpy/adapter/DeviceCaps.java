package com.uniscrcpy.adapter;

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
        boolean record, boolean filePush, boolean installApp, boolean multiOpen, boolean displayPower,
        boolean rotation, boolean recentTasks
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
                false, false, false, false, false,   // multiOpen：鸿蒙设备侧单例不支持同设备多开（2026-12-04 定稿，多开仅 Android）
                true,                            // 旋转：hosScrcpy force-landscape/virtual 绑定投屏窗口
                true                             // 最近任务：KEY_2720 已实现
        );
    }

    /**
     * 鸿蒙 PC（2in1，HarmonyOS 7.0+，截图降级通道）。
     * 视频为截图轮询（≈1~2fps）；触摸为点击/滑动；按键仅 Home/Back/Power + uinput 基础键；
     * 文本走 uitest inputText；无音频/录屏/剪贴板/旋转/最近任务。
     */
    public static DeviceCaps harmonyPc() {
        return new DeviceCaps(
                true, false,
                true,  TouchLevel.SIMPLIFIED,
                true,  KeysLevel.PARTIAL,
                true,  TextLevel.FULL,
                false, false,
                false, false, false, false, false,
                false, false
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
                true,  true, true, true, true,
                true,                            // 旋转：scrcpy setRotation
                true                             // 最近任务：RECENT_TASKS 键
        );
    }

    // ---- iOS：三档 ----

    /**
     * iOS 27+ iphone-control 原生路线（零签名，CoreDevice + HID）。
     * 真实能力（MCP + viewer API 逆向 + README 交叉验证）：
     * <ul>
     *   <li>触摸 SIMPLIFIED —— touch down/move/up 直传 daemon（~30ms）</li>
     *   <li>按键 PARTIAL —— press_button enum: home/volume_up/volume_down/lock（真机实测）；
     *       back→左边缘swipe 合成（侧缘待实测）；recentTasks 无通道（iOS 27 底缘手势区过滤）；
     *       power→press_button lock（锁屏，2026-12-01 改）</li>
     *   <li>文本 FULL —— daemon type_text 含中文</li>
     *   <li>剪贴板 NONE —— iPhone 原生无公开剪贴板注入 API</li>
     *   <li>文件推送/应用安装/旋转 NONE —— iphone-control 不提供 rotation op</li>
     * </ul>
     */
    public static DeviceCaps iosNativeControl() {
        return new DeviceCaps(
                true, true,
                true,  TouchLevel.SIMPLIFIED,
                true,  KeysLevel.PARTIAL,
                true,  TextLevel.FULL,
                false, false,
                false, false, false, false, false,   // multiOpen：iOS daemon 任务独占不支持同设备多开（2026-12-04 定稿，多开仅 Android；流广播器虽支持 N 客户端但第二会话 task open 被拒）
                false,                           // 旋转：daemon 无 rotation op
                true                             // 最近任务：固定显示，点击提示功能开发中（用户定稿）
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
                false, true, true, false, false,    // multiOpen：DeviceKit 路线同样不支持（2026-12-04 定稿，多开仅 Android）
                false,                           // 旋转：DeviceKit/WDA 无旋转通道
                false                            // 最近任务：同左（静默不支持部分值）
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
                false, false, false, false, false,
                false,                           // 旋转：只读
                false                            // 最近任务：只读
        );
    }
}
