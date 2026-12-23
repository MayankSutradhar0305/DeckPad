"""Cryptographic primitives: HKDF-SHA256, per-session/per-direction/per-channel AEAD (AES-256-CTR + HMAC-SHA256), and SPAKE2 over NIST P-256."""
import hashlib
import hmac
import os
import secrets
import struct
from dataclasses import dataclass
from typing import Optional

from cryptography.hazmat.primitives.ciphers import Cipher, algorithms, modes

# Channel + direction tags (also encoded as unique byte 0 in the 16-byte AES-CTR IV)
DIR_TCP_C2S = 1
DIR_TCP_S2C = 2
DIR_UDP_C2S = 3
DIR_UDP_S2C = 4

# NIST P-256 parameters
P256_P = 0xFFFFFFFF00000001000000000000000000000000FFFFFFFFFFFFFFFFFFFFFFFF
P256_A = (P256_P - 3)
P256_B = 0x5AC635D8AA3A93E7B3EBBD55769886BC651D06B0CC53B0F63BCE3C3E27D2604B
P256_N = 0xFFFFFFFF00000000FFFFFFFFFFFFFFFFBCE6FAADA7179E84F3B9CAC2FC632551
P256_GX = 0x6B17D1F2E12C4247F8BCE6E563A440F277037D812DEB33A0F4A13945D898C296
P256_GY = 0x4FE342E2FE1A7F9B8EE7EB4A7C0F9E162BCE33576B315ECECBB6406837BF51F5

# RFC 9382 standard P-256 M and N points
SPAKE2_M = (
    0x886E2F97ACE46E55BA9DD7242579F2993B64E16EF3DCAB95AFD497333D8FA12F,
    0x5FF355163E43CE224E0B0E65FF02AC8E5C7BE09419C785E0CA547D55A12E2D20,
)
SPAKE2_N = (
    0xD8BBD6C639C62937B04D997F38C3770719C629D7014D49A24B4F98BAA1292B49,
    0x07D60AA6BFADE45008A636337F5168C64D9BD36034808CD564490B1E656EDBE7,
)

Point = Optional[tuple[int, int]]


def p256_is_on_curve(pt: Point) -> bool:
    if pt is None:
        return False
    x, y = pt
    if not (0 <= x < P256_P and 0 <= y < P256_P):
        return False
    return (y * y - (x * x * x + P256_A * x + P256_B)) % P256_P == 0


def p256_add(p1: Point, p2: Point) -> Point:
    if p1 is None:
        return p2
    if p2 is None:
        return p1
    x1, y1 = p1
    x2, y2 = p2
    if x1 == x2:
        if (y1 + y2) % P256_P == 0:
            return None
        lam = ((3 * x1 * x1 + P256_A) * pow((2 * y1) % P256_P, -1, P256_P)) % P256_P
    else:
        lam = ((y2 - y1) * pow((x2 - x1) % P256_P, -1, P256_P)) % P256_P
    x3 = (lam * lam - x1 - x2) % P256_P
    y3 = (lam * (x1 - x3) - y1) % P256_P
    return (x3, y3)


def p256_neg(pt: Point) -> Point:
    if pt is None:
        return None
    return (pt[0], (-pt[1]) % P256_P)


def p256_mul(k: int, pt: Point) -> Point:
    k = k % P256_N
    if k == 0 or pt is None:
        return None
    res: Point = None
    addend: Point = pt
    while k:
        if k & 1:
            res = p256_add(res, addend)
        addend = p256_add(addend, addend)
        k >>= 1
    return res


def p256_encode(pt: Point) -> bytes:
    if pt is None:
        raise ValueError("Cannot encode point at infinity")
    return b"\x04" + pt[0].to_bytes(32, "big") + pt[1].to_bytes(32, "big")


def p256_decode(data: bytes) -> tuple[int, int]:
    if len(data) != 65 or data[0] != 0x04:
        raise ValueError("Expected 65-byte uncompressed P-256 point")
    x = int.from_bytes(data[1:33], "big")
    y = int.from_bytes(data[33:65], "big")
    pt = (x, y)
    if not p256_is_on_curve(pt):
        raise ValueError("Point is not on NIST P-256")
    return pt


def hkdf_extract(salt: bytes, ikm: bytes) -> bytes:
    return hmac.new(salt, ikm, hashlib.sha256).digest()


