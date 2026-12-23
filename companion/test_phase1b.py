"""Comprehensive unit & integration tests for Phase 1b Wi-Fi encryption, pairing, anti-replay, and rate limiting."""
import base64
import hashlib
import hmac
import json
import os
import secrets
import socket
import struct
import sys
import tempfile
import threading
import time
import unittest

from cryptography.hazmat.primitives import serialization
from cryptography.hazmat.primitives.asymmetric import ec

sys.path.insert(0, os.path.dirname(os.path.dirname(os.path.abspath(__file__))))

from companion.crypto_session import (
    DIR_TCP_C2S,
    DIR_TCP_S2C,
    DIR_UDP_C2S,
    DIR_UDP_S2C,
    P256_GX,
    P256_GY,
    P256_N,
    SPAKE2_M,
    SessionKeys,
    hkdf_sha256,
    open_packet,
    p256_add,
    p256_encode,
    p256_mul,
    seal_packet,
    spake2_client_finish,
    spake2_password_scalar,
)
from companion.protocol import (
    OP_AUTH_CHALLENGE,
    OP_AUTH_HELLO,
    OP_AUTH_VERIFY,
    OP_HELLO,
    OP_HELLO_ACK,
    OP_LATENCY_ACK,
    OP_MOVE,
    OP_PAIR_FAIL,
    OP_PAIR_QR,
    OP_PAIR_QR_RESP,
    OP_PAIR_SPAKE_A,
    OP_PAIR_SPAKE_B,
    OP_PAIR_SPAKE_CONFIRM,
    OP_PAIR_SPAKE_OK,
    pack_frame,
    read_frame,
)
from companion.server import DeckPadServer
from companion.test_phase1a import RecordingInjector


