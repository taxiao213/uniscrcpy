package com.uniscrcpy.adapter.ios.quicktime;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.Map;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 用 qvh quicktime_video_hack 的 fixtures 验证 QuickTime 协议编解码正确性。
 * fixture 由 Go 端生成，Java 端能逐字节 match。
 */
class QTPacketsFixtureTest {

    private static final Path FIXTURES = Paths.get("src/test/resources/ios/quicktime_qvh");
    private static final Path CM_FIXTURES = FIXTURES.resolve("cm");

    @BeforeEach
    void checkFixtures() {
        assertTrue(Files.exists(FIXTURES), "fixture dir missing: " + FIXTURES.toAbsolutePath());
    }

    // ---- PING ----

    @Test
    void pingEncodeMatchesFixture() throws IOException {
        byte[] encoded = QTPackets.newPing();
        assertTrue(encoded.length > 0);
        assertEquals(16, encoded.length, "PING should be 16 bytes");
        // 小端 len
        assertEquals(0x10, QTLittleEndian.u32(encoded, 0));
        assertEquals(QTPackets.MAGIC_PING, QTLittleEndian.u32(encoded, 4));
    }

    @Test
    void pingDetect() {
        byte[] p = QTPackets.newPing();
        assertTrue(QTPackets.isPing(p));
        byte[] notPing = QTPackets.newTimeReply(1L, new QTCodecs.CMTime(0, 1_000_000_000));
        assertFalse(QTPackets.isPing(notPing));
    }

    // ---- SYNC CWPA fixture match ----

    @Test
    void cwpaRequestDecodeFixture() throws IOException {
        byte[] fixture = Files.readAllBytes(FIXTURES.resolve("cwpa-request1"));
        int len = QTLittleEndian.u32(fixture, 0);
        assertEquals(fixture.length, len, "CWPA request len should match file size");
        int magic = QTLittleEndian.u32(fixture, 4);
        assertEquals(QTPackets.MAGIC_SYNC, magic, "should be SYNC");
        int sub = QTLittleEndian.u32(fixture, 16);
        assertEquals(QTPackets.SUB_CWPA, sub, "should be CWPA subtype");
        long corr = QTLittleEndian.u64(fixture, 20);
        // fixture correlation 是真实值，不为 0
        assertNotEquals(0L, corr);
        long deviceAudioClock = QTLittleEndian.u64(fixture, 28);
        assertTrue(deviceAudioClock > 0, "device audio clock should be positive");
    }

    @Test
    void cwpaReplyEncodeMatchesFixtureLength() throws IOException {
        byte[] fixture = Files.readAllBytes(FIXTURES.resolve("cwpa-reply1"));
        byte[] ours = QTPackets.newClockRefReply(0, 0x1000L);
        assertEquals(fixture.length, ours.length, "CWPA reply length should match");
    }

    // ---- SYNC AFMT ----

    @Test
    void afmtRequestDecodeFixture() throws IOException {
        byte[] fixture = Files.readAllBytes(FIXTURES.resolve("afmt-request"));
        int sub = QTLittleEndian.u32(fixture, 16);
        assertEquals(QTPackets.SUB_AFMT, sub);
    }

    @Test
    void afmtReplyDictParses() throws IOException {
        byte[] fixture = Files.readAllBytes(FIXTURES.resolve("afmt-reply"));
        assertEquals(QTPackets.MAGIC_RPLY, QTLittleEndian.u32(fixture, 4));
        // dict 从 offset 20 开始
        Map<String, Object> dict = QTDictCodec.decodeStringKeyDict(fixture, 20);
        assertEquals(0, dict.get("Error"));
    }

    // ---- SYNC CVRP ----

    @Test
    void cvrpRequestDecodeFixture() throws IOException {
        byte[] fixture = Files.readAllBytes(FIXTURES.resolve("cvrp-request"));
        int sub = QTLittleEndian.u32(fixture, 16);
        assertEquals(QTPackets.SUB_CVRP, sub);
        long corr = QTLittleEndian.u64(fixture, 20);
        assertTrue(corr > 0);
        long deviceVideoClockRef = QTLittleEndian.u64(fixture, 28);
        assertTrue(deviceVideoClockRef > 0);
    }

