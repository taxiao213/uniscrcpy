package com.hnscrcpy.adapter.ios;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.net.StandardProtocolFamily;
import java.net.UnixDomainSocketAddress;
import java.nio.ByteBuffer;
import java.nio.channels.SocketChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayDeque;

/**
 * iphone-control daemon ctl.sock 持久控制连接（对齐 Android scrcpy 直写模式）。
 *
 * <p>旧实现每条控制事件新建一条 Unix socket 连接（连接 + daemon 串行处理 ≈ 30-230ms/条），
 * 拖拽 60Hz 事件在 controlExecutor 无界队列里积压 → 画面"卡住"→ 松手后爆发执行，
 * 手势时序被彻底破坏（按住上滑进主页失效）。</p>
 *
 * <p>本类对齐 Android 模式：</p>
 * <ol>
 *   <li><b>持久连接</b>：一条 ctl.sock 连接复用（daemon 支持单连接多请求，实测）；
 *       队列空闲 10s 自动断开，下次入队重连（daemon 重启自愈）。</li>
 *   <li><b>内部串行发送线程 + 有界队列</b>：ControlChannel 方法只入队（快返回），
 *       worker 逐条 写请求 → 读响应（防 socket 缓冲膨胀）。</li>
 *   <li><b>move 合并</b>：入队时队尾同为 touch move → 替换坐标（过时 move 无意义）；
 *       队列满（{@value #QUEUE_LIMIT}）→ 从队首丢 move（down/up/按钮永不丢）。
 *       daemon 吞吐 ~30ms/条，60Hz 输入靠合并收敛到实时。</li>
 * </ol>
 *
 * <p>协议：每行一个 JSON 请求，daemon 回一行 JSON。</p>
 *
 * @Author: taxiao
 * Github: https://github.com/taxiao213
 */
final class IosDaemonSock {

    private static final Logger log = LoggerFactory.getLogger(IosDaemonSock.class);

    /** 队列上限：拖拽爆发时超限丢最旧 move。 */
    private static final int QUEUE_LIMIT = 64;
    /** 队列空闲多久自动断开连接（daemon 侧连接资源有限）。 */
    private static final long IDLE_DISCONNECT_MS = 10_000;
    /** 单条请求等待响应上限（press_button 实测 ~1.2s，留 3s 余量）。 */
    private static final long RESP_TIMEOUT_MS = 3000;

    private final String sockPath;
    private final Object lock = new Object();
    /** 队列元素：String=op JSON 行；Long=停顿毫秒（App Switcher 手势的"滑到中部停住"语义）。 */
    private final ArrayDeque<Object> queue = new ArrayDeque<>();
    private Thread worker;
    private SocketChannel channel;
    private boolean running;
    /** 诊断计数：被合并掉的 move 数（日志观测积压程度）。 */
    private long mergedMoves;
    /** 诊断计数：队列满时被丢弃的事件数。 */
    private long droppedOverflow;

    IosDaemonSock(String sockPath) {
        this.sockPath = sockPath;
    }

    /** 相邻 move 采样合并的距离阈值（pt）：小于此距离视为过密冗余。 */
    private static final double MERGE_DIST_PT = 40.0;

    /** 入队一条 op JSON 行（快速返回，绝不阻塞调用线程）。 */
    void enqueue(String opLine) {
        synchronized (lock) {
            // move 合并仅在 worker 落后（队列有积压）且相邻采样过密（<40pt）时执行：
            // - 过密采样合并 = 去冗余，不影响手势识别
            // - 大跳变必须保留——快速手势的 move 轨迹形状是时序敏感的，
            //   只留最新坐标会让 daemon HID 手指瞬移、iOS 手势识别中断
            //   （实测：底缘上滑轨迹被吞 → 手势失效，2026-12 教训）
            boolean isMove = opLine.contains("\"phase\":\"move\"");
            if (isMove && queue.size() >= 2) {
                int[] last = lastMoveCoords();
                int[] now = moveCoords(opLine);
                if (last != null && now != null
                        && Math.hypot(now[0] - last[0], now[1] - last[1]) < MERGE_DIST_PT) {
                    removeLastMove();
                    mergedMoves++;
                }
            }
            while (queue.size() >= QUEUE_LIMIT) {
                if (!dropOldestMove()) {
                    queue.pollFirst();     // 全是 down/up 的极端场景，丢最旧保活
                }
                droppedOverflow++;
            }
            queue.addLast(opLine);
            if (worker == null || !worker.isAlive()) {
                startWorker();
            }
            lock.notifyAll();
        }
    }

