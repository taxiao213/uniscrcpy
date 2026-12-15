package com.uniscrcpy.util;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.util.Properties;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 双语资源完整性测试：zh/en 键集合一致、占位符一致、含参消息无 MessageFormat
 * 单引号陷阱、默认语言与回落行为。资源直接从 classpath 读，不依赖 JavaFX。
 *
 * @Author: taxiao
 * Github: https://github.com/taxiao213
 */
class I18nTest {

    private static final Pattern PLACEHOLDER = Pattern.compile("\\{(\\d+)\\}");

    private static Properties loadRes(String code) throws Exception {
        Properties p = new Properties();
        try (InputStream in = I18nTest.class.getResourceAsStream("/i18n/messages_" + code + ".properties")) {
            assertThat(in).as("资源文件 messages_" + code + ".properties 必须存在").isNotNull();
            try (Reader r = new InputStreamReader(in, StandardCharsets.UTF_8)) {
                p.load(r);
            }
        }
        return p;
    }

    @AfterEach
    void restoreLanguage() {
        I18n.setLang(I18n.Lang.ZH);
    }

    @Test
    @DisplayName("zh/en 键集合完全一致（无漏译键）")
    void keySetsMatch() throws Exception {
        Set<String> zh = loadRes("zh").stringPropertyNames();
        Set<String> en = loadRes("en").stringPropertyNames();
        Set<String> onlyZh = new TreeSet<>(zh);
        onlyZh.removeAll(en);
        Set<String> onlyEn = new TreeSet<>(en);
        onlyEn.removeAll(zh);
        assertThat(onlyZh).as("英文缺失的键").isEmpty();
        assertThat(onlyEn).as("中文缺失的键").isEmpty();
    }

    @Test
    @DisplayName("同键占位符 {n} 集合一致")
    void placeholdersMatch() throws Exception {
        Properties zh = loadRes("zh");
        Properties en = loadRes("en");
        for (String key : zh.stringPropertyNames()) {
            assertThat(placeholderSet(en.getProperty(key)))
                    .as("键 %s 的占位符中英文不一致", key)
                    .isEqualTo(placeholderSet(zh.getProperty(key)));
        }
    }

    @Test
    @DisplayName("含参消息不含单引号（MessageFormat 转义陷阱）")
    void argPatternsAvoidApostrophe() throws Exception {
        Properties zh = loadRes("zh");
        Properties en = loadRes("en");
        for (String key : zh.stringPropertyNames()) {
            if (placeholderSet(key == null ? "" : zh.getProperty(key)).size() > 0) {
                assertThat(zh.getProperty(key)).as("zh 键 %s", key).doesNotContain("'");
                assertThat(en.getProperty(key)).as("en 键 %s", key).doesNotContain("'");
            }
        }
    }

    private static Set<String> placeholderSet(String value) {
        Set<String> out = new TreeSet<>();
        if (value == null) {
            return out;
        }
        Matcher m = PLACEHOLDER.matcher(value);
        while (m.find()) {
            out.add(m.group(1));
        }
        return out;
    }

    @Test
    @DisplayName("默认中文；切英文生效；缺键回落键名")
    void lookupAndSwitch() {
        assertThat(I18n.lang()).isEqualTo(I18n.Lang.ZH);
        assertThat(I18n.t("cc.btnBatchMirror")).isEqualTo("一键批量投屏");
        I18n.setLang(I18n.Lang.EN);
        assertThat(I18n.t("cc.btnBatchMirror")).isEqualTo("Mirror All");
        assertThat(I18n.t("cc.onlineMirroring", 3, 1)).isEqualTo("Online 3 · Live 1");
        assertThat(I18n.t("no.such.key.xyz")).isEqualTo("no.such.key.xyz");
    }

    @Test
    @DisplayName("Lang.parse 容错：en* → EN，其余 → ZH")
    void langParse() {
        assertThat(I18n.Lang.parse("en")).isEqualTo(I18n.Lang.EN);
        assertThat(I18n.Lang.parse("EN-US")).isEqualTo(I18n.Lang.EN);
        assertThat(I18n.Lang.parse("zh_CN")).isEqualTo(I18n.Lang.ZH);
        assertThat(I18n.Lang.parse(null)).isEqualTo(I18n.Lang.ZH);
        assertThat(I18n.Lang.parse("fr")).isEqualTo(I18n.Lang.ZH);
    }
}
