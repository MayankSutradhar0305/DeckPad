# DeckPad

![Version](https://img.shields.io/badge/version-v1.0.0-00E5FF)
![Platform](https://img.shields.io/badge/platform-Android%20%7C%20Windows%20x64-1E293B)
![License](https://img.shields.io/badge/license-MIT-22C55E)

![DeckPad Banner](assets/banners/banner.png)

**Turn your Android phone or tablet into a low-latency touchpad and ANSI keyboard for Windows.**

DeckPad combines a pure `#000000` AMOLED multi-touch trackpad and ergonomic ANSI keyboard on Android with a lightweight Windows Companion app — supporting cable-free Bluetooth HID, USB ADB, and encrypted Wi-Fi.

---

## Feature Highlights

- **Precision Multi-Touch Trackpad:** Smooth cursor movement, tap-to-click, two-finger right-click/scroll/pinch-to-zoom, and 3- or 4-finger Windows shortcuts.
- **Ergonomic ANSI Keyboard:** `15.0U` landscape and `13.0U` portrait layouts, `10dp` gap-forgiving hitboxes, homing bars, Fn layer, and custom 8-slot shortcut bars.
- **Three Screen Modes (`PAD | KEYS | BOTH`):** One-tap top bar switching plus specialized layouts (*Trackpad Studio*, *Tablet Cockpit*, *Split Thumb*, *Tablet Portrait*).
- **Automatic Transport Priority:** Prefers USB when connected, falls back seamlessly to Bluetooth HID (Android 9+, no PC app needed), Bluetooth SPP (`API 19+`), or encrypted Wi-Fi.
- **Hardened Wi-Fi Security:** Per-session `HKDF-SHA256` keys, `AES-256-CTR + HMAC-SHA256`, replay sequence rejection, QR ECDH P-256, and SPAKE2 8-character pairing.
- **Tactile Haptics & Per-App Profiles:** Pre-cached haptic waveforms with a master Settings toggle, plus automatic shortcut switching based on your active Windows `.exe`.

---

## Screenshots

| Split Mode (`PAD + KEYS`) | Trackpad Studio |
| :---: | :---: |
| ![Split Mode](assets/screenshots/split-both-mode.png) | ![Trackpad Studio](assets/screenshots/touchpad.png) |

| Full Keyboard | Connection & QR Pairing | Windows Companion |
| :---: | :---: | :---: |
| ![Keyboard](assets/screenshots/keyboard.png) | ![Connection](assets/screenshots/connection-pairing.png) | ![Windows Companion](assets/screenshots/windows-companion.png) |

---

## Supported Platforms

| Component | Requirement |
| :--- | :--- |
| **Android App** | Android 4.4 or newer (`minSdk 19`, `targetSdk 34`); Android 9+ (API 28+) for driverless Bluetooth HID |
| **Windows Companion** | Windows 10 or Windows 11 (64-bit) — standalone `.exe` requires no separate Python install |

---

## Download & Installation

Download the release files from [**GitHub Releases**](https://github.com/MayankSutradhar0305/DeckPad/releases):
- `DeckPad-v1.0.0-Android.apk` — Signed Android application (`com.deck.pad`)
- `DeckPad-v1.0.0-Windows-x64.exe` — Standalone Windows Companion (needed only for USB, Wi-Fi, or Android 4.4–8.1 Bluetooth SPP)
- `SHA256SUMS.txt` — File verification checksums

---

## Quick Start

### Option A: Bluetooth HID (No PC App Needed — Android 9+)
1. Install **`DeckPad-v1.0.0-Android.apk`** on your Android device.
2. Pair your Android device with Windows in **Settings > Bluetooth & devices**.
3. Open **DeckPad** — it connects automatically as a wireless mouse and keyboard.

### Option B: Encrypted Wi-Fi or USB Cable
1. Install **`DeckPad-v1.0.0-Android.apk`** on Android and run **`DeckPad-v1.0.0-Windows-x64.exe`** on Windows.
2. **Wi-Fi:** Tap **LINK** in DeckPad and scan the QR code (or type the 8-character code) shown in the Windows Companion.
3. **USB:** Turn on **USB Debugging** on Android, install Android **Platform Tools (`adb`)** on Windows, and plug in a USB data cable.

👉 Step-by-step instructions: **[docs/SETUP_GUIDE.md](docs/SETUP_GUIDE.md)**

---

## Configuration & Controls

- **HUD Bar (`PAD | KEYS | BOTH`):** Tap to switch modes; long-press to choose specialized tablet or handheld layouts.
- **SETTINGS:** Configure touchpad sensitivity, acceleration curve, 3F/4F gesture actions, haptics ON/OFF, and preferred transport.
- **Profile Bar:** Tap to customize the 8 shortcut slots or map profiles to Windows `.exe` names.

---

## Compatibility & External Dependencies

- **Bluetooth HID mode:** Requires Android 9+ (`API 28+`). Older Android devices (4.4–8.1) fall back to Bluetooth SPP via the Windows Companion.
- **USB mode:** Requires Android **Platform Tools (`adb.exe`)** on Windows (`PATH` or `%LOCALAPPDATA%\Android\Sdk\platform-tools\`). Bluetooth HID and Wi-Fi do **not** require ADB.

---

## Troubleshooting

- **Wi-Fi pairing fails or times out:** Allow `DeckPad-v1.0.0-Windows-x64.exe` through **Windows Defender Firewall** on Private networks (TCP `5005`, UDP `5006`).
- **USB stays disconnected:** Confirm `adb devices` lists your device as `device` (not `unauthorized`).
- **Companion window disappeared:** Check the Windows System Tray (bottom-right near the clock) and double-click the DeckPad icon.

👉 Full symptom/cause/solution guide: **[docs/TROUBLESHOOTING.md](docs/TROUBLESHOOTING.md)**

---

## Build from Source

See **[docs/BUILD_GUIDE.md](docs/BUILD_GUIDE.md)** for JDK 17, Android SDK, Python 3.12, PyInstaller, unit test, and release signing commands.

---

## Release Checklist & Project Policies

- Release QA checklist: **[RELEASE_CHECKLIST.md](RELEASE_CHECKLIST.md)**
- Version history: **[CHANGELOG.md](CHANGELOG.md)**
- Contributing: **[CONTRIBUTING.md](CONTRIBUTING.md)**
- Security reporting: **[SECURITY.md](SECURITY.md)**
- License: **[LICENSE](LICENSE)** — MIT License
