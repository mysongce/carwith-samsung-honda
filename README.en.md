# Samsung HondaDash

[简体中文](README.md) · English

Samsung HondaDash is an Android app that relays Samsung CarLife+ video to compatible Honda PXC / EasyConn instrument clusters. The phone shows a touch-enabled preview with a full-screen mode. Projection has been tested on a 2026 NS150GX Pro.

1. While parked, open the projection mode on the instrument cluster. In the app's instrument screen, choose the appropriate Honda variant and connect to the cluster's local Wi-Fi hotspot. The app saves the hotspot settings on the phone and attempts to reconnect on launch.
2. Start projection from the home screen. In Samsung CarLink, choose Baidu CarLife+ and wireless connection. The app sends the picture once the cluster and CarLife+ video are ready.
3. If either connection fails, export the diagnostic log from Settings.

## Build

Use JDK 21, Android SDK Platform 35 and Build Tools 35.0.1. The repository includes Gradle Wrapper 8.14.3.

Run `./gradlew :app:assembleDebug :app:testDebugUnitTest` on macOS or Linux, or use `gradlew.bat` on Windows. The debug APK is written to `app/build/outputs/apk/debug/app-debug.apk`.

## License and credits

Licensed under [AGPL-3.0](LICENSE). The instrument bridge builds on [HondaDash v0.5.16](https://github.com/gcjer/HondaDash/releases/tag/v0.5.16). Samsung CarLife+ support builds on [CarPToCarL-Samsung](https://github.com/HUSTer2013/CarPToCarL-Samsung). See [third-party notices](THIRD_PARTY_NOTICES.md) for the bundled licenses.
