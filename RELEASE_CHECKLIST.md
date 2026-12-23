# DeckPad Release Checklist

## Verified Checks (Build Host + SM-T835 Android 10 Device)
- [x] Windows Companion unit tests (`13/13` passed in `companion/test_*.py`)
- [x] Standalone Windows binary built (`DeckPad-v1.0.0-Windows-x64.exe`) and smoke-tested (`--background` IPC + icon generation + exit)
- [x] Signed Android release APK built (`DeckPad-v1.0.0-Android.apk`, `versionCode 15`, `versionName 1.0.0`) and verified (`apksigner verify --print-certs`, SHA-256 fingerprint `b9ee48adde6bae3fc7b038c8d3ac91f7ac0a55c08f193ae6b50b59f63052cbc6`)
- [x] Strict release signing enforced (release tasks fail without keystore; never falls back to debug key)
- [x] Source ZIP regenerated with forward-slash (`/`) paths (`DeckPad-v1.0.0-Source.zip`) and checksums verified (`SHA256SUMS.txt`)
- [x] Private keystores, passwords, and build caches excluded from repository
- [x] Installed signed `DeckPad-v1.0.0-Android.apk` on physical Android 10 tablet (`SM-T835`), verified UI launch (`BT HID` active status badge) and live USB `adb reverse tcp:5005` TCP `ESTABLISHED` connection to `DeckPad-v1.0.0-Windows-x64.exe`
- [x] Executed `LoqGestureDeviceTest#testTouchpadEngineAndBtHidModifiers1To1` on `SM-T835` (`PASSED`, `0.382s`; note `testLiveEndToEndAllLoqGesturesOverUsbToCompanion` requires active live Companion injection and was not run live against desktop UI)

## Remaining Manual Hardware & Repository Checks (Required Before Publishing)
- [ ] Run `DeckPad-v1.0.0-Windows-x64.exe` on a clean Windows 10 and clean Windows 11 PC without Python installed
- [ ] Verify Windows tray icon, minimize-to-tray, Pause/Resume, and Exit cleanly on secondary Windows machines
- [ ] Verify interactive cursor/keyboard input across Bluetooth HID (Android 9+), Bluetooth SPP (`API 19–27`), and encrypted Wi-Fi QR / 8-character SPAKE2 pairing
- [ ] Keep offline backup of `deckpad-release.jks` and credentials stored safely
- [ ] Confirm `MayankSutradhar0305/DeckPad` CI and Release workflows pass on GitHub Actions and publish draft release after owner QA sign-off
