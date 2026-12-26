package com.uniscrcpy.adapter.ios;

import com.uniscrcpy.adapter.ios.crypto.IosKeys;
import com.uniscrcpy.adapter.ios.mdns.AirPlayAdvertiser;
import com.uniscrcpy.adapter.ios.mdns.BonjourRegistrar;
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
    /** mirror 流取证文件写入上限（字节）——防 /tmp 撑爆（2026-12-25 曾写至 192MB）。 */
    static final long TAP_CAP_BYTES = 32L * 1024 * 1024;

    private final int port;
    private final String deviceName;
    private final IosKeys identity;
    private final Map<String, SessionState> sessions = new ConcurrentHashMap<>();
    /** 最近连接且未结束的 AirPlay 发送端（单设备 mirror TCP 路由目标）。 */
    private volatile String latestSender;
    private volatile AirPlayReceiverService receiver;
    private volatile DnsResponder responder;
    /** macOS 系统 Bonjour 注册代理（优先于 DnsResponder，见 start() 内注释）。 */
    private volatile BonjourRegistrar registrar;
    private volatile AirPlayAdvertiser advertiser;
    private volatile Runnable onDevicesChanged;

    /** 每个发送端会话的帧缓冲（IosConnection 消费）。 */
    public static final class SessionState {
        private static final int GOP_MAX_FRAMES = 300;           // 30fps ≈ 10s，避免长连接回放大量旧画面
        private static final long GOP_MAX_BYTES = 16L * 1024 * 1024;

        public volatile boolean streamReady = false;
        public volatile boolean ended = false;
        /** 最近一条 SPS/PPS（Annex B）与最近一个 IDR（Annex B）。 */
        public volatile byte[] lastParamSets;
        public volatile byte[] lastIdr;
        /**
         * 连续 GOP 缓存（[params, IDR, P1, P2, ...]）：先连 AirPlay 再点投屏时，
         * 旧逻辑 clear() 后只播旧 IDR 再接最新 P 帧会导致 H.264 frame_num 断层、
         * FFmpeg 用全零帧填充参考槽（绿屏花屏）。超上限时整体作废并标记 truncated，
         * 绝不保留半截 GOP 制造 frame_num 断层与花屏（2026-12-25 14:04 截图实锤）。
         */
        private final Object gopLock = new Object();
        private final java.util.ArrayDeque<byte[]> gop = new java.util.ArrayDeque<>();
        private long gopBytes;
        private boolean gopHasIdr;
        private boolean gopTruncated;
        private boolean consuming;
        /**
         * 异步低延迟单解码器（跨平台 Windows / Linux / macOS）：
         * - 在独立后台线程解码，绝不阻塞 AirPlay TCP 收包线程；
         * - 投屏窗口打开时直接推送 VideoFrame 到 DecoderPump（零双解、零 JPEG 往返）；
         * - 关窗期间继续保持 H.264 参考链热备，重开窗口秒出最新画面（零黑屏/快放/花屏）。
         */
        private final java.util.concurrent.ArrayBlockingQueue<byte[]> decodeQueue =
                new java.util.concurrent.ArrayBlockingQueue<>(120);
        private final Object decodeStartLock = new Object();
        private volatile boolean decodeEnabled;
        private volatile boolean decodeStop;
        private volatile boolean decodeDropUntilIdr;
        private volatile Thread decodeThread;
        private volatile com.uniscrcpy.core.decode.VideoFrame lastDecodedFrame;
        private volatile java.util.function.Consumer<com.uniscrcpy.core.decode.VideoFrame> decodedSink;
        /** 保留向后兼容的公开字段（供旧测试/调用方读取）；实际热备路径已直通 VideoFrame。 */
        private volatile byte[] latestJpeg;
        private volatile long latestJpegSeq;
        public final java.util.concurrent.BlockingQueue<byte[]> frames = new java.util.concurrent.LinkedBlockingQueue<>(256);

        void enableAsyncDecode(String remoteLabel) {
            synchronized (decodeStartLock) {
                if (decodeEnabled || decodeStop) {
                    return;
                }
                decodeEnabled = true;
                Thread t = new Thread(this::decodeLoop, "airplay-dec-" + remoteLabel);
                t.setDaemon(true);
                decodeThread = t;
                t.start();
            }
        }

        void recordFrame(byte[] annexB) {
            boolean isParams = com.uniscrcpy.core.decode.H264Decoder.isParameterSets(annexB);
            boolean isIdr = !isParams && containsIdrNal(annexB);
            synchronized (gopLock) {
                if (isParams) {
                    lastParamSets = annexB;
                } else if (isIdr) {
                    lastIdr = annexB;
                    gop.clear();
                    gopBytes = 0;
                    gopTruncated = false;
                    if (lastParamSets != null) {
                        gop.addLast(lastParamSets);
                        gopBytes += lastParamSets.length;
                    }
                    gop.addLast(annexB);
                    gopBytes += annexB.length;
                    gopHasIdr = true;
                    streamReady = true;
                } else if (gopHasIdr && !gopTruncated) {
                    if (gop.size() < GOP_MAX_FRAMES && gopBytes + annexB.length <= GOP_MAX_BYTES) {
                        gop.addLast(annexB);
                        gopBytes += annexB.length;
                    } else {
                        gop.clear();
                        gopBytes = 0;
                        gopTruncated = true;
                    }
                }
                if (consuming) {
                    while (!frames.offer(annexB)) {
                        frames.poll();
                    }
                } else {
                    while (frames.size() >= 1) {
                        frames.poll();
                    }
                    frames.offer(annexB);
                }
            }
            if (decodeEnabled) {
                enqueueDecode(annexB, isParams, isIdr);
            }
        }

        private void enqueueDecode(byte[] annexB, boolean isParams, boolean isIdr) {
            if (decodeDropUntilIdr && !isParams && !isIdr) {
                return;
            }
            if (isParams || isIdr) {
                decodeDropUntilIdr = false;
            }
            if (!decodeQueue.offer(annexB)) {
                // 低配 CPU 解码严重积压时整体重置，等待下一个完整 IDR（避免断链花屏）
                decodeQueue.clear();
                if (isParams || isIdr) {
                    byte[] ps = lastParamSets;
                    if (!isParams && ps != null) {
                        decodeQueue.offer(ps);
                    }
                    decodeQueue.offer(annexB);
                    decodeDropUntilIdr = false;
                } else {
                    decodeDropUntilIdr = true;
                    log.debug("AirPlay decode queue full, waiting for next IDR");
                }
            }
        }

        private void decodeLoop() {
            com.uniscrcpy.core.decode.H264Decoder decoder = null;
            byte[] decoderParams = null;
            boolean needIdr = true;
            try {
                while (!decodeStop) {
                    byte[] annexB = decodeQueue.take();
                    if (com.uniscrcpy.core.decode.H264Decoder.isParameterSets(annexB)) {
                        if (decoder != null && java.util.Arrays.equals(decoderParams, annexB)) {
                            continue;
                        }
                        if (decoder != null) {
                            decoder.close();
                            decoder = null;
                        }
                        decoderParams = annexB;
                        lastDecodedFrame = null;
                        needIdr = true;
                        continue;
                    }
                    if (needIdr) {
                        if (!containsIdrNal(annexB) || decoderParams == null) {
                            continue;
                        }
                        decoder = new com.uniscrcpy.core.decode.H264Decoder(decoderParams, true);
                        needIdr = false;
                    }
                    if (decoder == null) {
                        continue;
                    }
                    try {
                        com.uniscrcpy.core.decode.VideoFrame f = decoder.decode(annexB);
                        if (f != null) {
                            lastDecodedFrame = f;
                            var cb = decodedSink;
                            if (cb != null) {
                                cb.accept(f);
                            }
                        }
                    } catch (RuntimeException e) {
                        log.debug("AirPlay async decode failed, resetting until next IDR: {}", e.toString());
                        decoder.close();
                        decoder = null;
                        needIdr = true;
                    }
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            } finally {
                if (decoder != null) {
                    decoder.close();
                }
                lastDecodedFrame = null;
            }
        }

        public com.uniscrcpy.core.decode.VideoFrame lastDecodedFrame() {
            return lastDecodedFrame;
        }

        public boolean isAsyncDecodeEnabled() {
            return decodeEnabled;
        }

        /** 绑定/解绑直通渲染回调；绑定时若有已解热备帧则立即推一帧（重开秒出画面）。 */
        public void setDecodedSink(java.util.function.Consumer<com.uniscrcpy.core.decode.VideoFrame> sink) {
            this.decodedSink = sink;
            if (sink != null) {
                com.uniscrcpy.core.decode.VideoFrame f = lastDecodedFrame;
                if (f != null) {
                    sink.accept(f);
                }
            }
        }

        /** 是否需要走热备续播（GOP 已超限作废但热备解码器仍在运行）。 */
        public boolean shouldUseWarmRelay() {
            synchronized (gopLock) {
                return gopTruncated && lastDecodedFrame != null;
            }
        }

        public void setRelayJpeg(boolean relay) {
            // 直通 VideoFrame 后不再需要 JPEG 编码；保留空方法兼容既有调用。
        }

        public byte[] latestJpeg() {
            return latestJpeg;
        }

        public long latestJpegSeq() {
            return latestJpegSeq;
        }

        void closeWarmDecoder() {
            synchronized (decodeStartLock) {
                decodeStop = true;
                decodedSink = null;
                decodeQueue.clear();
                Thread t = decodeThread;
                decodeThread = null;
                if (t != null) {
                    t.interrupt();
                }
                lastDecodedFrame = null;
            }
        }

        /**
         * 原子切换为实时消费模式，并返回当前连续 GOP 快照（空列表表示尚无完整未截断 IDR 链）。
         * 切换后所有新到达的帧无缝进入 {@link #frames}，与快照末尾严格连续（零 frame_num 断层）。
         */
        public java.util.List<byte[]> beginConsumeAndSnapshot() {
            synchronized (gopLock) {
                frames.clear();
                consuming = true;
                if (!gopHasIdr || gopTruncated || gop.isEmpty()) {
                    return java.util.List.of();
                }
                return new java.util.ArrayList<>(gop);
            }
        }

        /** 停止消费时切回 GOP 缓存模式（重开投屏窗口时可从最新完整 GOP 衔接）。 */
        public void endConsume() {
            synchronized (gopLock) {
                consuming = false;
                frames.clear();
            }
        }
    }

    /**
     * 跨会话全局参数集/IDR 缓存（2026-12-25 黑屏修复）：镜像断开重连后 RTSP 会话
     * 全新（新 SessionState + 新 DecoderPump），而 iPhone 静止画面下只补 P 帧不发
     * 新 IDR（tap 取证：GOP 间隔可达数分钟）——新解码器永远等不到关键帧 → 看门狗
     * 3s 循环重建 → 黑屏。全局缓存让重连会话立即用旧 IDR 播种，P 帧延续参考链
     * （画面内容连续，P 本就参考这台手机的现存画面）。
     */
    private volatile byte[] globalParamSets;
    private volatile byte[] globalIdr;

    public byte[] globalParamSets() {
        return globalParamSets;
    }

    public byte[] globalIdr() {
        return globalIdr;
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
        // deviceId 优先物理网卡 MAC（跨 IP 变化稳定；IP 派生随网络切换漂移，
        // iPhone 端每次看到"新设备"），无硬件地址可用时回退 IP 派生
        String deviceId = AirPlayAdvertiser.deviceIdFromMac()
                .orElseGet(() -> AirPlayAdvertiser.deviceIdFromHost(local, port));
        advertiser = new AirPlayAdvertiser(deviceName, deviceId, port,
                AirPlayAdvertiser.b64(identity.publicKeyRaw()),
                deviceName.toLowerCase().replaceAll("[^a-z0-9-]", "-") + ".local.",
                AirPlayAdvertiser.ipv4Bytes(local));

        receiver = new AirPlayReceiverService(port, identity, deviceName,
                advertiser, new MirroringStreamParser(true), this);
        // mirror TCP 原始流取证仅在显式开启 -Duniscrcpy.airplay.tap=true 时落盘，
        // 避免正式版在 Windows/Linux/macOS 上产生不必要的磁盘 IO
        if (Boolean.getBoolean("uniscrcpy.airplay.tap")) {
            java.nio.file.Path tapFile = java.nio.file.Path.of(
                    System.getProperty("java.io.tmpdir"), "uniscrcpy-mirror-tap.bin");
            receiver.setMirrorTap(new java.util.function.Consumer<byte[]>() {
                private final java.util.concurrent.atomic.AtomicBoolean first =
                        new java.util.concurrent.atomic.AtomicBoolean(true);
                private final java.util.concurrent.atomic.AtomicLong written =
                        new java.util.concurrent.atomic.AtomicLong();

                @Override
                public void accept(byte[] chunk) {
                    try {
                        if (written.get() < TAP_CAP_BYTES
                                && written.addAndGet(chunk.length) <= TAP_CAP_BYTES + chunk.length) {
                            java.nio.file.Files.write(tapFile, chunk,
                                    java.nio.file.StandardOpenOption.CREATE,
                                    java.nio.file.StandardOpenOption.APPEND);
                        }
                        if (first.compareAndSet(true, false)) {
                            log.info("mirror 流首块 {}B hex: {}", chunk.length,
                                    java.util.HexFormat.of().formatHex(
                                            java.util.Arrays.copyOf(chunk, Math.min(chunk.length, 64))));
                        }
                    } catch (IOException ignored) {
                        // 取证失败不影响会话
                    }
                }
            });
        }
        receiver.start();

        if (com.uniscrcpy.util.Platform.isMac() && BonjourRegistrar.available()) {
            // macOS：注册走系统 mDNSResponder（dns-sd 代答）。裸组播 socket 的应答
            // 被本地网络权限（TCC）静默拦截——实测收得到 iPhone 查询、send 无异常、
            // 应答出不了网，屏幕镜像列表不出现（2026-12-23 真机）；系统自带 AirPlay
            // 接收端走 mDNSResponder 代答所以同机可见。dns-sd 注册与系统同款路径
            registrar = new BonjourRegistrar();
            registrar.register(deviceName, "_airplay._tcp", port,
                    advertiser.airplayTxt());
            registrar.register(advertiser.deviceId() + "@" + deviceName, "_raop._tcp",
                    port, advertiser.raopTxt());
            log.info("mDNS 注册走系统 Bonjour（dns-sd）：airplay={} raop={} deviceId={}",
                    deviceName, advertiser.deviceId() + "@" + deviceName, deviceId);
        } else {
            responder = new DnsResponder(query -> advertiser.answerRecords(
                    query.contains("_airplay") || query.contains("_raop"),
                    query.contains("_raop") || query.contains("_airplay")));
            responder.start(local);
            responder.announce(advertiser.answerRecords(true, true));
        }
        log.info("iOS AirPlay 服务就绪：port={} name={} deviceId={} playfair={}",
                port, deviceName, deviceId,
                com.uniscrcpy.adapter.ios.crypto.PlayfairNative.isAvailable() ? "可用"
                        : "不可用(" + com.uniscrcpy.adapter.ios.crypto.PlayfairNative.loadError() + ")");
    }

    @Override
    public void onSenderConnected(String remoteAddr) {
        SessionState st = new SessionState();
        st.enableAsyncDecode(remoteAddr);
        sessions.put(remoteAddr, st);
        latestSender = remoteAddr;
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
    /** 控制 AirPlay 音频静音（关闭投屏窗口即静音，打开投屏窗口恢复播放）。 */
    public void setAudioMuted(boolean muted) {
        AirPlayReceiverService r = receiver;
        if (r != null) {
            r.setAudioMuted(muted);
        }
    }

    @Override
    public void onSenderDisconnected(String remoteAddr) {
        SessionState st = sessions.remove(remoteAddr);
        if (st != null) {
            st.ended = true;
            st.frames.clear();
            st.closeWarmDecoder();
        }
        if (remoteAddr.equals(latestSender)) {
            latestSender = null;
            globalParamSets = null;
            globalIdr = null;
        }
        notifyChanged();
    }

    /** 视频帧路由（receiver 的 Listener 回调直接进这里）。 */
    public void routeVideo(String remote, boolean ready, byte[] annexB) {
        SessionState st = sessions.get(remote);
        if (st == null && "mirror".equals(remote)) {
            // 优先路由到最新连接的活跃发送端（避免 ConcurrentHashMap 任意顺序误投给旧断开会话）
            String latest = latestSender;
            if (latest != null) {
                SessionState ls = sessions.get(latest);
                if (ls != null && !ls.ended) {
                    st = ls;
                }
            }
            if (st == null) {
                for (SessionState s : sessions.values()) {
                    if (!s.ended) {
                        st = s;
                    }
                }
            }
        }
        if (st == null) {
            return;
        }
        if (ready) {
            st.streamReady = true;
            return;
        }
        if (annexB != null) {
            if (com.uniscrcpy.core.decode.H264Decoder.isParameterSets(annexB)) {
                globalParamSets = annexB;
            } else if (containsIdrNal(annexB)) {
                globalIdr = annexB;
            }
            st.recordFrame(annexB);
        }
    }

    /** 是否含 H.264 IDR slice（NAL type 5，如 0x25 / 0x65）。 */
    public static boolean containsIdrNal(byte[] annexB) {
        int n = annexB.length;
        for (int i = 0; i + 4 < n; i++) {
            if (annexB[i] == 0 && annexB[i + 1] == 0 && annexB[i + 2] == 0 && annexB[i + 3] == 1) {
                int nalType = annexB[i + 4] & 0x1F;
                if (nalType == 5) {
                    return true;
                }
            }
        }
        return false;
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
        if (registrar != null) {
            registrar.close();
            registrar = null;
        }
        if (responder != null) {
            responder.close();
            responder = null;
        }
        if (receiver != null) {
            receiver.close();
            receiver = null;
        }
        for (SessionState st : sessions.values()) {
            st.closeWarmDecoder();
        }
        sessions.clear();
    }

    private static Inet4Address pickLocalIpv4() throws IOException {
        Enumeration<NetworkInterface> nis = NetworkInterface.getNetworkInterfaces();
        Inet4Address fallback = null;
        while (nis.hasMoreElements()) {
            NetworkInterface ni = nis.nextElement();
            if (!ni.isUp() || ni.isLoopback() || ni.isPointToPoint() || isVirtualInterface(ni)) {
                continue;
            }
            Enumeration<InetAddress> addrs = ni.getInetAddresses();
            while (addrs.hasMoreElements()) {
                InetAddress a = addrs.nextElement();
                if (a instanceof Inet4Address v4 && !v4.isLinkLocalAddress()) {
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

    private static boolean isVirtualInterface(NetworkInterface ni) {
        String s = (ni.getName() + " " + ni.getDisplayName()).toLowerCase(java.util.Locale.ROOT);
        return s.contains("virtual") || s.contains("vmware") || s.contains("vbox")
                || s.contains("hyper-v") || s.contains("vethernet") || s.contains("wsl")
                || s.contains("docker") || s.contains("loopback") || s.contains("tun")
                || s.contains("tap") || s.contains("bluetooth") || s.contains("teredo")
                || s.contains("isatap") || s.contains("awdl") || s.contains("llw");
    }
}
