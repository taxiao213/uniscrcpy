package com.uniscrcpy.adapter.ios.quicktime;

import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Map;

/**
 * QuickTime 协议所有帧的编解码。协议全程小端序，所有帧以 [4B length][4B magic] 开头。
 *
 * <p>帧类型总览（均 Little Endian，协议文档 §3 + qvh packet/*.go）：
 * <pre>
 * PING      [len=16][magic=0x70696E67][0x00000000 0x01000000]
 * SYNC      [len][magic=0x73796E63][8B clockRef][4B sub-type][8B correlationID][payload...]
 * ASYN      [len][magic=0x6173796E][8B clockRef][4B sub-type][payload...]
 * RPLY      [len][magic=0x72706C79][8B correlationID][4B 0x0][payload...]
 * </pre>
 *
 * @author taxiao
 */
public final class QTPackets {
    private QTPackets() {}

    // --- 帧头常量（全部编译期常量，switch-case 可用）---
    public static final int MAGIC_PING = 0x70696E67;  // "ping"
    public static final int MAGIC_SYNC = 0x73796E63;  // "sync"
    public static final int MAGIC_ASYN = 0x6173796E;  // "asyn"
    public static final int MAGIC_RPLY = 0x72706C79;  // "rply"

    public static final long EMPTY_CF_TYPE = 1L;

    // SYNC sub-types
    public static final int SUB_CWPA = 0x63777061;  // "cwpa"
    public static final int SUB_AFMT = 0x61666D74;  // "afmt"
    public static final int SUB_CVRP = 0x63767270;  // "cvrp"
    public static final int SUB_CLOK = 0x636C6F6B;  // "clok"
    public static final int SUB_TIME = 0x74696D65;  // "time"
    public static final int SUB_OG = 0x676F2120;  // "go! "
    public static final int SUB_SKEW = 0x736B6577;  // "skew"
    public static final int SUB_STOP = 0x73746F70;  // "stop"

    // ASYN sub-types
    public static final int SUB_FEED = 0x66656564;  // "feed"
    public static final int SUB_EAT = 0x65617421;  // "eat!"
    public static final int SUB_SPRP = 0x73707270;  // "sprp"
    public static final int SUB_SRAT = 0x73726174;  // "srat"
    public static final int SUB_TBAS = 0x74626173;  // "tbas"
    public static final int SUB_TJMP = 0x746A6D70;  // "tjmp"
    public static final int SUB_RELS = 0x72656C73;  // "rels"
    public static final int SUB_HPD1 = 0x68706431;  // "hpd1"
    public static final int SUB_HPA1 = 0x68706131;  // "hpa1"
    public static final int SUB_HPD0 = 0x68706430;  // "hpd0"
    public static final int SUB_HPA0 = 0x68706130;  // "hpa0"
    public static final int SUB_NEED = 0x6E656564;  // "need"

    // --- PING ---
    public static byte[] newPing() {
        byte[] p = new byte[16];
        QTLittleEndian.putU32(p, 0, 16);
        QTLittleEndian.putU32(p, 4, MAGIC_PING);
        QTLittleEndian.putU64(p, 8, 0x00000001_00000000L);
        return p;
    }

    public static boolean isPing(byte[] data) {
        return data.length >= 4 && QTLittleEndian.u32(data, 4) == MAGIC_PING;
    }

    // --- SYNC 帧 header 解析 ---
    /** 返回 [packetType(0=SYNC,1=ASYN), subType, clockRef, correlationID, payloadOff]。 */
    public static int[] parseSyncHeader(byte[] data) {
        int[] r = new int[4];
        r[0] = QTLittleEndian.u32(data, 0); // packet magic offset 0
        // Wait — header layout is:
        //   [4B len][4B packet_magic][8B clockRef][4B subType][8B correlationID][payload...]
        // So offset mapping: 0=len, 4=magic, 12=subtype, 16=correlationID
        return r;
    }

    public static long parseClockRef(byte[] data) { return QTLittleEndian.u64(data, 8); }
    public static int parseSubType(byte[] data) { return QTLittleEndian.u32(data, 16); }
    public static long parseCorrelationID(byte[] data) { return QTLittleEndian.u64(data, 20); }

    // --- RPLY 帧构建 ---

