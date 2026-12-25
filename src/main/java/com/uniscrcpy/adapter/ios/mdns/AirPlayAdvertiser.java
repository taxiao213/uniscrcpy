package com.uniscrcpy.adapter.ios.mdns;

import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.NetworkInterface;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Enumeration;
import java.util.List;

/**
 * 组装 AirPlay 接收端的 DNS-SD 记录集（_airplay + _raop 两个服务）。
 *
 * <p>TXT 内容按公开逆向文档的接收端行为构造（UxPlay 同形；features 位图决定
 * iPhone 是否显示镜像入口）。无真机前以文档值为准，联调时按抓包校准。</p>
 *
 * @Author: taxiao
 * Github: https://github.com/taxiao213
 */
public final class AirPlayAdvertiser {

    /**
     * APv1 镜像 features 位图（UxPlay 公开值 0x5A7FFEE6，低 32 位）：
     * bit 7 = ScreenMirroring、bit 12 = FPSAPv2pt5_AES_GCM（FairPlay-SAP v2.5）、
     * bit 27 = SupportsLegacyPairing（iOS 走 pair-setup/pair-verify + NTP 时序路径）。
     * 高 32 位为 0（不实现 AirPlay2/PTP/HomeKit，features bit 41 关闭）。
     */
    public static final long FEATURES_APV1 = 0x5A7FFEE6L;

    private final String deviceName;
    private final String deviceId;   // MAC 形态（无冒号大写）
    private final int port;
    private final String pkBase64;   // Ed25519 公钥（32B 裸钥）
    private final String hostName;   // mDNS A 记录 owner
    private final byte[] hostIpv4;

    public AirPlayAdvertiser(String deviceName, String deviceId, int port,
                             String pkBase64, String hostName, byte[] hostIpv4) {
        this.deviceName = deviceName;
        this.deviceId = deviceId;
        this.port = port;
        this.pkBase64 = pkBase64;
        this.hostName = hostName;
        this.hostIpv4 = hostIpv4;
    }

    /** 服务实例名（_airplay）：设备名。 */
    public String airplayInstance() {
        return deviceName + "._airplay._tcp.local.";
    }

    /** 服务实例名（_raop）：MAC@设备名。 */
    public String raopInstance() {
        return deviceId + "@" + escapeName(deviceName) + "._raop._tcp.local.";
    }

    /** 应答一次查询：返回完整记录集（PTR + SRV + TXT + A，双服务）。 */
    public List<DnsPacket.Record> answerRecords(boolean wantAirplay, boolean wantRaop) {
        List<DnsPacket.Record> out = new ArrayList<>();
        if (wantAirplay) {
            out.add(new DnsPacket.Record("_airplay._tcp.local.", DnsPacket.TYPE_PTR, 4500,
                    DnsPacket.rdataPtr(airplayInstance())));
            out.add(new DnsPacket.Record(airplayInstance(), DnsPacket.TYPE_SRV, 4500,
                    DnsPacket.rdataSrv(port, hostName)));
            out.add(new DnsPacket.Record(airplayInstance(), DnsPacket.TYPE_TXT, 4500,
                    DnsPacket.rdataTxt(airplayTxt())));
        }
        if (wantRaop) {
            out.add(new DnsPacket.Record("_raop._tcp.local.", DnsPacket.TYPE_PTR, 4500,
                    DnsPacket.rdataPtr(raopInstance())));
            out.add(new DnsPacket.Record(raopInstance(), DnsPacket.TYPE_SRV, 4500,
                    DnsPacket.rdataSrv(port, hostName)));
            out.add(new DnsPacket.Record(raopInstance(), DnsPacket.TYPE_TXT, 4500,
                    DnsPacket.rdataTxt(raopTxt())));
        }
        out.add(new DnsPacket.Record(hostName, DnsPacket.TYPE_A, 4500,
                DnsPacket.rdataA(hostIpv4)));
        return out;
    }

    /** _airplay TXT rdata 原始字节（GET /info 的 txtAirPlay 字段用）。 */
    public byte[] airplayTxtRdata() {
        return txtRdata(airplayTxt());
    }

    /** _raop TXT rdata 原始字节。 */
    public byte[] raopTxtRdata() {
        return txtRdata(raopTxt());
    }

    /** DNS-SD TXT rdata：每条 [1B 长度][key=value ASCII]。 */
    public static byte[] txtRdata(List<String> entries) {
        int total = 0;
        for (String e : entries) {
            byte[] b = (e).getBytes(java.nio.charset.StandardCharsets.US_ASCII);
            if (b.length > 255) {
                throw new IllegalArgumentException("txt entry too long: " + e);
            }
            total += 1 + b.length;
        }
        byte[] out = new byte[total];
        int off = 0;
        for (String e : entries) {
            byte[] b = e.getBytes(java.nio.charset.StandardCharsets.US_ASCII);
            out[off++] = (byte) b.length;
            System.arraycopy(b, 0, out, off, b.length);
            off += b.length;
        }
        return out;
    }

