package com.hnscrcpy.ui;

import java.time.LocalTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;

/**
 * 控制中心运行日志环形缓冲（最近 200 条）。App 关键事件（设备上下线、无线
 * 连接结果、会话开关）推入；视图定时拉取渲染。
 *
 * @Author: taxiao
 * Github: https://github.com/taxiao213
 */
public final class UiLog {

    /** 日志级别（着色用）。 */
    public enum Level { INFO, WARN, ERROR }

    public record Entry(LocalTime time, Level level, String message) {
        String timeText() {
            return time.format(DateTimeFormatter.ofPattern("HH:mm:ss"));
        }
    }

    private static final int MAX = 200;
    private static final Deque<Entry> BUFFER = new ArrayDeque<>();

    private UiLog() {
    }

    public static void info(String msg) {
        add(Level.INFO, msg);
    }

    public static void warn(String msg) {
        add(Level.WARN, msg);
    }

    public static void error(String msg) {
        add(Level.ERROR, msg);
    }

    private static synchronized void add(Level level, String msg) {
        BUFFER.addLast(new Entry(LocalTime.now(), level, msg));
        while (BUFFER.size() > MAX) {
            BUFFER.pollFirst();
        }
    }

    /** 快照（最近的在前由视图自行反转）。 */
    public static synchronized List<Entry> snapshot() {
        return new ArrayList<>(BUFFER);
    }
}
