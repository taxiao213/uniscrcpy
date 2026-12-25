package com.uniscrcpy.adapter.ios.mdns;

import java.io.IOException;
import java.lang.ProcessBuilder.Redirect;
import java.util.ArrayList;
import java.util.List;

/**
 * macOS 系统 Bonjour 注册代理：经系统 dns-sd 命令行把 _airplay/_raop 服务注册进
 * mDNSResponder（注册走 Mach IPC 系统栈，查询应答由系统栈代发）。
 *
 * <p>为什么不用裸组播 socket 收发（DnsResponder）：macOS 本地网络权限（TCC）会
 * **静默拦截**未授权进程的出站组播——实测收得到 iPhone 查询、send() 无异常、
 * 但应答包出不了网，屏幕镜像列表永远不出现（2026-12-23 真机）。系统自带 AirPlay
 * 接收端走 mDNSResponder 代答所以同机可见。dns-sd 注册与系统接收端同款路径，
 * 无 TCC 约束。</p>
 *
 * <p>生命周期：dns-sd 进程存活=注册有效；{@link #close()} destroy 全部进程即注销。</p>
 *
 * @Author: taxiao
 * Github: https://github.com/taxiao213
 */
public final class BonjourRegistrar implements AutoCloseable {

    private static final String DNS_SD = "/usr/bin/dns-sd";

    private final List<Process> procs = new ArrayList<>();

    /** dns-sd 是否存在（macOS 自带；其他平台调用方应走 DnsResponder 路径）。 */
    public static boolean available() {
        return new java.io.File(DNS_SD).canExecute();
    }

    /**
     * 注册一个服务实例（进程存活期有效）。
     *
     * @param instance 实例名（_raop 需 deviceId@name 形态）
     * @param type     服务类型（如 _airplay._tcp）
     * @param port     服务端口
     * @param txt      TXT 键值列表（key=value；单键值 ≤255B，AirPlay 各字段满足）
     */
    public void register(String instance, String type, int port, List<String> txt)
            throws IOException {
        List<String> cmd = new ArrayList<>();
        cmd.add(DNS_SD);
        cmd.add("-R");
        cmd.add(instance);
        cmd.add(type);
        cmd.add("local");
        cmd.add(String.valueOf(port));
        if (txt != null) {
            cmd.addAll(txt);
        }
        // dns-sd -R 常驻输出注册状态（量极小）；丢弃输出避免管道缓冲
        Process p = new ProcessBuilder(cmd)
                .redirectOutput(Redirect.DISCARD)
                .redirectError(Redirect.DISCARD)
                .start();
        procs.add(p);
    }

    /** 注销全部注册（destroy 进程，mDNSResponder 自动撤记录）。 */
    @Override
    public void close() {
        for (Process p : procs) {
            p.destroy();
        }
        procs.clear();
    }
}
