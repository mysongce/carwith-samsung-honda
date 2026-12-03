#!/usr/bin/env python3
"""把 release APK 整理成 App 内自更新需要的格式。

App 端（AndroidUpdates.kt）会从
  https://github.com/gcjer/HondaDash/releases/download/v<versionName>/update.json
读清单，并校验 update.json / APK 两个附件的下载地址与大小。

用法（CI 和本地都用同一条命令）：
  python3 tools/make_update_json.py app/build/outputs/apk/release/app-release.apk [输出目录]

产物：
  <输出目录>/HondaDash-<version>.apk
  <输出目录>/update.json
"""
from __future__ import annotations

import hashlib
import json
import re
import shutil
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
GRADLE = ROOT / "app/build.gradle.kts"
NOTES = ROOT / "RELEASE_NOTES.md"


def field(pattern: str, text: str) -> str:
    match = re.search(pattern, text)
    if not match:
        raise SystemExit(f"app/build.gradle.kts 里找不到 {pattern}")
    return match.group(1)


def main() -> None:
    if len(sys.argv) < 2:
        raise SystemExit(__doc__)
    apk = Path(sys.argv[1]).resolve()
    out = Path(sys.argv[2]).resolve() if len(sys.argv) > 2 else Path.cwd()
    if not apk.is_file():
        raise SystemExit(f"APK 不存在: {apk}")
    out.mkdir(parents=True, exist_ok=True)

    gradle = GRADLE.read_text(encoding="utf-8")
    version = field(r'versionName\s*=\s*"([^"]+)"', gradle)
    code = int(field(r'versionCode\s*=\s*(\d+)', gradle))
    min_sdk = int(field(r'minSdk\s*=\s*(\d+)', gradle))

    apk_name = f"HondaDash-{version}.apk"
    target = out / apk_name
    if target != apk:
        shutil.copy2(apk, target)

    data = target.read_bytes()
    manifest = {
        "versionName": version,
        "versionCode": code,
        "minSdk": min_sdk,
        "apkName": apk_name,
        "sha256": hashlib.sha256(data).hexdigest(),
        "size": len(data),
        "notes": NOTES.read_text(encoding="utf-8").strip() if NOTES.is_file() else "",
    }
    (out / "update.json").write_text(json.dumps(manifest, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
    print(f"{apk_name}  {len(data)/1024/1024:.1f} MiB  sha256={manifest['sha256']}")
    print(f"update.json → {out / 'update.json'}")


if __name__ == "__main__":
    main()
