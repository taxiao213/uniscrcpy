package com.uniscrcpy.adapter.android;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class ScrcpyTextChannelTest {

    @Test
    void splitAsciiAtByteBoundary() {
        // 301 个 ASCII → 按 300 字节切两段
        List<String> parts = ScrcpyTextChannel.splitUtf8("a".repeat(301), 300);
        assertThat(parts).hasSize(2);
        assertThat(parts.get(0)).hasSize(300);
        assertThat(parts.get(1)).hasSize(1);
    }

    @Test
    void splitCjkOnBoundary() {
        // 中文 3 字节/字：100 字 = 300B 恰好一段；101 字拆两段且不截半个字
        String s100 = "中".repeat(100);
        assertThat(ScrcpyTextChannel.splitUtf8(s100, 300)).containsExactly(s100);
        String s101 = "中".repeat(101);
        List<String> parts = ScrcpyTextChannel.splitUtf8(s101, 300);
        assertThat(parts).hasSize(2);
        assertThat(parts.get(0)).hasSize(100);
        assertThat(parts.get(1)).hasSize(1);
    }

    @Test
    void surrogatePairNeverSplit() {
        // emoji（4 字节，2 char）：300B 边界处整对保留
        String s = "a".repeat(299) + "😀" + "b";
        List<String> parts = ScrcpyTextChannel.splitUtf8(s, 300);
        assertThat(String.join("", parts)).isEqualTo(s);
        for (String p : parts) {
            assertThat(p.getBytes(java.nio.charset.StandardCharsets.UTF_8).length)
                    .isLessThanOrEqualTo(300);
        }
    }

    @Test
    void shortTextSingleSegment() {
        assertThat(ScrcpyTextChannel.splitUtf8("你好", 300)).containsExactly("你好");
    }

    @Test
    void needsClipboardDetectsNonAsciiAndNewlines() {
        assertThat(ScrcpyTextChannel.needsClipboard("hello world! 123")).isFalse();
        assertThat(ScrcpyTextChannel.needsClipboard("你好")).isTrue();
        assertThat(ScrcpyTextChannel.needsClipboard("hi 中文")).isTrue();
        assertThat(ScrcpyTextChannel.needsClipboard("hello😀")).isTrue();
        assertThat(ScrcpyTextChannel.needsClipboard("line1\nline2")).isTrue();
        assertThat(ScrcpyTextChannel.needsClipboard("line1\r\nline2")).isTrue();
        assertThat(ScrcpyTextChannel.needsClipboard("，。！")).isTrue();
    }

    @Test
    void truncateUtf8PreservesCodePointBoundaries() {
        assertThat(ScrcpyTextChannel.truncateUtf8("abc", 10)).isEqualTo("abc");
        assertThat(ScrcpyTextChannel.truncateUtf8("你好世界", 7)).isEqualTo("你好");
        assertThat(ScrcpyTextChannel.truncateUtf8("a😀b", 4)).isEqualTo("a");
        assertThat(ScrcpyTextChannel.truncateUtf8("a😀b", 5)).isEqualTo("a😀");
    }
}
