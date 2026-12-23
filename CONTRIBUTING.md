# Contributing to DeckPad

Thank you for considering a contribution to DeckPad!

## Development Setup

- **Android:** Android Studio or JDK 17 + Android SDK (`compileSdk 34`, `build-tools 34.0.0`). Source lives in `android/`.
- **Windows Companion:** Windows 10/11 (64-bit) + Python 3.12+. Source lives in `companion/`.

See [docs/BUILD_GUIDE.md](docs/BUILD_GUIDE.md) for exact setup and build commands.

## Workflow

1. Fork the repository and create a branch from `main` (e.g., `fix/touchpad-scroll` or `feat/new-shortcut-deck`).
2. Make focused changes with clear, descriptive commit messages.
3. Keep existing communication opcodes (`companion/protocol.py` and `Protocol.kt`) backwards-compatible unless a major protocol bump is intended.
4. Never commit private keystores (`*.jks`), `keystore.properties`, `local.properties`, or personal tokens.

## Testing Before Opening a Pull Request

- **Android:** Run `cd android && ./gradlew assembleDebug lintDebug`
- **Windows Companion:** Run `python -m unittest companion/test_desktop_app.py companion/test_phase1a.py companion/test_phase1b.py companion/test_phase3.py companion/test_phase4.py -v`
- Describe the exact Android device(s), Windows version, and connection mode(s) tested in the pull request description.

## Reporting Bugs

Please open an issue using the **Bug Report** template and include your Android device model, Android OS version, Windows version, and connection mode (Bluetooth HID, USB, or Wi-Fi).
