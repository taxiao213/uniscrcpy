package com.uniscrcpy.ui;

import javafx.geometry.Bounds;
import javafx.scene.layout.Pane;
import javafx.scene.paint.Color;
import javafx.scene.shape.SVGPath;
import javafx.scene.shape.StrokeLineCap;
import javafx.scene.shape.StrokeLineJoin;

import java.util.List;
import java.util.Map;

/**
 * 控制中心矢量图标工厂（feather 风格 stroke 2px + 平台标填充路径）。
 * 对齐策略同 ToolIcons：按全部路径的联合包围盒归一化缩放到目标边长，
 * 再把包围盒中心平移到容器中心——不同图标墨迹严格居中、视觉尺寸一致。
 *
 * <p>注意：缩放必须用显式 {@link javafx.scene.transform.Transform} 列表
 * （先缩放、后平移）。{@code setScaleX/Y} 便利方法的缩放中心是节点自身
 * 包围盒中心，会让"绕原点缩放+平移居中"公式失效（墨迹整体偏移）。</p>
 *
 * @Author: taxiao
 * Github: https://github.com/taxiao213
 */
public final class Icons {

    private Icons() {
    }

    private record Seg(String path, boolean fill) {
    }

    private static final Map<String, List<Seg>> ICONS = Map.ofEntries(
            Map.entry("search", List.of(new Seg("M11 4a7 7 0 1 1 0 14 7 7 0 0 1 0-14M16.5 16.5 21 21", false))),
            Map.entry("refresh", List.of(new Seg("M23 4v6h-6M1 20v-6h6M3.51 9a9 9 0 0 1 14.85-3.36L23 10M1 14l4.64 4.36A9 9 0 0 0 20.49 15", false))),
            Map.entry("gear", List.of(new Seg("M12 8.8a3.2 3.2 0 1 0 0 6.4 3.2 3.2 0 0 0 0-6.4M12 2.5v3M12 18.5v3M5 5l2.1 2.1M16.9 16.9 19 19M2.5 12h3M18.5 12h3M5 19l2.1-2.1M16.9 7.1 19 5", false))),
            Map.entry("camera", List.of(new Seg("M23 19a2 2 0 0 1-2 2H3a2 2 0 0 1-2-2V8a2 2 0 0 1 2-2h4l2-3h6l2 3h4a2 2 0 0 1 2 2zM12 9a4 4 0 1 0 0 8 4 4 0 0 0 0-8", false))),
            Map.entry("rec", List.of(new Seg("M12 3a9 9 0 1 0 0 18 9 9 0 0 0 0-18", false), new Seg("M12 8a4 4 0 1 0 0 8 4 4 0 0 0 0-8", true))),
            Map.entry("home", List.of(new Seg("M3 9l9-7 9 7v11a2 2 0 0 1-2 2H5a2 2 0 0 1-2-2zM9 22V12h6v10", false))),
            Map.entry("recents", List.of(new Seg("M3 3h7v7H3zM14 3h7v7h-7zM3 14h7v7H3zM14 14h7v7h-7z", false))),
            Map.entry("volup", List.of(new Seg("M11 5 6 9H2v6h4l5 4zM15.54 8.46a5 5 0 0 1 0 7.07M19.07 4.93a10 10 0 0 1 0 14.14", false))),
            Map.entry("voldown", List.of(new Seg("M11 5 6 9H2v6h4l5 4zM15.54 8.46a5 5 0 0 1 0 7.07", false))),
            Map.entry("more", List.of(new Seg("M5 12h.01M12 12h.01M19 12h.01", false))),
            Map.entry("pin", List.of(new Seg("M12 17v5M9 3h6l1.2 6.8L18.5 12h-13l2.3-2.2z", false))),
            Map.entry("plus", List.of(new Seg("M12 5v14M5 12h14", false))),
            Map.entry("wifi", List.of(new Seg("M1.42 9a16 16 0 0 1 21.16 0M5 12.55a11 11 0 0 1 14.08 0M8.53 16.11a6 6 0 0 1 6.95 0M12 20h.01", false))),
            Map.entry("monitor", List.of(new Seg("M2 3h20v14H2zM8 21h8M12 17v4", false), new Seg("M10 7.5l5 2.8-5 2.8z", true))),
            Map.entry("layers", List.of(new Seg("M12 2 2 7l10 5 10-5zM2 17l10 5 10-5M2 12l10 5 10-5", false))),
            Map.entry("chev", List.of(new Seg("M6 9l6 6 6-6", false))),
            // 右向箭头（chevron-right，与 chev 下向 90° 旋转对称）——折叠态直接切 content
            // 而非 setRotate：旋转 pivot 是原始几何中心 ≠ 归一化后的视觉墨迹中心，会跑偏
            Map.entry("chev-right", List.of(new Seg("M9 18l6-6-6-6", false))),
            Map.entry("check", List.of(new Seg("M20 6L9 17l-5-5", false))),
            Map.entry("list", List.of(new Seg("M9 6h11M9 12h11M9 18h11M4.5 6h.01M4.5 12h.01M4.5 18h.01", false))),
            Map.entry("warn", List.of(new Seg("M10.29 3.86 1.82 18a2 2 0 0 0 1.71 3h16.94a2 2 0 0 0 1.71-3L13.71 3.86a2 2 0 0 0-3.42 0zM12 9v4M12 17h.01", false))),
            Map.entry("kb", List.of(new Seg("M2 6h20v12H2zM6 10h.01M10 10h.01M14 10h.01M18 10h.01M8 14h8", false))),
            Map.entry("clip", List.of(new Seg("M16 4h2a2 2 0 0 1 2 2v14a2 2 0 0 1-2 2H6a2 2 0 0 1-2-2V6a2 2 0 0 1 2-2h2M8 2h8v4H8z", false))),
            Map.entry("back", List.of(new Seg("M19 12H5M12 19l-7-7 7-7", false))),
            Map.entry("x", List.of(new Seg("M18 6 6 18M6 6l12 12", false))),
            Map.entry("apple", List.of(new Seg("M16.36 12.79c.03 2.79 2.44 3.72 2.47 3.73-.02.06-.39 1.32-1.27 2.62-.77 1.12-1.56 2.24-2.82 2.26-1.23.02-1.63-.73-3.04-.73s-1.85.71-3.02.75c-1.21.05-2.14-1.21-2.91-2.32C4.28 16.75 3.02 12.35 4.85 9.4c.91-1.46 2.54-2.39 4.3-2.41 1.19-.02 2.3.8 3.03.8.73 0 2.09-.99 3.52-.84.6.02 2.29.24 3.17 1.83-.08.05-1.89 1.11-1.87 3.3M14.15 5.34c.65-.79 1.09-1.89.97-2.99-.94.04-2.08.63-2.75 1.42-.6.7-1.13 1.82-.99 2.89 1.05.08 2.12-.53 2.77-1.32", true))),
            Map.entry("android", List.of(new Seg("M5.5 16a6.5 6.5 0 0 1 13 0v.6h-13z", true),
                    new Seg("M7 7.6 5.6 5.2M17 7.6l1.4-2.4", false))),
            Map.entry("harmony", List.of(new Seg("M12 3.3a3.1 3.1 0 1 0 0 6.2 3.1 3.1 0 0 0 0-6.2M12 14.5a3.1 3.1 0 1 0 0 6.2 3.1 3.1 0 0 0 0-6.2M6.4 8.9a3.1 3.1 0 1 0 0 6.2 3.1 3.1 0 0 0 0-6.2M17.6 8.9a3.1 3.1 0 1 0 0 6.2 3.1 3.1 0 0 0 0-6.2", true))),
            Map.entry("screenoff", List.of(new Seg("M18.36 6.64a9 9 0 1 1-12.73 0M12 2v10", false))));

