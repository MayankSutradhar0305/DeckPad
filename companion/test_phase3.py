"""Phase 3 tests for Windows Bluetooth SPP server initialization and lifecycle."""
import os
import sys
import unittest

sys.path.insert(0, os.path.dirname(os.path.dirname(os.path.abspath(__file__))))

from companion.bt_spp import BtSppServer
from companion.server import DeckPadServer


class Phase3BluetoothTests(unittest.TestCase):
    def test_bt_spp_bind_and_sdp_register(self) -> None:
        logs: list[str] = []
        spp = BtSppServer(on_client=lambda _s, _lbl: None, log=logs.append)
        started = spp.start()
        try:
            self.assertTrue(started, f"BT SPP failed to start: {logs}")
            self.assertGreater(spp.channel, 0)
            self.assertIsNotNone(spp._queryset)
        finally:
            spp.stop()

    def test_unified_server_with_bt_spp(self) -> None:
        srv = DeckPadServer(
            tcp_port=0,
            udp_port=0,
            bind_host="127.0.0.1",
            enable_mdns=False,
            enable_usb_bridge=False,
            enable_bt_spp=True,
            log=lambda _m: None,
        )
        srv.start_background()
        try:
            self.assertIsNotNone(srv._bt_spp)
            self.assertGreater(srv._bt_spp.channel, 0)
        finally:
            srv.stop()


if __name__ == "__main__":
    unittest.main(verbosity=2)
