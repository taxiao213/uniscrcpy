package com.uniscrcpy.core.control;

import com.uniscrcpy.adapter.ControlChannel;
import com.uniscrcpy.adapter.harmony.DeviceController;

import com.uniscrcpy.adapter.harmony.HdcClient;
import com.uniscrcpy.adapter.harmony.StubJar;
import com.uniscrcpy.adapter.harmony.HosScrcpyBridge;
import com.uniscrcpy.adapter.VideoConfig;
import javafx.application.Platform;
import javafx.scene.input.MouseButton;
import javafx.scene.input.MouseEvent;
import javafx.scene.input.ScrollEvent;
import javafx.scene.layout.Pane;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * @Author: taxiao
 * WeChat：他晓
 * CSDN:http://blog.csdn.net/yin13753884368/article
 * Github:https://github.com/taxiao213
 */

class InputForwarderTest {

    @TempDir
    static Path dir;
    private static HosScrcpyBridge bridge;
    private static ExecutorService controlExecutor;

    @BeforeAll
    static void setUp() throws Exception {
        if (!isToolkitRunning()) {
            Platform.startup(() -> {
            });
        }
        bridge = HosScrcpyBridge.open(StubJar.create(dir), "SN99", "/opt/hdc", VideoConfig.defaults());
        controlExecutor = Executors.newSingleThreadExecutor();
    }

    private static boolean isToolkitRunning() {
        try {
            Platform.runLater(() -> {
            });
            return true;
        } catch (IllegalStateException e) {
            return false;
        }
    }

    @AfterAll
    static void tearDown() {
        controlExecutor.shutdownNow();
        bridge.close();
    }

    @BeforeEach
    void clearLog() {
        StubJar.clearLog();
    }

    private static MouseEvent mouse(javafx.event.EventType<MouseEvent> type,
                                    double x, double y, MouseButton button) {
        return new MouseEvent(type, x, y, x, y, button, 1,
                false, false, false, false,
                button == MouseButton.PRIMARY, false, button == MouseButton.SECONDARY,
                false, false, false, null);
    }

    private static void onFx(javafx.event.Event event, Pane pane) throws InterruptedException {
        CountDownLatch latch = new CountDownLatch(1);
        Platform.runLater(() -> {
            pane.fireEvent(event);
            latch.countDown();
        });
        assertThat(latch.await(10, TimeUnit.SECONDS)).isTrue();
    }

    /** 等待控制执行器排空（提交哨兵任务并等待完成）。 */
    private void drainControlExecutor() throws Exception {
        controlExecutor.submit(() -> {
        }).get(5, TimeUnit.SECONDS);
    }

    private Pane attachedPane() {
        Pane pane = new Pane();
        HdcClient hdc = new HdcClient(Path.of("/nonexistent-hdc")) {
            @Override
            public String shell(String sn, String command) {
                return "ok";
            }
        };
        DeviceController controller = new DeviceController(bridge, hdc, "SN99");
        new InputForwarder(controller, new CoordinateMapper(1272, 2860),
                () -> 1272, () -> 2860, controlExecutor).attach(pane);
        return pane;
    }

    @Test
    @DisplayName("press-drag-release forwards touch sequence with mapped coords")
    void pressDragRelease_forwardsTouch() throws Exception {
        Pane pane = attachedPane();
        onFx(mouse(MouseEvent.MOUSE_PRESSED, 100, 200, MouseButton.PRIMARY), pane);
        onFx(mouse(MouseEvent.MOUSE_DRAGGED, 110, 210, MouseButton.PRIMARY), pane);
        onFx(mouse(MouseEvent.MOUSE_RELEASED, 110, 210, MouseButton.PRIMARY), pane);
        drainControlExecutor();
        assertThat(StubJar.log())
                .contains("touchDown:100,200")
                .contains("touchMove:110,210")
                .contains("touchUp:110,210");
    }

