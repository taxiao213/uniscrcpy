package com.uniscrcpy.adapter.ios.session;

import com.uniscrcpy.adapter.ios.crypto.FplyTable;
import com.uniscrcpy.adapter.ios.crypto.IosKeys;
import com.uniscrcpy.adapter.ios.http.AirPlayRequest;
import com.uniscrcpy.adapter.ios.http.AirPlayResponse;
import com.uniscrcpy.adapter.ios.mdns.AirPlayAdvertiser;
import com.uniscrcpy.adapter.ios.pair.PairSetupHandler;
import com.uniscrcpy.adapter.ios.pair.PairVerifyHandler;
import com.uniscrcpy.adapter.ios.plist.BinaryPlistParser;
import com.uniscrcpy.adapter.ios.plist.BinaryPlistWriter;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.security.PublicKey;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.BiConsumer;
import java.util.function.Function;

/**
 * 单条 AirPlay 控制连接的状态机：路由 /info、/pair-setup、/pair-verify、
 * /fp-setup、RTSP SETUP/RECORD/OPTIONS、/stream（升级为镜像流）。
 *
 * @Author: taxiao
 * Github: https://github.com/taxiao213
 */
public final class AirPlaySessionHandler {

    private static final Logger log = LoggerFactory.getLogger(AirPlaySessionHandler.class);

    /** SETUP 响应回给 iPhone 的端口集合（ReceiverService/IosSmoke 各自实现）。 */
    public interface MirrorPorts {
        int timingUdpPort();

        int eventUdpPort();

        int mirrorTcpPort();

        int audioUdpPort();

        int audioControlUdpPort();
    }

    private final IosKeys identity;
    private final BiConsumer<byte[], PublicKey> pairingRegistry;
    private final Function<byte[], PublicKey> pairedKeyOf;
    private final String deviceName;
    private final AirPlayAdvertiser advertiser;
    private final MirroringStreamParser streamParser;
    private final VideoStreamListener videoListener;

    private PairSetupHandler pairSetup;
    private PairVerifyHandler pairVerify;
    private boolean streamUpgraded;

    // SETUP 密钥材料
    private byte[] ekey;
    private byte[] eiv;
    private long streamConnectionId = -1;
    /** uint64 streamConnectionID 高位可置 1（Java signed long < 0），须独立标记是否已解析。 */
    private boolean hasStreamConnectionId;
    /** iPhone fp-setup 第二步的 164B 握手包（playfair_decrypt 的 keymsg）。 */
    private byte[] fpHandshake164;
    /** ekey 经 FairPlay 解出的 16B aeskey（库不可用时为 null）。 */
    private byte[] aeskey;
    /** aeskey 与 pair-verify ECDH secret 二次哈希后的视频密钥基（16B）。 */
    private byte[] videoKeyBase;
    /** SETUP2(type 110) 后派生出的视频流解密器。 */
    private MirroringCrypto videoCrypto;
    private final MirrorPorts mirrorPorts;
    /** SETUP 完成后触发 NTP 客户端（timingPort 参数；调用方持有 sender 地址）。 */
    private final java.util.function.Consumer<Integer> ntpStarter;
    /** 音频流（type 96）建立回调与音量回调（可选）。 */
    private volatile AudioListener audioListener;

    /** AirPlay 音频流（type 96）会话回调。 */
    public interface AudioListener {
        void onAudioSetup(byte[] videoKeyBase, byte[] rawAesKey, byte[] eiv,
                          int ct, long audioFormat, int spf, int sr);

        default void onVolumeDb(float db) {
        }

        default void onTeardown() {
        }
    }

    public void setAudioListener(AudioListener listener) {
        this.audioListener = listener;
    }

    /** 客户端音量（SET_PARAMETER volume 写入 / GET_PARAMETER volume 读出）。 */
    private volatile float volume = 0.0f;

    /** /info displays[0]：接收端宣称的画布尺寸与帧率（UxPlay 默认 1920x1080@30）。 */
    private volatile int displayWidth = 1920;
    private volatile int displayHeight = 1080;
    /** 默认宣告 60fps（Windows / Linux / macOS 三端一致，提升 AirPlay 镜像流畅度）。 */
    private volatile int displayMaxFps = 60;

