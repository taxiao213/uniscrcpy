package com.uniscrcpy.adapter.ios.quicktime;

import java.io.IOException;
import java.net.UnixDomainSocketAddress;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.channels.SocketChannel;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * usbmuxd Unix domain socket 客户端（macOS usbmuxd 协议版本）。
 *
 * <p>协议帧格式（全部 Little Endian）：
 * <pre>
 *   [4B LE total_len][4B LE proto_version=1][4B LE msg_type][4B LE tag][plist_bytes...]
 * </pre>
 *
 * <p>msg_type 常量：
 * <pre>
 *   VersionExchange = 3
 *   Listen          = 4
 *   ListDevices     = 2
 *   Connect         = 8
 * </pre>
 *
 * <p>macOS 上 usbmuxd 回复 payload 经常有 4 字节垃圾前缀（如 {@code <?xm}），
 * 需要扫描定位 {@code <?xml} 起始位再解析 plist。
 *
 * <p>Connect 成功后，同一个 Unix socket 变成到 iPhone 指定端口的 TCP tunnel，
 * 后续的 SocketChannel 读写直接走 TCP 协议（包括 QuickTime 协议帧）。
 *
 * @author taxiao
 */
public class UsbmuxClient implements AutoCloseable {

    // msg_type 常量
    public static final int MSG_VERSION_EXCHANGE = 3;
    public static final int MSG_LISTEN = 4;
    public static final int MSG_LIST_DEVICES = 2;
    public static final int MSG_CONNECT = 8;
    public static final int MSG_RESULT = 8; // 回复也是 msg_type=8（和 Connect 一样，容易混淆）

    public static final int PROTO_VERSION = 1;
    public static final int HEADER_SIZE = 16; // 4+4+4+4

    private static final String MACOS_SOCKET = "/var/run/usbmuxd";

    private SocketChannel channel;
    private final String socketPath;

    public UsbmuxClient() {
        this(MACOS_SOCKET);
    }

    public UsbmuxClient(String socketPath) {
        this.socketPath = socketPath;
    }

    /** 建立到 usbmuxd 的 Unix socket 连接 + VersionExchange 握手。 */
    public void connect() throws IOException {
        UnixDomainSocketAddress addr = UnixDomainSocketAddress.of(socketPath);
        channel = SocketChannel.open(addr);
        channel.configureBlocking(true);

        // VersionExchange (msg_type=3)
        Map<String, Object> ve = map(
                "MessageType", "VersionExchange",
                "BundleID", "com.uniscrcpy",
                "ClientVersionString", "1.0",
                "ProtocolVersion", "1"
        );
        sendPlist(MSG_VERSION_EXCHANGE, ve);
        PlistResponse resp = recvPlist();
        if (resp == null) throw new IOException("VersionExchange: no response");
        // VersionExchange 回复的 Number 是 usbmuxd 支持的 ProtocolVersion（不是错误码）
        // 只要 MessageType=Result 就算成功
        if (!"Result".equals(resp.plist().get("MessageType"))) {
            throw new IOException("VersionExchange failed: " + resp.plist());
        }
    }

    /** 注册设备事件监听（msg_type=4 Listen）。成功后 usbmuxd 会推送 DeviceAttached/DeviceDetached 事件。 */
    public PlistResponse listen() throws IOException {
        sendPlist(MSG_LISTEN, map("MessageType", "Listen"));
        PlistResponse resp = recvPlist();
        if (resp == null) throw new IOException("Listen: no response");
        return resp;
    }

    /** 列出当前已连接设备（msg_type=2 ListDevices）。
     *  macOS 27 上 iPhone 可能不通过此接口枚举，建议配合 Listen 事件获取 DeviceID。 */
    public List<DeviceInfo> listDevices() throws IOException {
        sendPlist(MSG_LIST_DEVICES, map("MessageType", "ListDevices"));
        PlistResponse resp = recvPlist();
        List<DeviceInfo> result = new ArrayList<>();
        if (resp == null) return result;

        Object list = resp.plist().get("DeviceList");
        if (list instanceof List) {
            for (Object o : (List<?>) list) {
                if (o instanceof Map) {
                    @SuppressWarnings("unchecked")
                    Map<String, Object> d = (Map<String, Object>) o;
                    long deviceID = d.get("DeviceID") instanceof Number ? ((Number) d.get("DeviceID")).longValue() : 0;
                    String msg = (String) d.get("Message");
                    Map<String, Object> props = d.get("Properties") instanceof Map
                            ? (Map<String, Object>) d.get("Properties") : null;
                    result.add(new DeviceInfo(deviceID, msg, props));
                }
            }
        }
        return result;
    }

