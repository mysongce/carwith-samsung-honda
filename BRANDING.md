# 品牌化改造清单

改品牌只需要动下面这些文件，协议层一行都不用碰。

## 1. 名称与仓库

| 位置 | 内容 |
|---|---|
| `app/src/main/java/com/hondadash/app/Brand.kt` | `NAME`、`TAGLINE`、`LOG_TAG`、`GITHUB_SLUG`（决定自更新与「关于」页链接）、`UPSTREAM` |
| `app/src/main/res/values/strings.xml` | `app_name`，桌面图标下的名字 |
| `app/build.gradle.kts` | `namespace`、`applicationId`、`versionCode`、`versionName` |
| `README.md` / `README.en.md` / `RELEASE_NOTES.md` | 文档与更新说明（`RELEASE_NOTES.md` 会被写进 `update.json`） |
| 版本号 | 用 `python3 tools/release.py` 升，规则见 [VERSIONING.md](VERSIONING.md)（默认只升 patch） |

**改包名（`applicationId`）**：只改 `applicationId` 会让 R/BuildConfig 包名与包名不一致但能编译；
如果要连命名空间一起改，执行：

```bash
NEW=com.your.brand.app
grep -rl "com\.hondadash\.app" --include=*.kt --include=*.java --include=*.xml --include=*.kts . \
  | xargs sed -i "s/com\.hondadash\.app/$NEW/g"
mkdir -p app/src/main/java/$(echo $NEW | tr . /)   # 再 mv 三个源码目录（main/test/androidTest）
```

改包名会导致**已装设备的设置、仪表型号选择、本机 RSA 投屏身份（`pxc_identity`）全部丢失**（都按包名存 SharedPreferences），
只用 `applicationId` 而不改命名空间可以避免一部分麻烦，但同样会变成一个新应用。

## 2. 图标

图标是脚本生成的占位图（红底 + 三枚白色速度箭头），换成自己的美术资产有两种方式：

```bash
# 方式 A：继续用脚本（改 tools/gen_brand_assets.py 里的 RED / CHEVRONS 几何定义）
python3 tools/gen_brand_assets.py

# 方式 B：直接替换资源
#   app/src/main/res/mipmap-*/ic_launcher.webp、ic_launcher_round.webp   桌面图标
#   app/src/main/res/drawable-nodpi/brand_mark.png                        关于页 / 首页占位图
#   app/src/main/res/drawable/brand_launcher_art.xml                      自适应图标前景
#   app/src/main/res/values/brand_launcher.xml                            自适应图标底色
```

## 3. 配色

- `ui/theme/Theme.kt`：Material3 的 `primary`（设置项图标、按钮、返回箭头）与深色变体。
- `MainActivity.kt` 文件末尾的 `Blue / Indigo / Orange / Red`：列表项左侧 36dp 色块，按用途分组配色。

## 4. 界面文案

`MainActivity.kt` 里的 `Page` 枚举 + 各 `Group { }` 直接写中文。没有 strings 资源化（上游就是这样），
要中英双语得自己把文案抽到 `res/values/strings.xml` / `values-en/`。

## 5. 签名

调试构建使用 Android 默认调试签名。发布者可在本地创建 `keystore.properties`，
填写 `storeFile`、`storePassword`、`keyAlias` 和 `keyPassword`。
密钥库和配置应保留在本地或由 CI 的秘密变量提供。覆盖安装要求 APK 使用同一签名。

## 6. 诊断与学习数据

| 用途 | 位置 |
|---|---|
| 运行日志（滚动 512 KB） | `filesDir/diagnostics.log`、`diagnostics.log.1` |
| 导出文件 | `cacheDir/logs/hondadash-<时间>.txt`，通过 `FileProvider`（`${applicationId}.fileprovider`）分享 |
| 学习到的仪表尺寸 | SharedPreferences `pxc_learned`，键 `size.<型号>.<HUID>`、`last.<型号>` |
| 本机投屏身份（RSA 密钥、phoneUUID） | SharedPreferences `pxc_identity` |

改包名会同时清空这些都数据（见第 1 节）。

## 7. 自更新与加速

`AndroidUpdates.kt` 只读 `Brand.API` / `Brand.REPO`。默认**不自动检查**（`MainActivity` 里
`getBoolean("enabled", false)`），用户可在「设置 → 自动检查更新」打开。

下载走 `GithubFetch`：加速前缀列表写在 `GithubFetch.MIRRORS`（改这里即可增删线路），
开关存在 SharedPreferences `github_fetch`。安装前 `UpdateInstaller.signedByUs()` 会比对
「包名 + 签名证书」，换签名后旧版本无法被覆盖安装，这是预期行为。

清单校验很严：`tag` 必须等于 `v<versionName>`，附件里必须有 `update.json` 和 `apkName` 指定的 APK，
APK 的 `browser_download_url` 与 `size`（以及可选的 `sha256` digest）必须和清单一致，否则视为无效更新。
`tools/make_update_json.py` 已经按这套规则生成，CI 里直接调用即可。
