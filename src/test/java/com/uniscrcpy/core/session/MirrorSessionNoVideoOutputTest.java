package com.uniscrcpy.core.session;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 零画面输出判定回归（畅享 70X 类设备缺陷的诚实标注）：
 * 已喂包 + 解码零失败 + 从未解码出帧 + 超宽限 → 设备侧无画面。
 * 每代流重测（startWatchdog 重置），不按 serial 持久。
 *
 * @Author: taxiao
 * WeChat：他晓
 * Github: https://github.com/taxiao213
 */
class MirrorSessionNoVideoOutputTest {

    private static final long GRACE = MirrorSession.NO_VIDEO_OUTPUT_GRACE_MS;

    @Test
    @DisplayName("70X 签名：SPS 已喂、0 解码、超宽限 → 判定无画面输出")
    void zeroFrameSignature_marks() {
        assertThat(MirrorSession.shouldMarkNoVideoOutput(
                GRACE + 5_000, 0, 1, 0)).isTrue();
        // 恰好到达宽限边界也算
        assertThat(MirrorSession.shouldMarkNoVideoOutput(
                GRACE, 0, 1, 0)).isTrue();
    }

    @Test
    @DisplayName("宽限期内不判定（daemon 冷启动 + 编码器初始化可能 >10s）")
    void withinGrace_doesNotMark() {
        assertThat(MirrorSession.shouldMarkNoVideoOutput(
                GRACE - 1, 0, 1, 0)).isFalse();
    }

    @Test
    @DisplayName("已解码出帧（含 Android 静态画面）→ 不判定")
    void hasDecodedFrames_doesNotMark() {
        assertThat(MirrorSession.shouldMarkNoVideoOutput(
                GRACE * 10, 42, 100, 0)).isFalse();
        assertThat(MirrorSession.shouldMarkNoVideoOutput(
                GRACE * 10, 1, 3, 0)).isFalse();
    }

    @Test
    @DisplayName("未喂包或解码失败属于其他分支，不判定")
    void otherBranches_doNotMark() {
        assertThat(MirrorSession.shouldMarkNoVideoOutput(
                GRACE * 10, 0, 0, 0)).isFalse();
        assertThat(MirrorSession.shouldMarkNoVideoOutput(
                GRACE * 10, 0, 5, 3)).isFalse();
    }
}
