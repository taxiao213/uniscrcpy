package com.uniscrcpy.adapter.android;

import com.uniscrcpy.adapter.TextChannel;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import com.uniscrcpy.adapter.android.scrcpy.ControlMessageWriter;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Android 文本通道：
 * <ul>
 *   <li>单行纯 ASCII 键盘输入走 INJECT_TEXT（快，不覆盖设备剪贴板）；</li>
 *   <li>中文/非 ASCII/多行文本及粘贴按钮走 TYPE_SET_CLIPBOARD(paste=true)——
 *       scrcpy server 的 INJECT_TEXT 仅经 KeyCharacterMap 支持 ASCII，会直接丢弃中文。</li>
 * </ul>
 * 与鸿蒙 TextInjector 的差异：scrcpy 无需锚点（焦点即设备侧当前输入框），setAnchor 为 no-op。
 *
 * @Author: taxiao
 * Github: https://github.com/taxiao213
 */
public final class ScrcpyTextChannel implements TextChannel {

    private static final Logger log = LoggerFactory.getLogger(ScrcpyTextChannel.class);
    /** 打字攒批间隔（与鸿蒙 TextInjector v1.0.3 的 80ms 对齐）。 */
    private static final long BATCH_DELAY_MS = 80;
    /** scrcpy 3.3.4 SET_CLIPBOARD 文本 UTF-8 最大字节数（256KB - 14B 头部）。 */
    static final int CLIPBOARD_TEXT_MAX_BYTES = (1 << 18) - 14;

    private final ScrcpyConnection connection;
    private final StringBuilder batch = new StringBuilder();
    private final ScheduledExecutorService scheduler;
    private final AtomicLong clipboardSeq = new AtomicLong(1);
    private ScheduledFuture<?> scheduledFlush;
    private boolean closed;

    ScrcpyTextChannel(ScrcpyConnection connection) {
        this.connection = connection;
        this.scheduler = Executors.newSingleThreadScheduledExecutor(r -> {
            Thread t = new Thread(r, "scrcpy-text");
            t.setDaemon(true);
            return t;
        });
    }

    @Override
    public synchronized void setAnchor(int x, int y) {
        // scrcpy 注入目标是设备侧当前焦点输入框，无需锚点
    }

    @Override
    public synchronized void append(String text) {
        if (closed || text.isEmpty()) {
            return;
        }
        batch.append(text);
        if (scheduledFlush == null || scheduledFlush.isDone()) {
            scheduledFlush = scheduler.schedule(this::safeFlush, BATCH_DELAY_MS, TimeUnit.MILLISECONDS);
        }
    }

    @Override
    public synchronized void injectNow(String text) {
        if (closed || text == null || text.isEmpty()) {
            return;
        }
        if (!batch.isEmpty()) {
            text = batch + text;
            batch.setLength(0);
        }
        send(text);
    }

    @Override
    public synchronized void paste(String text) {
        if (closed || text == null || text.isEmpty()) {
            return;
        }
        if (!batch.isEmpty()) {
            send(batch.toString());
            batch.setLength(0);
        }
        sendClipboardPaste(text);
    }

    @Override
    public synchronized void flushSync() {
        if (!batch.isEmpty()) {
            send(batch.toString());
            batch.setLength(0);
        }
    }

    @Override
    public synchronized void flush() {
        scheduler.execute(this::safeFlush);
    }

    @Override
    public synchronized void close() {
        closed = true;
        if (scheduledFlush != null) {
            scheduledFlush.cancel(false);
        }
        scheduler.shutdownNow();
        if (!batch.isEmpty()) {
            send(batch.toString());
            batch.setLength(0);
        }
    }

    private void safeFlush() {
        synchronized (this) {
            if (closed || batch.isEmpty()) {
                return;
            }
            String text = batch.toString();
            batch.setLength(0);
            send(text);
        }
    }

    /**
     * 含非 ASCII（中文/emoji/全角符号）或换行时走 SET_CLIPBOARD(paste=true)，
     * 纯单行 ASCII 走 INJECT_TEXT 分段注入。
     */
    private void send(String text) {
        if (needsClipboard(text)) {
            sendClipboardPaste(text);
            return;
        }
        for (String seg : splitUtf8(text, ControlMessageWriter.INJECT_TEXT_MAX_BYTES)) {
            try {
                connection.writer().writeInjectText(seg);
                log.debug("INJECT_TEXT ok ({} chars)", seg.length());
            } catch (IOException e) {
                log.warn("INJECT_TEXT failed: {}", e.toString());
                return;
            } catch (com.uniscrcpy.adapter.AdapterException e) {
                log.warn("INJECT_TEXT skipped (control socket not ready): {}", e.toString());
                return;
            }
        }
    }

    private void sendClipboardPaste(String text) {
        String payload = truncateUtf8(text, CLIPBOARD_TEXT_MAX_BYTES);
        if (payload.length() < text.length()) {
            log.warn("SET_CLIPBOARD truncated from {} to {} chars", text.length(), payload.length());
        }
        try {
            long seq = clipboardSeq.getAndIncrement();
            connection.noteSentClipboard(payload);
            connection.writer().writeSetClipboard(seq, true, payload);
            log.debug("SET_CLIPBOARD paste ok seq={} ({} chars)", seq, payload.length());
        } catch (IOException e) {
            log.warn("SET_CLIPBOARD paste failed: {}", e.toString());
        } catch (com.uniscrcpy.adapter.AdapterException e) {
            log.warn("SET_CLIPBOARD skipped (control socket not ready): {}", e.toString());
        }
    }

    /** 是否必须走剪贴板粘贴（含非 ASCII 字符或换行符）。包可见便于单测。 */
    static boolean needsClipboard(String text) {
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c > 0x7F || c == '\n' || c == '\r') {
                return true;
            }
        }
        return false;
    }

    /** 按 UTF-8 字节上限在码点边界截断，避免截断多字节字符或代理对。包可见便于单测。 */
    static String truncateUtf8(String text, int maxBytes) {
        int bytes = 0;
        for (int i = 0; i < text.length(); ) {
            int cp = text.codePointAt(i);
            int charCount = Character.charCount(cp);
            int cpBytes = new String(Character.toChars(cp)).getBytes(StandardCharsets.UTF_8).length;
            if (bytes + cpBytes > maxBytes) {
                return text.substring(0, i);
            }
            bytes += cpBytes;
            i += charCount;
        }
        return text;
    }

    /** UTF-8 字节上限内按字符边界切段；包可见便于单测。 */
    static List<String> splitUtf8(String text, int maxBytes) {
        List<String> out = new ArrayList<>();
        StringBuilder cur = new StringBuilder();
        int bytes = 0;
        for (int i = 0; i < text.length(); ) {
            int cp = text.codePointAt(i);
            int charCount = Character.charCount(cp);
            int cpBytes = new String(Character.toChars(cp)).getBytes(StandardCharsets.UTF_8).length;
            if (bytes + cpBytes > maxBytes && cur.length() > 0) {
                out.add(cur.toString());
                cur.setLength(0);
                bytes = 0;
            }
            cur.appendCodePoint(cp);
            bytes += cpBytes;
            i += charCount;
        }
        if (cur.length() > 0) {
            out.add(cur.toString());
        }
        return out;
    }
}
