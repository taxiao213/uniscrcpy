package com.uniscrcpy.adapter.ios;

import com.uniscrcpy.adapter.ios.crypto.IosKeys;
import com.uniscrcpy.adapter.ios.mdns.AirPlayAdvertiser;
import com.uniscrcpy.adapter.ios.mdns.DnsResponder;
import com.uniscrcpy.adapter.ios.session.AirPlayReceiverService;
import com.uniscrcpy.adapter.ios.session.MirroringStreamParser;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.NetworkInterface;
import java.util.Enumeration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * iOS AirPlay 接收端总控：接收端 TCP 服务 + mDNS 宣告/应答 的生命周期所有者。
 * 每个连接进来的 iPhone 发送端 = 一台"设备"（serial = 远端地址）。
 *
 * @Author: taxiao
 * Github: https://github.com/taxiao213
 */
public final class IosAirPlayManager implements AirPlayReceiverService.Listener {

    private static final Logger log = LoggerFactory.getLogger(IosAirPlayManager.class);
    public static final int DEFAULT_PORT = 7100;

    private final int port;
    private final String deviceName;
    private final IosKeys identity;
    private final Map<String, SessionState> sessions = new ConcurrentHashMap<>();
    private volatile AirPlayReceiverService receiver;
    private volatile DnsResponder responder;
    private volatile AirPlayAdvertiser advertiser;
    private volatile Runnable onDevicesChanged;

    /** 每个发送端会话的帧缓冲（IosConnection 消费）。 */
    public static final class SessionState {
        public volatile boolean streamReady = false;
        public volatile boolean ended = false;
        public final java.util.concurrent.BlockingQueue<byte[]> frames = new java.util.concurrent.LinkedBlockingQueue<>(64);
    }

    public IosAirPlayManager(int port, String deviceName, IosKeys identity) {
        this.port = port;
        this.deviceName = deviceName;
        this.identity = identity;
    }

    /** 启动接收端 + mDNS。失败抛 IOException（UI 层降级提示）。 */
    public synchronized void start() throws IOException {
        if (receiver != null && receiver.isRunning()) {
            return;
        }
        Inet4Address local = pickLocalIpv4();
        String deviceId = AirPlayAdvertiser.deviceIdFromHost(local, port);
        advertiser = new AirPlayAdvertiser(deviceName, deviceId, port,
                AirPlayAdvertiser.b64(identity.publicKeyRaw()),
                deviceName.toLowerCase().replaceAll("[^a-z0-9-]", "-") + ".local.",
                AirPlayAdvertiser.ipv4Bytes(local));

        receiver = new AirPlayReceiverService(port, identity, deviceName,
                advertiser, new MirroringStreamParser(false), this);
        receiver.start();

        responder = new DnsResponder(query -> advertiser.answerRecords(
                query.contains("_airplay"), query.contains("_raop")));
        responder.start();
        responder.announce(advertiser.answerRecords(true, true));
        log.info("iOS AirPlay 服务就绪：port={} name={} deviceId={}", port, deviceName, deviceId);
    }

    @Override
    public void onSenderConnected(String remoteAddr) {
        sessions.put(remoteAddr, new SessionState());
        notifyChanged();
    }

    @Override
    public void onStreamReady(String remote) {
        SessionState st = sessions.get(remote);
        if (st != null) {
            st.streamReady = true;
        }
    }

    @Override
    public void onVideo(String remote, byte[] annexB) {
        routeVideo(remote, false, annexB);
    }

    @Override
    public void onStreamEnded(String remote) {
        SessionState st = sessions.get(remote);
        if (st != null) {
            st.ended = true;
        }
    }

    /** AirPlaySessionHandler 的视频帧实际落点（因 Listener 复用，按当前活跃流路由）。 */
    @Override
    public void onSenderDisconnected(String remoteAddr) {
        SessionState st = sessions.remove(remoteAddr);
        if (st != null) {
            st.ended = true;
            st.frames.clear();
        }
        notifyChanged();
    }

    /** 视频帧路由（receiver 的 Listener 回调直接进这里）。 */
    public void routeVideo(String remote, boolean ready, byte[] annexB) {
        SessionState st = sessions.get(remote);
        if (st == null) {
            return;
        }
        if (ready) {
            st.streamReady = true;
            return;
        }
        if (annexB != null) {
            st.frames.offer(annexB); // 队满丢弃最旧（投屏丢帧优于卡死）
        }
    }

    private void notifyChanged() {
        Runnable cb = onDevicesChanged;
        if (cb != null) {
            cb.run();
        }
    }

    public SessionState sessionOf(String remote) {
        return sessions.get(remote);
    }

    public List<String> connectedSenders() {
        return List.copyOf(sessions.keySet());
    }

    public void setOnDevicesChanged(Runnable cb) {
        this.onDevicesChanged = cb;
    }

    public synchronized void stop() {
        if (responder != null) {
            responder.close();
            responder = null;
        }
        if (receiver != null) {
            receiver.close();
            receiver = null;
        }
        sessions.clear();
    }

    private static Inet4Address pickLocalIpv4() throws IOException {
        Enumeration<NetworkInterface> nis = NetworkInterface.getNetworkInterfaces();
        Inet4Address fallback = null;
        while (nis.hasMoreElements()) {
            NetworkInterface ni = nis.nextElement();
            if (!ni.isUp() || ni.isLoopback()) {
                continue;
            }
            Enumeration<InetAddress> addrs = ni.getInetAddresses();
            while (addrs.hasMoreElements()) {
                InetAddress a = addrs.nextElement();
                if (a instanceof Inet4Address v4) {
                    if (a.isSiteLocalAddress()) {
                        return v4;
                    }
                    fallback = fallback == null ? v4 : fallback;
                }
            }
        }
        if (fallback == null) {
            throw new IOException("无可用 IPv4 网络接口（AirPlay 发现需要局域网）");
        }
        return fallback;
    }
}
