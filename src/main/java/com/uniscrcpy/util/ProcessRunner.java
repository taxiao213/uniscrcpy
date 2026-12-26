package com.uniscrcpy.util;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/**
 * 子进程执行封装：并发消费 stdout/stderr、超时强杀、结果不可变。
 * 所有 hdc 调用都经过这里。
 *
 * @Author: taxiao
 * WeChat：他晓
 * CSDN:http://blog.csdn.net/yin13753884368/article
 * Github:https://github.com/taxiao213
 */

public final class ProcessRunner {

    private static final Logger log = LoggerFactory.getLogger(ProcessRunner.class);
    private static final ExecutorService GOBBLERS = Executors.newCachedThreadPool(r -> {
        Thread t = new Thread(r, "process-gobbler");
        t.setDaemon(true);
        return t;
    });

    private ProcessRunner() {
    }

    public record Result(int exitCode, String stdout, String stderr, boolean timedOut, long durationMs) {
        public boolean ok() {
            return exitCode == 0 && !timedOut;
        }

        /** stdout 与 stderr 的合并视图（stdout 在前）。 */
        public String output() {
            return stderr.isBlank() ? stdout : stdout + "\n" + stderr;
        }
    }

    /** 携带 stdin 数据执行（供 adb shell cat > file 之类的管道推送用）。 */
    public static Result runWithStdin(List<String> command, byte[] stdinBytes,
                                      long timeout, TimeUnit unit) {
        long start = System.currentTimeMillis();
        String cmdLine = String.join(" ", command);
        log.debug("exec(stdin {}B): {}", stdinBytes == null ? 0 : stdinBytes.length, cmdLine);
        Process process = null;
        try {
            process = new ProcessBuilder(command).start();
            Process p = process;
            Future<String> outFuture = GOBBLERS.submit(() -> readAll(p.getInputStream()));
            Future<String> errFuture = GOBBLERS.submit(() -> readAll(p.getErrorStream()));
            if (stdinBytes != null && stdinBytes.length > 0) {
                try (var os = process.getOutputStream()) {
                    os.write(stdinBytes);
                    os.flush();
                }
            } else {
                process.getOutputStream().close();
            }
            boolean finished = process.waitFor(timeout, unit);
            long duration = System.currentTimeMillis() - start;
            if (!finished) {
                process.destroyForcibly();
                log.warn("exec timeout ({} {}): {}", timeout, unit, cmdLine);
                return new Result(-1, "", "", true, duration);
            }
            String stdout = getQuietly(outFuture);
            String stderr = getQuietly(errFuture);
            return new Result(process.exitValue(), stdout, stderr, false, duration);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            if (process != null) {
                process.destroyForcibly();
            }
            return new Result(-1, "", "interrupted", true, System.currentTimeMillis() - start);
        } catch (Exception e) {
            log.warn("exec failed: {} -> {}", cmdLine, e.toString());
            return new Result(-1, "", String.valueOf(e), false, System.currentTimeMillis() - start);
        }
    }

    public static Result run(List<String> command, long timeout, TimeUnit unit) {
        return run(command, timeout, unit, null);
    }

    /**
     * 带工作目录的执行。用于 {@code hdc file recv} 这类本地相对路径需要以指定目录为 cwd 的场景
     * （hdc 会把相对本地路径解析到子进程当前目录）。其余语义与
     * {@link #run(List, long, TimeUnit)} 完全一致。
     */
    public static Result run(List<String> command, long timeout, TimeUnit unit, java.io.File workDir) {
        long start = System.currentTimeMillis();
        String cmdLine = String.join(" ", command);
        log.debug("exec{}: {}", workDir == null ? "" : "(cwd=" + workDir + ")", cmdLine);
        Process process = null;
        try {
            ProcessBuilder pb = new ProcessBuilder(command);
            if (workDir != null) {
                pb.directory(workDir);
            }
            process = pb.start();
            Process p = process;
            Future<String> outFuture = GOBBLERS.submit(() -> readAll(p.getInputStream()));
            Future<String> errFuture = GOBBLERS.submit(() -> readAll(p.getErrorStream()));
            boolean finished = process.waitFor(timeout, unit);
            long duration = System.currentTimeMillis() - start;
            if (!finished) {
                process.destroyForcibly();
                log.warn("exec timeout ({} {}): {}", timeout, unit, cmdLine);
                recordHdcFailure(command, true, "超时 " + timeout + " " + unit);
                return new Result(-1, "", "", true, duration);
            }
            String stdout = getQuietly(outFuture);
            String stderr = getQuietly(errFuture);
            return new Result(process.exitValue(), stdout, stderr, false, duration);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            if (process != null) {
                process.destroyForcibly();
            }
            return new Result(-1, "", "interrupted", true, System.currentTimeMillis() - start);
        } catch (Exception e) {
            log.warn("exec failed: {} -> {}", cmdLine, e.toString());
            recordHdcFailure(command, false, e.toString());
            return new Result(-1, "", String.valueOf(e), false, System.currentTimeMillis() - start);
        }
    }

    public static Result run(List<String> command) {
        return run(command, 30, TimeUnit.SECONDS);
    }

    /**
     * hdc 命令失败/超时记入设备诊断；命令形如 {@code hdc -t <serial> shell ...}，
     * 提取 -t 后的序列号归属设备（无 -t 的全局命令不归属）。
     */
    private static void recordHdcFailure(List<String> command, boolean timeout, String detail) {
        if (!command.isEmpty() && command.get(0).contains("hdc")) {
            String sn = serialFromCommand(command);
            if (sn != null) {
                com.uniscrcpy.diag.DiagnosticRegistry.record(sn,
                        timeout ? com.uniscrcpy.diag.DiagnosticEvent.Type.HDC_TIMEOUT
                                : com.uniscrcpy.diag.DiagnosticEvent.Type.HDC_FAILURE,
                        detail + " | " + String.join(" ", command));
            }
        }
    }

    /** 从 hdc 命令参数提取 -t 后的序列号；无则返回 null。包可见便于测试。 */
    static String serialFromCommand(List<String> command) {
        for (int i = 0; i < command.size() - 1; i++) {
            if ("-t".equals(command.get(i))) {
                return command.get(i + 1);
            }
        }
        return null;
    }

    private static String readAll(java.io.InputStream in) throws java.io.IOException {
        StringBuilder sb = new StringBuilder();
        try (BufferedReader reader = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8))) {
            String line;
            while ((line = reader.readLine()) != null) {
                sb.append(line).append('\n');
            }
        }
        return sb.toString();
    }

    private static String getQuietly(Future<String> future) {
        try {
            return future.get(5, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return "";
        } catch (ExecutionException | TimeoutException e) {
            return "";
        }
    }
}
