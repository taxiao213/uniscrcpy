package com.uniscrcpy.adapter.ios;

import com.uniscrcpy.adapter.Platform;
import com.uniscrcpy.device.DeviceInfo;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.List;

/**
 * 内置 DDI（开发者镜像）预置：随应用分发 iOS 17+ 开发者镜像缓存，daemon「准备手机」
 * 挂载时**无需联网下载**（2026-12-07，起因=iPhone18,5 黑屏排障——镜像下载环节对网络/代理
 * 有要求，且陈旧 {@code ICTL_DDI_DIR} 覆盖曾让校验永败；预置后新机开箱即投）。
 *
 * <p>来源=doronz88/DeveloperDiskImage（fork ddi.rs 同源），两套装随包分发
 * （{@code resources/ddi/}）：iOS 26+ cryptex 五件套（~18MB）+ iOS 17-25 personalized
 * 三件套（~18MB）。缓存目录与 fork {@code ictl-protocol/paths.rs} 的 default_data_dir
 * 同源解析（mac/Linux=~/.local/share/iphone-control；Windows=%LOCALAPPDATA%\iphone-control），
 * ddi 子目录即 fork ensure_cache 的缓存。</p>
 *
 * <p>播种语义（对齐 ddi.rs）：</p>
 * <ul>
 * <li>缓存完整 → 不动（尊重 daemon 已下载的更新版本——上游随新 iOS 滚动更新单套文件）；</li>
 * <li>不完整 → **整套覆盖复制**（套装内部强一致，避免混搭新旧 BuildManifest 与载荷）；</li>
 * <li>不写 .source 戳 → daemon 认作当前下载地址（ddi.rs 对无戳缓存同语义）；</li>
 * <li>内置套装陈旧时的自愈：挂载失败 → daemon invalidate → 自行联网重下（无需应用介入）。</li>
 * </ul>
 */
public final class IpcDdiSeed {

    private static final Logger log = LoggerFactory.getLogger(IpcDdiSeed.class);

    private static final String CRYPTEX_RES = "/ddi/ios-cryptex/";
    private static final String PERSONALIZED_RES = "/ddi/ios-personalized/";
    /** iOS 26+ cryptex 五件套（fork ddi.rs FILES 同源）。 */
    static final String[] CRYPTEX_FILES = {
            "BuildManifest.plist", "Image.dmg", "Image.dmg.cryptex_info",
            "Image.dmg.root_hash", "Image.dmg.trustcache"};
    /** iOS 17-25 personalized 三件套（fork ddi.rs PERSONALIZED_FILES 同源）。 */
    static final String[] PERSONALIZED_FILES = {
            "BuildManifest.plist", "Image.dmg", "Image.dmg.trustcache"};

    private IpcDdiSeed() {
    }

    /**
     * 设备列表刷新时调用（枚举后台线程）。异步播种不阻塞枚举；同批 iOS 设备共用一份
     * 缓存，默认实例取第一个 ≥17 的版本播种一次即可（多版本设备竞争由 daemon invalidate
     * 自愈）。多设备（2026-12-07）：命名实例各有独立 data_dir——对每台已登记实例的
     * 目录同样播种（新实例首次挂载不联网）。
     */
    public static void seedForDevices(List<DeviceInfo> devices) {
        if (devices == null) {
            return;
        }
        boolean defaultSeeded = false;
        for (DeviceInfo d : devices) {
            if (d.platform() != Platform.IOS) {
                continue;
            }
            int major = majorOf(d.osVersion());
            if (major < 17) {
                continue;
            }
            if (!defaultSeeded) {
                seedAsync(major);
                defaultSeeded = true;
            }
            IpcInstances.Instance inst = IpcInstances.forUdid(d.serial());
            if (inst != null && !inst.dataDir().isBlank()) {
                seedAsyncTo(Path.of(inst.dataDir()), major);
            }
        }
    }

    private static void seedAsync(int major) {
        Thread t = new Thread(() -> seed(major), "ios-ddi-seed");
        t.setDaemon(true);
        t.start();
    }

