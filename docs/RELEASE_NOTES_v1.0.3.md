# uniscrcpy v1.0.3 — AirPlay 镜像与音频修复 · 自定义快捷按钮 · 中文输入与粘贴修复

v1.0.3 在 v1.0.2 的基础上，重点打通并修复了 **iOS AirPlay 镜像与音频通道**（不干扰
iOS 27+ USB 原生通道），新增投屏窗口右侧 **快捷按钮自定义**（按平台持久化并多窗口实时同步），
修复了 **Android 14 中文输入丢字与粘贴失效**、**快捷按钮 Tooltip 圆角白边** 等问题，
并补全了投屏窗口底部状态栏的中英双语显示。

## 新功能

**🎛️ 投屏右侧快捷按钮自定义（三端独立持久化）**
- 固定保留顶部「关闭窗口 / 菜单」与底部「返回 / 主页 / 最近任务」（按设备能力裁剪），
  中间区域支持自由增删与拖拽排序
- 可自定义项共 9 个（按平台能力自动过滤）：**置顶**、截图、旋转、熄屏投屏、电源、
  音量加、音量减、粘贴、**输入文本**
- 新默认顺序：**置顶**紧跟菜单下方，三端默认均显示**粘贴**与**输入文本**
- 菜单内「返回 / 主页 / 最近任务」统一排在**「自定义快捷键」**入口前；菜单本身保持完整且固定顺序
- 弹窗提供 **默认 / 取消 / 保存**；保存后按平台（Android / iOS / HarmonyOS）独立写入
  `~/.uniscrcpy/config.properties`，**已打开的同平台多窗口立即同步刷新**，重启后保留上次顺序
- iOS USB 与 AirPlay 共用同一份 `iOS` 配置（弹窗按 USB 能力展示，AirPlay 只读窗口自动过滤不可用项）
- 中间按钮全部清空时，两条分隔线自动合并为一条（无底部导航时不留尾部分隔线）
- 弹窗及新增菜单项完整支持中英文双语

**🔊 iOS AirPlay 镜像音频通道**
- 新增 `AirPlayAudioPlayer`，接入 AirPlay 音频 RTP/RTCP 接收、AES-128-CBC 解密与 FFmpeg 解码
  （AAC-ELD / AAC-LC / ALAC / PCM），支持音量 dB 缩放
- 按 RTP 序列号去重（修复 iOS 交错发送冗余包导致的慢速/杂音）并仅在加密载荷上锁定密钥状态
- 关闭投屏窗口即静音并清空音频缓冲，收到 RTSP `TEARDOWN` 立即释放，避免关窗后继续出声

**🌐 投屏窗口状态栏双语补齐**
- 投屏底部 `FPS` / `解码` / `丢帧` / 连接状态全面接入 `I18n`，随控制中心「中 / EN」即时切换

## 问题修复

