# -*- coding: utf-8 -*-
"""从 translations_data.py 生成 APK 实际读取的语言包 assets。

用法：
    python tools/i18n/build_language_packs.py
    python tools/i18n/build_language_packs.py --check

生成：
    app/src/main/assets/i18n/packs.json      语言包名单（运行时读取）
    app/src/main/assets/i18n/<id>.json       各语言词典
    tools/i18n/translations.json             便于查看/交换的母本快照
"""
from __future__ import annotations

import json
import re
import sys
from pathlib import Path

from translations_data import LOCALES, ROW_LOCALES, ROWS

HERE = Path(__file__).resolve().parent
PROJECT = HERE.parents[1]
SOURCE_ROOT = PROJECT / "app" / "src" / "main" / "kotlin"
ASSET_ROOT = PROJECT / "app" / "src" / "main" / "assets" / "i18n"

# 在运行时通过变量传入 Lang.s / Lang.f 的 key（不在调用处直接写中文常量）。
INDIRECT_KEYS = {
    "首页", "视频", "设置",
    "分辨率", "录制方向", "画面比例", "编码格式", "声音来源",
    "原生画质", "自定义", "自动", "静音", "仅麦克风", "仅系统内录", "麦克风 + 内录",
    "跟随屏幕", "跟随系统", "竖屏", "横屏",
    "本机无内录组件，仅麦克风：%s", "内录失败，仅麦克风：%s",
}


def string_literals(expr: str) -> list[str]:
    out: list[str] = []
    i = 0
    mapping = {"\\n": "\n", "\\t": "\t", '\\"': '"', "\\\\": "\\", "\\r": "\r"}
    while i < len(expr):
        if expr[i] != '"':
            i += 1
            continue
        j = i + 1
        buf: list[str] = []
        while j < len(expr):
            if expr[j] == "\\":
                esc = expr[j:j + 2]
                buf.append(mapping.get(esc, esc[1] if len(esc) > 1 else ""))
                j += 2
            elif expr[j] == '"':
                break
            else:
                buf.append(expr[j])
                j += 1
        out.append("".join(buf))
        i = j + 1
    return out


def first_argument(expr: str) -> str:
    depth = 0
    in_quote = False
    escaped = False
    for i, ch in enumerate(expr):
        if in_quote:
            if escaped:
                escaped = False
            elif ch == "\\":
                escaped = True
            elif ch == '"':
                in_quote = False
        else:
            if ch == '"':
                in_quote = True
            elif ch in "([{":
                depth += 1
            elif ch in ")]}":
                depth -= 1
            elif ch == "," and depth == 0:
                return expr[:i]
    return expr


def extract_source_keys() -> set[str]:
    keys: set[str] = set(INDIRECT_KEYS)
    pattern = re.compile(r"Lang\.[sf]\s*\(")
    for path in SOURCE_ROOT.rglob("*.kt"):
        if path.name == "Lang.kt":
            continue
        src = path.read_text(encoding="utf-8")
        for match in pattern.finditer(src):
            start = match.end()
            depth = 1
            i = start
            in_quote = False
            escaped = False
            while i < len(src) and depth > 0:
                ch = src[i]
                if in_quote:
                    if escaped:
                        escaped = False
                    elif ch == "\\":
                        escaped = True
                    elif ch == '"':
                        in_quote = False
                else:
                    if ch == '"':
                        in_quote = True
                    elif ch == "(":
                        depth += 1
                    elif ch == ")":
                        depth -= 1
                i += 1
            arg = first_argument(src[start:i - 1])
            literals = string_literals(arg)
            if not literals:
                continue
            if re.search(r"\b(if|when)\s*\(", arg):
                keys.update(literals)
            else:
                keys.add("".join(literals))
    return keys


def placeholders(text: str) -> list[str]:
    return re.findall(r"%(?:\d+\$)?[sd]", text)


def main() -> int:
    check_only = "--check" in sys.argv
    source_keys = extract_source_keys()
    row_keys = set(ROWS)

    errors: list[str] = []
    for key in sorted(source_keys - row_keys):
        errors.append(f"缺少翻译: {key!r}")
    for key in sorted(row_keys - source_keys):
        errors.append(f"多余翻译（源码中未使用）: {key!r}")

    for key, values in ROWS.items():
        if len(values) != len(ROW_LOCALES):
            errors.append(f"语言数量不对: {key!r} -> {len(values)}")
            continue
        expected = placeholders(key)
        for locale, value in zip(ROW_LOCALES, values):
            if not isinstance(value, str) or not value.strip():
                errors.append(f"空翻译 [{locale}]: {key!r}")
                continue
            got = placeholders(value)
            if got != expected:
                errors.append(
                    f"占位符不一致 [{locale}]: {key!r} 期望 {expected} 实际 {got}"
                )

    locale_ids = [loc["id"] for loc in LOCALES]
    if len(locale_ids) != len(set(locale_ids)):
        errors.append("LOCALES 中 id 重复")
    for required in ("zh-CN", "en"):
        if required not in locale_ids:
            errors.append(f"预设语言缺失: {required}")

    if errors:
        print(f"校验失败，共 {len(errors)} 项：")
        for err in errors:
            print("  -", err)
        return 1

    if not check_only:
        ASSET_ROOT.mkdir(parents=True, exist_ok=True)
        packs_manifest = {
            "version": 1,
            "comment": "Planetsc 语言包名单；运行时由 Lang.init 从 APK assets/i18n 读取。",
            "packs": LOCALES,
        }
        write_json(ASSET_ROOT / "packs.json", packs_manifest)
        for loc in LOCALES:
            locale_id = loc["id"]
            strings: dict[str, str] = {}
            if locale_id != "zh-CN":
                column = ROW_LOCALES.index(locale_id)
                for key, values in ROWS.items():
                    strings[key] = values[column]
            write_json(
                ASSET_ROOT / loc["asset"],
                {
                    "id": locale_id,
                    "name": loc["name"],
                    "locale": loc["locale"],
                    "strings": strings,
                },
            )
        write_json(
            HERE / "translations.json",
            {
                "locales": LOCALES,
                "localesOrder": ROW_LOCALES,
                "strings": {
                    key: dict(zip(ROW_LOCALES, values)) for key, values in ROWS.items()
                },
            },
        )
        for old in ASSET_ROOT.glob("*.json"):
            if old.name != "packs.json" and old.name not in {
                loc["asset"] for loc in LOCALES
            }:
                print(f"提示：assets/i18n 中保留了未登记文件 {old.name}")

    print(f"校验通过：{len(source_keys)} 个文案 key，{len(ROW_LOCALES)} 个翻译语种，"
          f"共 {len(LOCALES)} 个语言包（含简体中文）。")
    if not check_only:
        print(f"已写入：{ASSET_ROOT}")
    return 0


def write_json(path: Path, data: object) -> None:
    path.parent.mkdir(parents=True, exist_ok=True)
    path.write_text(
        json.dumps(data, ensure_ascii=False, indent=2) + "\n",
        encoding="utf-8",
    )


if __name__ == "__main__":
    raise SystemExit(main())
