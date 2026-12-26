#!/usr/bin/env bash
# 构建 uniscrcpy 的 FairPlay(playfair) JNI 库。
#
# ⚠️ 合规提示：playfair 算法源码来自 UxPlay（https://github.com/FDH2/UxPlay，lib/playfair/），
# 许可为 GPL-3.0。本脚本不在仓库内保存该源码，只从你本机的 UxPlay 检出目录编译。
# 是否可随闭源产品分发，请先做许可评估（见 README.md）。
#
# 用法：
#   UXPLAY_DIR=/path/to/UxPlay ./build.sh [输出目录]
# 产物：$OUT/libuniscrcpy_playfair.dylib (macOS) / .so (Linux) / .dll (mingw)
set -euo pipefail

HERE="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
UXPLAY_DIR="${UXPLAY_DIR:-/tmp/uxplay-src}"
OUT="${1:-$HERE/../build}"
PF="$UXPLAY_DIR/lib/playfair"

[ -f "$PF/playfair.c" ] || { echo "未找到 $PF/playfair.c，请设置 UXPLAY_DIR 指向 UxPlay 源码根目录" >&2; exit 1; }

# JDK 头文件：优先 JAVA_HOME，其次 javac 所在 JDK
if [ -z "${JAVA_HOME:-}" ]; then
  JH="$(/usr/libexec/java_home 2>/dev/null || true)"
  [ -z "$JH" ] && JH="$(dirname "$(dirname "$(readlink -f "$(command -v javac)")")")"
  JAVA_HOME="${JH:-}"
fi
[ -d "$JAVA_HOME/include" ] || { echo "未找到 JDK include 目录（JAVA_HOME=$JAVA_HOME）" >&2; exit 1; }

mkdir -p "$OUT"
case "$(uname -s)" in
  Darwin) LIB="$OUT/libuniscrcpy_playfair.dylib" ;;
  Linux)  LIB="$OUT/libuniscrcpy_playfair.so" ;;
  *)      LIB="$OUT/uniscrcpy_playfair.dll" ;;
esac

CC="${CC:-cc}"
"$CC" -O2 -shared -fPIC \
  -I"$JAVA_HOME/include" $( [ -d "$JAVA_HOME/include/darwin" ] && echo "-I$JAVA_HOME/include/darwin" ) \
  $( [ -d "$JAVA_HOME/include/linux" ] && echo "-I$JAVA_HOME/include/linux" ) \
  -I"$PF" \
  -o "$LIB" \
  "$HERE/jni_playfair.c" \
  "$PF/hand_garble.c" "$PF/omg_hax.c" "$PF/sap_hash.c" "$PF/modified_md5.c" "$PF/playfair.c"

echo "已生成 $LIB"
echo "运行时指定：-Duniscrcpy.playfair.lib=$LIB"
