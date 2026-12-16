# 用 uniscrcpy（Windows 桌面版）连接鸿蒙 PC

> 适用场景：主机是 Windows / macOS / Linux，被控端是**鸿蒙 PC（2in1）**。
> 与「把 uniscrcpy 跑在鸿蒙 PC 上」是两回事——本项目主机端始终是桌面系统。

## 能不能连？

- **能被发现**：鸿蒙 PC 开启 USB 调试后，`hdc list targets` 可见，uniscrcpy 设备列表会显示型号（如 `HUAWEI MateBook Pro`）。
- **实时投屏（H.264）暂不可用**：内置的 `hosScrcpy-1.0.20-beta` 设备端投屏库按鸿蒙 6.x 编译，在 **HarmonyOS 7.0** 上 `dlopen` 失败：
  `Error relocating libscreen_casting.z.so: Symbol not found: OHOS::Rosen::DisplayManager::SetVirtualScreenSecurityExemption(...)`。
- **本分支的做法**：对「设备类型=2in1 且系统主版本 ≥ 7」的设备，自动切到**截图降级通道**：
  - 视频：`snapshot_display` 截图 + `hdc file recv` 拉取 → `onJpegFrame`（复用现有 JPEG 解码/渲染管线）
  - 控制：`uitest uiInput click / swipe / keyEvent`
  - 文本：`uitest uiInput inputText`
  - 实测约 **1.5 fps**，可看可点，但不是流畅投屏。

## 实测验证（HUAWEI MateBook Pro / HAD-W32 / HarmonyOS 7.0.0.130 / API 26 / arm64）

```
useScreenshotMode = true
jpeg#1..11，7 秒内 11 帧，≈1.57 fps
uitest uiInput swipe ... → No Error
```

## 代码改动

| 文件 | 作用 |
|------|------|
| `adapter/harmony/HarmonyDeviceAdapter.java` | 路由：2in1 且主版本 ≥7 → `HarmonyPcConnection`，否则原 `HarmonyConnection` |
| `adapter/harmony/HarmonyPcConnection.java` | 鸿蒙 PC 会话连接（截图 + uitest 控制/文本） |
| `adapter/harmony/ScreenshotStream.java` | 截图轮询 StreamProvider → `FrameSink.onJpegFrame` |
| `adapter/harmony/PcUiTestControl.java` | `uitest uiInput` 控制通道 |
| `adapter/DeviceCaps.java` | 新增 `harmonyPc()` 能力矩阵 |
| `util/ProcessRunner.java` | 新增带工作目录的 `run(...)` 重载（`hdc file recv` 相对路径需要） |
| `adapter/harmony/HdcClient.java` | 新增 `shellResult(...)`（区分截图命令成功/失败） |

## 能力与限制

| 能力 | 状态 |
|------|------|
| 画面 | ✅ 截图轮询（≈1~2fps） |
| 点击 / 滑动 | ✅ 一次性注入（非逐帧跟手） |
| Home / Back / Power | ✅ `uitest keyEvent` |
| 文本（含中文） | ✅ `uitest inputText`（需先点击输入框定位锚点） |
| 音量 / 方向键 / 回车等 | ⚠️ 走 `uinput`，PC 键值未逐一标定 |
| 右键 / 中键 / 滚轮 | ❌（滚轮用滑动近似） |
| 音频 / 录屏 / 剪贴板 / 旋转 / 最近任务 | ❌ |

## 升级路径

当上游 hosScrcpy 提供 **HarmonyOS 7.0 版设备端投屏库**后，把 `HarmonyDeviceAdapter` 的路由条件去掉（或改为“优先 H.264，失败回退截图”），即可恢复实时投屏；截图通道可保留为兜底。

## 使用

1. 鸿蒙 PC：设置 → 开发者选项 → USB 调试；插线后在电脑上信任/允许调试；
2. Windows 主机运行 uniscrcpy（Release 安装包或本分支源码）；
3. 设备列表出现鸿蒙 PC 后双击，即进入截图模式画面。
