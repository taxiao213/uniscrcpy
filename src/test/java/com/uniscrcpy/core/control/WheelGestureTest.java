package com.uniscrcpy.core.control;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 滚轮拖动手势规划（鸿蒙 / iOS 共用）。
 *
 * @Author: taxiao
 * Github: https://github.com/taxiao213
 */
class WheelGestureTest {

    private static final int STEP = 198;

    @Test
    @DisplayName("方向：向下滚手指上滑，向上滚手指下滑；以光标为中点")
    void direction_andCentering() {
        int[] down = WheelGesture.plan(600, 1400, 3, STEP, 3, 1272, 2860, 40);
        assertThat(down).containsExactly(600, 1697, 1103, 3);

        int[] up = WheelGesture.plan(600, 1400, -1, STEP, 3, 1272, 2860, 40);
        assertThat(up).containsExactly(600, 1301, 1499, -1);
    }

    @Test
    @DisplayName("位移与格数严格成正比：N 格 = N × 每格像素")
    void distanceProportionalToTicks() {
        for (int n = 1; n <= 3; n++) {
            int[] g = WheelGesture.plan(600, 1400, n, STEP, 3, 1272, 2860, 40);
            assertThat(Math.abs(g[1] - g[2])).isEqualTo(n * STEP);
        }
    }

    @Test
    @DisplayName("单段格数上限：超出部分不计入本段（由调用方下一轮承接）")
    void maxTicksCapped() {
        int[] g = WheelGesture.plan(600, 1400, 7, STEP, 3, 1272, 2860, 40);
        assertThat(g[3]).isEqualTo(3);
        assertThat(Math.abs(g[1] - g[2])).isEqualTo(3 * STEP);

        int[] gNeg = WheelGesture.plan(600, 1400, -7, STEP, 3, 1272, 2860, 40);
        assertThat(gNeg[3]).isEqualTo(-3);
    }

    @Test
    @DisplayName("边界：路径整体平移进屏幕，长度与方向不变；列坐标钳制在安全区内")
    void clampedInsideScreen() {
        // 靠近顶缘、手指上滑：终点会被推到负值 → 整体下移到距边 40px
        int[] top = WheelGesture.plan(5, 60, 1, STEP, 3, 1272, 2860, 40);
        assertThat(top).containsExactly(40, 238, 40, 1);

        // 靠近底缘、手指下滑（终点 2939 越界）：整体上移 120px，终点落在距底 40px
        int[] bottom = WheelGesture.plan(1272, 2840, -1, STEP, 3, 1272, 2860, 40);
        assertThat(bottom).containsExactly(1231, 2621, 2819, -1);
        assertThat(bottom[2] - bottom[1]).isEqualTo(STEP);
    }

    @Test
    @DisplayName("屏幕尺寸未知：不做边界钳制")
    void unknownScreenNoClamp() {
        int[] g = WheelGesture.plan(600, 60, 1, STEP, 3, 0, 0, 40);
        assertThat(g).containsExactly(600, 159, -39, 1);
    }

    @Test
    @DisplayName("每格像素按屏幕短边密度换算：iOS 逻辑点 64，1272px 屏 ≈198，未知 200")
    void stepPerTickByDensity() {
        assertThat(WheelGesture.stepPx(414, 896)).isEqualTo(64);
        assertThat(WheelGesture.stepPx(1272, 2860)).isEqualTo(198);
        assertThat(WheelGesture.stepPx(1080, 2400)).isEqualTo(168);
        assertThat(WheelGesture.stepPx(0, 0)).isEqualTo(200);
    }
}
