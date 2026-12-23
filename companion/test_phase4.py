"""Phase 4 tests for foreground Windows process watcher and OP_ACTIVE_APP broadcast."""
import os
import sys
import unittest

sys.path.insert(0, os.path.dirname(os.path.dirname(os.path.abspath(__file__))))

from companion.app_watcher import get_foreground_exe
from companion.crypto_session import DIR_TCP_S2C, open_packet
from companion.protocol import OP_ACTIVE_APP, read_frame
from companion import test_phase1b


class Phase4Tests(unittest.TestCase):
    def test_get_foreground_exe_safe(self) -> None:
        exe = get_foreground_exe()
        self.assertIsInstance(exe, str)

    def test_broadcast_active_app_to_encrypted_session(self) -> None:
        helper = test_phase1b.Phase1bSecurityTests("test_qr_pair_wifi_session_udp_seq_and_replay_rejection")
        helper.setUp()
        try:
            key = helper._pair_qr()
            sock, keys = helper._open_auth_session(key)
            try:
                expected_seq = 2
                # If foreground watcher already detected current OS window, it pushes OP_ACTIVE_APP on connect
                if helper.srv._app_watcher.current_exe:
                    sealed_init = read_frame(sock)
                    seq_init, plain_init = open_packet(
                        keys.tcp_s2c_enc, keys.tcp_s2c_mac, DIR_TCP_S2C, keys.session_id, sealed_init
                    )
                    self.assertEqual(seq_init, expected_seq)
                    self.assertEqual(plain_init[0], OP_ACTIVE_APP)
                    expected_seq += 1

                helper.srv._broadcast_active_app("code.exe")
                sealed = read_frame(sock)
                seq, plain = open_packet(
                    keys.tcp_s2c_enc, keys.tcp_s2c_mac, DIR_TCP_S2C, keys.session_id, sealed
                )
                self.assertEqual(seq, expected_seq)
                self.assertEqual(plain[0], OP_ACTIVE_APP)
                n = plain[1]
                self.assertEqual(plain[2 : 2 + n].decode("utf-8"), "code.exe")
            finally:
                sock.close()
        finally:
            helper.tearDown()


if __name__ == "__main__":
    unittest.main(verbosity=2)
