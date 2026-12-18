"""Handle the Windows shortcut. Mint launches the resident app via its own shortcut manager."""

import ctypes as c
import sys

from PyQt5.QtCore import QAbstractNativeEventFilter
from PyQt5.QtWidgets import QApplication


class WindowsShortcut(QAbstractNativeEventFilter):
    HOTKEY = 0x514A

    def __init__(self, activate):
        super().__init__()
        from ctypes import wintypes as w
        self.activate = activate
        self.u = u = c.WinDLL("user32", use_last_error=True)
        self.name = "Win + Space"
        self.hook = None
        self.registered = u.RegisterHotKey(None, self.HOTKEY, 0x4008, 0x20)
        if not self.registered:
            # Windows often reserves Win+Space for switching input languages.
            # Handle only this chord and pass all other keyboard events straight on.
            self.space_down = False
            u.GetAsyncKeyState.restype = c.c_short
            u.CallNextHookEx.restype = c.c_ssize_t
            u.CallNextHookEx.argtypes = (w.HHOOK, c.c_int, w.WPARAM, w.LPARAM)
            u.SetWindowsHookExW.restype = w.HHOOK
            kernel = c.WinDLL("kernel32")
            kernel.GetModuleHandleW.restype = w.HMODULE
            callback = c.WINFUNCTYPE(c.c_ssize_t, c.c_int, w.WPARAM, w.LPARAM)
            self.callback = callback(self.handle_space)
            u.SetWindowsHookExW.argtypes = (c.c_int, callback, w.HMODULE, w.DWORD)
            self.hook = u.SetWindowsHookExW(13, self.callback, kernel.GetModuleHandleW(None), 0)
            if not self.hook:
                self.registered = u.RegisterHotKey(None, self.HOTKEY, 0x4003, 0x20)
                self.name = "Ctrl + Alt + Space" if self.registered else ""
        if self.registered:
            QApplication.instance().installNativeEventFilter(self)

    def handle_space(self, code, message, data):
        u = self.u
        if code == 0 and c.c_uint.from_address(data).value == 0x20:
            if message in (0x101, 0x105) and self.space_down:
                self.space_down = False
                return 1
            if message in (0x100, 0x104):
                if self.space_down:
                    return 1
                def pressed(key):
                    return u.GetAsyncKeyState(key) & 0x8000

                if (pressed(0x5B) or pressed(0x5C)) and not any(pressed(k) for k in (16, 17, 18)):
                    self.space_down = True
                    # An unassigned virtual key stops a bare Win release opening Start.
                    u.keybd_event(0xE8, 0, 0, 0)
                    u.keybd_event(0xE8, 0, 2, 0)
                    self.activate()
                    return 1
        return u.CallNextHookEx(None, code, message, data)

    def nativeEventFilter(self, event_type, message):
        from ctypes import wintypes as w
        if event_type in (b"windows_generic_MSG", b"windows_dispatcher_MSG"):
            msg = w.MSG.from_address(int(message))
            if msg.message == 0x312 and msg.wParam == self.HOTKEY:
                self.activate()
                return True, 0
        return False, 0

    def close(self):
        if self.hook:
            self.u.UnhookWindowsHookEx(c.c_void_p(self.hook))
        if self.registered:
            self.u.UnregisterHotKey(None, self.HOTKEY)
            QApplication.instance().removeNativeEventFilter(self)


def shortcut(activate):
    if sys.platform == "win32":
        return WindowsShortcut(activate)
    return None
