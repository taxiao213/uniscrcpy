# 构建 Windows 产物，产物在 target/dist/。
# 默认只生成可直接运行的 app-image（uniscrcpy/uniscrcpy.exe，免安装）；
# 设置环境变量 INSTALLER=1 时额外生成安装包（exe）。
$ErrorActionPreference = "Stop"
Set-Location (Join-Path $PSScriptRoot "..")

$APP = "uniscrcpy"
# 直接从 pom.xml 取版本号：PowerShell 调 mvn.cmd 的 -Dexpression 参数会被搅坏，
# 把整个 pom 当版本号吐出来（CI 实测）
$VER = (Select-Xml -Path pom.xml -XPath "/*[local-name()='project']/*[local-name()='version']").Node.InnerText.Trim()
$APP_VER = $VER -replace "-SNAPSHOT", ""
$JAR = "target/$APP-$VER.jar"

mvn -q package -DskipTests
Remove-Item -Recurse -Force target/libs -ErrorAction SilentlyContinue
mvn -q dependency:copy-dependencies -DincludeScope=runtime -DoutputDirectory=target/libs
Copy-Item $JAR target/libs/
# AirPlay FairPlay 解密库随包分发到 app/ 目录（PlayfairNative.besideMainJar 自动加载）
if (Test-Path "installer/windows/uniscrcpy_playfair.dll") {
  Copy-Item "installer/windows/uniscrcpy_playfair.dll" target/libs/
}

Remove-Item -Recurse -Force target/dist -ErrorAction SilentlyContinue

$ICON = "design/icon/uniscrcpy.ico"

# 1) app-image：免安装直接运行 target/dist/uniscrcpy/uniscrcpy.exe
jpackage `
  --type app-image `
  --name $APP `
  --app-version $APP_VER `
  --input target/libs `
  --main-jar (Split-Path $JAR -Leaf) `
  --main-class com.uniscrcpy.Launcher `
  --java-options "-Xmx1G" `
  --java-options "-XX:ErrorFile=$env:TEMP\uniscrcpy_hs_err_pid%p.log" `
  --icon $ICON `
  --dest target/dist

# 2) 安装包（仅 INSTALLER=1）
if ($env:INSTALLER -eq "1") {
  # ---- MSI 升级策略（2026-12-06 定稿）----
  # scripts/jpackage-resources/ 入库了定制版 main.wxs + MsiInstallerStrings_en.wxl
  # （源自 openjdk/jdk master 模板，补丁内容见文件头注释）：
  #   - 同版本覆盖安装自动卸旧装新（消 msiexec 1638）
  #   - 降级安装弹中文提示"请先卸载已安装版本"
  # 模板随 JDK 大版本演进需人工对照上游更新；CI 零联网，不现场取模板
  # （Temurin 26 Windows JDK 已不带 jmods，现场提取不可行——CI 实测）。
  $RES_DIR = "scripts/jpackage-resources"
  Write-Output "--- using vendored jpackage resources: $RES_DIR ---"
  Get-ChildItem $RES_DIR | ForEach-Object { Write-Output $_.Name }

  jpackage `
    --type exe `
    --name $APP `
    --app-version $APP_VER `
    --input target/libs `
    --main-jar (Split-Path $JAR -Leaf) `
    --main-class com.uniscrcpy.Launcher `
    --java-options "-Xmx1G" `
    --java-options "-XX:ErrorFile=$env:TEMP\uniscrcpy_hs_err_pid%p.log" `
    --win-menu `
    --win-shortcut `
    --icon $ICON `
    --resource-dir $RES_DIR `
    --dest target/dist
}

Write-Output "==> 产物: target/dist/"
Get-ChildItem target/dist
