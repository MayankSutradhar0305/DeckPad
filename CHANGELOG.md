# Changelog

All notable changes to **DeckPad** are documented in this file.

The format follows [Keep a Changelog](https://keepachangelog.com/) and [Semantic Versioning](https://semver.org/).

## [Unreleased]

## [1.0.0] - 2026-12-23

### Added
- 3-mode HUD switcher (`PAD`, `KEYS`, `BOTH`) with tablet and portrait/handheld sub-layouts (`Trackpad Studio`, `Tablet Cockpit`, `Split Thumb`, `Tablet Portrait`).
- Auto-transport coordinator prioritizing USB ADB (`adb reverse` on API 21+, `adb forward` on API 19+), Bluetooth HID (Android 9+, no PC software required), Bluetooth RFCOMM SPP (`API 19+`), and encrypted Wi-Fi.
- Windows multi-touch gesture engine (1F tap/drag, 2F right-click/scroll/pinch, 3F Search/Task View/Show Desktop/App Switch, 4F Notifications/Virtual Desktops).
- Encrypted Wi-Fi transport (`HKDF-SHA256`, `AES-256-CTR + HMAC-SHA256`, 128-bit QR ECDH P-256 and RFC 9382 P-256 SPAKE2 8-character pairing, replay sequence protection).
- Editable 8-slot shortcut bars with automatic foreground `.exe` profile switching.
- Standalone Windows Companion executable (`DeckPad-v1.0.0-Windows-x64.exe`) and 1-click Windows Setup Installer (`DeckPad-v1.0.0-Windows-x64-Setup.exe`) with Start Menu/Desktop shortcuts, optional firewall helper, system tray controls, and single-instance IPC.

### Changed
- Improved typing accuracy with `15.0U` landscape / `13.0U` portrait ANSI key proportions, `10dp` gap-forgiving hitboxes, homing ridges, and floating key previews.
- Updated Android `MainActivity` to handle display cutouts (`SHORT_EDGES`) safely and preserve connections across screen rotation.
- Updated `generate_icons.py` and `desktop_shortcut.py` to support frozen standalone execution using `%LOCALAPPDATA%\DeckPad\assets`.
- Updated release signing configuration to fail explicitly when keystore credentials are absent instead of falling back to debug signing.

### Fixed
- Fixed missed two-finger right-clicks on staggered finger landings (`12.5dp` deadzone and per-chord settle timer).
- Fixed generic modifier key mappings (`0x10`, `0x11`, `0x12`) in Bluetooth HID mode.
- Fixed Windows Companion startup delay by moving mDNS registration and ADB startup off the GUI startup thread.
