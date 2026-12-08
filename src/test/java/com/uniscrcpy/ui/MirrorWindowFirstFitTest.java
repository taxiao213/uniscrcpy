package com.uniscrcpy.ui;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

/**
 * iOS 首次贴合「内容区=设备逻辑尺寸 1:1」回归（2026-12-07）：
 * 此前窗口尺寸继承打开值（920）且 chrome 测量与布局赛跑（内容高读 630 应 798 →
 * 窗宽 362 应 440、画面 180px 浪费）——用户实测 iPhone18,5 显示旧机宽高。
 */
class MirrorWindowFirstFitTest {

    private static final double CHROME_W = 106;
    private static final double CHROME_H = 122;
    private static final double AVAIL_W = 1512 - 60;
    private static final double AVAIL_H = 982 - 60;

    @Test
    @DisplayName("iPhone18,5（390×844）：高屏（装得下 844+chrome）= 内容区设备尺寸 1:1")
    void deviceOneToOne() {
        double availH = 1100 - 60;
        double[] s = MirrorWindow.iosFirstFitStageSize(390, 844, CHROME_W, CHROME_H, AVAIL_W, availH);
        assertThat(s[0]).isCloseTo(390 + CHROME_W, within(0.001));
        assertThat(s[1]).isCloseTo(844 + CHROME_H, within(0.001));
    }

    @Test
    @DisplayName("常规屏（982 高装不下 966）：内容等比钳到可用高，设备比例保持")
    void oversizedScalesProportionally() {
        double[] s = MirrorWindow.iosFirstFitStageSize(390, 844, CHROME_W, CHROME_H, AVAIL_W, AVAIL_H);
        double contentW = s[0] - CHROME_W;
        double contentH = s[1] - CHROME_H;
        assertThat(contentW / contentH).isCloseTo(390.0 / 844.0, within(0.005));
        assertThat(contentH).isCloseTo(AVAIL_H - CHROME_H, within(0.001));
    }

    @Test
    @DisplayName("chrome 测量赛跑（首测 290 应 122）：首测满屏钳制、二次校正收敛到设备 1:1")
    void chromeRaceTolerated() {
        double availH = 1100 - 60;
        // 首测 chromeH=290（布局未落定）：有效内容高只剩 750 → 内容被等比缩、窗口满屏
        double[] s1 = MirrorWindow.iosFirstFitStageSize(390, 844, CHROME_W, 290, AVAIL_W, availH);
        assertThat(s1[1]).isCloseTo(availH, within(0.001));
        // 二次校正（chrome 正确 122）：内容区精确=设备尺寸 844
        double[] s2 = MirrorWindow.iosFirstFitStageSize(390, 844, CHROME_W, CHROME_H, AVAIL_W, availH);
        assertThat(s2[1] - CHROME_H).isCloseTo(844, within(0.001));
    }

    @Test
    @DisplayName("小屏（Windows 150% 逻辑 720 高）：内容等比缩、窗口不超屏")
    void smallScreenClamps() {
        double availH = 720 - 60;
        double[] s = MirrorWindow.iosFirstFitStageSize(390, 844, CHROME_W, CHROME_H, AVAIL_W, availH);
        assertThat(s[1]).isLessThanOrEqualTo(720);
        assertThat((s[0] - CHROME_W) / (s[1] - CHROME_H)).isCloseTo(390.0 / 844.0, within(0.005));
    }

    @Test
    @DisplayName("畸形 chrome/可用区：防御不产生负尺寸")
    void defensiveFloors() {
        double[] s = MirrorWindow.iosFirstFitStageSize(390, 844, 500, 500, 300, 400);
        assertThat(s[0]).isGreaterThan(0);
        assertThat(s[1]).isGreaterThan(0);
        // chrome 大于可用区的病态场景：内容地板 120×240 之后被等比缩，只断言正值
        assertThat(s[0] - 500).isGreaterThan(100);
        assertThat(s[1] - 500).isGreaterThan(200);
    }
}
