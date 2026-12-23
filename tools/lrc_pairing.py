#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""
.lrc 歌词与音频配对重命名工具（倾听 App 用）

规则（用户口径）：
  1. 歌词文件先改名成与音频同名：去掉文件名前面的数字前缀（例如 "3_xxx.lrc" -> "xxx.lrc"）。
  2. 再按「音频名_歌词名」配对，歌词与音频放在同一目录。

示例：
  目录内容：  3李雷与韩梅梅.mp3    李雷与韩梅梅.lrc
  执行结果：  3李雷与韩梅梅.mp3    3李雷与韩梅梅_李雷与韩梅梅.lrc

默认只打印计划（dry-run），不碰任何文件。真正执行需要显式 --apply。
未配对、目标名已存在、同目录有多个同名音频 → 一律只报告不动手，交人判断。

用法：
  python3 lrc_pairing.py <目录>                    # 只看计划
  python3 lrc_pairing.py <目录> --apply            # 真正改名
  python3 lrc_pairing.py <目录> --apply --backup   # 改名并为每个改动的文件留 .bak 副本
  python3 lrc_pairing.py <目录> --recursive        # 递归子目录（每个目录内独立配对）
  python3 lrc_pairing.py <目录> --strip-prefix ''  # 不去数字前缀，只按同名配对

