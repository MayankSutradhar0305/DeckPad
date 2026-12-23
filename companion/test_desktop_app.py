"""Tests for DeckPad Desktop application icon, server ON/OFF toggle, and single-instance IPC."""
import os
import subprocess
import sys
import time
import unittest

from companion.assets.generate_icons import ensure_assets
from companion.desktop_shortcut import find_pythonw, install_desktop_shortcut
from companion.server import DeckPadServer
from companion.tray_ui import IPC_STATE_FILE, send_instance_command


class DesktopAppTests(unittest.TestCase):
    def test_icons_and_desktop_shortcut_exist(self) -> None:
        ico, png_on, png_off = ensure_assets()
        self.assertTrue(os.path.isfile(ico))
        self.assertGreater(os.path.getsize(ico), 5000)
        self.assertTrue(os.path.isfile(png_on))
        self.assertTrue(os.path.isfile(png_off))

        lnk = install_desktop_shortcut()
        self.assertTrue(os.path.isfile(lnk))

    def test_server_clean_pause_and_resume_cycle(self) -> None:
        srv = DeckPadServer(
            tcp_port=0,
            udp_port=0,
            bind_host="127.0.0.1",
            enable_mdns=False,
            enable_usb_bridge=False,
            enable_bt_spp=False,
        )
        self.assertFalse(srv.is_running)
        srv.start_background()
        self.assertTrue(srv.is_running)
        srv.stop()
        self.assertFalse(srv.is_running)
        srv.start_background()
        self.assertTrue(srv.is_running)
        srv.stop()
        self.assertFalse(srv.is_running)

    def test_pythonw_gui_launch_ipc_and_turn_off(self) -> None:
        pyw = find_pythonw()
        repo = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
        proc = subprocess.Popen(
            [pyw, "-m", "companion.main", "--tcp-port", "0", "--udp-port", "0", "--background"],
            cwd=repo,
        )
        try:
            deadline = time.time() + 8.0
            while time.time() < deadline:
                if os.path.isfile(IPC_STATE_FILE) and send_instance_command("TOGGLE_SERVER"):
                    break
                time.sleep(0.15)
            else:
                self.fail("DeckPad pythonw companion did not register IPC listener")

            self.assertTrue(send_instance_command("TOGGLE_SERVER"))
            self.assertTrue(send_instance_command("SHOW"))
            time.sleep(0.2)
            self.assertTrue(send_instance_command("HIDE"))
            time.sleep(0.15)
            # Server still stays alive after hiding to tray until TOGGLE_POWER ends the task
            self.assertTrue(send_instance_command("SHOW"))
            time.sleep(0.15)
            self.assertTrue(send_instance_command("TOGGLE_POWER"))
            rc = proc.wait(timeout=6.0)
            self.assertEqual(rc, 0)
            self.assertFalse(os.path.isfile(IPC_STATE_FILE))
        finally:
            if proc.poll() is None:
                proc.terminate()
                proc.wait(timeout=3.0)


if __name__ == "__main__":
    unittest.main()
