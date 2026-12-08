package com.uniscrcpy.adapter.ios;

import com.uniscrcpy.adapter.Platform;
import com.uniscrcpy.device.DeviceInfo;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/** 多实例路由（IpcInstances）语义锁定：注册表解析、UDID 路由、实例确保流程。 */
class IpcInstancesTest {

    @TempDir
    Path registry;

    private final List<List<String>> cliCalls = new ArrayList<>();
    private String cliScript = ""; // 含 "REJECT <udid> <输出>" 时定向失败该设备

    @AfterEach
    void cleanup() {
        IpcInstances.registryDirOverride = null;
        IpcInstances.cliOverride = null;
        IpcInstances.ipcBin = null;
        IpcInstances.resetStateForTest();
    }

    private void seedRegistry(String name, String udid, String socket, String dataDir, int port) throws Exception {
        // 与 instance.rs render 同构：KEY=VALUE（值可能带引号）+ 空行 + 自有设置
        String text = """
                # Written by iphone-control instance add: one named instance.
                ICTL_SOCKET="%s"
                ICTL_DATA_DIR=%s
                IPHONE_UDID=%s
                IPHONE_CONTROL_VIEWER_PORT=%d
                IPHONE_CONTROL_INSTANCE_ID=abc123

                ICTL_IOS_BACKEND=native
                """.formatted(socket, dataDir, udid, port);
        Files.writeString(registry.resolve(name + ".env"), text);
    }

    private IpcInstances.Cli cli() {
        return cmd -> {
            cliCalls.add(cmd);
            String device = cmd.get(cmd.indexOf("--device") + 1);
            if (cliScript.contains("REJECT " + device)) {
                return new IpcInstances.Result(false, cliScript.substring(cliScript.indexOf(device)));
            }
            // 成功：模拟 instance add 写注册表
            try {
                seedRegistry(cmd.get(cmd.indexOf("add") + 1), device,
                        "/tmp/inst-" + device + "/ctl.sock", "/tmp/inst-" + device, 8202);
            } catch (Exception e) {
                throw new RuntimeException(e);
            }
            return new IpcInstances.Result(true, "已登记 " + cmd.get(cmd.indexOf("add") + 1));
        };
    }

    @Test
    @DisplayName("majorOf: 真实枚举格式（MODEL_PATTERN 带 iOS 前缀）与裸版本都能解析")
    void majorOf_parsesRealEnumFormat() {
        assertThat(IpcInstances.majorOf("iOS 27.2.1")).isEqualTo(27); // 真机枚举实锤格式
        assertThat(IpcInstances.majorOf("27.2.1")).isEqualTo(27);
        assertThat(IpcInstances.majorOf("iOS 16.7.2")).isEqualTo(16);
        assertThat(IpcInstances.majorOf("iPhone18,5 iOS 27.2.1")).isEqualTo(27);
        assertThat(IpcInstances.majorOf("")).isZero();
        assertThat(IpcInstances.majorOf(null)).isZero();
        assertThat(IpcInstances.majorOf("未知")).isZero();
    }

    // ---- 注册表解析与路由 ----

    @Test
    @DisplayName("scan: 引号/裸值混合解析，缺 UDID/socket 的文件跳过")
    void scan_parsesRegistryEnv() throws Exception {
        IpcInstances.registryDirOverride = registry;
        seedRegistry("dev-a", "00008150-TESTA", "/tmp/inst-a/ctl.sock", "/tmp/inst-a", 8201);
        Files.writeString(registry.resolve("broken.env"), "ICTL_SOCKET=/x/ctl.sock\n");
        Files.writeString(registry.resolve("notes.txt"), "ignored");

        var map = IpcInstances.scan();
        assertThat(map).hasSize(1);
        var inst = map.get("00008150-testa");
        assertThat(inst).isNotNull();
        assertThat(inst.name()).isEqualTo("dev-a");
        assertThat(inst.socket()).isEqualTo("/tmp/inst-a/ctl.sock");
        assertThat(inst.dataDir()).isEqualTo("/tmp/inst-a");
        assertThat(inst.port()).isEqualTo(8201);
    }

    @Test
    @DisplayName("endpointFor: 注册表 UDID → 实例 socket；未登记 → 默认端点")
    void endpointFor_routesByRegistry() throws Exception {
        seedRegistry("dev-a", "UDID-A", "/tmp/inst-a/ctl.sock", "/tmp/inst-a", 8201);
        IpcInstances.registryDirOverride = registry;

        assertThat(IpcInstances.endpointFor("udid-a")).isEqualTo("/tmp/inst-a/ctl.sock");
        assertThat(IpcInstances.endpointFor("UDID-A")).isEqualTo("/tmp/inst-a/ctl.sock"); // 大小写不敏感
        assertThat(IpcInstances.endpointFor("UDID-UNKNOWN")).isEqualTo(IpcEndpoint.resolve());
        assertThat(IpcInstances.endpointFor(null)).isEqualTo(IpcEndpoint.resolve());
    }

