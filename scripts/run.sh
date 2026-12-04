#!/bin/bash
# uniscrcpy 启动脚本
# 用法：
#   ./scripts/run.sh                     # 启动控制中心（双击设备卡片投屏）
#   ./scripts/run.sh --serial <SN>       # 启动并自动连接指定设备（Android/鸿蒙通用）
#   ./scripts/run.sh --help              # 查看全部 CLI 参数
set -e
cd "$(dirname "$0")/.."

# ============ JDK 版本定向选择 ============
# 优先级：显式 JAVA_HOME > pom.xml 配置路径 > 系统 /usr/libexec/java_home -v 26 > PATH
resolve_java26() {
    # 1. 如果用户已显式设置 JAVA_HOME 且是 26+，直接用
    if [ -n "$JAVA_HOME" ] && [ -x "$JAVA_HOME/bin/java" ]; then
        local ver=$("$JAVA_HOME/bin/java" -version 2>&1 | head -1 | awk -F'"' '{print $2}' | cut -d. -f1)
        if [ "$ver" -ge 26 ] 2>/dev/null; then
            echo "$JAVA_HOME"
            return 0
        fi
    fi
    # 2. pom.xml 配置的硬路径
    local pom_jh="/Library/Java/JavaVirtualMachines/jdk-26.jdk/Contents/Home"
    if [ -x "$pom_jh/bin/java" ]; then
        echo "$pom_jh"
        return 0
    fi
    # 3. macOS 系统发现
    if command -v /usr/libexec/java_home >/dev/null 2>&1; then
        local found=$(/usr/libexec/java_home -v 26 2>/dev/null)
        if [ -n "$found" ] && [ -x "$found/bin/java" ]; then
            echo "$found"
            return 0
        fi
    fi
    # 4. 回退 PATH
    echo ""
}

APP_JAVA_HOME="$(resolve_java26)"
if [ -n "$APP_JAVA_HOME" ]; then
    export JAVA_HOME="$APP_JAVA_HOME"
    export PATH="$JAVA_HOME/bin:$PATH"
    echo "🔧 JAVA_HOME=$JAVA_HOME ($($JAVA_HOME/bin/java -version 2>&1 | head -1))"
else
    echo "⚠️  未找到 JDK 26，使用 PATH 中的默认 java"
fi

# 确保首次运行时 scrcpy-server.jar 就位（Android 投屏需要；鸿蒙不需要）
if [ ! -f ~/.uniscrcpy/lib/scrcpy-server.jar ] && [ ! -f "$(dirname "$0")/../src/main/resources/scrcpy-server.jar" ]; then
    echo "提示：未找到 scrcpy-server.jar（Android 投屏用，鸿蒙不受影响）"
    echo "      从 https://github.com/Genymobile/scrcpy/releases 下载 scrcpy-server-v3.3.4"
    echo "      放置到 ~/.uniscrcpy/lib/scrcpy-server.jar"
fi

if [ $# -gt 0 ]; then
    # 带参数（如 --serial）走 exec:java 直传
    mvn -q compile
    exec mvn org.codehaus.mojo:exec-maven-plugin:3.1.0:java \
        -Dexec.mainClass=com.uniscrcpy.App -Dexec.args="$*"
else
    exec mvn -q compile org.codehaus.mojo:exec-maven-plugin:3.1.0:java \
        -Dexec.mainClass=com.uniscrcpy.App
fi
