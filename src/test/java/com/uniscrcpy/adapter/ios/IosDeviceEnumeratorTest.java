package com.uniscrcpy.adapter.ios;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** daemon IPC 响应 text 字段提取（转义/缺失/错误响应）。 */
class IosDeviceEnumeratorTest {

    @Test
    @DisplayName("基本提取：kind:text 的 text 值")
    void extractsPlainText() {
        String json = "{\"kind\":\"text\",\"text\":\"接着 1 台\\n→ 正在控制 iPhone12,1 iOS 27.2.1,00008030-0009711E3EF8802E\"}";
        String text = IosDeviceEnumerator.extractJsonText(json);
        assertTrue(text.contains("接着 1 台"));
        assertTrue(text.contains("00008030-0009711E3EF8802E"), "换行转义后设备行完整");
    }

    @Test
    @DisplayName("转义处理：n / 引号 / 反斜杠 / unicode")
    void handlesEscapes() {
        String json = "{\"text\":\"a\\nb\\\"c\\\\d\\u4e2d\"}";
        assertEquals("a\nb\"c\\d中", IosDeviceEnumerator.extractJsonText(json));
    }

    @Test
    @DisplayName("错误响应（kind:error 无 text 字段）返回 null 触发 CLI 降级")
    void errorResponseReturnsNull() {
        assertNull(IosDeviceEnumerator.extractJsonText("{\"kind\":\"error\",\"message\":\"忙\"}"));
        assertNull(IosDeviceEnumerator.extractJsonText(""));
        assertNull(IosDeviceEnumerator.extractJsonText(null));
    }

    @Test
    @DisplayName("text 之后的其他字段不吞进内容（引号截断）")
    void stopsAtClosingQuote() {
        String json = "{\"kind\":\"image\",\"jpeg_base64\":\"xx\",\"text\":\"截屏标题\",\"geometry\":{\"width\":414}}";
        assertEquals("截屏标题", IosDeviceEnumerator.extractJsonText(json));
    }
}
