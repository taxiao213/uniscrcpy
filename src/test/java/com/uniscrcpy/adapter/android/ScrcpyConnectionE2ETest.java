package com.uniscrcpy.adapter.android;

import com.uniscrcpy.adapter.VideoConfig;
import com.uniscrcpy.adapter.android.scrcpy.ScrcpyProtocol;
import com.uniscrcpy.util.ProcessRunner;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 进程内伪设备端到端测试：真实 ScrcpyConnection 全链路（reverse 拓扑、
 * forward 回退、握手失败重启重试、控制消息 golden），不依赖 adb 可执行文件。
 *
 * <p>伪设备按官方协议扮演 scrcpy-server：accept/连接顺序 video→control、
 * 握手 64B 名 + codecId/宽/高（forward 模式首连接带 1B dummy）、
 * 12B 帧头（ptsAndFlags + size）+ 裸 Annex B。</p>
 *
 * @Author: taxiao
 * Github: https://github.com/taxiao213
 */
class ScrcpyConnectionE2ETest {

    private static final int W = 1080;
    private static final int H = 2400;

    // ---- 可记录命令的 adb 桩 ----
    static class StubRunner implements AdbClient.CommandRunner {
        final List<List<String>> commands = Collections.synchronizedList(new ArrayList<>());
        int reverseFailures;
        volatile int sdk = 0; // E2E 走纯视频路径（音频=off）；音频门控另由 audioSupported 单测覆盖

        @Override
        public ProcessRunner.Result run(List<String> command, long timeoutSec) {
            commands.add(List.copyOf(command));
            String joined = String.join(" ", command);
            if (joined.contains(" reverse ")) {
                if (reverseFailures-- > 0) {
                    return new ProcessRunner.Result(1, "", "cannot bind", false, 0);
                }
            }
            if (joined.contains("getprop ro.build.version.sdk")) {
                return new ProcessRunner.Result(0, String.valueOf(sdk), "", false, 0);
            }
            return new ProcessRunner.Result(0, "ok", "", false, 0);
        }

        int portFromLast(String kind) {
            Pattern pattern = Pattern.compile("tcp:(\\d+)");
            // 快照迭代：后台连接线程仍在追加，synchronizedList 迭代须持同锁（CI 实测 CME）
            List<List<String>> snap;
            synchronized (commands) { snap = new ArrayList<>(commands); }
            for (int i = snap.size() - 1; i >= 0; i--) {
                List<String> cmd = snap.get(i);
                String joined = String.join(" ", cmd);
                if (joined.contains(" " + kind + " ") || joined.endsWith(" " + kind)) {
                    Matcher m = pattern.matcher(joined);
                    if (m.find()) {
                        return Integer.parseInt(m.group(1));
                    }
                }
            }
            return -1;
        }

        int count(String kind) {
            int n = 0;
            List<List<String>> snap;
            synchronized (commands) { snap = new ArrayList<>(commands); }
            for (List<String> cmd : snap) {
                String joined = String.join(" ", cmd);
                if (joined.contains(" " + kind + " ") && !joined.contains("--remove")) {
                    n++;
                }
            }
            return n;
        }

        void awaitCommand(String kind, long timeoutMs) throws InterruptedException {
            long deadline = System.currentTimeMillis() + timeoutMs;
            while (System.currentTimeMillis() < deadline) {
                if (count(kind) > 0) {
                    return;
                }
                Thread.sleep(10);
            }
        }
    }

    // ---- 伪设备（按模式连接或监听） ----
    static class FakeDevice implements AutoCloseable {
        Socket videoSocket;
        Socket controlSocket;
        OutputStream videoOut;
        DataInputStream controlIn;
        OutputStream controlOut;
        ServerSocket forwardListener;
        Thread accepterThread;
        CountDownLatch videoLatch = new CountDownLatch(1);

        /** reverse 模式：设备主动连接宿主监听端口。 */
        void connectReverse(int port) throws IOException {
            videoSocket = new Socket("127.0.0.1", port);
            videoOut = videoSocket.getOutputStream();
            controlSocket = new Socket("127.0.0.1", port);
            controlIn = new DataInputStream(new BufferedInputStream(controlSocket.getInputStream()));
            controlOut = controlSocket.getOutputStream();
        }

