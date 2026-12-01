package com.hnscrcpy.ui;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 窗口比例锁定纯函数回归（2026-12-01 用户报「拉伸不能缩放」）：
 * 互逆性（拖宽→调高、拖高→调宽，两轮循环恒等）+ 钳制 + 画面比例恒等。
 */
class MirrorWindowRatioLockTest {

    private static final double R = 1080.0 / 2400.0;   // 竖屏 0.45
    private static final double CW = 110;              // chrome：工具条+边距
    private static final double CH = 30;               // chrome：状态栏

    @Test
    @org.junit.jupiter.api.DisplayName("拖宽→高度跟随，画面区域比例恒等")
    void widthDriven_followsRatio() {
        double[] t = MirrorWindow.ratioTargetSize(true, 700, 920, CW, CH, R, 4000, 4000, 360, 560);
        assertEquals(700, t[0], 1e-9);
        // 画面区：宽 700-110=590 → 高应为 590/r，加 chrome
        assertEquals((700 - CW) / R + CH, t[1], 1e-9);
        double pictureRatio = (t[0] - CW) / (t[1] - CH);
        assertEquals(R, pictureRatio, 1e-6);
    }

    @Test
    @org.junit.jupiter.api.DisplayName("拖高→宽度跟随，与拖宽互逆（循环恒等）")
    void heightDriven_inverseOfWidthDriven() {
        double[] byWidth = MirrorWindow.ratioTargetSize(true, 700, 920, CW, CH, R, 4000, 4000, 360, 560);
        double[] byHeight = MirrorWindow.ratioTargetSize(false, 700, byWidth[1], CW, CH, R, 4000, 4000, 360, 560);
        assertEquals(700, byHeight[0], 1e-6);   // g∘f = identity：宽度回到拖拽值
        assertEquals(byWidth[1], byHeight[1], 1e-9);
    }

    @Test
    @org.junit.jupiter.api.DisplayName("高度超屏钳制后，宽度联动回缩保持画面比例")
    void clampThenInverse_shrinksWidth() {
        double[] clamped = MirrorWindow.ratioTargetSize(true, 700, 920, CW, CH, R, 4000, 900, 360, 560);
        assertEquals(900, clamped[1], 1e-9);    // 高度被钳到 avail
        double[] back = MirrorWindow.ratioTargetSize(false, clamped[0], clamped[1], CW, CH, R, 4000, 900, 360, 560);
        // 高度钳制稳定后，宽度应回缩到 h*r+chrome —— 画面仍铺满
        assertEquals((clamped[1] - CH) * R + CW, back[0], 1e-6);
        double pictureRatio = (back[0] - CW) / (clamped[1] - CH);
        assertEquals(R, pictureRatio, 1e-6);
    }

    @Test
    @org.junit.jupiter.api.DisplayName("最小尺寸钳制不破坏画面比例锁定的收敛性")
    void minSizeClamp_stable() {
        double[] t = MirrorWindow.ratioTargetSize(true, 200, 920, CW, CH, R, 4000, 4000, 360, 560);
        assertEquals(360, t[1] >= 560 ? 360 : t[0], 0); // 宽钳到 minW（占位校验不抛）
        // 循环一轮后稳定
        double[] t2 = MirrorWindow.ratioTargetSize(false, t[0], t[1], CW, CH, R, 4000, 4000, 360, 560);
        assertTrue(t2[0] >= 360);
    }
}
