package com.uniscrcpy.adapter.ios;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.net.StandardProtocolFamily;
import java.net.UnixDomainSocketAddress;
import java.nio.ByteBuffer;
import java.nio.channels.ServerSocketChannel;
import java.nio.channels.SocketChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** IpcEndpoint：端点判定、解析优先级、TCP/UDS 打开往返。 */
class IpcEndpointTest {

    @Test
    @DisplayName("host:port 判 TCP，带盘符/无数字尾的路径不误判")
    void tcpDetection() {
        assertTrue(IpcEndpoint.isTcp("127.0.0.1:27042"));
        assertTrue(IpcEndpoint.isTcp("localhost:1"));
        assertFalse(IpcEndpoint.isTcp("/tmp/iphone-control/ctl.sock"));
        assertFalse(IpcEndpoint.isTcp("C:/tata/ctl.sock"));  // Windows 绝对路径（尾不是数字）
        assertFalse(IpcEndpoint.isTcp("127.0.0.1:"));
        assertFalse(IpcEndpoint.isTcp("no:colons:here.sock")); // 数字尾>5位/非数字都算路径
    }

    @Test
    @DisplayName("resolve：系统属性覆盖环境变量与平台默认")
    void resolvePrefersProperty() {
        String previous = System.getProperty("uniscrcpy.ios.endpoint");
        try {
            System.setProperty("uniscrcpy.ios.endpoint", "127.0.0.1:28000");
            assertEquals("127.0.0.1:28000", IpcEndpoint.resolve());
        } finally {
            if (previous == null) {
                System.clearProperty("uniscrcpy.ios.endpoint");
            } else {
                System.setProperty("uniscrcpy.ios.endpoint", previous);
            }
        }
        // 清除后回平台默认：形态必须是二者之一
        String resolved = IpcEndpoint.resolve();
        assertTrue(IpcEndpoint.isTcp(resolved) || resolved.endsWith("ctl.sock"), resolved);
    }

    @Test
    @DisplayName("TCP 回环往返：open 后逐行 JSON 可写可读")
    void tcpRoundtrip() throws Exception {
        try (ServerSocketChannel server = ServerSocketChannel.open()) {
            server.bind(new java.net.InetSocketAddress("127.0.0.1", 0));
            int port = ((java.net.InetSocketAddress) server.getLocalAddress()).getPort();
            String endpoint = "127.0.0.1:" + port;
            assertTrue(IpcEndpoint.exists(endpoint), "TCP exists 恒真（可达性交给 open）");

            Thread echo = new Thread(() -> {
                try (SocketChannel peer = server.accept()) {
                    ByteBuffer buf = ByteBuffer.allocate(64);
                    int n = peer.read(buf);
                    buf.flip();
                    peer.write(buf.slice());
                } catch (Exception ignored) {
                    // 单次测试通道，失败由主线程超时暴露
                }
            });
            echo.setDaemon(true);
            echo.start();

            try (SocketChannel ch = IpcEndpoint.open(endpoint)) {
                ch.write(StandardCharsets.UTF_8.encode("{\"op\":\"status\"}\n"));
                ByteBuffer buf = ByteBuffer.allocate(64);
                long deadline = System.nanoTime() + 5_000_000_000L;
                StringBuilder sb = new StringBuilder();
                while (System.nanoTime() < deadline) {
                    buf.clear();
                    int n = ch.read(buf);
                    if (n < 0) {
                        break;
                    }
                    buf.flip();
                    sb.append(StandardCharsets.UTF_8.decode(buf));
                    if (sb.indexOf("\n") >= 0) {
                        break;
                    }
                }
                assertEquals("{\"op\":\"status\"}\n", sb.toString());
            }
        }
    }

    @Test
    @DisplayName("UDS 往返：mac/Linux 上 open+行协议可用；Windows 跳过")
    void unixRoundtrip() throws Exception {
        assumeTrue(!IpcEndpoint.isWindows(), "Windows 无 UDS 测试环境");
        Path dir = Files.createTempDirectory("uniscrcpy-ipc");
        Path sock = dir.resolve("ctl.sock");
        try (ServerSocketChannel listener = ServerSocketChannel.open(StandardProtocolFamily.UNIX)) {
            listener.bind(UnixDomainSocketAddress.of(sock));
            try (SocketChannel ch = IpcEndpoint.open(sock.toString())) {
                assertFalse(IpcEndpoint.isTcp(sock.toString()), "unix 路径不判 TCP");
                ByteBuffer out = ByteBuffer.wrap("ping\n".getBytes(StandardCharsets.UTF_8));
                ch.write(out);
                SocketChannel peer = listener.accept();
                ByteBuffer in = ByteBuffer.allocate(16);
                StringBuilder sb = new StringBuilder();
                long deadline = System.nanoTime() + 5_000_000_000L;
                while (System.nanoTime() < deadline && sb.indexOf("\n") < 0) {
                    in.clear();
                    int n = peer.read(in);
                    if (n < 0) {
                        break;
                    }
                    in.flip();
                    sb.append(StandardCharsets.UTF_8.decode(in));
                }
                assertEquals("ping\n", sb.toString());
            }
        } finally {
            Files.deleteIfExists(sock);
            Files.deleteIfExists(dir);
        }
    }

    @Test
    @DisplayName("exists：不存在的 unix 路径为 false")
    void existsFalseForMissingUnix() {
        assertFalse(IpcEndpoint.exists("/nonexistent/dir/ctl.sock"));
    }
}