        /** forward 模式：设备侧监听，接受宿主连接（video 先、control 后），首连接发 1B dummy。 */
        void listenServe(int port, String name, int codecId, int w, int h,
                         boolean withAudio, List<byte[]> frames) {
            Thread t = new Thread(() -> {
                try {
                    forwardListener = new ServerSocket(port);
                    videoSocket = forwardListener.accept();
                    videoSocket.setTcpNoDelay(true);
                    OutputStream vOut = videoSocket.getOutputStream();
                    vOut.write(0); // forward 模式首连接 1B dummy
                    writeMeta(vOut, name, codecId, w, h);
                    for (byte[] f : frames) {
                        writeFrameOn(vOut, f);
                    }
                    videoLatch.countDown();
                    controlSocket = forwardListener.accept();
                    controlIn = new DataInputStream(new BufferedInputStream(controlSocket.getInputStream()));
                    controlOut = controlSocket.getOutputStream();
                } catch (IOException e) {
                    // 关闭时中断
                }
            }, "fake-device");
            t.setDaemon(true);
            t.start();
        }

        private static void writeMeta(OutputStream out, String name, int codecId, int w, int h)
                throws IOException {
            byte[] buf = new byte[64];
            byte[] nb = name.getBytes(StandardCharsets.UTF_8);
            System.arraycopy(nb, 0, buf, 0, Math.min(nb.length, 63));
            out.write(buf);
            out.write((codecId >> 24) & 0xFF);
            out.write((codecId >> 16) & 0xFF);
            out.write((codecId >> 8) & 0xFF);
            out.write(codecId & 0xFF);
            out.write((w >> 24) & 0xFF);
            out.write((w >> 16) & 0xFF);
            out.write((w >> 8) & 0xFF);
            out.write(w & 0xFF);
            out.write((h >> 24) & 0xFF);
            out.write((h >> 16) & 0xFF);
            out.write((h >> 8) & 0xFF);
            out.write(h & 0xFF);
        }

        private static void writeFrameOn(OutputStream out, byte[] payload) throws IOException {
            long flags = PACKET_KEY;
            out.write((int) (flags >> 56) & 0xFF);
            out.write((int) (flags >> 48) & 0xFF);
            out.write((int) (flags >> 40) & 0xFF);
            out.write((int) (flags >> 32) & 0xFF);
            out.write((int) (flags >> 24) & 0xFF);
            out.write((int) (flags >> 16) & 0xFF);
            out.write((int) (flags >> 8) & 0xFF);
            out.write((int) flags & 0xFF);
            out.write((payload.length >> 24) & 0xFF);
            out.write((payload.length >> 16) & 0xFF);
            out.write((payload.length >> 8) & 0xFF);
            out.write(payload.length & 0xFF);
            out.write(payload);
        }

        private static final long PACKET_KEY = 1L << 62;

        byte[] readControl(int n) throws IOException {
            byte[] buf = new byte[n];
            controlIn.readFully(buf);
            return buf;
        }

        @Override
        public void close() {
            try {
                if (videoSocket != null) {
                    videoSocket.close();
                }
            } catch (IOException ignored) {
            }
            try {
                if (controlSocket != null) {
                    controlSocket.close();
                }
            } catch (IOException ignored) {
            }
            try {
                if (forwardListener != null) {
                    forwardListener.close();
                }
            } catch (IOException ignored) {
            }
            if (accepterThread != null) {
                accepterThread.interrupt();
            }
        }
    }

    // ---- golden：touchDown 控制消息（type=2, action=0, pointerId=-1, x=540, y=1200, w, h, pressure, ab, buttons）----
    private static byte[] expectedTouchDown(int w, int h) {
        var out = new ByteArrayOutputStream();
        out.write(0x02);
        out.write(0x00);
        out.write(0xFF);
        out.write(0xFF);
        out.write(0xFF);
        out.write(0xFF);
        out.write(0xFF);
        out.write(0xFF);
        out.write(0xFF);
        out.write(0xFF);
        out.write((540 >> 24) & 0xFF);
        out.write((540 >> 16) & 0xFF);
        out.write((540 >> 8) & 0xFF);
        out.write(540 & 0xFF);
        out.write((1200 >> 24) & 0xFF);
        out.write((1200 >> 16) & 0xFF);
        out.write((1200 >> 8) & 0xFF);
        out.write(1200 & 0xFF);
        out.write((w >> 8) & 0xFF);
        out.write(w & 0xFF);
        out.write((h >> 8) & 0xFF);
        out.write(h & 0xFF);
        out.write(0xFF);
        out.write(0xFF);
        out.write(0x00);
        out.write(0x00);
        out.write(0x00);
        out.write(0x01);
        out.write(0x00);
        out.write(0x00);
        out.write(0x00);
        out.write(0x01);
        return out.toByteArray();
    }