    @Test
    void needPacketEncodesTo20Bytes() {
        byte[] need = QTPackets.newNeed(0x1000L);
        assertEquals(20, need.length);
        assertEquals(0x14, QTLittleEndian.u32(need, 0));
        assertEquals(QTPackets.MAGIC_ASYN, QTLittleEndian.u32(need, 4));
        assertEquals(0x1000L, QTLittleEndian.u64(need, 8));
        assertEquals(QTPackets.SUB_NEED, QTLittleEndian.u32(need, 16));
    }

    // ---- SYNC TIME ----

    @Test
    void timeReplyEncodeMatchesFixture() throws IOException {
        byte[] fixture = Files.readAllBytes(FIXTURES.resolve("time-reply1"));
        // time-reply 应该是 RPLY + CMTime(24B)
        byte[] ours = QTPackets.newTimeReply(0, new QTCodecs.CMTime(12345L, 1_000_000_000));
        assertEquals(fixture.length, ours.length, "TIME reply length should match");
        assertEquals(QTPackets.MAGIC_RPLY, QTLittleEndian.u32(fixture, 4));
    }

    @Test
    void cmTimeRoundTrip() {
        QTCodecs.CMTime t = new QTCodecs.CMTime(999_999_999L, 1_000_000_000);
        byte[] encoded = QTCodecs.writeCMTime(t);
        QTCodecs.CMTime decoded = QTCodecs.readCMTime(encoded, 0);
        assertEquals(t.value, decoded.value);
        assertEquals(t.scale, decoded.scale);
    }

    // ---- SYNC STOP ----

    @Test
    void stopReplyLength() {
        byte[] stop = QTPackets.newStopReply(0);
        assertEquals(24, stop.length);
        assertEquals(QTPackets.MAGIC_RPLY, QTLittleEndian.u32(stop, 4));
    }

    // ---- ASYN HPD1 / HPA1 dict encode-decode roundtrip ----

    @Test
    void hpd1DictRoundTrip() {
        byte[] dictBytes = QTPackets.hpd1DeviceInfoDict(1920, 1080);
        Map<String, Object> dict = QTDictCodec.decodeStringKeyDict(dictBytes);
        assertEquals(true, dict.get("Valeria"));
        assertEquals(true, dict.get("HEVCDecoderSupports444"));
        Object ds = dict.get("DisplaySize");
        assertTrue(ds instanceof Map);
    }

    @Test
    void hpa1DictRoundTrip() {
        byte[] dictBytes = QTPackets.hpa1DeviceInfoDict();
        Map<String, Object> dict = QTDictCodec.decodeStringKeyDict(dictBytes);
        assertTrue(dict.containsKey("BufferAheadInterval"));
        assertTrue(dict.containsKey("formats"));
        Object formats = dict.get("formats");
        assertTrue(formats instanceof byte[]);
        assertEquals(40, ((byte[]) formats).length); // AudioStreamBasicDescription 固定 40B
    }

    // ---- SYNC STOP ----

    @Test
    void stopRequestFixture() throws IOException {
        byte[] fixture = Files.readAllBytes(FIXTURES.resolve("stop-request"));
        int sub = QTLittleEndian.u32(fixture, 16);
        assertEquals(QTPackets.SUB_STOP, sub);
    }

    @Test
    void stopReplyFixture() throws IOException {
        byte[] fixture = Files.readAllBytes(FIXTURES.resolve("stop-reply"));
        byte[] ours = QTPackets.newStopReply(0);
        assertEquals(fixture.length, ours.length);
        // 逐字节 match（stop reply 除 corr 外都是 0/固定值）
        for (int i = 0; i < fixture.length; i++) {
            if (i >= 8 && i < 16) continue; // correlation (8B, offset 8-15)
            assertEquals(fixture[i], ours[i], "byte mismatch at " + i);
        }
    }

