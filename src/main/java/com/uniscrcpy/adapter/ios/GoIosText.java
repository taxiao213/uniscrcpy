package com.uniscrcpy.adapter.ios;

import com.uniscrcpy.adapter.TextChannel;
import com.uniscrcpy.util.ProcessRunner;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.TimeUnit;

/**
 * iOS 文本注入：go-ios {@code ui type --text <text>}。
 *
 * <p>限制：DeviceKit {@code type} API 走的是键盘事件通道，仅可靠注入 ASCII。
 * 中文/emoji/特殊字符当前直接拒（warn），与 {@link GoIosControl#typeKeyChar} 保持一致。
 * 未来若需中文注入，可升级为 WDA 的 {@code /session/{id}/keys} 接口或粘贴板注入。</p>
 *
 * <p>锚点/攒批/冲刷语义：go-ios 命令行是 fire-and-forget 单条立即执行，
 * append/flush/flushSync 此处等同，setAnchor 空实现。</p>
 *
 * @Author: taxiao
 * Github: https://github.com/taxiao213
 */
public final class GoIosText implements TextChannel {

    private static final Logger log = LoggerFactory.getLogger(GoIosText.class);
    private static final long CMD_TIMEOUT_SEC = 5;

    private final Path iosBin;
    private final String udid;

    public GoIosText(Path iosBin, String udid) {
        this.iosBin = iosBin != null ? iosBin : GoIosLocator.locate();
        this.udid = udid;
    }

    @Override
    public void setAnchor(int x, int y) {
        // go-ios 注入是全局的，不依赖焦点锚点；保留接口兼容
    }

    @Override
    public void append(String text) {
        inject(text);
    }

    @Override
    public void injectNow(String text) {
        inject(text);
    }

    @Override
    public void flushSync() {
        // 已经同步执行，无需额外冲刷
    }

    @Override
    public void flush() {
        // 已经立即执行，异步冲刷等同 flushSync
    }

    @Override
    public void close() {
        // 无状态需要清理
    }

    // ---- Core ----

    private void inject(String text) {
        if (text == null || text.isEmpty()) return;
        // ASCII-only 检测：非 ASCII 直接拒
        for (int i = 0; i < text.length(); i++) {
            if (text.charAt(i) > 127) {
                log.warn("GoIosText: 非 ASCII 文本拒注（{}），需 DeviceKit/WDA 升级支持 IME",
                        text.substring(0, Math.min(text.length(), 20)));
                return;
            }
        }
        List<String> c = build("ui", "type", "--text", text);
        ProcessRunner.Result r = ProcessRunner.run(c, CMD_TIMEOUT_SEC, TimeUnit.SECONDS);
        if (!r.ok() || r.stderr().contains("ERROR")) {
            log.warn("go-ios ui type failed: {}", r.output().trim());
        }
    }

    private List<String> build(String... parts) {
        java.util.ArrayList<String> a = new java.util.ArrayList<>(parts.length + 2);
        a.add(iosBin.toString());
        if (udid != null && !udid.isBlank()) {
            a.add("--udid");
            a.add(udid);
        }
        for (String p : parts) a.add(p);
        return a;
    }
}
