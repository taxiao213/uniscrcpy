package com.uniscrcpy.ui;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 折叠屏窗口贴合判定回归（2026-12-07）。
 * 折叠屏展开/收起是同方向的显示几何突变（如外屏 0.45 → 内屏 0.89），
 * 旧判据只认「方向翻转」，同向巨变不换窗 → 画面 letterbox 挤在旧窗口。
 * 新判据叠加比例突变阈值（RATIO_REFIT_DELTA）。
 */
class MirrorWindowFoldFitTest {

    @Test
    @DisplayName("首帧必然触发贴合")
    void firstFrameAlwaysFits() {
        assertThat(MirrorWindow.needsWindowFit(false, false, false, -1, 0.45)).isTrue();
    }

    @Test
    @DisplayName("方向翻转触发贴合（旋转既有语义不变）")
    void directionFlipFits() {
        assertThat(MirrorWindow.needsWindowFit(true, false, true, 0.45, 2.22)).isTrue();
        assertThat(MirrorWindow.needsWindowFit(true, true, false, 2.22, 0.45)).isTrue();
    }

    @ParameterizedTest(name = "同向比例 {0} → {1}：{2}")
    @CsvSource({
            // 折叠屏典型值：外屏 0.45（竖长）→ 内屏 0.89（近方形）→ 突变贴合
            "0.45, 0.89, true",
            // 内屏 → 外屏回折
            "0.89, 0.45, true",
            // 用户手动拖拽的小幅比例漂移（宽高 ±10%）不抢窗口
            "0.45, 0.50, false",
            "0.45, 0.41, false",
            // 完全相等不贴合
            "0.45, 0.45, false"
    })
    @DisplayName("同向比例突变超阈值贴合，拖拽漂移不贴合")
    void sameDirectionRatioDeltaFits(double lastFit, double now, boolean expect) {
        assertThat(MirrorWindow.needsWindowFit(true, false, false, lastFit, now))
                .isEqualTo(expect);
    }

    @Test
    @DisplayName("从未贴合过（lastFitRatio=-1）时方向一致也不贴合（保持旧值语义）")
    void neverFittedKeepsIdle() {
        // fitApplied=true 但 lastFitRatio 仍为初始 -1：不允许重贴（防御分支）
        assertThat(MirrorWindow.needsWindowFit(true, false, false, -1, 3.0)).isFalse();
    }
}
