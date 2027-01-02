#!/usr/bin/env python3
"""AIBox UI 规范静态检查（见 docs/UI_DESIGN_SYSTEM.md）。

用法：
  python3 tools/ui_lint.py                    # 打印报告
  python3 tools/ui_lint.py --check            # 超出基线则非 0 退出（CI 守门）
  python3 tools/ui_lint.py --update-baseline  # 把当前计数写为基线
  python3 tools/ui_lint.py --json             # 输出 JSON

纯标准库，无第三方依赖。
"""
from __future__ import annotations

import argparse
import collections
import json
import os
import re
import sys

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
UI_ROOT = os.path.join(ROOT, "app", "src", "main", "kotlin", "com", "aibox", "ui")
BASELINE = os.path.join(ROOT, "tools", "ui_lint_baseline.json")

# 规则名 -> (是否硬错误, 说明)
RULES = {
    "fontsize_literal": (True, "fontSize = N.sp 字面量（改用 TypeScale / MaterialTheme.typography）"),
    "radius_literal": (True, "RoundedCornerShape(N.dp) 字面量（改用 DesignTokens.radius*）"),
    "hardcoded_color": (True, "Color(0x...) / Color.White/Black 直写（改用语义色）"),
    "emoji_ui": (True, "emoji 充当 UI 图标（例外：ShortcutEditorScreen 自选 emoji）"),
    "filled_icon": (True, "Icons.Filled / Icons.Default（改用 AIBoxIcons 或 Icons.Outlined）"),
    "motion_literal_tween": (True, "tween(N) 字面量（改用 MotionSpec.*）"),
    "raw_m3_widget": (False, "裸 Material3 控件 / 进度条（迁移到 AIBox* / DsForm*）"),
}

EMOJI_RE = re.compile("[\U0001F300-\U0001FAFF\u2600-\u27BF\u2B50\u2B55\u2705\u274C]")
ALLOW_EMOJI_FILES = {"ShortcutEditorScreen.kt"}

PATTERNS = {
    "fontsize_literal": re.compile(r"fontSize\s*=\s*[0-9]+(?:\.[0-9]+)?\.sp"),
    "radius_literal": re.compile(r"RoundedCornerShape\(\s*[0-9]+(?:\.[0-9]+)?\.dp"),
    "hardcoded_color": re.compile(r"Color\(0x[0-9A-Fa-f]{6,8}\)|Color\.(?:White|Black)\b"),
    "filled_icon": re.compile(r"Icons\.(?:Filled|Default|Rounded)\."),
    "motion_literal_tween": re.compile(r"\btween\(\s*\d+(?:\s*,)?"),
    "raw_m3_widget": re.compile(
        r"\b(?:Button|TextButton|OutlinedButton|FilledTonalButton|Switch|FilterChip|AssistChip|"
        r"OutlinedTextField|TextField|CircularProgressIndicator|LinearProgressIndicator|Checkbox|RadioButton)\("
    ),
}


def strip_comments(text: str) -> str:
    text = re.sub(r"/\*.*?\*/", lambda m: "\n" * m.group(0).count("\n"), text, flags=re.S)
    return re.sub(r"//[^\n]*", "", text)


def iter_ui_files():
    for dirpath, _dirs, files in os.walk(UI_ROOT):
        for name in files:
            if not name.endswith(".kt"):
                continue
            path = os.path.join(dirpath, name)
            rel = os.path.relpath(path, ROOT).replace("\\", "/")
            # theme 是 token 定义处，豁免
            if "/ui/theme/" in rel:
                continue
            yield path, rel


def scan():
    counts = {k: 0 for k in RULES}
    by_file = collections.defaultdict(collections.Counter)
    for path, rel in iter_ui_files():
        raw = open(path, encoding="utf-8").read()
        text = strip_comments(raw)
        base = os.path.basename(path)
        for rule, rx in PATTERNS.items():
            n = len(rx.findall(text))
            if n:
                counts[rule] += n
                by_file[rule][rel] += n
        if base not in ALLOW_EMOJI_FILES:
            # remove string-safe? emoji allowed in data only via exception list
            n = len(EMOJI_RE.findall(text))
            if n:
                counts["emoji_ui"] += n
                by_file["emoji_ui"][rel] += n
    return counts, by_file


def top_files(counter: collections.Counter, limit: int = 5):
    return counter.most_common(limit)


def main() -> int:
    ap = argparse.ArgumentParser(description="AIBox UI 规范静态检查")
    ap.add_argument("--check", action="store_true", help="与基线比较，超出即失败")
    ap.add_argument("--update-baseline", action="store_true", help="把当前计数写为基线")
    ap.add_argument("--json", action="store_true", help="输出 JSON")
    args = ap.parse_args()

    counts, by_file = scan()

    if args.update_baseline:
        with open(BASELINE, "w", encoding="utf-8") as f:
            json.dump(counts, f, ensure_ascii=False, indent=2, sort_keys=True)
            f.write("\n")
        print("已更新基线:", os.path.relpath(BASELINE, ROOT))

    if args.json:
        print(json.dumps({"counts": counts, "top": {k: top_files(v) for k, v in by_file.items()}}, ensure_ascii=False, indent=2))
        return 0

    print("AIBox UI 规范体检")
    print("-" * 72)
    for rule, (hard, desc) in RULES.items():
        mark = "!" if hard else "i"
        print(f"[{mark}] {rule:<22} {counts[rule]:>5}   {desc}")
        for f, n in top_files(by_file[rule], 3):
            print(f"      - {n:>4}  {f}")
    print("-" * 72)

    if args.check:
        if not os.path.exists(BASELINE):
            print("缺少基线文件，请先运行 --update-baseline", file=sys.stderr)
            return 2
        base = json.load(open(BASELINE, encoding="utf-8"))
        worse = []
        for rule, (hard, _desc) in RULES.items():
            if hard and counts[rule] > int(base.get(rule, 0)):
                worse.append((rule, base.get(rule, 0), counts[rule]))
        if worse:
            print("超出基线：")
            for rule, old, new in worse:
                print(f"  {rule}: {old} -> {new}")
            return 1
        print("基线通过：没有新增硬错误。")
    return 0


if __name__ == "__main__":
    sys.exit(main())
