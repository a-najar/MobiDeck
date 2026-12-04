# MobiDeck

Turn your phone into a stream-deck style controller for your computer.

- **Phone app:** Kotlin Multiplatform + Compose Multiplatform, for Android and iOS (`shared/`, `androidApp/`, `iosApp/`).
- **Desktop companion:** Kotlin + Compose Desktop, for macOS and Windows (`desktop/server`, `desktopApp/`). It replaces the Electron companion in `desktop-companion/`, which keeps shipping until the switch-over.
- **Protocol:** the WebSocket protocol between them, with golden fixtures shared by every implementation (`protocol/`).

## Download

Install builds from [Releases](../../releases): the DMG for Mac (Apple Silicon), the MSI for Windows, and the APK for Android.

## Build

The build needs JDK 17+ and the Android SDK; the iOS app also needs Xcode.

```sh
./gradlew :androidApp:assembleDebug           # Android
./gradlew :desktopApp:run                     # desktop companion
./gradlew :desktop:server:test :desktopApp:test
```

## Docs

- [Architecture](docs/kmp-architecture.md)
- [Desktop rewrite plan](docs/desktop-compose-plan.md)
- [CI](docs/ci.md)
- [Release plan](docs/release-plan.md)
- [Android signing](docs/android-signing.md)
- [Final test plan](docs/final-test-plan.md)

## Branches

- `main`: released code. Release tags `mobideck-beta-*` publish to GitHub Releases.
- `develop`: integration. Open pull requests against `develop`.