- **iOS AirPlay 黑屏、花屏、重开黑屏与流畅度优化**（Windows / Linux / macOS 三端通用，不影响 iOS 27+ USB 原生通道）：
  - 启用镜像流解密，修复 `avcC` 参数集解析、无符号 64 位 `streamConnectionID` 符号位判断及 `sr` 采样率解析
  - 协议层默认宣告 **`maxFPS=60`**（原为 `30`），解锁 60fps 镜像推流
  - 合并为主/热备共用的**异步低延迟单解码器**（`airplay-dec` 独立线程，直通 `VideoFrame` 至 `DecoderPump`），
    消除双份 H.264 软解、阻塞 TCP 收包线程与 JPEG 往返编解码；重开窗口秒出最新画面（零黑屏、零快放、零花屏）
  - `H264Decoder` 新增低延迟模式（`AV_CODEC_FLAG_LOW_DELAY` + `FF_THREAD_SLICE`），消除帧级多线程约 3 帧固有缓冲延迟
  - 镜像 TCP socket 增加 `setTcpNoDelay(true)`、`4MB` 接收缓冲与 `256KB BufferedInputStream`；默认关闭 32MB 调试抓包落盘（可通过 `-Duniscrcpy.airplay.tap=true` 开启）
  - **渲染层去卡顿（三端通用）**：将 `DropShadow` 从每秒刷新 60 次的 `ImageView` 移至静态圆角底板 `Rectangle`，避免每帧重算高斯模糊投影；
    macOS 26+/27 默认恢复 GPU 硬件渲染（如需回退软件管线可传 `-Duniscrcpy.prism.sw=true`）
  - 修复 `IosConnection.start()` 重连未重置 `closed` 状态的问题；macOS 优先接入系统 Bonjour 注册（`BonjourRegistrar`）；
    `FrameRenderer` 对 AirPlay 渐进刷新首 GOP 增加暗绿残帧门控
  - **Windows / Linux mDNS 发现修复**：
    - `DnsResponder` 修复同包查询 `_raop` + `_airplay` 时漏答 `_airplay` 的问题，绑定真实 IPv4 局域网网卡（跳过虚拟网卡与 `169.254.x.x`）、开启 `setReuseAddress(true)` 并每 10s 周期补发宣告
    - `DnsPacket` 修复 **致命 13 字节 DNS 头错位 bug**（`encodeResponse` 多写了一个 `0x00`，导致 Windows / Linux 发出的全部 mDNS 报文 `ANCOUNT=0` 且记录错位 1 字节，iPhone 永远无法识别）
    - `DnsPacket` 修复 **RFC 6762 §10.2** 违规：共享记录 `TYPE_PTR` 不再错误设置 `cache-flush` 位（`0x8001` → `0x0001`），仅 `SRV`/`TXT`/`A` 保留 `0x8001`
  - **Windows `uniscrcpy_playfair.dll` 随包内置与前置脚本**：
    - `scripts/build-package.ps1` 自动将 `installer/windows/uniscrcpy_playfair.dll`（GPL-3.0，仅依赖系统 `api-ms-win-crt-math-l1-1-0.dll`）打进安装包 `app/` 目录，运行时 `PlayfairNative` 自动加载，**无需手工拷贝 DLL**
    - `installer/windows/install-prereq.ps1`（随 `windows-prereq.tar.gz` 提供）除安装 AMDS + VC++ 运行库外，同时部署 DLL 至 `%USERPROFILE%\.uniscrcpy\lib\` 并自动放行 Windows 防火墙入站规则（`UDP 5353` / `TCP 7100` / `uniscrcpy.exe`）
    - `native/ios-playfair/build.sh` Windows 输出名修正为 `uniscrcpy_playfair.dll`（不带 `lib` 前缀）
- **Android 14 中文输入丢字与粘贴失效**：
  - `ScrcpyTextChannel` 之前统一走 `TYPE_INJECT_TEXT`（`KeyCharacterMap` 仅支持 ASCII，直接丢弃中文/emoji/全角符号）
  - 现改为：粘贴按钮固定走 `TYPE_SET_CLIPBOARD(paste=true)`；含非 ASCII 或换行符的输入（输入文本弹窗与窗口内直接打字）
    同样走 `TYPE_SET_CLIPBOARD(paste=true)`，纯单行 ASCII 保留 `INJECT_TEXT` 快通道
  - 修复 `ScrcpyConnection` 读取 `DEVICE_MSG_TYPE_ACK_CLIPBOARD` 时误按 4 字节 `int` 读取（scrcpy 3.x 为 8 字节 `long`）
    导致的协议流错位，并增加 1.5s 回显抑制避免状态栏误提示「已同步设备剪贴板」
  - 已在小米 Redmi K50 Pro（Android 14 / HyperOS 2.0）真机日志确认 `SET_CLIPBOARD paste ok` + `ack` + `echo suppressed` 正常
- **投屏快捷按钮 Tooltip 圆角白边修复**：
  - `SideToolbar` 为 Tooltip 独立弹窗场景启用透明填充并清除 `unified-theme.css` `.root` 矩形底色，
    配合 `.tooltip.tool-tip` 圆角深色玻璃样式消除四角白边
- **打包脚本 JDK 26 定向**：
  - `scripts/build-package.sh` 显式校验/定向包含 `jpackage` 的 JDK 26，避免 PATH 残留低版本 `jpackage`
    打出的运行时版本不匹配；存在 `target/native/libuniscrcpy_playfair.dylib` 时随包拷贝

## 已知限制

- **iOS 剪贴板（手机 → 笔记本）**：受 iOS 系统及 `iphone-control` 通道限制，暂不支持通过 USB 读取 iPhone
  剪贴板（当前仅电脑 → 设备）；Mac 用户可借助苹果系统自带通用剪贴板（Handoff）
- **鸿蒙剪贴板（手机 → 笔记本）**：经真机（MRT-AL10 / HarmonyOS 7.0）实测，`hidumper -s 3701 -a "--data"`
  仅返回元数据（不含文本正文），且 `hosScrcpy` 无读取粘贴板 API，目前仅支持电脑 → 手机单向输入/粘贴
- **自定义快捷按钮升级提示**：若本机 `~/.uniscrcpy/config.properties` 曾保存过旧版自定义顺序，
  在弹窗中点击「默认 → 保存」即可切换到 v1.0.3 新默认布局

## 安装与升级

| 平台 | 安装包 | 免安装包（SHA256 成对） |
|------|------|------|
| macOS Apple Silicon | `uniscrcpy-v1.0.3-macOS-arm64.dmg` | `uniscrcpy-v1.0.3-macOS-arm64.tar.gz` + `.sha256` |
| macOS Intel | `uniscrcpy-v1.0.3-macOS-x86_64.dmg` | `uniscrcpy-v1.0.3-macOS-x86_64.tar.gz` + `.sha256` |
| Windows x64 | `uniscrcpy-v1.0.3-windows-x64-setup.exe` | `uniscrcpy-v1.0.3-windows-x64.zip` + `.sha256` |
| Windows 前置组件（可选） | `uniscrcpy-v1.0.3-windows-prereq.tar.gz` + `.sha256` | AMDS + VC++ 运行库 + 一键脚本 |
| Linux x86_64 | `uniscrcpy-v1.0.3-linux-x64.deb` | `uniscrcpy-v1.0.3-linux-x64.tar.gz` + `.sha256` |

- 从 v1.0.0 / v1.0.1 / v1.0.2 升级：Windows 直接运行 setup.exe（版本递增自动卸旧装新）；
  macOS 覆盖拖入；Linux `sudo dpkg -i`
- **Windows 控制 iPhone 与 AirPlay 使用说明**：
  - **USB 控制**：首次使用请解压 `uniscrcpy-v1.0.3-windows-prereq.tar.gz`，管理员 PowerShell 运行 `install-prereq.ps1` 安装 AMDS + VC++ 运行库并放行 AirPlay 防火墙端口（`UDP 5353` / `TCP 7100`）
  - **AirPlay 镜像解密**：新版 Windows 安装包已内置 `uniscrcpy_playfair.dll`（`app\` 目录，自动加载）；使用便携版或手动覆盖时也可通过 `install-prereq.ps1` 自动部署到 `%USERPROFILE%\.uniscrcpy\lib\`
  - **Windows 防火墙**：若 iPhone 屏幕镜像搜不到 `uniscrcpy`，请确认 Wi-Fi 与 iPhone 在同一局域网、运行过 `install-prereq.ps1` 放行规则（或手动放行 `uniscrcpy.exe`、`UDP 5353`、`TCP 7100`）
- **同版本重装提示**：Windows 安装包检测到已安装相同版本时会弹出中文提示，请先在「设置 → 应用 → 已安装的应用」卸载旧版本后再运行新安装程序（更高版本仍支持自动升级安装）
- 校验：`shasum -a 256 -c uniscrcpy-v1.0.3-*.sha256`；macOS 首次打开右键→打开；
  Windows SmartScreen 选"仍要运行"
