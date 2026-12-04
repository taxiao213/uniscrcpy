package com.uniscrcpy.adapter.ios;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.StandardProtocolFamily;
import java.net.UnixDomainSocketAddress;
import java.nio.channels.SocketChannel;
import java.nio.file.Files;
import java.nio.file.Path;

/**
 * iphone-control daemon 控制接口的端点抽象：macOS/Linux 用 Unix socket（ctl.sock），
 * Windows 用本机回环 TCP（fork 的 transport 模块在 Windows 上以 {@code 127.0.0.1:27042}
 * 文本端点替代 ctl.sock，协议逐字节一致：每行一个 JSON 请求/响应，screen_stream 后接裸帧）。
 *
 * <p>端点解析优先级：系统属性 {@code uniscrcpy.ios.endpoint}（调试覆盖）→
 * 环境变量 {@code ICTL_SOCKET}（与 daemon 侧同名约定）→ 平台默认。
 * 两种端点都通过 {@link #open(String)} 返回 {@link SocketChannel}，
 * 上层（IosDaemonSock / DaemonVideoStream / IpcHttpControl）的读写逻辑平台无关。</p>
 */
public final class IpcEndpoint {

    /** Windows 默认端点：fork crates/ictl-protocol/src/transport.rs 的 WINDOWS_DEFAULT_ENDPOINT。 */
    static final String WINDOWS_DEFAULT = "127.0.0.1:27042";

    /** macOS/Linux 默认 ctl.sock 路径（沿用上游 XDG 约定；与迁移前行为一致）。 */
    static final String UNIX_DEFAULT =
            System.getenv("XDG_RUNTIME_DIR") != null
                    ? System.getenv("XDG_RUNTIME_DIR") + "/iphone-control/ctl.sock"
                    : System.getProperty("user.home") + "/.local/share/iphone-control/ctl.sock";

    private IpcEndpoint() {
    }

    static boolean isWindows() {
        return System.getProperty("os.name", "").toLowerCase().contains("windows");
    }

    /** 解析生效端点（系统属性 → ICTL_SOCKET 环境变量 → 平台默认）。 */
    public static String resolve() {
        String override = System.getProperty("uniscrcpy.ios.endpoint");
        if (override != null && !override.isBlank()) {
            return override.trim();
        }
        String env = System.getenv("ICTL_SOCKET");
        if (env != null && !env.isBlank()) {
            return env.trim();
        }
        return isWindows() ? WINDOWS_DEFAULT : UNIX_DEFAULT;
    }

    /** 是否 TCP 形态（{@code host:port} 文本；绝对 Unix 路径不含这种尾缀）。 */
    public static boolean isTcp(String endpoint) {
        int i = endpoint.lastIndexOf(':');
        if (i <= 0 || i == endpoint.length() - 1) {
            return false;
        }
        String port = endpoint.substring(i + 1);
        return !endpoint.startsWith("/") && port.chars().allMatch(Character::isDigit) && port.length() <= 5;
    }

    /** 打开一条连接。返回的 channel 为阻塞模式（video 流）；控制通道调用方自行切非阻塞。 */
    public static SocketChannel open(String endpoint) throws IOException {
        if (isTcp(endpoint)) {
            int i = endpoint.lastIndexOf(':');
            String host = endpoint.substring(0, i);
            int port = Integer.parseInt(endpoint.substring(i + 1));
            SocketChannel ch = SocketChannel.open();
            ch.connect(new InetSocketAddress(host, port));
            return ch;
        }
        SocketChannel ch = SocketChannel.open(StandardProtocolFamily.UNIX);
        ch.connect(UnixDomainSocketAddress.of(Path.of(endpoint)));
        return ch;
    }

    /**
     * 轻量存在性判断（探测"daemon 可能在线"，不建连）：
     * UDS 查 socket 文件；TCP 无法不连接就判断端口，恒 true，真实可达性由 open/testSock 把关。
     */
    public static boolean exists(String endpoint) {
        if (isTcp(endpoint)) {
            return true;
        }
        return Files.exists(Path.of(endpoint));
    }

    /** 人读描述（日志与状态栏）。 */
    public static String describe(String endpoint) {
        return isTcp(endpoint) ? "daemon IPC tcp://" + endpoint : "daemon IPC ctl.sock " + endpoint;
    }
}