    @Test
    @DisplayName("nameFor: 大写/分隔符归一，≤32 字符，[a-z0-9] 开头（valid_name 规则）")
    void nameFor_sanitizes() {
        assertThat(IpcInstances.nameFor("00008150-000D259C1E7B401C"))
                .isEqualTo("dev-00008150-000d259c1e7b401c");
        assertThat(IpcInstances.nameFor("AB:CD:12")).isEqualTo("dev-ab-cd-12");
        assertThat(IpcInstances.nameFor("--x--")).isEqualTo("dev-x");
        assertThat(IpcInstances.nameFor("X".repeat(60))).hasSizeLessThanOrEqualTo(32).startsWith("dev-");
    }

    // ---- 实例确保（多设备触发规则） ----

    @Test
    @DisplayName("单设备在线：不触发 instance add（默认实例行为不变）")
    void ensure_singleDevice_noop() {
        IpcInstances.registryDirOverride = registry;
        IpcInstances.cliOverride = cli();
        var devices = List.of(new DeviceInfo("UDID-A", "iPhone", "27.2.1", Platform.IOS));
        IpcInstances.ensureForDevicesSync(devices);
        assertThat(cliCalls).isEmpty();
    }

    @Test
    @DisplayName("两台在线：为未登记设备跑 instance add（已登记跳过）")
    void ensure_twoDevices_addsUnregistered() throws Exception {
        seedRegistry("dev-a", "UDID-A", "/tmp/inst-a/ctl.sock", "/tmp/inst-a", 8201);
        IpcInstances.registryDirOverride = registry;
        IpcInstances.cliOverride = cli();
        // 真实枚举格式：version 带 "iOS " 前缀（MODEL_PATTERN group(2) 实锤）
        var devices = List.of(
                new DeviceInfo("UDID-A", "iPhone", "iOS 27.2.1", Platform.IOS),
                new DeviceInfo("UDID-B", "iPhone 18", "iOS 27.2.1", Platform.IOS));
        IpcInstances.ensureForDevicesSync(devices);

        assertThat(cliCalls).hasSize(1);
        var cmd = cliCalls.get(0);
        assertThat(cmd).containsSubsequence("instance", "add", "dev-udid-b", "--device", "UDID-B", "--yes");
        assertThat(cmd).contains("--socket");
        // 非我的目标不进命令
        assertThat(cmd).doesNotContain("UDID-A");
    }

    @Test
    @DisplayName("默认实例正控制某设备：该设备由默认实例服务——跳过不抢、不反复试")
    void ensure_defaultServedDevice_skipped() throws Exception {
        IpcInstances.registryDirOverride = registry;
        cliScript = "REJECT UDID-B 默认实例正在控制 UDID-B：先用 iphone-control select 让它控制另一台";
        IpcInstances.cliOverride = cli();
        var devices = List.of(
                new DeviceInfo("UDID-A", "iPhone", "iOS 27.2.1", Platform.IOS),
                new DeviceInfo("UDID-B", "iPhone 18", "iOS 27.2.1", Platform.IOS));
        IpcInstances.ensureForDevicesSync(devices); // UDID-A add 成功、UDID-B 被默认控制 → 跳过

        assertThat(cliCalls).hasSize(2); // 各试一次
        assertThat(cliCalls.stream().anyMatch(c -> c.contains("select"))).isFalse(); // 绝不折腾默认实例选择
        cliCalls.clear();
        IpcInstances.ensureForDevicesSync(devices); // 再轮询：B 已记住跳过、A 已登记 → 零 CLI
        assertThat(cliCalls).isEmpty();
    }

    @Test
    @DisplayName("登记失败（非 pinned）：降级默认端点 + 同设备退避不逐轮重试")
    void ensure_failure_backsOff() throws Exception {
        seedRegistry("dev-a", "UDID-A", "/tmp/inst-a/ctl.sock", "/tmp/inst-a", 8201);
        IpcInstances.registryDirOverride = registry;
        cliScript = "REJECT UDID-B 找不到空的端口：用 --port 指定";
        IpcInstances.cliOverride = cli();
        var devices = List.of(
                new DeviceInfo("UDID-A", "iPhone", "iOS 27.2.1", Platform.IOS),
                new DeviceInfo("UDID-B", "iPhone 18", "iOS 27.2.1", Platform.IOS));
        IpcInstances.ensureForDevicesSync(devices);
        assertThat(cliCalls).hasSize(1); // 失败即止，不折腾
        cliCalls.clear();
        IpcInstances.ensureForDevicesSync(devices);
        assertThat(cliCalls).isEmpty(); // 退避窗口内不重复跑 CLI
    }

    @Test
    @DisplayName("iOS 17 以下/非 iOS 设备不计入触发；全未达 2 台不动")
    void ensure_ignoresNonIpcDevices() {
        IpcInstances.registryDirOverride = registry;
        IpcInstances.cliOverride = cli();
        var devices = List.of(
                new DeviceInfo("UDID-OLD", "iPhone", "iOS 16.7", Platform.IOS),
                new DeviceInfo("UDID-NEW", "iPhone 18", "iOS 27.2.1", Platform.IOS),
                new DeviceInfo("SERIAL-AND", "Pixel", "15", Platform.ANDROID));
        IpcInstances.ensureForDevicesSync(devices);
        assertThat(cliCalls).isEmpty(); // 仅 1 台 ipc 可用 → 单设备规则
    }
}
