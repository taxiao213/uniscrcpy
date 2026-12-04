/*
 * uniscrcpy — FairPlay(playfair) ekey 解密的 JNI 薄包装。
 *
 * 直接链接 UxPlay 的 playfair 参考实现（hand_garble.c / omg_hax.c / sap_hash.c /
 * modified_md5.c / playfair.c，GPL-2.1+，LGPL）。这些源码是刻意混淆的位运算，
 * 不做任何"翻译"，只编译——正确性即参考实现本身。
 *
 * Java 侧：com.uniscrcpy.adapter.ios.crypto.PlayfairNative
 *   private static native int decrypt0(byte[] keymsg164, byte[] ekey72, byte[] out16)
 * （JNI 符号名 = Java_<全限定类名下划线>_decrypt0，改名需同步）
 */
#include <jni.h>
#include <string.h>
#include "playfair.h"

JNIEXPORT jint JNICALL
Java_com_uniscrcpy_adapter_ios_crypto_PlayfairNative_decrypt0(JNIEnv *env, jclass clz,
        jbyteArray jKeymsg, jbyteArray jEkey, jbyteArray jOut)
{
    (void) clz;
    if (!jKeymsg || !jEkey || !jOut) return -1;
    if ((*env)->GetArrayLength(env, jKeymsg) != 164) return -2;
    if ((*env)->GetArrayLength(env, jEkey) != 72) return -3;
    if ((*env)->GetArrayLength(env, jOut) != 16) return -4;

    jbyte *keymsg = (*env)->GetByteArrayElements(env, jKeymsg, NULL);
    jbyte *ekey   = (*env)->GetByteArrayElements(env, jEkey, NULL);
    jbyte *out    = (*env)->GetByteArrayElements(env, jOut, NULL);
    if (!keymsg || !ekey || !out) {
        if (keymsg) (*env)->ReleaseByteArrayElements(env, jKeymsg, keymsg, JNI_ABORT);
        if (ekey)   (*env)->ReleaseByteArrayElements(env, jEkey, ekey, JNI_ABORT);
        if (out)    (*env)->ReleaseByteArrayElements(env, jOut, out, JNI_ABORT);
        return -5;
    }
    unsigned char key[16];
    playfair_decrypt((unsigned char *) keymsg, (unsigned char *) ekey, key);
    memcpy(out, key, 16);
    (*env)->ReleaseByteArrayElements(env, jKeymsg, keymsg, JNI_ABORT);
    (*env)->ReleaseByteArrayElements(env, jEkey, ekey, JNI_ABORT);
    (*env)->ReleaseByteArrayElements(env, jOut, out, 0);
    memset(key, 0, sizeof(key));
    return 0;
}
