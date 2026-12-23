"""Binary wire protocol shared with com.deck.pad Android client."""
import socket
import struct

PROTOCOL_VERSION = 1
DEFAULT_TCP_PORT = 5005
DEFAULT_UDP_PORT = 5006

# Input / Telemetry Opcodes
OP_HELLO = 0x01
OP_MOVE = 0x02
OP_SCROLL = 0x03
OP_ZOOM = 0x04
OP_BUTTON = 0x05
OP_KEY = 0x06
OP_COMBO = 0x07
OP_RELEASE_ALL = 0x08
OP_LATENCY_ACK = 0x09
OP_PING = 0x0A
OP_HELLO_ACK = 0x0B
OP_ACTIVE_APP = 0x0C

# Session Auth Opcodes (Wi-Fi / Encrypted)
OP_AUTH_HELLO = 0x10
OP_AUTH_CHALLENGE = 0x11
OP_AUTH_VERIFY = 0x12
OP_AUTH_FAIL = 0x13

# Pairing Opcodes
OP_PAIR_QR = 0x20
OP_PAIR_QR_RESP = 0x21
OP_PAIR_SPAKE_A = 0x22
OP_PAIR_SPAKE_B = 0x23
OP_PAIR_SPAKE_CONFIRM = 0x24
OP_PAIR_SPAKE_OK = 0x25
OP_PAIR_USB = 0x26
OP_PAIR_USB_RESP = 0x27
OP_PAIR_FAIL = 0x2F

BTN_LEFT = 1
BTN_RIGHT = 2
BTN_MIDDLE = 3
BTN_X1 = 4
BTN_X2 = 5

ZOOM_END = 0
ZOOM_START = 1
ZOOM_DELTA = 2

KEY_FLAG_DOWN = 0x01
KEY_FLAG_EXTENDED = 0x02


def recv_exact(sock: socket.socket, n: int) -> bytes:
    buf = bytearray()
    while len(buf) < n:
        chunk = sock.recv(n - len(buf))
        if not chunk:
            raise EOFError("Socket closed")
        buf.extend(chunk)
    return bytes(buf)


def read_frame(sock: socket.socket, max_len: int = 4096) -> bytes:
    hdr = recv_exact(sock, 2)
    (length,) = struct.unpack("!H", hdr)
    if length <= 0 or length > max_len:
        raise ValueError(f"Invalid frame length: {length}")
    return recv_exact(sock, length)


def pack_frame(payload: bytes) -> bytes:
    return struct.pack("!H", len(payload)) + payload


def encode_hello_ack_payload(host_name: str, flags: int = 0) -> bytes:
    name_bytes = host_name.encode("utf-8")[:64]
    return struct.pack("!BBBB", OP_HELLO_ACK, PROTOCOL_VERSION, flags, len(name_bytes)) + name_bytes


def encode_hello_ack(host_name: str, flags: int = 0) -> bytes:
    return pack_frame(encode_hello_ack_payload(host_name, flags))


def encode_latency_ack_payload(probe_id: int, server_work_us: int) -> bytes:
    return struct.pack("!BiI", OP_LATENCY_ACK, probe_id, server_work_us & 0xFFFFFFFF)


def encode_latency_ack(probe_id: int, server_work_us: int) -> bytes:
    return pack_frame(encode_latency_ack_payload(probe_id, server_work_us))


def encode_active_app_payload(exe_name: str) -> bytes:
    b = exe_name.encode("utf-8")[:64]
    return struct.pack("!BB", OP_ACTIVE_APP, len(b)) + b


def encode_active_app(exe_name: str) -> bytes:
    return pack_frame(encode_active_app_payload(exe_name))