    /** 用 Listen 事件等待下一个 DeviceAttached（msg_type=5）。
     *  某些 iPhone 只走这个路径，不走 ListDevices。
     *  @param timeoutMs 超时毫秒数 */
    public DeviceInfo waitDeviceAttached(long timeoutMs) throws IOException {
        long deadline = System.currentTimeMillis() + timeoutMs;
        while (System.currentTimeMillis() < deadline) {
            PlistResponse resp = recvPlist(timeoutMs);
            if (resp == null) continue;
            String msgType = (String) resp.plist().get("MessageType");
            if ("DeviceAttached".equals(msgType)) {
                Object props = resp.plist().get("Properties");
                long did = resp.plist().get("DeviceID") instanceof Number
                        ? ((Number) resp.plist().get("DeviceID")).longValue() : 0;
                @SuppressWarnings("unchecked")
                Map<String, Object> p = props instanceof Map ? (Map<String, Object>) props : null;
                return new DeviceInfo(did, msgType, p);
            } else if ("DeviceDetached".equals(msgType)) {
                continue;
            } else {
                // 其他消息（Result 等），跳过
            }
        }
        return null;
    }

    /** 连接到 iPhone 指定 TCP 端口（msg_type=8 Connect）。
     *  成功后本 UsbmuxClient 的 SocketChannel 自动变成 TCP tunnel，
     *  可以直接调用 {@link #writeFrame(byte[])}/{@link #readFrame()} 跑 QuickTime 协议。 */
    public void connectPort(long deviceID, int port) throws IOException {
        Map<String, Object> conn = map(
                "MessageType", "Connect",
                "DeviceID", deviceID,
                "PortNumber", String.valueOf(port)
        );
        sendPlist(MSG_CONNECT, conn);
        PlistResponse resp = recvPlist();
        if (resp == null) throw new IOException("Connect: no response");
        if (!resp.isResultOk()) {
            throw new IOException("Connect failed: error=" + resp.plist().get("Number")
                    + " msg=" + resp.plist().get("Message"));
        }
    }

    // ---- 帧 I/O（usbmuxd plist 协议）----

    private void sendPlist(int msgType, Map<String, Object> dict) throws IOException {
        byte[] xml = PlistCodec.toXml(dict);
        ByteBuffer hdr = ByteBuffer.allocate(HEADER_SIZE).order(ByteOrder.LITTLE_ENDIAN);
        hdr.putInt(HEADER_SIZE + xml.length); // total_len
        hdr.putInt(PROTO_VERSION);
        hdr.putInt(msgType);
        hdr.putInt(0); // tag
        hdr.flip();
        channel.write(hdr);
        channel.write(ByteBuffer.wrap(xml));
    }

    /** 读一个 usbmuxd plist 回复（阻塞直到收到完整 plist）。 */
    private PlistResponse recvPlist() throws IOException {
        return recvPlist(30_000);
    }

    private PlistResponse recvPlist(long timeoutMs) throws IOException {
        // Unix domain socket 不支持 socket().setSoTimeout()，用 NIO Selector 实现超时
        java.nio.channels.Selector selector = java.nio.channels.Selector.open();
        channel.configureBlocking(false);
        channel.register(selector, java.nio.channels.SelectionKey.OP_READ);

        ByteBuffer buf = ByteBuffer.allocate(65536);
        long deadline = System.currentTimeMillis() + timeoutMs;

        try {
            while (true) {
                long remaining = Math.max(1, deadline - System.currentTimeMillis());
                int ready = selector.select(remaining);
                if (ready == 0) return null; // timeout

                ByteBuffer tmp = ByteBuffer.allocate(4096);
                int n = channel.read(tmp);
                if (n < 0) return null;
                if (n == 0) continue;
                tmp.flip();
                buf.put(tmp);

                // 扫描是否有 </plist>
                byte[] data = new byte[buf.position()];
                buf.flip();
                buf.get(data);
                buf.clear();
                buf.put(data);

                String s = new String(data, StandardCharsets.UTF_8);
                int end = s.indexOf("</plist>");
                if (end > 0) {
                    int xmlStart = s.indexOf("<?xml");
                    if (xmlStart < 0) xmlStart = 0;
                    String xml = s.substring(xmlStart, end + "</plist>".length());
                    Map<String, Object> dict = PlistCodec.parseXml(xml.getBytes(StandardCharsets.UTF_8));
                    return new PlistResponse(dict);
                }
            }
        } finally {
            selector.close();
            channel.configureBlocking(true); // 恢复阻塞模式
        }
    }

