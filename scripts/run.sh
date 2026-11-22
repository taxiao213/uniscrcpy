#!/bin/bash
# hnscrcpy 启动脚本
# 用法：
#   ./scripts/run.sh                     # 启动控制中心（双击设备卡片投屏）
#   ./scripts/run.sh --serial <SN>       # 启动并自动连接指定设备（Android/鸿蒙通用）
#   ./scripts/run.sh --help              # 查看全部 CLI 参数
set -e
cd "$(dirname "$0")/.."

# 确保首次运行时 scrcpy-server.jar 就位（Android 投屏需要；鸿蒙不需要）
if [ ! -f ~/.hnscrcpy/lib/scrcpy-server.jar ] && [ ! -f "$(dirname "$0")/../src/main/resources/scrcpy-server.jar" ]; then
    echo "提示：未找到 scrcpy-server.jar（Android 投屏用，鸿蒙不受影响）"
    echo "      从 https://github.com/Genymobile/scrcpy/releases 下载 scrcpy-server-v3.3.4"
    echo "      放置到 ~/.hnscrcpy/lib/scrcpy-server.jar"
fi

if [ $# -gt 0 ]; then
    # 带参数（如 --serial）走 exec:java 直传
    mvn -q compile
    exec mvn org.codehaus.mojo:exec-maven-plugin:3.1.0:java \
        -Dexec.mainClass=com.hnscrcpy.App -Dexec.args="$*"
else
    exec mvn -q compile org.codehaus.mojo:exec-maven-plugin:3.1.0:java \
        -Dexec.mainClass=com.hnscrcpy.App
fi
