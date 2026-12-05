package com.uniscrcpy.adapter;

import com.uniscrcpy.adapter.android.AdbLocator;
import com.uniscrcpy.adapter.harmony.HdcLocator;
import com.uniscrcpy.util.ProcessRunner;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.nio.file.Files;
import java.nio.file.Path;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * 未投屏设备的批量直连命令通道（无需投屏会话；2026-11-25 nova/70X 真机实测）：
 * <ul>
 * <li>Android：{@code adb shell input keyevent <code>} + {@code screencap -p /sdcard → pull}</li>
 * <li>鸿蒙：{@code uitest uiInput keyEvent Back|Home} + OHOS uinput 键码
 *     （音量 16/17、最近任务 2720=KEYCODE_APPSELECT，见 docs/HOS_SCRCPY_PROTOCOL.md §5）
 *     + {@code snapshot_display → file recv}</li>
 * <li>键码体系教训：OHOS uinput 用自家键码（16/17/2720），Linux 标准 115/114/187
 *     "you raised the key" 回显成功但按的是别的键（2026-11-25 真机实证）</li>
 * </ul>
 * 执行走独立守护线程池（hdc/adb 子进程数百毫秒级），结果经回调回 FX 日志。
 *
 * @Author: taxiao
 * WeChat：他晓
 * Github: https://github.com/taxiao213
 */
public final class BatchDirectOps {

    private static final Logger log = LoggerFactory.getLogger(BatchDirectOps.class);

    /** 批量动作（与会话控制通道的动作集对应）。 */
    public enum Action { BACK, HOME, RECENTS, VOLUME_UP, VOLUME_DOWN, SCREENSHOT,
        /** 熄屏（未投屏=电源键切换；投屏会话=SET_DISPLAY_POWER 语义熄屏）。 */
        SCREEN_OFF,
        /** 横屏旋转（仅投屏会话：未投屏无注入通道）。 */
        ROTATE_HORIZONTAL,
        /** 竖屏旋转（仅投屏会话）。 */
        ROTATE_VERTICAL }

    /**
     * 未投屏支持矩阵（2026-11-25 nova 真机实测定格）：双平台全支持。
     * 鸿蒙按键 = uitest keyEvent（Back/Home/Power）+ OHOS uinput 键码（音量 16/17、
     * 最近任务 2720 实测打开多任务）。UI 的按钮备注/置灰据此渲染。
     * 例外：旋转语义绑定投屏窗口（force-landscape），未投屏无通道 → 双平台不支持。
     */
    public static boolean supportsIdle(Platform platform, Action action) {
        if (action == Action.ROTATE_HORIZONTAL || action == Action.ROTATE_VERTICAL) {
            return false;
        }
        // iOS：daemon press_button 枚举只有 home/volume_up/volume_down/lock——
        // 返回/最近任务无系统按键通道（手势仅存在于投屏窗口内），未投屏置灰
        if (platform == Platform.IOS) {
            return action != Action.BACK && action != Action.RECENTS;
        }
        return true;
    }

    private static final ExecutorService POOL = Executors.newCachedThreadPool(r -> {
        Thread t = new Thread(r, "batch-direct");
        t.setDaemon(true);
        return t;
    });

    private BatchDirectOps() {
    }

    public interface ResultCallback {
        void accept(boolean ok, String message);
    }

    /** 直连执行结果：ok + 人读消息（截图成功也返回非 null 消息，禁止 null 哨兵）。 */
    public record DirectResult(boolean ok, String message) {
        static DirectResult ok(String message) {
            return new DirectResult(true, message);
        }

        static DirectResult fail(String message) {
            return new DirectResult(false, message);
        }
    }

    /** 异步执行（hdc/adb 阻塞子进程，绝不占 FX/会话线程）。 */
    public static void executeAsync(Platform platform, String serial, Action action,
                                    ResultCallback cb) {
        POOL.execute(() -> {
            DirectResult r;
            try {
                r = execute(platform, serial, action);
            } catch (Exception e) {
                log.warn("batch direct {} {} failed: {}", serial, action, e.toString());
                r = DirectResult.fail("执行异常: " + e.getMessage());
            }
            cb.accept(r.ok(), r.message());
        });
    }