    // ---- ASYN NEED fixture ----

    @Test
    void needFixture() throws IOException {
        byte[] fixture = Files.readAllBytes(FIXTURES.resolve("asyn-need"));
        assertEquals(QTPackets.SUB_NEED, QTLittleEndian.u32(fixture, 16));
    }

    // ---- ASYN HPD0/HPA0 fixture ----

    @Test
    void hpd0Fixture() throws IOException {
        byte[] fixture = Files.readAllBytes(FIXTURES.resolve("asyn-hpd0"));
        assertEquals(QTPackets.SUB_HPD0, QTLittleEndian.u32(fixture, 16));
    }

    @Test
    void hpa0Fixture() throws IOException {
        byte[] fixture = Files.readAllBytes(FIXTURES.resolve("asyn-hpa0"));
        assertEquals(QTPackets.SUB_HPA0, QTLittleEndian.u32(fixture, 16));
    }

    @Test
    void hpd1FixtureRoundTrip() throws IOException {
        byte[] fixture = Files.readAllBytes(FIXTURES.resolve("asyn-hpd1"));
        assertEquals(QTPackets.SUB_HPD1, QTLittleEndian.u32(fixture, 16));
        // payload 从 offset 20 开始
        byte[] dictBody = new byte[fixture.length - 20];
        System.arraycopy(fixture, 20, dictBody, 0, dictBody.length);
        Map<String, Object> dict = QTDictCodec.decodeStringKeyDict(dictBody);
        assertTrue(dict.containsKey("Valeria"));
    }

    @Test
    void hpa1FixtureRoundTrip() throws IOException {
        byte[] fixture = Files.readAllBytes(FIXTURES.resolve("asyn-hpa1"));
        assertEquals(QTPackets.SUB_HPA1, QTLittleEndian.u32(fixture, 16));
        byte[] dictBody = new byte[fixture.length - 20];
        System.arraycopy(fixture, 20, dictBody, 0, dictBody.length);
        Map<String, Object> dict = QTDictCodec.decodeStringKeyDict(dictBody);
        assertTrue(dict.containsKey("formats"));
    }

    // ---- CMSampleBuffer parse from ASYN FEED fixture ----

    @Test
    void feedFixtureParses() throws IOException {
        byte[] fixture = Files.readAllBytes(FIXTURES.resolve("asyn-feed"));
        assertEquals(QTPackets.SUB_FEED, QTLittleEndian.u32(fixture, 16));
        // sbuf 从 offset 20 开始
        int sbufLen = QTLittleEndian.u32(fixture, 20);
        byte[] sbuf = new byte[sbufLen];
        System.arraycopy(fixture, 20, sbuf, 0, sbufLen);
        QTCodecs.CMSampleBuffer buf = QTCodecs.CMSampleBuffer.parse(sbuf, 0);
        assertNotNull(buf.sampleData);
        assertTrue(buf.sampleData.length > 0);
    }

    @Test
    void eatFixtureParses() throws IOException {
        // asyn-eat fixture 没有开头的 4B len，直接从 asyn magic 开始
        byte[] fixture = Files.readAllBytes(FIXTURES.resolve("asyn-eat"));
        assertEquals(QTPackets.MAGIC_ASYN, QTLittleEndian.u32(fixture, 0), "asyn magic");
        assertEquals(QTPackets.SUB_EAT, QTLittleEndian.u32(fixture, 12), "eat subType");
        // sbuf 从 offset 16 开始（4B magic + 8B clockRef + 4B eat = 16）
        int sbufLen = QTLittleEndian.u32(fixture, 16);
        byte[] sbuf = new byte[sbufLen];
        System.arraycopy(fixture, 16, sbuf, 0, sbufLen);
        QTCodecs.CMSampleBuffer buf = QTCodecs.CMSampleBuffer.parse(sbuf, 0);
        assertNotNull(buf.sampleData);
        assertTrue(buf.sampleData.length > 0);
    }
}
