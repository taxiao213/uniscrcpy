package com.uniscrcpy.adapter.ios;

import com.uniscrcpy.device.DeviceInfo;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** daemon IPC 响应 text 字段提取（转义/缺失/错误响应）+ list_devices 设备行解析。 */
class IosDeviceEnumeratorTest {

    /** parseDeviceLines 不依赖 manager/listener 状态（detectRoute 只读入参）。 */
    private final IosDeviceEnumerator enumerator = new IosDeviceEnumerator(null, null);

    // ---- 幽灵设备回归（真机实测 2026-12-08：手机未插，控制台出现 00008030） ----

    @Test
    @DisplayName("空态文案「选定的是 X」不是设备——daemon 持久化 selected_udid 无设备时仍带 UDID")
    void emptyTextWithSelectedUdidIsNotDevice() {
        List<DeviceInfo> devices = enumerator.parseDeviceLines(
                "USB 上没有接着设备(选定的是 00008030-0009711E3EF8802E)", "");
        assertTrue(devices.isEmpty(), "空提示行不得解析出设备: " + devices);
    }

    @Test
    @DisplayName("英文空态文案同样不产设备")
    void englishEmptyTextIsNotDevice() {
        assertTrue(enumerator.parseDeviceLines(
                "No device connected over USB (selected: 00008030-0009711E3EF8802E)", "")
                .isEmpty());
        assertTrue(enumerator.parseDeviceLines("No device connected over USB", "").isEmpty());
    }

    @Test
    @DisplayName("表头「选定了 X:」行不是设备；真实设备行解析+营销名映射")
    void headerLineSkippedRealDeviceParsed() {
        String text = """
                接着 1 台,选定了 00008030-0009711E3EF8802E:
                → 正在控制 00008030-0009711E3EF8802E iPhone12,1 iOS 27.2.1""";
        List<DeviceInfo> devices = enumerator.parseDeviceLines(text, "");
        assertEquals(1, devices.size(), "只有设备行计入: " + devices);
        DeviceInfo d = devices.get(0);
        assertEquals("00008030-0009711E3EF8802E", d.serial());
        // 营销名显示（iPhone12,1=Identifier → iPhone 11）；真机实测 2026-12-08
        assertEquals("iPhone 11 (USB)", d.model());
        assertTrue(d.osVersion().contains("27.2.1"), d.osVersion());
    }

    @Test
    @DisplayName("实机 raw 行格式（用户设备名+括号包裹标识符）正确解析+映射")
    void realDaemonLineFormatWithDeviceName() {
        // 2026-12-08 从 ctl.sock list_devices dump 的原文（逐字）
        String text = """
                接着 2 台,选定了 00008030-0009711E3EF8802E:
                → 正在控制 secneo的iPhone(iPhone12,1 iOS 27.2.1,00008030-0009711E3EF8802E) 自动解锁密码没设
                  iPhone(iPhone18,5 iOS 27.2.1,00008150-000D259C1E7B401C) 自动解锁密码没设（由实例 dev-00008150-000d259c1e7b401c 控制）""";
        List<DeviceInfo> devices = enumerator.parseDeviceLines(text, "");
        assertEquals(2, devices.size(), String.valueOf(devices));
        assertEquals("iPhone 11 (USB)", devices.get(0).model());
        assertEquals("iPhone 17e (USB)", devices.get(1).model());
        assertEquals("00008150-000D259C1E7B401C", devices.get(1).serial());
    }