退出码：0=全部可处理且无遗留，1=有未配对/冲突需人工处理，2=参数或路径错误。
"""

import argparse
import os
import re
import shutil
import sys

AUDIO_EXTS = {
    ".mp3", ".m4a", ".m4b", ".aac", ".wav", ".flac", ".ogg", ".oga",
    ".opus", ".wma", ".amr", ".aiff", ".aif", ".ape", ".mp2", ".mpga",
    ".mid", ".midi", ".mka", ".3gp", ".ts", ".caf", ".ac3", ".dts",
}
LRC_EXT = ".lrc"

DEFAULT_PREFIX = r"^[0-9]{1,4}[\s_\-.·、]*\s*"


def norm(s: str) -> str:
    """配对比较用归一化：小写 + 去掉空白与常见分隔符。"""
    return re.sub(r"[\s_\-—.·、]+", "", s).lower()


def strip_prefix(stem: str, pattern: re.Pattern) -> str:
    out = pattern.sub("", stem, count=1).strip()
    return out if out else stem


def find_audio(base: str, audios):
    """在 audios[(stem, filename)] 里找与 base 对应的音频。
    先精确同名，再允许音频名带数字前缀（前缀只由数字/分隔符组成）。
    返回 (matches, mode)
    """
    nb = norm(base)
    if not nb:
        return [], "empty"
    exact = [(s, f) for (s, f) in audios if norm(s) == nb]
    if exact:
        return exact, "exact"
    suf = []
    for s, f in audios:
        ns = norm(s)
        if ns.endswith(nb) and ns != nb:
            head = ns[: len(ns) - len(nb)]
            if head and re.fullmatch(r"[0-9]+", head):
                suf.append((s, f))
    return suf, "suffix"


def plan_dir(dirpath: str, pattern: re.Pattern):
    try:
        entries = list(os.scandir(dirpath))
    except OSError as e:
        return [], [], [(dirpath, "无法读取: %s" % e)], []

    audios = []
    for e in entries:
        if not e.is_file(follow_symlinks=False):
            continue
        stem, ext = os.path.splitext(e.name)
        if ext.lower() in AUDIO_EXTS:
            audios.append((stem, e.name))

    renames, unpaired, conflicts, skipped = [], [], [], []
    for e in entries:
        if not e.is_file(follow_symlinks=False):
            continue
        stem, ext = os.path.splitext(e.name)
        if ext.lower() != LRC_EXT:
            continue

        # 已经是「音频名_歌词名」形态 → 视为已完成，跳过
        if any(stem.startswith(a_stem + "_") and len(stem) > len(a_stem) + 1 for a_stem, _ in audios):
            skipped.append(e.name)
            continue

        stripped = strip_prefix(stem, pattern)
        bases = [stripped] if stripped == stem else [stripped, stem]

        chosen = None
        for base in bases:
            matches, mode = find_audio(base, audios)
            if len(matches) == 1:
                chosen = (base, matches[0], mode)
                break
            if len(matches) > 1:
                conflicts.append((e.name, ["同目录多个候选音频: " + ", ".join(f for _, f in matches)]))
                chosen = None
                break
        if chosen is None:
            if not any(c[0] == e.name for c in conflicts):
                unpaired.append(e.name)
            continue

        base, (audio_stem, audio_name), mode = chosen
        target = "%s_%s%s" % (audio_stem, base, LRC_EXT)
        if e.name == target:
            skipped.append(e.name)
            continue

        new_abs = os.path.join(dirpath, target)
        if os.path.exists(new_abs):
            conflicts.append((e.name, ["目标名已存在: " + target]))
            continue

        renames.append((os.path.join(dirpath, e.name), new_abs, audio_name))

    return renames, unpaired, conflicts, skipped


def main() -> int:
    ap = argparse.ArgumentParser(description="把 .lrc 改名为「音频名_歌词名」并按同目录音频配对")
    ap.add_argument("directory", help="音频与歌词所在目录")
    ap.add_argument("--apply", action="store_true", help="真正执行改名（默认仅打印计划）")
    ap.add_argument("--backup", action="store_true", help="改名之前先写 <原文件名>.bak 副本")
    ap.add_argument("--recursive", action="store_true", help="递归子目录，每目录内独立配对")
    ap.add_argument("--strip-prefix", default=DEFAULT_PREFIX,
                    help="要去掉的数字前缀正则，默认 %r；传空串表示不去前缀" % DEFAULT_PREFIX)
    args = ap.parse_args()

    if not os.path.isdir(args.directory):
        print("错误：不是目录 -> %s" % args.directory)
        return 2

    pattern = re.compile(args.strip_prefix) if args.strip_prefix else re.compile(r"(?!x)x")

    if args.recursive:
        dirs = [args.directory]
        for root, subdirs, _ in os.walk(args.directory):
            dirs.extend(os.path.join(root, d) for d in sorted(subdirs))
    else:
        dirs = [args.directory]

    total_renames = total_unpaired = total_conflicts = 0
    problems = False

    for d in dirs:
        renames, unpaired, conflicts, skipped = plan_dir(d, pattern)
        if not (renames or unpaired or conflicts or skipped):
            continue

        print("== %s" % d)
        for old, new, audio in renames:
            print("  改名  %s\n        -> %s   （对应音频：%s）"
                  % (os.path.basename(old), os.path.basename(new), audio))
        for name in unpaired:
            print("  未配对  %s（同目录找不到对应音频，保持原样）" % name)
        for name, why in conflicts:
            print("  冲突    %s  原因：%s" % (name, "; ".join(why)))
        for name in skipped:
            print("  已是目标名  %s" % name)

        total_renames += len(renames)
        total_unpaired += len(unpaired)
        total_conflicts += len(conflicts)
        problems = problems or bool(unpaired) or bool(conflicts)

        if args.apply and renames:
            done = 0
            for old, new, _ in renames:
                if args.backup:
                    shutil.copy2(old, old + ".bak")
                os.rename(old, new)
                done += 1
            print("  已执行 %d 个改名%s" % (done, "（含 .bak 备份）" if args.backup else ""))

    print("\n汇总：待改名 %d，未配对 %d，冲突 %d%s"
          % (total_renames, total_unpaired, total_conflicts,
             "" if args.apply else " —— dry-run，未改动任何文件（加 --apply 执行）"))
    return 1 if problems else 0


if __name__ == "__main__":
    sys.exit(main())