    /** 指定 data_dir 的异步播种（命名实例目录；多设备 2026-12-07）。 */
    private static void seedAsyncTo(Path dataDir, int major) {
        Thread t = new Thread(() -> seedTo(dataDir, major), "ios-ddi-seed-instance");
        t.setDaemon(true);
        t.start();
    }

    /** 测试注入点：非 null 时替代 daemonDataDir()（生产恒 null，@AfterEach 必须清理）。 */
    static volatile Path dataDirOverride;

    /** 按 iOS 主版本把对应套装播种到 daemon 默认缓存目录；缓存完整时不做任何事。 */
    public static void seed(int major) {
        Path dir = dataDirOverride != null ? dataDirOverride : daemonDataDir();
        seedTo(dir, major);
    }

    /** 可注入数据目录的核心逻辑（测试用；包级可见）。 */
    static void seedTo(Path dataDir, int major) {
        if (major < 17) {
            return; // iOS 16- 无 cryptex/personalized DDI 流（fork legacy 上界外）
        }
        boolean legacy = major < 26;
        String[] files = legacy ? PERSONALIZED_FILES : CRYPTEX_FILES;
        String resBase = legacy ? PERSONALIZED_RES : CRYPTEX_RES;
        Path ddi = dataDir.resolve("ddi");
        if (complete(ddi, files)) {
            return;
        }
        try {
            Files.createDirectories(ddi);
            for (String f : files) {
                try (InputStream in = IpcDdiSeed.class.getResourceAsStream(resBase + f)) {
                    if (in == null) {
                        log.warn("bundled ddi resource missing: {}（跳过播种，daemon 将自行联网下载）",
                                resBase + f);
                        return;
                    }
                    Files.copy(in, ddi.resolve(f), StandardCopyOption.REPLACE_EXISTING);
                }
            }
            log.info("ddi seeded from bundled resources: {} ({})", ddi,
                    legacy ? "personalized iOS17-25" : "cryptex iOS26+");
        } catch (IOException e) {
            log.warn("ddi seed failed（daemon 将自行联网下载）: {}", e.toString());
        }
    }

    /** 缓存完整性（fork ddi.rs cache_complete 同语义：按套装文件逐一存在性判断）。 */
    static boolean complete(Path ddi, String[] files) {
        for (String f : files) {
            if (!Files.isRegularFile(ddi.resolve(f))) {
                return false;
            }
        }
        return true;
    }

    /**
     * daemon 默认数据目录（与 fork ictl-protocol paths.rs default_data_dir 同源）：
     * Windows=%LOCALAPPDATA%\iphone-control（缺省退回临时目录）；unix=
     * $XDG_DATA_HOME/iphone-control → ~/.local/share/iphone-control。
     */
    static Path daemonDataDir() {
        String os = System.getProperty("os.name", "").toLowerCase();
        if (os.contains("win")) {
            String localAppData = System.getenv("LOCALAPPDATA");
            Path base = localAppData != null && !localAppData.isBlank()
                    ? Path.of(localAppData)
                    : Path.of(System.getProperty("java.io.tmpdir"));
            return base.resolve("iphone-control");
        }
        String xdg = System.getenv("XDG_DATA_HOME");
        Path base = xdg != null && !xdg.isBlank()
                ? Path.of(xdg)
                : Path.of(System.getProperty("user.home"), ".local", "share");
        return base.resolve("iphone-control");
    }

    /** iOS 主版本号解析（"27.2.1"→27；异常=0 视为未知，不播种）。 */
    /**
     * iOS 主版本解析：委托 {@link IpcInstances#majorOf}（2026-12-08 修复：旧实现
     * parseInt 解析真机枚举格式 "iOS 27.2.1" 直接炸 → 恒 0 → 播种静默失效——
     * 测试 fixture 用裸版本串掩盖了它）。
     */
    static int majorOf(String osVersion) {
        return IpcInstances.majorOf(osVersion);
    }
}
