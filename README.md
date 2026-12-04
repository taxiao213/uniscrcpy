# uniscrcpy

[中文](README.md) · [English](README.en.md)

**安卓 · iOS · 鸿蒙 NEXT 三端统一投屏远控桌面工具**——类似 scrcpy 的体验：打开即用，
无需安装 Java / adb / hdc / 任何环境，即可将手机屏幕实时镜像到
Windows / macOS / Linux 桌面，并用键鼠远程操作。

> 曾用名 hnscrcpy（鸿蒙单端起家）。uniscrcpy v1.0.0 全新出发，三端统一。

## ✨ 特性一览

| 能力 | 🤖 Android | 🍎 iOS | 📱 鸿蒙 NEXT |
|------|:---:|:---:|:---:|
| 实时投屏 | ✅ H.264 | ✅ HEVC | ✅ H.264 |
| 触摸远控（点/按/拖/滑） | ✅ | ✅ HID 注入 | ✅ |
| Home / 音量± / 熄屏 | ✅ | ✅ | ✅ |
| 返回 / 最近任务 | ✅ | ➖ 手势替代 | ✅ |
| 键盘打字 / 中文输入 | ✅ | ✅ | ✅ 含 ASCII 快通道 |
| 剪贴板同步 | ✅ | ✅ | ✅ 设备→电脑 |
| 屏幕旋转自适应 | ✅ | ✅ | ✅ |
| 多设备同时投屏 | ✅ | ✅ | ✅ |
| 同设备多窗口 | ✅ | ❌ 设备独占 | ❌ 设备独占 |
| 音频转发 | 🎞️ | ❌ | ❌ |

- 三端设备自动发现（USB / 无线），双击即投
- 断流自动重连（指数退避 + 看门狗探活）
- 批量控制：勾选多台设备统一下发截图/按键/熄屏
- **零外部依赖**：JRE、adb、hdc、hosScrcpy、scrcpy-server 全部内置在应用包中

## 📸 软件截图

| 控制中心主界面：三端设备自动发现 | iOS 投屏（iphone-control 原生通道） |
|:---:|:---:|
| <img src="assets/images/uniscrcpy.png" width="380"> | <img src="assets/images/uniscrcpy_ios.png" width="380"> |

| Android 投屏（scrcpy 协议） | 鸿蒙 NEXT 投屏（hosScrcpy） |
|:---:|:---:|
| <img src="assets/images/uniscrcpy_android.png" width="380"> | <img src="assets/images/uniscrcpy_hn.png" width="380"> |

| 横屏投屏：窗口自动跟随旋转 | 控制中心 · 卡片视图 |
|:---:|:---:|
| <img src="assets/images/uniscrcpy_horizontal.png" width="380"> | <img src="assets/images/main.png" width="380"> |

## 🚀 快速开始（三步）

