"""Low-latency Win32 SendInput injector with deterministic held-input tracking & dead-man release."""
import ctypes
from ctypes import wintypes
import threading

user32 = ctypes.WinDLL("user32", use_last_error=True)

# Enable Per-Monitor DPI Awareness V2 if available so OS scaling never alters relative mouse deltas
try:
    # DPI_AWARENESS_CONTEXT_PER_MONITOR_AWARE_V2 = -4
    user32.SetProcessDpiAwarenessContext(ctypes.c_void_p(-4))
except Exception:
    try:
        user32.SetProcessDPIAware()
    except Exception:
        pass

INPUT_MOUSE = 0
INPUT_KEYBOARD = 1

MOUSEEVENTF_MOVE = 0x0001
MOUSEEVENTF_LEFTDOWN = 0x0002
MOUSEEVENTF_LEFTUP = 0x0004
MOUSEEVENTF_RIGHTDOWN = 0x0008
MOUSEEVENTF_RIGHTUP = 0x0010
MOUSEEVENTF_MIDDLEDOWN = 0x0020
MOUSEEVENTF_MIDDLEUP = 0x0040
MOUSEEVENTF_XDOWN = 0x0080
MOUSEEVENTF_XUP = 0x0100
MOUSEEVENTF_WHEEL = 0x0800
MOUSEEVENTF_HWHEEL = 0x01000

KEYEVENTF_EXTENDEDKEY = 0x0001
KEYEVENTF_KEYUP = 0x0002

VK_CONTROL = 0x11
SCAN_LCTRL = 0x1D

ULONG_PTR = ctypes.c_size_t


class MOUSEINPUT(ctypes.Structure):
    _fields_ = [
        ("dx", wintypes.LONG),
        ("dy", wintypes.LONG),
        ("mouseData", wintypes.DWORD),
        ("dwFlags", wintypes.DWORD),
        ("time", wintypes.DWORD),
        ("dwExtraInfo", ULONG_PTR),
    ]


class KEYBDINPUT(ctypes.Structure):
    _fields_ = [
        ("wVk", wintypes.WORD),
        ("wScan", wintypes.WORD),
        ("dwFlags", wintypes.DWORD),
        ("time", wintypes.DWORD),
        ("dwExtraInfo", ULONG_PTR),
    ]


class HARDWAREINPUT(ctypes.Structure):
    _fields_ = [
        ("uMsg", wintypes.DWORD),
        ("wParamL", wintypes.WORD),
        ("wParamH", wintypes.WORD),
    ]


class _INPUT_UNION(ctypes.Union):
    _fields_ = [
        ("mi", MOUSEINPUT),
        ("ki", KEYBDINPUT),
        ("hi", HARDWAREINPUT),
    ]


class INPUT(ctypes.Structure):
    _fields_ = [
        ("type", wintypes.DWORD),
        ("union", _INPUT_UNION),
    ]


user32.SendInput.argtypes = (wintypes.UINT, ctypes.POINTER(INPUT), ctypes.c_int)
user32.SendInput.restype = wintypes.UINT


