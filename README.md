  <p align="center">
    <img src="assets/images/uniscrcpy_banner.jpeg" alt="uniscrcpy banner" width="100%">
  </p>

  <p align="center">
    把 <strong>安卓 · iOS · 鸿蒙 NEXT</strong> 三端手机的实时画面投到桌面并用键鼠反向控制——
    打开即用：JRE 与全部设备侧工具链内置在安装包中，<strong>零环境配置</strong>，
    一台电脑同时驱动多台设备。
  </p>

  <p align="center">
    <a href="https://github.com/taxiao213/uniscrcpy/releases/latest"><img src="https://img.shields.io/github/v/release/taxiao213/uniscrcpy?style=flat" alt="Release"></a>
    <img src="https://img.shields.io/badge/platform-Windows%20%7C%20macOS%20%7C%20Linux-0E7490" alt="Platform">
    <a href="#-android-%E8%B7%AF-%E7%9C%9F%E6%9C%BA%E9%80%82%E9%85%8D"><img src="https://img.shields.io/badge/Android-5.0%2B-34A853?style=flat&logo=android&logoColor=white" alt="Android"></a>
    <a href="#-windows-%E5%89%8D%E7%BD%AE%E7%8E%AF%E5%A2%83windows-%E6%8E%A7%E5%88%B6-iphone-%E5%BF%85%E8%AF%BB"><img src="https://img.shields.io/badge/iOS-17%2B%20%C2%B7%2027%2B%20%E9%9B%B6%E7%AD%BE%E5%90%8D%20%E6%8E%A8%E8%8D%90-black?style=flat&logo=apple" alt="iOS"></a>
    <a href="#%E5%8A%9F%E8%83%BD"><img src="https://img.shields.io/badge/HarmonyOS%20NEXT-5.x-D6001C?style=flat" alt="HarmonyOS NEXT"></a>
    <a href="LICENSE"><img src="https://img.shields.io/github/license/taxiao213/uniscrcpy?style=flat" alt="License"></a>
    <a href="https://github.com/taxiao213/uniscrcpy/actions/workflows/build.yml"><img src="https://github.com/taxiao213/uniscrcpy/actions/workflows/build.yml/badge.svg" alt="CI"></a>
  </p>

  <p align="center">
    <a href="#-快%E8%BF%9F%E5%BC%80%E5%A7%8B"><strong>🚀 快速开始</strong></a>
    &nbsp;·&nbsp;
    <a href="#-windows-前置环境windows-控制-iphone-必读"><strong>🪟 Windows 前置</strong></a>
    &nbsp;·&nbsp;
    <a href="#-技术实现方案"><strong>🛠 技术方案</strong></a>
    &nbsp;·&nbsp;
    <a href="#%E7%94%A8%E6%88%B7%E4%BA%A4%E6%B5%81%E7%BE%A4%E4%B8%8E%E6%94%AF%E6%8C%81"><strong>💬 交流与支持</strong></a>
    &nbsp;·&nbsp;
    <a href="README.en.md">🌐 English</a>
  </p>

  <p align="center">
    <sub>曾用名 <a href="https://github.com/taxiao213/hnscrcpy">hnscrcpy</a>（鸿蒙单端起家，v1.0.x）——v1.0.0 更名 <strong>uniscrcpy</strong>，收编自研 <a href="https://github.com/taxiao213/iphone-control">iphone-control</a>（MIT fork，含 Windows 移植）为 iOS 通道，三端统一。</sub>
  </p>


## ✨ 三端能力矩阵

| 能力 | 🤖 Android | 🍎 iOS | 📱 鸿蒙 NEXT |
|------|:---:|:---:|:---:|
| 实时投屏 | ✅ H.264 | ✅ HEVC / AirPlay | ✅ H.264 |
| 触摸远控（点/按/拖/滑） | ✅ | ✅ HID 注入 | ✅ |
| Home / 音量± / 熄屏 | ✅ | ✅ | ✅ |
| 返回 / 最近任务 | ✅ | ➖ 手势替代 | ✅ |
| 键盘打字 / 中文输入 | ✅ | ✅ | ✅ 含 ASCII 快通道 |
| 剪贴板同步 | ✅ 双向 | ✅ 电脑→设备 | ✅ 电脑→设备 |
| 屏幕旋转自适应 | ✅ | ✅ | ✅ |
| 多设备同时投屏 | ✅ | ✅ | ✅ |
| 同设备多窗口 | ✅ | ❌ 设备独占 | ❌ 设备独占 |
| 音频转发 | ✅ AAC | ✅ AirPlay | ❌ |

## 📸 软件截图

| 控制中心：三端设备自动发现 | Android 投屏 + 悬浮工具条 |
|:---:|:---:|
| <img src="assets/images/main.png" width="380"> | <img src="assets/images/uniscrcpy_android.png" width="300"> |