    private ScrcpyConnection connection(StubRunner stub) {
        return new ScrcpyConnection("SN1", new VideoConfig(720, 20, 60, 2000, 1),
                new AdbClient(Path.of("/adb"), stub));
    }

    @Test
    @Timeout(20)
    void reverseModeHappyPath() throws Exception {
        StubRunner stub = new StubRunner();
        ScrcpyConnection conn = connection(stub);
        ExecutorService ex = Executors.newSingleThreadExecutor();
        FakeDevice dev = new FakeDevice();
        try {
            Future<ScrcpyConnection.VideoChannel> f = ex.submit(conn::establishVideo);
            stub.awaitCommand("reverse", 5000);
            int port = stub.portFromLast("reverse");
            assertThat(port).isGreaterThan(0);
            dev.connectReverse(port);
            dev.videoOut.flush();

            // video 握手（reverse 无 dummy）
            byte[] nameBuf = new byte[64];
            byte[] nameBytes = "FakeDevice".getBytes(StandardCharsets.UTF_8);
            System.arraycopy(nameBytes, 0, nameBuf, 0, nameBytes.length);
            dev.videoOut.write(nameBuf);
            dev.videoOut.write((ScrcpyProtocol.CODEC_ID_H264 >> 24) & 0xFF);
            dev.videoOut.write((ScrcpyProtocol.CODEC_ID_H264 >> 16) & 0xFF);
            dev.videoOut.write((ScrcpyProtocol.CODEC_ID_H264 >> 8) & 0xFF);
            dev.videoOut.write(ScrcpyProtocol.CODEC_ID_H264 & 0xFF);
            dev.videoOut.write((W >> 24) & 0xFF);
            dev.videoOut.write((W >> 16) & 0xFF);
            dev.videoOut.write((W >> 8) & 0xFF);
            dev.videoOut.write(W & 0xFF);
            dev.videoOut.write((H >> 24) & 0xFF);
            dev.videoOut.write((H >> 16) & 0xFF);
            dev.videoOut.write((H >> 8) & 0xFF);
            dev.videoOut.write(H & 0xFF);

            ScrcpyConnection.VideoChannel ch = f.get(10, TimeUnit.SECONDS);
            assertThat(ch.deviceName()).isEqualTo("FakeDevice");
            assertThat(ch.width()).isEqualTo(W);
            assertThat(ch.height()).isEqualTo(H);

            // 帧下发：config → key → inter（config 与 key 在客户端拼接）
            byte[] configPayload = {1, 2, 3, 4};
            writeFrame(dev, 1L << 63, configPayload);
            byte[] keyPayload = {5, 6, 7, 8, 9};
            writeFrame(dev, (1L << 62) | 100, keyPayload);
            byte[] interPayload = {10, 11};
            writeFrame(dev, 200, interPayload);

            // 裸通道按原始帧读取（config→key 的拼接发生在 ScrcpyStream.frameLoop，由帧单测覆盖）
            byte[] m1 = readFrameBytes(ch.input());
            assertThat(m1).containsExactly(1, 2, 3, 4);
            byte[] m2 = readFrameBytes(ch.input());
            assertThat(m2).containsExactly(5, 6, 7, 8, 9);
            byte[] m3 = readFrameBytes(ch.input());
            assertThat(m3).containsExactly(10, 11);

            // 控制消息 golden：触摸按下（32 字节）
            conn.control().touchDown(540, 1200);
            byte[] got = dev.readControl(32);
            assertThat(got).isEqualTo(expectedTouchDown(W, H));

            conn.control().touchUp(540, 1200);
            byte[] up = dev.readControl(32);
            assertThat(up[1]).isEqualTo((byte) 0x01); // ACTION_UP
            assertThat(up[25]).isEqualTo((byte) 0x00); // pressure=0

            // 设备 → 宿主剪贴板推送：伪设备发 TYPE_CLIPBOARD 设备消息 → sink 收到
            java.util.concurrent.BlockingQueue<String> clip =
                    new java.util.concurrent.LinkedBlockingQueue<>();
            conn.setClipboardSink(clip::add);
            String copied = "手机上复制的文本";
            byte[] textBytes = copied.getBytes(StandardCharsets.UTF_8);
            dev.controlOut.write(0); // TYPE_CLIPBOARD
            dev.controlOut.write((textBytes.length >> 24) & 0xFF);
            dev.controlOut.write((textBytes.length >> 16) & 0xFF);
            dev.controlOut.write((textBytes.length >> 8) & 0xFF);
            dev.controlOut.write(textBytes.length & 0xFF);
            dev.controlOut.write(textBytes);
            dev.controlOut.flush();
            assertThat(clip.poll(5, TimeUnit.SECONDS)).isEqualTo(copied);

            // ACK 设备消息（宿主→设备 set-clipboard 确认）不触发 sink 且不断流
            dev.controlOut.write(1);
            dev.controlOut.write(0);
            dev.controlOut.write(0);
            dev.controlOut.write(0);
            dev.controlOut.write(0);
            dev.controlOut.flush();
            conn.control().keyCopy();
            byte[] copyKey = dev.readControl(16);
            assertThat(copyKey[0]).isEqualTo((byte) 0x00); // INJECT_KEYCODE
            // keycode=277 (AKEYCODE_COPY) BE → [4]=0x01 [5]=0x15
            assertThat(copyKey[4]).isEqualTo((byte) 0x01);
            assertThat(copyKey[5]).isEqualTo((byte) 0x15);
        } finally {
            conn.close();
            dev.close();
            ex.shutdownNow();
        }
    }