    /**
     * 同步执行。阻塞（子进程最长 20s），仅供 {@link #executeAsync} 与测试调用。
     */
    public static DirectResult execute(Platform platform, String serial, Action action) {
        if (action == Action.SCREENSHOT) {
            Path f = screenshot(platform, serial);
            return f == null ? DirectResult.fail("截图失败（详见应用日志）")
                    : DirectResult.ok("已保存 " + f);
        }
        if (platform == Platform.IOS) {
            // iPhone 未投屏批量：daemon ctl.sock press_button（daemon 常驻，无需会话）。
            // 2026-12-04 修复：此前 iOS 无任何分支，fall through 进鸿蒙 hdc 分支全军覆没。
            String button = iosButton(action);
            if (button == null) {
                return DirectResult.fail(action == Action.BACK || action == Action.RECENTS
                        ? "iPhone 无系统返回/最近任务键（投屏窗内手势可用）" : "不支持的动作");
            }
            try {
                String resp = com.uniscrcpy.adapter.ios.IpcHttpControl.directSendRaw(
                        "{\"op\":\"press_button\",\"button\":\"" + button + "\"}");
                if (resp == null || resp.isBlank()) {
                    return DirectResult.fail("daemon 无应答（iphone-control 未运行？）");
                }
                if (resp.contains("\"kind\":\"error\"")) {
                    return DirectResult.fail("daemon: " + extractField(resp, "message"));
                }
                String text = extractField(resp, "text");
                return DirectResult.ok(text.isEmpty() ? "已下发" : text);
            } catch (Exception e) {
                return DirectResult.fail("连不上 daemon（ctl.sock）: " + e.getMessage());
            }
        }
        if (platform == Platform.ANDROID) {
            Integer code = switch (action) {
                case BACK -> 4;
                case HOME -> 3;
                case RECENTS -> 187;
                case VOLUME_UP -> 24;
                case VOLUME_DOWN -> 25;
                case SCREEN_OFF -> 26;
                default -> null;
            };
            if (code == null) {
                return DirectResult.fail(action == Action.ROTATE_HORIZONTAL
                        || action == Action.ROTATE_VERTICAL
                        ? "未投屏设备无旋转通道，投屏后可用" : "不支持的动作");
            }
            ProcessRunner.Result r = ProcessRunner.run(
                    adbKeyCommand(AdbLocator.locate().toString(), serial, code),
                    20, java.util.concurrent.TimeUnit.SECONDS);
            return r.ok() ? DirectResult.ok("已下发")
                    : DirectResult.fail("adb keyevent 失败: " + r.output().trim());
        }
        // 鸿蒙（未投屏）
        String hdc = HdcLocator.locate().toString();
        return switch (action) {
            case BACK -> runHdc(hdcKeyCommand(hdc, serial, "Back"));
            case HOME -> runHdc(hdcKeyCommand(hdc, serial, "Home"));
            case RECENTS -> runHdc(hdcUinputCommand(hdc, serial, 2720));
            case VOLUME_UP -> runHdc(hdcUinputCommand(hdc, serial, 16));
            case VOLUME_DOWN -> runHdc(hdcUinputCommand(hdc, serial, 17));
            case SCREEN_OFF -> runHdc(hdcUinputCommand(hdc, serial, 18));
            default -> DirectResult.fail("不支持的动作");
        };
    }

    // ---- 截图（设备侧落盘 → 拉取 → 清理远端） ----

    public static Path screenshot(Platform platform, String serial) {
        try {
            Path dir = Path.of(System.getProperty("user.home"), "Pictures", "uniscrcpy");
            Files.createDirectories(dir);
            String ts = new SimpleDateFormat("yyyyMMdd-HHmmss").format(new Date());
            String tag = serial.replaceAll("[^A-Za-z0-9._-]", "-");
            if (platform == Platform.IOS) {
                // daemon screenshot op：原生分辨率 JPEG（无 adb/hdc 落盘拉取环节）。
                // 锁屏时 daemon 拒截（error），如实上抛文案。
                byte[] jpeg = com.uniscrcpy.adapter.ios.IpcHttpControl.directScreenshotJpeg();
                if (jpeg == null) {
                    log.warn("ios batch screenshot null (daemon down or screen locked): {}", serial);
                    return null;
                }
                Path local = dir.resolve("screenshot-" + tag + "-" + ts + ".png");
                var img = javax.imageio.ImageIO.read(new java.io.ByteArrayInputStream(jpeg));
                if (img == null) {
                    log.warn("ios batch screenshot jpeg decode failed: {} ({}B)", serial, jpeg.length);
                    return null;
                }
                javax.imageio.ImageIO.write(img, "png", local.toFile());
                log.info("ios batch screenshot saved: {}", local);
                return local;
            }
            if (platform == Platform.ANDROID) {
                String adb = AdbLocator.locate().toString();
                String remote = "/sdcard/Download/uniscrcpy-shot-" + tag + ".png";
                Path local = dir.resolve("screenshot-" + tag + "-" + ts + ".png");
                boolean ok = ProcessRunner.run(adbScreencapCommand(adb, serial, remote), 20, java.util.concurrent.TimeUnit.SECONDS).ok()
                        && ProcessRunner.run(adbPullCommand(adb, serial, remote,
                        local.toString()), 30, java.util.concurrent.TimeUnit.SECONDS).ok();
                ProcessRunner.run(List.of(adb, "-s", serial, "shell", "rm", "-f", remote), 10, java.util.concurrent.TimeUnit.SECONDS);
                if (ok && Files.exists(local)) {
                    log.info("batch direct screenshot saved: {}", local);
                    return local;
                }
                log.warn("batch direct screenshot failed: {} ({})", serial, ok);
                return null;
            }
            String hdc = HdcLocator.locate().toString();
            String remote = "/data/local/tmp/uniscrcpy-shot-" + tag + ".jpeg";
            Path local = dir.resolve("screenshot-" + tag + "-" + ts + ".jpeg");
            boolean ok = ProcessRunner.run(hdcSnapshotCommand(hdc, serial, remote), 20, java.util.concurrent.TimeUnit.SECONDS).ok()
                    && ProcessRunner.run(hdcRecvCommand(hdc, serial, remote,
                    local.toString()), 30, java.util.concurrent.TimeUnit.SECONDS).ok();
            ProcessRunner.run(List.of(hdc, "-t", serial, "shell", "rm", "-f", remote), 10, java.util.concurrent.TimeUnit.SECONDS);
            if (ok && Files.exists(local)) {
                log.info("batch direct screenshot saved: {}", local);
                return local;
            }
            log.warn("batch direct screenshot failed: {} ({})", serial, ok);
            return null;
        } catch (Exception e) {
            log.warn("batch direct screenshot error: {} : {}", serial, e.toString());
            return null;
        }
    }

