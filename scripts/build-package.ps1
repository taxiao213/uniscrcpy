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
  # ---- MSI 升级策略定制（jpackage --resource-dir 覆盖 stock main.wix）----
  # 目标：同版本重装不再报 1638（自动卸旧装新）；降级安装弹中文提示先卸载。
  # 做法：从 JDK jmod 提取 stock main.wix → 正则替换 MajorUpgrade 元素 → --resource-dir。
  $RES_DIR = "target/jpackage-resources"
  New-Item -ItemType Directory -Force $RES_DIR | Out-Null
  # Temurin 发行布局不固定（26.0.2 x64 的 JAVA_HOME 下无 jmods 目录，CI 实测）——递归动态找
  $jmod = Get-ChildItem $env:JAVA_HOME -Recurse -Filter "jdk.jpackage.jmod" -ErrorAction SilentlyContinue |
            Select-Object -First 1 -ExpandProperty FullName
  if (-not $jmod) {
    $jmod = Get-ChildItem (Split-Path $env:JAVA_HOME -Parent) -Recurse -Filter "jdk.jpackage.jmod" -ErrorAction SilentlyContinue |
              Select-Object -First 1 -ExpandProperty FullName
  }
  if (-not $jmod) { throw "jdk.jpackage.jmod not found under/next to $env:JAVA_HOME" }
  Write-Output "jmod found: $jmod"
  $wixSrc = Join-Path $RES_DIR "main.wix"
  # jmod 是 zip 容器：.NET ZipFile 直取（不用 tar，报错可见）
  Add-Type -AssemblyName System.IO.Compression.FileSystem
  $zip = [System.IO.Compression.ZipFile]::OpenRead($jmod)
  try {
    $candidates = $zip.Entries | Where-Object { $_.FullName -match 'main\.wix$' }
    Write-Output "--- main.wix candidates in jmod: $($candidates.FullName -join ', ')"
    $entry = $candidates | Select-Object -First 1
    if (-not $entry) { throw "no main.wix entry inside $jmod" }
    [System.IO.Compression.ZipFileExtensions]::ExtractToFile($entry, $wixSrc, $true)
  } finally { $zip.Dispose() }
  if (-not (Test-Path $wixSrc)) { throw "main.wix extraction failed from $jmod" }
  (Get-Content $wixSrc -Raw) `
    -replace '<MajorUpgrade\b[^>]*/>',
      '<MajorUpgrade AllowDowngrades="no" AllowSameVersionUpgrades="yes" RemoveExistingProducts="afterInstallInitialize" DowngradeErrorMessage="检测到已安装更新版本的 $APP。请先卸载已安装版本（设置-应用 中卸载）后再运行本安装程序。(25000)" />' |
    Set-Content $wixSrc -Encoding UTF8 -NoNewline
  Remove-Item (Join-Path $RES_DIR "classes") -Recurse -Force -ErrorAction SilentlyContinue
  if (-not (Select-String -Path $wixSrc -Pattern 'AllowSameVersionUpgrades="yes"' -Quiet)) {
    throw "main.wix patch failed: MajorUpgrade element not found/replaced - template layout changed?"
  }
  Write-Output "--- patched MajorUpgrade line ---"
  Select-String -Path $wixSrc -Pattern "MajorUpgrade" | ForEach-Object { Write-Output $_.Line.Trim() }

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
