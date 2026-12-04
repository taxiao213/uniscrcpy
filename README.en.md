# uniscrcpy

[中文](README.md) · [English](README.en.md)

**A unified screen-mirroring & remote-control desktop tool for Android · iOS · HarmonyOS NEXT** —
scrcpy-style experience, zero setup: no Java, adb, hdc or any runtime required. Mirror any phone
screen to a Windows / macOS / Linux window and control it with your keyboard and mouse.

> Formerly known as hnscrcpy (HarmonyOS-only origins). uniscrcpy v1.0.0 starts fresh with full
> three-platform support.

## ✨ Highlights

| Capability | 🤖 Android | 🍎 iOS | 📱 HarmonyOS NEXT |
|------------|:---:|:---:|:---:|
| Real-time mirroring | ✅ H.264 | ✅ HEVC | ✅ H.264 |
| Touch control (tap/hold/drag) | ✅ | ✅ HID injection | ✅ |
| Home / Volume / Screen-off | ✅ | ✅ | ✅ |
| Back / Recent apps | ✅ | ➖ gesture-based | ✅ |
| Typing / CJK input | ✅ | ✅ | ✅ incl. ASCII fast path |
| Clipboard sync | ✅ | ✅ | ✅ device → host |
| Auto rotation adapt | ✅ | ✅ | ✅ |
| Multi-device mirroring | ✅ | ✅ | ✅ |
| Multi-window per device | ✅ | ❌ device-exclusive | ❌ device-exclusive |
| Audio forwarding | 🎞️ | ❌ | ❌ |

- Automatic device discovery (USB / wireless), double-click to mirror
- Auto-reconnect on stream stalls (exponential backoff + watchdog)
- Batch control: check multiple devices and broadcast screenshots / keys / screen-off
- **Zero external dependencies**: JRE, adb, hdc, hosScrcpy, scrcpy-server are all bundled

## 📸 Screenshots

| Control center: auto-discovery of all platforms | iOS mirroring (iphone-control native channel) |
|:---:|:---:|
| <img src="assets/images/uniscrcpy.png" width="380"> | <img src="assets/images/uniscrcpy_ios.png" width="380"> |

| Android mirroring (scrcpy protocol) | HarmonyOS NEXT mirroring (hosScrcpy) |
|:---:|:---:|
| <img src="assets/images/uniscrcpy_android.png" width="380"> | <img src="assets/images/uniscrcpy_hn.png" width="380"> |

| Landscape mirroring: window follows rotation | Control center · card view |
|:---:|:---:|
| <img src="assets/images/uniscrcpy_horizontal.png" width="380"> | <img src="assets/images/main.png" width="380"> |

## 🚀 Quick Start (3 steps)