    private static void writeFrame(FakeDevice dev, long flags, byte[] payload) throws IOException {
        dev.videoOut.write((int) (flags >> 56) & 0xFF);
        dev.videoOut.write((int) (flags >> 48) & 0xFF);
        dev.videoOut.write((int) (flags >> 40) & 0xFF);
        dev.videoOut.write((int) (flags >> 32) & 0xFF);
        dev.videoOut.write((int) (flags >> 24) & 0xFF);
        dev.videoOut.write((int) (flags >> 16) & 0xFF);
        dev.videoOut.write((int) (flags >> 8) & 0xFF);
        dev.videoOut.write((int) flags & 0xFF);
        dev.videoOut.write((payload.length >> 24) & 0xFF);
        dev.videoOut.write((payload.length >> 16) & 0xFF);
        dev.videoOut.write((payload.length >> 8) & 0xFF);
        dev.videoOut.write(payload.length & 0xFF);
        dev.videoOut.write(payload);
        dev.videoOut.flush();
    }

    private static byte[] readFrameBytes(DataInputStream in) throws IOException {
        in.readLong(); // meta
        int size = in.readInt();
        return in.readNBytes(size);
    }

    @Test
    @Timeout(20)
    void forwardFallbackWithDummyByte() throws Exception {
        StubRunner stub = new StubRunner();
        stub.reverseFailures = 1; // 第一次 reverse 失败 → 降级 forward
        ScrcpyConnection conn = connection(stub);
        ExecutorService ex = Executors.newSingleThreadExecutor();
        FakeDevice dev = new FakeDevice();
        try {
            Future<ScrcpyConnection.VideoChannel> f = ex.submit(conn::establishVideo);
            // forward 命令记录后解析端口，伪设备监听并按 forward 协议应答（首连接 dummy）
            stub.awaitCommand("forward", 5000);
            int port = stub.portFromLast("forward");
            assertThat(port).isGreaterThan(0);
            byte[] configPayload = {1, 2, 3};
            byte[] keyPayload = {4, 5, 6};
            dev.listenServe(port, "FakeDevice", ScrcpyProtocol.CODEC_ID_H264, W, H,
                    false, List.of(configPayload, keyPayload));

            ScrcpyConnection.VideoChannel ch = f.get(10, TimeUnit.SECONDS);
            assertThat(ch.width()).isEqualTo(W);
            assertThat(ch.height()).isEqualTo(H);

            // 确认命令序：失败 reverse 一次 + forward 一次
            int reverseCount = stub.count("reverse");
            int forwardCount = stub.count("forward");
            assertThat(reverseCount).isEqualTo(1);
            assertThat(forwardCount).isEqualTo(1);

            // 控制消息经 forward 隧道到达伪设备
            conn.control().touchDown(540, 1200);
            byte[] got = dev.readControl(32);
            assertThat(got).isEqualTo(expectedTouchDown(W, H));
        } finally {
            conn.close();
            dev.close();
            ex.shutdownNow();
        }
    }

