"""DeckPad unified companion server: USB loopback + encrypted Wi-Fi (TCP+UDP) + mDNS + pairing."""
import hmac
import json
import os
import socket
import struct
import threading
import time
from typing import Callable, Optional

from zeroconf import ServiceInfo, Zeroconf

from .app_watcher import ForegroundAppWatcher
from .bt_spp import BtSppServer
from .crypto_session import (
    DIR_TCP_C2S,
    DIR_TCP_S2C,
    DIR_UDP_C2S,
    DIR_UDP_S2C,
    SessionKeys,
    open_packet,
    seal_packet,
)
from .injector import Win32Injector
from .pairing import PairingManager, get_lan_ipv4s
from .protocol import (
    DEFAULT_TCP_PORT,
    DEFAULT_UDP_PORT,
    KEY_FLAG_DOWN,
    KEY_FLAG_EXTENDED,
    OP_AUTH_CHALLENGE,
    OP_AUTH_FAIL,
    OP_AUTH_HELLO,
    OP_AUTH_VERIFY,
    OP_BUTTON,
    OP_COMBO,
    OP_HELLO,
    OP_KEY,
    OP_MOVE,
    OP_PAIR_FAIL,
    OP_PAIR_QR,
    OP_PAIR_QR_RESP,
    OP_PAIR_SPAKE_A,
    OP_PAIR_SPAKE_B,
    OP_PAIR_SPAKE_CONFIRM,
    OP_PAIR_SPAKE_OK,
    OP_PAIR_USB,
    OP_PAIR_USB_RESP,
    OP_PING,
    OP_RELEASE_ALL,
    OP_SCROLL,
    OP_ZOOM,
    PROTOCOL_VERSION,
    encode_active_app,
    encode_active_app_payload,
    encode_hello_ack,
    encode_hello_ack_payload,
    encode_latency_ack,
    encode_latency_ack_payload,
    pack_frame,
    read_frame,
)
from .usb_bridge import AdbUsbBridge


class ActiveSession:
    def __init__(self, keys: SessionKeys, client_name: str, api_level: int, transport: str) -> None:
        self.keys = keys
        self.client_name = client_name
        self.api_level = api_level
        self.transport = transport
        self.highest_udp_seq = 0
        self.expected_tcp_seq = 1
        self.tcp_out_seq = 1
        self.udp_out_seq = 1
        self.udp_lock = threading.Lock()
        self.tcp_lock = threading.RLock()
        self.raw_sock: Optional[socket.socket] = None

    def next_tcp_out_seq(self) -> int:
        with self.tcp_lock:
            s = self.tcp_out_seq
            self.tcp_out_seq += 1
            return s

    def next_udp_out_seq(self) -> int:
        with self.udp_lock:
            s = self.udp_out_seq
            self.udp_out_seq += 1
            return s


