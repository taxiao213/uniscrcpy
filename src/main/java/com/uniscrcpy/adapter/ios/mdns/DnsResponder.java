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

    public DnsResponder(Function<String, List<DnsPacket.Record>> queryHandler) {
        this.queryHandler = queryHandler;
    }

    public void start() throws IOException {
        if (!running.compareAndSet(false, true)) {
            return;
        }
        socket = new MulticastSocket(MDNS_PORT);
        // 无参 joinGroup 加入系统默认组播接口（=默认路由接口，当前 en0，与 iPhone
        // 同网段）——2026-12-23 实测此配置可收到 iPhone 的组播查询。曾试验对所有
        // 接口显式 join（InetSocketAddress+NetworkInterface 形式）在 macOS JDK 26
        // 上反而收不到任何包，已回退
        socket.setLoopbackMode(true);
        InetAddress group = InetAddress.getByName(MDNS_GROUP);
        socket.joinGroup(group);
        receiveThread = new Thread(this::receiveLoop, "mdns-responder");
        receiveThread.setDaemon(true);
        receiveThread.start();
        log.info("mDNS 应答器已启动（组 {}:{}）", MDNS_GROUP, MDNS_PORT);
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
                // 收到查询的可观测日志（限流）：屏幕镜像列表打不开时，先看此条
                // 是否出现——出现=组播入站正常，问题在应答路径；不出现=入站被拦
                // （典型：macOS 本地网络权限未授予运行时进程）
                long now = System.currentTimeMillis();
                if (now - lastQueryLogAt >= QUERY_LOG_INTERVAL_MS) {
                    lastQueryLogAt = now;
                    log.info("收到 mDNS 查询: {} from {}", matchingName(names),
                            pkt.getAddress().getHostAddress());
                }
                List<DnsPacket.Record> records = queryHandler.apply(matchingName(names));
                if (records.isEmpty()) {
                    continue;
                }
                byte[] resp = DnsPacket.encodeResponse(records);
                // 应答发回组播组（RFC 6762 标准行为，与 macOS 系统 AirPlay 接收端
                // 一致——iPhone 的 Bonjour 栈只可靠接收组播应答；旧单播回源实现
                // iPhone 实测收不到）。出接口由内核按目标组播路由选（默认 en0）
                socket.send(new DatagramPacket(resp, resp.length,
                        InetAddress.getByName(MDNS_GROUP), MDNS_PORT));
                log.info("已应答 mDNS 查询（组播 {}B）——iPhone 列表仍未出现时排查本地网络权限",
                        resp.length);
            } catch (IOException e) {
                if (running.get()) {
                    log.debug("mDNS 收发异常: {}", e.getMessage());
                }
            }
        }
    }

    private String matchingName(List<String> names) {
        for (String n : names) {
            if (n.contains("_airplay") || n.contains("_raop")) {
                return n;
            }
        }
        return "";
    }

    /** 主动多播一次宣告（服务上线/上线后周期补发）。 */
    public void announce(List<DnsPacket.Record> records) {
        if (!running.get()) {
            return;
        }
        try {
            byte[] resp = DnsPacket.encodeResponse(records);
            socket.send(new DatagramPacket(resp, resp.length,
                    InetAddress.getByName(MDNS_GROUP), MDNS_PORT));
        } catch (IOException e) {
            log.debug("mDNS 宣告失败: {}", e.getMessage());
        }
    }

    @Override
    public void close() {
        if (!running.compareAndSet(true, false)) {
            return;
        }
        socket.close();
    }
}
