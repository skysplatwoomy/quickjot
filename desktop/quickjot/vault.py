"""Keep credentials out of SQLite, process arguments and release artifacts."""

import os
import sys


class VaultError(Exception):
    pass


def _dpapi(data, encrypt):
    import ctypes as c
    from ctypes import wintypes as w

    class Blob(c.Structure):
        _fields_ = [("size", w.DWORD), ("data", c.c_void_p)]

    buffer = c.create_string_buffer(data)
    source = Blob(len(data), c.cast(buffer, c.c_void_p))
    result = Blob()
    dll = c.WinDLL("crypt32", use_last_error=True)
    call = dll.CryptProtectData if encrypt else dll.CryptUnprotectData
    call.argtypes = [c.POINTER(Blob), c.c_void_p, c.c_void_p, c.c_void_p, c.c_void_p, w.DWORD, c.POINTER(Blob)]
    if not call(c.byref(source), None, None, None, None, 1, c.byref(result)):
        raise VaultError("Windows could not unlock the saved credential.")
    try:
        return c.string_at(result.data, result.size)
    finally:
        c.windll.kernel32.LocalFree(c.c_void_p(result.data))


class Vault:
    def __init__(self, directory):
        self.directory = directory

    def token(self, source, value=None):
        """Read the source credential, write a new one, or clear it with ''."""
        if sys.platform == "win32":
            path = self.directory / (source + ".dpapi")
            if value is None:
                return _dpapi(path.read_bytes(), False).decode() if path.exists() else ""
            if value:
                tmp = path.with_suffix(".tmp")
                tmp.write_bytes(_dpapi(value.encode(), True))
                os.replace(tmp, path)
            else:
                path.unlink(missing_ok=True)
            return value
        try:
            import gi
            gi.require_version("Secret", "1")
            from gi.repository import Secret
            schema = Secret.Schema.new("dev.quickjot.Notion", Secret.SchemaFlags.NONE,
                                       {"source": Secret.SchemaAttributeType.STRING})
            attrs = {"source": source}
            if value is None:
                return Secret.password_lookup_sync(schema, attrs, None) or ""
            if not value:
                Secret.password_clear_sync(schema, attrs, None)
            elif not Secret.password_store_sync(schema, attrs, Secret.COLLECTION_DEFAULT,
                                               "Quickjot · Notion", value, None):
                raise VaultError("Could not save the token to your keyring.")
            return value
        except Exception as error:
            raise VaultError("Unlock the desktop keyring and try again.") from error
