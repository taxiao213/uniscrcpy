package com.uniscrcpy.core.control;

/**
 * 滚轮 → 触屏拖动手势的几何规划（鸿蒙 / iOS 共用；Android 走原生 INJECT_SCROLL 不经此处）。
 *
 * <p>两端都没有原生滚轮事件，只能用「手指拖动」模拟。真机标定（nova 14 Ultra / 手机百度，
 * 2026-12-21）给出三条硬约束：</p>
 * <ol>
 *   <li><b>方向</b>：滚轮向下（ticks&gt;0）= 手指<b>上</b>滑（内容上移、向后翻页）；
 *       此前实现两端都写反了。</li>
 *   <li><b>无惯性</b>：手指移动到终点后必须<b>停住再抬起</b>，否则释放速度会带出甩动
 *       （不停留：400px 位移实际滚动 748px；停留 120ms：200px → 200px）。</li>
 *   <li><b>位移即手指位移</b>：一格滚轮对应固定的手指位移，N 格合并为一段，
 *       因此滚动距离与滚轮格数严格成正比（速度可预期、可控制）。</li>
 * </ol>
 * 手势以光标位置为中点，路径整体平移进屏幕边界内（越界会被系统拒收或触发边缘手势）。
 *
 * @Author: taxiao
 * Github: https://github.com/taxiao213
 */
public final class WheelGesture {

    /** 滚轮一格对应的手指位移基准（vp/pt，与 Android 一格 ≈ 64dp 对齐）。 */
    public static final int STEP_PER_TICK_VP = 64;
    /** 屏幕短边按此 vp 宽度估算密度（未知密度时的近似：1272px / 412vp ≈ 3.09）。 */
    private static final int BASE_SHORT_EDGE_VP = 412;

    private WheelGesture() {
    }

    /** 按屏幕短边把「一格 64vp」换算成像素（短边未知时返回 200）。 */
    public static int stepPx(int width, int height) {
        int shortEdge = Math.min(Math.max(width, 0), Math.max(height, 0));
        if (shortEdge <= 0) {
            return 200;
        }
        int px = Math.round((float) STEP_PER_TICK_VP * shortEdge / BASE_SHORT_EDGE_VP);
        return Math.max(32, Math.min(320, px));
    }

    /**
     * 规划一段滚轮拖动手势。
     *
     * @param x,y      光标位置（设备像素）
     * @param ticks    待滚动格数（带符号：正=向下滚，负=向上滚）
     * @param stepPx   每格手指位移（像素，见 {@link #stepPx}）
     * @param maxTicks 单段最多承接的格数（余量由调用方下一轮承接）
     * @param width,height 屏幕尺寸（≤0 表示未知，不做边界钳制）
     * @param pad      距屏幕边缘的安全距离（像素）
     * @return {x, fromY, toY, ticks}：手势列坐标、起点行、终点行、本段承接的格数（带符号）
     */
    public static int[] plan(int x, int y, int ticks, int stepPx, int maxTicks,
                             int width, int height, int pad) {
        int n = Math.max(1, Math.min(Math.abs(ticks), Math.max(1, maxTicks)));
        int signed = ticks >= 0 ? n : -n;
        int distance = n * Math.max(1, stepPx);
        int half = distance / 2;
        // 向下滚 → 手指上滑（from 在下、to 在上）；向上滚 → 手指下滑
        int fromY = ticks >= 0 ? y + half : y - half;
        int toY = ticks >= 0 ? y - half : y + half;

        int px = x;
        if (width > 0 && height > 0) {
            int lo = Math.max(0, pad);
            int hi = Math.max(lo, height - 1 - pad);
            int min = Math.min(fromY, toY);
            int max = Math.max(fromY, toY);
            if (min < lo) {
                fromY += lo - min;
                toY += lo - min;
            } else if (max > hi) {
                fromY -= max - hi;
                toY -= max - hi;
            }
            // 位移超出可用高度（极端小屏）：夹到可用高度，保持方向
            int avail = Math.max(1, hi - lo);
            if (Math.abs(toY - fromY) > avail) {
                toY = fromY + (toY > fromY ? avail : -avail);
                fromY = Math.max(lo, Math.min(hi, fromY));
                toY = Math.max(lo, Math.min(hi, toY));
            }
            int xLo = Math.max(0, pad);
            int xHi = Math.max(xLo, width - 1 - pad);
            px = Math.max(xLo, Math.min(xHi, x));
        }
        return new int[]{px, fromY, toY, signed};
    }
}
