package com.uniscrcpy.adapter.harmony;

import com.uniscrcpy.adapter.FrameSink;
import com.uniscrcpy.adapter.VideoConfig;

import com.uniscrcpy.core.session.SessionException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.lang.reflect.Constructor;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.ConcurrentHashMap;

/**
 * hosScrcpy jar 的反射桥。jar 无再分发授权、且自带 grpc/netty/protobuf
 * （与外部依赖冲突，见 docs/HOS_SCRCPY_PROTOCOL.md），因此：
 * - 编译期零依赖，运行期通过 URLClassLoader 加载（按 jar 文件特征缓存复用，降低启动耗时）；
 * - 父加载器为系统类加载器（本应用不含 grpc/netty/protobuf，委托落空后由 jar 自带实现加载）；
 * - ScreenCapCallback 接口用动态代理实现。
 *
 * @Author: taxiao
 * WeChat：他晓
 * CSDN:http://blog.csdn.net/yin13753884368/article
 * Github:https://github.com/taxiao213
 */

public final class HosScrcpyBridge implements AutoCloseable {

    private static final Logger log = LoggerFactory.getLogger(HosScrcpyBridge.class);
    private static final String PKG = "com.huawei.hosscrcpy.api.";
    private static final ConcurrentHashMap<JarKey, JarHandles> JAR_CACHE = new ConcurrentHashMap<>();

    private record JarKey(Path path, long size, long lastModifiedMs) {
    }

    private record JarHandles(
            URLClassLoader loader,
            Constructor<?> configCtor,
            Method setHdcPath,
            Method setFrameRate,
            Method setBitRate,
            Method setIFrameInterval,
            Method setScale,
            Constructor<?> deviceCtor,
            Class<?> cbClass,
            Method startCaptureScreen,
            Method stopCaptureScreen,
            Method requestIDRFrame,
            Method executeShellCommand) {
    }

    private final JarHandles handles;
    private final Object device;

    private HosScrcpyBridge(JarHandles handles, Object device) {
        this.handles = handles;
        this.device = device;
    }

    private static JarHandles loadHandles(Path jar) throws ReflectiveOperationException, java.io.IOException {
        Path normalized = jar.toAbsolutePath().normalize();
        long size = Files.size(normalized);
        long mtime = Files.getLastModifiedTime(normalized).toMillis();
        JarKey key = new JarKey(normalized, size, mtime);
        JarHandles cached = JAR_CACHE.get(key);
        if (cached != null) {
            return cached;
        }
        synchronized (JAR_CACHE) {
            cached = JAR_CACHE.get(key);
            if (cached != null) {
                return cached;
            }
            URLClassLoader loader = new URLClassLoader(
                    new URL[]{normalized.toUri().toURL()}, ClassLoader.getSystemClassLoader());
            Class<?> configClass = loader.loadClass(PKG + "HosRemoteConfig");
            Class<?> deviceClass = loader.loadClass(PKG + "HosRemoteDevice");
            Class<?> cbClass = loader.loadClass(PKG + "ScreenCapCallback");
            JarHandles created = new JarHandles(
                    loader,
                    configClass.getConstructor(String.class),
                    configClass.getMethod("setHdcPath", String.class),
                    configClass.getMethod("setFrameRate", int.class),
                    configClass.getMethod("setBitRate", int.class),
                    configClass.getMethod("setIFrameInterval", int.class),
                    configClass.getMethod("setScale", int.class),
                    deviceClass.getConstructor(configClass),
                    cbClass,
                    deviceClass.getMethod("startCaptureScreen", cbClass),
                    deviceClass.getMethod("stopCaptureScreen"),
                    deviceClass.getMethod("requestIDRFrame"),
                    deviceClass.getMethod("executeShellCommand", String.class, int.class));
            JAR_CACHE.put(key, created);
            return created;
        }
    }

    /** 打开设备桥：构造 HosRemoteConfig + HosRemoteDevice（会触发设备检查）。 */
    public static HosScrcpyBridge open(Path jar, String sn, String hdcPath, VideoConfig cfg) {
        try {
            JarHandles h = loadHandles(jar);
            Object config = h.configCtor().newInstance(sn);
            h.setHdcPath().invoke(config, hdcPath);
            h.setFrameRate().invoke(config, cfg.fps());
            h.setBitRate().invoke(config, cfg.bitRateMbps());
            h.setIFrameInterval().invoke(config, cfg.iFrameIntervalMs());
            h.setScale().invoke(config, cfg.scale());
            Object device = h.deviceCtor().newInstance(config);
            log.info("hosScrcpy bridge opened for {} (fps={}, bitrate={}Mbps)", sn, cfg.fps(), cfg.bitRateMbps());
            return new HosScrcpyBridge(h, device);
        } catch (ReflectiveOperationException | java.io.IOException e) {
            throw new SessionException("初始化 hosScrcpy 桥失败: " + e, e);
        }
    }

    /** 创建 ScreenCapCallback 动态代理。 */
    public Object newCallback(FrameSink sink) {
        InvocationHandler handler = (proxy, method, args) -> dispatch(method, args, sink);
        return Proxy.newProxyInstance(handles.loader(), new Class<?>[]{handles.cbClass()}, handler);
    }

    private static Object dispatch(Method method, Object[] args, FrameSink sink) {
        switch (method.getName()) {
            case "onReady" -> sink.onStreamReady();
            case "onData" -> {
                ByteBuffer bb = (ByteBuffer) args[0];
                byte[] data = new byte[bb.remaining()];
                bb.duplicate().get(data);
                sink.onH264Frame(data);
            }
            case "onException" -> sink.onStreamError((Throwable) args[0]);
            default -> {
                // Object 方法（toString/hashCode/equals）不转发
            }
        }
        return null;
    }

    /** 反射调用 device 的无参/有参方法。 */
    public Object invoke(String name, Class<?>[] signature, Object... args) {
        try {
            Method m = device.getClass().getMethod(name, signature);
            return m.invoke(device, args);
        } catch (ReflectiveOperationException e) {
            throw new SessionException("调用 hosScrcpy 方法失败: " + name, e);
        }
    }

    private Object invokeCached(Method method, String name, Object... args) {
        try {
            return method.invoke(device, args);
        } catch (ReflectiveOperationException e) {
            throw new SessionException("调用 hosScrcpy 方法失败: " + name, e);
        }
    }

    public void startCaptureScreen(Object callback) {
        invokeCached(handles.startCaptureScreen(), "startCaptureScreen", callback);
    }

    public void stopCaptureScreen() {
        invokeCached(handles.stopCaptureScreen(), "stopCaptureScreen");
    }

    public void requestIDRFrame() {
        invokeCached(handles.requestIDRFrame(), "requestIDRFrame");
    }

    /**
     * 桥内 shell：经设备侧投屏守护进程的既有连接执行命令，免去每次本地起 hdc
     * 子进程的开销（实测 ~130ms vs ~270ms；文本注入省得更多）。1.0.20-beta 起可用。
     * 设备侧异常经 invoke 包装为 SessionException 抛出。
     */
    public String executeShellCommand(String command, int timeoutSec) {
        Object out = invokeCached(handles.executeShellCommand(), "executeShellCommand", command, timeoutSec);
        return out == null ? "" : out.toString();
    }

    @Override
    public void close() {
        // ClassLoader 由 JAR_CACHE 跨会话复用，不能在此处关闭，否则后续投屏会失败
    }
}