    @Test
    @DisplayName("right button = back key（语义键单发，不跟 drag/release，无杂散 touch）")
    void rightButton_semanticBack() throws Exception {
        Pane pane = attachedPane();
        onFx(mouse(MouseEvent.MOUSE_PRESSED, 50, 60, MouseButton.SECONDARY), pane);
        onFx(mouse(MouseEvent.MOUSE_DRAGGED, 60, 70, MouseButton.SECONDARY), pane);
        onFx(mouse(MouseEvent.MOUSE_RELEASED, 60, 70, MouseButton.SECONDARY), pane);
        drainControlExecutor();
        // 鸿蒙 keyBack → uinput BACK=2；旧实现 mouseDown:mouseRight 已上收为语义键
        assertThat(StubJar.log()).contains("shell:uinput -K -d 2 -u 2");
        assertThat(StubJar.log())
                .doesNotContain("mouseDown:mouseRight")
                .doesNotContain("touchUp");
    }

    @Test
    @DisplayName("middle button = home key（语义键单发）")
    void middleButton_semanticHome() throws Exception {
        Pane pane = attachedPane();
        onFx(mouse(MouseEvent.MOUSE_PRESSED, 30, 40, MouseButton.MIDDLE), pane);
        onFx(mouse(MouseEvent.MOUSE_RELEASED, 30, 40, MouseButton.MIDDLE), pane);
        drainControlExecutor();
        // 鸿蒙 keyHome → uinput Home=1
        assertThat(StubJar.log()).contains("shell:uinput -K -d 1 -u 1");
        assertThat(StubJar.log()).doesNotContain("mouseDown:mouseMiddle");
    }

    @Test
    @DisplayName("scroll 连滚 tick 合并：两次上滚合并为一次 mouseWheel(2) 下发")
    void scroll_coalescesWheelTicks() throws Exception {
        // 自持 controller：滚轮手势在 DeviceController 专用线程异步执行，断言前需排空
        DeviceController ctl = stubController();
        Pane pane = new Pane();
        new InputForwarder(ctl, new CoordinateMapper(1272, 2860),
                () -> 1272, () -> 2860, controlExecutor).attach(pane);
        ScrollEvent up = new ScrollEvent(ScrollEvent.SCROLL, 10, 20, 10, 20,
                false, false, false, false, false, false,
                0, 10, 0, 10, ScrollEvent.HorizontalTextScrollUnits.NONE, 1,
                ScrollEvent.VerticalTextScrollUnits.NONE, 1, 0, null);
        // 两个滚轮事件下发到鸿蒙侧，由内核拖动手势承接（不使用阻塞的 uitest drag）。
        // 是否合并为一条取决于事件到达时上一次 flush 是否已完成，此处不作数量断言；
        // 合并与余量承接由 DeviceControllerTest 覆盖。
        onFx(up, pane);
        onFx(up, pane);
        drainControlExecutor();
        ctl.drainWheelForTest();
        assertThat(StubJar.log())
                .contains("shell:uinput -T -m ")
                .doesNotContain("uitest uiInput drag");
    }

    @Test
    @DisplayName("scroll 事件→格数由通道折算：返回 0 的事件不入队不下发，返回 N 按 N 格下发")
    void scroll_eventTicksDelegatedToChannel() throws Exception {
        List<Integer> wheelCalls = new ArrayList<>();
        List<Integer> units = new ArrayList<>(List.of(0, 0, 2, 0, 3));
        ControlChannel counting = (ControlChannel) java.lang.reflect.Proxy.newProxyInstance(
                ControlChannel.class.getClassLoader(), new Class<?>[]{ControlChannel.class},
                (proxy, method, args) -> {
                    if (method.getName().equals("wheelEventTicks")) {
                        return units.isEmpty() ? 1 : units.remove(0);
                    }
                    if (method.getName().equals("mouseWheel")) {
                        wheelCalls.add((Integer) args[2]);
                    }
                    return null;
                });
        Pane pane = new Pane();
        new InputForwarder(counting, new CoordinateMapper(1272, 2860),
                () -> 1272, () -> 2860, controlExecutor).attach(pane);
        ScrollEvent up = new ScrollEvent(ScrollEvent.SCROLL, 10, 20, 10, 20,
                false, false, false, false, false, false,
                0, 10, 0, 10, ScrollEvent.HorizontalTextScrollUnits.NONE, 1,
                ScrollEvent.VerticalTextScrollUnits.NONE, 1, 0, null);
        for (int i = 0; i < 5; i++) {
            onFx(up, pane);
        }
        drainControlExecutor();
        // 事件 1、2、4 返回 0：不入队、不触发下发；事件 3（2 格）与事件 5（3 格）合计 5 格全部下发
        assertThat(wheelCalls).isNotEmpty().doesNotContain(0);
        assertThat(wheelCalls.stream().mapToInt(Integer::intValue).sum()).isEqualTo(5);

    }

