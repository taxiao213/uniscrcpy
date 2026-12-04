package com.uniscrcpy.adapter.ios.http;

import java.io.ByteArrayOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * AirPlay 控制面 HTTP/1.1 请求解析（POST /pair-setup、/fp-setup、/stream 升级等）。
 * 头部 ASCII、body 按 Content-Length 读取（AirPlay 不用 chunked）。
 *
 * @Author: taxiao
 * Github: https://github.com/taxiao213
 */
public final class AirPlayRequest {

    private final String method;
    private final String uri;
    private final String protocol;
    private final Map<String, String> headers;
    private final byte[] body;

    private AirPlayRequest(String method, String uri, String protocol,
                           Map<String, String> headers, byte[] body) {
        this.method = method;
        this.uri = uri;
        this.protocol = protocol;
        this.headers = headers;
        this.body = body;
    }

    /** 从流中读一条完整请求；流结束（对端关闭且无数据）返回 null。 */
    public static AirPlayRequest read(InputStream in) throws IOException {
        String requestLine = readLine(in);
        if (requestLine == null) {
            return null;
        }
        if (requestLine.isBlank()) {
            // 容忍头部前的空行（协议噪声）
            requestLine = readLine(in);
            if (requestLine == null) {
                return null;
            }
        }
        String[] parts = requestLine.trim().split("\\s+");
        if (parts.length < 2) {
            throw new IOException("bad request line: " + requestLine);
        }
        Map<String, String> headers = new LinkedHashMap<>();
        String line;
        while ((line = readLine(in)) != null && !line.isBlank()) {
            int colon = line.indexOf(':');
            if (colon > 0) {
                headers.put(line.substring(0, colon).trim().toLowerCase(),
                        line.substring(colon + 1).trim());
            }
        }
        byte[] body = null;
        String contentLength = headers.get("content-length");
        if (contentLength != null) {
            int len = Integer.parseInt(contentLength.trim());
            body = new byte[len];
            int off = 0;
            while (off < len) {
                int n = in.read(body, off, len - off);
                if (n < 0) {
                    throw new EOFException("body truncated: " + off + "/" + len);
                }
                off += n;
            }
        }
        return new AirPlayRequest(parts[0].toUpperCase(), parts[1],
                parts.length >= 3 ? parts[2] : "HTTP/1.1", headers, body);
    }

    public String method() {
        return method;
    }

    public String uri() {
        return uri;
    }

    /** 路径部分（去 query）。 */
    public String path() {
        int q = uri.indexOf('?');
        return q >= 0 ? uri.substring(0, q) : uri;
    }

    /** 请求协议版本（HTTP/1.1 或 RTSP/1.0，响应需跟随）。 */
    public String protocol() {
        return protocol;
    }

    public Map<String, String> headers() {
        return headers;
    }

    public String header(String name) {
        return headers.get(name.toLowerCase());
    }

    public byte[] body() {
        return body == null ? new byte[0] : body;
    }

    /** 逐行读（CRLF/LF 容错）；对端关闭且无首字节返回 null。 */
    static String readLine(InputStream in) throws IOException {
        ByteArrayOutputStream buf = new ByteArrayOutputStream(80);
        int first = in.read();
        if (first < 0) {
            return null;
        }
        buf.write(first);
        while (true) {
            int c = in.read();
            if (c < 0) {
                break;
            }
            if (c == '\n') {
                break;
            }
            buf.write(c);
        }
        String s = buf.toString(StandardCharsets.US_ASCII);
        return s.endsWith("\r") ? s.substring(0, s.length() - 1) : s;
    }
}