| iOS 投屏 + 悬浮工具条 | 多设备同时投屏 |
|:---:|:---:|
| <img src="assets/images/uniscrcpy_ios.png" width="300"> | <img src="assets/images/uniscrcpy.png" width="460"> |

| 鸿蒙 NEXT 投屏（hosScrcpy） | 横屏投屏：窗口自动跟随旋转 |
|:---:|:---:|
| <img src="assets/images/uniscrcpy_hn.png" width="300"> | <img src="assets/images/uniscrcpy_horizontal.png" width="460"> |

| 自定义快捷键（按平台独立保存、拖拽排序） |
|:---:|
| <img src="assets/images/screen_android.png" width="460"> |

## 🚀 快速开始

1. **下载**：[Releases](https://github.com/taxiao213/uniscrcpy/releases/latest) 取对应平台安装包

   | 平台 | 安装包 | 免安装包（附校验） |
   |------|------|------|
   | macOS Apple Silicon | `uniscrcpy-v<版本>-macOS-arm64.dmg` | `uniscrcpy-v<版本>-macOS-arm64.tar.gz` + `.sha256` |
   | macOS Intel | `uniscrcpy-v<版本>-macOS-x86_64.dmg` | `uniscrcpy-v<版本>-macOS-x86_64.tar.gz` + `.sha256` |
   | Windows x64 | `uniscrcpy-v<版本>-windows-x64-setup.exe` | `uniscrcpy-v<版本>-windows-x64.zip` + `.sha256` |
   | Windows 前置组件（可选） | `uniscrcpy-v<版本>-windows-prereq.tar.gz` + `.sha256` | Apple 设备支持 + VC++ 运行库 + 一键脚本 |
   | Linux x86_64 | `uniscrcpy-v<版本>-linux-x64.deb` | `uniscrcpy-v<版本>-linux-x64.tar.gz` + `.sha256` |

   > **安装包**：dmg 双击拖入；setup.exe 双击安装；deb 双击或 `sudo dpkg -i`。
   > **免安装包**：解压即用，包内含 `uniscrcpy(.app)` 与 README/LICENSE 等文档——整个文件夹即应用本体，完整性校验 `shasum -a 256 -c uniscrcpy-*.sha256`。
   > macOS 首次打开提示"未受信任"：右键 → 打开；Windows SmartScreen：更多信息 → 仍要运行。
   > ⚠️ **Windows 上需要控制 iPhone**：先下载 `windows-prereq` 包解压，**管理员 PowerShell** 运行
   > 其中的 `install-prereq.ps1` 一键装好（仅一次；详见 [🪟 Windows 前置环境](#-windows-前置环境windows-控制-iphone-必读)）。
   > Android / 鸿蒙设备无需此前置，装好即用。

2. **插手机**：数据线直插电脑 USB 口（勿经 hub）

   | 手机 | 准备 |
   |------|------|
   | Android | 开发者选项 → USB 调试 |
   | 鸿蒙 NEXT | 开发者选项 → USB 调试 |
   | iPhone | 点「信任此电脑」+ 开启[开发者模式](#-iphone-手机侧准备)（Windows 主机先装[前置组件](#-windows-前置环境windows-控制-iphone-必读)） |

3. **双击投屏**：设备列表出现手机后双击即投，键鼠直接操作

## 🔌 连接设备

### Android

- **USB**：开启 USB 调试 → 插线 → 手机允许调试授权 → 列表自动出现
- **无线调试**：开发者选项开启后，设备自动出现

### 鸿蒙 NEXT

- **USB**：设置 → 开发者选项 → USB 调试 → 插线即现
- **无线**：主界面「无线连接」输入框填手机 `IP:端口` 直连；或
  `~/.uniscrcpy/tools/<平台>/hdc tconn 192.168.x.x:port`

> 无线带宽受 WLAN 限制，高帧率场景优先 USB。

### 🍎 iPhone 手机侧准备

1. 数据线直插电脑，弹窗「信任此电脑」→ **信任**
2. **设置 → 隐私与安全性 → 开发者模式** → 开启并按提示重启（投屏/控制必需）
3. 开发者镜像（DDI）**无需手工挂载**：daemon 自动处理，且 DDI 记录在手机上——换电脑免重挂

macOS / Linux 主机：装好即用。Windows 主机：需一次性前置安装（下节）。

## 🪟 Windows 前置环境（Windows 控制 iPhone 必读）

两个系统组件，**仅装一次**——已随 Release 打包发布（下载页取 `uniscrcpy-v<版本>-windows-prereq.tar.gz`，内含下方全部文件）；本仓库 [`installer/windows/`](installer/windows/) 亦存同款（SHA256 见 `SHA256SUMS.txt`）：

| 组件 | 作用 |
|------|------|
| **Apple Mobile Device Support**（AMDS x64） | iPhone USB 识别 + `Apple Mobile Device Service` 服务 |
| **VC++ 2015-2022 x64 运行库** | iPhone daemon 依赖的 MSVC 运行时 |

**方式一（推荐）**：管理员 PowerShell 进入 `installer\windows`：

```powershell
Set-ExecutionPolicy -Scope Process Bypass
.\install-prereq.ps1    # 哈希校验 → 静默安装 → 服务检查
```

**方式二**：手动依次双击 `AppleMobileDeviceSupport64.msi`、`vc_redist.x64.exe`。

**方式三**：官方源自取——[AMDS](https://support.apple.com/zh-cn/ht204081) · [VC++](https://aka.ms/vs/17/release/vc_redist.x64.exe)。

**验证**：`Get-Service "Apple Mobile Device Service"` 应为 Running；装好后**拔插一次数据线**触发识别。

> ⚠️ 勿混装微软商店版 Apple Devices/iTunes（会覆盖经典 AMDS 目录，上游已知问题）。
> ℹ️ iPhone 控制由随包内置的 iphone-control daemon（wind）**自动运行**，无需手动下载或启动。

## 🖱️ 操作说明

**投屏窗**：左键=触摸（跟手）· 右键=返回 · 中键=主页 · 滚轮=滚动 · 右侧悬浮工具条（置顶/截图/旋转/电源/音量/粘贴/输入文本/导航键，支持通过菜单「自定义快捷键」按平台增删、拖拽排序并多窗口实时同步）。

**快捷键**（macOS ⌘ / Win·Linux Ctrl）：

| 键 | 功能 | 键 | 功能 |
|----|------|----|------|
| `⌘T` | 窗口置顶 | `⇧⌘S` | 截图（`~/Pictures/uniscrcpy/`） |
| `⌘R` | 旋转 | `⌘I` | 输入文本（中文/多行） |
| `⌘V` | 粘贴到手机 | `⌘⌫` | 返回 |
| `⇧⌘H` | 主页 | `⇧⌘O` | 最近任务 |
| `⇧⌘=` / `⌘-` | 音量± | | |

**投屏参数**：分辨率/码率/帧率**新会话生效**（设备侧编码启动参数，改后需断开重连；iOS 流参数由设备决定）。

**批量控制**：勾选多台（可不投屏）统一下发 截图/返回/主页/任务/音量/熄屏；Android 全量，iOS 走 daemon 直连（熄屏=锁屏，无系统返回/任务键故置灰）。

**CLI**：`uniscrcpy --serial <串号> --bit-rate 30 --fps 60` · `--no-control` 只看不控 · `--help` 全部。

## 🛠 技术实现方案

```
┌───────────────────────── uniscrcpy（Java + JavaFX）─────────────────────────┐
│  设备发现 → 平台适配器（三通道） → 统一解码管线(FFmpeg/avcodec) → 渲染/远控  │
└──────────────────────────────────────────────────────────────────────────────┘
   🤖 scrcpy-server.jar（adb push，H.264 + scrcpy 控制协议）
   📱 hosScrcpy jar（gRPC over hdc forward，H.264 + uitest/uinput 控制）
   🍎 iphone-control daemon（CoreDevice/RemotePairing 用户态隧道，免签：
        HEVC 投屏 + HID 触摸注入；IPC mac/Linux=Unix socket、
        Windows=回环 TCP，Java 侧 IpcEndpoint 统一抽象）
```

- **统一平台 SPI**：三套适配器实现同一组接口（视频/控制/文本/剪贴板/能力），UI 与会话层零平台分支
- **解码管线**：裸流 avcodec 多线程直解 · 参数集变化重建 · 参考链断裂 resync 门闩（防花屏）· 丢帧即催关键帧
- **iOS 免签通道**：RemotePairing 用户态隧道 + 系统 HID 注入（iOS 27+ 实测零配置）；Windows 主机由 Rust wind daemon 承担设备侧全部能力
- **参数模型**：Android/鸿蒙传编码参数（max_size/码率/帧率，鸿蒙整数分比映射）；iOS 为设备原生流（客户端仅可请求关键帧）
- **零依赖分发**：JRE/adb/hdc/go-ios/iphone-control/hosScrcpy/scrcpy-server 全部按目标平台过滤打进各安装包（构建资源随仓库走，来源哈希见 `src/main/resources/iphone-control/PROVENANCE.md`）
- **CI/CD**：GitHub Actions 四平台矩阵，tag 触发自动 Release，正文=`docs/RELEASE_NOTES_v<版本>.md`（命名规则固定）
- 技术栈：Java + JavaFX 21 + JavaCPP(FFmpeg)

## ❓ 常见问题

| 现象 | 处理 |
|------|------|
| iPhone 没出现（Windows） | AMDS 服务 Running？→ **拔插一次线** → 手机已「信任」？ |
| iPhone 提示开发者模式关闭 | 设置 → 隐私与安全性 → 开发者模式，开启并重启 |
| 安卓/鸿蒙没出现 | USB 调试开了？手机上「允许调试」授权弹框点了吗 |
| Windows 安装报"另一个版本已安装" | 同版本重装需先在 设置→应用 卸载旧版；升级到更高版本则自动替换 |
| 投屏黑屏 | 多为手机**锁屏**（系统安全机制）——解锁即恢复 |
| 卡顿 | 优先 USB；调低码率；无线需同 WLAN |
| macOS 打不开 | 右键 → 打开（未做付费公证） |

## 🔒 隐私与安全

- 投屏数据仅走**本机 USB / 局域网**：无服务器中转、无遥测、无上报
- 配对密钥仅存本机 `~/.uniscrcpy/`；截图/录屏仅存本机 `~/Pictures/uniscrcpy/`

## 🧭 路线

- [ ] 设备农场（多机分组管理、批量装机、批量截图）
- [ ] 投屏内嵌 AI Agent（自然语言驱动手机）
- [ ] Windows 收尾：daemon 开机自启与设备事件感知（随包分发 + 自动拉起已于 v1.0.0 完成）
- [ ] 三端能力对齐：iOS 文件传输、三端音频转发、剪贴板双向、远程镜像与镜像流分发

## ⚠️ 已知限制

- AirPlay 投屏模式支持音频转发（AAC-ELD / AAC-LC / ALAC / PCM）；Android 支持 AAC 音频；鸿蒙暂不支持音频
- iOS 与鸿蒙剪贴板当前仅支持**电脑 → 设备**单向输入/粘贴（受系统限制无法经 USB 读取手机剪贴板）；Android 支持双向同步
- iOS 投屏参数由设备决定（分辨率/码率/帧率不可调）；iOS 16 及以下请使用 AirPlay 屏幕镜像投屏
- iOS/鸿蒙设备控制单会话独占，同设备多窗口仅 Android
- 鸿蒙分辨率按整数分比档位近似（非精确封顶）
- 不支持鸿蒙模拟器、32 位 Windows

## 📄 版本与更新

当前版本 **v1.0.3**（完整更新说明见 [docs/RELEASE_NOTES_v1.0.3.md](docs/RELEASE_NOTES_v1.0.3.md)），完整历史见 [CHANGELOG.md](CHANGELOG.md)。
从 hnscrcpy 迁移：独立程序不共存——卸载旧版，数据目录全新（`~/.uniscrcpy`，不迁移旧配置）。

## 📜 开源许可

uniscrcpy 自有代码以 **[Apache License 2.0](LICENSE)** 授权，`Copyright 2026 taxiao (https://github.com/taxiao213)`。

- **保留署名**：再分发/衍生品须保留 `LICENSE` 与 [THIRD-PARTY-NOTICES.md](THIRD-PARTY-NOTICES.md) 原文及署名；不得以「uniscrcpy 官方」名义背书
- **免责**：按「现状」提供；投屏与远控的一切后果使用者自担
- **内置华为组件**：`hosScrcpy` jar 与 `hdc` 版权归华为，不在 Apache-2.0 范围内，未获再分发授权；本项目仅供个人学习研究，**禁止商用**。如权利人认为不当，联系作者立即移除
- **内置 Apple 安装包**：`installer/windows/` 中 AMDS 为 Apple 官方原始包搬运，版权 Apple——建议优先官方渠道

第三方依赖（FFmpeg/JavaFX/iphone-control/go-ios 等）见 [THIRD-PARTY-NOTICES.md](THIRD-PARTY-NOTICES.md)。

## 👤 作者

taxiao · 微信公众号 **他晓** · GitHub <https://github.com/taxiao213> · 邮箱 yin13753884368@163.com

## 用户交流群与支持

- **微信群**：关注公众号后回复「**他晓**」获取入群方式

| <img src="assets/images/qrcode_gzh.jpg" width="170"><br>**公众号「他晓」** | <img src="assets/images/qrcode_group.jpg" width="170"><br>**用户群** | <img src="assets/images/qrcode_wechat.png" width="170"><br>**作者微信** | <img src="assets/images/qrcode_ds.jpg" width="170"><br>**赞助支持** |
| :---: | :---: | :---: | :---: |

> 公众号同步更新日志与使用技巧。项目采用 **Apache License 2.0** 开源，欢迎基于源码定制与二次开发（请保留署名，商用授权另议）。