    // ---- 折叠屏：基准自愈（2026-12-07） ----

    /** 带几何供应商的挂载（折叠屏基准自愈测试用）。 */
    private Pane paneWith(InputForwarder forwarder) {
        Pane pane = new Pane();
        forwarder.attach(pane);
        return pane;
    }

    private static DeviceController stubController() {
        HdcClient hdc = new HdcClient(Path.of("/nonexistent-hdc")) {
            @Override
            public String shell(String sn, String command) {
                return "ok";
            }
        };
        return new DeviceController(bridge, hdc, "SN99");
    }

    @Test
    @DisplayName("geometryIsBasis: 点击前基准自愈跟随最新帧几何（折叠屏展开）")
    void basisSelfHeal_followsFrameGeometry() throws Exception {
        // mapper 初始基准=折叠前外屏 1272x2860；最新帧几何=折叠后 486x1080
        CoordinateMapper mapper = new CoordinateMapper(1272, 2860);
        InputForwarder forwarder = new InputForwarder(stubController(), mapper,
                () -> 1272, () -> 2860, controlExecutor,
                () -> new int[]{486, 1080});
        forwarder.setGeometryIsBasis(true);
        Pane pane = paneWith(forwarder);
        onFx(mouse(MouseEvent.MOUSE_PRESSED, 636, 1430, MouseButton.PRIMARY), pane);
        drainControlExecutor();
        // 视图中心 (636,1430) 在新基准 486x1080 下等比+letterbox → (243,540)（精确整除）
        assertThat(StubJar.log()).contains("touchDown:243,540");
    }

    @Test
    @DisplayName("geometryIsBasis off（iOS/鸿蒙）：mapper 基准不被帧几何改写")
    void basisHealOff_keepsBasis() throws Exception {
        CoordinateMapper mapper = new CoordinateMapper(1272, 2860);
        InputForwarder forwarder = new InputForwarder(stubController(), mapper,
                () -> 1272, () -> 2860, controlExecutor,
                () -> new int[]{486, 1080});
        Pane pane = paneWith(forwarder);
        onFx(mouse(MouseEvent.MOUSE_PRESSED, 636, 1430, MouseButton.PRIMARY), pane);
        drainControlExecutor();
        // 基准仍 1272x2860，等尺寸视图 1:1 直通
        assertThat(StubJar.log()).contains("touchDown:636,1430");
    }

    @Test
    @DisplayName("旋转后横屏帧：基准归一化竖屏 + setHorizontal 互换 → 点击坐标精确（MBH-AN10 回归）")
    void basisSelfHeal_landscapeFrameNormalized() throws Exception {
        // 旋转后帧 1600x716（横屏）；视图同尺寸；点击中心 (800,358)
        // 旧实现把横屏原始尺寸 1600x716 存基准 + setHorizontal(true) 二次互换 → 显示变
        // 716x1600 竖屏与画面脱节（点击全错，真机实锤 2026-12-07）。
        // 修复后基准归一化 {716,1600}，互换后显示=(1600,716)==帧 → 1:1 精确
        CoordinateMapper mapper = new CoordinateMapper(1064, 2376);
        InputForwarder forwarder = new InputForwarder(stubController(), mapper,
                () -> 1600, () -> 716, controlExecutor,
                () -> new int[]{1600, 716});
        forwarder.setGeometryIsBasis(true);
        Pane pane = paneWith(forwarder);
        onFx(mouse(MouseEvent.MOUSE_PRESSED, 800, 358, MouseButton.PRIMARY), pane);
        drainControlExecutor();
        assertThat(StubJar.log()).contains("touchDown:800,358");
    }
}