    // ---- QuickTime 隧道帧 I/O（Connect 成功后使用）----

    /** Connect 成功后，往 TCP tunnel 写一个 QuickTime 协议帧（自动带 4B LE len header）。 */
    public void writeFrame(byte[] payload) throws IOException {
        ByteBuffer frame = ByteBuffer.allocate(4 + payload.length).order(ByteOrder.LITTLE_ENDIAN);
        frame.putInt(payload.length); // 注意：QuickTime 帧的 4B len 只包含 payload（不含自己）
        frame.put(payload);
        frame.flip();
        channel.write(frame);
    }

    /** Connect 成功后，从 TCP tunnel 读一个 QuickTime 协议帧（阻塞直到完整帧）。
     *  @return 完整帧字节（包含 4B LE len header），null 表示 EOF */
    public byte[] readFrame() throws IOException {
        ByteBuffer lenBuf = ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN);
        while (lenBuf.hasRemaining()) {
            int n = channel.read(lenBuf);
            if (n < 0) return null;
        }
        lenBuf.flip();
        int len = lenBuf.getInt();
        // QuickTime 帧 len 字段就是完整帧总长度（包含自己的 4B header），所以 payload = len - 4
        if (len < 4 || len > 1_000_000) {
            throw new IOException("Invalid QuickTime frame len: " + len);
        }
        byte[] payload = new byte[len - 4];
        ByteBuffer pBuf = ByteBuffer.wrap(payload);
        while (pBuf.hasRemaining()) {
            int n = channel.read(pBuf);
            if (n < 0) break;
        }
        // 返回完整帧（4B header + payload）
        byte[] full = new byte[len];
        ByteBuffer.wrap(full).order(ByteOrder.LITTLE_ENDIAN).putInt(0, len);
        System.arraycopy(payload, 0, full, 4, payload.length);
        return full;
    }

    public SocketChannel getChannel() { return channel; }

    @Override
    public void close() {
        try { if (channel != null) channel.close(); } catch (IOException ignored) {}
    }

    // ---- helpers ----

    private static Map<String, Object> map(Object... kv) {
        Map<String, Object> m = new LinkedHashMap<>();
        for (int i = 0; i < kv.length; i += 2) {
            String key = (String) kv[i];
            Object val = kv[i + 1];
            // 纯数字 string → integer plist
            if (val instanceof String && ((String) val).matches("\\d+")) {
                m.put(key, Long.parseLong((String) val));
            } else {
                m.put(key, val);
            }
        }
        return m;
    }

    // ---- data classes ----

    public static class DeviceInfo {
        public final long deviceID;
        public final String message;
        public final Map<String, Object> properties;

        public DeviceInfo(long deviceID, String message, Map<String, Object> properties) {
            this.deviceID = deviceID;
            this.message = message;
            this.properties = properties;
        }

        public String udid() {
            if (properties != null && properties.get("UniqueDeviceID") != null) {
                return properties.get("UniqueDeviceID").toString();
            }
            return String.valueOf(deviceID);
        }

        public String name() {
            if (properties != null && properties.get("DeviceName") != null) {
                return properties.get("DeviceName").toString();
            }
            return null;
        }

        @Override
        public String toString() {
            return "Device{id=" + deviceID + ", udid=" + udid() + ", name=" + name() + "}";
        }
    }

    /** usbmuxd 回复 plist 容器，带 Result 判断辅助方法。 */
    public static class PlistResponse {
        private final Map<String, Object> dict;

        public PlistResponse(Map<String, Object> dict) { this.dict = dict; }

        public Map<String, Object> plist() { return dict; }

        public boolean isResultOk() {
            Object number = dict.get("Number");
            if (number instanceof Number) {
                return ((Number) number).intValue() == 0;
            }
            // 有些 Result 消息不带 Number，默认认为 OK（只看是否有 MessageType=Result）
            return "Result".equals(dict.get("MessageType"));
        }
    }

    // ---- plist XML codec ----

    public static final class PlistCodec {
        public static byte[] toXml(Map<String, Object> dict) {
            StringBuilder sb = new StringBuilder(256);
            sb.append("<?xml version=\"1.0\" encoding=\"UTF-8\"?>");
            sb.append("<!DOCTYPE plist PUBLIC \"-//Apple//DTD PLIST 1.0//EN\" \"http://www.apple.com/DTDs/PropertyList-1.0.dtd\">");
            sb.append("<plist version=\"1.0\"><dict>");
            writeDictBody(sb, dict);
            sb.append("</dict></plist>");
            return sb.toString().getBytes(StandardCharsets.UTF_8);
        }

        private static void writeDictBody(StringBuilder sb, Map<String, Object> dict) {
            for (Map.Entry<String, Object> e : dict.entrySet()) {
                sb.append("<key>").append(escapeXml(e.getKey())).append("</key>");
                Object v = e.getValue();
                if (v == null) { sb.append("<null/>"); }
                else if (v instanceof Boolean) { sb.append((Boolean) v ? "<true/>" : "<false/>"); }
                else if (v instanceof Integer || v instanceof Long) {
                    sb.append("<integer>").append(v).append("</integer>");
                } else if (v instanceof Number) {
                    sb.append("<real>").append(v).append("</real>");
                } else if (v instanceof String) {
                    sb.append("<string>").append(escapeXml((String) v)).append("</string>");
                } else if (v instanceof Map) {
                    sb.append("<dict>");
                    @SuppressWarnings("unchecked")
                    Map<String, Object> inner = (Map<String, Object>) v;
                    writeDictBody(sb, inner);
                    sb.append("</dict>");
                } else {
                    sb.append("<string>").append(escapeXml(v.toString())).append("</string>");
                }
            }
        }

        private static String escapeXml(String s) {
            return s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
                    .replace("\"", "&quot;");
        }

        public static Map<String, Object> parseXml(byte[] xmlBytes) {
            String xml = new String(xmlBytes, StandardCharsets.UTF_8);
            try {
                javax.xml.parsers.DocumentBuilderFactory dbf = javax.xml.parsers.DocumentBuilderFactory.newInstance();
                // usbmuxd plist 带 Apple DOCTYPE，允许它（安全可控的固定 DTD）
                dbf.setFeature("http://xml.org/sax/features/external-general-entities", false);
                dbf.setFeature("http://xml.org/sax/features/external-parameter-entities", false);
                dbf.setFeature("http://apache.org/xml/features/nonvalidating/load-external-dtd", false);
                org.w3c.dom.Document doc = dbf.newDocumentBuilder()
                        .parse(new org.xml.sax.InputSource(new java.io.StringReader(xml)));
                org.w3c.dom.Element root = doc.getDocumentElement();
                org.w3c.dom.NodeList dictNodes = root.getElementsByTagName("dict");
                if (dictNodes.getLength() == 0) return new LinkedHashMap<>();
                return parseDict((org.w3c.dom.Element) dictNodes.item(0));
            } catch (Exception e) {
                throw new RuntimeException("plist parse failed: " + e.getMessage(), e);
            }
        }

        private static Map<String, Object> parseDict(org.w3c.dom.Element dict) {
            Map<String, Object> map = new LinkedHashMap<>();
            org.w3c.dom.NodeList kids = dict.getChildNodes();
            String pendingKey = null;
            for (int i = 0; i < kids.getLength(); i++) {
                org.w3c.dom.Node n = kids.item(i);
                if (!(n instanceof org.w3c.dom.Element)) continue;
                org.w3c.dom.Element el = (org.w3c.dom.Element) n;
                String tag = el.getTagName();
                if ("key".equals(tag)) {
                    pendingKey = el.getTextContent();
                } else if (pendingKey != null) {
                    map.put(pendingKey, parseValue(el));
                    pendingKey = null;
                }
            }
            return map;
        }

        private static Object parseValue(org.w3c.dom.Element el) {
            String tag = el.getTagName();
            String text = el.getTextContent() == null ? "" : el.getTextContent().trim();
            switch (tag) {
                case "true": return true;
                case "false": return false;
                case "null": return null;
                case "integer": return Long.parseLong(text);
                case "real": return Double.parseDouble(text);
                case "string": return text;
                case "data": return text;
                case "dict": return parseDict(el);
                default: return text;
            }
        }
    }
}
