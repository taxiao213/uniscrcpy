
  <p align="center">
    <img src="assets/images/uniscrcpy_banner.jpeg" alt="uniscrcpy banner" width="100%">
  </p>

  <p align="center">
    Mirror and control <strong>Android · iOS · HarmonyOS NEXT</strong> phones from your desktop with
    keyboard &amp; mouse — zero setup: the JRE and every device-side toolchain is bundled in the
    installer, and one computer can drive multiple devices at once.
  </p>

  <p align="center">
    <a href="https://github.com/taxiao213/uniscrcpy/releases/latest"><img src="https://img.shields.io/github/v/release/taxiao213/uniscrcpy?style=flat" alt="Release"></a>
    <img src="https://img.shields.io/badge/platform-Windows%20%7C%20macOS%20%7C%20Linux-0E7490" alt="Platform">
    <a href="#-android-route-real-device"><img src="https://img.shields.io/badge/Android-5.0%2B-34A853?style=flat&logo=android&logoColor=white" alt="Android"></a>
    <a href="#-windows-prerequisites-required-for-iphone-control-on-windows"><img src="https://img.shields.io/badge/iOS-17%2B%20%C2%B7%2027%2B%20signature--free-black?style=flat&logo=apple" alt="iOS"></a>
    <a href="#features"><img src="https://img.shields.io/badge/HarmonyOS%20NEXT-5.x-D6001C?style=flat" alt="HarmonyOS NEXT"></a>
    <a href="LICENSE"><img src="https://img.shields.io/github/license/taxiao213/uniscrcpy?style=flat" alt="License"></a>
    <a href="https://github.com/taxiao213/uniscrcpy/actions/workflows/build.yml"><img src="https://github.com/taxiao213/uniscrcpy/actions/workflows/build.yml/badge.svg" alt="CI"></a>
  </p>

  <p align="center">
    <a href="#-quick-start"><strong>🚀 Quick Start</strong></a>
    &nbsp;·&nbsp;
    <a href="#-windows-prerequisites-required-for-iphone-control-on-windows"><strong>🪟 Windows Setup</strong></a>
    &nbsp;·&nbsp;
    <a href="#-architecture"><strong>🛠 Architecture</strong></a>
    &nbsp;·&nbsp;
    <a href="#-community--support"><strong>💬 Community</strong></a>
    &nbsp;·&nbsp;
    <a href="README.md">🌐 简体中文</a>
  </p>

  <p align="center">
    <sub>Formerly <a href="https://github.com/taxiao213/hnscrcpy">hnscrcpy</a> (HarmonyOS-only, v1.0.x). Renamed <strong>uniscrcpy</strong> at v1.0.0, integrating our own <a href="https://github.com/taxiao213/iphone-control">iphone-control</a> fork (MIT, with the Windows port) as the iOS channel — three platforms, one tool.</sub>
  </p>



## ✨ Capability Matrix

| Capability | 🤖 Android | 🍎 iOS | 📱 HarmonyOS NEXT |
|------------|:---:|:---:|:---:|
| Real-time mirroring | ✅ H.264 | ✅ HEVC / AirPlay | ✅ H.264 |
| Touch control (tap/hold/drag/swipe) | ✅ | ✅ HID injection | ✅ |
| Home / Volume / Screen-off | ✅ | ✅ | ✅ |
| Back / Recent apps | ✅ | ➖ gesture-based | ✅ |
| Typing / CJK input | ✅ | ✅ | ✅ incl. ASCII fast path |
| Clipboard sync | ✅ two-way | ✅ host → device | ✅ host → device |
| Auto rotation adapt | ✅ | ✅ | ✅ |
| Multi-device mirroring | ✅ | ✅ | ✅ |
| Multi-window per device | ✅ | ❌ device-exclusive | ❌ device-exclusive |
| Audio forwarding | ✅ AAC | ✅ AirPlay | ❌ |

## 📸 Screenshots

| Control center: all three platforms auto-discovered | Android mirroring + floating toolbar |
|:---:|:---:|
| <img src="assets/images/main.png" width="380"> | <img src="assets/images/uniscrcpy_android.png" width="300"> |