def hkdf_expand(prk: bytes, info: bytes, length: int) -> bytes:
    okm = bytearray()
    t = b""
    counter = 1
    while len(okm) < length:
        t = hmac.new(prk, t + info + bytes([counter]), hashlib.sha256).digest()
        okm.extend(t)
        counter += 1
    return bytes(okm[:length])


def hkdf_sha256(ikm: bytes, salt: bytes, info: bytes, length: int) -> bytes:
    return hkdf_expand(hkdf_extract(salt, ikm), info, length)


def spake2_password_scalar(code: str) -> int:
    digest = hashlib.sha256(b"deckpad-spake2-v1:" + code.strip().upper().encode("utf-8")).digest()
    return (int.from_bytes(digest, "big") % (P256_N - 1)) + 1


def _build_ctr_iv(dir_chan: int, seq: int) -> bytes:
    # 16 bytes: [dir_chan:1][0:3][seq_u64:8][block_ctr:4=0]
    return struct.pack("!B3sQI", dir_chan & 0xFF, b"\x00\x00\x00", seq, 0)


def _compute_mac(mac_key: bytes, dir_chan: int, session_id: bytes, seq: int, ciphertext: bytes) -> bytes:
    msg = struct.pack("!B8sQ", dir_chan & 0xFF, session_id, seq) + ciphertext
    return hmac.new(mac_key, msg, hashlib.sha256).digest()[:16]


def seal_packet(
    enc_key: bytes, mac_key: bytes, dir_chan: int, session_id: bytes, seq: int, plaintext: bytes
) -> bytes:
    iv = _build_ctr_iv(dir_chan, seq)
    cipher = Cipher(algorithms.AES(enc_key), modes.CTR(iv))
    enc = cipher.encryptor()
    ciphertext = enc.update(plaintext) + enc.finalize()
    tag = _compute_mac(mac_key, dir_chan, session_id, seq, ciphertext)
    return session_id + struct.pack("!Q", seq) + ciphertext + tag


def open_packet(
    enc_key: bytes,
    mac_key: bytes,
    dir_chan: int,
    expected_session_id: bytes,
    packet: bytes,
) -> tuple[int, bytes]:
    # Minimum size: 8B session_id + 8B seq + 1B payload + 16B tag = 33B
    if len(packet) < 33:
        raise ValueError("Packet too short")
    sess_id = packet[:8]
    if not hmac.compare_digest(sess_id, expected_session_id):
        raise ValueError("Session mismatch")
    (seq,) = struct.unpack("!Q", packet[8:16])
    if seq == 0:
        raise ValueError("Invalid zero seq")
    ciphertext = packet[16:-16]
    tag = packet[-16:]
    expected_tag = _compute_mac(mac_key, dir_chan, sess_id, seq, ciphertext)
    if not hmac.compare_digest(tag, expected_tag):
        raise ValueError("HMAC verification failed")
    iv = _build_ctr_iv(dir_chan, seq)
    cipher = Cipher(algorithms.AES(enc_key), modes.CTR(iv))
    dec = cipher.decryptor()
    return seq, dec.update(ciphertext) + dec.finalize()


@dataclass
class SessionKeys:
    session_id: bytes  # 8 bytes
    device_id: bytes   # 8 bytes
    tcp_c2s_enc: bytes
    tcp_c2s_mac: bytes
    tcp_s2c_enc: bytes
    tcp_s2c_mac: bytes
    udp_c2s_enc: bytes
    udp_c2s_mac: bytes
    udp_s2c_enc: bytes
    udp_s2c_mac: bytes

    @classmethod
    def derive(
        cls,
        device_key: bytes,
        device_id: bytes,
        client_nonce: bytes,
        server_nonce: bytes,
        session_id: bytes,
    ) -> "SessionKeys":
        prk = hkdf_extract(client_nonce + server_nonce, device_key)
        master = hkdf_expand(prk, b"deckpad-v1-master" + session_id + device_id, 32)
        m_prk = hkdf_extract(session_id, master)

        def pair(label: bytes) -> tuple[bytes, bytes]:
            km = hkdf_expand(m_prk, label, 64)
            return km[:32], km[32:64]

        tc_e, tc_m = pair(b"tcp-c2s")
        ts_e, ts_m = pair(b"tcp-s2c")
        uc_e, uc_m = pair(b"udp-c2s")
        us_e, us_m = pair(b"udp-s2c")
        return cls(
            session_id=session_id,
            device_id=device_id,
            tcp_c2s_enc=tc_e,
            tcp_c2s_mac=tc_m,
            tcp_s2c_enc=ts_e,
            tcp_s2c_mac=ts_m,
            udp_c2s_enc=uc_e,
            udp_c2s_mac=uc_m,
            udp_s2c_enc=us_e,
            udp_s2c_mac=us_m,
        )

    def server_proof(self, client_nonce: bytes, server_nonce: bytes) -> bytes:
        return hmac.new(
            self.tcp_s2c_mac,
            b"srv-proof" + self.session_id + client_nonce + server_nonce + self.device_id,
            hashlib.sha256,
        ).digest()

    def client_proof(self, client_nonce: bytes, server_nonce: bytes) -> bytes:
        return hmac.new(
            self.tcp_c2s_mac,
            b"cli-proof" + self.session_id + client_nonce + server_nonce + self.device_id,
            hashlib.sha256,
        ).digest()


