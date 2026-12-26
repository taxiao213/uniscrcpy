package com.uniscrcpy.adapter.ios.mdns;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.net.DatagramPacket;
import java.net.InetAddress;
import java.net.MulticastSocket;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Function;

/**
 * mDNS 应答器：加入 224.0.0.251:5353 组，监听查询，
 * 命中 _airplay/_raop 时以 advertiser 给出的记录集应答（组播回组——RFC 6762
 * 标准行为；旧单播回源实现 iPhone 的 Bonjour 栈收不到，实测屏幕镜像列表
 * 不出现，2026-12-23）。
 *
 * <p>简化实现：不做 NSEC/known-answer 冲突消解；TTL 4500s 周期补发由
 * 调用方决定是否启用（iPhone 端浏览时主动查询，应答即被发现）。</p>
 *
 * @Author: taxiao
 * Github: https://github.com/taxiao213
 */
public final class DnsResponder implements AutoCloseable {

    private static final Logger log = LoggerFactory.getLogger(DnsResponder.class);
    static final String MDNS_GROUP = "224.0.0.251";
    static final int MDNS_PORT = 5353;
    private static final int BUF_LEN = 4096;

    private final Function<String, List<DnsPacket.Record>> queryHandler;
    private final AtomicBoolean running = new AtomicBoolean(false);
    private MulticastSocket socket;
    private Thread receiveThread;
    private java.util.concurrent.ScheduledExecutorService announcer;
    private volatile List<DnsPacket.Record> announceRecords = List.of();
    private volatile java.net.InetAddress bindInterface;

    public DnsResponder(Function<String, List<DnsPacket.Record>> queryHandler) {
        this.queryHandler = queryHandler;
    }

    public void start() throws IOException {
        start(null);
    }

    /** 启动 mDNS 应答器；localIp 非空时优先绑定该 IPv4 局域网网卡（规避 Windows 虚拟网卡抢占）。 */
    public void start(InetAddress localIp) throws IOException {
        if (!running.compareAndSet(false, true)) {
            return;
        }
        try {
            socket = new MulticastSocket(null);
            socket.setReuseAddress(true);
            socket.bind(new java.net.InetSocketAddress(MDNS_PORT));
            socket.setLoopbackMode(true);
            InetAddress group = InetAddress.getByName(MDNS_GROUP);
            boolean joined = false;
            if (localIp != null) {
                try {
                    java.net.NetworkInterface ni = java.net.NetworkInterface.getByInetAddress(localIp);
                    if (ni != null && ni.isUp() && ni.supportsMulticast()) {
                        socket.setNetworkInterface(ni);
                        socket.joinGroup(new java.net.InetSocketAddress(group, MDNS_PORT), ni);
                        bindInterface = localIp;
                        joined = true;
                        log.info("mDNS 应答器已绑定网卡 {} ({}) 加入组 {}:{}",
                                ni.getName(), localIp.getHostAddress(), MDNS_GROUP, MDNS_PORT);
                    }
                } catch (IOException e) {
                    log.warn("mDNS 绑定指定网卡 {} 失败，回退默认组播接口: {}",
                            localIp.getHostAddress(), e.toString());
                }
            }
            if (!joined) {
                socket.joinGroup(group);
                log.info("mDNS 应答器已启动（默认接口，组 {}:{}）", MDNS_GROUP, MDNS_PORT);
            }
        } catch (IOException e) {
            running.set(false);
            if (socket != null) {
                socket.close();
                socket = null;
            }
            throw e;
        }
        receiveThread = new Thread(this::receiveLoop, "mdns-responder");
        receiveThread.setDaemon(true);
        receiveThread.start();
    }

    /** 收到 AirPlay/RAOP 查询的日志限流间隔（屏幕镜像列表打开时查询密集，避免刷屏）。 */
    private static final long QUERY_LOG_INTERVAL_MS = 5_000;
    private volatile long lastQueryLogAt;