| iOS mirroring + floating toolbar | Multiple devices at once |
|:---:|:---:|
| <img src="assets/images/uniscrcpy_ios.png" width="300"> | <img src="assets/images/uniscrcpy.png" width="460"> |

| HarmonyOS NEXT mirroring (hosScrcpy) | Landscape: window follows rotation |
|:---:|:---:|
| <img src="assets/images/uniscrcpy_hn.png" width="300"> | <img src="assets/images/uniscrcpy_horizontal.png" width="460"> |

| Customize Shortcuts (saved per platform, drag to reorder) |
|:---:|
| <img src="assets/images/screen_android.png" width="460"> |

## 🚀 Quick Start

1. **Download** from [Releases](https://github.com/taxiao213/uniscrcpy/releases/latest)

   | Platform | Installer | Portable (with checksum) |
   |----------|-----------|--------------------------|
   | macOS Apple Silicon | `uniscrcpy-v<ver>-macOS-arm64.dmg` | `uniscrcpy-v<ver>-macOS-arm64.tar.gz` + `.sha256` |
   | macOS Intel | `uniscrcpy-v<ver>-macOS-x86_64.dmg` | `uniscrcpy-v<ver>-macOS-x86_64.tar.gz` + `.sha256` |
   | Windows x64 | `uniscrcpy-v<ver>-windows-x64-setup.exe` | `uniscrcpy-v<ver>-windows-x64.zip` + `.sha256` |
   | Windows prerequisites (optional) | `uniscrcpy-v<ver>-windows-prereq.tar.gz` + `.sha256` | Apple Device Support + VC++ runtime + one-click script |
   | Linux x86_64 | `uniscrcpy-v<ver>-linux-x64.deb` | `uniscrcpy-v<ver>-linux-x64.tar.gz` + `.sha256` |

   > **Installers**: drag-and-drop the dmg; run the setup.exe; double-click the deb or `sudo dpkg -i`.
   > **Portable**: extract and run — the whole folder IS the app (`uniscrcpy(.app)` plus README/LICENSE docs). Verify: `shasum -a 256 -c uniscrcpy-*.sha256`.
   > macOS gatekeeper: right-click → Open. Windows SmartScreen: More info → Run anyway.
   > ⚠️ **Controlling an iPhone from Windows?** Download the `windows-prereq` package, extract it and run
   > its `install-prereq.ps1` from an **elevated PowerShell** — installs Apple Device Support + VC++ runtime
   > in one shot (once; see [🪟 Windows Prerequisites](#-windows-prerequisites-required-for-iphone-control-on-windows)).
   > Android / HarmonyOS devices need no prerequisites — works out of the box.

2. **Plug in the phone** with a direct USB cable (no hubs)

   | Phone | Preparation |
   |-------|-------------|
   | Android | Developer options → USB debugging |
   | HarmonyOS NEXT | Developer options → USB debugging |
   | iPhone | Tap "Trust This Computer" + enable [Developer Mode](#-iphone-side-preparation); on Windows hosts install the [prerequisites](#-windows-prerequisites-required-for-iphone-control-on-windows) first |

3. **Double-click to mirror** — the device appears in the list; control it with keyboard & mouse

## 🔌 Connecting Devices

### Android

- **USB**: enable USB debugging → plug in → approve the prompt → appears automatically
- **Wireless debugging**: enable in developer options; device is discovered automatically

### HarmonyOS NEXT

- **USB**: Settings → Developer options → USB debugging → plug in
- **Wireless**: type the phone's `IP:port` into the "Wireless connect" box, or run
  `~/.uniscrcpy/tools/<platform>/hdc tconn 192.168.x.x:port`

> Wireless bandwidth is limited by WLAN — prefer USB for high frame rates.

### 🍎 iPhone Side Preparation

1. Plug in via USB and tap **"Trust This Computer"**
2. **Settings → Privacy & Security → Developer Mode** → enable and reboot (required)
3. The developer disk image (DDI) needs **no manual mounting**: the daemon handles it, and the
   DDI lives on the phone — switching computers requires no remount

   macOS / Linux hosts: works out of the box. Windows hosts: one-time prerequisites below.

## 🪟 Windows Prerequisites (required for iPhone control on Windows)

Two system components, **installed once** — shipped with every Release (grab
`uniscrcpy-v<ver>-windows-prereq.tar.gz` from the release assets; it contains everything below). The
same files also live in the repo at [`installer/windows/`](installer/windows/) (checksums in `SHA256SUMS.txt`):

| Component | Purpose |
|-----------|---------|
| **Apple Mobile Device Support** (AMDS x64) | iPhone USB enumeration + the `Apple Mobile Device Service` |
| **VC++ 2015-2022 x64 Runtime** | MSVC runtime needed by the iPhone daemon |

**Option 1 (recommended)** — PowerShell as Administrator, cd into `installer\windows`:

```powershell
Set-ExecutionPolicy -Scope Process Bypass
.\install-prereq.ps1    # hash check → silent install → service check
```

**Option 2** — run `AppleMobileDeviceSupport64.msi` then `vc_redist.x64.exe` manually.

**Option 3** — official sources: [AMDS](https://support.apple.com/zh-cn/ht204081) · [VC++](https://aka.ms/vs/17/release/vc_redist.x64.exe).

**Verify**: `Get-Service "Apple Mobile Device Service"` should be Running; **unplug/replug** the cable afterwards to trigger enumeration.

> ⚠️ Do not mix the Microsoft-Store Apple Devices/iTunes with classic AMDS (known upstream conflict).
> ℹ️ iPhone control runs the bundled iphone-control daemon (wind) **automatically** — no manual download or start needed.

## 🖱️ Usage

**Mirror window**: left click = touch (follows the finger) · right click = Back · middle click = Home ·
wheel = scroll · floating toolbar: pin / screenshot / rotate / power / volume± / paste / type text /
navigation keys (open **Menu → Customize Shortcuts** to add, remove, and drag-reorder middle buttons per platform with live sync across open windows).

**Shortcuts** (⌘ on macOS, Ctrl on Win/Linux):

| Key | Action | Key | Action |
|-----|--------|-----|--------|
| `⌘T` | Pin window | `⇧⌘S` | Screenshot (`~/Pictures/uniscrcpy/`) |
| `⌘R` | Rotate | `⌘I` | Type text (CJK / multiline) |
| `⌘V` | Paste to device | `⌘⌫` | Back |
| `⇧⌘H` | Home | `⇧⌘O` | Recent apps |
| `⇧⌘=` / `⌘-` | Volume up / down | | |

**Mirror settings**: resolution / bitrate / fps apply to **new sessions** (they are device-side
encoder start-up parameters — reconnect after changing; iOS stream parameters are device-decided).

**Batch control**: select devices (no session needed) and broadcast screenshot / back / home /
recents / volume / screen-off. Android: full set; iOS: via the local daemon (screen-off = lock;
no system Back/Recents keys on iPhone).

**CLI**: `uniscrcpy --serial <sn> --bit-rate 30 --fps 60` · `--no-control` for view-only · `--help`.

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

- **Unified platform SPI**: three adapters implement one interface set (video / control / text /
  clipboard / capabilities) — zero platform branching in UI and session layers
- **Decode pipeline**: raw-stream multithreaded avcodec, parameter-set change rebuild,
  reference-chain resync gate (anti-artifacting), dropped-frame → keyframe request
- **Signature-free iOS channel**: RemotePairing userspace tunnel + system HID injection
  (verified on iOS 27+); on Windows the Rust "wind" daemon carries all device-side capability
- **Encoding parameters**: Android/Harmony receive max_size/bitrate/fps (Harmony via integer
  scale ratio mapping); iOS receives the native stream (device-decided; only keyframe requests)
- **Zero-dependency distribution**: JRE / adb / hdc / go-ios / iphone-control / hosScrcpy /
  scrcpy-server are filtered per target platform into each package (build inputs live in-repo;
  provenance & hashes: `src/main/resources/iphone-control/PROVENANCE.md`)
- **CI/CD**: GitHub Actions four-platform matrix; tag-triggered auto Release; release body =
  `docs/RELEASE_NOTES_v<version>.md` (fixed naming convention)
- Stack: Java + JavaFX 21 + JavaCPP(FFmpeg)

## ❓ FAQ

| Symptom | Fix |
|---------|-----|
| iPhone not detected (Windows) | AMDS service Running? → **unplug/replug** the cable → did you tap "Trust"? |
| "Developer Mode is disabled" on iPhone | Settings → Privacy & Security → Developer Mode → enable & reboot |
| Android/Harmony device missing | USB debugging on? approve the "Allow debugging" prompt on the phone |
| Windows installer says "another version is installed" | Same-version reinstall: uninstall the old one first (Settings → Apps); upgrading to a newer version replaces it automatically |
| Black screen after phone locks | The lock screen is a secure surface no capture API can read — unlock the phone, mirroring resumes; use Smart Unlock for fixed workstations |
| Lag / low FPS | Prefer USB; lower the bitrate; keep phone and PC on the same healthy WLAN |
| macOS "cannot be verified" | Right-click → Open (no paid notarization yet) |

## 🔒 Privacy & Security

- All traffic stays on **your USB bus / LAN** — no servers, no telemetry
- Pairing material stored locally (`~/.uniscrcpy/`); screenshots/recordings saved only on your machine

## 🧭 Roadmap

- [ ] Device farm (grouped multi-device management, batch install & screenshots)
- [ ] In-mirror AI agent (drive phones with natural language)
- [ ] Windows finishing touches: daemon boot persistence & device-event awareness (bundled + auto-start shipped in v1.0.0)
- [ ] Three-platform parity: iOS file transfer, audio forwarding on all three, two-way clipboard, remote mirroring & stream relay

## ⚠️ Known Limitations

- AirPlay mirroring supports audio forwarding (AAC-ELD / AAC-LC / ALAC / PCM); Android supports AAC audio; HarmonyOS has no audio yet
- iOS and HarmonyOS clipboard sync is currently **host → device** only (system restrictions prevent reading phone clipboard over USB); Android supports two-way sync
- iOS stream parameters are device-decided (resolution/bitrate/fps not adjustable); iOS 16 and below can use AirPlay screen mirroring
- iOS & Harmony control is single-session exclusive; multi-window per device is Android-only
- Harmony resolution uses integer scale ratios (approximate tiers)
- HarmonyOS emulators and 32-bit Windows are not supported

## 📄 Versioning

Current: **v1.0.3** (see [docs/RELEASE_NOTES_v1.0.3.md](docs/RELEASE_NOTES_v1.0.3.md)). Full history: [CHANGELOG.md](CHANGELOG.md).
Migrating from hnscrcpy: independent apps — uninstall the old one; fresh data dir (`~/.uniscrcpy`, no migration).

## 📜 License

uniscrcpy's own code is licensed under **[Apache License 2.0](LICENSE)**,
`Copyright 2026 taxiao (https://github.com/taxiao213)`.

- **Attribution**: keep `LICENSE` and [THIRD-PARTY-NOTICES.md](THIRD-PARTY-NOTICES.md) verbatim; do not endorse derivatives as "official uniscrcpy"
- **Disclaimer**: provided "as is"; use mirroring/remote control at your own risk
- **Bundled Huawei components**: `hosScrcpy` jar and `hdc` binaries are © Huawei, **outside** this project's Apache-2.0 grant — personal study & research only, **no commercial use**; obtain Huawei licensing for commercial deployment. Rights holders: contact the author for immediate removal
- **Bundled Apple installer**: `installer/windows/AppleMobileDeviceSupport64.msi` is a verbatim copy of Apple's official package for convenient offline install; copyright remains Apple's — prefer official channels

Third-party dependency licenses: [THIRD-PARTY-NOTICES.md](THIRD-PARTY-NOTICES.md).

## 👤 Author

taxiao · WeChat Official Account **Ta Xiao (他晓)** · GitHub <https://github.com/taxiao213> · Email yin13753884368@163.com

## 💬 Community & Support

- **WeChat group**: follow the official account and reply "**他晓**" to get an invite

| <img src="assets/images/qrcode_gzh.jpg" width="170"><br>**Official Account** | <img src="assets/images/qrcode_group.jpg" width="170"><br>**User Group** | <img src="assets/images/qrcode_wechat.png" width="170"><br>**Personal WeChat** | <img src="assets/images/qrcode_ds.jpg" width="170"><br>**Support Us** |
| :---: | :---: | :---: | :---: |

> Release notes and tips are published on the WeChat account. Apache-2.0 — forks and custom builds welcome (keep attribution; commercial licensing by arrangement).
