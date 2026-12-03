# 版本号规则

本仓库版本号按「小步快跑」走，**默认只升 patch**。

| 变更类型 | 版本号 | 例子 |
|---|---|---|
| 修 bug、调样式、改文案、日志/诊断增强 | **patch +1** | `0.5.2` → `0.5.3` |
| 新增可见功能、协议/交互变化 | **minor +1**，patch 归零 | `0.5.3` → `0.6.0` |
| 大改版或对外承诺稳定 | **major +1** | `0.6.x` → `1.0.0` |

硬性要求：

1. **每次发版 `versionCode` 必须 +1**（Android 用 `versionCode` 判断能否覆盖安装，不递增会装不上）。
2. `versionName` 与 release tag 必须对应：`versionName = 0.5.3` → tag `v0.5.3`。
   App 内更新读的 `update.json` 就放在 `v<versionName>` 这个 release 下，对不上会拒绝更新。
3. 发版前先写 `RELEASE_NOTES.md`（会被写进 `update.json`，用户在更新弹窗里看到）。

## 用脚本发版（推荐）

```bash
# 1) 先写更新说明
$EDITOR RELEASE_NOTES.md

# 2) 只升 patch（默认行为）：0.5.2 → 0.5.3
python3 tools/release.py

# 2b) 只有"确实加了新功能"才升 minor
python3 tools/release.py --minor

# 3) 推送，触发 CI 出 APK 与 update.json
git push origin main --tags
```

脚本会做的事：改 `app/build.gradle.kts` 的 `versionCode`/`versionName` → 提交
`release: X.Y.Z (code)` → 本地打 tag `vX.Y.Z`。它**不会**自动推送，也不会在
`RELEASE_NOTES.md` 没改动时放行（防止发出没有说明的版本）。

加 `--push` 可以直接推送（使用当前 `origin`，不要在 remote 里存 token）。

## 为什么不让 App 自动升 minor

`update.json` 里没有"变更级别"字段，App 只比较 `versionCode` 大小。
所以版本号级别完全由发版时决定：**没有明显功能变化就不要升 minor**，
否则版本号会虚高，用户也看不出差别。
