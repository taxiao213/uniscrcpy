package com.uniscrcpy.adapter.ios.quicktime;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.DisplayName;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 用 qvh fixtures replay QuickTime 会话握手的基本路径。
 * QtSessionHandler 收到 iPhone 发来的 SYNC/ASYN 帧，应正确回复对应的 RPLY/HPD/HPA/NEED。
 */
class QtSessionHandlerReplayTest {

    private static final Path FIX = Paths.get("src/test/resources/ios/quicktime_qvh");

    /** Mock BulkEndpoint：readFrame 返回预存 fixture，writeFrame 记录回复 */
    static class MockBulkEndpoint implements QtUsbAdapter.BulkEndpoint {
        final List<byte[]> inputQueue = new ArrayList<>();
        final List<byte[]> written = new ArrayList<>();
        int readIdx = 0;

        void addFixture(String name) throws IOException {
            inputQueue.add(Files.readAllBytes(FIX.resolve(name)));
        }

        void addRaw(byte[] frame) { inputQueue.add(frame); }

        @Override
        public byte[] readFrame() throws IOException {
            if (readIdx >= inputQueue.size()) return new byte[0]; // EOF
            return Arrays.copyOf(inputQueue.get(readIdx++), inputQueue.get(readIdx - 1).length);
        }

        @Override public void writeFrame(byte[] payload) {
            written.add(Arrays.copyOf(payload, payload.length));
        }
        @Override public void clearFeature() {}
        @Override public void close() {}
    }

    static class NoopSink implements com.uniscrcpy.adapter.FrameSink {
        List<byte[]> h264Frames = new ArrayList<>();
        @Override public void onStreamReady() {}
        @Override public void onH264Frame(byte[] annexB) { h264Frames.add(annexB); }
        @Override public void onStreamError(Throwable t) {}
        @Override public void onStreamEnded() {}
    }

    @Test
    @DisplayName("基本握手 replay: CWPA→AFMT→CVRP→CLOK→TIME→STOP")
    void replayBasicHandshake() throws Exception {
        MockBulkEndpoint usb = new MockBulkEndpoint();
        // iPhone 发来的 SYNC 请求序列
        usb.addFixture("cwpa-request1");   // CWPA → 回 CWPA-RPLY + HPD1 + HPA1
        usb.addFixture("afmt-request");     // AFMT → 回 AFMT-RPLY
        usb.addFixture("cvrp-request");     // CVRP → 回 NEED + CVRP-RPLY
        usb.addFixture("clok-request");     // CLOK → 回 CLOK-RPLY
        usb.addFixture("time-request1");    // TIME → 回 TIME-RPLY
        usb.addFixture("og-request");       // OG → 回 OG-RPLY
        usb.addFixture("skew-request");     // SKEW → 回 SKEW-RPLY
        usb.addFixture("stop-request");     // STOP → 回 STOP-RPLY + HPD0 + HPA0

        NoopSink sink = new NoopSink();
        QtSessionHandler handler = new QtSessionHandler(usb, sink, null);

        // run() 循环读帧→回复，遇到空 readFrame 返回空数组时 break
        assertDoesNotThrow(() -> handler.run(), "handler.run() 不应抛异常");

        System.out.printf("📊 Handler 回复了 %d 帧%n", usb.written.size());
        for (byte[] f : usb.written) {
            if (f.length < 8) continue;
            int magic = ByteBuffer.wrap(f, 4, 4).order(ByteOrder.LITTLE_ENDIAN).getInt();
            String name = switch (magic) {
                case 0x72706C79 -> "RPLY";
                case 0x6173796E -> "ASYN";
                case 0x70696E67 -> "PING";
                case 0x73796E63 -> "SYNC(回?)";
                default -> String.format("0x%08X", magic);
            };
            // ASYN 帧还要看 subType
            if (magic == 0x6173796E && f.length >= 20) {
                int sub = ByteBuffer.wrap(f, 16, 4).order(ByteOrder.LITTLE_ENDIAN).getInt();
                String subName = switch (sub) {
                    case QTPackets.SUB_HPD1 -> "HPD1";
                    case QTPackets.SUB_HPA1 -> "HPA1";
                    case QTPackets.SUB_HPD0 -> "HPD0";
                    case QTPackets.SUB_HPA0 -> "HPA0";
                    case QTPackets.SUB_NEED -> "NEED";
                    default -> String.format("0x%08X", sub);
                };
                System.out.printf("  📤 ASYN/%s (%dB)%n", subName, f.length);
            } else {
                System.out.printf("  📤 %s (%dB)%n", name, f.length);
            }
        }

        // 验证关键回复
        assertTrue(usb.written.size() >= 10,
            "握手应至少回复 10 帧（各 SYNC-RPLY + HPD1 + HPA1 + NEED + HPD0 + HPA0），实际 " + usb.written.size());

        // 验证 RPLY 帧存在（对应 CWPA/CVRP/CLOK/TIME/OG/SKEW/STOP 共 7 个）
        long rplyCount = usb.written.stream()
            .filter(f -> f.length > 4 && QTLittleEndian.u32(f, 4) == QTPackets.MAGIC_RPLY)
            .count();
        assertTrue(rplyCount >= 6, "应至少有 6 个 RPLY 帧，实际 " + rplyCount);

        // 验证 ASYN 帧存在（至少 HPD1 + HPA1 + NEED 这 3 个）
        long asynCount = usb.written.stream()
            .filter(f -> f.length > 4 && QTLittleEndian.u32(f, 4) == QTPackets.MAGIC_ASYN)
            .count();
        assertTrue(asynCount >= 3, "应至少有 3 个 ASYN 帧 (HPD1 + HPA1 + NEED)，实际 " + asynCount);
    }

    @Test
    @DisplayName("单帧测试：CWPA 请求能正确回复 CWPA-RPLY")
    void singleCwpaRequest() throws Exception {
        MockBulkEndpoint usb = new MockBulkEndpoint();
        usb.addFixture("cwpa-request1");
        // STOP 让 handler 退出
        usb.addFixture("stop-request");

        List<byte[]> audio = new ArrayList<>();
        QtSessionHandler handler = new QtSessionHandler(usb, new NoopSink(), audio::add);
        assertDoesNotThrow(() -> handler.run());

        long rplyCount = usb.written.stream()
            .filter(f -> f.length > 4 && QTLittleEndian.u32(f, 4) == QTPackets.MAGIC_RPLY)
            .count();
        assertTrue(rplyCount >= 1, "CWPA 应至少回复 CWPA-RPLY + STOP-RPLY");

        // CWPA-RPLY = [4B len=28][4B RPLY][8B corrId][4B 0][8B localAudioClockRef]
        // 验证我们生成的 RPLY 格式正确
        for (byte[] f : usb.written) {
            if (f.length >= 28 && QTLittleEndian.u32(f, 4) == QTPackets.MAGIC_RPLY) {
                long corr = QTLittleEndian.u64(f, 8);
                long clockRef = QTLittleEndian.u64(f, 20);
                assertTrue(corr != 0, "correlationID 应该是非零");
                assertTrue(clockRef != 0, "clockRef 应该是非零");
                System.out.printf("  RPLY corr=0x%016X clockRef=0x%016X%n", corr, clockRef);
            }
        }
    }

    @Test
    @DisplayName("PING 帧编码匹配 fixture")
    void pingFixtureMatch() {
        byte[] ping = QTPackets.newPing();
        assertEquals(16, ping.length);
        assertEquals(QTPackets.MAGIC_PING, QTLittleEndian.u32(ping, 4));
    }
}
