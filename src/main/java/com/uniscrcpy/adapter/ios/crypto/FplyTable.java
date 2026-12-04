package com.uniscrcpy.adapter.ios.crypto;

/**
 * AirPlay Mirroring fp-setup（FairPlay 握手）静态应答表。
 *
 * <p>协议事实（来源：UxPlay fairplay.c 的协议行为分析，社区公开共识，
 * 非代码引用）：iOS 发送端对 /fp-setup 发送的 body 是<strong>裸二进制</strong>
 * （非 bplist）：16B 或 164B 两种。</p>
 * <ul>
 *   <li>16B：data[4] 必须 = 0x03（FairPlay 版本/类型），data[14] = 模式索引
 *       （0..3）→ 应答为 142B 静态 "FPLY" 消息表（reply_message[mode]）。</li>
 *   <li>164B：handshake 分支 → 应答 = 12B fp_header + 请求末 20B（req[144:164]）。</li>
 * </ul>
 *
 * <p>⚠️ 校准点 #1 已按公开协议常量落实：真机联调时若 iPhone 对 fp-setup 响应
 * 不接受（立即断开），以 IosSmoke 抓包（c2s/s2c 落盘）比对为准。</p>
 *
 * @Author: taxiao
 * Github: https://github.com/taxiao213
 */
public final class FplyTable {

    /** 应答消息表：4 条 × 142B（FPLY 头[14B] + 模式索引 + 128B 载荷 hex）。 */
    private static final byte[][] REPLY_MESSAGE = {
            fply("0f9f3f9e0a2521dbdf312ab2bfb29e8d232b6376a8c818701d22ae93d82737feaf9db4fdf41c2dba9d1f49caaabf6591ac1f7bc6f7e0663d21afe01565953eab81f418ceed095adb7c3d0e254909a79831d49c3982973434facb42c63a1cd911a6fe941a8a6d4a743b46c3a7649e44c78955e49d8155009549c4e2f7a3f6d5ba", 0),
            fply("cf32a25714b2524f8aa0ad7af164e37bcf4424e200047efc0ad67afcd95ded1c2730bb591b962ed63a9c4ded88ba8fc78de64d91ccfd5c7b56da88e31f5cceafc7431995a01665a54e1939d25b94db64b9e45d8d063e1e6af07e9656162b0efa404275ea5a44d9591c7256b9fbe6513898b80227721988571650942ad946688a", 1),
            fply("c169a352eeed35b18cdd9c58d64f16c1519a89eb5317bd0d4336cd68f638ff9d016a5b52b7fa9216b2b65482c78444118121a2c7fed83db7119e9182aad7d18c7063e2a457555910af9e0efc76347d164043807f581ee4fbe42ca9dedc1b5eb2a3aa3d2ecd59e7eee70b3629f22afd161d877353ddb99adc8e07006e56f850ce", 2),
            fply("9001e1727e0f57f9f5880db104a6257a23f5cfff1abbe1e93045251afb97eb9fc0011ebe0f3a81df5b691d76acb2f7a5c708e3d328f56bb39dbde5f29c8a17f481487e3ae863c678325422e6f78e166d18aa7fd636258bce28726f661f738893ce44311e4be6c0535193e5ef72e8686233729c227d820c999445d89246c8c359", 3),
    };

    /** handshake 应答头：12B（FPLY 03 01 04 00 00 00 00 14）。 */
    private static final byte[] FP_HEADER = {
            0x46, 0x50, 0x4C, 0x59, 0x03, 0x01, 0x04, 0x00, 0x00, 0x00, 0x00, 0x14
    };

    private static final int REQ_LEN_SETUP = 16;
    private static final int REQ_LEN_HANDSHAKE = 164;
    private static final int RESP_LEN_HANDSHAKE = 32;

    private FplyTable() {
    }

    /** 处理 fp-setup 请求（裸二进制）。body 长度不合法返回 null。 */
    public static byte[] respond(byte[] body) {
        if (body != null && body.length == REQ_LEN_SETUP) {
            if (body[4] != 0x03) {
                throw new IllegalArgumentException(
                        "unsupported fp-setup type 0x" + Integer.toHexString(body[4] & 0xFF) + " (only 0x03)");
            }
            int mode = body[14] & 0xFF;
            if (mode > 3) {
                throw new IllegalArgumentException("fp-setup mode out of range: " + mode);
            }
            return REPLY_MESSAGE[mode].clone();
        }
        if (body != null && body.length == REQ_LEN_HANDSHAKE) {
            byte[] out = new byte[RESP_LEN_HANDSHAKE];
            System.arraycopy(FP_HEADER, 0, out, 0, FP_HEADER.length);
            System.arraycopy(body, 144, out, 12, RESP_LEN_HANDSHAKE - 12);
            return out;
        }
        return null;
    }

    /** 构造一条 FPLY 消息：头(14B) + 128B 十六进制载荷。 */
    private static byte[] fply(String hexPayload, int mode) {
        byte[] out = new byte[142];
        out[0] = 0x46; // F
        out[1] = 0x50; // P
        out[2] = 0x4C; // L
        out[3] = 0x59; // Y
        out[4] = 0x03;
        out[5] = 0x01;
        out[6] = 0x02;
        out[7] = 0x00;
        out[8] = 0x00;
        out[9] = 0x00;
        out[10] = 0x00;
        out[11] = (byte) 0x82; // 130 = 2B 长度字段 + 128B 载荷
        out[12] = 0x02;
        out[13] = (byte) mode;
        byte[] payload = hex(hexPayload.replaceAll("\\s+", ""));
        if (payload.length != 128) {
            throw new IllegalStateException("fply payload must be 128 bytes, got " + payload.length);
        }
        System.arraycopy(payload, 0, out, 14, 128);
        return out;
    }

    private static byte[] hex(String s) {
        byte[] out = new byte[s.length() / 2];
        for (int i = 0; i < out.length; i++) {
            out[i] = (byte) Integer.parseInt(s.substring(i * 2, i * 2 + 2), 16);
        }
        return out;
    }
}
