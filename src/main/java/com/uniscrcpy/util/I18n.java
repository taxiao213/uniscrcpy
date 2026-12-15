package com.uniscrcpy.util;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.text.MessageFormat;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;

/**
 * 轻量双语文案管理器（中/英）。资源：/i18n/messages_zh.properties、
 * /i18n/messages_en.properties（UTF-8 显式读取，绕开 .properties 默认 ISO-8859-1）。
 *
 * <p>默认语言 ZH；App 启动时按 AppConfig.language 设定。带参消息用 {0} 占位
 * （仅当传入 args 时才走 MessageFormat，纯文案不做转义处理）。切换语言后已注册
 * 的刷新钩子（各视图内部 bind）与 onChange 监听器立即执行——投屏窗口只刷文字层，
 * 不触碰视频管线。资源缺失/缺 key 时回落中文，再回落 key 本身（便于肉眼定位漏译）。</p>
 *
 * @Author: taxiao
 * WeChat：他晓
 * Github: https://github.com/taxiao213
 */
public final class I18n {

    private static final Logger log = LoggerFactory.getLogger(I18n.class);

    /** 支持的语言（code 与资源文件名后缀一致）。 */
    public enum Lang {
        ZH("zh"), EN("en");

        private final String code;

        Lang(String code) {
            this.code = code;
        }

        public String code() {
            return code;
        }

        /** 容错解析（大小写不敏感；"zh_CN"/"en-US" 等取前缀），非法值回落 ZH。 */
        public static Lang parse(String raw) {
            if (raw != null && raw.toLowerCase().startsWith("en")) {
                return EN;
            }
            return ZH;
        }
    }

    private static final Map<Lang, Properties> BUNDLES = new EnumMap<>(Lang.class);
    private static final List<Consumer<Lang>> LISTENERS = new CopyOnWriteArrayList<>();
    private static volatile Lang current = Lang.ZH;

    static {
        for (Lang lang : Lang.values()) {
            Properties p = new Properties();
            String path = "/i18n/messages_" + lang.code() + ".properties";
            try (InputStream in = I18n.class.getResourceAsStream(path)) {
                if (in == null) {
                    log.error("i18n resource missing: {}", path);
                } else {
                    try (Reader r = new InputStreamReader(in, StandardCharsets.UTF_8)) {
                        p.load(r);
                    }
                }
            } catch (IOException e) {
                log.error("i18n resource load failed: {}", path, e);
            }
            BUNDLES.put(lang, p);
        }
    }

    private I18n() {
    }

    public static Lang lang() {
        return current;
    }

    /** 取当前语言文案；缺 key 回落中文，再回落 key 本身。args 非空时走 MessageFormat。 */
    public static String t(String key, Object... args) {
        String s = BUNDLES.getOrDefault(current, new Properties()).getProperty(key);
        if (s == null && current != Lang.ZH) {
            s = BUNDLES.getOrDefault(Lang.ZH, new Properties()).getProperty(key);
            if (s == null) {
                log.warn("i18n missing key: {}", key);
            }
        }
        if (s == null) {
            return key;
        }
        return args.length == 0 ? s : MessageFormat.format(s, args);
    }

    /** 设置语言并广播（同一语言为 no-op）。应在 FX 线程调用。 */
    public static void setLang(Lang lang) {
        if (lang == null || lang == current) {
            return;
        }
        current = lang;
        for (Consumer<Lang> l : LISTENERS) {
            try {
                l.accept(lang);
            } catch (RuntimeException e) {
                log.warn("i18n listener failed: {}", e.toString());
            }
        }
    }

    /** 注册语言变化监听（窗口销毁时必须注销，防泄漏）。 */
    public static void addListener(Consumer<Lang> listener) {
        LISTENERS.add(listener);
    }

    /** 注销 addListener 注册的监听器。 */
    public static void removeListener(Consumer<Lang> listener) {
        LISTENERS.remove(listener);
    }
}
