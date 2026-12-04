# Samsung HondaDash

[简体中文](README.md) · English

Samsung HondaDash is an Android app that relays Samsung CarLife+ video to compatible Honda PXC / EasyConn instrument clusters. The phone shows a touch-enabled preview with a full-screen mode. Projection has been tested on a 2026 NS150GX Pro.

## Quick start

1. While parked, open projection mode on the instrument cluster. Connect to its hotspot from the app's instrument screen. The app saves the hotspot settings on the phone after the first successful connection.
2. Start projection from the home screen. The app tries to start Samsung CarLink's wireless connection directly. If Samsung CarLink settings opens, select Baidu CarLife+ and wireless connection. The app sends the picture once the cluster and CarLife+ video are ready.
3. Enable automatic projection under Settings → Connection if you want projection to start when opening the app from the launcher. This option is off by default. The preview keeps a fixed height and fits the video at its original aspect ratio. Use full-screen mode for a larger touch interface.

With automatic projection enabled, opening the app from a system-supported lock-screen shortcut also attempts to start Samsung CarLife+. The app shows a status message while locked and restores the phone preview after unlocking.

## Reconnection and exit

- The app makes up to three attempts to connect to a saved instrument hotspot. After video has been sent to the cluster, losing its Wi-Fi starts a 10-second exit countdown. Reconnecting cancels the countdown and the app attempts to resume projection. You can also cancel the countdown from the app or its projection notification.
- To end a session manually, use **Stop and exit** on the home screen or in the projection notification.
- Optional notification access lets the app invoke Samsung CarLink's own disconnect action during manual and automatic exit. It waits up to two seconds before closing the local session. The app looks for the Samsung CarLink projection notification only.
- The foreground service handles automatic exit while the phone is locked. Android Doze can delay network callbacks and the countdown. Loss of instrument Wi-Fi while locked still needs an end-to-end test on the bike.

If the cluster shows no picture, try the animated test pattern on the instrument screen. You can export diagnostics from Settings.

## Build

Use JDK 21, Android SDK Platform 35 and Build Tools 35.0.1. The repository includes Gradle Wrapper 8.14.3.

Run `./gradlew :app:assembleDebug :app:testDebugUnitTest` on macOS or Linux, or use `gradlew.bat` on Windows. The debug APK is written to `app/build/outputs/apk/debug/app-debug.apk`.

## License and credits

Licensed under [AGPL-3.0](LICENSE). The instrument bridge builds on [HondaDash v0.5.16](https://github.com/gcjer/HondaDash/releases/tag/v0.5.16). Samsung CarLife+ support builds on [CarPToCarL-Samsung](https://github.com/HUSTer2013/CarPToCarL-Samsung). See [third-party notices](THIRD_PARTY_NOTICES.md) for the bundled licenses.