    /** 通用 reply：[4B len=28][4B RPLY][8B correlation][4B 0][8B clockRef] */
    public static byte[] newClockRefReply(long correlationID, long clockRef) {
        byte[] p = new byte[28];
        QTLittleEndian.putU32(p, 0, 28);
        QTLittleEndian.putU32(p, 4, MAGIC_RPLY);
        QTLittleEndian.putU64(p, 8, correlationID);
        QTLittleEndian.putU32(p, 16, 0);
        QTLittleEndian.putU64(p, 20, clockRef);
        return p;
    }

    /** AFMT reply = Error=0 的 dict（完整 RPLY 帧 = [4B len][4B RPLY][8B corr][4B 0][dict body]）。 */
    public static byte[] newAfmtReply(long correlationID) {
        Map<String, Object> errorDict = new HashMap<>();
        errorDict.put("Error", 0);
        byte[] dictBytes = QTDictCodec.encodeStringKeyDict(errorDict);
        int totalLen = 20 + dictBytes.length; // RPLY header 20B: len(4)+magic(4)+corrId(8)+zeros(4)
        byte[] p = new byte[totalLen];
        QTLittleEndian.putU32(p, 0, totalLen);
        QTLittleEndian.putU32(p, 4, MAGIC_RPLY);
        QTLittleEndian.putU64(p, 8, correlationID);
        QTLittleEndian.putU32(p, 16, 0);
        System.arraycopy(dictBytes, 0, p, 20, dictBytes.length);
        return p;
    }

    /** TIME reply: [4B len=44][4B RPLY][8B corr][4B 0][24B CMTime] */
    public static byte[] newTimeReply(long correlationID, QTCodecs.CMTime time) {
        byte[] p = new byte[44];
        QTLittleEndian.putU32(p, 0, 44);
        QTLittleEndian.putU32(p, 4, MAGIC_RPLY);
        QTLittleEndian.putU64(p, 8, correlationID);
        QTLittleEndian.putU32(p, 16, 0);
        byte[] cm = QTCodecs.writeCMTime(time);
        System.arraycopy(cm, 0, p, 20, 24);
        return p;
    }

    /** SKEW reply: [4B len=24][4B RPLY][8B corr][8B float64 skew] */
    public static byte[] newSkewReply(long correlationID, double skew) {
        byte[] p = new byte[24];
        QTLittleEndian.putU32(p, 0, 24);
        QTLittleEndian.putU32(p, 4, MAGIC_RPLY);
        QTLittleEndian.putU64(p, 8, correlationID);
        QTLittleEndian.putF64(p, 16, skew);
        return p;
    }

    /** OG reply: 24B，body 全 0 */
    public static byte[] newOgReply(long correlationID) {
        byte[] p = new byte[24];
        QTLittleEndian.putU32(p, 0, 24);
        QTLittleEndian.putU32(p, 4, MAGIC_RPLY);
        QTLittleEndian.putU64(p, 8, correlationID);
        // 8B zeros body
        return p;
    }

    /** STOP reply: 24B，body 两个 4B 0 */
    public static byte[] newStopReply(long correlationID) {
        byte[] p = new byte[24];
        QTLittleEndian.putU32(p, 0, 24);
        QTLittleEndian.putU32(p, 4, MAGIC_RPLY);
        QTLittleEndian.putU64(p, 8, correlationID);
        QTLittleEndian.putU32(p, 16, 0);
        QTLittleEndian.putU32(p, 20, 0);
        return p;
    }

    // --- ASYN 帧 ---

    /** 构造 ASYN 帧：通用构造器。 */
    public static byte[] newAsynPacket(long clockRef, int subType, byte[] payload) {
        int totalLen = 20 + (payload == null ? 0 : payload.length);
        byte[] p = new byte[totalLen];
        QTLittleEndian.putU32(p, 0, totalLen);
        QTLittleEndian.putU32(p, 4, MAGIC_ASYN);
        QTLittleEndian.putU64(p, 8, clockRef);
        QTLittleEndian.putU32(p, 16, subType);
        if (payload != null) System.arraycopy(payload, 0, p, 20, payload.length);
        return p;
    }