    @Test
    @Timeout(30)
    void handshakeFailureRestartsServerOnce() throws Exception {
        StubRunner stub = new StubRunner();
        ScrcpyConnection conn = connection(stub);
        ExecutorService ex = Executors.newSingleThreadExecutor();
        FakeDevice dev = new FakeDevice();
        try {
            Future<ScrcpyConnection.VideoChannel> f = ex.submit(conn::establishVideo);
            // 第一次：伪设备回错 codecId → 触发"重启 server"重试
            stub.awaitCommand("reverse", 5000);
            int port1 = stub.portFromLast("reverse");
            FakeDevice bad = new FakeDevice();
            bad.connectReverse(port1);
            writeHandshakeOnly(bad, "BadDevice", 0x12345678, W, H); // 错 codecId

            // 第二次：新的 reverse 命令（新 scid/端口）→ 正确应答
            long deadline = System.currentTimeMillis() + 10_000;
            while (stub.count("reverse") < 2 && System.currentTimeMillis() < deadline) {
                Thread.sleep(20);
            }
            assertThat(stub.count("reverse")).as("握手失败应自动重启 server 重试一次").isEqualTo(2);
            int port2 = stub.portFromLast("reverse");
            dev.connectReverse(port2);
            dev.videoOut.flush();
            byte[] nameBuf = new byte[64];
            byte[] nameBytes = "FakeDevice".getBytes(StandardCharsets.UTF_8);
            System.arraycopy(nameBytes, 0, nameBuf, 0, nameBytes.length);
            dev.videoOut.write(nameBuf);
            dev.videoOut.write((ScrcpyProtocol.CODEC_ID_H264 >> 24) & 0xFF);
            dev.videoOut.write((ScrcpyProtocol.CODEC_ID_H264 >> 16) & 0xFF);
            dev.videoOut.write((ScrcpyProtocol.CODEC_ID_H264 >> 8) & 0xFF);
            dev.videoOut.write(ScrcpyProtocol.CODEC_ID_H264 & 0xFF);
            dev.videoOut.write((W >> 24) & 0xFF);
            dev.videoOut.write((W >> 16) & 0xFF);
            dev.videoOut.write((W >> 8) & 0xFF);
            dev.videoOut.write(W & 0xFF);
            dev.videoOut.write((H >> 24) & 0xFF);
            dev.videoOut.write((H >> 16) & 0xFF);
            dev.videoOut.write((H >> 8) & 0xFF);
            dev.videoOut.write(H & 0xFF);

            ScrcpyConnection.VideoChannel ch = f.get(10, TimeUnit.SECONDS);
            assertThat(ch.deviceName()).isEqualTo("FakeDevice");
            bad.close();
        } finally {
            conn.close();
            dev.close();
            ex.shutdownNow();
        }
    }

    private static void writeHandshakeOnly(FakeDevice dev, String name, int codecId, int w, int h)
            throws IOException {
        byte[] nameBuf = new byte[64];
        byte[] nameBytes = name.getBytes(StandardCharsets.UTF_8);
        System.arraycopy(nameBytes, 0, nameBuf, 0, Math.min(nameBytes.length, 63));
        dev.videoOut.write(nameBuf);
        dev.videoOut.write((codecId >> 24) & 0xFF);
        dev.videoOut.write((codecId >> 16) & 0xFF);
        dev.videoOut.write((codecId >> 8) & 0xFF);
        dev.videoOut.write(codecId & 0xFF);
        dev.videoOut.write((w >> 24) & 0xFF);
        dev.videoOut.write((w >> 16) & 0xFF);
        dev.videoOut.write((w >> 8) & 0xFF);
        dev.videoOut.write(w & 0xFF);
        dev.videoOut.write((h >> 24) & 0xFF);
        dev.videoOut.write((h >> 16) & 0xFF);
        dev.videoOut.write((h >> 8) & 0xFF);
        dev.videoOut.write(h & 0xFF);
        dev.videoOut.flush();
    }
}
