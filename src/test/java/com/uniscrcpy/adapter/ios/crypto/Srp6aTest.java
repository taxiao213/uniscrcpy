package com.uniscrcpy.adapter.ios.crypto;

import org.junit.jupiter.api.Test;

import java.math.BigInteger;
import java.security.SecureRandom;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * SRP-6a 服务端 golden（由独立 Python 实现按 RFC 5054 计算，脚本端到端生成，无手抄）。
 * 参数：salt=eeb22e…、user=Pair-Setup、pass=hnscrcpy-test-pin、a=0x11×32、b=0x22×32。
 * 注意：pass 值是金标准向量的输入参数（Python 侧同值生成期望 M1/M2），
 * 不随项目更名改动——2.0 更名时 sed 误改过一次，勿再手滑。
 */
class Srp6aTest {
    private static byte[] hex(String s) {
        return java.util.HexFormat.of().parseHex(s.replaceAll("\\s+", ""));
    }

    private static final byte[] SALT = hex("eeb22e6f4bee4d1b9b5f2b98a1c8b7f1");

    private static final byte[] CLIENT_A = hex(
            "0000000000000000000000000000000000000000000000000000000000000000" +
            "0000000000000000000000000000000000000000000000000000000000000000" +
            "0000000000000000000000000000000000000000000000000000000000000000" +
            "0000000000000000000000000000000000000000000000000000000000000000" +
            "0000deb523dba17c3138cb5758d6871208071c2eb44531feb37e8cf9dd9dd565" +
            "570da60b2f2af46766dda862ecd28f932a52ecfb2902fb7e6531616dfa288ef9" +
            "82ba34b51e4e9f8e5edd225c099cffdb2f0d1d15fd7403154b6f969023c1aa11" +
            "401e24da1effc4d09c62ff38eec0601f0b40aca401193ca60ad77045aed8e26b" +
            "1d5c0a9323b2f29fdf362704ee76524983622fdaabf00775a27e21e72cdf438d" +
            "f023c8b13391aef61b407602a5c284527fbb3efcbd1c0fcf4e1f7e04fef031d0" +
            "72b11969c9f40d18462787189af02256d4d025b3bdde11c331377d5d302e59f6" +
            "662a9dcff1f43e3a51dfcde907b5ca83e1ceeff1c3880796c405ec9c99f101e2");

    private static final String EXPECTED_B =
            "0000000000000000000000000000000000000000000000000000000000000000" +
            "0000000000000000000000000000000000000000000000000000000000000000" +
            "0000000000000000000000000000000000000000000000000000000000000000" +
            "0000000000000000000000000000000000000000000000000000000000000000" +
            "00002aa0d046e1658d9177cbf3971dfc3e0c017b30df434ff5afab85aa43851d" +
            "d7481a910ab19f2a7bb66d8581a1bed850f721517be342c389ec3252bd939d62" +
            "eeee780a72a173a52696eecb8d8e36ff63936646eb3b97f6100088923b0341cd" +
            "ce0adb47929aaff07d460335e56792740135dfae5ad9283a2500ccb996c7a099" +
            "6a1ccb3dccbf67e7ceb5581dcc10c97cc19ed3ca2435adc6b4683bdc15546b39" +
            "72727d08b65746ca774c10437393075d8f1a823bec5abfb88ff883ecbd9ae929" +
            "f4b0b937d51f0bab4476e114c77fbe4c12bbfbdb96decde6af310f9f4dcf0906" +
            "141acff8c4bc980f9bee4854d1854d25ac14b251745c28201105658dd2e8ee08";

    private static final String EXPECTED_M1 =
            "4e434358aa721a8084fc082ccca93aba7b578b2265022e873546f77f6f5813b8" +
            "46bd26e3b1eb4fcff0f07d2b3f268647993c2a2ae6b16928205d0f2b9673a8d3";

    private static final String EXPECTED_M2 =
            "4bd7afea6347a061fc872df342349c70c52e91b726030770415ed68981075974" +
            "9383a02207c60bf7e5aa342c8de373cbc67554c170f157fcbb7da5455ac47557";

    private static final String EXPECTED_K =
            "f814590377ebe6110b5772f5f74eec2d30d74d08d7560b8a93bbf5ff88da6d1a" +
            "d3cdae42273c5545a3aae96664dfac47f8507091d66ee0b7a372aab6c9d0fc3e";


    @Test
    void serverSide_matchesPythonGolden() {
        Srp6a srp = new Srp6a(SALT, "Pair-Setup".getBytes(), "hnscrcpy-test-pin".getBytes(),
                new BigInteger(1, hex("2222222222222222222222222222222222222222222222222222222222222222")),
                new SecureRandom());
        assertThat(srp.publicKeyB()).isEqualTo(hex(EXPECTED_B));
        byte[] m2 = srp.verifyClientProof(CLIENT_A, hex(EXPECTED_M1));
        assertThat(m2).isEqualTo(hex(EXPECTED_M2));
        assertThat(srp.sessionKey()).isEqualTo(hex(EXPECTED_K));
    }

    @Test
    void wrongProofRejected() {
        Srp6a srp = new Srp6a(SALT, "Pair-Setup".getBytes(), "hnscrcpy-test-pin".getBytes(),
                new SecureRandom());
        assertThatThrownBy(() -> srp.verifyClientProof(CLIENT_A, new byte[64]))
                .isInstanceOf(SecurityException.class);
    }
}