    private void receiveLoop() {
        byte[] buf = new byte[BUF_LEN];
        while (running.get()) {
            DatagramPacket pkt = new DatagramPacket(buf, buf.length);
            try {
                socket.receive(pkt);
                byte[] data = new byte[pkt.getLength()];
                System.arraycopy(buf, 0, data, 0, pkt.getLength());
                List<String> names = DnsPacket.decodeQueryNames(data);
                boolean wantAirplay = names.stream().anyMatch(n -> n.contains("_airplay"));
                boolean wantRaop = names.stream().anyMatch(n -> n.contains("_raop"));
                if (!wantAirplay && !wantRaop) {
                    continue;
                }
                String matched = matchingNames(names);
                long now = System.currentTimeMillis();
                if (now - lastQueryLogAt >= QUERY_LOG_INTERVAL_MS) {
                    lastQueryLogAt = now;
                    log.info("收到 mDNS 查询: {} from {}", matched,
                            pkt.getAddress().getHostAddress());
                }
                List<DnsPacket.Record> records = queryHandler.apply(matched);
                if (records.isEmpty()) {
                    continue;
                }
                byte[] resp = DnsPacket.encodeResponse(records);
                // 应答发回组播组（RFC 6762 标准行为，与 macOS 系统 AirPlay 接收端
                // 一致——iPhone 的 Bonjour 栈只可靠接收组播应答；旧单播回源实现
                // iPhone 实测收不到）。出接口由 setNetworkInterface 或默认路由决定
                socket.send(new DatagramPacket(resp, resp.length,
                        InetAddress.getByName(MDNS_GROUP), MDNS_PORT));
                log.info("已应答 mDNS 查询（{} -> 组播 {}B）", matched, resp.length);
            } catch (IOException e) {
                if (running.get()) {
                    log.debug("mDNS 收发异常: {}", e.getMessage());
                }
            }
        }
    }

    /**
     * 汇总同一查询包内命中的所有 _airplay / _raop 服务名。
     * 此前仅返回第一个匹配项：当 iPhone 同包查询 _raop 与 _airplay 时会漏答 _airplay，
     * 导致屏幕镜像列表不出现 uniscrcpy（2026-12-26 Windows 实测定位）。
     */
    static String matchingNames(List<String> names) {
        StringBuilder sb = new StringBuilder();
        for (String n : names) {
            if (n.contains("_airplay") || n.contains("_raop")) {
                if (sb.length() > 0) {
                    sb.append(',');
                }
                sb.append(n);
            }
        }
        return sb.toString();
    }

    /** 主动多播一次宣告并启动周期补发（服务上线及每 10s 补发，确保 iPhone 随时可见）。 */
    public void announce(List<DnsPacket.Record> records) {
        this.announceRecords = records == null ? List.of() : List.copyOf(records);
        sendAnnounce();
        if (announcer == null && !this.announceRecords.isEmpty()) {
            announcer = java.util.concurrent.Executors.newSingleThreadScheduledExecutor(r -> {
                Thread t = new Thread(r, "mdns-announce");
                t.setDaemon(true);
                return t;
            });
            announcer.scheduleAtFixedRate(this::sendAnnounce, 10, 10, java.util.concurrent.TimeUnit.SECONDS);
        }
    }

    private final AtomicBoolean firstAnnounceLogged = new AtomicBoolean(false);
    private final AtomicBoolean announceFailLogged = new AtomicBoolean(false);

    private void sendAnnounce() {
        List<DnsPacket.Record> recs = this.announceRecords;
        if (!running.get() || socket == null || recs.isEmpty()) {
            return;
        }
        try {
            byte[] resp = DnsPacket.encodeResponse(recs);
            socket.send(new DatagramPacket(resp, resp.length,
                    InetAddress.getByName(MDNS_GROUP), MDNS_PORT));
            if (firstAnnounceLogged.compareAndSet(false, true)) {
                log.info("mDNS 主动宣告已发送（组播 {}B，每 10s 补发）", resp.length);
            }
        } catch (IOException e) {
            if (announceFailLogged.compareAndSet(false, true)) {
                log.warn("mDNS 宣告失败: {}", e.toString());
            } else {
                log.debug("mDNS 宣告失败: {}", e.getMessage());
            }
        }
    }

    @Override
    public void close() {
        if (!running.compareAndSet(true, false)) {
            return;
        }
        if (announcer != null) {
            announcer.shutdownNow();
            announcer = null;
        }
        if (socket != null) {
            socket.close();
            socket = null;
        }
    }
}
