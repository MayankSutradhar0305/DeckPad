# DeckPad Setup Guide

---

## 1. Install the Android App

1. Download **`DeckPad-v1.0.0-Android.apk`** onto your Android phone or tablet (Android 4.4 / API 19 or newer).
2. Open the APK file and allow **"Install unknown apps"** if prompted.

---

## 2. Choose Your Connection Method

### Method 1: Bluetooth HID (Android 9+ / API 28+ — No PC Software Required)
*Bluetooth HID uses Android's built-in `BluetoothHidDevice` profile introduced in Android 9.*
1. Enable **Bluetooth** on both your Windows PC and Android device.
2. On Windows, open **Settings > Bluetooth & devices > Add device** and pair your Android device.
3. Open **DeckPad** on Android and grant Bluetooth permission if prompted.
4. DeckPad registers as a Bluetooth mouse and keyboard and connects automatically.

> **Using Android 4.4–8.1 (`API 19–27`)?** Bluetooth HID is unavailable on Android 8.1 and older. Use **Encrypted Wi-Fi**, **USB**, or **Bluetooth SPP** with **`DeckPad-v1.0.0-Windows-x64.exe`** running on Windows instead.

### Method 2: Encrypted Wi-Fi (With Windows Companion)
*No USB cable or ADB required.*

1. Download and launch **`DeckPad-v1.0.0-Windows-x64.exe`** on Windows 10 or Windows 11.
   - If **Windows Defender SmartScreen** appears on first run, click **More info > Run anyway**.
   - When **Windows Firewall** prompts for access, check **Private networks** and click **Allow access** (TCP port `5005`, UDP port `5006`).
2. Ensure both devices are on the same Wi-Fi network (non-isolated).
3. In **DeckPad**, tap **LINK**, then scan the QR code displayed in the Windows Companion window or enter the **8-character pairing code**.

### Method 3: USB Cable (Lowest Lag)
*Requires Android Platform Tools (`adb.exe`) on Windows.*

1. Install **Android Platform Tools** on Windows and make sure `adb.exe` is in your `PATH` (or in `%LOCALAPPDATA%\Android\Sdk\platform-tools\`).
2. Enable **USB Debugging** on Android (*Settings > Developer options > USB debugging*).
3. Connect a **USB data cable** and tap **Allow USB debugging** on Android when prompted.
4. Run **`DeckPad-v1.0.0-Windows-x64.exe`** — DeckPad promotes USB automatically with zero duplicate input.

---

## 3. Default Gestures & Controls

| Input | Action |
| :--- | :--- |
| **1-Finger Tap / Double-Tap Drag** | Left-click / Drag |
| **2-Finger Tap** | Right-click |
| **2-Finger Slide / Pinch** | Scroll / Zoom (`Ctrl + Wheel`) |
| **3-Finger Tap** | Windows Search (`Win + S`) or Middle-Click (configurable) |
| **3-Finger Swipe Left / Right** | Switch Apps (`Alt + Tab` / `Alt + Shift + Tab`) |
| **3-Finger / 4-Finger Swipe Up / Down** | Task View (`Win + Tab`) / Show Desktop (`Win + D`) |
| **4-Finger Tap** | Notification Center (`Win + N`) or Quick Settings (`Win + A`) |
| **4-Finger Swipe Left / Right** | Switch Virtual Desktops (`Ctrl + Win + Left/Right`) |

---

## 4. Windows Companion Tray Behavior

- Clicking **`X`** or **Minimize** hides the Companion into the **Windows System Tray** (near the clock) so background connections keep running.
- Double-click the tray icon to reopen the pairing window, or right-click and select **End Task / Exit DeckPad** to close completely.
