# uniscrcpy Windows 前置环境一键安装（需管理员 PowerShell 运行）
# 内容：Apple Mobile Device Support（AMDS，x64 MSI，官方原始包）+ VC++ 2015-2022 x64 运行库
# 用法：右键「以管理员身份运行 PowerShell」→ cd 到本目录 → .\install-prereq.ps1
$ErrorActionPreference = "Continue"
Set-Location $PSScriptRoot

$amdshi = "AppleMobileDeviceSupport64.msi"
$vcred  = "vc_redist.x64.exe"

Write-Host "== 0) 管理员检查 =="
if (-not ([Security.Principal.WindowsPrincipal][Security.Principal.WindowsIdentity]::GetCurrent()).IsInRole([Security.Principal.WindowsBuiltInRole]::Administrator)) {
    Write-Host "❌ 请以管理员身份运行本脚本（安装驱动/服务必需）" -ForegroundColor Red
    exit 1
}
Write-Host "OK 管理员权限"

Write-Host "`n== 1) SHA256 完整性校验 =="
$ok = $true
foreach ($line in (Get-Content "SHA256SUMS.txt" -Encoding ascii)) {
    $want, $name = $line.Trim() -split "\s+"
    $f = Join-Path $PSScriptRoot $name
    if (-not (Test-Path $f)) { Write-Host "缺失文件: $name" -ForegroundColor Red; $ok = $false; continue }
    $got = (Get-FileHash $f -Algorithm SHA256).Hash.ToLower()
    if ($got -eq $want) { Write-Host "OK $name" }
    else { Write-Host "❌ $name 哈希不符! got=$got" -ForegroundColor Red; $ok = $false }
}
if (-not $ok) { Write-Host "校验失败，中止安装" -ForegroundColor Red; exit 1 }

Write-Host "`n== 2) 安装 Apple Mobile Device Support (AMDS x64) =="
$svc = Get-Service "Apple Mobile Device Service" -ErrorAction SilentlyContinue
if ($svc) {
    Write-Host "已安装（$($svc.Status)），跳过 msiexec"
} else {
    $p = Start-Process msiexec -ArgumentList "/i", "`"$amdshi`"", "/qn", "/norestart" -Wait -PassThru
    if ($p.ExitCode -in 0, 3010) { Write-Host "OK AMDS 安装完成（exit=$($p.ExitCode)）" }
    else { Write-Host "❌ AMDS 安装失败 exit=$($p.ExitCode)" -ForegroundColor Red }
}

Write-Host "`n== 3) 安装 VC++ 2015-2022 x64 运行库 =="
$vs = Get-ChildItem "HKLM:\SOFTWARE\Microsoft\VisualStudio\14.0\VC\Runtimes\x64" -ErrorAction SilentlyContinue
if ($vs -and $vs.CurrentVersion) {
    Write-Host "已安装（$($vs.CurrentVersion)），跳过"
} else {
    $p = Start-Process $vcred -ArgumentList "/install", "/quiet", "/norestart" -Wait -PassThru
    if ($p.ExitCode -in 0, 3010) { Write-Host "OK VC++ 运行库完成（exit=$($p.ExitCode)）" }
    else { Write-Host "❌ VC++ 安装失败 exit=$($p.ExitCode)" -ForegroundColor Red }
}

Write-Host "`n== 4) 安装 AirPlay FairPlay 解密库 (uniscrcpy_playfair.dll) =="
$pfSrc = Join-Path $PSScriptRoot "uniscrcpy_playfair.dll"
$pfDir = Join-Path $env:USERPROFILE ".uniscrcpy\lib"
if (Test-Path $pfSrc) {
    New-Item -ItemType Directory -Force -Path $pfDir | Out-Null
    Copy-Item -Force $pfSrc (Join-Path $pfDir "uniscrcpy_playfair.dll")
    Write-Host "OK 已部署到 $pfDir\uniscrcpy_playfair.dll"
} else {
    Write-Host "跳过：当前目录未包含 uniscrcpy_playfair.dll"
}

Write-Host "`n== 5) 防火墙放行 AirPlay（UDP 5353 / TCP 7100 / uniscrcpy.exe） =="
$fwRules = @(
    @{ Name = "uniscrcpy AirPlay (TCP-In 7100)"; Protocol = "TCP"; LocalPort = 7100 },
    @{ Name = "uniscrcpy AirPlay mDNS (UDP-In 5353)"; Protocol = "UDP"; LocalPort = 5353 }
)
foreach ($r in $fwRules) {
    if (-not (Get-NetFirewallRule -DisplayName $r.Name -ErrorAction SilentlyContinue)) {
        New-NetFirewallRule -DisplayName $r.Name -Direction Inbound -Action Allow -Protocol $r.Protocol -LocalPort $r.LocalPort -Profile Any | Out-Null
        Write-Host "OK 已添加规则: $($r.Name)"
    } else {
        Write-Host "已存在规则: $($r.Name)"
    }
}
$appExe = "C:\Program Files\uniscrcpy\uniscrcpy.exe"
if ((Test-Path $appExe) -and -not (Get-NetFirewallRule -DisplayName "uniscrcpy AirPlay (App-In)" -ErrorAction SilentlyContinue)) {
    New-NetFirewallRule -DisplayName "uniscrcpy AirPlay (App-In)" -Direction Inbound -Action Allow -Program $appExe -Profile Any | Out-Null
    Write-Host "OK 已添加程序放行: $appExe"
}

Write-Host "`n== 6) 服务与验证 =="
$svc = Get-Service "Apple Mobile Device Service" -ErrorAction SilentlyContinue
if ($svc) {
    if ($svc.Status -ne "Running") { Start-Service "Apple Mobile Device Service"; Start-Sleep 3 }
    Write-Host ("Apple Mobile Device Service: " + (Get-Service "Apple Mobile Device Service").Status)
}
Write-Host "`n✅ 前置安装完成。下一步："
Write-Host "  1. 用原装/合格数据线把 iPhone 直插电脑 USB 口（勿经 hub）"
Write-Host "  2. iPhone 弹窗『信任此电脑』→ 信任（首次连接）"
Write-Host "  3. iPhone 设置 → 隐私与安全性 → 开启『开发者模式』（投屏必需）"
Write-Host "  4. 若刚装完 AMDS，请拔插一次数据线触发设备识别"
