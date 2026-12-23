"""ADB USB Bridge supporting both `adb reverse` (Android 5.0+) and `adb forward` (Android 4.4 / Tab 4)."""
import os
import shutil
import socket
import subprocess
import threading
import time
from typing import Callable, Optional


def find_adb() -> Optional[str]:
    in_path = shutil.which("adb")
    if in_path:
        return in_path
    candidates = []
    for env_var in ("ANDROID_HOME", "ANDROID_SDK_ROOT"):
        root = os.environ.get(env_var)
        if root:
            candidates.append(os.path.join(root, "platform-tools", "adb.exe"))
    local = os.environ.get("LOCALAPPDATA")
    if local:
        candidates.append(os.path.join(local, "Android", "Sdk", "platform-tools", "adb.exe"))
    for c in candidates:
        if os.path.isfile(c):
            return c
    return None


class AdbUsbBridge:
    """Watches connected ADB devices and provisions reverse (SDK>=21) or forward (SDK<21) tunnels."""

    def __init__(
        self,
        device_port: int,
        on_outbound_socket: Callable[[socket.socket, str], None],
        log: Callable[[str], None] = print,
    ) -> None:
        self.device_port = device_port
        self.on_outbound_socket = on_outbound_socket
        self.log = log
        self.adb_path = find_adb()
        self._stop_event = threading.Event()
        self._thread: Optional[threading.Thread] = None
        self._devices: dict[str, dict] = {}
        self._next_forward_port = 5019
        self._lock = threading.Lock()

    def start(self) -> None:
        if not self.adb_path:
            self.log("[USB] adb.exe not found in PATH or Android SDK; manual adb reverse/forward still works.")
            return
        self.log(f"[USB] Watching ADB devices using {self.adb_path}")
        self._stop_event.clear()
        self._thread = threading.Thread(target=self._poll_loop, daemon=True, name="DeckPad-ADB-Watch")
        self._thread.start()

    def stop(self) -> None:
        self._stop_event.set()
        with self._lock:
            for info in self._devices.values():
                info["alive"] = False
            self._devices.clear()

    def _run_adb(self, *args: str, timeout: float = 8.0) -> tuple[int, str, str]:
        assert self.adb_path is not None
        creationflags = getattr(subprocess, "CREATE_NO_WINDOW", 0)
        proc = subprocess.run(
            [self.adb_path, *args],
            stdin=subprocess.DEVNULL,
            capture_output=True,
            text=True,
            timeout=timeout,
            close_fds=True,
            creationflags=creationflags,
        )
        return proc.returncode, proc.stdout.strip(), proc.stderr.strip()

    def _poll_loop(self) -> None:
        try:
            creationflags = getattr(subprocess, "CREATE_NO_WINDOW", 0)
            subprocess.run(
                [self.adb_path, "start-server"],
                stdin=subprocess.DEVNULL,
                stdout=subprocess.DEVNULL,
                stderr=subprocess.DEVNULL,
                timeout=12.0,
                close_fds=True,
                creationflags=creationflags,
            )
        except Exception:
            pass
        while not self._stop_event.is_set():
            try:
                rc, out, _ = self._run_adb("devices", "-l")
                if rc == 0:
                    seen: set[str] = set()
                    for line in out.splitlines()[1:]:
                        parts = line.strip().split()
                        if len(parts) >= 2 and parts[1] == "device":
                            serial = parts[0]
                            seen.add(serial)
                            self._ensure_device(serial)
                    with self._lock:
                        gone = [s for s in self._devices if s not in seen]
                        for s in gone:
                            self.log(f"[USB] Device disconnected: {s}")
                            self._devices[s]["alive"] = False
                            del self._devices[s]
            except Exception as exc:
                self.log(f"[USB] ADB poll error: {exc}")
            self._stop_event.wait(1.3)

    def _ensure_device(self, serial: str) -> None:
        with self._lock:
            if serial in self._devices:
                return
        sdk = self._query_sdk(serial)
        if sdk >= 21:
            rc, _, err = self._run_adb(
                "-s", serial, "reverse", f"tcp:{self.device_port}", f"tcp:{self.device_port}"
            )
            if rc == 0:
                self.log(f"[USB] {serial} (SDK {sdk}): adb reverse tcp:{self.device_port} ready")
                with self._lock:
                    self._devices[serial] = {"mode": "reverse", "sdk": sdk, "alive": True}
                return
            self.log(f"[USB] {serial} reverse failed ({err}); falling back to adb forward")

        # Android 4.4 (SDK 19, Tab 4) or reverse fallback: adb forward host_port -> device_port
        with self._lock:
            host_port = self._next_forward_port
            self._next_forward_port += 1
        rc, _, err = self._run_adb(
            "-s", serial, "forward", f"tcp:{host_port}", f"tcp:{self.device_port}"
        )
        if rc != 0:
            self.log(f"[USB] {serial} forward failed: {err}")
            return

        info = {"mode": "forward", "sdk": sdk, "host_port": host_port, "alive": True}
        with self._lock:
            self._devices[serial] = info
        self.log(
            f"[USB] {serial} (SDK {sdk}): adb forward tcp:{host_port} -> device 127.0.0.1:{self.device_port}"
        )
        threading.Thread(
            target=self._forward_connector_loop,
            args=(serial, host_port, info),
            daemon=True,
            name=f"DeckPad-Fwd-{serial}",
        ).start()

    def _query_sdk(self, serial: str) -> int:
        try:
            rc, out, _ = self._run_adb("-s", serial, "shell", "getprop", "ro.build.version.sdk")
            if rc == 0 and out.isdigit():
                return int(out)
        except Exception:
            pass
        return 19

    def _forward_connector_loop(self, serial: str, host_port: int, info: dict) -> None:
        while not self._stop_event.is_set() and info.get("alive"):
            sock: Optional[socket.socket] = None
            try:
                sock = socket.socket(socket.AF_INET, socket.SOCK_STREAM)
                sock.settimeout(1.2)
                sock.connect(("127.0.0.1", host_port))
                sock.setsockopt(socket.IPPROTO_TCP, socket.TCP_NODELAY, 1)
                self.on_outbound_socket(sock, f"usb-fwd:{serial}")
            except Exception:
                if sock is not None:
                    try:
                        sock.close()
                    except Exception:
                        pass
            self._stop_event.wait(0.7)