class Phase1bSecurityTests(unittest.TestCase):
    def setUp(self) -> None:
        self.tmp = tempfile.TemporaryDirectory()
        self.store_path = os.path.join(self.tmp.name, "paired.json")
        self.srv = DeckPadServer(
            tcp_port=0,
            udp_port=0,
            bind_host="127.0.0.1",
            enable_mdns=False,
            enable_usb_bridge=False,
            storage_path=self.store_path,
            log=lambda _m: None,
        )
        self.rec = RecordingInjector()
        self.srv.injector = self.rec
        self.srv.start_background()
        self.dev_id = os.urandom(8)

    def tearDown(self) -> None:
        self.srv.stop()
        self.tmp.cleanup()

    def _pair_qr(self) -> bytes:
        info = self.srv.pairing.get_pairing_info()
        # Extract 128-bit secret from QR URI
        secret_b64 = info["qr_uri"].split("&s=")[1].split("&")[0]
        secret_b64 += "=" * (-len(secret_b64) % 4)
        pair_secret = base64.urlsafe_b64decode(secret_b64)
        self.assertEqual(len(pair_secret), 16)

        cli_priv = ec.generate_private_key(ec.SECP256R1())
        cli_pub = cli_priv.public_key().public_bytes(
            serialization.Encoding.X962, serialization.PublicFormat.UncompressedPoint
        )
        cli_nonce = os.urandom(16)
        cli_tag = hmac.new(
            pair_secret, b"qr-c" + self.dev_id + cli_pub + cli_nonce, hashlib.sha256
        ).digest()
        name = b"TestTab"
        req = bytes([OP_PAIR_QR]) + self.dev_id + cli_nonce + cli_pub + cli_tag + bytes([len(name)]) + name

        with socket.create_connection(("127.0.0.1", self.srv.tcp_port), timeout=2.0) as s:
            s.sendall(pack_frame(req))
            resp = read_frame(s)
        self.assertEqual(resp[0], OP_PAIR_QR_RESP)
        srv_pub = resp[1:66]
        srv_nonce = resp[66:82]
        srv_tag = resp[82:114]

        shared = cli_priv.exchange(
            ec.ECDH(), ec.EllipticCurvePublicKey.from_encoded_point(ec.SECP256R1(), srv_pub)
        )
        device_key = hkdf_sha256(
            shared, pair_secret + cli_nonce + srv_nonce, b"deckpad-v1-pair-qr" + self.dev_id, 32
        )
        expected_srv_tag = hmac.new(
            pair_secret, b"qr-s" + device_key + srv_pub + srv_nonce, hashlib.sha256
        ).digest()
        self.assertTrue(hmac.compare_digest(srv_tag, expected_srv_tag))
        return device_key

    def _open_auth_session(self, device_key: bytes) -> tuple[socket.socket, SessionKeys]:
        s = socket.create_connection(("127.0.0.1", self.srv.tcp_port), timeout=2.0)
        cli_nonce = os.urandom(32)
        s.sendall(pack_frame(struct.pack("!BB", OP_AUTH_HELLO, 1) + self.dev_id + cli_nonce))
        chal = read_frame(s)
        self.assertEqual(chal[0], OP_AUTH_CHALLENGE)
        sess_id = chal[1:9]
        srv_nonce = chal[9:41]
        srv_proof = chal[41:73]

        keys = SessionKeys.derive(device_key, self.dev_id, cli_nonce, srv_nonce, sess_id)
        self.assertTrue(hmac.compare_digest(srv_proof, keys.server_proof(cli_nonce, srv_nonce)))
        name = b"TestTab"
        verify = (
            bytes([OP_AUTH_VERIFY])
            + keys.client_proof(cli_nonce, srv_nonce)
            + struct.pack("!HB", 29, len(name))
            + name
        )
        s.sendall(pack_frame(verify))

        ack_sealed = read_frame(s)
        seq_ack, ack_plain = open_packet(keys.tcp_s2c_enc, keys.tcp_s2c_mac, DIR_TCP_S2C, sess_id, ack_sealed)
        self.assertEqual(seq_ack, 1)
        self.assertEqual(ack_plain[0], OP_HELLO_ACK)
        return s, keys

    def test_qr_pair_wifi_session_udp_seq_and_replay_rejection(self) -> None:
        device_key = self._pair_qr()
        tcp, keys1 = self._open_auth_session(device_key)

        udp = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
        udp.settimeout(1.5)
        try:
            # Send UDP move seq=10 with probeId=55
            p10 = struct.pack("!Bihhii", OP_MOVE, 10, 15, -7, 55, 100)
            pkt10 = seal_packet(keys1.udp_c2s_enc, keys1.udp_c2s_mac, DIR_UDP_C2S, keys1.session_id, 10, p10)
            udp.sendto(pkt10, ("127.0.0.1", self.srv.udp_port))

            ack_pkt, _ = udp.recvfrom(512)
            ack_seq, ack_plain = open_packet(
                keys1.udp_s2c_enc, keys1.udp_s2c_mac, DIR_UDP_S2C, keys1.session_id, ack_pkt
            )
            self.assertEqual(ack_seq, 1)
            self.assertEqual(ack_plain[0], OP_LATENCY_ACK)
            self.assertEqual(struct.unpack("!BiI", ack_plain)[1], 55)

            # Stale out-of-order UDP seq=9 must be silently dropped
            p9 = struct.pack("!Bihhii", OP_MOVE, 9, 99, 99, 56, 100)
            pkt9 = seal_packet(keys1.udp_c2s_enc, keys1.udp_c2s_mac, DIR_UDP_C2S, keys1.session_id, 9, p9)
            udp.sendto(pkt9, ("127.0.0.1", self.srv.udp_port))

            # Flood 20 bad UDP packets: must be silently dropped without locking out session!
            for _ in range(20):
                udp.sendto(os.urandom(49), ("127.0.0.1", self.srv.udp_port))

            # Legitimate seq=11 still succeeds immediately!
            p11 = struct.pack("!Bihhii", OP_MOVE, 11, 3, 4, 57, 100)
            pkt11 = seal_packet(keys1.udp_c2s_enc, keys1.udp_c2s_mac, DIR_UDP_C2S, keys1.session_id, 11, p11)
            udp.sendto(pkt11, ("127.0.0.1", self.srv.udp_port))
            ack2, _ = udp.recvfrom(512)
            _, ack2_plain = open_packet(
                keys1.udp_s2c_enc, keys1.udp_s2c_mac, DIR_UDP_S2C, keys1.session_id, ack2
            )
            self.assertEqual(struct.unpack("!BiI", ack2_plain)[1], 57)

            self.assertIn(("move", 15, -7), self.rec.events)
            self.assertNotIn(("move", 99, 99), self.rec.events)
            self.assertIn(("move", 3, 4), self.rec.events)
            self.assertGreaterEqual(self.srv.bad_udp_dropped, 21)
        finally:
            tcp.close()

        time.sleep(0.15)
        # Replaying old session 1 packet while session 2 is active must be rejected!
        tcp2, keys2 = self._open_auth_session(device_key)
        try:
            self.assertNotEqual(keys1.session_id, keys2.session_id)
            self.assertNotEqual(keys1.udp_c2s_enc, keys2.udp_c2s_enc)
            p_old = struct.pack("!Bihhii", OP_MOVE, 999, 77, 77, 88, 100)
            old_pkt = seal_packet(keys1.udp_c2s_enc, keys1.udp_c2s_mac, DIR_UDP_C2S, keys1.session_id, 999, p_old)
            udp.sendto(old_pkt, ("127.0.0.1", self.srv.udp_port))
            time.sleep(0.1)
            self.assertNotIn(("move", 77, 77), self.rec.events)
        finally:
            tcp2.close()
            udp.close()

    def test_spake2_pairing_and_rate_limiting(self) -> None:
        info = self.srv.pairing.get_pairing_info()
        code = info["spake_code"]

        def run_spake(guess: str) -> tuple[bool, bytes]:
            w = spake2_password_scalar(guess)
            x = secrets.randbelow(P256_N - 1) + 1
            p_a = p256_add(p256_mul(x, (P256_GX, P256_GY)), p256_mul(w, SPAKE2_M))
            p_a_bytes = p256_encode(p_a)
            cli_nonce = os.urandom(16)
            name = b"Phone"
            req = bytes([OP_PAIR_SPAKE_A]) + self.dev_id + cli_nonce + p_a_bytes + bytes([len(name)]) + name
            with socket.create_connection(("127.0.0.1", self.srv.tcp_port), timeout=2.0) as s:
                s.sendall(pack_frame(req))
                rb = read_frame(s)
                if rb[0] == OP_PAIR_FAIL:
                    return False, b""
                self.assertEqual(rb[0], OP_PAIR_SPAKE_B)
                srv_nonce = rb[1:17]
                p_b = rb[17:82]
                confirm_b = rb[82:114]
                try:
                    confirm_a, ke = spake2_client_finish(
                        guess, self.dev_id, x, p_a_bytes, cli_nonce, srv_nonce, p_b, confirm_b
                    )
                except ValueError:
                    # Send bogus ConfirmA to test server rate limiter
                    s.sendall(pack_frame(bytes([OP_PAIR_SPAKE_CONFIRM]) + b"\x00" * 32))
                    fail_r = read_frame(s)
                    self.assertEqual(fail_r[0], OP_PAIR_FAIL)
                    return False, b""
                s.sendall(pack_frame(bytes([OP_PAIR_SPAKE_CONFIRM]) + confirm_a))
                ok_r = read_frame(s)
                self.assertEqual(ok_r[0], OP_PAIR_SPAKE_OK)
                return True, ke

        # 5 wrong guesses trigger pairing lockout
        for _ in range(5):
            ok, _ = run_spake("WRONGCODE")
            self.assertFalse(ok)
        # Even real code is now locked out!
        ok_locked, _ = run_spake(code)
        self.assertFalse(ok_locked)

        # Rotate new code and succeed cleanly
        _, fresh_code = self.srv.pairing.rotate_challenge()
        # Reset lock manually via direct check? Wait: rotate_challenge keeps _locked_until if locked,
        # so simulate lock expiry in pairing manager for clean success verification
        self.srv.pairing._locked_until = 0.0
        ok_real, key = run_spake(fresh_code)
        self.assertTrue(ok_real)
        self.assertEqual(len(key), 32)
        s, _ = self._open_auth_session(key)
        s.close()

    def test_rejects_plaintext_hello_over_non_usb(self) -> None:
        # Handle client with is_usb=False rejects plaintext OP_HELLO immediately
        sock_srv, sock_cli = socket.socketpair()
        t = threading.Thread(target=self.srv.handle_client, args=(sock_srv, "192.168.1.99:5555", False), daemon=True)
        t.start()
        try:
            sock_cli.sendall(pack_frame(struct.pack("!BBHB", OP_HELLO, 1, 29, 3) + b"Bad"))
            data = sock_cli.recv(64)
            self.assertEqual(data, b"")
        finally:
            sock_cli.close()
        t.join(timeout=2.0)


if __name__ == "__main__":
    unittest.main(verbosity=2)
