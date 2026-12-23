# DeckPad v1.0.0

Low-latency Android precision touchpad and ANSI keyboard paired with a standalone Windows Desktop & System Tray Companion.

![DeckPad Split Mode Preview](https://raw.githubusercontent.com/MayankSutradhar0305/DeckPad/main/assets/screenshots/split-both-mode.png)

> **Release Status Notice:** Python unit tests (`13/13`), Android release build (`lintDebug` 0 errors), APK signature verification, local Windows `.exe` IPC smoke testing, on-device `testTouchpadEngineAndBtHidModifiers1To1` (`SM-T835`), and live USB `adb reverse tcp:5005` Companion TCP handshake passed. Clean-machine Windows 10/11 verification without Python, live interactive BT HID/SPP/Wi-Fi input sessions, and legacy Android 4.4–8.1 testing remain pending in [RELEASE_CHECKLIST.md](https://github.com/MayankSutradhar0305/DeckPad/blob/main/RELEASE_CHECKLIST.md).

## Highlights

- **3-Mode Unified HUD (`PAD | KEYS | BOTH`):** One-tap switching between touchpad, ergonomic ANSI keyboard, and split view, plus specialized portrait and handheld layouts.
- **Automatic Transport Switching:** Connects via USB ADB (lowest lag), Bluetooth HID (driverless on Android 9+), Bluetooth SPP (`API 19+`), or encrypted Wi-Fi without manual toggling.
- **Standalone Windows Companion:** Single `DeckPad-v1.0.0-Windows-x64.exe` executable with no separate Python installation required.

## What's New

- Added `PAD | KEYS | BOTH` top HUD switcher and long-press layout selector (*Trackpad Studio*, *Tablet Cockpit*, *Split Thumb*, *Tablet Portrait*).
- Added `AutoTransport` coordinator with single-active-injector guarantee across USB, Bluetooth HID, Bluetooth SPP, and Wi-Fi.
- Added multi-finger Windows Precision gestures (1F click/drag, 2F right-click/scroll/pinch, 3F Search/Task View/Show Desktop/App Switch, 4F Notifications/Virtual Desktops).
- Added encrypted Wi-Fi transport (`HKDF-SHA256`, `AES-256-CTR + HMAC-SHA256`) with QR ECDH P-256 and 8-character SPAKE2 pairing.
- Added per-app `.exe` shortcut profile switching and pre-cached haptic waveforms with a master Settings toggle.

## Improvements

- Added `10dp` gap-forgiving key hitboxes, `15.0U` landscape / `13.0U` portrait key widths, homing bars, and floating key previews.
- Added display cutout (`SHORT_EDGES`) safe insets and connection preservation across screen rotation.
- Shifted Windows Companion mDNS and ADB initialization onto background threads for fast GUI startup.

## Bug Fixes

- Fixed missed two-finger right-clicks on staggered finger landings (`12.5dp` deadzone and per-chord settle timer).
- Fixed generic modifier key mappings (`0x10`, `0x11`, `0x12`) over Bluetooth HID.
- Fixed Windows Companion startup blocking and tray minimize behavior.

## Installation

1. **Android:** Tap and install **`DeckPad-v1.0.0-Android.apk`**.
2. **Windows (Recommended 1-Click Installer):** Double-click **`DeckPad-v1.0.0-Windows-x64-Setup.exe`** (installs Desktop shortcut, Firewall rule, and launches automatically) — or run **`DeckPad-v1.0.0-Windows-x64.exe`** directly without installing. *(Not needed if using Bluetooth HID on Android 9+.)*
3. Follow the simple guide in [README.md](https://github.com/MayankSutradhar0305/DeckPad/blob/main/README.md) or [docs/SETUP_GUIDE.md](https://github.com/MayankSutradhar0305/DeckPad/blob/main/docs/SETUP_GUIDE.md).

## System Requirements

- **Android:** Android 4.4 or newer (`minSdk 19`, `targetSdk 34`); Android 9+ required for driverless Bluetooth HID mode.
- **Windows (Companion):** Windows 10 or Windows 11 (64-bit).

## Compatibility

- **Bluetooth HID:** Android 9+ (no Windows companion needed).
- **USB Mode:** Requires Android Platform Tools (`adb.exe`) on Windows (`PATH` or `%LOCALAPPDATA%\Android\Sdk\platform-tools\`).
- **Encrypted Wi-Fi:** Requires TCP `5005` / UDP `5006` allowed on Private networks in Windows Defender Firewall.

## Downloads

- `DeckPad-v1.0.0-Android.apk` — Signed Android APK (`com.deck.pad`, `versionCode 15`)
- `DeckPad-v1.0.0-Windows-x64-Setup.exe` — **1-Click Windows 10/11 Installer** (Desktop shortcut + Firewall + auto-launch)
- `DeckPad-v1.0.0-Windows-x64.exe` — Portable standalone Windows 64-bit EXE (no install needed)
- `DeckPad-v1.0.0-Source.zip` — Clean repository source archive
- `SHA256SUMS.txt` — SHA-256 checksums for all release files

## Checksums

Verify downloads against `SHA256SUMS.txt` (Android APK signing certificate SHA-256 fingerprint: `b9ee48adde6bae3fc7b038c8d3ac91f7ac0a55c08f193ae6b50b59f63052cbc6`).

```powershell
Get-FileHash DeckPad-v1.0.0-Android.apk, DeckPad-v1.0.0-Windows-x64.exe, DeckPad-v1.0.0-Source.zip -Algorithm SHA256
```

## Known Issues

- Clean-machine testing on fresh Windows 10/11 PCs without Python and interactive end-to-end validation over Bluetooth HID, SPP, and Wi-Fi QR pairing remain pending manual QA in [RELEASE_CHECKLIST.md](https://github.com/MayankSutradhar0305/DeckPad/blob/main/RELEASE_CHECKLIST.md).
- Standalone `.exe` is not Authenticode-signed and may trigger a Windows Defender SmartScreen prompt on first launch.

## Documentation

- [README](https://github.com/MayankSutradhar0305/DeckPad/blob/main/README.md)
- [Setup Guide](https://github.com/MayankSutradhar0305/DeckPad/blob/main/docs/SETUP_GUIDE.md)
- [Build Guide](https://github.com/MayankSutradhar0305/DeckPad/blob/main/docs/BUILD_GUIDE.md)
- [Troubleshooting](https://github.com/MayankSutradhar0305/DeckPad/blob/main/docs/TROUBLESHOOTING.md)

## Full Changelog

Initial public release: `v1.0.0` — [Release v1.0.0](https://github.com/MayankSutradhar0305/DeckPad/releases/tag/v1.0.0).
