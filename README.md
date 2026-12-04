<div align="center">

# 🎛️ MobiDeck

### Turn the phone in your pocket into a stream deck for your computer.

Media keys, app launchers, live stats, a trackpad, a touch strip, clipboard sharing and even a webcam.
All of it runs over your local network, with no cloud and no account.

[![Release](https://img.shields.io/github/v/release/a-najar/MobiDeck?include_prereleases&label=beta&color=1e88e5)](../../releases)
[![CI](https://img.shields.io/github/actions/workflow/status/a-najar/MobiDeck/mobideck-desktop.yml?branch=main&label=CI)](../../actions/workflows/mobideck-desktop.yml)
[![License: MIT](https://img.shields.io/badge/license-MIT-green.svg)](LICENSE)
![Kotlin](https://img.shields.io/badge/Kotlin-Multiplatform-7F52FF?logo=kotlin&logoColor=white)
![Compose](https://img.shields.io/badge/Compose-Multiplatform-4285F4?logo=jetpackcompose&logoColor=white)

![Android](https://img.shields.io/badge/Android-3DDC84?logo=android&logoColor=white)
![iOS](https://img.shields.io/badge/iOS-000000?logo=apple&logoColor=white)
![macOS](https://img.shields.io/badge/macOS-333333?logo=apple&logoColor=white)
![Windows](https://img.shields.io/badge/Windows-0078D6?logo=windows&logoColor=white)

<br/>

<img src="docs/images/phone-deck-android.png" width="240" alt="MobiDeck on Android: a deck of media, app and live keys"/>
&nbsp;&nbsp;
<img src="docs/images/phone-deck-ios.png" width="240" alt="MobiDeck on iPhone"/>
&nbsp;&nbsp;
<img src="docs/images/phone-trackpad.png" width="240" alt="The trackpad: move, tap, scroll and drag"/>

<sub>The same deck on Android and iPhone, and the built-in trackpad.</sub>

</div>

---

## ✨ Features

| | |
|---|---|
| 🎹 **Keys that do anything** | Media keys, volume, open an app or a website, keyboard shortcuts, typed text, snippets and multi-step macros. |
| 📈 **Live keys** | Keys show a clock, CPU usage or a mute state that updates in real time, and toggles light up when they're on. |
| 🎚️ **Touch strip** | A row of keys plus a slider for volume or brightness, like a laptop touch bar. |
| 🖱️ **Trackpad and keyboard** | Move, tap, two-finger scroll, right-click and drag, and type straight into the computer. |
| 🎯 **Follow the front app** | Your deck switches pages to match the app you're using. |
| 📋 **Clipboard and files** | Paste recent copies from your phone, and send clipboards and files between two computers. |
| 📷 **Phone as a webcam** | Stream your phone camera to the Mac, for OBS, Zoom or Meet. |
| 🗂️ **Pages, folders and decks** | Several decks, each with pages and folders, edited with drag and drop on the desktop. |
| 🔒 **Private by design** | Pairing with a one-time code or QR. Everything stays on your local network; nothing goes to a server. |

## 🖥️ The desktop companion

The desktop app runs on your Mac or Windows PC. It pairs phones, edits decks and runs the actions.

<p align="center">
  <img src="docs/images/desktop-pair.png" width="49%" alt="Pair a phone with a one-time code or QR"/>
  <img src="docs/images/desktop-editor.png" width="49%" alt="Deck editor with the action picker"/>
</p>
<p align="center">
  <img src="docs/images/desktop-webcam.png" width="60%" alt="Webcam: your phone as the Mac's camera"/>
</p>

## 💡 Use cases

<table>
<tr>
<td width="50%" valign="top">

### 🎥 Streamers and creators
Start or stop a recording, switch scenes and mute the mic with one tap (using your streaming app's hotkeys) from a phone next to your keyboard. You can also use the phone as a second camera in OBS.

</td>
<td width="50%" valign="top">

### 💻 Developers
One-tap keys for build, run and test, snippets for common commands, "duplicate line" and other IDE shortcuts. The deck follows your IDE so the right keys show up.

</td>
</tr>
<tr>
<td valign="top">

### 🎧 Music and media
Play/pause, skip and volume on a slider, from the couch or across the room. Live keys show what's muted.

</td>
<td valign="top">

### 🧑‍💼 Meetings and remote work
Mute, camera and share-screen keys, a meeting-link snippet, and your phone as a better webcam than the laptop's.

</td>
</tr>
<tr>
<td valign="top">

### 🛋️ Presentations and couch control
Use the trackpad and keyboard to control a computer hooked up to a TV or projector, without a mouse.

</td>
<td valign="top">

### 🔁 Two computers, one phone
Pair a work and a home computer, and move a clipboard or a file from one to the other through your phone.

</td>
</tr>
</table>

## 🚀 Get started

1. **Download** the latest beta from [Releases](../../releases):

   | Platform | File |
   |---|---|
   | macOS (Apple Silicon) | `MobiDeck-Beta-x.y.z-arm64.dmg` |
   | Windows 10/11 | `MobiDeck-Beta-x.y.z-x64.msi` |
   | Android | `MobiDeck-Android-x.y.z-beta.apk` |
   | iPhone | coming soon on TestFlight |

2. **Start MobiDeck Beta** on your computer.
3. **Pair**: scan the QR code with your phone, or pick the computer in the app and type the 6-digit code.

> [!NOTE]
> Beta builds aren't code-signed yet. On macOS, right-click the app and choose **Open** the first time. On Windows, choose **More info → Run anyway**.

## 🧩 How it works

```mermaid
flowchart LR
    subgraph Phone["📱 Phone (Android / iOS)"]
        UI["Compose Multiplatform UI"]
    end
    subgraph Computer["🖥️ Computer (macOS / Windows)"]
        Server["Desktop server<br/>(Ktor WebSockets)"]
        App["Compose Desktop app"]
        OS["OS actions<br/>keys · media · apps · input"]
    end
    UI <-- "WebSocket protocol v1<br/>local network, paired token" --> Server
    App --- Server
    Server --> OS
    UI -. "mDNS discovery" .-> Server
```

- One Kotlin codebase: phone screens, state and protocol are shared across Android, iOS and the desktop.
- **Protocol:** a versioned JSON-over-WebSocket protocol with golden fixtures that every implementation tests against ([`protocol/`](protocol)).
- **Design:** a custom, Material-free "Deck" design system with a handheld-console look ([`shared/designsystem`](shared/designsystem)).

### Repository layout

| Path | What |
|---|---|
| `shared/protocol` | Protocol models and codec (KMP) |
| `shared/core` | Phone logic: connection, discovery, pairing, storage |
| `shared/designsystem` | The Deck design system |
| `shared/app` | Phone screens and view models |
| `androidApp/`, `iosApp/` | Thin platform shells |
| `desktop/server` | Desktop server: sessions, actions, OS integration |
| `desktopApp/` | Compose Desktop app |
| `mac-camera/` | macOS Camera Extension (webcam) |
| `desktop-companion/` | The original Electron companion (being retired) |

## 🛠️ Build from source

You need JDK 17+ and the Android SDK. The iOS app also needs Xcode.

```sh
./gradlew :androidApp:assembleDebug              # Android APK
./gradlew :desktopApp:run                        # desktop companion
./gradlew :desktop:server:test :desktopApp:test  # desktop tests
./gradlew :shared:core:allTests                  # shared tests (all targets)
```

Releases are built by GitHub Actions: pushing a `mobideck-beta-X.Y.Z` tag publishes the DMG, MSI and APK. See [docs/release-plan.md](docs/release-plan.md) and [docs/android-signing.md](docs/android-signing.md).

## 🗺️ Roadmap

- [x] Android and iOS app on Compose Multiplatform
- [x] Desktop companion rewritten in Kotlin and Compose Desktop (macOS and Windows)
- [x] Automated beta releases (DMG, MSI and APK)
- [ ] Signed and notarized macOS builds, signed Windows installer
- [ ] iPhone beta on TestFlight
- [ ] Retire the Electron companion

Progress is tracked on the [MobiDeck Roadmap](https://github.com/users/a-najar/projects/2) project board.

## 🤝 Contributing

Issues and pull requests are welcome. Branch from `develop` and open your PR against `develop`; `main` holds released code. Read [docs/kmp-architecture.md](docs/kmp-architecture.md) first. CI runs the tests on macOS and Windows for every pull request.

## 📄 License

[MIT](LICENSE)
