# Build and test

[Quickjot overview](../README.md) · [Setup](setup.md) · [Third-party software](third-party.md)

Quickjot has two clients and no server of its own. Both write to a device-local SQLite queue and use the [Notion API](https://developers.notion.com/reference/post-page) directly. A working connection is optional for development. Unit tests use fake credentials, temporary databases and simulated Notion responses.

## Project map

| Path | Contents |
| --- | --- |
| [desktop/quickjot](../desktop/quickjot) | Shared Python and Qt UI, single-instance IPC, SQLite queue, Notion client, credential storage and worker |
| [native](../native) | Linux client in [Blood](https://github.com/anomalyco/blood): launcher, [windows](../native/ui/README.md), queue access and the [interface between them](../native/core/README.md) |
| [linux](../linux) | Mint installer, Python launcher, desktop shortcuts and XFCE menu handling |
| [windows](../windows) | Locked downloads, runtime assembly and per-user NSIS installer |
| [android/app](../android/app) | Native Java UI, assistant service, single-frame capture, SQLite queue, Keystore and JobScheduler |
| [tests](../tests) | Desktop UI, queue and HTTP integration tests |
| [scripts](../scripts) | Linux packaging, Android signing and release checksums |

### Capture and delivery

Enter commits the trimmed text, UUID and time with UTC offset before dismissing. Android uses a single executor for immediate work and persisted jobs. The desktop worker runs independently of the UI event loop. Both process the oldest pending entry first. No network request runs inside a local save transaction.

The first delivery records its attempt before sending a create request. Following a lost reply, the worker queries the configured data source by **Capture ID**. A matching row completes delivery. An error or malformed lookup leaves the entry pending. Two spaced, empty reads allow another create unless Notion explicitly reported that the write committed. Delays use exponential backoff with jitter, capped at five minutes, with a separate persisted server retry deadline. Invalid credentials pause delivery until the user intervenes.

The clients store **Captured** as a Notion date and **Captured UTC** as an ISO 8601 text value with three fractional digits. The second value preserves ordering when Notion rounds the date to the minute. Both come from the original device clock.

### Inbox and screenshots

The desktop and Android clients [query the data source](https://developers.notion.com/reference/query-a-data-source) only when the inbox is opened or refreshed. The native Linux client and Android keep the last first page of each view in memory and show it while the request runs. It is never written to disk, and is dropped on disconnect or when the inbox changes. All clients request 30 pages at a time, filter by **Done** on the server and merge in local changes by capture ID. Search and the screenshot filter apply to the loaded set. The screenshot marker is the 📸 page icon. Previews fetch the image block on demand and download its temporary URL without the connection token.

A checkbox edit upserts an absolute boolean and a fresh revision in the SQLite `checks` table. When an offline capture is delivered, its page ID is recorded in the same transaction that removes the capture. A [page update](https://developers.notion.com/reference/patch-page) writes only **Done**. Revision checks prevent a slow response from clearing a newer local edit. A denied update can wait for permission without blocking new captures.

Android uses the assistant’s still image or a single-use MediaProjection. The icon opens `CaptureActivity`, and the side button uses the same `Editor` in a window of the voice session. The still is compressed in memory while the editor is open and stored only when **Screenshot** is tapped. The JPEG and its original time are committed together. The [Notion file upload](https://developers.notion.com/guides/data-apis/uploading-small-files) identifier is persisted before sending bytes, so retries can inspect its status before resending. Page creation attaches the uploaded file as an image block. A lost page response follows the same capture-ID lookup as a text idea.

That window is built when Android starts the assistant service and stays attached, because creating one takes most of the time between a press and the editor. Between presses it is fully transparent and accepts no touch or focus. From Android 14 the service hears of a press before Android takes the still, so it wakes the window early but leaves it empty: anything drawn before `onShow` could end up in the picture. The keyboard is asked to appear without its slide.

## Desktop

Use Python 3.10 or newer with PyQt5, the Qt SVG plugin and Python GObject bindings for Secret Service. See [Mint packages](setup.md#linux-mint). Run the following commands from the root of a checkout.

```sh
PYTHONPATH=desktop /usr/bin/python3 -m unittest discover -s tests -v
PYTHONPATH=desktop /usr/bin/python3 -m quickjot
```

The second command starts Quickjot **using the current account’s normal queue and settings**. It activates the existing instance if one is running. Use a separate desktop account or a disposable session to test installation and global shortcuts. The test suite uses Qt’s offscreen backend and does not require a logged-in desktop.

On Mint, install from the checkout or make a self-contained installer payload. The payload needs the [toolchain for the native client](#native-linux-client). A checkout without `native/build` installs the Python client alone.

```sh
/usr/bin/python3 linux/install.py
./scripts/build-linux.sh
```

The resulting `.run` verifies the compressed payload before extraction. It uses Mint’s runtime packages. The installer accepts `--no-start` for packaging tests and `--uninstall` for removal.

### Native Linux client

On Linux the window, the shortcut and the queue belong to two programs written in Blood. `quickjot-launch` is a small static binary that passes the command to the running client over `$XDG_RUNTIME_DIR/quickjot.sock` and exits. Without an answer it starts `quickjot-resident`, which draws with Xlib, Cairo and Pango and writes the same SQLite queue as the Python client.

Only Python talks to Notion and the keyring. After its first paint the resident starts [worker.py](../desktop/quickjot/worker.py), which runs the shared sync code and exchanges length-prefixed frames with it over a socket. The token travels over that socket alone. The worker exits when the resident does, and the resident restarts it with a growing delay if it dies. Because the resident keeps the database open, the worker truncates the write-ahead log after each step so that delivered text does not stay on disk.

The Python client remains installed. The installer links it instead when `quickjot-resident --check` fails, because of the processor, a missing library or no X11 display. The native client also hands over to it at run time without an X11 display, or when a screen reader is in use, since the native window has no accessibility tree. As it starts it asks the accessibility launcher on the session bus. The desktop’s screen reader switch settles it. The general accessibility switch does not, because Orca leaves it on and some desktops set it for good, so the client then asks the registry on the accessibility bus whether any program is listening. If a screen reader is turned on later, it hands over once no window is open and no draft is left. Both use the same socket and lock, so there is never more than one resident.

Building needs Blood 0.0.19, Clang 16 or newer (set `BLOOD_CC` if it is not `clang`), binutils and `libc6-dev`. Development packages for SQLite, Cairo, Pango and X11 are not needed: [native/stubs](../native/stubs) names their run-time libraries. The build targets any x86-64 processor.

```sh
./scripts/build-native.sh
(cd native && blood test && blood check)
```

The tests compare the native code with the Python modules, so they need the desktop dependencies above.

### Windows x64 installer

Build on Linux with the desktop dependencies, Pillow, NSIS and the Debian common license files. The builder downloads the embedded CPython runtime and Windows wheels listed in [downloads.txt](../windows/downloads.txt). Every archive is checked against its pinned SHA-256, including cached downloads under `.work/windows`.

```sh
/usr/bin/python3 windows/build.py
```

The installer bundles the required Qt modules, platform, JPEG and SVG plugins, and the Python source. It registers Start and Startup shortcuts for the current user. Before distributing an update, install over an existing copy with a pending idea and confirm that both the idea and login shortcut survive. Windows builds have no Authenticode signature.

## Android

Use JDK 17, Android SDK platform 35 and Build Tools 35.0.0. Set `JAVA_HOME` and `ANDROID_HOME`. The checked-in wrapper uses Gradle 8.11.1 with a pinned distribution digest.

```sh
cd android
./gradlew :app:testDebugUnitTest :app:lintDebug :app:assembleDebug
```

Debug builds use the application ID `dev.quickjot.debug`. They have their own queue and settings. If both variants are installed, Android’s assistant picker can show two entries. Use the release variant when checking upgrades.

For a signed APK, return to the repository root and run the release script. It runs the tests and lint, builds, aligns and signs the APK, then checks the signature, package name and version.

```sh
./scripts/build-android.sh
```

The signing directory defaults to `$XDG_DATA_HOME/quickjot-android/signing` or `~/.local/share/quickjot-android/signing`. Override it with `QUICKJOT_SIGNING_DIR`. It must contain a PKCS#12 file named `quickjot.p12` with alias `quickjot` and a private `password` file. The script reads the password through the signing tool’s file option. Keep both files outside the checkout with access limited to the owner. Back them up privately. Updates need the original signing key.

For an independent fork, create a separate signing identity in a new, empty directory. Use this only for a new signing lineage.

```sh
umask 077
export QUICKJOT_SIGNING_DIR="$HOME/.local/share/quickjot-fork/signing"
mkdir -p "$(dirname "$QUICKJOT_SIGNING_DIR")"
mkdir "$QUICKJOT_SIGNING_DIR" && (
  set -e
  cd "$QUICKJOT_SIGNING_DIR"
  openssl rand -hex 32 > password
  keytool -genkeypair -alias quickjot -keystore quickjot.p12 -storetype PKCS12 \
    -storepass:file password -keyalg RSA -keysize 4096 -validity 10000 -dname 'CN=Quickjot'
)
```

## Release checks

1. Update [VERSION](../VERSION), the Android version name and increasing version code in [app/build.gradle](../android/app/build.gradle), release notes and versioned download links.
2. Run the desktop tests and all three package builds. Execute `./scripts/checksums.sh` to write and verify `dist/SHA256SUMS`.
3. On each platform, capture with the network disabled, quit or reboot, and verify the pending text. Reconnect and confirm exactly one row per submitted idea, including two identical ideas submitted separately. Compare the exact timestamp and verify the queue empties.
4. Exercise **Inbox** with a draft, a long unbroken idea, multiple result pages and a screenshot. Confirm the default view is **Open**, tick an idea while offline, restart and reopen it from **Done**. Test a lost update response, denied update permission and **Retry now**.
5. Check keyboard focus, Escape, continuing a draft, **Open in Notion**, Settings and a failed local save. Cover both XFCE and Cinnamon, with the general accessibility switch (`toolkit-accessibility`) on and off, start and stop Orca, Windows shortcut conflicts and the Android default-assistant picker. Over the assistant’s editor, pull down the notification shade, press the side button again, and leave with Home and return to the draft. Restart the phone and press the button after unlocking. With the editor closed, check that the app behind still takes touches and typing, and that saved screenshots never show Quickjot. Capture a screenshot offline. Simulate lost file and page replies, then confirm the server has one file and one page with the original time and caption.
6. Upload only the three versioned installers and checksum file to a draft for the tagged commit. Download all four assets into a clean directory and run `sha256sum -c SHA256SUMS`. Check the links and visibility before publishing.

For 1.1.1, UI checks used isolated XFCE and Cinnamon sessions, Wine and an Android 15 emulator. The Windows runtime also ran the desktop synchronization tests. A separate Android test build used a local Notion-compatible endpoint to exercise offline screenshots, reconnection, lost HTTP responses and denied checkbox updates. The production APK permits only encrypted network traffic. Native Windows behavior and the Galaxy hardware button still need device verification.
