package com.uniscrcpy.adapter.ios.session;

import java.io.IOException;
import java.io.InterruptedIOException;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetSocketAddress;
import java.net.SocketException;
import java.net.SocketTimeoutException;
import java.time.Instant;
import java.util.HexFormat;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;

/**
 * AirPlay NTP 时钟同步客户端（真机协议，UxPlay raop_ntp.c 行为对齐；非代码引用）。
 *
 * <p>关键事实：SETUP1 后<strong>接收端必须主动向 iPhone 的 timing UDP 端口发
 * 时钟请求</strong>（iPhone 是 NTP server）。发送端等接收端发起同步，约 1s
 * 收不到即终止会话（真机实测：SETUP 响应后 1.01s 断开）。</p>
 *
 * <p>请求 32B：[0]=0x80 [1]=0xd2 [2:4]=0x0007 [8:16]=上次响应的 t3（client_ref），
 * [16:24]=上次响应到达本地时刻，[24:32]=发送时刻 t1（Q32.32 NTP 大端，1900 纪元）。
 * 响应 ≥32B：t1=resp[8:16]（回显）、t2=resp[16:24]、t3=resp[24:32]（Q32.32）。</p>
 *
 * <p>节奏：前 8 个包每 250ms 一个（burst），之后每 3s 一个；每次发送后等响应 300ms。</p>
 *
 * <p>offset 用于音视频同步（M4 音频），镜像流本身的 NTP 时间戳解析在
 * MirroringStreamParser 侧独立进行。</p>
 *
 * @Author: taxiao
 * Github: https://github.com/taxiao213
 */
public final class AirPlayNtpClient implements AutoCloseable {

    private static final long SECONDS_1900_TO_1970 = 2_208_988_800L;
    private static final long NS = 1_000_000_000L;
    private static final int BURST = 8;
    private static final HexFormat HEX = HexFormat.of();

    private final DatagramSocket socket;
    private final InetSocketAddress target;
    private final Consumer<String> log;
    private final AtomicBoolean running = new AtomicBoolean(false);
    private Thread thread;
    private volatile long syncOffsetNs = 0;
    private volatile boolean clientTimeReceived = false;
    private volatile int received;

    public AirPlayNtpClient(DatagramSocket timingSocket, InetSocketAddress target) {
        this(timingSocket, target, null);
    }

    /** @param log 可选诊断日志（每条请求/响应/超时各一行），null 表示不记录。 */
    public AirPlayNtpClient(DatagramSocket timingSocket, InetSocketAddress target,
                            Consumer<String> log) {
        this.socket = timingSocket;
        this.target = target;
        this.log = log;
    }

    /** 启动发送循环（立即发第一个包）。 */
    public void start() {
        if (!running.compareAndSet(false, true)) {
            return;
        }
        thread = new Thread(this::loop, "airplay-ntp-client");
        thread.setDaemon(true);
        thread.start();
    }

    private void loop() {
        try {
            socket.setSoTimeout(300);
        } catch (SocketException e) {
            emit("NTP socket 不可用: " + e);
            return;
        }
        byte[] req = new byte[32];
        req[0] = (byte) 0x80;
        req[1] = (byte) 0xd2;
        req[2] = 0x00;
        req[3] = 0x07;
        int sent = 0;
        while (running.get()) {
            try {
                long t1 = localTimeNs();
                putNtpTimestamp(req, 24, t1);
                socket.send(new DatagramPacket(req, req.length, target));
                sent++;
                emit("NTP 请求 #" + sent + " → " + target.getHostString() + ":" + target.getPort()
                        + "（本机 " + socket.getLocalPort() + "）t1=" + HEX.formatHex(req, 24, 32));

                byte[] buf = new byte[128];
                DatagramPacket pkt = new DatagramPacket(buf, buf.length);
                try {
                    socket.receive(pkt);
                    if (pkt.getLength() < 32) {
                        emit("NTP 响应截断 len=" + pkt.getLength());
                    } else {
                        received++;
                        long r1 = getLongBe(buf, 8);
                        long t2 = getLongBe(buf, 16);
                        long t3 = getLongBe(buf, 24);
                        long t4 = localTimeNs();
                        // 后续请求回填 client_ref（iPhone 的 t3）与响应到达时刻
                        putLongBe(req, 8, t3);
                        putNtpTimestamp(req, 16, t4);
                        long offset = (((t2 - r1) + (t3 - toNtpQ32(t4))) / 2); // Q32.32 有符号差
                        syncOffsetNs = q32ToNsSigned(offset);
                        clientTimeReceived = true;
                        emit("NTP 响应 #" + received + " ← " + pkt.getSocketAddress()
                                + " len=" + pkt.getLength()
                                + " t1=" + HEX.formatHex(buf, 8, 16)
                                + " t2=" + HEX.formatHex(buf, 16, 24)
                                + " t3=" + HEX.formatHex(buf, 24, 32)
                                + " offset=" + (syncOffsetNs / 1_000_000.0) + "ms");
                    }
                } catch (SocketTimeoutException e) {
                    emit("NTP 无响应（300ms）#" + sent);
                }
                Thread.sleep(sent <= BURST ? 250 : 3000);
            } catch (SocketException e) {
                if (running.get()) {
                    emit("NTP socket 已关闭: " + e);
                }
                return;
            } catch (InterruptedIOException e) {
                continue;
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return;
            } catch (IOException e) {
                emit("NTP 发送失败: " + e);
                try {
                    Thread.sleep(200);
                } catch (InterruptedException ie) {
                    Thread.currentThread().interrupt();
                    return;
                }
            }
        }
    }

    /** 当前与 iPhone 时钟的 offset（ns；镜像流 NTP 时间戳 → 本地时钟用）。 */
    public long syncOffsetNs() {
        return syncOffsetNs;
    }

    public boolean isClientTimeReceived() {
        return clientTimeReceived;
    }

    /** 收到的有效响应数（诊断）。 */
    public int received() {
        return received;
    }

    private void emit(String s) {
        if (log != null) {
            log.accept("[NTP] " + s);
        }
    }

    /** 本机墙钟（ns，Unix 纪元）。 */
    static long localTimeNs() {
        Instant now = Instant.now();
        return now.getEpochSecond() * NS + now.getNano();
    }

    /** 写 Q32.32 NTP 时间戳（1900 纪元，大端）。 */
    private static void putNtpTimestamp(byte[] buf, int off, long epochNs) {
        putLongBe(buf, off, toNtpQ32(epochNs));
    }

    private static long toNtpQ32(long epochNs) {
        long seconds = epochNs / NS + SECONDS_1900_TO_1970;
        long frac = ((epochNs % NS) << 32) / NS;
        return (seconds << 32) | (frac & 0xFFFFFFFFL);
    }

    /** 两个 Q32.32 时间戳之差 → 有符号 ns。 */
    private static long q32ToNsSigned(long q) {
        long seconds = q >> 32; // 已是差值，不再减纪元偏移
        long frac = q & 0xFFFFFFFFL;
        return seconds * NS + ((frac * NS) >> 32);
    }

    private static void putLongBe(byte[] b, int off, long v) {
        for (int i = 0; i < 8; i++) {
            b[off + i] = (byte) (v >>> (56 - 8 * i));
        }
    }

    private static long getLongBe(byte[] b, int off) {
        long v = 0;
        for (int i = 0; i < 8; i++) {
            v = (v << 8) | (b[off + i] & 0xFFL);
        }
        return v;
    }

    @Override
    public void close() {
        running.set(false);
        Thread t = thread;
        if (t != null) {
            t.interrupt();
        }
    }
}
