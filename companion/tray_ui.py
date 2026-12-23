"""Windows Desktop Control Center & System Tray App for DeckPad Companion."""
import atexit
import ctypes
import hmac
import json
import os
import secrets
import socket
import threading
import tkinter as tk
from typing import Optional

from PIL import Image, ImageTk
import pystray
import qrcode

from .assets.generate_icons import ensure_assets
from .server import DeckPadServer

APP_USER_MODEL_ID = "DeckPad.Companion.v1"
IPC_STATE_DIR = os.path.join(os.environ.get("LOCALAPPDATA") or os.path.expanduser("~"), "DeckPad")
IPC_STATE_FILE = os.path.join(IPC_STATE_DIR, "instance.json")


def set_windows_app_id() -> None:
    try:
        ctypes.windll.shell32.SetCurrentProcessExplicitAppUserModelID(APP_USER_MODEL_ID)
    except Exception:
        pass


def send_instance_command(cmd: str, timeout: float = 0.8) -> bool:
    """Signals an already-running GUI Companion instance on localhost. Returns True if handled."""
    if not os.path.isfile(IPC_STATE_FILE):
        return False
    try:
        with open(IPC_STATE_FILE, "r", encoding="utf-8") as f:
            data = json.load(f)
        port = int(data["port"])
        token = str(data["token"])
    except Exception:
        return False

    try:
        with socket.create_connection(("127.0.0.1", port), timeout=timeout) as sock:
            msg = json.dumps({"token": token, "cmd": cmd}).encode("utf-8")
            sock.sendall(msg)
            resp = sock.recv(64)
            return resp == b"OK"
    except OSError:
        return False


def make_tray_icon_image(server_on: bool = True, connected: bool = False) -> Image.Image:
    from .assets.generate_icons import render_deckpad_icon

    return render_deckpad_icon(size=64, active=server_on, connected=connected)


