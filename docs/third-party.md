# Third-party software

[Back to Quickjot](../README.md) · [Build instructions](development.md)

Quickjot uses the following projects. The links identify their upstream sources and terms. The exact downloadable inputs for the Windows package, including checksums, are in [windows/downloads.txt](../windows/downloads.txt).

## Desktop

| Component | Use | Upstream |
| --- | --- | --- |
| CPython 3.13.17 | Embedded Windows runtime | [Source](https://github.com/python/cpython/tree/v3.13.17) · [Python license](https://docs.python.org/3/license.html) |
| PyQt5 5.15.11 | Python bindings for the desktop UI | [Project and source distribution](https://pypi.org/project/PyQt5/5.15.11/) · [GPL v3](https://www.gnu.org/licenses/gpl-3.0.html) |
| Qt 5.15.2 | Windows GUI, SVG, JPEG, networking and platform plugins | [Qt source archive](https://download.qt.io/archive/qt/5.15/5.15.2/single/) · [LGPL v3](https://www.gnu.org/licenses/lgpl-3.0.html) |
| PyQt5-sip 12.20.2 | Python extension support | [Release and BSD-2-Clause license](https://pypi.org/project/PyQt5-sip/12.20.2/) |
| NSIS | Windows installer | [Project and license](https://nsis.sourceforge.io/License) |
| Pillow | Build-time icon conversion | [Project](https://python-pillow.org/) |

The Windows application folder includes the Python, Qt, PyQt and SIP license files, upstream archive URLs and Quickjot’s desktop source. The Windows runtimes include supporting libraries from the upstream distributions. Linux packages use the system’s Python, Qt, PyQt, PyGObject, libsecret, SQLite, Cairo, Pango and X11 libraries. The native Linux programs contain parts of the [Blood](https://github.com/anomalyco/blood) runtime and standard library, under the MIT license, with character tables under the [Unicode License](https://www.unicode.org/license.txt). The launcher also contains parts of the [GNU C Library](https://www.gnu.org/software/libc/) under the [LGPL 2.1](https://www.gnu.org/licenses/old-licenses/lgpl-2.1.html). To use it with another version of the library, [build it again](development.md#native-linux-client).

## Android

The installed app uses the Android platform APIs. [Gradle](https://github.com/gradle/gradle/tree/v8.11.1) and its wrapper use the [Apache License 2.0](https://www.apache.org/licenses/LICENSE-2.0). [Android Gradle Plugin](https://developer.android.com/build/releases/gradle-plugin), [JUnit 4](https://github.com/junit-team/junit4) and [Robolectric](https://github.com/robolectric/robolectric) are build and test dependencies.

## Service

Quickjot uses the [Notion public API](https://developers.notion.com/). It is an independent client. Notion, Android, Windows and Linux Mint are names of their respective products.
