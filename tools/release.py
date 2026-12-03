#!/usr/bin/env python3
"""版本号工具：默认只升 patch，避免小改动乱跳 0.6.0 / 0.7.0。

    python3 tools/release.py                # 0.5.2 -> 0.5.3（默认，只升 patch）
    python3 tools/release.py --minor        # 0.5.3 -> 0.6.0（仅在有新功能时）
    python3 tools/release.py --major        # 0.6.x -> 1.0.0（大改版）
    python3 tools/release.py --dry-run      # 只打印将要改成的版本
    python3 tools/release.py --push         # 顺便推送 main 与 tag

规则：
  * versionCode 每次必 +1（否则 Android 无法覆盖安装）；
  * RELEASE_NOTES.md 没有改动时拒绝发版，避免发出"没有说明"的版本；
  * 提交信息固定为 `release: X.Y.Z (code)`，tag 为 `vX.Y.Z`。
"""
from __future__ import annotations

import argparse
import re
import subprocess
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
GRADLE = ROOT / "app/build.gradle.kts"
NOTES = ROOT / "RELEASE_NOTES.md"


def git(*args: str, capture: bool = True) -> str:
    result = subprocess.run(["git", *args], cwd=ROOT, text=True, capture_output=capture)
    if result.returncode != 0:
        raise SystemExit((result.stderr or result.stdout).strip())
    return (result.stdout or "").strip()


def read_versions(text: str) -> tuple[int, str]:
    code = re.search(r"versionCode\s*=\s*(\d+)", text)
    name = re.search(r'versionName\s*=\s*"([^"]+)"', text)
    if not code or not name:
        raise SystemExit("app/build.gradle.kts 里找不到 versionCode / versionName")
    return int(code.group(1)), name.group(1)


def bump(name: str, kind: str) -> str:
    parts = name.split(".")
    if len(parts) != 3 or not all(p.isdigit() for p in parts):
        raise SystemExit(f"versionName 不是 x.y.z 形式：{name}")
    major, minor, patch = (int(p) for p in parts)
    if kind == "major":
        return f"{major + 1}.0.0"
    if kind == "minor":
        return f"{major}.{minor + 1}.0"
    return f"{major}.{minor}.{patch + 1}"


def main() -> None:
    parser = argparse.ArgumentParser(description="HondaDash 版本号与发版")
    level = parser.add_mutually_exclusive_group()
    level.add_argument("--minor", action="store_true", help="有新功能时才用（patch 归零）")
    level.add_argument("--major", action="store_true", help="大改版")
    parser.add_argument("--dry-run", action="store_true", help="只打印，不修改/提交")
    parser.add_argument("--push", action="store_true", help="提交并打 tag 后推送 origin")
    args = parser.parse_args()

    kind = "major" if args.major else "minor" if args.minor else "patch"
    text = GRADLE.read_text(encoding="utf-8")
    code, name = read_versions(text)
    next_name = bump(name, kind)
    next_code = code + 1
    print(f"{name} ({code}) → {next_name} ({next_code})   [{kind}]")
    if kind != "patch":
        print("提醒：只有确实新增了可见功能才升 minor/major；小改动请用默认的 patch。")

    if args.dry_run:
        return

    dirty = git("status", "--porcelain", "--", str(NOTES.name), capture=True)
    if not dirty:
        raise SystemExit("RELEASE_NOTES.md 没有改动：先写更新说明再发版（它会被写进 update.json）")

    updated = re.sub(r"versionCode\s*=\s*\d+", f"versionCode = {next_code}", text)
    updated = re.sub(r'versionName\s*=\s*"[^"]+"', f'versionName = "{next_name}"', updated)
    GRADLE.write_text(updated, encoding="utf-8")

    git("add", "-A")
    git("commit", "-m", f"release: {next_name} ({next_code})")
    git("tag", "-a", f"v{next_name}", "-m", f"HondaDash {next_name}")
    print(f"已提交并打 tag v{next_name}")

    if args.push:
        git("push", "origin", "main")
        git("push", "origin", f"v{next_name}")
        print("已推送，CI 会发布 APK 与 update.json")
    else:
        print("下一步：git push origin main --tags")


if __name__ == "__main__":
    sys.exit(main())
