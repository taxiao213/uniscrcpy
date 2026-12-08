package com.uniscrcpy.ui;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 窗口原点钳制回归（Windows 真机反馈 2026-12-07）。
 * Windows 显示缩放 125%/150% 下 JavaFX 用逻辑坐标，逻辑屏高变小
 * （1080p@150% 仅 720 逻辑像素），主窗口 780 / 投屏窗口 920 逻辑高超过屏高：
 * 居中/默认定位把 y 算成负值，标题栏恰好整条顶出屏幕外。clampedOrigin 把窗口
 * 顶缘/左缘钳回可视区，右/下缘越出整体回收，窗口大于可视区时钉在左上角
 * （标题栏始终可见）。macOS 屏幕逻辑尺寸大不触发，钳制为恒等变换。
 */
class MirrorWindowBoundsClampTest {

    /** 1080p @ 150% 缩放的 JavaFX 逻辑可视区（Windows 真机典型场景）。 */
    private static final double VIS_X = 0;
    private static final double VIS_Y = 0;
    private static final double VIS_W = 1280;
    private static final double VIS_H = 720;

    @Test
    @DisplayName("窗口完全在可视区内：原点不动")
    void insideBoundsUntouched() {
        // 底缘 15+700=715 ≤ 720、右缘 100+520=620 ≤ 1280，完全在屏内
        double[] xy = MirrorWindow.clampedOrigin(100, 15, 520, 700,
                VIS_X, VIS_Y, VIS_W, VIS_H);
        assertThat(xy[0]).isEqualTo(100);
        assertThat(xy[1]).isEqualTo(15);
    }

    @Test
    @DisplayName("主窗口场景：780 高窗口居中 y=-30（标题栏整条顶出）→ 钳回屏顶")
    void centeredTallerThanScreenClampsToTop() {
        // centerOnScreen: y = (720 - 780) / 2 = -30，Windows 标题栏 ~30 逻辑像素恰好全部被顶出
        double[] xy = MirrorWindow.clampedOrigin(50, -30, 1180, 780,
                VIS_X, VIS_Y, VIS_W, VIS_H);
        assertThat(xy[0]).isEqualTo(50);
        assertThat(xy[1]).isEqualTo(0);
    }

    @Test
    @DisplayName("投屏窗口场景：920 高窗口默认定位 y=-115 → 钳回屏顶")
    void mirrorWindowClampedToTop() {
        double[] xy = MirrorWindow.clampedOrigin(100, -115, 520, 920,
                VIS_X, VIS_Y, VIS_W, VIS_H);
        assertThat(xy[0]).isEqualTo(100);
        assertThat(xy[1]).isEqualTo(0);
    }

    @Test
    @DisplayName("底缘越出：上移收进可视区")
    void bottomOverflowPulledUp() {
        double[] xy = MirrorWindow.clampedOrigin(100, 400, 520, 700,
                VIS_X, VIS_Y, VIS_W, VIS_H);
        assertThat(xy[1]).isEqualTo(VIS_H - 700);
    }

    @Test
    @DisplayName("右缘越出：左移收进可视区，y 不动")
    void rightOverflowPulledLeft() {
        double[] xy = MirrorWindow.clampedOrigin(1000, 100, 520, 400,
                VIS_X, VIS_Y, VIS_W, VIS_H);
        assertThat(xy[0]).isEqualTo(VIS_W - 520);
        assertThat(xy[1]).isEqualTo(100);
    }

    @Test
    @DisplayName("窗口比可视区还大：钉在可视区左上角，标题栏可见")
    void oversizedWindowPinnedToTopLeft() {
        double[] xy = MirrorWindow.clampedOrigin(60, -200, 1300, 920,
                VIS_X, VIS_Y, VIS_W, VIS_H);
        assertThat(xy[0]).isEqualTo(0);
        assertThat(xy[1]).isEqualTo(0);
    }

    @Test
    @DisplayName("负原点屏幕（副屏在主屏左侧）：边界按可视区原点相对成立")
    void relativeToVisualOrigin() {
        double visX = -1920;
        // 屏内不动
        double[] in = MirrorWindow.clampedOrigin(-1700, 100, 520, 700,
                visX, 0, 1920, 1040);
        assertThat(in[0]).isEqualTo(-1700);
        // 越出左界钳回
        double[] out = MirrorWindow.clampedOrigin(-2600, 100, 520, 700,
                visX, 0, 1920, 1040);
        assertThat(out[0]).isEqualTo(visX);
    }
}
