# 三星本田投屏

简体中文 · [English](README.en.md)

Android 调试版，面向带百度 CarLife+ 的三星车联和本田 PXC / EasyConn 仪表。三星手机作为车联画面来源，经手机本地桥接后把视频送到本田仪表热点。App 可与原版 HondaDash 同时安装。

## NS150GX Pro 联调

1. 停车时打开仪表的投屏或导航互联页面。在 App 的「仪表」页选择「新大洲本田」，通过「连接仪表热点（仅本地）」输入热点名称和密码，按系统提示连接。App 会在本机保存热点配置并在下次启动时尝试重连。
2. 可以先用「动态测试图」确认仪表能持续出画，再停止测试图。
3. 回首页点「启动投屏」。App 会尝试打开三星车联设置，若系统没有开放入口则手动打开。选择「百度 CarLife+」→「无线连接」，等待本机预览。仪表可用且收到有效车联画面后，App 会自动投送。
4. 若失败，从「设置」→「导出日志」获取文本。手机预览有画面时，重点看仪表握手和视频发送日志。手机也无画面时，重点看 CarLife+ 握手、视频编码确认和首个完整关键帧。

首版支持三星输入、手机预览、本田仪表输出和 PCM 音频回放。仪表触摸回传取决于车型是否上报事件。三星连接断开后可在首页重新启动。26 款 NS150GX Pro 已实测可以投屏。

## 构建此版本

- JDK 21、Gradle Wrapper 8.14.3、Android SDK Platform 35 和 Build Tools 35.0.1。
- Windows 执行 `gradlew.bat :app:assembleDebug :app:testDebugUnitTest`。macOS / Linux 执行 `./gradlew :app:assembleDebug :app:testDebugUnitTest`。
- 调试 APK 位于 `app/build/outputs/apk/debug/app-debug.apk`，应用 ID 为 `com.hondadash.samsung`。

仪表端基于 [HondaDash v0.5.16](https://github.com/gcjer/HondaDash/releases/tag/v0.5.16)。三星 CarLife+ 车机端协议实现来自 [CarPToCarL-Samsung](https://github.com/HUSTer2013/CarPToCarL-Samsung)，其许可已随源码和 APK 一并保留。本项目采用 [AGPL-3.0](LICENSE)。第三方许可与来源见 [THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md) 和 [UPSTREAM.md](UPSTREAM.md)。