1. **Download** a build from [Releases](https://github.com/taxiao213/uniscrcpy/releases)
   (macOS dmg / Windows exe / Linux deb), or use the portable package
2. **Plug in your phone** via a direct USB cable (no hubs)
   - Android: enable USB debugging
   - HarmonyOS NEXT: enable USB debugging
   - iPhone: tap "Trust This Computer" + enable [Developer Mode](#-iphone-side-preparation)
     (Windows hosts: see [prerequisites](#-windows-prerequisites-for-iphone-control))
3. **Double-click to mirror**: the device appears in the list; double-click its card

## 💻 Requirements

**Host (computer)**:

| Platform | Requirement |
|----------|-------------|
| macOS | 12+ (Apple Silicon / Intel) |
| Windows | 10 / 11 x64 (iPhone control needs [prerequisites](#-windows-prerequisites-for-iphone-control) — installers bundled in this repo) |
| Linux | x86_64 (tested on Ubuntu 22.04+) |

**Device (phone)**:

| Platform | Requirement |
|----------|-------------|
| Android | 5.0+ (API 21+), USB debugging or wireless debugging |
| HarmonyOS NEXT | HarmonyOS NEXT (5.x), USB debugging in developer options |
| iOS | iOS 17+; iOS 27 recommended (mirroring + HID control, fully signature-free); iOS 16 and below not supported |

## 🔌 Connecting Devices

### Android

- **USB**: enable USB debugging → plug in → approve the debugging prompt → device appears
- **Wireless debugging**: enable in developer options; device appears after pairing

### HarmonyOS NEXT

- **USB**: Settings → Developer options → USB debugging → plug in
- **Wireless**: type the `IP:port` shown on your phone into the "Wireless connect" box, or run
  `~/.uniscrcpy/tools/<platform>/hdc tconn 192.168.x.x:port`

> Wireless bandwidth is limited by WLAN — prefer USB for high frame rates.

### 🍎 iPhone Side Preparation

1. Plug in via USB, tap **"Trust This Computer"**
2. **Settings → Privacy & Security → Developer Mode** → enable and reboot (required)
3. The developer disk image (DDI) needs **no manual mounting**: the daemon handles it, and the
   DDI lives on the phone — switching computers requires no remount

On **macOS / Linux** hosts: works out of the box — plug in and the iPhone appears.

On **Windows** hosts: two Apple components must be installed once (see below; installers are
bundled in this repository).

## 🪟 Windows Prerequisites (iPhone Control)

Controlling iPhones from Windows requires two system components, **installed once**:

| Component | Purpose |
|-----------|---------|
| **Apple Mobile Device Support** (AMDS x64) | iPhone USB enumeration + the `Apple Mobile Device Service` |
| **VC++ 2015-2022 x64 Runtime** | MSVC runtime needed by the iPhone daemon (often missing on fresh systems) |

Official original installers are bundled in [`installer/windows/`](installer/windows/):
`AppleMobileDeviceSupport64.msi` · `vc_redist.x64.exe` (checksums in `SHA256SUMS.txt`).

### Option 1: one-shot script (recommended)

Open PowerShell **as Administrator**, cd into `installer\windows`, run:

```powershell
Set-ExecutionPolicy -Scope Process Bypass
.\install-prereq.ps1
```

The script verifies SHA256 → silently installs AMDS & VC++ → checks service state,
then prints the remaining phone-side steps.

### Option 2: manual install

Run both installers (defaults are fine):

1. `AppleMobileDeviceSupport64.msi`
2. `vc_redist.x64.exe`

### Option 3: official sources

- AMDS x64: Apple's [Mobile Device Support download page](https://support.apple.com/zh-cn/ht204081), or `winget install Apple.AppleMobileDeviceSupport`
- VC++ x64: <https://aka.ms/vs/17/release/vc_redist.x64.exe>

### Verify

```powershell
Get-Service "Apple Mobile Device Service"   # should be Running
```

> ⚠️ Do **not** mix the Microsoft-Store Apple Devices/iTunes with classic AMDS — the store
> build overwrites the service directory and breaks device recognition (known upstream issue).

> ℹ️ iPhone control on Windows also runs the iphone-control daemon (wind), shipped in
> upcoming app packages; for now grab it from
> [iphone-control Releases](https://github.com/taxiao213/iphone-control/releases)
> (`iphone-control-wind-*-windows-x64.zip`) and run it.

## 🖱️ Usage

**Main window**: search / platform filter on top · device cards (double-click) · right-side
panels: Connect / Mirror settings / Batch control / Log.

**Mirror window**:
- Left click = touch (tap/hold/drag follows) · Right click = Back · Middle click = Home
- Floating toolbar: screenshot / rotate / power / volume± / paste / Back·Home·Recents
- Mouse wheel = scroll · Shortcuts (⌘ on macOS, Ctrl on Win/Linux):

| Shortcut | Action | Shortcut | Action |
|----------|--------|----------|--------|
| `⌘T` | Pin window | `⇧⌘S` | Screenshot (`~/Pictures/uniscrcpy/`) |
| `⌘R` | Rotate | `⌘I` | Type text (CJK / multiline) |
| `⌘V` | Paste to device | `⌘⌫` | Back |
| `⇧⌘H` | Home | `⇧⌘O` | Recent apps |
| `⇧⌘=` / `⌘-` | Volume up / down | | |

**Mirror settings**: resolution cap / bitrate / fps — applied when a **new session starts**
(encoding parameters are device-side boot parameters; changes require reconnecting;
iOS streams are device-decided).

**Batch control**: select devices (no active mirroring needed) and broadcast screenshot /
back / home / recents / volume / screen-off. Android supports the full set; iOS talks to the
local daemon (screen-off = lock); iPhone has no system Back/Recents keys.

**CLI**: `uniscrcpy --serial <sn> --bit-rate 30 --fps 60`, `--no-control` for view-only,
`--help` for everything.

## 🛠 Architecture

```
┌─────────────────────────── uniscrcpy (Java + JavaFX) ───────────────────────────┐
│ Discovery → platform adapters (3 channels) → unified FFmpeg/avcodec pipeline     │
│ → render + remote control                                                        │
└──────────────────────────────────────────────────────────────────────────────────┘
   🤖 scrcpy-server.jar (adb push, H.264 + scrcpy control protocol)
   📱 hosScrcpy jar (gRPC over hdc forward, H.264 + uitest/uinput control)
   🍎 iphone-control daemon (CoreDevice/RemotePairing userspace tunnel, signature-free:
        HEVC streaming + HID injection; IPC over Unix socket on mac/Linux,
        loopback TCP on Windows — unified by IpcEndpoint)
```

- **Unified platform SPI**: three adapters implement one interface set (video, control,
  text, clipboard, capabilities) — zero platform branching in UI/session layers
- **Decode pipeline**: raw-stream multithreaded avcodec, parameter-set change rebuild,
  reference-chain resync gate (anti-artifacting), dropped-frame → keyframe request
- **Signature-free iOS channel**: no developer signing / WDA — RemotePairing userspace
  tunnel + system HID injection, verified on iOS 27+; on Windows the Rust "wind" daemon
  carries all device-side capability
- **Encoding parameters**: Android/Harmony receive max_size/bitrate/fps (Harmony via
  integer scale ratio mapping); iOS receives the native stream (device-decided; the only
  client control is a keyframe request)
- **Packaging**: jpackage portable app-image + platform installers; GitHub Actions CI
  builds all four platforms and auto-publishes on `v*` tags
- Stack: Java + JavaFX 21 + JavaCPP(FFmpeg) · bundled adb / hdc / hosScrcpy / scrcpy-server

## ⬇️ Download

[Releases](https://github.com/taxiao213/uniscrcpy/releases) (CI-built on every `v*` tag):

| Platform | Artifact |
|----------|----------|
| macOS Apple Silicon | `uniscrcpy-v<ver>-macOS-arm64.dmg` |
| macOS Intel | `uniscrcpy-v<ver>-macOS-x86_64.dmg` |
| Windows x64 | `uniscrcpy-v<ver>-windows-x64-setup.exe` |
| Linux x86_64 | `uniscrcpy-v<ver>-linux-x64.deb` / `.tar.gz` portable |

> macOS first launch gatekeeper prompt: right-click → Open.
> Windows SmartScreen: More info → Run anyway.

## 🔨 Build from Source

```bash
mvn javafx:run                 # dev mode
mvn test                       # unit tests (incl. golden decode)
./scripts/build-package.sh     # macOS/Linux package (target/dist/)
scripts\build-package.ps1      # Windows package
```

Produces a portable app-image by default; `INSTALLER=1` also emits dmg/exe/deb.
Building requires JDK 21+ (end users need no Java — the runtime is bundled).

## ❓ FAQ

| Symptom | Fix |
|---------|-----|
| iPhone not detected (Windows) | Ensure AMDS installed & service Running; **unplug/replug** the cable; tap "Trust" on the phone |
| "Developer Mode is disabled" on iPhone | Settings → Privacy & Security → Developer Mode → enable & reboot |
| Android/Harmony device missing | Enable USB debugging and approve the "Allow debugging" prompt on the phone |
| Black screen after phone locks | The lock screen is a secure surface no capture API can read — unlock the phone first, mirroring resumes automatically; use Smart Unlock for fixed workstations |
| Lag / low FPS | Prefer USB; lower the bitrate; on Wi-Fi keep phone and PC on the same healthy WLAN |
| macOS "cannot be verified" | Right-click → Open (no paid notarization yet) |

## 🔒 Privacy & Security

- All traffic stays on **your USB bus / LAN** — no servers, no telemetry
- iPhone pairing material is stored locally (`~/.uniscrcpy/`)
- Screenshots / recordings are saved only to your machine (`~/Pictures/uniscrcpy/`)

## 📄 Versioning

Current: **v1.0.0** (first unified three-platform release). Full history: [CHANGELOG.md](CHANGELOG.md).

## ⚠️ Known Limitations

- No audio forwarding on iOS; no audio on HarmonyOS
- Android audio is off by default (experimental `--audio`)
- iOS control is **single-session exclusive** (system HID channel mutex); multi-window per device is Android-only
- iOS stream parameters are device-decided; Harmony resolution works via integer scale ratios (approximate tiers)
- iOS 16 and below unsupported; HarmonyOS emulators unsupported
- 32-bit Windows unsupported

## 📜 License

uniscrcpy's own code is licensed under **[Apache License 2.0](LICENSE)**,
`Copyright 2026 taxiao (https://github.com/taxiao213)`.

Key terms:

- **Attribution**: keep `LICENSE` and [THIRD-PARTY-NOTICES.md](THIRD-PARTY-NOTICES.md) verbatim in redistributions; do not endorse derivatives as "uniscrcpy official"
- **Disclaimer**: provided "as is"; use mirroring/remote-control at your own risk
- **Bundled Huawei components**: `hosScrcpy` jar and `hdc` binaries are © Huawei, **outside** this project's Apache-2.0 grant — personal study & research only, **no commercial use**; obtain Huawei licensing for commercial deployment. Rights holders: contact the author for immediate removal
- **Bundled Apple installer**: `installer/windows/AppleMobileDeviceSupport64.msi` is a verbatim copy of Apple's official package for convenient offline install; copyright remains Apple's — prefer official channels when possible

Third-party dependency licenses: [THIRD-PARTY-NOTICES.md](THIRD-PARTY-NOTICES.md).

## 👤 Author & Contact

| Channel | Info |
|---------|------|
| **Author** | taxiao |
| **WeChat Official Account** | 他晓 (Ta Xiao) |
| **GitHub** | <https://github.com/taxiao213> |
| **Email** | yin13753884368@163.com |

> 💬 **User group**: scan the QR to join (feedback / Q&A / release notices). If the QR expired, add the personal WeChat and reply "他晓".

| WeChat Official Account | User Group | Personal WeChat | Buy me a coffee |
|:---:|:---:|:---:|:---:|
| <img src="assets/images/qrcode_gzh.jpg" width="200"> | <img src="assets/images/qrcode_group.jpg" width="200"> | <img src="assets/images/qrcode_wechat.png" width="200"> | <img src="assets/images/qrcode_ds.jpg" width="200"> |
