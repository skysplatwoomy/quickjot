# native/core

Everything the Linux client does that is not drawing. `native/ui` calls it and owns the event loop.

- `Listener.fd` and `Worker.fd` never change. Poll them for reading along with the X connection, then call `accept` or `drain`. Neither call blocks, so a poll that is still ready simply returns again.
- `merge` when the entries change, `filter` on each keystroke. `filter` returns indices into what `merge` returned.
- Every failure is a `Problem` with the sentence to show.
- `Worker.spawn` starts Python. Call it once, after the first paint; restarts are its own business. It and `drain` need `std.sys.Clock`.
- `fallback(action)` replaces the process with the Python client. It returns only if that fails.
- When `ui.run` ends, or before `fallback`, call `Worker.stop` and then `Listener.close`: whoever takes the lock next must find no uploader.
- `main` has already called `use_locale`, so `ui.run` gets `core.Locale` for `timestamp` and `Store.pending`.
- `Store` belongs to one thread. It never delivers anything: after a save or a tick, send the worker `Wake`.

`launch.blood` is a program of its own that `scripts/build-native.sh` links statically. It may use `core.Posix` and nothing that needs a shared library.

`native/stubs` holds one-line linker scripts that name the libraries' run-time files, so a build needs no `-dev` packages. A library linked through `INPUT(AS_NEEDED(-l:libX.so.N))` is only loaded by binaries that use it.
