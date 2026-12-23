# Building DeckPad from Source

---

## 1. Android Application (`android/`)

### Requirements
- **OS:** Windows, macOS, or Linux
- **JDK:** JDK 17 (`JAVA_HOME`)
- **Android Studio:** Ladybug or newer (optional for CLI builds)
- **Android SDK:** `compileSdk 34`, `build-tools 34.0.0`, `minSdk 19`
- **Gradle / Kotlin:** Gradle `8.9` wrapper (`./gradlew`), AGP / Kotlin `2.0.21`

### Build Debug APK
```bash
cd android
./gradlew assembleDebug
```
Output: `android/app/build/outputs/apk/debug/app-debug.apk`

### Run Android Lint
```bash
cd android
./gradlew lintDebug
```

### Build Signed Release APK
Release builds intentionally fail if no release keystore is provided, preventing accidental debug-signed updates.

```powershell
$env:KEYSTORE_FILE = "../keystore/deckpad-release.jks"
$env:KEYSTORE_PASSWORD = "<store-password>"
$env:KEY_ALIAS = "deckpad"
$env:KEY_PASSWORD = "<key-password>"

cd android
.\gradlew.bat assembleRelease
```
Output: `android/app/build/outputs/apk/release/app-release.apk`

Verify signature:
```powershell
& "$env:LOCALAPPDATA\Android\Sdk\build-tools\34.0.0\apksigner.bat" verify --print-certs app\build\outputs\apk\release\app-release.apk
```

---

## 2. Windows Companion (`companion/`)

### Requirements
- **OS:** Windows 10 or Windows 11 (64-bit) — uses Win32 `SendInput` and Winsock2 `AF_BTH`
- **Python:** Python 3.12+ (`python` and `pythonw`)
- **Dependencies:** `cryptography>=42.0`, `pystray>=0.19`, `zeroconf>=0.132`, `qrcode>=7.4`, `Pillow>=10.0`

### Install Dependencies & Run from Source
```powershell
pip install -r companion/requirements.txt
python -m companion.main
```

### Run Unit Tests
```powershell
python -m unittest companion/test_desktop_app.py companion/test_phase1a.py companion/test_phase1b.py companion/test_phase3.py companion/test_phase4.py -v
```

### Package Standalone Executable
```powershell
pip install pyinstaller
python -m companion.assets.generate_icons
python -m PyInstaller --noconfirm --clean --onefile --noconsole `
  --name DeckPad-v1.0.0-Windows-x64 `
  --icon companion/assets/deckpad.ico `
  --hidden-import pystray._win32 `
  --hidden-import PIL._tkinter_finder `
  companion_entry.py
```
Output: `dist/DeckPad-v1.0.0-Windows-x64.exe`

### Build 1-Click Windows Setup Installer (Inno Setup 6)
```powershell
ISCC.exe "/DAppVersion=1.0.0" "/DRepoRoot=$(Get-Location)" `
  "/DExePath=$(Get-Location)\dist\DeckPad-v1.0.0-Windows-x64.exe" `
  "/DOutputDir=$(Get-Location)\dist_release" `
  "/DOutputBase=DeckPad-v1.0.0-Windows-x64-Setup" `
  packaging\windows\DeckPad.iss
```
Output: `dist_release/DeckPad-v1.0.0-Windows-x64-Setup.exe`
