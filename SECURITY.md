# Security Policy

## Supported Versions

| Version | Supported |
| :--- | :--- |
| `1.0.x` | Yes |

## Reporting a Vulnerability

DeckPad processes network packets (encrypted Wi-Fi TCP/UDP, mDNS discovery, pairing handshakes) and injects local Windows mouse/keyboard input (`SendInput`). Please report security vulnerabilities responsibly.

- **Do not** disclose exploit details in public GitHub issues or pull requests.
- Report vulnerabilities privately via GitHub's **Security > Advisories > Report a vulnerability** page on this repository.

### What to Include

- Affected component (Android client or Windows Companion) and version
- Transport affected (Wi-Fi pairing/session crypto, USB bridge, Bluetooth HID/SPP)
- Step-by-step reproduction instructions and potential impact

### Response Process

Reports are acknowledged as soon as practical, investigated in private, and addressed in a coordinated release with updated SHA-256 checksums.