def spake2_server_step(
    code: str,
    device_id: bytes,
    client_nonce: bytes,
    p_a_bytes: bytes,
) -> tuple[bytes, bytes, bytes, bytes, bytes]:
    """Runs server side of SPAKE2 P-256. Returns (server_nonce, p_b_bytes, confirm_b, expected_confirm_a, derived_device_key)."""
    p_a = p256_decode(p_a_bytes)
    w = spake2_password_scalar(code)
    w_bytes = w.to_bytes(32, "big")
    wm = p256_mul(w, SPAKE2_M)
    k_base = p256_add(p_a, p256_neg(wm))
    if k_base is None:
        raise ValueError("Invalid SPAKE2 pA")

    y = secrets.randbelow(P256_N - 1) + 1
    p_b = p256_add(p256_mul(y, (P256_GX, P256_GY)), p256_mul(w, SPAKE2_N))
    k_shared = p256_mul(y, k_base)
    if p_b is None or k_shared is None:
        raise ValueError("Degenerate SPAKE2 state")

    server_nonce = os.urandom(16)
    p_b_bytes = p256_encode(p_b)
    k_bytes = p256_encode(k_shared)

    tt = hashlib.sha256(
        client_nonce + server_nonce + p_a_bytes + p_b_bytes + k_bytes + w_bytes + device_id
    ).digest()
    ke = hkdf_expand(tt, b"deckpad-spake2-key", 32)
    ka = hkdf_expand(tt, b"deckpad-spake2-mac", 32)
    confirm_b = hmac.new(ka, b"ConfirmB" + p_a_bytes + p_b_bytes, hashlib.sha256).digest()
    confirm_a = hmac.new(ka, b"ConfirmA" + p_a_bytes + p_b_bytes, hashlib.sha256).digest()
    return server_nonce, p_b_bytes, confirm_b, confirm_a, ke


def spake2_client_finish(
    code: str,
    device_id: bytes,
    x: int,
    p_a_bytes: bytes,
    client_nonce: bytes,
    server_nonce: bytes,
    p_b_bytes: bytes,
    confirm_b: bytes,
) -> tuple[bytes, bytes]:
    """Client verification helper (also used in tests). Returns (confirm_a, derived_device_key)."""
    p_b = p256_decode(p_b_bytes)
    w = spake2_password_scalar(code)
    w_bytes = w.to_bytes(32, "big")
    wn = p256_mul(w, SPAKE2_N)
    k_base = p256_add(p_b, p256_neg(wn))
    k_shared = p256_mul(x, k_base)
    if k_shared is None:
        raise ValueError("Degenerate SPAKE2 client key")

    k_bytes = p256_encode(k_shared)
    tt = hashlib.sha256(
        client_nonce + server_nonce + p_a_bytes + p_b_bytes + k_bytes + w_bytes + device_id
    ).digest()
    ke = hkdf_expand(tt, b"deckpad-spake2-key", 32)
    ka = hkdf_expand(tt, b"deckpad-spake2-mac", 32)
    expected_b = hmac.new(ka, b"ConfirmB" + p_a_bytes + p_b_bytes, hashlib.sha256).digest()
    if not hmac.compare_digest(confirm_b, expected_b):
        raise ValueError("SPAKE2 ConfirmB mismatch")
    confirm_a = hmac.new(ka, b"ConfirmA" + p_a_bytes + p_b_bytes, hashlib.sha256).digest()
    return confirm_a, ke