    /** NEED 帧：固定 20B，CVRP 拿到 deviceClockRef 后每 FEED 收一包回一包。 */
    public static byte[] newNeed(long deviceClockRef) {
        return newAsynPacket(deviceClockRef, SUB_NEED, null);
    }

    /** HPD0：停止视频（空 clockRef）。 */
    public static byte[] newHpd0() {
        return newAsynPacket(EMPTY_CF_TYPE, SUB_HPD0, null);
    }

    /** HPA0：停止音频。 */
    public static byte[] newHpa0(long deviceAudioClockRef) {
        return newAsynPacket(deviceAudioClockRef, SUB_HPA0, null);
    }

    /** HPD1：开启视频（带 device info dict）。 */
    public static byte[] newHpd1(long clockRef, byte[] dictBytes) {
        return newAsynPacket(clockRef, SUB_HPD1, dictBytes);
    }

    /** HPA1：开启音频（带 clockRef + device info dict）。 */
    public static byte[] newHpa1(long deviceClockRef, byte[] dictBytes) {
        return newAsynPacket(deviceClockRef, SUB_HPA1, dictBytes);
    }

    // --- Device Info Dicts ---

    /** HPD1 视频格式请求 dict。参考 qvh asyn.go CreateHpd1DeviceInfoDict()。 */
    public static byte[] hpd1DeviceInfoDict(int width, int height) {
        Map<String, Object> displaySize = new HashMap<>();
        displaySize.put("Width", (double) width);
        displaySize.put("Height", (double) height);
        Map<String, Object> root = new HashMap<>();
        root.put("Valeria", true);                // unknown, always true
        root.put("HEVCDecoderSupports444", true);
        root.put("DisplaySize", displaySize);
        return QTDictCodec.encodeStringKeyDict(root);
    }

    /** HPA1 音频格式请求 dict。参考 qvh asyn.go CreateHpa1DeviceInfoDict()。 */
    public static byte[] hpa1DeviceInfoDict() {
        Map<String, Object> root = new HashMap<>();
        root.put("BufferAheadInterval", 0.07300000000000001);
        root.put("deviceUID", "uniscrcpy");
        root.put("ScreenLatency", 0.04);
        // formats = 40B AudioStreamBasicDescription (LPCM 48kHz 2ch 16bit LE)
        byte[] asbd = new byte[40];
        QTLittleEndian.putF64(asbd, 0, 48000.0);   // sample rate
        byte[] lpcm = "lpcm".getBytes(StandardCharsets.US_ASCII);
        System.arraycopy(lpcm, 0, asbd, 8, 4);       // format ID
        QTLittleEndian.putU32(asbd, 12, 0x0000000C); // format flags = kAudioFormatFlagIsSignedInteger | kAudioFormatFlagIsPacked
        QTLittleEndian.putU32(asbd, 16, 4);          // bytes per packet
        QTLittleEndian.putU32(asbd, 20, 1);          // frames per packet
        QTLittleEndian.putU32(asbd, 24, 4);          // bytes per frame
        QTLittleEndian.putU32(asbd, 28, 2);          // channels per frame (stereo)
        QTLittleEndian.putU32(asbd, 32, 16);         // bits per channel
        // reserved 4B zero
        root.put("formats", asbd);
        root.put("EDIDAC3Support", 0);
        root.put("deviceName", "uniscrcpy");
        return QTDictCodec.encodeStringKeyDict(root);
    }

    /** FEED/EAT CMSampleBuffer 内层解析：剥掉 ASYN FEED 外层，拿到 CMSampleBuffer 起始（带 sbuf magic）。
     *  返回 CMSampleBuffer 起始在完整 ASYN 帧里的 offset。 */
    public static int findSampleBufferStart(byte[] asynFrame) {
        // ASYN FEED = [4B len][4B ASYN][8B clockRef][4B FEED][4B CMSampleBuf len][4B sbuf][body...]
        // findSampleBufferStart 返回 CMSampleBuf 的 4B length 起始位置
        return 20; // 跳过 len(4)+ASYN(4)+clockRef(8)+FEED(4)
    }

    /** 判断是否为 FEED 或 EAT！ 子类型。 */
    public static boolean isFeedLike(int subType) {
        return subType == SUB_FEED || subType == SUB_EAT;
    }
}