class CompanionTrayApp:
    def __init__(self, server: DeckPadServer, show_on_start: bool = True) -> None:
        self.server = server
        self._show_on_start = show_on_start
        self._tk_root: Optional[tk.Tk] = None
        self._ui_open = False
        self._qr_photo: Optional[ImageTk.PhotoImage] = None
        self._tray: Optional[pystray.Icon] = None
        self._ipc_sock: Optional[socket.socket] = None
        self._ipc_token = secrets.token_hex(16)
        self._quitting = False
        self._ico_path, self._png_on_path, _ = ensure_assets()
        atexit.register(self._cleanup_ipc)

    def run(self) -> None:
        set_windows_app_id()
        self._start_ipc_listener()
        self.server.on_status_change = self._notify_ui_refresh

        root = tk.Tk()
        root.withdraw()
        self._tk_root = root
        self._apply_window_icon(root)

        menu = pystray.Menu(
            pystray.MenuItem("Open DeckPad Control", self._tray_open, default=True),
            pystray.MenuItem(self._tray_toggle_label, self._tray_toggle_server),
            pystray.MenuItem("New Pairing Code / QR", self._tray_new_code),
            pystray.MenuItem("End Task / Exit DeckPad", self._tray_quit),
        )
        self._tray = pystray.Icon(
            "DeckPad",
            make_tray_icon_image(server_on=True, connected=False),
            "DeckPad Companion (Starting...)",
            menu,
        )
        threading.Thread(target=self._tray.run, daemon=True, name="DeckPad-Tray").start()
        threading.Thread(target=self._start_server_async, daemon=True, name="DeckPad-SrvInit").start()

        if self._show_on_start:
            root.after(40, self._open_control_window)

        try:
            root.mainloop()
        finally:
            self._cleanup_ipc()
            self.server.stop()
            try:
                root.destroy()
            except Exception:
                pass

    def _start_server_async(self) -> None:
        if not self._quitting:
            self.server.start_background()
            self._notify_ui_refresh()

    def _tray_toggle_label(self, _item) -> str:
        return "Pause / Turn Server OFF" if self.server.is_running else "Resume / Turn Server ON"

    def _start_ipc_listener(self) -> None:
        os.makedirs(IPC_STATE_DIR, exist_ok=True)
        sock = socket.socket(socket.AF_INET, socket.SOCK_STREAM)
        sock.bind(("127.0.0.1", 0))
        sock.listen(8)
        sock.settimeout(0.6)
        self._ipc_sock = sock
        port = sock.getsockname()[1]
        with open(IPC_STATE_FILE, "w", encoding="utf-8") as f:
            json.dump({"port": port, "token": self._ipc_token, "pid": os.getpid()}, f)

        def _ipc_loop() -> None:
            while not self._quitting and self._ipc_sock is sock:
                try:
                    cli, _ = sock.accept()
                except TimeoutError:
                    continue
                except OSError:
                    break
                with cli:
                    try:
                        cli.settimeout(1.0)
                        raw = cli.recv(512)
                        req = json.loads(raw.decode("utf-8"))
                        if not hmac.compare_digest(str(req.get("token", "")), self._ipc_token):
                            continue
                        cmd = req.get("cmd", "")
                        if cmd == "SHOW" and self._tk_root is not None:
                            self._tk_root.after(0, self._open_control_window)
                            cli.sendall(b"OK")
                        elif cmd == "HIDE" and self._tk_root is not None:
                            self._tk_root.after(0, self._hide_to_tray)
                            cli.sendall(b"OK")
                        elif cmd == "TOGGLE_SERVER" and self._tk_root is not None:
                            self._tk_root.after(0, self._toggle_server)
                            cli.sendall(b"OK")
                        elif cmd == "TOGGLE_POWER" and self._tk_root is not None:
                            self._tk_root.after(0, self._quit_app)
                            cli.sendall(b"OK")
                    except Exception:
                        pass

        threading.Thread(target=_ipc_loop, daemon=True, name="DeckPad-IPC").start()

    def _cleanup_ipc(self) -> None:
        if self._ipc_sock is not None:
            try:
                self._ipc_sock.close()
            except OSError:
                pass
            self._ipc_sock = None
        try:
            if os.path.isfile(IPC_STATE_FILE):
                with open(IPC_STATE_FILE, "r", encoding="utf-8") as f:
                    d = json.load(f)
                if int(d.get("pid", -1)) == os.getpid():
                    os.remove(IPC_STATE_FILE)
        except Exception:
            pass

    def _apply_window_icon(self, win: tk.Misc) -> None:
        try:
            win.iconbitmap(self._ico_path)  # type: ignore[call-arg]
        except Exception:
            pass
        try:
            img = tk.PhotoImage(file=self._png_on_path)
            win.iconphoto(True, img)  # type: ignore[arg-type]
            self._win_icon_photo = img
        except Exception:
            pass

    def _notify_ui_refresh(self) -> None:
        if self._tray is not None:
            try:
                running = self.server.is_running
                summary = self.server.connected_summary
                has_client = running and ("no device" not in summary)
                self._tray.icon = make_tray_icon_image(server_on=running, connected=has_client)
                self._tray.title = (
                    f"DeckPad: {summary}" if running else "DeckPad Companion (OFF)"
                )[:127]
            except Exception:
                pass
        if self._tk_root is not None and self._ui_open:
            try:
                self._tk_root.after(0, self._refresh_labels)
            except Exception:
                pass

    def _tray_open(self, _icon=None, _item=None) -> None:
        if self._tk_root is not None:
            self._tk_root.after(0, self._open_control_window)

    def _tray_toggle_server(self, _icon=None, _item=None) -> None:
        if self._tk_root is not None:
            self._tk_root.after(0, self._toggle_server)

    def _tray_new_code(self, _icon=None, _item=None) -> None:
        self.server.pairing.rotate_challenge()
        if self._tk_root is not None:
            self._tk_root.after(0, self._open_control_window)

    def _tray_quit(self, _icon=None, _item=None) -> None:
        if self._tk_root is not None:
            self._tk_root.after(0, self._quit_app)

    def _toggle_server(self) -> None:
        if self.server.is_running:
            self.server.stop()
        else:
            self.server.start_background()
        self._notify_ui_refresh()

    def _on_win_unmap(self, event: tk.Event) -> None:
        if hasattr(self, "_win") and event.widget is self._win:
            try:
                if self._win.state() == "iconic":
                    self._win.after(10, self._hide_to_tray)
            except Exception:
                pass

    def _hide_to_tray(self) -> None:
        self._ui_open = False
        if hasattr(self, "_win") and self._win.winfo_exists():
            self._win.withdraw()

    def _quit_app(self) -> None:
        if self._quitting:
            return
        self._quitting = True
        self._ui_open = False
        self.server.stop()
        self._cleanup_ipc()
        if self._tray is not None:
            try:
                self._tray.stop()
            except Exception:
                pass
        if hasattr(self, "_win"):
            try:
                if self._win.winfo_exists():
                    self._win.destroy()
            except Exception:
                pass
        if self._tk_root is not None:
            try:
                self._tk_root.quit()
            except Exception:
                pass

    def _open_control_window(self) -> None:
        if self._tk_root is None or self._quitting:
            return
        if hasattr(self, "_win") and self._win.winfo_exists():
            self._ui_open = True
            self._win.deiconify()
            self._win.lift()
            try:
                self._win.attributes("-topmost", True)
                self._win.after(120, lambda: self._win.attributes("-topmost", False))
                self._win.focus_force()
            except Exception:
                pass
            self._refresh_labels()
            self._schedule_tick()
            return

        win = tk.Toplevel(self._tk_root)
        win.title("DeckPad Companion")
        win.configure(bg="#000000")
        win.geometry("460x710")
        win.resizable(False, False)
        self._apply_window_icon(win)
        self._win = win
        self._ui_open = True

        # Minimize & window Close (X) both go cleanly to System Tray until End Task is chosen
        win.protocol("WM_DELETE_WINDOW", self._hide_to_tray)
        win.bind("<Unmap>", self._on_win_unmap)

        # Header
        hdr = tk.Frame(win, bg="#000000")
        hdr.pack(fill="x", padx=18, pady=(14, 8))
        tk.Label(
            hdr,
            text="DECKPAD",
            fg="#00E5FF",
            bg="#000000",
            font=("Segoe UI", 16, "bold"),
        ).pack(side="left")
        tk.Label(
            hdr,
            text="WINDOWS COMPANION",
            fg="#64748B",
            bg="#000000",
            font=("Segoe UI", 10, "bold"),
            padx=8,
        ).pack(side="left", pady=(4, 0))

        # Power & Transport Control Card
        power_card = tk.Frame(win, bg="#080B12", highlightbackground="#1A2538", highlightthickness=1)
        power_card.pack(fill="x", padx=18, pady=(2, 10))

        self._power_badge = tk.Label(
            power_card,
            text="● ON — SERVER ACTIVE",
            fg="#22C55E",
            bg="#080B12",
            font=("Segoe UI", 11, "bold"),
        )
        self._power_badge.pack(anchor="w", padx=14, pady=(10, 2))

        self._status_lbl = tk.Label(
            power_card,
            text="",
            fg="#E2E8F0",
            bg="#080B12",
            font=("Consolas", 10),
        )
        self._status_lbl.pack(anchor="w", padx=14, pady=(0, 2))

        self._net_lbl = tk.Label(
            power_card,
            text="",
            fg="#7C8BA1",
            bg="#080B12",
            font=("Consolas", 9),
        )
        self._net_lbl.pack(anchor="w", padx=14, pady=(0, 10))

        btn_bar = tk.Frame(power_card, bg="#080B12")
        btn_bar.pack(fill="x", padx=12, pady=(0, 12))

        self._toggle_btn = tk.Button(
            btn_bar,
            text="Turn Server OFF",
            command=self._toggle_server,
            bg="#261B07",
            fg="#F59E0B",
            activebackground="#3A280A",
            activeforeground="#FFFFFF",
            font=("Segoe UI", 10, "bold"),
            relief="flat",
            padx=10,
            pady=7,
            cursor="hand2",
        )
        self._toggle_btn.pack(side="left", fill="x", expand=True, padx=(0, 5))

        tk.Button(
            btn_bar,
            text="Hide to Tray",
            command=self._hide_to_tray,
            bg="#0D1624",
            fg="#CBD5E1",
            activebackground="#17253B",
            activeforeground="#FFFFFF",
            font=("Segoe UI", 10),
            relief="flat",
            padx=10,
            pady=7,
            cursor="hand2",
        ).pack(side="left", padx=(0, 5))

        tk.Button(
            btn_bar,
            text="End Task (Exit)",
            command=self._quit_app,
            bg="#280C11",
            fg="#F87171",
            activebackground="#45151E",
            activeforeground="#FFFFFF",
            font=("Segoe UI", 10, "bold"),
            relief="flat",
            padx=10,
            pady=7,
            cursor="hand2",
        ).pack(side="left")

        # QR & Pairing Card
        pair_card = tk.Frame(win, bg="#06080E", highlightbackground="#162032", highlightthickness=1)
        pair_card.pack(fill="x", padx=18, pady=(0, 10))

        self._qr_lbl = tk.Label(pair_card, bg="#06080E")
        self._qr_lbl.pack(pady=(10, 4))

        self._code_lbl = tk.Label(
            pair_card,
            text="",
            fg="#FFFFFF",
            bg="#0B111C",
            font=("Consolas", 16, "bold"),
            padx=16,
            pady=5,
        )
        self._code_lbl.pack(pady=3)

        self._ttl_lbl = tk.Label(pair_card, text="", fg="#F59E0B", bg="#06080E", font=("Consolas", 9))
        self._ttl_lbl.pack(pady=2)

        tk.Button(
            pair_card,
            text="Generate New QR & Pairing Code",
            command=lambda: (self.server.pairing.rotate_challenge(), self._refresh_labels()),
            bg="#09212D",
            fg="#00E5FF",
            activebackground="#113648",
            activeforeground="#FFFFFF",
            font=("Segoe UI", 9, "bold"),
            relief="flat",
            padx=14,
            pady=6,
            cursor="hand2",
        ).pack(pady=(4, 10))

        # Paired Devices
        tk.Label(
            win,
            text="PAIRED DEVICES (WI-FI)",
            fg="#64748B",
            bg="#000000",
            font=("Segoe UI", 10, "bold"),
        ).pack(anchor="w", padx=20, pady=(2, 4))

        self._devices_frame = tk.Frame(win, bg="#000000")
        self._devices_frame.pack(fill="x", padx=18)

        self._status_lbl.config(text="")
        tray_note = tk.Label(
            win,
            text="Closing [X] or minimizing keeps DeckPad active in System Tray\nRight-click Tray -> End Task to exit",
            fg="#526075",
            bg="#000000",
            font=("Segoe UI", 8),
            justify="center",
            wraplength=420,
        )
        tray_note.pack(side="bottom", pady=(0, 8))

        self._refresh_labels()
        self._schedule_tick()

    def _schedule_tick(self) -> None:
        if self._ui_open and hasattr(self, "_win") and self._win.winfo_exists():
            self._refresh_labels(refresh_qr_only_if_changed=True)
            self._win.after(1000, self._schedule_tick)

    def _refresh_labels(self, refresh_qr_only_if_changed: bool = False) -> None:
        if not self._ui_open or not hasattr(self, "_win") or not self._win.winfo_exists():
            return
        running = self.server.is_running
        info = self.server.pairing.get_pairing_info()

        if running:
            self._power_badge.config(text="● ON — READY FOR TABLET", fg="#22C55E")
            self._toggle_btn.config(
                text="Pause / Turn OFF",
                bg="#261B07",
                fg="#F59E0B",
                activebackground="#3A280A",
            )
            self._status_lbl.config(text=f"Link: {self.server.connected_summary}")
            self._net_lbl.config(
                text=f"USB + Wi-Fi ({', '.join(info['ips'])})  TCP:{info['tcp_port']}  UDP:{info['udp_port']}"
            )
        else:
            self._power_badge.config(text="○ OFF — SERVER PAUSED", fg="#F87171")
            self._toggle_btn.config(
                text="Turn Server ON",
                bg="#082817",
                fg="#22C55E",
                activebackground="#0F4226",
            )
            self._status_lbl.config(text="Link: Offline (USB / Wi-Fi / BT SPP stopped)")
            self._net_lbl.config(text="Click 'Turn Server ON' to resume accepting connections")

        code = info["spake_code"] or "EXPIRED"
        self._code_lbl.config(text=f"CODE: {code}")
        if info["locked_remaining"] > 0:
            self._ttl_lbl.config(text=f"Pairing locked for {info['locked_remaining']}s")
        elif info["ttl_remaining"] > 0:
            self._ttl_lbl.config(text=f"Expires in {info['ttl_remaining']}s (single-use)")
        else:
            self._ttl_lbl.config(text="Code expired — click Generate New QR & Code")

        qr_uri = info["qr_uri"]
        if not refresh_qr_only_if_changed or getattr(self, "_last_qr_uri", None) != qr_uri:
            self._last_qr_uri = qr_uri
            if qr_uri:
                qr = qrcode.QRCode(border=2, box_size=4)
                qr.add_data(qr_uri)
                qr.make(fit=True)
                pil_img = qr.make_image(fill_color="#FFFFFF", back_color="#06080E").convert("RGB")
                self._qr_photo = ImageTk.PhotoImage(pil_img)
                self._qr_lbl.config(image=self._qr_photo, text="")
            else:
                self._qr_lbl.config(image="", text="QR expired", fg="#EF4444")

        devs = self.server.pairing.list_devices()
        dev_sig = [(d["device_id"], d["name"]) for d in devs]
        if not refresh_qr_only_if_changed or getattr(self, "_last_dev_sig", None) != dev_sig:
            self._last_dev_sig = dev_sig
            for w in self._devices_frame.winfo_children():
                w.destroy()
            if not devs:
                tk.Label(
                    self._devices_frame, text="No paired Wi-Fi devices yet", fg="#64748B", bg="#000000"
                ).pack(anchor="w")
            for d in devs:
                row = tk.Frame(self._devices_frame, bg="#080B12", highlightbackground="#161E2E", highlightthickness=1)
                row.pack(fill="x", pady=2)
                tk.Label(
                    row,
                    text=f"{d['name']} ({d['mode']})",
                    fg="#F4F4F8",
                    bg="#080B12",
                    font=("Consolas", 9),
                ).pack(side="left", padx=8, pady=5)
                tk.Button(
                    row,
                    text="Revoke",
                    command=lambda did=d["device_id"]: (
                        self.server.pairing.revoke_device(did),
                        self._refresh_labels(),
                    ),
                    bg="#2A0B0E",
                    fg="#EF4444",
                    relief="flat",
                    padx=8,
                ).pack(side="right", padx=6, pady=2)