    /** 图标 = 固定尺寸 Pane 内放归一化后的 SVGPath。 */
    public static Pane icon(String name, double size, Color color) {
        Pane holder = new Pane();
        holder.setPrefSize(size, size);
        holder.setMinSize(size, size);
        holder.setMaxSize(size, size);
        List<Seg> segs = ICONS.get(name);
        if (segs == null) {
            return holder;
        }
        double minX = Double.MAX_VALUE, minY = Double.MAX_VALUE;
        double maxX = -Double.MAX_VALUE, maxY = -Double.MAX_VALUE;
        List<SVGPath> paths = new java.util.ArrayList<>();
        for (Seg s : segs) {
            SVGPath p = new SVGPath();
            p.setContent(s.path());
            p.setStroke(s.fill() ? null : color);
            p.setStrokeWidth(s.fill() ? 0 : 2.0);
            p.setStrokeLineCap(StrokeLineCap.ROUND);
            p.setStrokeLineJoin(StrokeLineJoin.ROUND);
            p.setFill(s.fill() ? color : Color.TRANSPARENT);
            Bounds b = p.getLayoutBounds();
            minX = Math.min(minX, b.getMinX());
            minY = Math.min(minY, b.getMinY());
            maxX = Math.max(maxX, b.getMaxX());
            maxY = Math.max(maxY, b.getMaxY());
            paths.add(p);
        }
        double maxDim = Math.max(maxX - minX, maxY - minY);
        if (maxDim <= 0) {
            return holder;
        }
        double k = size / maxDim;
        double cx = (minX + maxX) / 2.0;
        double cy = (minY + maxY) / 2.0;
        for (int i = 0; i < paths.size(); i++) {
            SVGPath p = paths.get(i);
            p.getTransforms().setAll(
                    javafx.scene.transform.Transform.scale(k, k),
                    javafx.scene.transform.Transform.translate(size / 2.0 - cx * k,
                            size / 2.0 - cy * k));
            if (!segs.get(i).fill()) {
                p.setStrokeWidth(2.0 / k);
            }
            holder.getChildren().add(p);
        }
        return holder;
    }

    /** 便捷重载：按 CSS 色值创建。 */
    public static Pane icon(String name, double size, String webColor) {
        return icon(name, size, Color.web(webColor));
    }
}
