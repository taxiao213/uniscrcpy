package com.uniscrcpy.adapter.harmony;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * 鸿蒙粘贴板 shell 读取（hosScrcpy 1.0.20-beta 无剪贴板 API 的兜底通道）。
 *
 * <p>原理：{@code HosRemoteDevice.executeShellCommand} 等价 {@code hdc shell}，
 * 用 hidumper 读粘贴板服务；无变更事件 → 由 {@code HarmonyConnection} 轮询比对。</p>
 *
 * <p>⚠️ 输出格式<strong>待鸿蒙真机标定</strong>：当前解析器按 OpenHarmony
 * hidumper 粘贴板输出的常见形态提取 text/plain 正文；格式不符时返回 null
 * （静默降级，不会误推垃圾）。真机上首查的原始 dump 会打 DEBUG 日志，用于标定。</p>
 *
 * @Author: taxiao
 * Github: https://github.com/taxiao213
 */
public final class HarmonyClipboard {

    private static final Logger log = LoggerFactory.getLogger(HarmonyClipboard.class);

    /**
     * hidumper 粘贴板查询命令。OpenHarmony 粘贴板服务（pasteboard_service）；
     * 若服务名在目标系统上不可用，标定时改用 `-s <SA id>` 数字形态。
     */
    public static final String DUMP_COMMAND =
            "hidumper -s pasteboard_service -a \"-a\" 2>/dev/null || "
            + "hidumper -s 3701 -a \"-a\" 2>/dev/null";

    private HarmonyClipboard() {
    }

    /**
     * 从 hidumper 输出提取 text/plain 正文（纯函数便于单测/标定）。
     * 返回 null = 没有可提取的文本（无记录/仅图片/格式未识别）。
     */
    static String parsePasteboardText(String dump) {
        if (dump == null || dump.isBlank()) {
            return null;
        }
        String lower = dump.toLowerCase();
        if (!lower.contains("text/plain")) {
            return null;
        }
        // 启发式（待标定）：text/plain 记录行之后的第一个非键值行视为正文；
        // 键值行形态 "Key: value" / "key=value" / 纯分隔符均跳过
        String[] lines = dump.split("\\r?\\n");
        String best = null;
        for (int i = 0; i < lines.length; i++) {
            if (!lines[i].toLowerCase().contains("text/plain")) {
                continue;
            }
            for (int j = i + 1; j < Math.min(lines.length, i + 6); j++) {
                String t = lines[j].trim();
                if (t.isEmpty() || looksLikeMetadata(t)) {
                    continue;
                }
                best = stripWrapping(t);
                break;
            }
        }
        if (best != null) {
            log.debug("pasteboard text extracted ({} chars)", best.length());
        } else {
            // 标定辅助：解析失败时打一次样例（截断），真机标定用
            log.debug("pasteboard dump not parsed, sample: {}",
                    dump.substring(0, Math.min(dump.length(), 300)));
        }
        return best;
    }

    private static boolean looksLikeMetadata(String line) {
        String t = line.toLowerCase();
        return t.matches("^[\\p{Print}&&[^\\p{L}\\p{Nd}]]*$") // 纯符号/分隔线
                || (t.contains(": ") && !t.contains("  "))    // "Key: value" 单行元数据
                || t.startsWith("-")
                || t.matches("(?i).*(mimetype|mime type|record|uri|html|record count|"
                        + "timestamp|id:|status|local change flag|device|time).*");
    }

    /** 去掉常见的包裹形态（引号/方括号）。 */
    private static String stripWrapping(String t) {
        if (t.length() >= 2
                && ((t.startsWith("\"") && t.endsWith("\""))
                || (t.startsWith("[") && t.endsWith("]")))) {
            t = t.substring(1, t.length() - 1);
        }
        return t;
    }
}
