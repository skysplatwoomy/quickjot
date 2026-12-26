# native/ui

The windows of the Linux client. `desktop/quickjot/ui.py` is the reference for how they look and behave, and still draws them on Windows and wherever the native client hands over.

- `run` is the event loop: one `poll` over X, the socket, the worker, the two buses for accessibility and `timers`. Hidden and idle, nothing wakes it.
- `popup` and `settings` are the windows. Each is a `form` (text boxes and buttons over one `window.Pane`) plus what is its own. `inbox` is the lower half of the popup and `reader` the text of an open idea.
- `window` holds the desktop (monitors, scale, compositor) and `Pane`. A `Pane` keeps its picture in a pixmap that is also the window's background, so the window appears complete. Call `touch` for what changed; `App.paint` draws it before the loop sleeps.
- `edit` is a line of text with a selection and undo, without X. `field` draws it, cut into chunks so that long texts stay fast. Its tests play random keys on it and on a real `QLineEdit`.
- `cache` keeps the first page of each inbox view in memory. `core.merge` puts pending ideas and ticks over it.
- `ime` is the input method, `clipboard` the selections, `image` pictures (GdkPixbuf), `pointer` fine scrolling (XInput 2). The last two load their libraries on demand.

Sizes are whole design pixels. `Pane.scale` turns them into device pixels, by the rule Qt uses.

A save is committed before the popup hides. Do not reorder `Popup.submit`.
