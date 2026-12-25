package com.uniscrcpy.adapter.ios.crypto;

import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;

/**
 * FairPlay（playfair）ekey 解密——JNI 薄包装。
 *
 * <p>算法本体是 UxPlay {@code lib/playfair}（hand_garble / omg_hax / sap_hash / modified_md5），
 * 属<strong>刻意混淆的位运算</strong>，不做翻译、只编译为本地库（见
 * {@code native/ios-playfair/jni_playfair.c} 与同目录 README 的构建说明）。</p>
 *
 * <p>⚠️ 许可：该算法源码为 GPL-3.0。本类只是加载器；库文件的来源与分发方式需按项目合规决策处理，
 * 仓库不内置该源码。</p>
 *
 * <p>库查找顺序：系统属性 {@code uniscrcpy.playfair.lib} 或环境变量 {@code UNISCRCPY_PLAYFAIR_LIB}
 * （绝对路径）→
 * {@code java.library.path} 下的 {@code libuniscrcpy_playfair.dylib / .so / .dll}。</p>
 *
 * @Author: taxiao
 * Github: https://github.com/taxiao213
 */
public final class PlayfairNative {

    private static volatile boolean loaded;
    private static volatile String loadError;

    private PlayfairNative() {
    }

    /**
     * 解出 16B aeskey。
     *
     * @param keymsg164 iPhone fp-setup 第二步的 164B 握手包原文
     * @param ekey72    RTSP SETUP 请求里的 72B ekey
     * @return 16B aeskey；库未加载/参数非法抛 {@link IllegalStateException}
     */
    public static byte[] decrypt(byte[] keymsg164, byte[] ekey72) {
        if (keymsg164 == null || keymsg164.length != 164) {
            throw new IllegalArgumentException("keymsg must be 164 bytes");
        }
        if (ekey72 == null || ekey72.length != 72) {
            throw new IllegalArgumentException("ekey must be 72 bytes");
        }
        ensureLoaded();
        byte[] out = new byte[16];
        int rc = decrypt0(keymsg164, ekey72, out);
        if (rc != 0) {
            throw new IllegalStateException("playfair decrypt failed rc=" + rc);
        }
        return out;
    }

    /** 库是否可用（不可用原因见 {@link #loadError()}）。 */
    public static boolean isAvailable() {
        ensureLoaded();
        return loaded;
    }

    public static String loadError() {
        ensureLoaded();
        return loadError;
    }

    private static void ensureLoaded() {
        if (loaded || loadError != null) {
            return;
        }
        synchronized (PlayfairNative.class) {
            if (loaded || loadError != null) {
                return;
            }
            try {
                String explicit = System.getProperty("uniscrcpy.playfair.lib");
                if (explicit == null || explicit.isBlank()) {
                    explicit = System.getenv("UNISCRCPY_PLAYFAIR_LIB");
                }
                if (explicit != null && !explicit.isBlank()) {
                    System.load(Path.of(explicit).toAbsolutePath().toString());
                } else {
                    String name = System.mapLibraryName("uniscrcpy_playfair");
                    // 查找顺序：① 应用数据目录（~/.uniscrcpy/lib，与 scrcpy-server.jar
                    // 同款约定，run.sh 与打包 app 共用）→ ② 主 jar 同目录（jpackage
                    // app-image：Contents/app/，随包分发形态）→ ③ java.library.path
                    boolean found = false;
                    Path appLib = Path.of(System.getProperty("user.home"),
                            ".uniscrcpy", "lib", name);
                    Path besideJar = besideMainJar(name);
                    for (Path p : java.util.List.of(appLib, besideJar)) {
                        if (p != null && Files.isRegularFile(p)) {
                            System.load(p.toAbsolutePath().toString());
                            found = true;
                            break;
                        }
                    }
                    if (!found) {
                        for (String dir : System.getProperty("java.library.path", "").split(File.pathSeparator)) {
                            Path p = Path.of(dir, name);
                            if (Files.isRegularFile(p)) {
                                System.load(p.toAbsolutePath().toString());
                                found = true;
                                break;
                            }
                        }
                    }
                    if (!found) {
                        System.loadLibrary("uniscrcpy_playfair");
                    }
                }
                loaded = true;
            } catch (Throwable t) {
                loadError = t.toString();
            }
        }
    }

    /** 主 jar（或 classes 目录）旁的库路径——jpackage app-image 的 Contents/app/。 */
    private static Path besideMainJar(String name) {
        try {
            Path cs = Path.of(PlayfairNative.class.getProtectionDomain()
                    .getCodeSource().getLocation().toURI());
            Path dir = Files.isRegularFile(cs) ? cs.getParent() : cs;
            return dir.resolve(name);
        } catch (Exception e) {
            return null;
        }
    }

    private static native int decrypt0(byte[] keymsg164, byte[] ekey72, byte[] out16);
}