    /**
     * 入队一段停顿（worker sleep，不产生设备事件）。
     * 用途：App Switcher 手势"上滑至屏幕中部后停住"——按住停顿期间 HID 会话保持。
     */
    void enqueuePause(long ms) {
        synchronized (lock) {
            queue.addLast(ms);
            if (worker == null || !worker.isAlive()) {
                startWorker();
            }
            lock.notifyAll();
        }
    }

    /** 解析 touch move op JSON 里的 x,y（非 move/解析失败返回 null）。 */
    private static int[] moveCoords(String op) {
        try {
            int xi = op.indexOf("\"x\":");
            int yi = op.indexOf("\"y\":");
            if (xi < 0 || yi < 0) {
                return null;
            }
            int xe = op.indexOf(',', xi);
            int ye = op.indexOf('}', yi);
            return new int[]{
                    Integer.parseInt(op.substring(xi + 4, xe > 0 ? xe : op.length()).trim()),
                    Integer.parseInt(op.substring(yi + 4, ye > 0 ? ye : op.length()).trim())
            };
        } catch (Exception e) {
            return null;
        }
    }

    /** 从队尾向队首找最近的 touch move op（跳过 pause 条目），返回其坐标；新手势/无 move 返回 null。 */
    private int[] lastMoveCoords() {
        var it = queue.descendingIterator();
        while (it.hasNext()) {
            Object item = it.next();
            if (item instanceof String s && s.contains("\"phase\":\"move\"")) {
                return moveCoords(s);
            }
            if (item instanceof Long) {
                return null; // pause 之后的 move 序列是新手势，不可跨它合并
            }
        }
        return null;
    }

    private void removeLastMove() {
        var it = queue.descendingIterator();
        while (it.hasNext()) {
            Object item = it.next();
            if (item instanceof String s && s.contains("\"phase\":\"move\"")) {
                it.remove();
                return;
            }
            if (item instanceof Long) {
                return;
            }
        }
    }

    /** 队首开始丢 move（down/up/按钮/停顿保留——手势骨架不可断）。 */
    private boolean dropOldestMove() {
        var it = queue.iterator();
        while (it.hasNext()) {
            Object item = it.next();
            if (item instanceof String s && s.contains("\"phase\":\"move\"")) {
                it.remove();
                return true;
            }
        }
        return false;
    }

    private void startWorker() {
        running = true;
        worker = new Thread(this::workLoop, "ios-ctl-sock");
        worker.setDaemon(true);
        worker.start();
        Thread reader = new Thread(this::readLoop, "ios-ctl-sock-reader");
        reader.setDaemon(true);
        reader.start();
    }