    /** 设置 /info 宣称的显示参数（iPhone 按此决定镜像分辨率）。 */
    public void setDisplay(int width, int height, int maxFps) {
        this.displayWidth = width;
        this.displayHeight = height;
        this.displayMaxFps = maxFps;
    }

    /** 镜像视频帧出口（Annex B）。 */
    public interface VideoStreamListener {
        void onStreamReady();

        void onVideo(byte[] annexB);

        void onStreamEnded();
    }

    public AirPlaySessionHandler(IosKeys identity,
                                 BiConsumer<byte[], PublicKey> pairingRegistry,
                                 Function<byte[], PublicKey> pairedKeyOf,
                                 String deviceName,
                                 AirPlayAdvertiser advertiser,
                                 MirroringStreamParser streamParser,
                                 VideoStreamListener videoListener,
                                 MirrorPorts mirrorPorts,
                                 java.util.function.Consumer<Integer> ntpStarter) {
        this.identity = identity;
        this.pairingRegistry = pairingRegistry;
        this.pairedKeyOf = pairedKeyOf;
        this.deviceName = deviceName;
        this.advertiser = advertiser;
        this.streamParser = streamParser;
        this.videoListener = videoListener;
        this.mirrorPorts = mirrorPorts;
        this.ntpStarter = ntpStarter;
    }

    public boolean isStreamUpgraded() {
        return streamUpgraded;
    }

    /** 处理一条请求；返回 null = 已升级为流（不再走 HTTP）。 */
    public AirPlayResponse handle(AirPlayRequest req) {
        // 请求级观测日志（/feedback 每秒心跳除外）：镜像列表连上却无画面时，
        // 此序列展示 iPhone 会话推进到哪一步（pair→fp-setup→SETUP→RECORD→/stream）
        if (!"/feedback".equals(req.path())) {
            log.debug("AirPlay 请求: {} {} cseq={}", req.method(), req.path(),
                    req.header("cseq"));
        }
        AirPlayResponse resp = dispatch(req);
        if (resp != null) {
            // 真机要求：响应协议行跟随请求（RTSP/1.0）、CSeq 回显、Server 头
            resp.protocol(req.protocol());
            resp.header("Server", "AirTunes/220.68");
            String cseq = req.header("cseq");
            if (cseq != null) {
                resp.header("CSeq", cseq);
                // UxPlay：带 CSeq 的 RTSP 响应除 RECORD 外一律附带 Audio-Jack-Status(digital)
                if (req.protocol().startsWith("RTSP") && !"RECORD".equals(req.method())) {
                    resp.header("Audio-Jack-Status", "connected; type=digital");
                }
            }
        }
        return resp;
    }

    private AirPlayResponse dispatch(AirPlayRequest req) {
        // RTSP 控制动词优先（真机镜像会话走 RTSP：SETUP/RECORD/OPTIONS/TEARDOWN/…）
        switch (req.method()) {
            case "SETUP":
                return setup(req);
            case "RECORD":
                // 真机协议：RECORD 响应需带音频延迟与插孔状态头（UxPlay raop_handler_record）
                log.info("AirPlay 会话 RECORD——协商完成，等待 iPhone GET /stream 升级推流");
                return AirPlayResponse.ok()
                        .header("Audio-Latency", "11025")
                        .header("Audio-Jack-Status", "connected; type=analog");
            case "OPTIONS":
                return AirPlayResponse.ok().header("Public",
                        "SETUP, RECORD, FLUSH, TEARDOWN, OPTIONS, GET_PARAMETER, SET_PARAMETER");
            case "TEARDOWN":
                AudioListener al = audioListener;
                if (al != null) {
                    al.onTeardown();
                }
                return AirPlayResponse.ok().header("Connection", "close");
            case "FLUSH":
                return AirPlayResponse.ok();
            case "GET_PARAMETER":
                return getParameter(req);
            case "SET_PARAMETER":
                return setParameter(req);
            default:
                break;
        }
        if (req.path().contains("/info") && "GET".equals(req.method())) {
            return info(req);
        }
        return switch (req.path()) {
            case "/pair-setup" -> pairSetup(req);
            case "/pair-verify" -> pairVerify(req);
            case "/fp-setup" -> fpSetup(req);
            case "/audioMode" -> AirPlayResponse.ok(); // UxPlay：仅记录，回 200 空 body
            case "/stream" -> stream(req);
            case "/feedback" -> AirPlayResponse.ok(); // 心跳/反馈（每秒一次）
            default -> req.protocol().startsWith("RTSP")
                    ? AirPlayResponse.status(501) : AirPlayResponse.status(404);
        };
    }

