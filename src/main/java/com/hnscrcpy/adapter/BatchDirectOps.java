package com.hnscrcpy.adapter;

import com.hnscrcpy.adapter.android.AdbLocator;
import com.hnscrcpy.adapter.harmony.HdcLocator;
import com.hnscrcpy.util.ProcessRunner;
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
 * <li>鸿蒙：{@code uitest uiInput keyEvent Back|Home}（音量键 uitest 不支持 →
 *     {@code uinput -K -d <code> -u <code>}）+ {@code snapshot_display → file recv}</li>
 * <li>鸿蒙「最近任务」未投屏无注入通道（uitest keyEvent 不接受该键名）→ 明确报错</li>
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
    public enum Action { BACK, HOME, RECENTS, VOLUME_UP, VOLUME_DOWN, SCREENSHOT }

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

    /** 异步执行（hdc/adb 阻塞子进程，绝不占 FX/会话线程）。 */
    public static void executeAsync(Platform platform, String serial, Action action,
                                    ResultCallback cb) {
        POOL.execute(() -> {
            String msg;
            try {
                msg = execute(platform, serial, action);
            } catch (Exception e) {
                log.warn("batch direct {} {} failed: {}", serial, action, e.toString());
                msg = "执行异常: " + e.getMessage();
            }
            cb.accept(msg == null, msg == null ? "已下发" : msg);
        });
    }

    /**
     * 同步执行；返回 null = 成功，否则为失败/不支持说明。
     * 阻塞（子进程最长 20s），仅供 {@link #executeAsync} 与测试调用。
     */
    public static String execute(Platform platform, String serial, Action action) {
        if (action == Action.SCREENSHOT) {
            Path f = screenshot(platform, serial);
            return f == null ? "截图失败（详见应用日志）" : "已保存 " + f;
        }
        if (platform == Platform.ANDROID) {
            Integer code = switch (action) {
                case BACK -> 4;
                case HOME -> 3;
                case RECENTS -> 187;
                case VOLUME_UP -> 24;
                case VOLUME_DOWN -> 25;
                default -> null;
            };
            if (code == null) {
                return "不支持的动作";
            }
            ProcessRunner.Result r = ProcessRunner.run(
                    adbKeyCommand(AdbLocator.locate().toString(), serial, code),
                    20, java.util.concurrent.TimeUnit.SECONDS);
            return r.ok() ? null : "adb keyevent 失败: " + r.output().trim();
        }
        // 鸿蒙（未投屏）
        String hdc = HdcLocator.locate().toString();
        return switch (action) {
            case BACK -> runHdc(hdcKeyCommand(hdc, serial, "Back"));
            case HOME -> runHdc(hdcKeyCommand(hdc, serial, "Home"));
            case RECENTS -> "未投屏鸿蒙设备不支持最近任务（无注入通道），投屏后可用";
            case VOLUME_UP -> runHdc(hdcUinputCommand(hdc, serial, 115));
            case VOLUME_DOWN -> runHdc(hdcUinputCommand(hdc, serial, 114));
            default -> "不支持的动作";
        };
    }

    // ---- 截图（设备侧落盘 → 拉取 → 清理远端） ----

    public static Path screenshot(Platform platform, String serial) {
        try {
            Path dir = Path.of(System.getProperty("user.home"), "Pictures", "hnscrcpy");
            Files.createDirectories(dir);
            String ts = new SimpleDateFormat("yyyyMMdd-HHmmss").format(new Date());
            String tag = serial.replaceAll("[^A-Za-z0-9._-]", "-");
            if (platform == Platform.ANDROID) {
                String adb = AdbLocator.locate().toString();
                String remote = "/sdcard/Download/hnscrcpy-shot-" + tag + ".png";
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
            String remote = "/data/local/tmp/hnscrcpy-shot-" + tag + ".jpeg";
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

    private static String runHdc(List<String> command) {
        ProcessRunner.Result r = ProcessRunner.run(command, 20, java.util.concurrent.TimeUnit.SECONDS);
        // uitest/uinput 成功时输出 "No Error"/"you raised the key N"；非零退出或含 Fail/Error 才算失败
        if (r.ok() && !r.output().contains("Fail")) {
            return null;
        }
        return "命令失败: " + r.output().trim();
    }
}
