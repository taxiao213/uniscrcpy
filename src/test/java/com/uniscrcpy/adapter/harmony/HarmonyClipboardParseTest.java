package com.uniscrcpy.adapter.harmony;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 鸿蒙粘贴板 hidumper 解析（⚠️ 输出格式待真机标定；本测试锁定当前启发式行为，
 * 真机标定后按实际 dump 更新样例）。
 */
class HarmonyClipboardParseTest {

    @Test
    void nullOrBlankReturnsNull() {
        assertThat(HarmonyClipboard.parsePasteboardText(null)).isNull();
        assertThat(HarmonyClipboard.parsePasteboardText("")).isNull();
        assertThat(HarmonyClipboard.parsePasteboardText("   \n  ")).isNull();
    }

    @Test
    void dumpWithoutTextPlainReturnsNull() {
        assertThat(HarmonyClipboard.parsePasteboardText(
                "Pasteboard Records: [MIMETypes: image/png]\nStatus: ok")).isNull();
    }

    @Test
    void extractsTextAfterTextPlainRecord() {
        String dump = """
                ----------------------------------------
                Pasteboard info:
                Record count: 1
                Record 0:
                  MIMETypes: [text/plain]
                  手机上复制的文本内容
                Local change flag: 1
                """;
        assertThat(HarmonyClipboard.parsePasteboardText(dump))
                .isEqualTo("手机上复制的文本内容");
    }

    @Test
    void takesLastTextPlainRecord() {
        String dump = """
                Record 0:
                  MIMETypes: [text/plain]
                  旧文本
                Record 1:
                  MIMETypes: [text/plain]
                  新文本
                """;
        assertThat(HarmonyClipboard.parsePasteboardText(dump)).isEqualTo("新文本");
    }

    @Test
    void metadataOnlyLinesAreSkipped() {
        String dump = """
                Record 0:
                  MIMETypes: [text/plain, text/html]
                  Timestamp: 2026-11-23 07:00:00
                  [被引号包裹的正文]
                """;
        assertThat(HarmonyClipboard.parsePasteboardText(dump))
                .isEqualTo("被引号包裹的正文");
    }
}
