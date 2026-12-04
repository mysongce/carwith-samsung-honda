# 三星本田投屏

简体中文 · [English](README.en.md)

Android 调试版，面向带百度 CarLife+ 的三星车联和本田 PXC / EasyConn 仪表。三星手机作为车联画面来源，经手机本地桥接后把视频送到本田仪表热点。App 可与原版 HondaDash 同时安装。

## 快速开始

1. 停车时打开仪表的投屏或导航互联页面。在 App 的「仪表」页点「连接仪表热点（仅本地）」，输入热点名和密码，按系统提示连接。首次连上后，热点配置保存在手机上。
2. 回首页点「启动投屏」。App 优先直接启动三星 CarLife+ 无线连接。如果打开的是三星车联设置页，手动选择「百度 CarLife+ → 无线连接」。
3. App 会自动连接已保存的仪表热点。热点连接失败时，累计最多尝试 3 次。仪表就绪且 App 收到有效车联画面后会自动投送。

希望从桌面打开 App 就启动投屏，可开启「设置 → 连接 → 打开 App 自动投屏」。此开关默认关闭。手机预览区保持固定高度，画面按原比例居中，可点「全屏操作」使用触控预览。仪表端触摸回传取决于车型是否上报触摸事件。

开启自动投屏后，从系统允许的锁屏快捷入口打开 App 也会尝试启动三星 CarLife+。锁屏时只显示启动提示，解锁后自动恢复手机预览。

## 停止投屏与断线重连

- **手动退出**：在首页或投屏通知中点「停止并退出」。
- **掉线自动退出**：成功投送过画面后，仪表 Wi‑Fi 掉线会启动 10 秒倒计时，并尝试重连已保存的热点。倒计时内连回会取消退出并尝试恢复投送，也可以在 App 弹窗或通知栏取消本次退出。首次连接失败和手动断开仪表不会触发倒计时。
- **先断开三星车联**：在「设置 → 连接 → 先断开三星车联」中开启系统通知访问。手动退出和倒计时退出都会优先触发三星车联通知中的原生「断开连接」。App 等待最多 2 秒，确认断开或超时后释放本地会话和仪表连接。系统通知访问是可选权限，App 只查找三星车联的投屏通知。
- **息屏或锁屏**：投屏会话和倒计时由前台服务维护，自动退出不需要解锁或点亮屏幕。Android 深度休眠可能延迟 Wi‑Fi 回调和倒计时。锁屏后断开仪表热点的完整流程尚待实车验证。

## 验证与排查

- 26 款 NS150GX Pro 已验证仪表出画。Galaxy S25+ 已验证一键启动、手机预览及手动退出时先断开三星车联。
- 仪表无画面时，可在「仪表」页用「动态测试图」确认仪表输出。测试完成后停止测试图。
- 在「设置 → 导出日志」获取诊断文本。手机预览正常时重点看仪表握手与视频发送情况。手机也无画面时重点看 CarLife+ 握手、编码确认与首个完整关键帧。

## 构建此版本

- JDK 21、Gradle Wrapper 8.14.3、Android SDK Platform 35 和 Build Tools 35.0.1。
- Windows 执行 `gradlew.bat :app:assembleDebug :app:testDebugUnitTest`。macOS / Linux 执行 `./gradlew :app:assembleDebug :app:testDebugUnitTest`。
- 调试 APK 位于 `app/build/outputs/apk/debug/app-debug.apk`，应用 ID 为 `com.hondadash.samsung`。

仪表端基于 [HondaDash v0.5.16](https://github.com/gcjer/HondaDash/releases/tag/v0.5.16)。三星 CarLife+ 车机端协议实现来自 [CarPToCarL-Samsung](https://github.com/HUSTer2013/CarPToCarL-Samsung)，其许可已随源码和 APK 一并保留。本项目采用 [AGPL-3.0](LICENSE)。第三方许可与来源见 [THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md) 和 [UPSTREAM.md](UPSTREAM.md)。
