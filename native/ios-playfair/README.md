# ios-playfair — FairPlay ekey 解密 JNI 库

把 RTSP SETUP 请求里 72B 的 `ekey` 解成 16B `aeskey`，是 iOS 镜像视频流解密密钥链的最后一环：

```
aeskey       = playfair_decrypt(fpHandshake164, ekey72)
videoKeyBase = SHA512(aeskey ‖ ecdh_secret32)[:16]        （存在 pair-verify ECDH 时）
video key    = SHA512("AirPlayStreamKey" + streamConnectionID ‖ videoKeyBase)[:16]
video iv     = SHA512("AirPlayStreamIV"  + streamConnectionID ‖ videoKeyBase)[:16]
```

## 为什么是编译而不是移植

算法本体（`hand_garble.c` 等）是 443+ 行**刻意混淆**的无符号位运算：`uint32` 回绕、赋值时截断成
`uint8`、整型提升后的除法、指针别名。手工翻译成 Java 出错概率极高，而真机样本只有一个，错了无法定位。
因此只编译、不翻译：Java 侧通过 JNI 调用参考实现（`jni_playfair.c` 是本项目唯一的 C 代码，约 50 行）。

## 构建

```bash
UXPLAY_DIR=/path/to/UxPlay native/ios-playfair/build.sh target/native
# 运行：-Duniscrcpy.playfair.lib=$PWD/target/native/libuniscrcpy_playfair.dylib
#   或：export UNISCRCPY_PLAYFAIR_LIB=...
```

Java 入口：`com.uniscrcpy.adapter.ios.crypto.PlayfairNative.decrypt(byte[164], byte[72]) → byte[16]`。
库缺失时 `decrypt` 抛 `IllegalStateException`，`isAvailable()` 返回 false，会话其余部分不受影响。

## ⚠️ 许可评估（分发前必须决定）

| 组件 | 许可 | 说明 |
|---|---|---|
| `jni_playfair.c`（本项目） | Apache-2.0 | 仅 JNI 胶水 |
| UxPlay `lib/playfair/*` | **GPL-3.0** | 算法本体（`lib/playfair/LICENSE.md`） |

本项目主体为 Apache-2.0，且有闭源商业化计划。GPL-3.0 代码编入随 App 分发的二进制（即便作为独立
`.dylib` 动态加载）通常被认为构成衍生作品，与闭源分发冲突。可选路线：

1. **不随 App 分发**：仅用于本地研究/标定（当前用法），正式产品另行实现。
2. **寻找独立来源的实现**：确认是否有非 GPL 许可的等价实现（需自行核实，未做调查）。
3. **洁净室重实现**：以协议行为（输入/输出样本）为规格，由未接触 GPL 源码者独立实现；本仓库保存的
   真机样本（`src/test/resources/ios/`）可作为验收用例。
4. **法务评估**：就动态链接 + 随附许可文本的方式咨询专业意见。

在做出决定前，`playfair` 源码**不进入本仓库**，CI 也不构建该库。