1. **下载**：到 [Releases](https://github.com/taxiao213/uniscrcpy/releases) 取对应平台安装包（macOS dmg / Windows exe / Linux deb），或免安装包解压即用
2. **插手机**：数据线直插电脑（勿经 USB hub）
   - Android：开启 USB 调试
   - 鸿蒙 NEXT：开启 USB 调试
   - iPhone：点「信任此电脑」+ 开启[开发者模式](#-ios-手机侧准备)（Windows 主机先看[前置安装](#-windows-前置环境windows-控制-iphone-必读)）
3. **双击投屏**：控制中心设备列表出现手机后，双击卡片（或选中按「投屏」）

## 💻 系统要求

**电脑（主机）**：

| 平台 | 要求 |
|------|------|
| macOS | 12+（Apple Silicon / Intel） |
| Windows | 10 / 11 x64（iPhone 控制需[前置组件](#-windows-前置环境windows-控制-iphone-必读)，本仓库已内置安装包） |
| Linux | x86_64 发行版（Ubuntu 22.04+ 实测） |

**手机（被控端）**：

| 平台 | 要求 |
|------|------|
| Android | 5.0+（API 21+），开启 USB 调试或无线调试 |
| 鸿蒙 NEXT | HarmonyOS NEXT（5.x），开发者选项开启 USB 调试 |
| iOS | iOS 17+ 建议 iOS 27（投屏 + HID 控制免签零配置）；iOS 16 及以下暂不支持 |

## 🔌 连接设备

### Android

- **USB**：开启 USB 调试 → 插线 → 手机允许调试授权 → 列表自动出现
- **无线调试**：手机开发者选项 → 无线调试 → 配对后列表自动出现

### 鸿蒙 NEXT

- **USB**：设置 → 开发者选项 → USB 调试 → 插线即现
- **无线调试**：主界面「无线连接」输入框填手机显示的 `IP:端口` 直连；或
  `~/.uniscrcpy/tools/<平台>/hdc tconn 192.168.x.x:port`

> 无线模式带宽受 WLAN 限制，高帧率场景建议优先 USB。

### 🍎 iPhone 手机侧准备

1. 数据线直插电脑，弹窗「信任此电脑」→ **信任**
2. **设置 → 隐私与安全性 → 开发者模式** → 开启并按提示重启（投屏/控制必需）
3. 投屏用的开发者镜像（DDI）**无需手工挂载**：daemon 自动处理，且 DDI 记录在
   手机上——换电脑不需要重新挂载

在 **macOS / Linux** 主机：装好即用，iPhone 插上线即出现在设备列表。

在 **Windows** 主机：需一次性安装两个苹果组件（见下节，本仓库已内置安装包）。

## 🪟 Windows 前置环境（Windows 控制 iPhone 必读）

Windows 上控制 iPhone 需要两个系统组件，**仅需安装一次**：

| 组件 | 作用 |
|------|------|
| **Apple Mobile Device Support**（AMDS x64） | iPhone USB 识别 + `Apple Mobile Device Service` 服务 |
| **VC++ 2015-2022 x64 运行库** | iPhone daemon 依赖的 MSVC 运行时（新装系统常缺失） |

本仓库 [`installer/windows/`](installer/windows/) 已内置两者官方原始安装包：
`AppleMobileDeviceSupport64.msi` · `vc_redist.x64.exe`（SHA256 见 `SHA256SUMS.txt`）。

### 方式一：一键脚本（推荐）

以**管理员身份**打开 PowerShell，进入解压目录的 `installer\windows`，执行：

```powershell
Set-ExecutionPolicy -Scope Process Bypass
.\install-prereq.ps1
```

脚本会校验安装包哈希 → 静默安装 AMDS 与 VC++ 运行库 → 检查服务状态，
结束后打印手机端后续步骤。

### 方式二：手动安装

依次双击运行（均选默认选项）：

1. `AppleMobileDeviceSupport64.msi`
2. `vc_redist.x64.exe`

### 方式三：官方源自行下载

- AMDS x64：Apple 官方 [Mobile Device Support 下载页](https://support.apple.com/zh-cn/ht204081)，或 `winget install Apple.AppleMobileDeviceSupport`
- VC++ x64：<https://aka.ms/vs/17/release/vc_redist.x64.exe>

### 验证是否就绪

```powershell
Get-Service "Apple Mobile Device Service"   # 应为 Running
```

> ⚠️ **不要**安装微软商店版 Apple Devices/iTunes 后混用——商店版会覆盖经典 AMDS 的
> 服务目录导致识别异常（上游已知问题），三选一即可。

> ℹ️ Windows 控制 iPhone 还需 iphone-control daemon（wind）运行——将由后续版本
> 整合进安装包自动拉起；当前可从 [iphone-control Releases](https://github.com/taxiao213/iphone-control/releases)
> 取 `iphone-control-wind-*-windows-x64.zip` 解压运行。

## 🖱️ 操作说明

**主界面**：顶部搜索/平台过滤 · 设备卡片（双击投屏）· 右侧「连接设备 / 投屏参数 / 批量控制 / 运行日志」面板。

**投屏窗口**：
- 左键 = 触摸（点按/长按/拖动跟手）；右键 = 返回；中键 = 主页
- 右侧悬浮工具条：截图 / 旋转 / 电源 / 音量± / 粘贴 / 返回·主页·最近任务
- 滚轮 = 滚动；快捷键（macOS ⌘ / Win·Linux Ctrl）：

| 快捷键 | 功能 | 快捷键 | 功能 |
|--------|------|--------|------|
| `⌘T` | 窗口置顶 | `⇧⌘S` | 截图（存 `~/Pictures/uniscrcpy/`） |
| `⌘R` | 旋转 | `⌘I` | 输入文本（中文/多行） |
| `⌘V` | 粘贴到手机 | `⌘⌫` | 返回 |
| `⇧⌘H` | 主页 | `⇧⌘O` | 最近任务 |
| `⇧⌘=` / `⌘-` | 音量+ / 音量− | | |

**投屏参数**：分辨率上限 / 码率 / 帧率，保存为默认，**新会话生效**（参数为设备侧
编码启动参数，投屏中修改需断开重连；iOS 除外——iOS 流参数由设备决定）。

**批量控制**：勾选多台设备（可不投屏）统一下发截图 / 返回 / 主页 / 任务 / 音量 / 熄屏；
Android 全量可用，iOS 走本机 daemon 直连（熄屏=锁屏），iPhone 无系统返回/最近任务键。

**CLI**：`uniscrcpy --serial <串号> --bit-rate 30 --fps 60`，`--no-control` 只看不控，
`--help` 查看全部。

## 🛠 技术实现方案

```
┌───────────────────────── uniscrcpy（Java + JavaFX）─────────────────────────┐
│  设备发现 → 平台适配器（三通道） → 统一解码管线(FFmpeg/avcodec) → 渲染/远控  │
└──────────────────────────────────────────────────────────────────────────────┘
   🤖 scrcpy-server.jar（adb push，H.264 + 控制协议）
   📱 hosScrcpy jar（gRPC over hdc forward，H.264 + uitest/uinput 控制）
   🍎 iphone-control daemon（CoreDevice/RemotePairing 用户态隧道，免签：
        HEVC 投屏 + HID 触摸注入；IPC 在 mac/Linux=Unix socket、
        Windows=回环 TCP，Java 侧 IpcEndpoint 统一抽象）
```

- **统一平台 SPI**：Android / iOS / 鸿蒙三套适配器实现同一组接口（视频流、控制通道、
  文本、剪贴板、能力描述），设备列表与投屏窗口零平台分支
- **解码管线**：裸流直解 avcodec 多线程 + 参数集变化自动重建 + 参考链断裂 resync
  门闩（防花屏）+ 丢帧即催关键帧
- **iOS 免签通道**：不依赖开发者签名/WDA——RemotePairing 用户态隧道 + 系统 HID 注入，
  iOS 27+ 实测；Windows 主机由 Rust 编写的 wind daemon 承担设备侧全部能力
- **投屏参数模型**：Android/鸿蒙传编码参数（max_size/码率/帧率），鸿蒙按整数分比
  scale 映射；iOS 为设备原生流（参数由手机决定，客户端仅可请求关键帧）
- **打包**：jpackage 免安装 app-image + 各平台安装包；GitHub Actions 四平台 CI，
  tag 触发自动 Release
- 技术栈：Java + JavaFX 21 + JavaCPP(FFmpeg) · 内置 adb/hdc/hosScrcpy/scrcpy-server

## ⬇️ 下载

GitHub [Releases](https://github.com/taxiao213/uniscrcpy/releases) 提供四平台产物（打 `v*` tag 由 CI 自动构建发布）：

| 平台 | 产物 |
|------|------|
| macOS Apple Silicon | `uniscrcpy-v<版本>-macOS-arm64.dmg` |
| macOS Intel | `uniscrcpy-v<版本>-macOS-x86_64.dmg` |
| Windows x64 | `uniscrcpy-v<版本>-windows-x64-setup.exe` |
| Linux x86_64 | `uniscrcpy-v<版本>-linux-x64.deb` / `.tar.gz` 免安装包 |

> macOS 首次打开如提示「未受信任的开发者」：右键应用 → 打开。
> Windows 首次运行如弹 SmartScreen：更多信息 → 仍要运行。

## 🔨 从源码构建

```bash
mvn javafx:run                 # 开发模式
mvn test                       # 单元测试（含 golden 样本解码）
./scripts/build-package.sh     # macOS/Linux 出包（target/dist/）
scripts\build-package.ps1      # Windows 出包
```

本地构建默认产出免安装 app-image；`INSTALLER=1` 额外生成安装包（dmg/exe/deb）。
构建需要 JDK 21+（应用包自带运行时，用户无需安装）。

## ❓ 常见问题

| 现象 | 处理 |
|------|------|
| 插上 iPhone 列表没反应（Windows） | 确认 AMDS 已装且服务 Running；**拔插一次数据线**触发识别；iPhone 已点「信任」 |
| iPhone 显示「开发者模式已关闭」 | 设置 → 隐私与安全性 → 开发者模式 开启并重启 |
| 鸿蒙/安卓设备不出现 | 开发者选项 → USB 调试；手机弹出的「允许调试」要勾选 |
| 投屏黑屏（锁屏后） | 锁屏是系统安全窗口，任何投屏 API 均拿不到像素——先在手机解锁，投屏自动恢复；固定工位可用「智能解锁」 |
| 画面卡顿/延迟高 | 优先 USB；降低码率档位；无线模式下确认手机与电脑同 WLAN 且信号良好 |
| macOS 提示无法验证开发者 | 右键 → 打开（未做付费签名） |

## 🔒 隐私与安全

- 全部投屏数据仅在**本机 USB/局域网**内传输，不经过任何服务器，无遥测无上报
- iPhone 控制使用本机 daemon 的用户态隧道，配对密钥保存在本机（`~/.uniscrcpy/`）
- 截图/录屏文件仅保存在本机 `~/Pictures/uniscrcpy/`

## 📄 版本与更新

- 当前版本 **v1.0.0**（三端统一首发），完整变更历史见 [CHANGELOG.md](CHANGELOG.md)
- 更新通知：关注公众号「他晓」或加交流群（见文末）

## ⚠️ 已知限制

- iOS 不支持音频转发（设备侧无采集通道）；鸿蒙不支持音频
- Android 音频默认关闭（`--audio` 参数实验性）
- iOS 设备控制为**单会话独占**（系统 HID 通道互斥），同设备多开仅 Android 支持
- iOS 投屏参数由设备决定（不可调分辨率/码率）；鸿蒙分辨率按整数分比档位近似
- 不支持 iOS 16 及以下；不支持鸿蒙模拟器
- Windows 主机 32 位系统不支持

## 📜 开源许可

uniscrcpy 自有代码以 **[Apache License 2.0](LICENSE)** 授权，`Copyright 2026 taxiao (https://github.com/taxiao213)`。

**使用与分发的几点要求**：

- **保留署名**：再分发或制作衍生品时，必须保留 `LICENSE` 与 [THIRD-PARTY-NOTICES.md](THIRD-PARTY-NOTICES.md) 的原文及作者署名；不得以「uniscrcpy 作者/官方」名义为衍生品背书（Apache-2.0 不授予商标使用权）
- **免责**：本软件按「现状」提供，不承诺可用性或不间断运行；使用投屏与远控功能产生的一切后果由使用者自行承担
- **内置华为组件（重要）**：本工具内置的 `hosScrcpy` jar 与 `hdc` 二进制版权归 **华为** 所有，**不在本项目 Apache-2.0 授权范围内**，未获华为再分发授权。本项目仅供**个人学习与研究**，**禁止商用**；如需商业用途，请自行向华为获取授权。如权利人认为分发方式不当，请联系作者，将立即移除
- **内置苹果组件说明**：`installer/windows/` 内 AMDS 安装包为 Apple 官方原始包的**搬运备份**，版权归 Apple 所有，仅供用户从本仓库便捷获取；建议优先使用 Apple 官方渠道

第三方依赖（FFmpeg、JavaFX 等）的许可信息详见 [THIRD-PARTY-NOTICES.md](THIRD-PARTY-NOTICES.md)。

## 👤 作者与联系

| 渠道 | 信息 |
|------|------|
| **作者** | taxiao |
| **微信公众号** | 他晓 |
| **GitHub** | <https://github.com/taxiao213> |
| **邮箱** | yin13753884368@163.com |

> 💬 **客户交流群**：扫码直接进群，问题反馈 / 使用交流 / 更新通知；如二维码已过期，可添加个人微信回复「**他晓**」拉你进群。

| 微信公众号「他晓」 | 客户交流群（扫码进群） | 个人微信 | 请作者喝咖啡 |
|:---:|:---:|:---:|:---:|
| <img src="assets/images/qrcode_gzh.jpg" width="200"> | <img src="assets/images/qrcode_group.jpg" width="200"> | <img src="assets/images/qrcode_wechat.png" width="200"> | <img src="assets/images/qrcode_ds.jpg" width="200"> |
