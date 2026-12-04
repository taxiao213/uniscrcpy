# uniscrcpy

> 曾用名 hnscrcpy（鸿蒙单端起家）。uniscrcpy v1.0.0 全新出发：统一支持 安卓 · iOS · 鸿蒙 NEXT 三端投屏远控

安卓 · iOS · 鸿蒙 NEXT 三端统一投屏远控桌面工具 —— 类似 scrcpy 的体验：
打开即用，无需安装 Java / hdc / 任何环境，即可将设备屏幕实时镜像到
Windows / macOS / Linux 窗口，并用键鼠远程操作。

- 视频源：hosScrcpy H.264 流（gRPC over hdc forward，按屏幕变化推流）
- 解码：FFmpeg/avcodec 多线程直解（零 demuxer 延迟，环形缓冲零拷贝渲染）
- 技术栈：Java 17 + JavaFX 21 + JavaCPP(FFmpeg) + 内置 HDC
- 平台：Windows x64、macOS arm64、macOS x86_64、Linux x86_64
- **零外部依赖**：JRE、hdc（四平台）、hosScrcpy 全部内置在应用包中

## 软件截图

| 控制中心主界面：三端设备自动发现 | iOS 投屏（iphone-control 原生通道） |
|:---:|:---:|
| <img src="assets/images/uniscrcpy.png" width="380"> | <img src="assets/images/uniscrcpy_ios.png" width="380"> |

| Android 投屏（scrcpy 协议） | 鸿蒙 NEXT 投屏（hosScrcpy） |
|:---:|:---:|
| <img src="assets/images/uniscrcpy_android.png" width="380"> | <img src="assets/images/uniscrcpy_hn.png" width="380"> |

| 横屏投屏：窗口自动跟随旋转 | 控制中心 · 卡片视图 |
|:---:|:---:|
| <img src="assets/images/uniscrcpy_horizontal.png" width="380"> | <img src="assets/images/main.png" width="380"> |

## 功能

- 设备列表自动发现（USB / 无线调试真机），双击投屏，支持多台设备同时投屏
- 实时镜像（60fps 配置上限，H.264 硬编），窗口等比缩放
- 远控：左键触摸（含长按）、右键/中键鼠标事件、滚轮、拖拽
- **键盘输入**：投屏窗口聚焦后直接打字，英文/数字实时注入手机输入框；Enter/退格/方向键走 uinput
- **中文输入**：菜单「输入文本…」（⌘I）呼出文本框，完整支持中文输入法与多行编辑，回车整段注入
- **粘贴到手机**：复制电脑文本 → 点击投屏画面 → ⌘V 或工具条「粘贴到输入框」按钮，整段注入设备输入框
- 快捷键（macOS ⌘ / Win·Linux Ctrl）：`⌘T` 窗口置顶、`⇧⌘S` 截图、`⌘R` 旋转、`⌘I` 输入文本、`⌘V` 粘贴、`⇧⌘=` 音量加、`⌘-` 音量减、`⌘⌫` 返回、`⇧⌘H` 主页、`⇧⌘O` 最近任务
- 右侧悬浮工具条：截图 / 旋转 / 电源 / 音量± / 粘贴 / 返回·主页·最近任务；☰ 菜单含输入文本、置顶与关于
- 截图保存到 `~/Pictures/uniscrcpy/`
- 设备旋转自适应（横竖屏切换窗口与坐标自动跟随）
- 断流自动重连（指数退避 + 看门狗，状态栏可见重连进度）
- CLI：`--serial / --bit-rate / --fps / --no-control`（`--help` 查看全部）

## 连接设备

**USB 连接（推荐，延迟最低）**：手机开启 USB 调试后插线，设备列表自动出现，双击投屏。

**无线调试**：手机与电脑处于同一 WLAN。

**方式一（推荐）：界面内直接连接** — 主界面码率/帧率下方的「无线连接」输入框填入手机显示的 `IP:端口`，点「连接」（或按回车）；连接成功后设备列表自动出现，地址会记住供下次使用。不再使用时点「断开」即可（`hdc tconn <IP:端口> -remove`），列表即时刷新。

