package com.uniscrcpy.ui;

import com.uniscrcpy.util.AppConfig;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

/**
 * 伴生独立悬浮控制栏窗口定位与屏幕边缘翻转/钳制测试。
 */
class MirrorWindowCompanionTest {

    private static final double GAP = 8;
    private static final double PAD = 18;
    private static final double VIS_X = 0;
    private static final double VIS_Y = 0;
    private static final double VIS_W = 1440;
    private static final double VIS_H = 900;

    @Test
    @DisplayName("right/left/top/bottom anchor outside mirror frame with exact visual gap")
    void anchorsOutsideAllFourSides() {
        double sx = 400, sy = 200, sw = 380, sh = 500;
        double vtw = 86, vth = 420;
        double htw = 480, hth = 84;

        double[] right = MirrorWindow.companionOrigin(AppConfig.POS_RIGHT,
                sx, sy, sw, sh, vtw, vth, GAP, PAD, VIS_X, VIS_Y, VIS_W, VIS_H);
        assertThat(right[0] + PAD).isCloseTo(sx + sw + GAP, within(0.001));
        assertThat(right[1]).isCloseTo(sy + (sh - vth) / 2.0, within(0.001));

        double[] left = MirrorWindow.companionOrigin(AppConfig.POS_LEFT,
                sx, sy, sw, sh, vtw, vth, GAP, PAD, VIS_X, VIS_Y, VIS_W, VIS_H);
        assertThat(left[0] + vtw - PAD).isCloseTo(sx - GAP, within(0.001));
        assertThat(left[1]).isCloseTo(sy + (sh - vth) / 2.0, within(0.001));

        double[] top = MirrorWindow.companionOrigin(AppConfig.POS_TOP,
                sx, sy, sw, sh, htw, hth, GAP, PAD, VIS_X, VIS_Y, VIS_W, VIS_H);
        assertThat(top[0]).isCloseTo(sx + (sw - htw) / 2.0, within(0.001));
        assertThat(top[1] + hth - PAD).isCloseTo(sy - GAP, within(0.001));

        double[] bottom = MirrorWindow.companionOrigin(AppConfig.POS_BOTTOM,
                sx, sy, sw, sh, htw, hth, GAP, PAD, VIS_X, VIS_Y, VIS_W, VIS_H);
        assertThat(bottom[0]).isCloseTo(sx + (sw - htw) / 2.0, within(0.001));
        assertThat(bottom[1] + PAD).isCloseTo(sy + sh + GAP, within(0.001));
    }

    @Test
    @DisplayName("flips to opposite side when preferred edge would overflow visual bounds")
    void flipsAtScreenEdges() {
        double vtw = 86, vth = 420;
        double htw = 480, hth = 84;

        // 贴右缘 -> 自动翻到左侧
        double[] nearRight = MirrorWindow.companionOrigin(AppConfig.POS_RIGHT,
                1040, 200, 390, 500, vtw, vth, GAP, PAD, VIS_X, VIS_Y, VIS_W, VIS_H);
        assertThat(nearRight[0] + vtw - PAD).isCloseTo(1040 - GAP, within(0.001));

        // 贴左缘 -> 自动翻到右侧
        double[] nearLeft = MirrorWindow.companionOrigin(AppConfig.POS_LEFT,
                10, 200, 390, 500, vtw, vth, GAP, PAD, VIS_X, VIS_Y, VIS_W, VIS_H);
        assertThat(nearLeft[0] + PAD).isCloseTo(10 + 390 + GAP, within(0.001));

        // 贴下缘 -> 自动翻到上侧
        double[] nearBottom = MirrorWindow.companionOrigin(AppConfig.POS_BOTTOM,
                400, 380, 390, 510, htw, hth, GAP, PAD, VIS_X, VIS_Y, VIS_W, VIS_H);
        assertThat(nearBottom[1] + hth - PAD).isCloseTo(380 - GAP, within(0.001));

        // 贴上缘 -> 自动翻到下侧
        double[] nearTop = MirrorWindow.companionOrigin(AppConfig.POS_TOP,
                400, 10, 390, 510, htw, hth, GAP, PAD, VIS_X, VIS_Y, VIS_W, VIS_H);
        assertThat(nearTop[1] + PAD).isCloseTo(10 + 510 + GAP, within(0.001));
    }

    @Test
    @DisplayName("clamps into visual bounds when neither side has room")
    void clampsWhenBothSidesTight() {
        double[] res = MirrorWindow.companionOrigin(AppConfig.POS_RIGHT,
                20, 100, 1400, 700, 86, 420, GAP, PAD, VIS_X, VIS_Y, VIS_W, VIS_H);
        assertThat(res[0]).isGreaterThanOrEqualTo(VIS_X);
        assertThat(res[0] + 86).isLessThanOrEqualTo(VIS_X + VIS_W);
    }
}
