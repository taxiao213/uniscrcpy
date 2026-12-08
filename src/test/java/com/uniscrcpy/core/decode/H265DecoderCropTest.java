package com.uniscrcpy.core.decode;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * H265 displaySize 裁切目标定标（alignCrop）语义锁定（2026-12-07 iPhone18,5 实锤链）：
 * displayW/H 语义 = 设备逻辑点基准（竖放），编码倍率设备间不同（12 mini @2x、
 * iPhone18,5 @3x），按实际编码帧定标；两轴倍率一致才裁，不一致宁留对齐边不切内容。
 */
class H265DecoderCropTest {

    @Test
    @DisplayName("iPhone18,5（@3x）：coded 1184x2576 / 点距 390x844 → 裁 1170x2532（修裁切放大 bug）")
    void alignCrop_threeXDevice() {
        // 真机实测（探针 2026-12-07）：padding 右13/底44、左上锚定，内容恰 390x844×3
        int[] crop = H265Decoder.alignCrop(1184, 2576, 390, 844);
        assertThat(crop).containsExactly(1170, 2532);
    }

    @Test
    @DisplayName("iPhone 12 mini（@2x）：coded 832x1808 / 点距 414x896 → 裁 828x1792（旧硬编码 ×2 结果逐字保持）")
    void alignCrop_twoXDevice_matchesLegacyX2() {
        int[] crop = H265Decoder.alignCrop(832, 1808, 414, 896);
        assertThat(crop).containsExactly(828, 1792);
    }

    @Test
    @DisplayName("横屏帧（ref 已随帧互换 844x390）：coded 2576x1184 → 裁 2532x1170")
    void alignCrop_landscapeFrame() {
        int[] crop = H265Decoder.alignCrop(2576, 1184, 844, 390);
        assertThat(crop).containsExactly(2532, 1170);
    }

    @Test
    @DisplayName("两轴倍率不一致（折叠过渡帧 756x1216 vs 390x844）→ 不裁（null）")
    void alignCrop_scaleMismatch_noCrop() {
        assertThat(H265Decoder.alignCrop(756, 1216, 390, 844)).isNull();
    }

    @Test
    @DisplayName("1x 流（coded==points）→ 裁目标=帧尺寸，convert 内 dw<w 守卫使其等效不裁")
    void alignCrop_oneXStream_noOp() {
        int[] crop = H265Decoder.alignCrop(390, 844, 390, 844);
        assertThat(crop).containsExactly(390, 844);
    }

    @Test
    @DisplayName("非法基准/零尺寸 → null（不裁）")
    void alignCrop_invalidInput_noCrop() {
        assertThat(H265Decoder.alignCrop(1184, 2576, 0, 844)).isNull();
        assertThat(H265Decoder.alignCrop(1184, 2576, -1, 844)).isNull();
        assertThat(H265Decoder.alignCrop(0, 0, 390, 844)).isNull();
    }
}
