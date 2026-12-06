# uniscrcpy v1.0.0 — 三端统一投屏远控 · 首发

uniscrcpy 是 **安卓 · iOS · 鸿蒙 NEXT** 三端统一的桌面投屏远控工具（曾用名 hnscrcpy，
鸿蒙单端起家）。打开即用：JRE 与全部设备侧工具链内置在安装包中，无需配置任何环境，
即可把手机屏幕实时镜像到 Windows / macOS / Linux 桌面，并用键鼠远程操作。

## 本版要点

**三端能力**
- 🤖 **Android**：scrcpy 协议，投屏 + 触摸/按键/文本 + 剪贴板双向同步 + 多窗口
- 🍎 **iOS**（iOS 27+）：原生零签名通道——HEVC 投屏 + HID 触摸注入，免开发者签名、
  免 WebDriverAgent；Home/音量/锁屏一键直达
- 📱 **鸿蒙 NEXT**：hosScrcpy 通道，投屏 + 反控 + 横竖屏自适应 + ASCII 打字快通道

**平台支持**
- 主机：macOS 12+（Apple Silicon / Intel）、Windows 10/11 x64、Linux x86_64
- Windows 控制 iPhone 所需前置组件（AMDS + VC++ 运行库）已随 Release 单独打包：
  `uniscrcpy-v1.0.0-windows-prereq.tar.gz`（内含一键脚本 `install-prereq.ps1` 与校验文件），
  管理员 PowerShell 运行脚本即装好；仓库 `installer/windows/` 亦存同款

**体验细节**
- 设备自动发现（USB / 无线调试），双击投屏；多设备同屏工作
- 断流自动重连（指数退避 + 看门狗探活）；旋转/坐标全自适应
- 批量控制：勾选多台统一下发 截图/按键/音量/熄屏
- 快捷键体系：置顶/截图/旋转/文本/粘贴/导航键（`README` 有完整表）

## 安装

| 平台 | 安装包 | 免安装包（SHA256 成对） |
|------|------|------|
| macOS Apple Silicon | `uniscrcpy-v1.0.0-macOS-arm64.dmg` | `uniscrcpy-v1.0.0-macOS-arm64.tar.gz` + `.sha256` |
| macOS Intel | `uniscrcpy-v1.0.0-macOS-x86_64.dmg` | `uniscrcpy-v1.0.0-macOS-x86_64.tar.gz` + `.sha256` |
| Windows x64 | `uniscrcpy-v1.0.0-windows-x64-setup.exe` | `uniscrcpy-v1.0.0-windows-x64.zip` + `.sha256` |
| Windows 前置组件（可选） | `uniscrcpy-v1.0.0-windows-prereq.tar.gz` + `.sha256` | AMDS + VC++ 运行库 + 一键脚本 |
| Linux x86_64 | `uniscrcpy-v1.0.0-linux-x64.deb` | `uniscrcpy-v1.0.0-linux-x64.tar.gz` + `.sha256` |

安装包：dmg 双击拖入；setup.exe 双击安装；deb 双击或 `sudo dpkg -i`。
免安装包解压得 uniscrcpy(.app)，整个文件夹即应用本体，内附 README.md / README.en.md / LICENSE /
THIRD-PARTY-NOTICES.md；校验：`shasum -a 256 -c uniscrcpy-v1.0.0-*.sha256`。
macOS 首次打开右键→打开；Windows SmartScreen 选"仍要运行"。

> 从 hnscrcpy 迁移：两者为独立程序，请先卸载/删除旧版；数据目录 `~/.hnscrcpy`
> 不会自动迁移（新版本使用 `~/.uniscrcpy`）。

## 已知限制

- iOS 投屏参数由设备决定（分辨率/码率/帧率不可调）；iOS 音频转发暂不支持
- iOS/鸿蒙为设备独占会话，同设备多窗口仅 Android 支持
- 鸿蒙分辨率按整数分比档位近似；锁屏画面不可投屏（系统安全设计，解锁即恢复）
- 不支持 iOS 16 及以下、鸿蒙模拟器、32 位 Windows

## 致谢与许可

- 自有代码 Apache-2.0；内置第三方组件许可见 `THIRD-PARTY-NOTICES.md`
- iOS 原生通道基于 [iphone-control](https://github.com/taxiao213/iphone-control)（含 Windows 移植）

反馈与交流群二维码见 `README.md` 文末。
