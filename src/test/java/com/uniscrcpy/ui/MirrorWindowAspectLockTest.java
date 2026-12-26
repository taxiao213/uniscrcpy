package com.uniscrcpy.ui;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

/**
 * 窗口拖拽拉伸时严格保持视频比例，避免黑边出现。
 */
class MirrorWindowAspectLockTest {

    private static final double CHROME_W = 0;
    private static final double CHROME_H = 60;
    private static final double MIN_W = 220;
    private static final double MIN_H = 360;
    private static final double MAX_W = 1440;
    private static final double MAX_H = 900;

    @Test
    @DisplayName("dragging width computes height matching exact portrait aspect ratio")
    void dragWidth_locksRatio() {
        double r = 0.45; // 20:9 Android
        double[] s = MirrorWindow.aspectLockedStageSize(360, 700, r,
                CHROME_W, CHROME_H, MIN_W, MIN_H, MAX_W, MAX_H, true);
        double cw = s[0] - CHROME_W;
        double ch = s[1] - CHROME_H;
        assertThat(cw / ch).isCloseTo(r, within(0.002));
        assertThat(s[0]).isCloseTo(360.0, within(1.0));
    }

    @Test
    @DisplayName("dragging height computes width matching exact portrait aspect ratio")
    void dragHeight_locksRatio() {
        double r = 0.45;
        double[] s = MirrorWindow.aspectLockedStageSize(500, 744, r,
                CHROME_W, CHROME_H, MIN_W, MIN_H, MAX_W, MAX_H, false);
        double cw = s[0] - CHROME_W;
        double ch = s[1] - CHROME_H;
        assertThat(cw / ch).isCloseTo(r, within(0.002));
        assertThat(s[1]).isCloseTo(744.0, within(1.0));
    }

    @Test
    @DisplayName("dragging smaller than minHeight clamps both axes proportionally without black bars")
    void dragBelowMin_preservesRatio() {
        double r = 0.45;
        double[] s = MirrorWindow.aspectLockedStageSize(240, 260, r,
                CHROME_W, CHROME_H, MIN_W, MIN_H, MAX_W, MAX_H, false);
        double cw = s[0] - CHROME_W;
        double ch = s[1] - CHROME_H;
        assertThat(s[0]).isGreaterThanOrEqualTo(MIN_W);
        assertThat(s[1]).isGreaterThanOrEqualTo(MIN_H);
        assertThat(cw / ch).isCloseTo(r, within(0.002));
    }

    @Test
    @DisplayName("dragging beyond screen height clamps both axes proportionally without black bars")
    void dragAboveMax_preservesRatio() {
        double r = 0.5625; // 9:16 iOS
        double[] s = MirrorWindow.aspectLockedStageSize(650, 1200, r,
                CHROME_W, CHROME_H, MIN_W, MIN_H, MAX_W, MAX_H, true);
        double cw = s[0] - CHROME_W;
        double ch = s[1] - CHROME_H;
        assertThat(s[0]).isLessThanOrEqualTo(MAX_W);
        assertThat(s[1]).isLessThanOrEqualTo(MAX_H);
        assertThat(cw / ch).isCloseTo(r, within(0.002));
    }
}
