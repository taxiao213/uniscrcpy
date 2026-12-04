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

/**
 * Android 文本通道：INJECT_TEXT 整段注入（走设备焦点输入框，天然支持中文）。
 * 与鸿蒙 TextInjector 的差异：scrcpy 无需锚点（焦点即设备侧当前输入框），
 * setAnchor 为 no-op；单条 INJECT_TEXT ≤300 UTF-8 字节，超长分段。
 *
 * @Author: taxiao
 * Github: https://github.com/taxiao213
 */
public final class ScrcpyTextChannel implements TextChannel {

    private static final Logger log = LoggerFactory.getLogger(ScrcpyTextChannel.class);
    /** 打字攒批间隔（与鸿蒙 TextInjector v1.0.3 的 80ms 对齐）。 */
    private static final long BATCH_DELAY_MS = 80;

    private final ScrcpyConnection connection;
    private final StringBuilder batch = new StringBuilder();
    private final ScheduledExecutorService scheduler;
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
        if (closed || text.isEmpty()) {
            return;
        }
        if (!batch.isEmpty()) {
            text = batch + text;
            batch.setLength(0);
        }
        send(text);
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

    /** 分段注入（每段 ≤300 UTF-8 字节，按字符边界切）。 */
    private void send(String text) {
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