    /** TXT 键集（harness 诊断打印用）。 */
    public List<String> airplayTxt() {        List<String> txt = new ArrayList<>();
        txt.add("deviceid=" + deviceId);
        // UxPlay 形态：features 两段 64bit（低段+高段）
        txt.add("features=0x" + Long.toHexString(FEATURES_APV1).toUpperCase() + ",0x0");
        txt.add("flags=0x4");
        txt.add("model=AppleTV3,2");
        txt.add("srcvers=220.68");
        txt.add("vv=2");
        txt.add("pw=false");
        txt.add("pi=" + pi());
        txt.add("pk=" + pkHex());
        return txt;
    }

    /** deviceId（raop 实例名构造用）。 */
    public String deviceId() {
        return deviceId;
    }

    /** RAOP TXT 键集（harness 诊断打印用）。 */
    public List<String> raopTxt() {
        List<String> txt = new ArrayList<>();
        txt.add("ch=2");
        txt.add("tp=UDP");
        txt.add("sm=false");
        txt.add("sv=false");
        txt.add("ek=1");
        txt.add("et=0,3,5");
        txt.add("cn=0,1,2,3");
        txt.add("sr=44100");
        txt.add("ss=16");
        txt.add("sp=0");
        txt.add("vs=220.68");
        txt.add("am=AppleTV3,2");
        txt.add("md=0,1,2");
        txt.add("txtvers=1");
        txt.add("sf=0x4");
        txt.add("vn=65537");
        txt.add("da=true");
        txt.add("rhd=5.6.0.0");
        txt.add("pw=false");
        txt.add("ft=0x" + Long.toHexString(FEATURES_APV1).toUpperCase() + ",0x0");
        txt.add("deviceid=" + deviceId);
        txt.add("pk=" + pkHex());
        return txt;
    }

    /** pk = 64 字符小写 hex Ed25519 裸公钥（UxPlay 形态；此前 base64 是错误假设）。 */
    public String pkHex() {
        try {
            byte[] raw = java.util.Base64.getDecoder().decode(pkBase64);
            return java.util.HexFormat.of().formatHex(raw);
        } catch (RuntimeException e) {
            return pkBase64; // 兼容直接注入 hex 的场景
        }
    }

    /** pi（pairing identifier）：由 deviceId 派生的稳定 UUID 形态。 */
    public String pi() {
        String id = deviceId.toLowerCase();
        String base = (id + "00000000000000000000").substring(0, 32);
        return base.substring(0, 8) + "-" + base.substring(8, 12) + "-"
                + base.substring(12, 16) + "-" + base.substring(16, 20) + "-"
                + base.substring(20, 32);
    }

    /** 实例名转义：设备名里的 '.' 等标签分隔符替换。 */
    static String escapeName(String name) {
        return name.replace('.', '_').replace('\\', '_');
    }

    /** 从本机 IPv4 地址生成 MAC 形态 deviceId（mDNS 无真实 MAC 时的稳定伪 ID）。 */
    public static String deviceIdFromHost(InetAddress addr, int len) {
        byte[] ip = addr.getAddress();
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < 6; i++) {
            int b = (ip[i % ip.length] ^ (0xA7 * (i + len))) & 0xFF;
            sb.append(String.format("%02X", b));
        }
        return sb.toString();
    }

    /**
     * 优先从物理网卡 MAC 派生 deviceId（en0 等物理口优先，排除 utun/awdl 等
     * point-to-point 虚拟口）——跨 IP 变化稳定（IP 派生版随网络切换漂移，
     * iPhone 每次看到的都是"新设备"，2026-12-23 实测 12-22→12-23 两次启动
     * deviceId 前后不一致）。拿不到硬件地址时回退 IP 派生（调用方 orElseGet）。
     */
    public static java.util.Optional<String> deviceIdFromMac() {
        try {
            NetworkInterface best = null;
            String bestName = null;
            for (Enumeration<NetworkInterface> it = NetworkInterface.getNetworkInterfaces();
                    it != null && it.hasMoreElements(); ) {
                NetworkInterface ni = it.nextElement();
                if (!ni.isUp() || ni.isLoopback() || ni.isPointToPoint()) {
                    continue;
                }
                byte[] mac = ni.getHardwareAddress();
                if (mac == null || mac.length < 6) {
                    continue;
                }
                String name = ni.getName();
                // en* 物理口优先；en* 之间取字典序最小（en0 优先于 en11/USB 网卡）
                if (best == null
                        || (name.startsWith("en") && !bestName.startsWith("en"))
                        || (name.startsWith("en") && bestName.startsWith("en")
                            && name.compareTo(bestName) < 0)) {
                    best = ni;
                    bestName = name;
                }
            }
            if (best == null) {
                return java.util.Optional.empty();
            }
            byte[] mac = best.getHardwareAddress();
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < 6; i++) {
                sb.append(String.format("%02X", mac[i]));
            }
            return java.util.Optional.of(sb.toString());
        } catch (Exception e) {
            return java.util.Optional.empty();
        }
    }

    /** 便捷：从 Inet4Address 提取四字节。 */
    public static byte[] ipv4Bytes(Inet4Address addr) {
        return addr.getAddress();
    }

    /** pkBase64 便捷编码。 */
    public static String b64(byte[] raw) {
        return Base64.getEncoder().encodeToString(raw);
    }
}