    // ---- iOS 直连映射（纯函数，单测锁定） ----

    /** 动作 → daemon press_button 枚举（home/volume_up/volume_down/lock 之外无键）。 */
    public static String iosButton(Action action) {
        return switch (action) {
            case HOME -> "home";
            case VOLUME_UP -> "volume_up";
            case VOLUME_DOWN -> "volume_down";
            case SCREEN_OFF -> "lock";
            default -> null;
        };
    }

    /** 从 daemon 行 JSON 提取字符串字段（"key":"value"）；无则空串。 */
    static String extractField(String json, String key) {
        int i = json.indexOf("\"" + key + "\":\"");
        if (i < 0) {
            return "";
        }
        StringBuilder sb = new StringBuilder();
        for (int p = i + key.length() + 4; p < json.length(); p++) {
            char c = json.charAt(p);
            if (c == '"') {
                break;
            }
            if (c == '\\' && p + 1 < json.length()) {
                char n = json.charAt(++p);
                sb.append(switch (n) {
                    case 'n' -> '\n';
                    case 'r' -> '\r';
                    case 't' -> '\t';
                    case '"' -> '"';
                    case '\\' -> '\\';
                    default -> n;
                });
            } else {
                sb.append(c);
            }
        }
        return sb.toString();
    }

    // ---- 命令构造（纯函数，单测锁定 argv） ----

    public static List<String> adbKeyCommand(String adbPath, String sn, int keycode) {
        return List.of(adbPath, "-s", sn, "shell", "input", "keyevent", String.valueOf(keycode));
    }

    public static List<String> hdcKeyCommand(String hdcPath, String sn, String uitestKey) {
        return List.of(hdcPath, "-t", sn, "shell", "uitest", "uiInput", "keyEvent", uitestKey);
    }

    public static List<String> hdcUinputCommand(String hdcPath, String sn, int linuxKeycode) {
        return List.of(hdcPath, "-t", sn, "shell", "uinput", "-K", "-d", String.valueOf(linuxKeycode),
                "-u", String.valueOf(linuxKeycode));
    }

    public static List<String> adbScreencapCommand(String adbPath, String sn, String remotePath) {
        return List.of(adbPath, "-s", sn, "shell", "screencap", "-p", remotePath);
    }

    public static List<String> adbPullCommand(String adbPath, String sn, String remotePath, String local) {
        return List.of(adbPath, "-s", sn, "pull", remotePath, local);
    }

    public static List<String> hdcSnapshotCommand(String hdcPath, String sn, String remotePath) {
        return List.of(hdcPath, "-t", sn, "shell", "snapshot_display", "-f", remotePath);
    }

    public static List<String> hdcRecvCommand(String hdcPath, String sn, String remotePath, String local) {
        return List.of(hdcPath, "-t", sn, "file", "recv", remotePath, local);
    }

    private static DirectResult runHdc(List<String> command) {
        ProcessRunner.Result r = ProcessRunner.run(command, 20, java.util.concurrent.TimeUnit.SECONDS);
        // uitest/uinput 成功时输出 "No Error"/"you raised the key N"；非零退出或含 Fail/Error 才算失败
        if (r.ok() && !r.output().contains("Fail")) {
            return DirectResult.ok("已下发");
        }
        return DirectResult.fail("命令失败: " + r.output().trim());
    }
}
