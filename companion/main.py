"""Entrypoint for DeckPad Windows Tray & Desktop Companion (USB + encrypted Wi-Fi + BT SPP + pairing)."""
import argparse
import os
import signal
import sys

from .protocol import DEFAULT_TCP_PORT, DEFAULT_UDP_PORT
from .server import DeckPadServer


def _ensure_stdio_for_pythonw() -> None:
    if sys.stdout is None:
        sys.stdout = open(os.devnull, "w", encoding="utf-8")
    if sys.stderr is None:
        sys.stderr = open(os.devnull, "w", encoding="utf-8")


def main() -> int:
    _ensure_stdio_for_pythonw()

    parser = argparse.ArgumentParser(description="DeckPad v1.0 Windows Desktop & Tray Companion")
    parser.add_argument("--tcp-port", type=int, default=DEFAULT_TCP_PORT, help="TCP port (default: 5005)")
    parser.add_argument("--udp-port", type=int, default=DEFAULT_UDP_PORT, help="UDP port (default: 5006)")
    parser.add_argument("--bind", default="0.0.0.0", help="Bind IP (default: 0.0.0.0)")
    parser.add_argument("--no-tray", action="store_true", help="Run headless in console without GUI/tray")
    parser.add_argument("--show-ui", action="store_true", help="Open control & pairing window on start")
    parser.add_argument("--background", action="store_true", help="Start minimized in system tray only")
    parser.add_argument("--toggle", action="store_true", help="If already running, turn off & quit; otherwise start")
    args = parser.parse_args()

    if not args.no_tray:
        from .tray_ui import CompanionTrayApp, send_instance_command, set_windows_app_id

        set_windows_app_id()
        if args.toggle and send_instance_command("TOGGLE_POWER"):
            return 0
        if not args.toggle and send_instance_command("SHOW"):
            return 0

    srv = DeckPadServer(
        tcp_port=args.tcp_port,
        udp_port=args.udp_port,
        bind_host=args.bind,
    )

    def _handle_sig(_signum, _frame) -> None:
        print("\n[DeckPad] Stopping...")
        srv.stop()

    signal.signal(signal.SIGINT, _handle_sig)
    if hasattr(signal, "SIGTERM"):
        signal.signal(signal.SIGTERM, _handle_sig)

    if args.no_tray:
        try:
            srv.serve_forever()
        except KeyboardInterrupt:
            srv.stop()
    else:
        from .tray_ui import CompanionTrayApp

        show_ui = True if not args.background else args.show_ui
        CompanionTrayApp(srv, show_on_start=show_ui).run()
    return 0


if __name__ == "__main__":
    sys.exit(main())