class DeckPadServer:
    def __init__(
        self,
        tcp_port: int = DEFAULT_TCP_PORT,
        udp_port: int = DEFAULT_UDP_PORT,
        bind_host: str = "0.0.0.0",
        enable_mdns: bool = True,
        enable_usb_bridge: bool = True,
        enable_bt_spp: bool = True,
        storage_path: Optional[str] = None,
        log: Callable[[str], None] = print,
        on_status_change: Optional[Callable[[], None]] = None,
        port: Optional[int] = None,
    ) -> None:
        if port is not None:
            tcp_port = port
        self.tcp_port = tcp_port
        self.udp_port = udp_port
        self.bind_host = bind_host
        self.enable_mdns = enable_mdns
        self.enable_usb_bridge = enable_usb_bridge
        self.enable_bt_spp = enable_bt_spp
        self.log = log
        self.on_status_change = on_status_change
        self.host_name = socket.gethostname() or "Windows-PC"
        self.injector = Win32Injector()
        self.pairing = PairingManager(
            storage_path=storage_path,
            tcp_port=tcp_port,
            udp_port=udp_port,
            host_name=self.host_name,
            on_change=on_status_change,
        )

        self._stop_event = threading.Event()
        self._tcp_sock: Optional[socket.socket] = None
        self._udp_sock: Optional[socket.socket] = None
        self._zeroconf: Optional[Zeroconf] = None
        self._service_info: Optional[ServiceInfo] = None

        self._sessions_lock = threading.Lock()
        self._sessions: dict[bytes, ActiveSession] = {}
        self._plain_clients: list[tuple[socket.socket, threading.Lock]] = []
        self._connected_clients: list[str] = []
        self._bad_udp_dropped = 0
        self._app_watcher = ForegroundAppWatcher(on_change=self._broadcast_active_app)

        self._bridge: Optional[AdbUsbBridge] = (
            AdbUsbBridge(
                device_port=tcp_port,
                on_outbound_socket=lambda sock, lbl: self.handle_client(sock, lbl, is_usb=True),
                log=log,
            )
            if enable_usb_bridge
            else None
        )
        self._bt_spp: Optional[BtSppServer] = (
            BtSppServer(
                on_client=lambda sock, lbl: self.handle_client(sock, lbl, is_usb=True, link_label="BT-SPP"),
                log=log,
            )
            if enable_bt_spp
            else None
        )

    @property
    def is_running(self) -> bool:
        return self._tcp_sock is not None and not self._stop_event.is_set()

    @property
    def connected_summary(self) -> str:
        if not self.is_running:
            return "Server OFF (paused)"
        with self._sessions_lock:
            if not self._connected_clients:
                return "Listening (no device)"
            return ", ".join(self._connected_clients)

    @property
    def bad_udp_dropped(self) -> int:
        return self._bad_udp_dropped

    def start_background(self) -> None:
        """Starts TCP, UDP, mDNS, Bluetooth SPP, and USB bridge on background daemon threads."""
        if self.is_running:
            return
        self._stop_event.clear()

        tcp_srv = socket.socket(socket.AF_INET, socket.SOCK_STREAM)
        tcp_srv.setsockopt(socket.SOL_SOCKET, socket.SO_REUSEADDR, 1)
        tcp_srv.bind((self.bind_host, self.tcp_port))
        tcp_srv.listen(16)
        tcp_srv.settimeout(1.0)
        self._tcp_sock = tcp_srv
        self.tcp_port = tcp_srv.getsockname()[1]
        self.pairing.tcp_port = self.tcp_port

        udp_srv = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
        udp_srv.setsockopt(socket.SOL_SOCKET, socket.SO_REUSEADDR, 1)
        udp_srv.bind((self.bind_host, self.udp_port))
        udp_srv.settimeout(1.0)
        self._udp_sock = udp_srv
        self.udp_port = udp_srv.getsockname()[1]
        self.pairing.udp_port = self.udp_port

        self.log(
            f"[DeckPad] Listening TCP={self.bind_host}:{self.tcp_port} UDP={self.bind_host}:{self.udp_port}"
        )

        if self._bridge is not None:
            self._bridge.device_port = self.tcp_port
            self._bridge.start()
        if self._bt_spp is not None:
            self._bt_spp.start()
        self._app_watcher.start()
        if self.enable_mdns:
            threading.Thread(target=self._start_mdns, daemon=True, name="DeckPad-mDNS").start()

        threading.Thread(target=self._udp_loop, daemon=True, name="DeckPad-UDP").start()
        threading.Thread(target=self._tcp_accept_loop, daemon=True, name="DeckPad-TCP-Accept").start()
        if self.on_status_change:
            self.on_status_change()

    def serve_forever(self) -> None:
        self.start_background()
        try:
            while not self._stop_event.is_set():
                self._stop_event.wait(0.5)
        finally:
            self.stop()

    def stop(self) -> None:
        self._stop_event.set()
        self._app_watcher.stop()
        if self._bridge is not None:
            self._bridge.stop()
        if self._bt_spp is not None:
            self._bt_spp.stop()
        self._stop_mdns()
        for s in (self._tcp_sock, self._udp_sock):
            if s is not None:
                try:
                    s.close()
                except OSError:
                    pass
        self._tcp_sock = None
        self._udp_sock = None
        with self._sessions_lock:
            for sess in self._sessions.values():
                if sess.raw_sock is not None:
                    try:
                        sess.raw_sock.close()
                    except OSError:
                        pass
            for psock, _ in self._plain_clients:
                try:
                    psock.close()
                except OSError:
                    pass
            self._sessions.clear()
            self._plain_clients.clear()
            self._connected_clients.clear()
        self.injector.release_all()
        if self.on_status_change:
            self.on_status_change()

    def _start_mdns(self) -> None:
        try:
            ips = get_lan_ipv4s()
            addrs = [socket.inet_aton(ip) for ip in ips if not ip.startswith("127.")]
            if not addrs:
                addrs = [socket.inet_aton("127.0.0.1")]
            safe_host = "".join(c if c.isalnum() or c == "-" else "-" for c in self.host_name)[:32] or "PC"
            info = ServiceInfo(
                "_deckpad._tcp.local.",
                f"DeckPad-{safe_host}._deckpad._tcp.local.",
                addresses=addrs,
                port=self.tcp_port,
                properties={
                    b"id": self.pairing.server_id.encode("utf-8"),
                    b"name": self.host_name.encode("utf-8"),
                    b"udp": str(self.udp_port).encode("ascii"),
                    b"proto": str(PROTOCOL_VERSION).encode("ascii"),
                },
            )
            zc = Zeroconf()
            zc.register_service(info)
            if self._stop_event.is_set():
                try:
                    zc.unregister_service(info)
                    zc.close()
                except Exception:
                    pass
                return
            self._zeroconf = zc
            self._service_info = info
            self.log(f"[mDNS] Advertising _deckpad._tcp.local. on {ips} port {self.tcp_port}/{self.udp_port}")
        except Exception as exc:
            self.log(f"[mDNS] Disabled ({exc})")

    def _stop_mdns(self) -> None:
        if self._zeroconf is not None:
            try:
                if self._service_info is not None:
                    self._zeroconf.unregister_service(self._service_info)
                self._zeroconf.close()
            except Exception:
                pass
            self._zeroconf = None
            self._service_info = None

    def _tcp_accept_loop(self) -> None:
        srv = self._tcp_sock
        while srv is not None and not self._stop_event.is_set():
            try:
                client, addr = srv.accept()
            except TimeoutError:
                continue
            except OSError:
                break
            client.setsockopt(socket.IPPROTO_TCP, socket.TCP_NODELAY, 1)
            is_usb = addr[0] == "127.0.0.1"
            threading.Thread(
                target=self.handle_client,
                args=(client, f"{addr[0]}:{addr[1]}", is_usb),
                daemon=True,
            ).start()

    def _udp_loop(self) -> None:
        sock = self._udp_sock
        while sock is not None and not self._stop_event.is_set():
            try:
                data, addr = sock.recvfrom(2048)
            except TimeoutError:
                continue
            except OSError:
                break

            t_rx_ns = time.perf_counter_ns()
            if len(data) < 33:
                self._bad_udp_dropped += 1
                continue

            session_id = data[:8]
            with self._sessions_lock:
                sess = self._sessions.get(session_id)
            if sess is None:
                # Reject packets replayed from old sessions or forged IDs silently
                self._bad_udp_dropped += 1
                continue

            try:
                seq, payload = open_packet(
                    sess.keys.udp_c2s_enc,
                    sess.keys.udp_c2s_mac,
                    DIR_UDP_C2S,
                    session_id,
                    data,
                )
            except Exception:
                # Silently drop bad UDP packets; never lock out or reply
                self._bad_udp_dropped += 1
                continue

            with sess.udp_lock:
                if seq <= sess.highest_udp_seq:
                    # Stale out-of-order pointer/scroll or replay within session
                    self._bad_udp_dropped += 1
                    continue
                sess.highest_udp_seq = seq

            probe_id = self._dispatch_payload(payload)
            if probe_id != 0:
                work_us = max(0, (time.perf_counter_ns() - t_rx_ns) // 1000)
                ack_plain = encode_latency_ack_payload(probe_id, work_us)
                ack_pkt = seal_packet(
                    sess.keys.udp_s2c_enc,
                    sess.keys.udp_s2c_mac,
                    DIR_UDP_S2C,
                    session_id,
                    sess.next_udp_out_seq(),
                    ack_plain,
                )
                try:
                    sock.sendto(ack_pkt, addr)
                except OSError:
                    pass

    def handle_client(self, sock: socket.socket, label: str, is_usb: bool = False, link_label: str = "USB") -> None:
        sock.settimeout(3.0)
        client_tag: Optional[str] = None
        sess_obj: Optional[ActiveSession] = None
        try:
            first = read_frame(sock)
            if not first:
                return
            op = first[0]

            if op in (OP_PAIR_QR, OP_PAIR_SPAKE_A, OP_PAIR_USB):
                self._handle_pairing_handshake(sock, op, first, is_usb)
                return

            if op == OP_HELLO:
                # Plaintext OP_HELLO allowed ONLY over local USB loopback or OS-paired BT RFCOMM
                if not is_usb:
                    self.log(f"[Security] Rejected plaintext HELLO from non-USB peer {label}")
                    return
                self._run_usb_plaintext_session(sock, first, label, link_label)
                return

            if op == OP_AUTH_HELLO:
                sess_obj = self._authenticate_encrypted_session(sock, first, label, is_usb)
                if sess_obj is None:
                    return
                sess_obj.raw_sock = sock
                client_tag = f"{sess_obj.client_name} ({sess_obj.transport})"
                with self._sessions_lock:
                    self._sessions[sess_obj.keys.session_id] = sess_obj
                    self._connected_clients.append(client_tag)
                if self.on_status_change:
                    self.on_status_change()
                self.log(f"[DeckPad] Encrypted session active: {client_tag}")
                if self._app_watcher.current_exe:
                    self._send_active_app_to_encrypted(sess_obj, self._app_watcher.current_exe)
                self._run_encrypted_tcp_loop(sock, sess_obj)
        except (EOFError, TimeoutError, OSError, struct.error, ValueError):
            pass
        finally:
            if sess_obj is not None:
                with self._sessions_lock:
                    self._sessions.pop(sess_obj.keys.session_id, None)
                    if client_tag in self._connected_clients:
                        self._connected_clients.remove(client_tag)
                self.injector.release_all()
                if self.on_status_change:
                    self.on_status_change()
                self.log(f"[DeckPad] Disconnected & released held inputs: {client_tag}")
            try:
                sock.close()
            except OSError:
                pass

    def _handle_pairing_handshake(self, sock: socket.socket, op: int, first: bytes, is_usb: bool) -> None:
        if op == OP_PAIR_QR:
            # [op:1][dev_id:8][client_nonce:16][pub:65][tag:32][name_len:1][name]
            if len(first) < 1 + 8 + 16 + 65 + 32 + 1:
                self._send_pair_fail(sock, "Malformed QR pair packet")
                return
            dev_id = first[1:9]
            cli_nonce = first[9:25]
            cli_pub = first[25:90]
            cli_tag = first[90:122]
            name_len = first[122]
            dev_name = first[123 : 123 + name_len].decode("utf-8", "replace") or dev_id.hex()

            ok, srv_pub, srv_nonce, srv_tag, err = self.pairing.handle_qr_pair(
                dev_id, dev_name, cli_pub, cli_nonce, cli_tag
            )
            if not ok:
                self._send_pair_fail(sock, err)
                return
            meta = json.dumps(
                {
                    "host_name": self.host_name,
                    "server_id": self.pairing.server_id,
                    "ips": get_lan_ipv4s(),
                    "tcp_port": self.tcp_port,
                    "udp_port": self.udp_port,
                }
            ).encode("utf-8")
            resp = struct.pack("!B", OP_PAIR_QR_RESP) + srv_pub + srv_nonce + srv_tag + struct.pack("!H", len(meta)) + meta
            sock.sendall(pack_frame(resp))
            self.log(f"[Pairing] QR paired device: {dev_name}")
            return

        if op == OP_PAIR_SPAKE_A:
            # [op:1][dev_id:8][client_nonce:16][pA:65][name_len:1][name]
            if len(first) < 1 + 8 + 16 + 65 + 1:
                self._send_pair_fail(sock, "Malformed SPAKE2 message")
                return
            dev_id = first[1:9]
            cli_nonce = first[9:25]
            p_a = first[25:90]
            name_len = first[90]
            dev_name = first[91 : 91 + name_len].decode("utf-8", "replace") or dev_id.hex()

            ok, srv_nonce, p_b, confirm_b, err = self.pairing.handle_spake_start(
                dev_id, dev_name, cli_nonce, p_a
            )
            if not ok:
                self._send_pair_fail(sock, err)
                return
            resp_b = struct.pack("!B", OP_PAIR_SPAKE_B) + srv_nonce + p_b + confirm_b
            sock.sendall(pack_frame(resp_b))

            confirm_frame = read_frame(sock)
            if len(confirm_frame) < 33 or confirm_frame[0] != OP_PAIR_SPAKE_CONFIRM:
                self._send_pair_fail(sock, "Expected SPAKE2 confirm")
                return
            ok2, err2 = self.pairing.handle_spake_confirm(dev_id, confirm_frame[1:33])
            if not ok2:
                self._send_pair_fail(sock, err2)
                return
            meta = json.dumps(
                {
                    "host_name": self.host_name,
                    "server_id": self.pairing.server_id,
                    "ips": get_lan_ipv4s(),
                    "tcp_port": self.tcp_port,
                    "udp_port": self.udp_port,
                }
            ).encode("utf-8")
            sock.sendall(pack_frame(struct.pack("!BH", OP_PAIR_SPAKE_OK, len(meta)) + meta))
            self.log(f"[Pairing] SPAKE2 paired device: {dev_name}")
            return

        if op == OP_PAIR_USB:
            if not is_usb:
                self._send_pair_fail(sock, "USB pairing allowed only over local USB")
                return
            if len(first) < 10:
                self._send_pair_fail(sock, "Malformed USB pair message")
                return
            dev_id = first[1:9]
            name_len = first[9]
            dev_name = first[10 : 10 + name_len].decode("utf-8", "replace") or dev_id.hex()
            device_key = self.pairing.provision_usb_device(dev_id, dev_name)
            meta = json.dumps(
                {
                    "host_name": self.host_name,
                    "server_id": self.pairing.server_id,
                    "ips": get_lan_ipv4s(),
                    "tcp_port": self.tcp_port,
                    "udp_port": self.udp_port,
                }
            ).encode("utf-8")
            resp = struct.pack("!B", OP_PAIR_USB_RESP) + device_key + struct.pack("!H", len(meta)) + meta
            sock.sendall(pack_frame(resp))
            self.log(f"[Pairing] USB provisioned device: {dev_name}")

    def _send_pair_fail(self, sock: socket.socket, reason: str) -> None:
        try:
            b = reason.encode("utf-8")[:128]
            sock.sendall(pack_frame(struct.pack("!BB", OP_PAIR_FAIL, len(b)) + b))
        except OSError:
            pass

    def _authenticate_encrypted_session(
        self, sock: socket.socket, hello: bytes, label: str, is_usb: bool
    ) -> Optional[ActiveSession]:
        # [op:1][proto:1][device_id:8][client_nonce:32]
        if len(hello) < 42:
            return None
        _op, _proto = hello[0], hello[1]
        device_id = hello[2:10]
        client_nonce = hello[10:42]
        device_key = self.pairing.get_device_key(device_id)
        if device_key is None:
            try:
                sock.sendall(pack_frame(bytes([OP_AUTH_FAIL])))
            except OSError:
                pass
            return None

        server_nonce = os.urandom(32)
        session_id = os.urandom(8)
        while session_id == b"\x00" * 8:
            session_id = os.urandom(8)

        keys = SessionKeys.derive(device_key, device_id, client_nonce, server_nonce, session_id)
        srv_proof = keys.server_proof(client_nonce, server_nonce)
        challenge = struct.pack("!B", OP_AUTH_CHALLENGE) + session_id + server_nonce + srv_proof
        sock.sendall(pack_frame(challenge))

        verify = read_frame(sock)
        # [op:1][cli_proof:32][api:2][name_len:1][name]
        if len(verify) < 36 or verify[0] != OP_AUTH_VERIFY:
            return None
        cli_proof = verify[1:33]
        if not hmac.compare_digest(cli_proof, keys.client_proof(client_nonce, server_nonce)):
            try:
                sock.sendall(pack_frame(bytes([OP_AUTH_FAIL])))
            except OSError:
                pass
            return None

        (api_level, name_len) = struct.unpack("!HB", verify[33:36])
        client_name = verify[36 : 36 + name_len].decode("utf-8", "replace") or label
        transport = "USB" if is_usb else "Wi-Fi"

        sess = ActiveSession(keys, client_name, api_level, transport)
        ack_plain = encode_hello_ack_payload(self.host_name)
        ack_sealed = seal_packet(
            keys.tcp_s2c_enc,
            keys.tcp_s2c_mac,
            DIR_TCP_S2C,
            session_id,
            sess.next_tcp_out_seq(),
            ack_plain,
        )
        sock.sendall(pack_frame(ack_sealed))
        return sess

    def _run_encrypted_tcp_loop(self, sock: socket.socket, sess: ActiveSession) -> None:
        sock.settimeout(2.2)
        while not self._stop_event.is_set():
            raw_pkt = read_frame(sock)
            t_rx_ns = time.perf_counter_ns()
            seq, payload = open_packet(
                sess.keys.tcp_c2s_enc,
                sess.keys.tcp_c2s_mac,
                DIR_TCP_C2S,
                sess.keys.session_id,
                raw_pkt,
            )
            if seq != sess.expected_tcp_seq:
                raise ValueError(f"TCP seq mismatch: got {seq}, expected {sess.expected_tcp_seq}")
            sess.expected_tcp_seq += 1

            probe_id = self._dispatch_payload(payload)
            if probe_id != 0:
                work_us = max(0, (time.perf_counter_ns() - t_rx_ns) // 1000)
                ack_plain = encode_latency_ack_payload(probe_id, work_us)
                ack_sealed = seal_packet(
                    sess.keys.tcp_s2c_enc,
                    sess.keys.tcp_s2c_mac,
                    DIR_TCP_S2C,
                    sess.keys.session_id,
                    sess.next_tcp_out_seq(),
                    ack_plain,
                )
                with sess.tcp_lock:
                    sock.sendall(pack_frame(ack_sealed))

    def _send_active_app_to_encrypted(self, sess: ActiveSession, exe_name: str) -> None:
        sock = sess.raw_sock
        if sock is None:
            return
        try:
            payload = encode_active_app_payload(exe_name)
            with sess.tcp_lock:
                seq = sess.tcp_out_seq
                sess.tcp_out_seq += 1
                sealed = seal_packet(
                    sess.keys.tcp_s2c_enc,
                    sess.keys.tcp_s2c_mac,
                    DIR_TCP_S2C,
                    sess.keys.session_id,
                    seq,
                    payload,
                )
                sock.sendall(pack_frame(sealed))
        except OSError:
            pass

    def _broadcast_active_app(self, exe_name: str) -> None:
        with self._sessions_lock:
            enc_sessions = list(self._sessions.values())
            plain_list = list(self._plain_clients)
        for sess in enc_sessions:
            self._send_active_app_to_encrypted(sess, exe_name)
        frame = encode_active_app(exe_name)
        for sock, lock in plain_list:
            try:
                with lock:
                    sock.sendall(frame)
            except OSError:
                pass

    def _run_usb_plaintext_session(self, sock: socket.socket, hello: bytes, label: str, link_label: str = "USB") -> None:
        sock.settimeout(2.0)
        if len(hello) < 5:
            return
        _, _proto, api_level, name_len = struct.unpack("!BBHB", hello[:5])
        client_name = hello[5 : 5 + name_len].decode("utf-8", "replace") or label
        tx_lock = threading.Lock()
        plain_entry = (sock, tx_lock)
        with tx_lock:
            sock.sendall(encode_hello_ack(self.host_name))
            if self._app_watcher.current_exe:
                sock.sendall(encode_active_app(self._app_watcher.current_exe))
        tag = f"{client_name} ({link_label})"
        with self._sessions_lock:
            self._connected_clients.append(tag)
            self._plain_clients.append(plain_entry)
        if self.on_status_change:
            self.on_status_change()
        self.log(f"[DeckPad] Connected ({link_label}): {client_name} (API {api_level}) via {label}")

        try:
            while not self._stop_event.is_set():
                frame = read_frame(sock)
                t_rx_ns = time.perf_counter_ns()
                probe_id = self._dispatch_payload(frame)
                if probe_id != 0:
                    work_us = max(0, (time.perf_counter_ns() - t_rx_ns) // 1000)
                    with tx_lock:
                        sock.sendall(encode_latency_ack(probe_id, work_us))
        finally:
            self.injector.release_all()
            with self._sessions_lock:
                if tag in self._connected_clients:
                    self._connected_clients.remove(tag)
                if plain_entry in self._plain_clients:
                    self._plain_clients.remove(plain_entry)
            if self.on_status_change:
                self.on_status_change()
            self.log(f"[DeckPad] Disconnected & released all held inputs: {client_name}")

    def _dispatch_payload(self, frame: bytes) -> int:
        if not frame:
            return 0
        op = frame[0]
        probe_id = 0
        if op == OP_MOVE and len(frame) >= 17:
            _, _seq, dx, dy, probe_id, _age = struct.unpack("!Bihhii", frame[:17])
            self.injector.move(dx, dy)
        elif op == OP_SCROLL and len(frame) >= 17:
            _, _seq, sx, sy, probe_id, _age = struct.unpack("!Bihhii", frame[:17])
            self.injector.scroll(sx, sy)
        elif op == OP_ZOOM and len(frame) >= 4:
            _, phase, delta = struct.unpack("!BBh", frame[:4])
            self.injector.zoom(phase, delta)
        elif op == OP_BUTTON and len(frame) >= 11:
            _, btn, down, probe_id, _age = struct.unpack("!BBBii", frame[:11])
            self.injector.button(btn, down != 0)
        elif op == OP_KEY and len(frame) >= 14:
            _, vk, scan, flags, probe_id, _age = struct.unpack("!BHHBii", frame[:14])
            self.injector.key(
                vk,
                scan,
                down=(flags & KEY_FLAG_DOWN) != 0,
                extended=(flags & KEY_FLAG_EXTENDED) != 0,
            )
        elif op == OP_COMBO and len(frame) >= 2:
            count = frame[1]
            items: list[tuple[int, int, bool]] = []
            pos = 2
            for _ in range(count):
                if pos + 5 > len(frame):
                    break
                vk, scan, ext = struct.unpack("!HHB", frame[pos : pos + 5])
                items.append((vk, scan, ext != 0))
                pos += 5
            self.injector.combo(items)
        elif op == OP_RELEASE_ALL:
            self.injector.release_all()
        elif op == OP_PING and len(frame) >= 5:
            _, probe_id = struct.unpack("!Bi", frame[:5])
        return probe_id


# Backward-compatible alias for Phase 1a test imports
DeckPadUsbServer = DeckPadServer
