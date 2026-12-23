"""Windows Bluetooth RFCOMM/SPP server using native Win32 ws2_32.dll (AF_BTH) + optional COM port."""
import ctypes
from ctypes import wintypes
import socket
import threading
from typing import Callable, Optional

ws2 = ctypes.WinDLL("ws2_32", use_last_error=True)

AF_BTH = 32
SOCK_STREAM = 1
BTHPROTO_RFCOMM = 3
BT_PORT_ANY = 0xFFFFFFFF
NS_BTH = 16
RNRSERVICE_REGISTER = 0
RNRSERVICE_DELETE = 1
SOL_SOCKET = 0xFFFF
SO_RCVTIMEO = 0x1006
INVALID_SOCKET = ctypes.c_size_t(-1).value


class SOCKADDR_BTH(ctypes.Structure):
    _pack_ = 1
    _fields_ = [
        ("addressFamily", ctypes.c_uint16),
        ("btAddr", ctypes.c_uint64),
        ("serviceClassId", ctypes.c_byte * 16),
        ("port", ctypes.c_uint32),
    ]


class GUID(ctypes.Structure):
    _fields_ = [
        ("Data1", ctypes.c_uint32),
        ("Data2", ctypes.c_uint16),
        ("Data3", ctypes.c_uint16),
        ("Data4", ctypes.c_uint8 * 8),
    ]


class SOCKET_ADDRESS(ctypes.Structure):
    _fields_ = [("lpSockaddr", ctypes.c_void_p), ("iSockaddrLength", ctypes.c_int)]


class CSADDR_INFO(ctypes.Structure):
    _fields_ = [
        ("LocalAddr", SOCKET_ADDRESS),
        ("RemoteAddr", SOCKET_ADDRESS),
        ("iSocketType", ctypes.c_int),
        ("iProtocol", ctypes.c_int),
    ]


class WSAQUERYSETW(ctypes.Structure):
    _fields_ = [
        ("dwSize", wintypes.DWORD),
        ("lpszServiceInstanceName", wintypes.LPWSTR),
        ("lpServiceClassId", ctypes.POINTER(GUID)),
        ("lpVersion", ctypes.c_void_p),
        ("lpszComment", wintypes.LPWSTR),
        ("dwNameSpace", wintypes.DWORD),
        ("lpNSProviderId", ctypes.c_void_p),
        ("lpszContext", wintypes.LPWSTR),
        ("dwNumberOfProtocols", wintypes.DWORD),
        ("lpafpProtocols", ctypes.c_void_p),
        ("lpszQueryString", wintypes.LPWSTR),
        ("dwNumberOfCsAddrs", wintypes.DWORD),
        ("lpcsaBuffer", ctypes.POINTER(CSADDR_INFO)),
        ("dwOutputFlags", wintypes.DWORD),
        ("lpBlob", ctypes.c_void_p),
    ]


ws2.socket.argtypes = (ctypes.c_int, ctypes.c_int, ctypes.c_int)
ws2.socket.restype = ctypes.c_size_t
ws2.bind.argtypes = (ctypes.c_size_t, ctypes.c_void_p, ctypes.c_int)
ws2.bind.restype = ctypes.c_int
ws2.listen.argtypes = (ctypes.c_size_t, ctypes.c_int)
ws2.listen.restype = ctypes.c_int
ws2.accept.argtypes = (ctypes.c_size_t, ctypes.c_void_p, ctypes.POINTER(ctypes.c_int))
ws2.accept.restype = ctypes.c_size_t
ws2.getsockname.argtypes = (ctypes.c_size_t, ctypes.c_void_p, ctypes.POINTER(ctypes.c_int))
ws2.getsockname.restype = ctypes.c_int
ws2.recv.argtypes = (ctypes.c_size_t, ctypes.c_char_p, ctypes.c_int, ctypes.c_int)
ws2.recv.restype = ctypes.c_int
ws2.send.argtypes = (ctypes.c_size_t, ctypes.c_char_p, ctypes.c_int, ctypes.c_int)
ws2.send.restype = ctypes.c_int
ws2.setsockopt.argtypes = (ctypes.c_size_t, ctypes.c_int, ctypes.c_int, ctypes.c_void_p, ctypes.c_int)
ws2.setsockopt.restype = ctypes.c_int
ws2.closesocket.argtypes = (ctypes.c_size_t,)
ws2.closesocket.restype = ctypes.c_int
ws2.WSASetServiceW.argtypes = (ctypes.POINTER(WSAQUERYSETW), ctypes.c_int, wintypes.DWORD)
ws2.WSASetServiceW.restype = ctypes.c_int


class WinsockBthSocket:
    """Socket-compatible adapter around a connected Winsock2 AF_BTH handle."""

    def __init__(self, handle: int) -> None:
        self._handle = handle
        self._closed = False

    def settimeout(self, seconds: Optional[float]) -> None:
        if self._closed:
            return
        ms = wintypes.DWORD(max(1, int((seconds or 0) * 1000)))
        ws2.setsockopt(self._handle, SOL_SOCKET, SO_RCVTIMEO, ctypes.byref(ms), ctypes.sizeof(ms))

    def recv(self, n: int) -> bytes:
        if self._closed or n <= 0:
            return b""
        buf = ctypes.create_string_buffer(n)
        rc = ws2.recv(self._handle, buf, n, 0)
        if rc == 0:
            return b""
        if rc < 0:
            err = ws2.WSAGetLastError()
            if err == 10060:  # WSAETIMEDOUT
                raise TimeoutError("BT SPP read timed out")
            raise OSError(f"BT SPP recv error {err}")
        return buf.raw[:rc]

    def sendall(self, data: bytes) -> None:
        if self._closed:
            raise OSError("BT socket closed")
        view = memoryview(data)
        total = 0
        while total < len(data):
            chunk = bytes(view[total:])
            rc = ws2.send(self._handle, chunk, len(chunk), 0)
            if rc <= 0:
                raise OSError(f"BT SPP send error {ws2.WSAGetLastError()}")
            total += rc

    def close(self) -> None:
        if not self._closed:
            self._closed = True
            ws2.closesocket(self._handle)


