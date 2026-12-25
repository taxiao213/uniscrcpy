package com.uniscrcpy.core.render;

import com.uniscrcpy.core.decode.VideoFrame;
import javafx.scene.image.ImageView;
import javafx.scene.image.PixelBuffer;
import javafx.scene.image.WritableImage;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.nio.IntBuffer;

/**
 * 零拷贝渲染：WritableImage + PixelBuffer，每帧仅一次数组拷贝进 IntBuffer。
 * 必须在 JavaFX 应用线程调用。
 *
 * @Author: taxiao
 * WeChat：他晓
 * CSDN:http://blog.csdn.net/yin13753884368/article
 * Github:https://github.com/taxiao213
 */

public final class FrameRenderer {

    private static final Logger log = LoggerFactory.getLogger(FrameRenderer.class);

    private final ImageView view = new ImageView();
    private WritableImage image;
    private PixelBuffer<IntBuffer> pixelBuffer;
    private IntBuffer buffer;

    public ImageView getView() {
        return view;
    }

    /** 渐进刷新（GDR）门控开关（false=关闭）。仅 AirPlay 会话启用。 */
    private volatile boolean greenGate;
    private int greenGateCount;

    /** 启用渐进刷新门控（AirPlay 会话专用：iOS 16 编码器连接后的流以渐进刷新
     *  开始——首帧后的画面为「部分内容 + 大面积未参考绿区域」混合帧。策略：
     *  只拦「几乎全绿」的帧（≥75% 绿主导，YUV 零初始化平面），带内容的帧
     *  立即渲染（滑动/操作实时跟随，绿区域随 iPhone 刷新推进自然消退）。
     *  首个带内容帧出现即关闭门控（后续信任流；重连=新窗口重新启用）。 */
    public void enableGreenGate() {
        this.greenGate = true;
        this.greenGateCount = 0;
    }

    /** 绿主导像素占比（绿显著高于 R/B 通道的像素，ARGB 采样 512 点）。 */
    private static double greenRatio(IntBuffer pixels) {
        int cap = pixels.capacity();
        int samples = Math.min(512, cap);
        int green = 0;
        int total = 0;
        for (int i = 0; i < samples; i++) {
            int px = pixels.get((int) ((long) i * cap / samples));
            int r = (px >> 16) & 0xFF;
            int g = (px >> 8) & 0xFF;
            int b = px & 0xFF;
            total++;
            if (g > r + 40 && g > b + 40 && g > 60) {
                green++;
            }
        }
        return total == 0 ? 0 : (double) green / total;
    }

    /** 渲染一帧；尺寸变化时重建缓冲。 */
    public void render(VideoFrame frame) {
        int w = frame.width();
        int h = frame.height();
        if (greenGate && frame.pixels() != null) {
            greenGateCount++;
            double gr = greenRatio(frame.pixels());
            if (gr >= 0.75) {
                // 几乎全绿帧（YUV 零初始化平面）：不渲染，保持上一显示帧
                if (greenGateCount % 100 == 1) {
                    log.info("AirPlay 门控：绿占比 {}%（{}/{} 帧）——保持上一显示帧",
                            String.format("%.0f", gr * 100), greenGateCount, greenGateCount);
                }
                return;
            }
            // 带内容的帧：立即渲染并关闭门控（后续信任流；重连=新窗口重新启用）
            greenGate = false;
            log.info("AirPlay 首个内容帧渲染（绿占比 {}%，{} 帧）——GDR 门控关闭",
                    String.format("%.0f", gr * 100), greenGateCount);
        }
        if (image == null || image.getWidth() != w || image.getHeight() != h) {
            buffer = IntBuffer.allocate(w * h);
            pixelBuffer = new PixelBuffer<>(w, h, buffer, javafx.scene.image.PixelFormat.getIntArgbPreInstance());
            image = new WritableImage(pixelBuffer);
            view.setImage(image);
        }
        // 必须在 updateBuffer 回调内写入并复位，上传按 position→limit 读取
        pixelBuffer.updateBuffer(pb -> {
            IntBuffer b = pb.getBuffer();
            b.clear();
            b.put(frame.pixels());
            b.rewind();
            return null;
        });
    }

    /** 渲染区域尺寸（未初始化返回 0x0）。 */
    public double renderedWidth() {
        return image == null ? 0 : image.getWidth();
    }

    public double renderedHeight() {
        return image == null ? 0 : image.getHeight();
    }

    /**
     * 建议的解码输出尺寸上限：视图实际显示尺寸 ×2（超采样保清晰，封顶解码原生）。
     * 视图尚未布局完成时返回 null（不限制）。
     */
    public int[] desiredOutputSize() {
        var b = view.getLayoutBounds();
        if (b.getWidth() < 1 || b.getHeight() < 1) {
            return null;
        }
        return new int[]{(int) Math.ceil(b.getWidth() * 2), (int) Math.ceil(b.getHeight() * 2)};
    }
}
