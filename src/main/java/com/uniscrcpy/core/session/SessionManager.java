package com.uniscrcpy.core.session;

import com.uniscrcpy.adapter.Platform;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 会话注册表（多开锚点）：key = 平台:序列号。
 *
 * <p>M1 语义：跨设备多开（每台设备一个会话）；App 层窗口级"同设备单会话"策略不变。
 * M2 演进：key 追加 slot 支持 Android 同设备多开（独立端口 + scid），并把
 * App 的批量控制广播落在本类的 active() 之上。</p>
 *
 * @Author: taxiao
 * WeChat：他晓
 * Github: https://github.com/taxiao213
 */
public final class SessionManager implements AutoCloseable {

    private static final Logger log = LoggerFactory.getLogger(SessionManager.class);

    private final Map<String, MirrorSession> sessions = new ConcurrentHashMap<>();

    public static String keyOf(Platform platform, String serial) {
        return platform.name() + ":" + serial;
    }

    /** 会话成功建立后注册（slot 空串=首会话；Android 多开 slot 形如 "#2"）。 */
    public void register(MirrorSession session) {
        register(session, "");
    }

    public void register(MirrorSession session, String slot) {
        String key = keyOf(session.platform(), session.serial()) + (slot == null ? "" : slot);
        MirrorSession prev = sessions.put(key, session);
        if (prev != null) {
            log.warn("session key {} overwritten; closing previous", key);
            prev.close();
        }
    }

    public void unregister(Platform platform, String serial) {
        unregister(platform, serial, "");
    }

    public void unregister(Platform platform, String serial, String slot) {
        sessions.remove(keyOf(platform, serial) + (slot == null ? "" : slot));
    }

    public MirrorSession get(Platform platform, String serial) {
        return sessions.get(keyOf(platform, serial));
    }

    /** 同设备会话数（含各槽位；卡片「投屏中 ×N」用）。 */
    public long countBy(Platform platform, String serial) {
        String prefix = keyOf(platform, serial);
        return sessions.keySet().stream()
                .filter(k -> k.equals(prefix) || k.startsWith(prefix + "#"))
                .count();
    }

    /** 当前活跃会话快照（批量控制/状态聚合用）。 */
    public List<MirrorSession> active() {
        return List.copyOf(sessions.values());
    }

    public int count() {
        return sessions.size();
    }

    /** 关闭全部会话（应用退出）。 */
    @Override
    public void close() {
        sessions.values().forEach(MirrorSession::close);
        sessions.clear();
    }
}
