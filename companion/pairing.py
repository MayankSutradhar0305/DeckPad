"""Pairing manager: 128-bit QR secret + ECDH P-256, SPAKE2 short code, USB provisioning, and pairing-only rate limiting."""
import base64
import hashlib
import hmac
import json
import os
import secrets
import socket
import threading
import time
import urllib.parse
from typing import Callable, Optional

from cryptography.hazmat.primitives import serialization
from cryptography.hazmat.primitives.asymmetric import ec

from .crypto_session import hkdf_sha256, spake2_server_step


def default_storage_path() -> str:
    appdata = os.environ.get("APPDATA") or os.path.expanduser("~")
    folder = os.path.join(appdata, "DeckPad")
    os.makedirs(folder, exist_ok=True)
    return os.path.join(folder, "paired_devices.json")


def get_lan_ipv4s() -> list[str]:
    ips: list[str] = []
    try:
        u = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
        u.connect(("8.8.8.8", 80))
        primary = u.getsockname()[0]
        u.close()
        if primary and not primary.startswith("127."):
            ips.append(primary)
    except OSError:
        pass
    try:
        for res in socket.getaddrinfo(socket.gethostname(), None, socket.AF_INET):
            ip = res[4][0]
            if ip and not ip.startswith("127.") and ip not in ips:
                ips.append(ip)
    except OSError:
        pass
    return ips or ["127.0.0.1"]