    /**
     * GET_PARAMETER（text/parameters）：iPhone 查询 "volume" 时必须回
     * text/parameters 的 "volume: &lt;值&gt;\r\n"——回空 body 真机立即断开（2026-11-29 实测）。
     */
    private AirPlayResponse getParameter(AirPlayRequest req) {
        String contentType = req.header("content-type");
        if (contentType == null) {
            return AirPlayResponse.status(451);
        }
        if (!contentType.contains("text/parameters")) {
            return AirPlayResponse.ok();
        }
        String body = new String(req.body(), StandardCharsets.US_ASCII);
        if (body.startsWith("volume")) {
            return AirPlayResponse.ok()
                    .header("Content-Type", "text/parameters")
                    .body(("volume: " + String.format(java.util.Locale.ROOT, "%9.6f", volume) + "\r\n")
                            .getBytes(StandardCharsets.US_ASCII));
        }
        return AirPlayResponse.ok();
    }

    /** SET_PARAMETER：记录音量；progress 等其余参数忽略。 */
    private AirPlayResponse setParameter(AirPlayRequest req) {
        String body = new String(req.body(), StandardCharsets.US_ASCII);
        if (body.startsWith("volume: ")) {
            try {
                volume = Float.parseFloat(body.substring(8).trim());
                AudioListener al = audioListener;
                if (al != null) {
                    al.onVolumeDb(volume);
                }
            } catch (NumberFormatException ignored) {
                // 非法音量值忽略
            }
        }
        return AirPlayResponse.ok();
    }