class BtSppServer:
    """Listens on Windows Bluetooth RFCOMM SPP UUID 00001101-0000-1000-8000-00805F9B34FB."""

    def __init__(
        self,
        on_client: Callable[[WinsockBthSocket, str], None],
        log: Callable[[str], None] = print,
    ) -> None:
        self.on_client = on_client
        self.log = log
        self._stop = threading.Event()
        self._listen_handle: Optional[int] = None
        self._queryset: Optional[WSAQUERYSETW] = None
        self._channel: int = 0

    @property
    def channel(self) -> int:
        return self._channel

    def start(self) -> bool:
        try:
            # Ensure Winsock initialized
            socket.socket().close()
            h = ws2.socket(AF_BTH, SOCK_STREAM, BTHPROTO_RFCOMM)
            if h == INVALID_SOCKET:
                self.log(f"[BT-SPP] Radio unavailable (err={ws2.WSAGetLastError()})")
                return False

            addr = SOCKADDR_BTH()
            addr.addressFamily = AF_BTH
            addr.port = BT_PORT_ANY
            if ws2.bind(h, ctypes.byref(addr), ctypes.sizeof(addr)) != 0:
                err = ws2.WSAGetLastError()
                ws2.closesocket(h)
                self.log(f"[BT-SPP] Bind failed (err={err})")
                return False

            ln = ctypes.c_int(ctypes.sizeof(addr))
            ws2.getsockname(h, ctypes.byref(addr), ctypes.byref(ln))
            self._channel = int(addr.port)
            if ws2.listen(h, 4) != 0:
                ws2.closesocket(h)
                return False

            # Keep strong references for SDP lifetime
            self._addr_keep = addr
            self._guid_keep = GUID(
                0x00001101,
                0x0000,
                0x1000,
                (ctypes.c_uint8 * 8)(0x80, 0x00, 0x00, 0x80, 0x5F, 0x9B, 0x34, 0xFB),
            )
            self._csa_keep = CSADDR_INFO(
                SOCKET_ADDRESS(ctypes.addressof(self._addr_keep), ctypes.sizeof(self._addr_keep)),
                SOCKET_ADDRESS(ctypes.addressof(self._addr_keep), ctypes.sizeof(self._addr_keep)),
                SOCK_STREAM,
                BTHPROTO_RFCOMM,
            )
            qs = WSAQUERYSETW()
            qs.dwSize = ctypes.sizeof(WSAQUERYSETW)
            qs.lpszServiceInstanceName = "DeckPad SPP"
            qs.lpszComment = "DeckPad Bluetooth SPP Touchpad & Keyboard"
            qs.lpServiceClassId = ctypes.pointer(self._guid_keep)
            qs.dwNameSpace = NS_BTH
            qs.dwNumberOfCsAddrs = 1
            qs.lpcsaBuffer = ctypes.pointer(self._csa_keep)
            if ws2.WSASetServiceW(ctypes.byref(qs), RNRSERVICE_REGISTER, 0) != 0:
                self.log(f"[BT-SPP] SDP register failed (err={ws2.WSAGetLastError()})")
            else:
                self._queryset = qs

            self._listen_handle = h
            self._stop.clear()
            threading.Thread(target=self._accept_loop, daemon=True, name="DeckPad-BT-SPP").start()
            self.log(f"[BT-SPP] Listening on RFCOMM channel {self._channel} (UUID 1101)")
            return True
        except Exception as exc:
            self.log(f"[BT-SPP] Init skipped: {exc}")
            return False

    def stop(self) -> None:
        self._stop.set()
        if self._queryset is not None:
            try:
                ws2.WSASetServiceW(ctypes.byref(self._queryset), RNRSERVICE_DELETE, 0)
            except Exception:
                pass
            self._queryset = None
        if self._listen_handle is not None:
            try:
                ws2.closesocket(self._listen_handle)
            except Exception:
                pass
            self._listen_handle = None

    def _accept_loop(self) -> None:
        while not self._stop.is_set() and self._listen_handle is not None:
            cli_addr = SOCKADDR_BTH()
            cli_len = ctypes.c_int(ctypes.sizeof(cli_addr))
            cli_h = ws2.accept(self._listen_handle, ctypes.byref(cli_addr), ctypes.byref(cli_len))
            if cli_h == INVALID_SOCKET:
                if self._stop.is_set():
                    break
                continue
            bt_mac = f"{cli_addr.btAddr:012x}"
            sock_wrap = WinsockBthSocket(cli_h)
            threading.Thread(
                target=self.on_client,
                args=(sock_wrap, f"bt-spp:{bt_mac}"),
                daemon=True,
            ).start()