class PairingManager:
    def __init__(
        self,
        storage_path: Optional[str] = None,
        tcp_port: int = 5005,
        udp_port: int = 5006,
        host_name: Optional[str] = None,
        on_change: Optional[Callable[[], None]] = None,
    ) -> None:
        self.storage_path = storage_path or default_storage_path()
        self.tcp_port = tcp_port
        self.udp_port = udp_port
        self.host_name = host_name or socket.gethostname() or "Windows-PC"
        self.on_change = on_change
        self._lock = threading.Lock()

        self._devices: dict[str, dict] = {}
        self._server_id: str = ""
        self._load()

        # Active single-use pairing state
        self._pair_secret: bytes = b""
        self._spake_code: str = ""
        self._expires_at: float = 0.0
        self._fail_count: int = 0
        self._locked_until: float = 0.0
        self._pending_spake: dict[str, dict] = {}

        self.rotate_challenge(ttl_seconds=120.0)

    def _load(self) -> None:
        if os.path.isfile(self.storage_path):
            try:
                with open(self.storage_path, "r", encoding="utf-8") as f:
                    data = json.load(f)
                self._server_id = data.get("server_id") or secrets.token_hex(8)
                self._devices = data.get("devices") or {}
                return
            except Exception:
                pass
        self._server_id = secrets.token_hex(8)
        self._devices = {}
        self._save()

    def _save(self) -> None:
        parent = os.path.dirname(self.storage_path)
        if parent:
            os.makedirs(parent, exist_ok=True)
        with open(self.storage_path, "w", encoding="utf-8") as f:
            json.dump({"server_id": self._server_id, "devices": self._devices}, f, indent=2)

    @property
    def server_id(self) -> str:
        return self._server_id

    def rotate_challenge(self, ttl_seconds: float = 120.0) -> tuple[str, str]:
        with self._lock:
            self._pair_secret = os.urandom(16)  # 128-bit secret for QR
            alphabet = "23456789ABCDEFGHJKLMNPQRSTUVWXYZ"
            self._spake_code = "".join(secrets.choice(alphabet) for _ in range(8))
            self._expires_at = time.monotonic() + ttl_seconds
            self._pending_spake.clear()
            secret_b64 = base64.urlsafe_b64encode(self._pair_secret).decode("ascii").rstrip("=")
            code = self._spake_code
        if self.on_change:
            self.on_change()
        return secret_b64, code

    def get_pairing_info(self) -> dict:
        with self._lock:
            now = time.monotonic()
            rem = max(0, int(self._expires_at - now))
            lock_rem = max(0, int(self._locked_until - now))
            secret_b64 = (
                base64.urlsafe_b64encode(self._pair_secret).decode("ascii").rstrip("=")
                if rem > 0 and self._pair_secret
                else ""
            )
            code = self._spake_code if rem > 0 else ""
        ips = get_lan_ipv4s()
        qr_uri = ""
        if secret_b64:
            params = urllib.parse.urlencode(
                {
                    "h": ",".join(ips),
                    "tp": self.tcp_port,
                    "up": self.udp_port,
                    "n": self.host_name,
                    "id": self._server_id,
                    "s": secret_b64,
                }
            )
            qr_uri = f"deckpad://pair?{params}"
        return {
            "ips": ips,
            "tcp_port": self.tcp_port,
            "udp_port": self.udp_port,
            "host_name": self.host_name,
            "server_id": self._server_id,
            "spake_code": code,
            "qr_uri": qr_uri,
            "ttl_remaining": rem,
            "locked_remaining": lock_rem,
        }

    def list_devices(self) -> list[dict]:
        with self._lock:
            return [
                {
                    "device_id": dev_id,
                    "name": info.get("name", dev_id),
                    "paired_at": info.get("paired_at", ""),
                    "mode": info.get("mode", "wifi"),
                }
                for dev_id, info in self._devices.items()
            ]

    def get_device_key(self, device_id: bytes) -> Optional[bytes]:
        hex_id = device_id.hex()
        with self._lock:
            info = self._devices.get(hex_id)
            if not info:
                return None
            return bytes.fromhex(info["key_hex"])

    def revoke_device(self, device_id_hex: str) -> bool:
        with self._lock:
            if device_id_hex in self._devices:
                del self._devices[device_id_hex]
                self._save()
                removed = True
            else:
                removed = False
        if removed and self.on_change:
            self.on_change()
        return removed

    def _check_rate_limit_locked(self) -> Optional[str]:
        now = time.monotonic()
        if now < self._locked_until:
            return f"Pairing rate-limited ({int(self._locked_until - now)}s)"
        if now > self._expires_at or not self._pair_secret:
            return "Pairing challenge expired; generate a new code"
        return None

    def _record_pair_failure_locked(self) -> None:
        self._fail_count += 1
        if self._fail_count >= 5:
            backoff = min(300.0, 30.0 * (2 ** (self._fail_count - 5)))
            self._locked_until = time.monotonic() + backoff
            self._expires_at = 0.0
            self._pair_secret = b""
            self._spake_code = ""
            self._pending_spake.clear()

    def _store_device_locked(self, device_id: bytes, name: str, device_key: bytes, mode: str) -> None:
        self._devices[device_id.hex()] = {
            "name": name,
            "key_hex": device_key.hex(),
            "mode": mode,
            "paired_at": time.strftime("%Y-%m-%d %H:%M:%S"),
        }
        self._save()
        self._fail_count = 0
        self._locked_until = 0.0

    def handle_qr_pair(
        self,
        device_id: bytes,
        device_name: str,
        client_pub_bytes: bytes,
        client_nonce: bytes,
        client_tag: bytes,
    ) -> tuple[bool, bytes, bytes, bytes, str]:
        """Verifies 128-bit QR secret + ECDH P-256 exchange."""
        with self._lock:
            err = self._check_rate_limit_locked()
            if err:
                return False, b"", b"", b"", err

            expected_tag = hmac.new(
                self._pair_secret,
                b"qr-c" + device_id + client_pub_bytes + client_nonce,
                hashlib.sha256,
            ).digest()
            if not hmac.compare_digest(client_tag, expected_tag):
                self._record_pair_failure_locked()
                return False, b"", b"", b"", "Invalid QR pairing secret"

            try:
                cli_pub = ec.EllipticCurvePublicKey.from_encoded_point(ec.SECP256R1(), client_pub_bytes)
                srv_priv = ec.generate_private_key(ec.SECP256R1())
                srv_pub_bytes = srv_priv.public_key().public_bytes(
                    serialization.Encoding.X962,
                    serialization.PublicFormat.UncompressedPoint,
                )
                shared = srv_priv.exchange(ec.ECDH(), cli_pub)
            except Exception:
                self._record_pair_failure_locked()
                return False, b"", b"", b"", "Invalid ECDH key"

            server_nonce = os.urandom(16)
            device_key = hkdf_sha256(
                ikm=shared,
                salt=self._pair_secret + client_nonce + server_nonce,
                info=b"deckpad-v1-pair-qr" + device_id,
                length=32,
            )
            server_tag = hmac.new(
                self._pair_secret,
                b"qr-s" + device_key + srv_pub_bytes + server_nonce,
                hashlib.sha256,
            ).digest()

            # Single-use secret consumed immediately on success
            self._pair_secret = b""
            self._spake_code = ""
            self._expires_at = 0.0
            self._store_device_locked(device_id, device_name, device_key, "qr")

        if self.on_change:
            self.on_change()
        return True, srv_pub_bytes, server_nonce, server_tag, ""

    def handle_spake_start(
        self,
        device_id: bytes,
        device_name: str,
        client_nonce: bytes,
        p_a_bytes: bytes,
    ) -> tuple[bool, bytes, bytes, bytes, str]:
        with self._lock:
            err = self._check_rate_limit_locked()
            if err:
                return False, b"", b"", b"", err
            code = self._spake_code
            try:
                srv_nonce, p_b_bytes, confirm_b, confirm_a, ke = spake2_server_step(
                    code=code,
                    device_id=device_id,
                    client_nonce=client_nonce,
                    p_a_bytes=p_a_bytes,
                )
            except Exception:
                self._record_pair_failure_locked()
                return False, b"", b"", b"", "Invalid SPAKE2 message"

            self._pending_spake[device_id.hex()] = {
                "name": device_name,
                "confirm_a": confirm_a,
                "key": ke,
                "ts": time.monotonic(),
            }
            return True, srv_nonce, p_b_bytes, confirm_b, ""

    def handle_spake_confirm(self, device_id: bytes, confirm_a: bytes) -> tuple[bool, str]:
        hex_id = device_id.hex()
        with self._lock:
            err = self._check_rate_limit_locked()
            if err:
                return False, err
            pending = self._pending_spake.pop(hex_id, None)
            if not pending:
                self._record_pair_failure_locked()
                return False, "No pending SPAKE2 exchange"
            if not hmac.compare_digest(confirm_a, pending["confirm_a"]):
                self._record_pair_failure_locked()
                return False, "Incorrect pairing code"

            self._pair_secret = b""
            self._spake_code = ""
            self._expires_at = 0.0
            self._store_device_locked(device_id, pending["name"], pending["key"], "spake2")

        if self.on_change:
            self.on_change()
        return True, ""

    def provision_usb_device(self, device_id: bytes, device_name: str) -> bytes:
        """Direct trusted key provisioning over physical USB loopback connection."""
        device_key = os.urandom(32)
        with self._lock:
            self._store_device_locked(device_id, device_name, device_key, "usb")
        if self.on_change:
            self.on_change()
        return device_key