    /**
     * RTSP SETUP（真机协议，2026-11-29 抓包 + UxPlay raop_handler_setup 逐分支对齐）。
     * <p>真机把 SETUP 拆成两步：<strong>SETUP1</strong>（带 ekey/eiv/timingPort，无 streams，
     * 建立密钥与时钟）→ <strong>SETUP2</strong>（带 streams:[{type:110,streamConnectionID}]，
     * 建立镜像流）。响应严格跟随请求：请求有什么回什么，不多给。</p>
     * <ul>
     *   <li>SETUP1 响应：仅 {timingPort: 本地 NTP UDP 口, eventPort: 0}；并在响应发出前
     *       启动 NTP 客户端主动向 iPhone timingPort 发时钟请求</li>
     *   <li>streams 响应：type 110（镜像）→ {dataPort: mirror TCP}；type 96（音频）→
     *       {dataPort, controlPort}</li>
     *   <li>combinedGetInfoWithControlSetup：UxPlay 最新版不处理此键、不合并 info 字典，
     *       与最新 iOS 正常工作——此处同样不合并</li>
     * </ul>
     */
    private AirPlayResponse setup(AirPlayRequest req) {
        Map<String, Object> reqMap;
        try {
            reqMap = BinaryPlistParser.parseDict(req.body());
        } catch (RuntimeException e) {
            return AirPlayResponse.status(400);
        }
        // 保存密钥材料与流连接 ID（playfair 移植后用于视频解密）
        if (reqMap.get("ekey") instanceof byte[] ek) {
            this.ekey = ek;
        }
        if (reqMap.get("eiv") instanceof byte[] eiv) {
            this.eiv = eiv;
        }
        // streamConnectionID 是 uint64：真机值 9519333641344533832 超过 Long.MAX_VALUE，
        // 必须按无符号解析（Long.parseLong 会抛异常→旧实现静默吞掉→ID 恒为 -1）
        String uri = req.uri();
        int slash = uri.lastIndexOf('/');
        if (slash >= 0 && slash + 1 < uri.length()) {
            try {
                this.streamConnectionId = Long.parseUnsignedLong(uri.substring(slash + 1));
                this.hasStreamConnectionId = true;
            } catch (NumberFormatException ignored) {
                // URL 尾部非纯数字：无 streamConnectionID
            }
        }
        Map<String, Object> resp = new LinkedHashMap<>();

        // ---- SETUP 1：ekey + eiv 同时存在 → 建立密钥与时钟（UxPlay "SETUP 1" 分支）----
        if (reqMap.containsKey("ekey") && reqMap.containsKey("eiv")) {
            // UxPlay 实锤：mirror 模式 eventPort 回 0（不使用）；timingPort 回本地 NTP 客户端口
            resp.put("timingPort", (long) mirrorPorts.timingUdpPort());
            resp.put("eventPort", 0L);
            // 接收端必须主动向 iPhone timing UDP 端口发 NTP 时钟请求（iPhone 是 NTP server）
            int timingPort = u16(reqMap.get("timingPort"));
            if (timingPort != 0 && ntpStarter != null) {
                try {
                    ntpStarter.accept(timingPort);
                } catch (RuntimeException e) {
                    // 时钟同步失败不能拖垮 SETUP 响应
                }
            }
            deriveVideoKeyBase();
        }

        // ---- streams：仅在请求携带时回应（UxPlay 同样"有则回、无则不给"）----
        if (reqMap.get("streams") instanceof List<?> streams) {
            List<Object> out = new ArrayList<>();
            for (Object o : streams) {
                if (!(o instanceof Map<?, ?> sm)) {
                    continue;
                }
                // streamConnectionID 可能出现在 stream 条目里而非 URL 尾部
                if (sm.get("streamConnectionID") instanceof Number sid) {
                    this.streamConnectionId = sid.longValue();
                    this.hasStreamConnectionId = true;
                }
                long type = u16(sm.get("type"));
                if (type == 110) {
                    if (videoKeyBase != null && hasStreamConnectionId) {
                        videoCrypto = MirroringCrypto.fromAudioKey(videoKeyBase, streamConnectionId);
                        streamParser.setCrypto(videoCrypto);
                        log.info("AirPlay 视频解密已就绪: streamConnectionID={} ecdh={}",
                                Long.toUnsignedString(streamConnectionId), ecdhSecret() != null);
                    } else {
                        log.warn("AirPlay 视频解密未就绪: videoKeyBase={} hasScid={}",
                                videoKeyBase != null, hasStreamConnectionId);
                    }
                    Map<String, Object> r = new LinkedHashMap<>();
                    r.put("dataPort", (long) mirrorPorts.mirrorTcpPort());
                    r.put("type", 110L);
                    // streamConnectionID 必须回显（UxPlay 真机响应必含字段）：
                    // iPhone 以此定位镜像会话，缺失则停在 SETUP2 后不推任何流
                    //（2026-12-23 真机实测：旧响应缺此键，iPhone 无流推送会话卡死）
                    if (hasStreamConnectionId) {
                        r.put("streamConnectionID", streamConnectionId);
                    }
                    out.add(r);
                } else if (type == 96) {
                    int ct = sm.get("ct") instanceof Number n ? n.intValue() : 0;
                    long audioFormat = sm.get("audioFormat") instanceof Number n ? n.longValue() : 0L;
                    int spf = sm.get("spf") instanceof Number n ? n.intValue() : 0;
                    int sr = u16(sm.get("sr"));
                    log.info("AirPlay 音频 SETUP(type=96): ct={} audioFormat=0x{} spf={} sr={} keyReady={}",
                            ct, Long.toHexString(audioFormat), spf, sr,
                            videoKeyBase != null && eiv != null);
                    AudioListener al = audioListener;
                    if (al != null) {
                        al.onAudioSetup(videoKeyBase, aeskey, eiv, ct, audioFormat, spf, sr);
                    }
                    Map<String, Object> r = new LinkedHashMap<>();
                    r.put("dataPort", (long) mirrorPorts.audioUdpPort());
                    r.put("controlPort", (long) mirrorPorts.audioControlUdpPort());
                    r.put("type", 96L);
                    out.add(r);
                }
            }
            resp.put("streams", out);
        }
        return AirPlayResponse.binaryPlist(new BinaryPlistWriter().write(resp));
    }

