# DeckPad

[![Download Android App](https://img.shields.io/badge/Download%20Android-DeckPad%20APK-00E5FF?style=for-the-badge&logo=android)](https://github.com/MayankSutradhar0305/DeckPad/releases/latest/download/DeckPad-v1.0.0-Android.apk)
[![Download Windows Installer](https://img.shields.io/badge/Download%20Windows-1--Click%20Installer-0078D6?style=for-the-badge&logo=windows)](https://github.com/MayankSutradhar0305/DeckPad/releases/latest/download/DeckPad-v1.0.0-Windows-x64-Setup.exe)

![DeckPad Banner](assets/banners/banner.png)

**Use your Android phone or tablet as a wireless touchpad and keyboard for your Windows PC.**

---

## Download (1-Click)

Pick your device below — downloads start right away:

| Device | What to Download | How to Use |
| :--- | :--- | :--- |
| **Android** *(4.4 or newer)* | [**Download DeckPad Android App (.apk)**](https://github.com/MayankSutradhar0305/DeckPad/releases/latest/download/DeckPad-v1.0.0-Android.apk) | Tap to install on your phone or tablet |
| **Windows 10 / 11** *(Recommended)* | [**Download DeckPad Windows Installer (Setup.exe)**](https://github.com/MayankSutradhar0305/DeckPad/releases/latest/download/DeckPad-v1.0.0-Windows-x64-Setup.exe) | Double-click once — creates Desktop icon & Firewall rule |
| **Windows** *(No Install / Portable)* | [**Download Portable DeckPad (.exe)**](https://github.com/MayankSutradhar0305/DeckPad/releases/latest/download/DeckPad-v1.0.0-Windows-x64.exe) | Double-click to run right away without installing |

👉 See all files and checksums on [**Releases**](https://github.com/MayankSutradhar0305/DeckPad/releases).

---

## Easy Setup (Windows + Android)

### Step 1 — Install on Android (1 Minute)
1. On your Android phone or tablet, tap **Download DeckPad Android App (.apk)** above.
2. Open the downloaded file from **Notifications** or **Downloads** and tap **Install**.
   *(If Android asks for permission, tap **Settings** and turn on **Allow from this source** once.)*

### Step 2 — Install on Windows (1 Click)
> **Skip this step** if your phone/tablet runs **Android 9 or newer** and you only want **Bluetooth**!

1. Click **Download DeckPad Windows Installer (Setup.exe)** above.
2. Double-click the downloaded file and click **Install → Finish**.
   *(If Windows shows a blue "Windows protected your PC" box, click **More info → Run anyway**.)*
3. DeckPad adds a shortcut to your Desktop and opens automatically.

---

## Step 3 — Connect Them (Pick Any One)

### Option A — Bluetooth (No Windows App Needed on Android 9+)
1. Turn **Bluetooth ON** on both Windows and Android.
2. On Windows, open **Settings > Bluetooth & devices > Add device** and pair your Android device.
3. Open **DeckPad** on Android — your mouse and keyboard work automatically.

### Option B — Wi-Fi (1-Scan QR Code)
1. Make sure both devices are on the **same Wi-Fi**.
2. Open **DeckPad** on your Windows PC (it displays a QR code).
3. Open **DeckPad** on Android, tap **LINK**, and scan the QR code *(or type the 8-character code)*.

### Option C — USB Cable (Lowest Delay)
1. Install Android **Platform Tools (`adb`)** on Windows and turn on **USB Debugging** on Android.
2. Plug in a USB data cable and open **DeckPad** on both devices — USB connects automatically.

---

## Quick Controls

| Touchpad Gesture | Windows Action |
| :--- | :--- |
| **1 Finger Tap / Double-Tap & Slide** | Left-click / Drag |
| **2 Finger Tap** | Right-click |
| **2 Finger Slide / Pinch** | Scroll / Zoom |
| **3 Finger / 4 Finger Swipes** | Switch apps, Task View, Show Desktop |

---

## Screenshots

| Split View (`PAD + KEYS`) | Full Touchpad | Windows Companion |
| :---: | :---: | :---: |
| ![Split Mode](assets/screenshots/split-both-mode.png) | ![Trackpad Studio](assets/screenshots/touchpad.png) | ![Windows Companion](assets/screenshots/windows-companion.png) |

| Full Keyboard | Wi-Fi / QR Pairing Screen |
| :---: | :---: |
| ![Keyboard](assets/screenshots/keyboard.png) | ![Connection](assets/screenshots/connection-pairing.png) |

---

## Quick Help

- **Windows won't connect over Wi-Fi?** Run the **Windows Installer (Setup.exe)** once (or allow TCP `5005` / UDP `5006` in Windows Defender Firewall on Private networks).
- **Closing Windows DeckPad (`X`) hides it:** Look near the Windows clock (system tray) — double-click the DeckPad icon to reopen it, or right-click to exit completely.
- **Android 4.4–8.1 device:** Use Wi-Fi or USB with the Windows app (Bluetooth HID requires Android 9+).

---

<details>
<summary><strong>More Documentation &amp; Developer Links</strong></summary>

- Detailed Setup Guide: **[docs/SETUP_GUIDE.md](docs/SETUP_GUIDE.md)**
- Troubleshooting: **[docs/TROUBLESHOOTING.md](docs/TROUBLESHOOTING.md)**
- Build from Source (JDK / Android SDK / PyInstaller): **[docs/BUILD_GUIDE.md](docs/BUILD_GUIDE.md)**
- Release QA Checklist: **[RELEASE_CHECKLIST.md](RELEASE_CHECKLIST.md)**
- Changelog: **[CHANGELOG.md](CHANGELOG.md)** | Security: **[SECURITY.md](SECURITY.md)** | License: **[LICENSE](LICENSE)** (MIT)

</details>