    private void workLoop() {
        while (running) {
            Object item = null;
            synchronized (lock) {
                while (queue.isEmpty() && running) {
                    try {
                        // 空闲超时：断开连接省 daemon 资源；有入队会被 notify
                        lock.wait(IDLE_DISCONNECT_MS);
                        if (queue.isEmpty()) {
                            disconnectQuietly();
                        }
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                        return;
                    }
                }
                item = queue.pollFirst();
            }
            if (item == null) {
                continue;
            }
            if (item instanceof Long pauseMs) {
                try {
                    Thread.sleep(pauseMs);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
                continue;
            }
            dispatch((String) item);
        }
        disconnectQuietly();
    }

    /**
     * 响应消费线程（与写线程分离）。
     * 实测教训（2026-12）：旧实现"写一条 → 阻塞读响应 → 下一条"把 touch down 的
     * 响应等待（~200ms+）插进 down 与 up 之间，HID 按压间隔被拖到长按阈值边缘 →
     * 点击随机失效（"点好几次才触发"）。读写分离后 write 零阻塞，手势时序精准；
     * TCP 顺序保证 daemon 按发送序执行，响应错位读取无害（仅用于防缓冲膨胀）。
     */
    private void readLoop() {
        ByteBuffer one = ByteBuffer.allocate(1);
        while (running) {
            SocketChannel ch = channel;
            if (ch == null || !ch.isOpen()) {
                try {
                    Thread.sleep(100);
                } catch (InterruptedException e) {
                    return;
                }
                continue;
            }
            try {
                ch.configureBlocking(false);
                one.clear().limit(1);
                int n = ch.read(one);
                if (n < 0) {
                    disconnectQuietly();   // daemon 关连接 → 写线程下次重连
                    continue;
                }
                // 读到即丢弃（响应内容只防缓冲膨胀，不参与控制逻辑）
            } catch (Exception e) {
                disconnectQuietly();
            }
        }
    }

    /** 只写不读（响应由 readLoop 消费）；失败重连一次，再失败丢条目（触摸事件可容忍）。 */
    private void dispatch(String op) {
        for (int attempt = 0; attempt < 2; attempt++) {
            try {
                ensureConnected();
                ByteBuffer buf = StandardCharsets.UTF_8.encode(op + "\n");
                while (buf.hasRemaining()) {
                    if (channel.write(buf) < 0) {
                        throw new IOException("write EOF");
                    }
                }
                return;
            } catch (Exception e) {
                disconnectQuietly();
                if (attempt == 1) {
                    log.debug("ctl.sock dispatch failed, dropped: {} ({})", op, e.toString());
                }
            }
        }
    }

    private void ensureConnected() throws IOException {
        if (channel != null && channel.isOpen()) {
            return;
        }
        channel = SocketChannel.open(StandardProtocolFamily.UNIX);
        channel.connect(UnixDomainSocketAddress.of(Path.of(sockPath)));
    }

    /** 读一行（'\n' 结束）；超时返回空串（响应丢失不影响下一条）。 */
    private String readLine(long timeoutMs) throws IOException {
        ByteBuffer one = ByteBuffer.allocate(1);
        StringBuilder sb = new StringBuilder(96);
        long deadline = System.nanoTime() + timeoutMs * 1_000_000L;
        channel.configureBlocking(false);
        try {
            while (System.nanoTime() < deadline) {
                one.clear().limit(1);
                int n = channel.read(one);
                if (n < 0) {
                    throw new IOException("read EOF");
                }
                if (n == 0) {
                    if (sb.length() > 0) {
                        break; // 已有部分数据且暂无新数据 → 视为一行
                    }
                    try {
                        Thread.sleep(5);
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                        break;
                    }
                    continue;
                }
                byte b = one.get(0);
                if (b == '\n') {
                    break;
                }
                sb.append((char) (b & 0xFF));
            }
        } finally {
            channel.configureBlocking(true);
        }
        return sb.toString();
    }

    private void disconnectQuietly() {
        synchronized (lock) {
            if (channel != null) {
                try {
                    channel.close();
                } catch (IOException ignored) {
                    // 关闭失败无需处理
                }
                channel = null;
            }
        }
    }

    void shutdown() {
        running = false;
        synchronized (lock) {
            lock.notifyAll();
        }
        if (worker != null) {
            worker.interrupt();
        }
        disconnectQuietly();
    }

    /** 诊断快照（日志/自测用）。 */
    synchronized String stats() {
        return "queue=" + queue.size() + " mergedMoves=" + mergedMoves
                + " droppedOverflow=" + droppedOverflow;
    }
}
