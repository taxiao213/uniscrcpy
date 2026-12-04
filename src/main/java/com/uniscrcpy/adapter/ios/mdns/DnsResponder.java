package com.uniscrcpy.adapter.ios.mdns;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.net.DatagramPacket;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.MulticastSocket;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Function;

/**
 * mDNS 应答器：加入 224.0.0.251:5353 组，监听查询，
 * 命中 _airplay/_raop 时以 advertiser 给出的记录集应答（多播回组内）。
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
        socket.setLoopbackMode(true); // 本机回环收发（自测/同机发送端）
        InetAddress group = InetAddress.getByName(MDNS_GROUP);
        socket.joinGroup(group);
        receiveThread = new Thread(this::receiveLoop, "mdns-responder");
        receiveThread.setDaemon(true);
        receiveThread.start();
        log.info("mDNS 应答器已启动（组 {}:{}）", MDNS_GROUP, MDNS_PORT);
    }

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
                List<DnsPacket.Record> records = queryHandler.apply(matchingName(names));
                if (records.isEmpty()) {
                    continue;
                }
                byte[] resp = DnsPacket.encodeResponse(records);
                InetSocketAddress target = (InetSocketAddress) pkt.getSocketAddress();
                socket.send(new DatagramPacket(resp, resp.length, target.getAddress(), target.getPort()));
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
