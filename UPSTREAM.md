# 上游来源与改动说明

三星本田投屏基于 [HondaDash v0.5.16](https://github.com/gcjer/HondaDash/releases/tag/v0.5.16)，加入了三星 CarLife+ 输入、手机触控预览和仪表热点重连。CarLife+ 输入的来源与许可见 [第三方声明](THIRD_PARTY_NOTICES.md)。

下文记录 HondaDash 上游的历史。

## HondaDash 来源

| 项 | 值 |
|---|---|
| 上游仓库 | https://github.com/xmz28/CarWithin |
| 上游路径 | `android/`（Android 版单独发布，tag `android-v1.0.0`） |
| 取码基线 | `bb3d1e9f1e3c3c05c1404df370ffb78dd658346e`（2026-12-01） |
| 上游版本 | 1.0.0（versionCode 2） |
| 许可 | AGPL-3.0 |

本仓库把上游的 `android/` 子目录**提到仓库根目录**，历史重新开始，方便直接用 Android Studio 打开、
用 GitHub Actions 打包。上游提交历史不再包含在本仓库中；需要对照时：

```bash
git remote add upstream https://github.com/xmz28/CarWithin.git
git fetch upstream
git diff --stat bb3d1e9:android app     # 对比基线
```

## HondaDash 早期相对基线的改动

只做品牌化与工程化，**协议实现零改动**（`vendor/carlife/`、`Kcp.java`、`*Protocol.java`、
`P2pController.java`、`MirrorSession.java` 的逻辑未动）。

1. 包名 `com.example.carwithin` → `com.hondadash.app`；`applicationId` 同理。
2. 应用名、桌面图标、主题色（本田红）、关于页文案；新增 `Brand.kt` 集中品牌常量。
3. 移除上游「关注作者 / 请我喝杯咖啡」入口。
4. 自更新渠道改为本仓库（`Brand.GITHUB_SLUG`），并默认关闭自动检查。
5. 增加自用签名（`keystore/` + `keystore.properties`）、`tools/` 打包辅助脚本、
   `.github/workflows/android.yml`（构建 + 打 tag 自动发布 APK 与 `update.json`）。
6. 文档重写（README / BRANDING / HONDA-ADAPTATION），保留上游第三方声明。

## 0.2.0 起：本田通道移植

按 iOS 端 [CarWithin-wuyang](https://github.com/gcjer/CarWithin-wuyang) 的 `App/PxcConnection.swift`
（官方 App 实车抓包）实现五羊本田 / 新大洲本田的 PXC 投屏，见 `PxcConnection` / `HondaMedia` /
`PxcProtocol` / `WifiRoute` / `MirrorSession`。

## 0.3.0 起：只保留本田

为了让代码和产品边界一致，删除了本分支用不到的全部上游实现：

| 已删除 | 原用途 |
|---|---|
| `P2pController` / `Target` / `DeviceCatalog` | Wi-Fi Direct 扫描、设备身份核对、型号名正则 |
| `Kcp` | 九号 7 寸的可靠 UDP 层 |
| `NinebotProtocol` / `NinebotJpegProtocol` | 九号私有 RTP / JPEG-RTP 线格式 |
| `TailingConnection` / `TailingProtocol` | 台铃 / 极核 PXC 分支（本田分支改名为 `PxcConnection` / `PxcProtocol`） |
| `StreamProfile` 的多传输枚举、`Kcp`/JPEG 相关测试 | 多仪表预设 |

保留：`CarLifeLink`（本机 CarLife 的 HU 协议栈）、`H264Decoder`、`SurfaceAvcDecoder`、`Avc`、
`GpuEncoderSurface`、`FramePacing`、`TestPattern`、`AndroidUpdates`，以及它们对应的测试。

## 保留的第三方许可

- CarNine（Apache-2.0）：CarLife 会话、软件解码模块来源。
- KCP（MIT）：`Kcp.java` 的 Java 移植。
- Ninebot Pro：仪表输出实现来源。

完整文本见 [THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md) 与 `app/src/main/assets/licenses/`。
