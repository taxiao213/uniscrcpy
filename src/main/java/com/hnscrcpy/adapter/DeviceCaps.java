package com.hnscrcpy.adapter;

/**
 * 平台能力矩阵。UI 层据此裁剪工具条按钮与功能入口（避免"点了没反应"），
 * 语义见 docs/UNIFIED_ARCHITECTURE.md §5 设计规范。
 *
 * @param video          视频投屏
 * @param audio          音频转发
 * @param touch          触摸注入
 * @param keys           按键注入
 * @param text           文本注入（含中文）
 * @param clipboardTo    剪贴板：电脑 → 设备
 * @param clipboardFrom  剪贴板：设备 → 电脑
 * @param record         录屏
 * @param filePush       文件推送
 * @param installApp     应用安装（Android=APK）
 * @param multiOpen      同设备多开
 *
 * @Author: taxiao
 * Github: https://github.com/taxiao213
 */
public record DeviceCaps(boolean video, boolean audio, boolean touch, boolean keys,
                         boolean text, boolean clipboardTo, boolean clipboardFrom,
                         boolean record, boolean filePush, boolean installApp,
                         boolean multiOpen) {

    /** HarmonyOS（hosScrcpy）：无音频/录屏/推送/安装；剪贴板单向；同设备多开待真机验证。 */
    public static DeviceCaps harmony() {
        return new DeviceCaps(true, false, true, true, true, true, false,
                false, false, false, false);
    }

    /** Android（scrcpy）：全能力；音频/录屏/推送/安装/剪贴板双向/同设备多开（scid）。 */
    public static DeviceCaps android() {
        return new DeviceCaps(true, true, true, true, true, true, true,
                true, true, true, true);
    }

    /** iOS（预留，AirPlay 只读投屏起步）：仅观看。 */
    public static DeviceCaps iosViewOnly() {
        return new DeviceCaps(true, true, false, false, false, false, false,
                false, false, false, false);
    }
}
