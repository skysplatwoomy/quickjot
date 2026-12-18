# Set up Quickjot

[Download the latest release](https://github.com/skysplatwoomy/quickjot/releases/latest) · [Back to the overview](../README.md)

Start with one short thought. Open Quickjot, type it, and press **Enter**. Open the sliders button to see it under **On this device**. It will wait there until you connect Notion.

## One inbox for every device

### 1. Prepare the database

If you already have **Quickjot — Idea inbox**, skip to the connection step. Otherwise, make a full-page Notion database with these exact property names. Rename the default title column to **Idea**.

| Property | Notion type | Purpose |
| --- | --- | --- |
| Idea | Title | The text you submit |
| Captured | Date | The original date and time, shown to the minute |
| Captured UTC | Text | The same instant in UTC with millisecond precision |
| Capture ID | Text | An identifier for finding a previous upload during retries |
| Done | Checkbox | Optional. Check it when you finish reviewing an idea |

Make two table views. In **Inbox**, filter for Done unchecked. In **Done**, filter for Done checked. Sort by Captured descending, then Captured UTC descending. Hide **Capture ID** and **Captured UTC** in both views and turn on text wrapping. Keep the underlying properties and their names intact.

### 2. Give Quickjot access

1. Open the [Notion developer portal](https://app.notion.com/developers/connections) and create an **internal connection** in the workspace that holds the database.
2. Enable **Read content** and **Insert content**. Quickjot uses read access to find the inbox and check uncertain uploads. It never needs to edit or delete your ideas.
3. Give the connection access to just the inbox in the portal’s **Content access** tab, or open the database and use **••• → Connections → Add connections**. Creating a token alone does not grant access.
4. Copy the internal connection token. Treat it like a password. Keep it out of chat, screenshots, scripts and issue reports.

See [Notion’s authorization guide](https://developers.notion.com/guides/authorization/overview) for workspace permissions.

### 3. Connect a device

Open Quickjot and choose the sliders button. Paste the token and select **Connect**. Quickjot looks for a single matching data source. If you have multiple matching inboxes or have just shared one, paste the database link into the optional field. Use a database containing a single matching data source.

Repeat on your other devices with the same inbox. No PC has to stay on for a phone to sync. Once connected, Quickjot sends any ideas already queued on that device.

If you see a permission error, check the workspace, connection capabilities and database access. Open Settings and choose **Retry now** after fixing access. For a revoked token, choose **Disconnect**, then connect again. To avoid sending pending thoughts to a different destination, finish syncing the original queue before switching inboxes.

## Desktop shortcuts

### Linux Mint

The installer targets Mint XFCE and Cinnamon on X11. Run it as your normal user, from the folder containing the download.

```sh
sh Quickjot-1.0.0-Linux-Mint.run
```

It uses Mint’s Python 3, PyQt5, SVG support and Secret Service. If the installer reports a missing dependency, install the packages through Software Manager or run this command, then run the installer again.

```sh
pkexec apt-get install python3-pyqt5 libqt5svg5 python3-gi gir1.2-secret-1
```

The installer adds **Quickjot** to the applications menu and launches a small resident process at login. Run the installer from each desktop session you use to register its shortcut. Existing bindings take priority. If Super+Space is occupied, Quickjot tries Ctrl+Alt+Space. If both are occupied, bind a shortcut to the absolute path of `~/.local/bin/quickjot` in your desktop’s keyboard settings.

XFCE’s stock Super key can open Whisker Menu on key-down. When that exact binding is present and Quickjot uses Super+Space, the installer changes it to a small helper that opens Whisker on a solo Super release. It checks held keys only while Super is down. It stores no keystrokes. Uninstall restores the original binding only if it is still managed by Quickjot.

If Super+Space changes input method instead, inspect your keyboard or input method shortcuts. Quickjot leaves those settings alone. The menu launcher always works independently of the hotkey.

```sh
~/.local/bin/quickjot --settings
~/.local/bin/quickjot --status
~/.local/bin/quickjot --quit
```

To update, run the new installer. To remove Quickjot, first **Disconnect** in Settings if you also want to remove the saved token. Run the following command for a standard Mint installation.

```sh
/usr/bin/python3 ~/.local/share/quickjot/app/uninstall.py
```

### Windows

Run the x64 installer as your normal user. It includes Python and Qt. The Windows executable is unsigned, so Windows may show an unknown-publisher warning. [Check its SHA-256](#verify-a-download) before running it.

Windows [reserves shortcuts involving the Windows key](https://learn.microsoft.com/en-us/windows/win32/api/winuser/nf-winuser-registerhotkey). Quickjot asks Windows for Win+Space first. If registration fails, a local keyboard hook handles just that chord, which can take over language switching while Quickjot is running. It passes other keys through and records no keystrokes. If the hook cannot be installed, Quickjot tries Ctrl+Alt+Space. Check the shortcut in Settings, or open **Quickjot** from Start. Quit Quickjot to release its shortcut.

To update, rerun Setup. To remove it, optionally disconnect first and use **Settings → Apps → Installed apps → Quickjot → Uninstall**.

## Android

Install the signed APK from the release on Android 8 or newer. If Android requests permission for the app opening the APK, you can turn that permission off again after installation. Keep the same signing key for updates. Installing a newer release over the existing app preserves its queue.

These steps apply to Galaxy models with the digital assistant option.

1. Launch Quickjot and open the sliders. Tap **Choose digital assistant**, then **Default digital assistant app** and **Quickjot**. You can also use **Settings → Apps → Choose default apps → Digital assistant app**.
2. In **Settings → Advanced features → Side button → Long press**, choose **Digital assistant**. If a gear appears, check that Quickjot is selected. Keep **Double press → Camera**.
3. Hold the side button while unlocked. Tap the green arrow or the keyboard’s Done key to save. Tap outside the card to cancel an unsubmitted thought.

You may see a system warning about what assistants can access. Quickjot discards incoming assistant extras and never sends screen context to Notion. The assignment is a system preference. It changes the default assistant and can affect other assistant gestures. Quickjot never takes over the physical button itself. Restoring your previous assistant or the power menu is done in the same settings. On firmware without this choice, use the Quickjot app icon or a launcher gesture that opens the app. [Samsung’s side button guide](https://www.samsung.com/us/support/answer/ANS10010644/) shows where to find the controls.

Android chooses when to run background jobs. Power saving, deep sleep or a manual force-stop can delay delivery. Reopen Quickjot to resume work after a force-stop. Keep the app installed until the pending list is empty. Uninstalling or clearing app data on Android removes unsynced ideas.

## Where ideas live

| Device | Pending text | Notion token |
| --- | --- | --- |
| Linux | `$XDG_DATA_HOME/quickjot/outbox.sqlite3` or `~/.local/share/quickjot/outbox.sqlite3` | Secret Service login keyring |
| Windows | `%LOCALAPPDATA%\Quickjot\Data\outbox.sqlite3` | User-bound DPAPI-encrypted file alongside the queue |
| Android | App-private `databases/quickjot.db` | AES-GCM ciphertext with a key in Android Keystore |

The queue is a regular SQLite database. Use device encryption if you need protection at rest. Android backups are disabled. Desktop uninstallers preserve the local queue and any credentials you have not disconnected. Disconnecting stops new sync attempts and preserves the pending text. It cannot recall an upload already sent.

Each submission has its own random UUID. Before a create request, Quickjot records the attempt on disk. A retry queries **Capture ID** first. If the lookup fails, the idea stays queued. After an unclear response, two separate negative lookups are required before sending again. If Notion explicitly reports a committed write, Quickjot keeps checking for that row without posting it again. This reduces duplicate risk without promising exactly-once delivery across a network failure. Don’t change or remove Capture IDs during reconciliation.

Only pending ideas are stored in the local queue. **Open in Notion** takes you to the full list. If a local save fails, copy the text somewhere safe before closing the editor, free some space and try again. Each submission can contain up to 20,000 characters.

## Verify a download

Download **SHA256SUMS** from the same [release](https://github.com/skysplatwoomy/quickjot/releases/latest) as your installer. Compare its entry with the output of the appropriate command below.

```sh
sha256sum Quickjot-1.0.0-Linux-Mint.run
```

```powershell
Get-FileHash .\Quickjot-1.0.0-Windows-x64.exe -Algorithm SHA256
```

For Android, use `apksigner verify --print-certs Quickjot-1.0.0-Android.apk`. The Quickjot release signing certificate has this SHA-256 fingerprint.

```text
a7d83b3b7657eded15455d0c756a0ecb057ca3e0ecccafeb369018c40a9dfd03
```
