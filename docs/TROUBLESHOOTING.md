# DeckPad Troubleshooting Guide

---

## Windows Companion

### Companion window closed or disappeared
- **Symptom:** Clicking `X` or Minimize hides the window, and launching again opens the existing instance.
- **Possible Cause:** DeckPad Companion minimizes to the **Windows System Tray** so USB/Wi-Fi input keeps running without taking taskbar space.
- **Solution:** Click the `^` overflow chevron near the Windows clock, double-click the **DeckPad** icon to reopen the control window, or right-click and choose **End Task / Exit DeckPad**.

### Windows Defender SmartScreen blocks `DeckPad-v1.0.0-Windows-x64.exe`
- **Symptom:** Windows shows *"Windows protected your PC"* on first launch.
- **Possible Cause:** The standalone executable is not Authenticode code-signed with a commercial Windows EV certificate.
- **Solution:** Verify the file hash against `SHA256SUMS.txt`, click **More info > Run anyway**, or run directly from Python source using [BUILD_GUIDE.md](BUILD_GUIDE.md).

### Windows Companion won't launch on a fresh Windows PC
- **Symptom:** Double-clicking the `.exe` exits silently or fails to unpack.
- **Possible Cause:** Blocked by endpoint antivirus quarantine, read-only `%TEMP%`, or missing Microsoft Visual C++ runtime on older Windows 10 builds.
- **Solution:** Allow the binary in your antivirus exclusions, verify write access to `%TEMP%` and `%LOCALAPPDATA%`, or install the standard Microsoft VC++ 2015–2022 Redistributable (x64).

---

## Wi-Fi Pairing & Connection

### QR code or 8-character pairing code times out
- **Symptom:** Android scans the QR code or sends the 8-character code, then fails to connect.
- **Possible Cause:**
  1. Windows Firewall is blocking incoming TCP `5005` / UDP `5006`.
  2. The pairing challenge expired (120-second single-use TTL) or entered lockout after repeated failures.
  3. Devices are on different subnets or a Wi-Fi network with AP/client isolation enabled.
- **Solution:**
  1. Allow `DeckPad-v1.0.0-Windows-x64.exe` in **Windows Defender Firewall** for **Private** networks.
  2. Click **Generate New QR & Code** in the Companion window.
  3. Connect both devices to the same private Wi-Fi router (not a guest hotspot).

---

## USB Connection

### USB link stays disconnected even with cable plugged in
- **Symptom:** DeckPad remains on Bluetooth/Wi-Fi and never promotes to USB.
- **Possible Cause:**
  1. Android **USB Debugging** is disabled, or the RSA prompt was not accepted.
  2. `adb.exe` (Android Platform Tools) is not installed on Windows.
  3. Cable is charge-only (missing USB data lines).
- **Solution:**
  1. Install Android Platform Tools and ensure `adb.exe` is on `PATH` or in `%LOCALAPPDATA%\Android\Sdk\platform-tools\`.
  2. Run `adb devices` in PowerShell and verify your device shows `device` (not `unauthorized` or missing).
  3. Try a verified USB data cable.

---

## Bluetooth Connection

### Bluetooth HID fails to connect or stops sending input
- **Symptom:** Bluetooth status stays disconnected or Windows ignores input.
- **Possible Cause:**
  1. Device is running Android 4.4–8.1 (`BluetoothHidDevice` requires Android 9+ / API 28+).
  2. Stale Windows Bluetooth bond state.
- **Solution:**
  1. On Android 9+, unpair the PC on Android and remove the device in **Windows Bluetooth Settings**, then pair again cleanly.
  2. On Android 4.4–8.1, run the Windows Companion and use **BT SPP**, USB, or Wi-Fi instead.