    /**
     * AirPlay 端口/类型字段按<strong>无符号 16 位</strong>解释。
     * bplist 的 int 是补码编码，2 字节 0xCFD6（=53118）会被解析器按规范读成 -12418
     * （真机实锤：iPhone timingPort=53118 曾因此抛 "port out of range"）；UxPlay 侧用
     * plist_get_uint_val 读，恒为无符号。
     */
    static int u16(Object v) {
        return v instanceof Number n ? (int) (n.longValue() & 0xFFFFL) : 0;
    }

    /** playfair 解密前的密钥材料透出（诊断/后续移植用）。 */
    public byte[] ekey() {
        return ekey == null ? null : ekey.clone();
    }

    public byte[] eiv() {
        return eiv == null ? null : eiv.clone();
    }

    /** streamConnectionID（uint64 位模式；转十进制串须用 {@link Long#toUnsignedString}）。 */
    public long streamConnectionId() {
        return streamConnectionId;
    }

    /** pair-verify 得到的 ECDH shared secret（32B；未配对为 null）。 */
    public byte[] ecdhSecret() {
        return pairVerify == null ? null : pairVerify.ecdhSecret();
    }

    /** FairPlay 解出的 aeskey（16B；未解出为 null）。 */
    public byte[] aeskey() {
        return aeskey == null ? null : aeskey.clone();
    }

    /** 视频密钥基 SHA512(aeskey ‖ ecdh)[:16]（未就绪为 null）。 */
    public byte[] videoKeyBase() {
        return videoKeyBase == null ? null : videoKeyBase.clone();
    }

    /** FairPlay 库是否可用。 */
    public boolean playfairAvailable() {
        return com.uniscrcpy.adapter.ios.crypto.PlayfairNative.isAvailable();
    }

    public String playfairError() {
        return com.uniscrcpy.adapter.ios.crypto.PlayfairNative.loadError();
    }

    /**
     * 密钥链（UxPlay raop_handler_setup）：
     * aeskey = playfair_decrypt(fpHandshake164, ekey)；
     * 配对成立（存在 ecdh_secret）时 aeskey 再做 SHA512(aeskey ‖ ecdh)[:16]。
     * 任一环节缺失则静默跳过（视频包保持密文，由上层记录）。
     */
    private void deriveVideoKeyBase() {
        if (ekey == null || fpHandshake164 == null) {
            log.warn("FairPlay 密钥材料缺失: ekey={} fpHandshake164={}",
                    ekey != null, fpHandshake164 != null);
            return;
        }
        try {
            aeskey = com.uniscrcpy.adapter.ios.crypto.PlayfairNative.decrypt(fpHandshake164, ekey);
            videoKeyBase = MirroringCrypto.hashWithEcdh(aeskey, ecdhSecret());
            log.info("FairPlay 视频密钥基已派生 (ecdh={})", ecdhSecret() != null);
        } catch (RuntimeException | LinkageError e) {
            // 库未加载、符号不匹配或解密失败：保持 null（不能拖垮 SETUP 响应）
            log.warn("FairPlay 视频密钥派生失败（AirPlay 将无法解密画面）: {}", e.toString());
        }
    }