class Win32Injector:
    """Thread-safe SendInput wrapper that tracks every held button and key for safe cleanup."""

    def __init__(self) -> None:
        self._lock = threading.Lock()
        self._held_buttons: set[int] = set()
        self._held_keys: set[tuple[int, int, bool]] = set()
        self._zoom_ctrl_held = False

    def _send(self, *events: INPUT) -> None:
        n = len(events)
        if n == 0:
            return
        arr = (INPUT * n)(*events)
        user32.SendInput(n, arr, ctypes.sizeof(INPUT))

    def _mouse_event(self, dx: int = 0, dy: int = 0, data: int = 0, flags: int = 0) -> INPUT:
        inp = INPUT()
        inp.type = INPUT_MOUSE
        inp.union.mi = MOUSEINPUT(dx=dx, dy=dy, mouseData=data & 0xFFFFFFFF, dwFlags=flags, time=0, dwExtraInfo=0)
        return inp

    def _key_event(self, vk: int, scan: int, down: bool, extended: bool) -> INPUT:
        flags = 0
        if extended:
            flags |= KEYEVENTF_EXTENDEDKEY
        if not down:
            flags |= KEYEVENTF_KEYUP
        inp = INPUT()
        inp.type = INPUT_KEYBOARD
        inp.union.ki = KEYBDINPUT(wVk=vk & 0xFFFF, wScan=scan & 0xFFFF, dwFlags=flags, time=0, dwExtraInfo=0)
        return inp

    def move(self, dx: int, dy: int) -> None:
        if dx == 0 and dy == 0:
            return
        with self._lock:
            self._send(self._mouse_event(dx=dx, dy=dy, flags=MOUSEEVENTF_MOVE))

    def scroll(self, sx: int, sy: int) -> None:
        evs = []
        if sy != 0:
            evs.append(self._mouse_event(data=sy, flags=MOUSEEVENTF_WHEEL))
        if sx != 0:
            evs.append(self._mouse_event(data=sx, flags=MOUSEEVENTF_HWHEEL))
        if evs:
            with self._lock:
                self._send(*evs)

    def button(self, btn: int, down: bool) -> None:
        flag = 0
        data = 0
        if btn == 1:
            flag = MOUSEEVENTF_LEFTDOWN if down else MOUSEEVENTF_LEFTUP
        elif btn == 2:
            flag = MOUSEEVENTF_RIGHTDOWN if down else MOUSEEVENTF_RIGHTUP
        elif btn == 3:
            flag = MOUSEEVENTF_MIDDLEDOWN if down else MOUSEEVENTF_MIDDLEUP
        elif btn == 4:
            flag = MOUSEEVENTF_XDOWN if down else MOUSEEVENTF_XUP
            data = 1
        elif btn == 5:
            flag = MOUSEEVENTF_XDOWN if down else MOUSEEVENTF_XUP
            data = 2
        else:
            return

        with self._lock:
            if down:
                self._held_buttons.add(btn)
            else:
                self._held_buttons.discard(btn)
            self._send(self._mouse_event(data=data, flags=flag))

    def zoom(self, phase: int, delta: int) -> None:
        with self._lock:
            evs = []
            if phase == 1:  # ZOOM_START
                if not self._zoom_ctrl_held:
                    self._zoom_ctrl_held = True
                    evs.append(self._key_event(VK_CONTROL, SCAN_LCTRL, True, False))
            elif phase == 2:  # ZOOM_DELTA
                if not self._zoom_ctrl_held:
                    self._zoom_ctrl_held = True
                    evs.append(self._key_event(VK_CONTROL, SCAN_LCTRL, True, False))
                if delta != 0:
                    evs.append(self._mouse_event(data=delta * 15, flags=MOUSEEVENTF_WHEEL))
            elif phase == 0:  # ZOOM_END
                if self._zoom_ctrl_held:
                    self._zoom_ctrl_held = False
                    if (VK_CONTROL, SCAN_LCTRL, False) not in self._held_keys:
                        evs.append(self._key_event(VK_CONTROL, SCAN_LCTRL, False, False))
            if evs:
                self._send(*evs)

    def key(self, vk: int, scan: int, down: bool, extended: bool) -> None:
        entry = (vk, scan, extended)
        with self._lock:
            if down:
                self._held_keys.add(entry)
            else:
                self._held_keys.discard(entry)
            self._send(self._key_event(vk, scan, down, extended))

    def combo(self, items: list[tuple[int, int, bool]]) -> None:
        if not items:
            return
        evs = [self._key_event(vk, scan, True, ext) for vk, scan, ext in items]
        evs.extend(self._key_event(vk, scan, False, ext) for vk, scan, ext in reversed(items))
        with self._lock:
            self._send(*evs)

    def release_all(self) -> None:
        with self._lock:
            evs: list[INPUT] = []
            if self._zoom_ctrl_held:
                self._zoom_ctrl_held = False
                evs.append(self._key_event(VK_CONTROL, SCAN_LCTRL, False, False))
            for vk, scan, ext in list(self._held_keys):
                evs.append(self._key_event(vk, scan, False, ext))
            self._held_keys.clear()
            for btn in list(self._held_buttons):
                if btn == 1:
                    evs.append(self._mouse_event(flags=MOUSEEVENTF_LEFTUP))
                elif btn == 2:
                    evs.append(self._mouse_event(flags=MOUSEEVENTF_RIGHTUP))
                elif btn == 3:
                    evs.append(self._mouse_event(flags=MOUSEEVENTF_MIDDLEUP))
                elif btn == 4:
                    evs.append(self._mouse_event(data=1, flags=MOUSEEVENTF_XUP))
                elif btn == 5:
                    evs.append(self._mouse_event(data=2, flags=MOUSEEVENTF_XUP))
            self._held_buttons.clear()
            if evs:
                self._send(*evs)
