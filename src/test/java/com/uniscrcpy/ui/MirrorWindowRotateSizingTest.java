package com.uniscrcpy.ui;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

/**
 * 旋转窗口尺寸回归（真机 bug：连点旋转窗口越拉越宽）。
 * 根因：按「视图 bounds 增量 delta」调整 + stage 最小高度钳制 → 宽度全量生效、
 * 高度被钳住，宽度单调漂移。修复后为锚点绝对交换，无反馈回路。
 */
class MirrorWindowRotateSizingTest {

    private static final double MIN_W = 360;
    private static final double MIN_H = 560;
    private static final double SCREEN_W = 1512;
    private static final double SCREEN_H = 900;

    @Test
    void portraitAnchorSwapsToLandscape() {
        // 交换 (520,920) → (920,520)，高度被 stage 最小尺寸钳到 560
        double[] t = MirrorWindow.targetSize(true, 520, 920, MIN_W, MIN_H, SCREEN_W, SCREEN_H);
        assertThat(t[0]).isEqualTo(920);
        assertThat(t[1]).isEqualTo(560);
    }

    @Test
    void landscapeSwapClampsShortSideToMinHeight() {
        // 横屏交换后高度 520 < 最小高度 560 → 钳到 560；宽度保持 920
        double[] t = MirrorWindow.targetSize(true, 520, 920, MIN_W, MIN_H, SCREEN_W, SCREEN_H);
        assertThat(t[0]).isEqualTo(920);
        assertThat(t[1]).isEqualTo(560);
    }

    @Test
    void rotatingBackReturnsToAnchorExactly() {
        // 关键性质：来回旋转回到锚点原值（无漂移）；锚点不超出屏幕时钳制不介入
        double[] a = MirrorWindow.targetSize(true, 520, 860, MIN_W, MIN_H, SCREEN_W, SCREEN_H);
        double[] b = MirrorWindow.targetSize(false, 520, 860, MIN_W, MIN_H, SCREEN_W, SCREEN_H);
        assertThat(a[0]).isEqualTo(860);
        assertThat(a[1]).isEqualTo(560); // 短边 520 < 最小高度 → 钳制
        assertThat(b[0]).isEqualTo(520);
        assertThat(b[1]).isEqualTo(860);
    }

    @Test
    void neverExceedsScreenVisualBounds() {
        double[] t = MirrorWindow.targetSize(true, 520, 1400, MIN_W, MIN_H, SCREEN_W, SCREEN_H);
        assertThat(t[0]).isLessThanOrEqualTo(SCREEN_W);
        assertThat(t[1]).isLessThanOrEqualTo(SCREEN_H);
    }

    @Test
    void repeatedAlternationIsIdempotent() {
        // 连点 N 次只在两个确定尺寸间切换（旧实现会持续变宽）
        for (int i = 0; i < 10; i++) {
            boolean landscape = i % 2 == 0;
            double[] t = MirrorWindow.targetSize(landscape, 520, 860, MIN_W, MIN_H, SCREEN_W, SCREEN_H);
            assertThat(t[0]).isEqualTo(landscape ? 860 : 520);
            assertThat(t[1]).isEqualTo(landscape ? 560 : 860);
        }
    }
}
