#!/usr/bin/env bash
# 构建当前平台的 jpackage 产物，产物在 target/dist/。
# 默认只生成可直接运行的 app-image（免安装）；INSTALLER=1 时额外生成安装包（dmg/exe）。
set -euo pipefail
cd "$(dirname "$0")/.."

# ============ JDK 26 定向（jpackage 版本即内嵌 runtime 版本） ============
# PATH 上残留的 jdk-17.jdk jpackage 会打出 Java 17 runtime 的包，Java 26 类
# 加载即 UnsupportedClassVersionError（2026-12-23 本地构建实测，双击无法打开）。
# 优先级：显式 JAVA_HOME（须含 jpackage）> 系统 jdk-26.jdk 硬路径。
if [ -z "${JAVA_HOME:-}" ] || [ ! -x "${JAVA_HOME}/bin/jpackage" ]; then
  JAVA_HOME="/Library/Java/JavaVirtualMachines/jdk-26.jdk/Contents/Home"
fi
[ -x "${JAVA_HOME}/bin/jpackage" ] || { echo "❌ 未找到含 jpackage 的 JDK 26"; exit 1; }
export JAVA_HOME
export PATH="$JAVA_HOME/bin:$PATH"
echo "🔧 使用 jpackage: $(command -v jpackage) ($(jpackage --version))"

APP=uniscrcpy
VER=$(mvn -q help:evaluate -Dexpression=project.version -DforceStdout)
APP_VER=${VER//-SNAPSHOT/}
JAR="target/$APP-$VER.jar"

mvn -q package -DskipTests
rm -rf target/libs
mvn -q dependency:copy-dependencies -DincludeScope=runtime -DoutputDirectory=target/libs
cp "$JAR" target/libs/
# FairPlay(playfair) JNI 库随包（AirPlay 镜像流解密依赖；本地构建产物，分发前
# 需按 native/ios-playfair/README.md 完成 GPL 许可评估）
[ -f target/native/libuniscrcpy_playfair.dylib ] && cp target/native/libuniscrcpy_playfair.dylib target/libs/ || true

OS=$(uname -s)
ARCH=$(uname -m)
case "$OS/$ARCH" in
  Darwin/arm64|Darwin/x86_64) INSTALLER_TYPE=dmg; ICON_ARG=(--icon "design/icon/uniscrcpy.icns") ;;
  Linux/*) INSTALLER_TYPE=deb; ICON_ARG=(--icon "design/icon/uniscrcpy-linux.png") ;; # 需 fakeroot/dpkg（CI ubuntu-latest 已装）
  *) echo "Windows 请使用 scripts/build-package.ps1"; exit 1 ;;
esac

rm -rf target/dist

# 1) app-image：免安装直接运行（macOS 为 uniscrcpy.app，Linux 为 uniscrcpy/）
jpackage \
  --type app-image \
  --name "$APP" \
  --app-version "$APP_VER" \
  --input target/libs \
  --main-jar "$(basename "$JAR")" \
  --main-class com.uniscrcpy.Launcher \
  --java-options "-Xmx1G" \
  --java-options "-XX:ErrorFile=/tmp/uniscrcpy_hs_err_pid%p.log" \
  "${ICON_ARG[@]}" \
  --dest target/dist

# 2) 安装包（仅 INSTALLER=1；macOS=dmg，Linux=deb）
# 注意：macOS 自带 bash 3.2，set -u 下空数组 "${EXTRA[@]}" 会报 unbound variable，用显式分支
if [ "${INSTALLER:-0}" = "1" ]; then
  if [ "$INSTALLER_TYPE" = "deb" ]; then
    jpackage \
      --type deb \
      --name "$APP" \
      --app-version "$APP_VER" \
      --input target/libs \
      --main-jar "$(basename "$JAR")" \
      --main-class com.uniscrcpy.Launcher \
      --java-options "-Xmx1G" \
  --java-options "-XX:ErrorFile=/tmp/uniscrcpy_hs_err_pid%p.log" \
      --linux-package-name "$APP" \
      "${ICON_ARG[@]}" \
      --dest target/dist
  else
    jpackage \
      --type "$INSTALLER_TYPE" \
      --name "$APP" \
      --app-version "$APP_VER" \
      --input target/libs \
      --main-jar "$(basename "$JAR")" \
      --main-class com.uniscrcpy.Launcher \
      --java-options "-Xmx1G" \
  --java-options "-XX:ErrorFile=/tmp/uniscrcpy_hs_err_pid%p.log" \
      "${ICON_ARG[@]}" \
      --dest target/dist
  fi
fi

echo "==> 产物: target/dist/"
ls -lh target/dist/
