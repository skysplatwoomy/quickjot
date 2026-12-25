<p align="center">
  <img src="assets/icon.svg" width="76" height="76" alt="">
</p>
<h1 align="center">Quickjot</h1>
<p align="center"><strong>Catch a thought. Get back to what you were doing.</strong><br>
One shortcut on your computer, a long press on your phone, one inbox in Notion.</p>
<p align="center">
  <a href="https://github.com/skysplatwoomy/quickjot/releases/latest"><strong>Download Quickjot</strong></a>
  &nbsp; · &nbsp; <a href="docs/setup.md#one-inbox-for-every-device">Connect Notion</a>
  &nbsp; · &nbsp; <a href="#on-a-galaxy-phone">Galaxy setup</a>
  &nbsp; · &nbsp; <a href="docs/development.md">Build &amp; test</a>
</p>

![Quickjot on Linux Mint, with a thought ready to save and an Inbox button below the editor](docs/images/desktop.png)

Press the shortcut, type a thought and hit **Enter**. Quickjot saves it on your device and returns you to the previous app. Notion gets the original capture time, even if you were offline for the whole journey home.

On desktop, copy a screenshot to the clipboard and press **Ctrl+V** in the editor. Check the preview, add an optional caption and press **Enter**. Pasting another image replaces the first. **Remove screenshot** keeps your text.

## Install

| Device | Download | Open Quickjot |
| --- | --- | --- |
| Linux Mint · XFCE or Cinnamon | [Mint installer](https://github.com/skysplatwoomy/quickjot/releases/download/v1.2.0/Quickjot-1.2.0-Linux-Mint.run) | <kbd>Super</kbd> + <kbd>Space</kbd> |
| Windows 10 or 11 · x64 | [Windows setup](https://github.com/skysplatwoomy/quickjot/releases/download/v1.2.0/Quickjot-1.2.0-Windows-x64.exe) | <kbd>Win</kbd> + <kbd>Space</kbd> |
| Android 8 or newer | [Signed APK](https://github.com/skysplatwoomy/quickjot/releases/download/v1.2.0/Quickjot-1.2.0-Android.apk) | Hold the side button or tap the app icon |

On **Mint**, run `sh Quickjot-1.2.0-Linux-Mint.run` from the download folder. On **Windows**, run the installer. Both install for your account and start quietly at sign-in. [Desktop setup and shortcut conflicts](docs/setup.md#desktop-shortcuts)

**Start offline if you like.** The sliders button shows pending ideas and lets you [connect your Notion inbox](docs/setup.md#one-inbox-for-every-device). Connect each device once. For upgrades, install over your existing copy to keep the queue and settings.

## Review ideas without leaving Quickjot

Click **Inbox** below the editor. It opens on **Open**, newest first, with completed ideas out of the way. Tick an idea to move it to **Done**. Untick it there to bring it back. You can even tick something before it finishes uploading.

![Quickjot showing unchecked ideas, the Open and Done views, search and a screenshot filter under an unfinished draft](docs/images/desktop-inbox.png)

Search the ideas already loaded, filter for screenshots or choose **Load more** to go further back. Open an idea to copy the full text, preview its screenshot or visit its page in Notion. Your draft stays in the editor.

> **Upgrading from 1.0?** Keep your existing inbox. Check that the **Done** property is a checkbox and enable **Update content** for the [Notion connection](docs/setup.md#2-give-quickjot-access) so ticks sync across devices.

## On a Galaxy phone

<p align="center">
  <img width="31%" src="docs/images/android.png" alt="Capture card above the phone keyboard with Inbox and Screenshot buttons">
  &nbsp;
  <img width="31%" src="docs/images/android-inbox.png" alt="Open ideas with checkboxes and the Done tab">
  &nbsp;
  <img width="31%" src="docs/images/android-preview.png" alt="A saved screenshot with its caption, capture time and Mark done action">
</p>

1. Open Quickjot, tap the sliders and choose **Choose digital assistant**. Under **Default digital assistant app**, select **Quickjot**.
2. In Samsung Settings, choose **Advanced features → Side button → Long press → Digital assistant**. Leave **Double press** on **Camera**.
3. Hold the side button while unlocked. Type and tap the return arrow to save text. To keep the screen you were looking at, tap **Screenshot** instead. A caption is optional.

On compatible Android versions, enable **Use screenshot** in assistant settings. When upgrading from the original assistant, select **None** once and reselect **Quickjot**. If you launch from the app icon, Android asks for one-time screen sharing. Only tapping **Screenshot** saves an image.

[Assistant access, protected screens and troubleshooting →](docs/setup.md#android)

## At the keyboard

| Action | Shortcut |
| --- | --- |
| Save and return to the previous window | <kbd>Enter</kbd> in the editor |
| Browse or close the inbox | <kbd>Ctrl</kbd> + <kbd>I</kbd> |
| Move from search into the list | <kbd>↓</kbd> |
| Tick or reopen the selected idea | <kbd>Space</kbd> in the list |
| Read the selected idea | <kbd>Enter</kbd> in the list |
| Go back one level, or discard a draft from the editor | <kbd>Esc</kbd> |
| Open the full database in Notion | <kbd>Ctrl</kbd> + <kbd>O</kbd> |
| See pending ideas or manage the connection | <kbd>Ctrl</kbd> + <kbd>,</kbd> |

## When the connection drops

Quickjot commits each capture to SQLite before closing the editor. If the write fails, the text stays on screen. Captures and checkbox changes survive restarts and retry in the background. An uncertain upload is checked by capture ID so a lost response is less likely to create a duplicate.

Each device talks directly to Notion. Pending work stays on that device until it syncs. The inbox loads synced ideas on demand, so your complete history requires a connection. [Storage, privacy and retries](docs/setup.md#where-ideas-live)

---

[Release notes](https://github.com/skysplatwoomy/quickjot/releases) · [Verify a download](docs/setup.md#verify-a-download) · [Build from source](docs/development.md) · [Third-party software](docs/third-party.md) · [MIT license](LICENSE)
