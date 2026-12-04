package com.uniscrcpy.adapter.ios.http;

import java.io.IOException;
import java.io.OutputStream;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * AirPlay HTTP 响应序列化。状态码 + 少量头 + 可选 body。
 *
 * @Author: taxiao
 * Github: https://github.com/taxiao213
 */
public final class AirPlayResponse {

    private final int status;
    private final Map<String, String> headers = new LinkedHashMap<>();
    private String protocol = "HTTP/1.1";
    private byte[] body = new byte[0];

    private AirPlayResponse(int status) {
        this.status = status;
    }

    /** 响应协议行跟随请求（RTSP/1.0 或 HTTP/1.1）。 */
    public AirPlayResponse protocol(String p) {
        if (p != null && !p.isBlank()) {
            this.protocol = p;
        }
        return this;
    }

    public static AirPlayResponse status(int code) {
        return new AirPlayResponse(code);
    }

    public static AirPlayResponse ok() {
        return status(200);
    }

    public static AirPlayResponse binaryPlist(byte[] body) {
        return ok().header("Content-Type", "application/x-apple-binary-plist").body(body);
    }

    public AirPlayResponse header(String name, String value) {
        headers.put(name, value);
        return this;
    }

    public AirPlayResponse body(byte[] data) {
        this.body = data == null ? new byte[0] : data;
        if (body.length > 0 && !headers.containsKey("Content-Length")) {
            headers.put("Content-Length", String.valueOf(body.length));
        }
        return this;
    }

    public int status() {
        return status;
    }

    /** 响应协议行版本（RTSP/1.0 或 HTTP/1.1）。 */
    public String protocol() {
        return protocol;
    }

    public byte[] body() {
        return body;
    }

    public Map<String, String> headers() {
        return headers;
    }

    /** 按名读取响应头（大小写不敏感）；不存在返回 null。 */
    public String header(String name) {
        for (Map.Entry<String, String> e : headers.entrySet()) {
            if (e.getKey().equalsIgnoreCase(name)) {
                return e.getValue();
            }
        }
        return null;
    }

    public void writeTo(OutputStream out) throws IOException {
        StringBuilder head = new StringBuilder();
        head.append(protocol).append(' ').append(status).append(' ')
                .append(reason(status)).append("\r\n");
        headers.forEach((k, v) -> head.append(k).append(": ").append(v).append("\r\n"));
        if (!headers.containsKey("Content-Length")) {
            head.append("Content-Length: ").append(body.length).append("\r\n");
        }
        head.append("\r\n");
        out.write(head.toString().getBytes(java.nio.charset.StandardCharsets.US_ASCII));
        if (body.length > 0) {
            out.write(body);
        }
        out.flush();
    }

    private static String reason(int code) {
        return switch (code) {
            case 101 -> "Switching Protocols";
            case 200 -> "OK";
            case 400 -> "Bad Request";
            case 404 -> "Not Found";
            case 440 -> "Bad Response";
            case 470 -> "Authentication Required";
            case 500 -> "Internal Server Error";
            default -> "Unknown";
        };
    }
}