    /**
     * GET /info（真机协议，2026-11-29 抓包 + UxPlay raop_handler_info 对齐）：
     * 初始请求 body = bplist {qualifier:["txtAirPlay"]} → 响应必须含
     * <strong>{txtAirPlay: <mDNS TXT rdata 原始字节>}</strong>（txtRAOP 同理）；
     * 无 body（BLE 发现）→ 精简设备字典；其余（CSeq 会话）→ 完整字典。
     */
    private AirPlayResponse info(AirPlayRequest req) {
        String qualifier = null;
        byte[] body = req.body();
        if (body.length > 0) {
            try {
                Object parsed = BinaryPlistParser.parse(body);
                if (parsed instanceof Map<?, ?> dict) {
                    Object q = dict.get("qualifier");
                    if (q instanceof List<?> arr && !arr.isEmpty()) {
                        qualifier = String.valueOf(arr.get(0));
                    }
                }
            } catch (RuntimeException ignored) {
                // 解析失败按无 body 处理
            }
        }
        if (qualifier != null) {
            Map<String, Object> resp = new LinkedHashMap<>();
            byte[] txt = "txtRAOP".equals(qualifier)
                    ? advertiser.raopTxtRdata() : advertiser.airplayTxtRdata();
            resp.put(qualifier, txt);
            return AirPlayResponse.binaryPlist(new BinaryPlistWriter().write(resp));
        }

        // 无 qualifier：完整设备字典（字段与 UxPlay raop_handler_info 逐项对齐）
        return AirPlayResponse.binaryPlist(new BinaryPlistWriter().write(infoDict()));
    }

    /**
     * 设备信息字典（GET /info 与 combinedGetInfoWithControlSetup 的 SETUP 共用）。
     * 字段与顺序对齐 UxPlay raop_handler_info：基础身份 → initialVolume →
     * audioLatencies → audioFormats → displays。
     */
    private Map<String, Object> infoDict() {
        Map<String, Object> m = new LinkedHashMap<>();
        String deviceId = advertiser.deviceId();
        StringBuilder mac = new StringBuilder();
        for (int i = 0; i < 6; i++) {
            mac.append(deviceId, i * 2, i * 2 + 2);
            if (i < 5) {
                mac.append(':');
            }
        }
        m.put("deviceID", mac.toString());
        m.put("macAddress", mac.toString());
        m.put("pk", identity.publicKeyRaw());
        m.put("features", AirPlayAdvertiser.FEATURES_APV1);
        m.put("name", deviceName);
        m.put("pi", advertiser.pi());
        m.put("vv", 2L);
        m.put("statusFlags", 68L);
        m.put("keepAliveLowPower", true);
        m.put("sourceVersion", "220.68");
        m.put("keepAliveSendStatsAsBody", true);
        m.put("model", "AppleTV3,2");

        m.put("initialVolume", (double) volume);

        List<Object> latencies = new ArrayList<>();
        for (long type : new long[]{100L, 101L}) {
            Map<String, Object> l = new LinkedHashMap<>();
            l.put("type", type);
            l.put("inputLatencyMicros", 0L);
            l.put("audioType", "default");
            l.put("outputLatencyMicros", false); // UxPlay 此处写的是 bool(false)
            latencies.add(l);
        }
        m.put("audioLatencies", latencies);

        List<Object> formats = new ArrayList<>();
        for (long type : new long[]{100L, 101L}) {
            Map<String, Object> f = new LinkedHashMap<>();
            f.put("audioOutputFormats", 0x3fffffcL);
            f.put("type", type);
            f.put("audioInputFormats", 0x3fffffcL);
            formats.add(f);
        }
        m.put("audioFormats", formats);

        Map<String, Object> display = new LinkedHashMap<>();
        display.put("uuid", "e0ff8a27-6738-3d56-8a16-cc53aacee925");
        display.put("widthPhysical", 0L);
        display.put("heightPhysical", 0L);
        display.put("width", (long) displayWidth);
        display.put("height", (long) displayHeight);
        display.put("widthPixels", (long) displayWidth);
        display.put("heightPixels", (long) displayHeight);
        display.put("rotation", false);
        display.put("refreshRate", 1.0 / displayMaxFps);
        display.put("maxFPS", (long) displayMaxFps);
        display.put("overscanned", false);
        display.put("features", 14L);
        m.put("displays", List.of(display));
        return m;
    }