**方式二：命令行连接**：

1. 手机：设置 → WLAN / 更多连接 → **无线调试**，开启后记下页面显示的 `IP:端口`
2. 电脑执行（uniscrcpy 内置 hdc，位于 `~/.uniscrcpy/tools/<平台>/hdc`，或使用系统 hdc）：

   ```bash
   hdc tconn 192.168.x.x:port     # 端口以手机无线调试页显示为准
   ```

3. 设备列表出现该设备（串号即 `IP:端口` 格式），双击投屏；CLI `--serial` 同样使用该串号：

   ```bash
   uniscrcpy --serial 192.168.x.x:port
   ```

> 无线模式带宽受 WLAN 限制，高帧率场景建议优先 USB。

## Windows 前置环境（首次 iPhone 控制必读）

Windows 上控制 iPhone 需要两个系统组件，**仅需安装一次**：

| 组件 | 作用 |
|------|------|
| **Apple Mobile Device Support**（AMDS x64） | iPhone USB 识别 + `Apple Mobile Device Service` 服务，daemon 通过它发现并连接手机 |
| **VC++ 2015-2022 x64 运行库** | daemon 可执行文件依赖的 MSVC 运行时（新装系统常缺失） |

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

- AMDS x64：Apple 官方支持文档 [Mobile Device Support 下载页](https://support.apple.com/zh-cn/ht204081)
  （Windows 版随 iTunes for Windows / Apple Devices 附带，亦可用 winget：`winget install Apple.AppleMobileDeviceSupport`）
- VC++ x64：<https://aka.ms/vs/17/release/vc_redist.x64.exe>

### 装完驱动后（手机侧，共三步）

1. 数据线**直插**电脑 USB 口（不要用 hub），iPhone 弹「信任此电脑」→ 信任
2. iPhone **设置 → 隐私与安全性 → 开发者模式** → 开启并重启（投屏/控制必需）
3. 若驱动刚装好时手机已插着：**拔下重插一次**，触发服务识别设备

### 验证是否就绪

```powershell
Get-Service "Apple Mobile Device Service"   # 应为 Running
```

或直接在 uniscrcpy 控制中心看设备列表是否出现 iPhone。

> ⚠️ **不要**安装微软商店版 Apple Devices/iTunes 后混用——商店版会覆盖经典 AMDS 的
> 服务目录导致识别异常（上游已知问题），三选一即可。
> 开发者镜像（DDI）无需手工挂载：daemon 会自动处理，且 DDI 记录在手机上，
> 换电脑不需要重新挂载。

## 下载

GitHub [Releases](https://github.com/taxiao213/uniscrcpy/releases) 提供四平台安装包
（打 `v*` tag 由 CI 自动构建发布）：

| 平台 | 产物 |
|------|------|
| macOS Apple Silicon | `uniscrcpy-v<版本>-macOS-arm64.dmg` |
| macOS Intel | `uniscrcpy-v<版本>-macOS-x86_64.dmg` |
| Windows x64 | `uniscrcpy-v<版本>-windows-x64-setup.exe` |
| Linux x86_64 | `uniscrcpy-v<版本>-linux-x64.deb` / `.tar.gz` 免安装包 |

> macOS 首次打开如提示"未受信任的开发者"：右键 → 打开。

## 从源码构建

```bash
mvn javafx:run                 # 开发模式
mvn test                       # 单元测试（含 golden 样本解码）
./scripts/build-package.sh     # macOS/Linux 出包（target/dist/）
scripts\build-package.ps1      # Windows 出包
```

本地构建默认产出免安装 app-image；`INSTALLER=1` 额外生成安装包（dmg/exe/deb）。

CLI 示例：

```bash
uniscrcpy --serial 5KRUT25421010222 --bit-rate 30 --fps 60
uniscrcpy --no-control          # 只看不控
```

## 文档

| 文档 | 内容 |
|------|------|
| [docs/PRD.md](docs/PRD.md) | 产品需求、功能清单、CLI 设计 |
| [docs/ARCHITECTURE.md](docs/ARCHITECTURE.md) | 架构设计、模块划分、数据流、风险 |
| [docs/TASKS.md](docs/TASKS.md) | 里程碑任务分解（M0–M6 全部完成） |
| [docs/HOS_SCRCPY_PROTOCOL.md](docs/HOS_SCRCPY_PROTOCOL.md) | hosScrcpy 协议逆向结论（M0）、文本注入通道与 XPM 兼容性（§10） |

## 状态

**v1.0.2（2026-10-21）**：M0–M6 全部完成，真机验证通过。新增键盘输入 / 中文输入（⌘I 文本对话框）/ 剪贴板粘贴到手机 / 无线连接输入框；详见 [docs/RELEASE_NOTES_v1.0.2.md](docs/RELEASE_NOTES_v1.0.2.md)。

- 视频管线：gRPC 流 → avcodec 多线程直解 → 环形缓冲零拷贝渲染，高负载实测 50–57fps 零丢帧
- 远控：触摸/鼠标/滚轮/按键（uitest 通道 + uinput）真机验证，横竖屏坐标自适应
- 打包：jpackage（dmg/exe/deb），GitHub Actions 四平台 CI，tag 触发自动发布
- 测试：117 个单元测试（UI/会话装配层由真机冒烟验证）

## 已知限制

- 视频恒为设备原始分辨率（自适应降采样仅作用于渲染输出）
- 不支持鸿蒙模拟器；真机支持 USB 与无线调试两种连接（无线可在主界面输入 `IP:端口` 直接连接）
- 音频转发暂不支持（hosScrcpy 无音频通道）
- **锁屏后投屏黑屏，需先手动解锁**：锁屏界面是系统安全窗口，截图/投屏 API 均拿不到像素，属 HarmonyOS NEXT 防止调试通道破解锁屏密码的安全设计，非本工具缺陷。请先在手机上用指纹/人脸/密码解锁，投屏随即自动恢复；固定工位场景可在系统「设置 → 智能解锁」中配置可信设备保持解锁

## 开源许可

uniscrcpy 自有代码以 **[Apache License 2.0](LICENSE)** 授权，`Copyright 2026 taxiao (https://github.com/taxiao213)`。

**使用与分发的几点要求**：

- **保留署名**：再分发或制作衍生品时，必须保留 `LICENSE` 与 [THIRD-PARTY-NOTICES.md](THIRD-PARTY-NOTICES.md) 的原文及作者署名；不得以「uniscrcpy 作者/官方」名义为衍生品背书（Apache-2.0 不授予商标使用权）
- **免责**：本软件按「现状」提供，不承诺可用性或不间断运行；使用投屏与远控功能产生的一切后果由使用者自行承担
- **内置华为组件（重要）**：本工具内置的 `hosScrcpy` jar 与 `hdc` 二进制版权归 **华为** 所有，**不在本项目 Apache-2.0 授权范围内**，未获华为再分发授权。本项目仅供**个人学习与研究**，**禁止商用**；如需商业用途，请自行向华为获取授权。如权利人认为分发方式不当，请联系作者，将立即移除

第三方依赖（FFmpeg、JavaFX 等）的许可信息详见 [THIRD-PARTY-NOTICES.md](THIRD-PARTY-NOTICES.md)。

## 作者与联系

| 渠道 | 信息 |
|------|------|
| **作者** | taxiao |
| **微信公众号** | 他晓 |
| **GitHub** | <https://github.com/taxiao213> |

> 💬 **客户交流群**：扫码直接进群，问题反馈 / 使用交流 / 更新通知；如二维码已过期，可添加个人微信回复「**他晓**」拉你进群。

| 微信公众号「他晓」 | 客户交流群（扫码进群） | 个人微信 |
|:---:|:---:|:---:|
| <img src="assets/images/qrcode_gzh.jpg" width="200"> | <img src="assets/images/qrcode_group.jpg" width="200"> | <img src="assets/images/qrcode_wechat.png" width="200"> |
