package com.uniscrcpy.core.control;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * @Author: taxiao
 * WeChat：他晓
 * CSDN:http://blog.csdn.net/yin13753884368/article
 * Github:https://github.com/taxiao213
 */

class CoordinateMapperTest {

    private final CoordinateMapper mapper = new CoordinateMapper(1272, 2860);

    @Test
    @DisplayName("portrait: exact-size view maps 1:1")
    void toDevice_exactView_mapsDirectly() {
        int[] p = mapper.toDevice(636, 1430, 1272, 2860);
        assertThat(p).containsExactly(636, 1430);
    }

    @Test
    @DisplayName("portrait: half-size view scales by 2")
    void toDevice_halfView_scales() {
        int[] p = mapper.toDevice(318, 715, 636, 1430);
        assertThat(p).containsExactly(636, 1430);
    }

    @Test
    @DisplayName("portrait: letterbox offset is compensated")
    void toDevice_letterbox_compensatesOffset() {
        // 视图 1000x2860：画面宽 1272→1000 缩放 0.786，无纵向留边
        int[] p = mapper.toDevice(500, 1430, 1000, 2860);
        assertThat(p[1]).isEqualTo(1430);
        assertThat(p[0]).isBetween(630, 642);
    }

    @Test
    @DisplayName("out-of-bounds view coords clamp to device edges")
    void toDevice_outOfBounds_clamps() {
        int[] p = mapper.toDevice(-50, 99999, 636, 1430);
        assertThat(p[0]).isEqualTo(0);
        assertThat(p[1]).isEqualTo(2859);
    }

    @Test
    @DisplayName("horizontal swaps display dimensions but passes coords through")
    void toDevice_horizontal_swapsAxes() {
        mapper.setHorizontal(true);
        // 横屏显示尺寸 2860x1272；视图同尺寸 → 1:1。
        // uitest 布局与触摸注入同为当前方向坐标空间（实测横屏 dumpLayout 根节点
        // [0,0][2860,1272]），因此坐标直通，不做逆旋转。
        int[] p = mapper.toDevice(100, 200, 2860, 1272);
        assertThat(p).containsExactly(100, 200);
        // 缩放 + 留边仍按横屏显示尺寸计算
        int[] q = mapper.toDevice(50, 100, 1430, 636);
        assertThat(q).containsExactly(100, 200);
    }

    @Test
    @DisplayName("horizontal: out-of-bounds clamps to landscape display edges")
    void toDevice_horizontal_clamps() {
        mapper.setHorizontal(true);
        int[] p = mapper.toDevice(-50, 99999, 2860, 1272);
        assertThat(p[0]).isEqualTo(0);
        assertThat(p[1]).isEqualTo(1271);
    }

    // ---- 折叠屏：基准可更新（2026-12-07） ----

    @Test
    @DisplayName("setBasis: 折叠屏展开（同向比例突变）后映射按新基准计算")
    void setBasis_refoldsMapping() {
        CoordinateMapper m = new CoordinateMapper(1080, 2400);
        // 折叠展开：外屏 0.45 → 内屏近方形 0.72（同向）
        m.setBasis(1080, 1500);
        // 新基准等尺寸视图 1:1 直通
        int[] p = m.toDevice(540, 750, 1080, 1500);
        assertThat(p).containsExactly(540, 750);
        // 基准读回
        assertThat(m.basisWidth()).isEqualTo(1080);
        assertThat(m.basisHeight()).isEqualTo(1500);
    }

    @Test
    @DisplayName("setBasis: 与 setHorizontal 组合（横屏内屏）坐标直通语义不变")
    void setBasis_withHorizontal() {
        CoordinateMapper m = new CoordinateMapper(1080, 2400);
        m.setBasis(1080, 1500);
        m.setHorizontal(true);
        // 横屏显示 1500x1080；uitest/帧空间直通语义与旧基准一致
        int[] q = m.toDevice(50, 100, 1500, 1080);
        assertThat(q).containsExactly(50, 100);
    }

    @Test
    @DisplayName("setBasis: 非法尺寸被忽略（防御）")
    void setBasis_ignoresInvalid() {
        CoordinateMapper m = new CoordinateMapper(1080, 2400);
        m.setBasis(0, 1500);
        m.setBasis(-1, 100);
        assertThat(m.basisWidth()).isEqualTo(1080);
        assertThat(m.basisHeight()).isEqualTo(2400);
    }

    @Test
    @DisplayName("旋转语义：基准存竖屏 {min,max} + setHorizontal(true) → 显示尺寸==横屏帧（1:1）")
    void setBasis_rotationConvention() {
        // Android 帧空间注入的基准约定：横屏帧 1600x716 必须归一化为 {716,1600} 入基准，
        // 方向由 setHorizontal 负责互换——若直接存 1600x716 会被二次互换（MBH-AN10 回归）
        CoordinateMapper m = new CoordinateMapper(1064, 2376);
        m.setBasis(716, 1600);
        m.setHorizontal(true);
        // 显示尺寸 1600x716 == 横屏帧 → 等尺寸视图 1:1 直通
        int[] p = m.toDevice(800, 358, 1600, 716);
        assertThat(p).containsExactly(800, 358);
    }
}