    private AirPlayResponse pairSetup(AirPlayRequest req) {
        if (pairSetup == null) {
            pairSetup = new PairSetupHandler(identity);
        }
        try {
            byte[] clientLtpk = pairSetup.clientLtpk(req.body());
            byte[] respBody = pairSetup.handle(req.body());
            // 客户端 LTPK 注册（本会话内有效；M2 验签优先用注册公钥）
            if (pairingRegistry != null) {
                pairingRegistry.accept(clientLtpk, IosKeys.publicFromRaw32(clientLtpk));
            }
            return AirPlayResponse.ok()
                    .header("Content-Type", "application/octet-stream")
                    .body(respBody);
        } catch (SecurityException | IllegalArgumentException e) {
            return AirPlayResponse.status(470).body(e.getMessage().getBytes());
        }
    }

    private AirPlayResponse pairVerify(AirPlayRequest req) {
        if (pairVerify == null) {
            pairVerify = new PairVerifyHandler(identity, pairedKeyOf);
        }
        try {
            byte[] respBody = pairVerify.handle(req.body());
            AirPlayResponse resp = AirPlayResponse.ok()
                    .header("Content-Type", "application/octet-stream");
            if (respBody != null) {
                resp.body(respBody);
            }
            return resp;
        } catch (SecurityException e) {
            // 验签失败：对齐 UxPlay disconnect 语义
            return AirPlayResponse.status(470).body(e.getMessage().getBytes());
        } catch (IllegalArgumentException e) {
            return AirPlayResponse.status(400).body(e.getMessage().getBytes());
        }
    }

    /**
     * fp-setup：body 为<strong>裸二进制</strong>（16B setup / 164B handshake），
     * 应答为 142B/32B 静态 FPLY 消息（见 {@link FplyTable}）。
     * 旧版按 binary plist {method, ecdh_key} 处理是错误假设——iOS 真机发裸字节。
     */
    private AirPlayResponse fpSetup(AirPlayRequest req) {
        if (req.body().length == 164) {
            fpHandshake164 = req.body().clone();
        }
        byte[] resp;
        try {
            resp = FplyTable.respond(req.body());
        } catch (IllegalArgumentException e) {
            return AirPlayResponse.status(501).body(e.getMessage().getBytes());
        }
        if (resp == null) {
            return AirPlayResponse.status(400);
        }
        return AirPlayResponse.ok()
                .header("Content-Type", "application/octet-stream")
                .body(resp);
    }

    /** /stream：101 升级后连接转为镜像流。 */
    private AirPlayResponse stream(AirPlayRequest req) {
        streamUpgraded = true;
        log.info("AirPlay 流升级（GET /stream → PTTH 反向流）——iPhone 开始推镜像帧");
        videoListener.onStreamReady();
        return AirPlayResponse.status(101)
                .header("Upgrade", "PTTH/1.0")
                .header("Connection", "Upgrade");
    }

    /** 升级后的流循环（阻塞直到对端断开；由调用方在独立线程跑）。 */
    public void pumpStream(InputStream in) {
        try {
            while (true) {
                Object[] packet = streamParser.readPacket(in);
                if (packet == null) {
                    break;
                }
                int pktType = (int) packet[0];
                byte[] payload = (byte[]) packet[1];
                if (pktType == MirroringStreamParser.PKT_VIDEO_ENCRYPTED
                        || pktType == MirroringStreamParser.PKT_SPS_PPS_PLAIN) {
                    byte[] annexB = streamParser.videoPayloadToAnnexB(pktType, payload);
                    if (annexB.length > 0) {
                        videoListener.onVideo(annexB);
                    }
                }
                // PKT_EMPTY_OLD / PKT_STREAM_REPORT：忽略（每秒一次的空包/报告）
            }
        } catch (IOException e) {
            // 对端断开：正常结束
        } finally {
            videoListener.onStreamEnded();
        }
    }

    /** 便捷：写出响应并刷新。 */
    public static void write(AirPlayResponse resp, OutputStream out) throws IOException {
        resp.writeTo(out);
    }
}
