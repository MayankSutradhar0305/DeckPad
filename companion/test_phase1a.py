"""Unit & loopback integration tests for DeckPad Phase 1a Windows companion."""
import ctypes
import os
import socket
import struct
import sys
import threading
import time
import unittest

sys.path.insert(0, os.path.dirname(os.path.dirname(os.path.abspath(__file__))))

from companion.injector import INPUT, Win32Injector
from companion.protocol import (
    OP_BUTTON,
    OP_COMBO,
    OP_HELLO,
    OP_HELLO_ACK,
    OP_LATENCY_ACK,
    OP_MOVE,
    OP_PING,
    OP_RELEASE_ALL,
    OP_SCROLL,
    OP_ZOOM,
    pack_frame,
    read_frame,
)
from companion.server import DeckPadUsbServer


class RecordingInjector(Win32Injector):
    def __init__(self) -> None:
        super().__init__()
        self.events: list[tuple] = []
        self.release_calls = 0

    def _send(self, *events: INPUT) -> None:
        # Override OS SendInput in automated tests to avoid disturbing desktop pointer/focus
        pass

    def move(self, dx: int, dy: int) -> None:
        self.events.append(("move", dx, dy))

    def scroll(self, sx: int, sy: int) -> None:
        self.events.append(("scroll", sx, sy))

    def button(self, btn: int, down: bool) -> None:
        super().button(btn, down)
        self.events.append(("button", btn, down))

    def zoom(self, phase: int, delta: int) -> None:
        super().zoom(phase, delta)
        self.events.append(("zoom", phase, delta))

    def key(self, vk: int, scan: int, down: bool, extended: bool) -> None:
        super().key(vk, scan, down, extended)
        self.events.append(("key", vk, scan, down, extended))

    def combo(self, items: list[tuple[int, int, bool]]) -> None:
        self.events.append(("combo", list(items)))

    def release_all(self) -> None:
        super().release_all()
        self.release_calls += 1


class Phase1aCompanionTests(unittest.TestCase):
    def test_win32_input_struct_size(self) -> None:
        expected = 40 if ctypes.sizeof(ctypes.c_void_p) == 8 else 28
        self.assertEqual(ctypes.sizeof(INPUT), expected)

    def test_loopback_session_and_release_on_disconnect(self) -> None:
        srv = DeckPadUsbServer(port=0, enable_mdns=False, enable_usb_bridge=False, log=lambda _msg: None)
        rec = RecordingInjector()
        srv.injector = rec

        sock_srv, sock_cli = socket.socketpair()
        t = threading.Thread(target=srv.handle_client, args=(sock_srv, "test-loopback", True), daemon=True)
        t.start()

        try:
            # HELLO
            hello = struct.pack("!BBHB", OP_HELLO, 1, 19, 5) + b"Tab4\x30"
            sock_cli.sendall(pack_frame(hello))
            ack = read_frame(sock_cli)
            self.assertEqual(ack[0], OP_HELLO_ACK)

            # MOVE with probeId = 7
            move = struct.pack("!Bihhii", OP_MOVE, 1, 12, -8, 7, 450)
            sock_cli.sendall(pack_frame(move))
            lat_ack = read_frame(sock_cli)
            self.assertEqual(lat_ack[0], OP_LATENCY_ACK)
            _, probe_id, work_us = struct.unpack("!BiI", lat_ack)
            self.assertEqual(probe_id, 7)
            self.assertGreaterEqual(work_us, 0)

            # SCROLL + ZOOM + BUTTON DOWN (intentionally left held across abrupt close!)
            sock_cli.sendall(pack_frame(struct.pack("!Bihhii", OP_SCROLL, 2, 0, -120, 0, 0)))
            sock_cli.sendall(pack_frame(struct.pack("!BBh", OP_ZOOM, 1, 0)))
            sock_cli.sendall(pack_frame(struct.pack("!BBh", OP_ZOOM, 2, 4)))
            sock_cli.sendall(pack_frame(struct.pack("!BBBii", OP_BUTTON, 1, 1, 8, 300)))
            lat_ack2 = read_frame(sock_cli)
            self.assertEqual(struct.unpack("!BiI", lat_ack2)[1], 8)

            # COMBO (Win + Tab) + PING
            combo = struct.pack("!BBHHBHHB", OP_COMBO, 2, 0x5B, 0x5B, 1, 0x09, 0x0F, 0)
            sock_cli.sendall(pack_frame(combo))
            sock_cli.sendall(pack_frame(struct.pack("!Bi", OP_PING, 9)))
            self.assertEqual(struct.unpack("!BiI", read_frame(sock_cli))[1], 9)
        finally:
            # Simulate abrupt USB cable yank
            sock_cli.close()

        t.join(timeout=3.0)
        self.assertFalse(t.is_alive())
        self.assertGreaterEqual(rec.release_calls, 1)
        self.assertEqual(len(rec._held_buttons), 0)
        self.assertEqual(len(rec._held_keys), 0)
        self.assertFalse(rec._zoom_ctrl_held)
        self.assertIn(("move", 12, -8), rec.events)
        self.assertIn(("scroll", 0, -120), rec.events)
        self.assertIn(("button", 1, True), rec.events)

    def test_failed_handshake_does_not_release_other_session(self) -> None:
        srv = DeckPadUsbServer(port=0, enable_mdns=False, enable_usb_bridge=False, log=lambda _msg: None)
        rec = RecordingInjector()
        srv.injector = rec
        rec.button(1, True)

        sock_srv, sock_cli = socket.socketpair()
        sock_cli.close()
        srv.handle_client(sock_srv, "probe-closed", True)
        self.assertEqual(rec.release_calls, 0)
        self.assertIn(1, rec._held_buttons)


if __name__ == "__main__":
    unittest.main(verbosity=2)
