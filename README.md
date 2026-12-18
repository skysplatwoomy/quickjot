<p align="center">
  <img src="assets/icon.svg" width="76" height="76" alt="">
</p>
<h1 align="center">Quickjot</h1>
<p align="center"><strong>Catch a thought. Get back to what you were doing.</strong><br>
A keyboard shortcut on your computer, a long press on your phone, one inbox in Notion.</p>
<p align="center">
  <a href="https://github.com/skysplatwoomy/quickjot/releases/latest"><strong>Download Quickjot</strong></a>
  &nbsp; · &nbsp; <a href="docs/setup.md">Connect Notion</a>
  &nbsp; · &nbsp; <a href="#on-a-galaxy-phone">Galaxy setup</a>
  &nbsp; · &nbsp; <a href="docs/development.md">Build &amp; test</a>
</p>

![Quickjot on Linux Mint, with a thought ready to save and Open in Notion just below the editor](docs/images/desktop.png)

Press the shortcut and start typing. **Enter** saves the thought on your device and gives focus back to the previous window. Quickjot sends it to Notion in the background, with the time you captured it. When you have time to review your ideas, choose **Open in Notion**.

## Install

| Device | Download 1.0.0 | Open Quickjot |
| --- | --- | --- |
| Linux Mint · XFCE or Cinnamon | [Mint installer](https://github.com/skysplatwoomy/quickjot/releases/download/v1.0.0/Quickjot-1.0.0-Linux-Mint.run) | <kbd>Super</kbd> + <kbd>Space</kbd> |
| Windows 10 or 11 · x64 | [Windows setup](https://github.com/skysplatwoomy/quickjot/releases/download/v1.0.0/Quickjot-1.0.0-Windows-x64.exe) | <kbd>Win</kbd> + <kbd>Space</kbd> |
| Android 8 or newer | [Signed Android APK](https://github.com/skysplatwoomy/quickjot/releases/download/v1.0.0/Quickjot-1.0.0-Android.apk) | Hold the side button or tap the app icon |

On **Mint**, open a terminal in the download folder and run `sh Quickjot-1.0.0-Linux-Mint.run`. On **Windows**, run the installer. Both install for your account and start quietly at sign-in. The [setup guide](docs/setup.md#desktop-shortcuts) explains dependencies, shortcut conflicts and removal.

**You can capture your first idea offline.** Open the sliders button to see pending ideas and [connect your Notion inbox](docs/setup.md#one-inbox-for-every-device). Repeat the connection step on each device.

## On a Galaxy phone

<img align="right" src="docs/images/android.png" width="214" alt="Quickjot above the open Android keyboard after a long press of Power">

### Hold for an idea, double-press for the camera

1. Install the APK and open **Quickjot**.
2. Tap the sliders, then **Choose digital assistant**. Under **Default digital assistant app**, select **Quickjot**.
3. In Samsung Settings, go to **Advanced features → Side button → Long press → Digital assistant**.
4. Leave **Double press** set to **Camera**.

Hold the button while the phone is unlocked. The editor opens just above the keyboard. Type your thought and tap the return arrow or the keyboard’s Done key.

This changes which app handles Android’s assistant gesture. Quickjot ignores assistant context and requests no microphone, camera or accessibility access. You can keep your current assistant and launch Quickjot from its icon instead.

[Phone setup and troubleshooting →](docs/setup.md#android)

<br clear="right">

## At the keyboard

| Action | Shortcut |
| --- | --- |
| Save and return to the previous window | <kbd>Enter</kbd> |
| Dismiss and discard the draft | <kbd>Esc</kbd> |
| Open your inbox | <kbd>Ctrl</kbd> + <kbd>O</kbd> |
| See pending ideas or manage the connection | <kbd>Ctrl</kbd> + <kbd>,</kbd> |

Clicking outside the desktop popup hides it and keeps the draft in memory. Submit to make it durable. If the local save fails, the editor stays open with your text intact.

## What happens after Enter?

- **Saved locally.** SQLite commits the text, capture time and a unique ID before the editor closes. You can copy pending ideas from Settings.
- **Synced in the background.** A network outage or restart leaves the queue intact. After an uncertain reply, Quickjot looks for the ID in Notion before considering another upload. Identical thoughts you submit separately keep distinct IDs.
- **Ready to review.** Each idea gets a row in Notion. Sort by capture time and check **Done** to clear the inbox. A successful upload removes the local queue entry.

Each device talks directly to Notion. Credentials stay in the desktop keyring, Windows DPAPI or Android Keystore. Pending text lives in a local SQLite database. [Storage, privacy and retry behavior](docs/setup.md#where-ideas-live)

---

[Release notes](https://github.com/skysplatwoomy/quickjot/releases) · [Verify a download](docs/setup.md#verify-a-download) · [Build from source](docs/development.md) · [Third-party software](docs/third-party.md)
