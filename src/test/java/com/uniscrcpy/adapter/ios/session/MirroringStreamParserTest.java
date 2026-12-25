package com.uniscrcpy.adapter.ios.session;

import org.junit.jupiter.api.Test;

import java.util.HexFormat;

import static org.assertj.core.api.Assertions.assertThat;

class MirroringStreamParserTest {

    @Test
    void parsesRealIphoneAvccSpsPpsToAnnexB() {
        // 真机 iPhone AirPlay mirror type 0x01 包载荷（avcC + 4B 尾部填充）
        byte[] avcc = HexFormat.of().parseHex(
                "0164001fffe100112764001fac131450260227e59b8080808101000428ee3cb002000000");
        MirroringStreamParser parser = new MirroringStreamParser(true);

        byte[] annexB = parser.videoPayloadToAnnexB(MirroringStreamParser.PKT_SPS_PPS_PLAIN, avcc);

        assertThat(annexB).isEqualTo(HexFormat.of().parseHex(
                "000000012764001fac131450260227e59b808080810000000128ee3cb0"));
    }

    @Test
    void returnsNullForNonAvccPayload() {
        byte[] legacy = {0, 0, 0, 3, 0x67, 0x11, 0x22};
        assertThat(MirroringStreamParser.parseAvccRecord(legacy)).isNull();
    }

    @Test
    void decryptsEncryptedVideoWithUnsignedHighBitStreamId() {
        byte[] keyBase = HexFormat.of().parseHex("059adeda39a3f4f2ab0072be70538275");
        long highBitScid = Long.parseUnsignedLong("9519333641344533832");
        assertThat(highBitScid).isNegative();

        MirroringCrypto enc = MirroringCrypto.fromAudioKey(keyBase, highBitScid);
        byte[] plainAvcc = HexFormat.of().parseHex("0000000465888421");
        byte[] cipher = enc.decryptPacket(plainAvcc);

        MirroringStreamParser parser = new MirroringStreamParser(true);
        parser.setCrypto(MirroringCrypto.fromAudioKey(keyBase, highBitScid));
        byte[] annexB = parser.videoPayloadToAnnexB(MirroringStreamParser.PKT_VIDEO_ENCRYPTED, cipher);

        assertThat(annexB).isEqualTo(HexFormat.of().parseHex("0000000165888421"));
    }

    @Test
    void startsNewPictureDetectsFirstMbBoundary() {
        // 新图像首切片：IDR NAL 0x25 + slice_header first_mb_in_slice ue=0（单比特 1 → 0x88）
        byte[] first = HexFormat.of().parseHex("0000000125880000");
        assertThat(MirroringStreamParser.startsNewPicture(first)).isTrue();
        // 续片：same IDR NAL，first_mb_in_slice ue=1（比特 010 → 0x40）→ 非新图像
        byte[] cont = HexFormat.of().parseHex("0000000125400000");
        assertThat(MirroringStreamParser.startsNewPicture(cont)).isFalse();
        // SEI(0x06) 前缀 + 首切片 → 跳过 SEI 后判定为新图像
        byte[] sei = HexFormat.of().parseHex("000000010600000000000125880000");
        assertThat(MirroringStreamParser.startsNewPicture(sei)).isTrue();
        // 纯 SPS/PPS（无 slice）→ 保守返回 true 独立成帧
        byte[] sps = HexFormat.of().parseHex("000000016764001f");
        assertThat(MirroringStreamParser.startsNewPicture(sps)).isTrue();
    }

    @Test
    void readUeMatchesExpGolombTable() {
        // ue(v): 1→0, 010→1, 011→2, 00100→3, 00101→4, 00110→5, 00111→6, 0001000→7
        assertThat(MirroringStreamParser.readUe(new byte[]{(byte) 0x80}, 0)).isEqualTo(0);
        assertThat(MirroringStreamParser.readUe(new byte[]{0x40}, 0)).isEqualTo(1);
        assertThat(MirroringStreamParser.readUe(new byte[]{0x60}, 0)).isEqualTo(2);
        assertThat(MirroringStreamParser.readUe(new byte[]{0x24}, 0)).isEqualTo(3);
        assertThat(MirroringStreamParser.readUe(new byte[]{0x28}, 0)).isEqualTo(4);
        assertThat(MirroringStreamParser.readUe(new byte[]{0x30}, 0)).isEqualTo(5);
        assertThat(MirroringStreamParser.readUe(new byte[]{0x38}, 0)).isEqualTo(6);
    }
}
