package com.uniscrcpy.adapter.ios.mdns;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/**
 * mDNS 报文编码/解码（DNS-SD 服务发现，RFC 1035/6762/6763 子集）。
 * 接收端用途：应答 _airplay/_raop 的 PTR 查询并随附 SRV/TXT/A 记录。
 *
 * @Author: taxiao
 * Github: https://github.com/taxiao213
 */
public final class DnsPacket {

    public static final int TYPE_PTR = 12;
    public static final int TYPE_SRV = 33;
    public static final int TYPE_TXT = 16;
    public static final int TYPE_A = 1;

    /** 一条资源记录。name 用点分形式；rdata 各类型自行编码。 */
    public record Record(String name, int type, int ttl, byte[] rdata) {
    }

    private DnsPacket() {
    }

    /** 编码 mDNS 应答（ID=0, QR=1, AA=1；无问题区，答案直排）。 */
    public static byte[] encodeResponse(List<Record> answers) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.write(0x00);
        out.write(0x00); // ID=0
        out.write(0x84);
        out.write(0x00); // flags: QR|AA
        out.write(0x00);
        out.write(0x00); // QDCOUNT=0
        out.write((answers.size() >> 8) & 0xFF);
        out.write(answers.size() & 0xFF); // ANCOUNT
        out.write(0x00);
        out.write(0x00); // NSCOUNT=0
        out.write(0x00);
        out.write(0x00); // ARCOUNT=0
        for (Record r : answers) {
            writeName(out, r.name());
            out.write((r.type() >> 8) & 0xFF);
            out.write(r.type() & 0xFF);
            // RFC 6762 §10.2：PTR 为共享记录不得置 cache-flush 位（0x8000）；
            // 仅唯一记录（SRV/TXT/A）置 cache-flush（0x8001）。
            out.write(r.type() == TYPE_PTR ? 0x00 : 0x80);
            out.write(0x01); // class IN
            out.write((r.ttl() >> 24) & 0xFF);
            out.write((r.ttl() >> 16) & 0xFF);
            out.write((r.ttl() >> 8) & 0xFF);
            out.write(r.ttl() & 0xFF);
            out.write((r.rdata().length >> 8) & 0xFF);
            out.write(r.rdata().length & 0xFF);
            out.write(r.rdata(), 0, r.rdata().length);
        }
        return out.toByteArray();
    }

    /** 解码查询里的全部名字（用于匹配 _airplay/_raop）。 */
    public static List<String> decodeQueryNames(byte[] data) {
        List<String> names = new ArrayList<>();
        if (data.length < 12) {
            return names;
        }
        int qd = ((data[4] & 0xFF) << 8) | (data[5] & 0xFF);
        int off = 12;
        for (int i = 0; i < qd && off < data.length; i++) {
            int[] next = new int[1];
            names.add(readName(data, off, next));
            off = next[0] + 4; // 跳过 type+class
        }
        return names;
    }

    /** 点分名字 → DNS 标签序列。 */
    public static byte[] encodeName(String dotted) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        for (String label : dotted.split("\\.")) {
            if (label.isEmpty()) {
                continue;
            }
            byte[] raw = label.getBytes(StandardCharsets.US_ASCII);
            out.write(Math.min(raw.length, 63));
            out.write(raw, 0, Math.min(raw.length, 63));
        }
        out.write(0x00);
        return out.toByteArray();
    }

    static String readName(byte[] data, int off, int[] nextOut) {
        StringBuilder sb = new StringBuilder();
        int pos = off;
        while (pos < data.length) {
            int len = data[pos] & 0xFF;
            if (len == 0) {
                pos++;
                break;
            }
            if ((len & 0xC0) == 0xC0) { // 压缩指针（查询名中罕见，容错）
                pos += 2;
                break;
            }
            if (sb.length() > 0) {
                sb.append('.');
            }
            int end = Math.min(pos + 1 + len, data.length);
            sb.append(new String(data, pos + 1, end - pos - 1, StandardCharsets.US_ASCII));
            pos = end;
        }
        if (nextOut != null) {
            nextOut[0] = pos;
        }
        return sb.toString();
    }

    private static void writeName(ByteArrayOutputStream out, String dotted) {
        byte[] name = encodeName(dotted);
        out.write(name, 0, name.length);
    }

    // —— rdata 编码器 ——

    /** PTR rdata：目标名字。 */
    public static byte[] rdataPtr(String target) {
        return encodeName(target);
    }

    /** SRV rdata：priority(0) weight(0) port(2B) target。 */
    public static byte[] rdataSrv(int port, String target) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.write(0x00);
        out.write(0x00);
        out.write(0x00);
        out.write(0x00);
        out.write((port >> 8) & 0xFF);
        out.write(port & 0xFF);
        byte[] name = encodeName(target);
        out.write(name, 0, name.length);
        return out.toByteArray();
    }

    /** TXT rdata：多条 "key=value" 或纯 key 文本串。 */
    public static byte[] rdataTxt(List<String> entries) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        for (String e : entries) {
            byte[] raw = e.getBytes(StandardCharsets.US_ASCII);
            if (raw.length == 0 || raw.length > 255) {
                continue;
            }
            out.write(raw.length);
            out.write(raw, 0, raw.length);
        }
        return out.toByteArray();
    }

    /** A rdata：IPv4 四字节。 */
    public static byte[] rdataA(byte[] ipv4) {
        byte[] out = new byte[4];
        System.arraycopy(ipv4, 0, out, 0, 4);
        return out;
    }
}