    @Test
    @DisplayName("iOS 16 旧机 CoreDevice 32-hex UDID（无连字符）行可解析——2026-12-22 实测")
    void coreDeviceHexUdidParsed() {
        // 2026-12-22 真机实测 daemon status/list_devices 原文（逐字）：
        // 默认实例选定另一台未插设备，实际在 USB 上的是 iPhone10,1 iOS 16.7.16，
        // UDID 为 32-hex 无连字符（CoreDevice UUID），旧 UDID_PATTERN 不命中 → 列表为空
        String text = """
                状态      手机未连接
                另外接着  secneo的iPhone(iPhone10,1 iOS 16.7.16,ced5660bffd5fd58b4d3c3dbbd4b9a7437a99af9)（iphone-control select 切换）
                选设备    选定了 00008150-000D259C1E7B401C（有命名实例时，默认实例只控制选定的这台）""";
        List<DeviceInfo> devices = enumerator.parseDeviceLines(text, "");
        assertEquals(1, devices.size(), String.valueOf(devices));
        DeviceInfo d = devices.get(0);
        assertEquals("ced5660bffd5fd58b4d3c3dbbd4b9a7437a99af9", d.serial());
        // 营销名 miss 时回退工程标识符，两种形态都以 (USB) 收尾
        assertTrue(d.model().endsWith(" (USB)"), d.model());
        assertTrue(d.osVersion().contains("16.7.16"), d.osVersion());
        // 「选设备 选定了 00008150-...」提示行不得产设备（幽灵防护：无型号段）
        assertEquals(1, devices.size());
    }

    // ---- IosModelNames 营销名映射（表与 fork models.rs 逐条对照 168/168 一致） ----

    @Test
    @DisplayName("已知标识符映射营销名（iPhone/iPad 代表项）")
    void knownIdentifiers() {
        assertEquals("iPhone 17e", IosModelNames.displayName("iPhone18,5"));
        assertEquals("iPhone 11", IosModelNames.displayName("iPhone12,1"));
        assertEquals("iPhone 12 mini", IosModelNames.displayName("iPhone13,1"));
        assertEquals("iPhone Air", IosModelNames.displayName("iPhone18,4"));
        assertEquals("iPad Pro (13-inch) (M5)", IosModelNames.displayName("iPad17,3"));
        // 唯一与 fork 的有意差异：fork 用苹果装饰字形 Xʀ，显示层用规范名 XR
        assertEquals("iPhone XR", IosModelNames.displayName("iPhone11,8"));
    }

    @Test
    @DisplayName("未知标识符/垃圾输入原样回退（新机型显示工程标识符优于错名）")
    void unknownFallsThrough() {
        assertEquals("iPhone99,9", IosModelNames.displayName("iPhone99,9"));
        assertEquals("iPhone", IosModelNames.displayName("iPhone"));
        assertEquals("", IosModelNames.displayName(""));
        assertNull(IosModelNames.displayName(null));
        // 前后空格容错
        assertEquals("iPhone 17e", IosModelNames.displayName(" iPhone18,5 "));
    }

    @Test
    @DisplayName("基本提取：kind:text 的 text 值")
    void extractsPlainText() {
        String json = "{\"kind\":\"text\",\"text\":\"接着 1 台\\n→ 正在控制 iPhone12,1 iOS 27.2.1,00008030-0009711E3EF8802E\"}";
        String text = IosDeviceEnumerator.extractJsonText(json);
        assertTrue(text.contains("接着 1 台"));
        assertTrue(text.contains("00008030-0009711E3EF8802E"), "换行转义后设备行完整");
    }

    @Test
    @DisplayName("转义处理：n / 引号 / 反斜杠 / unicode")
    void handlesEscapes() {
        String json = "{\"text\":\"a\\nb\\\"c\\\\d\\u4e2d\"}";
        assertEquals("a\nb\"c\\d中", IosDeviceEnumerator.extractJsonText(json));
    }

    @Test
    @DisplayName("错误响应（kind:error 无 text 字段）返回 null 触发 CLI 降级")
    void errorResponseReturnsNull() {
        assertNull(IosDeviceEnumerator.extractJsonText("{\"kind\":\"error\",\"message\":\"忙\"}"));
        assertNull(IosDeviceEnumerator.extractJsonText(""));
        assertNull(IosDeviceEnumerator.extractJsonText(null));
    }

    @Test
    @DisplayName("text 之后的其他字段不吞进内容（引号截断）")
    void stopsAtClosingQuote() {
        String json = "{\"kind\":\"image\",\"jpeg_base64\":\"xx\",\"text\":\"截屏标题\",\"geometry\":{\"width\":414}}";
        assertEquals("截屏标题", IosDeviceEnumerator.extractJsonText(json));
    }
}
