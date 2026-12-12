#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""按真实英文词表过滤 en_dict.gz。

en_50k 这类「字幕词频表」里混着大量不是单词的碎片/人名（ther、ter、teri、hannah、marcus…），
直接拿来做补全会出现「我敲的不是词，候选里却把它当词」的情况。
这里用 dwyl/english-words 的 words_alpha.txt（MIT）做白名单，只保留真实英文单词。

用法（在工程根目录）：
    python tools/filter_en_words.py            # 生成 app/src/main/res/raw/en_dict.gz
    python tools/filter_en_words.py --check    # 只统计，不写文件
"""

import gzip
import os
import sys

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
EN_DICT = os.path.join(ROOT, "app", "src", "main", "res", "raw", "en_dict.gz")
WHITELIST = os.path.join(ROOT, "tools", "dictsrc", "words_alpha.txt")

# 现代/网络常用、但词表里偶尔缺失的词，手工保底（避免被误删）
EXTRA_OK = {
    "ok", "okay", "tv", "app", "apps", "email", "emails", "online", "offline",
    "internet", "website", "web", "wifi", "blog", "blogs", "podcast", "smartphone",
    "laptop", "login", "logout", "username", "password", "click", "clicks",
    "sms", "gps", "api", "url", "http", "id", "ids", "pdf", "pc", "vr", "ai",
}


def load_entries(path):
    out = []
    with gzip.open(path, "rb") as f:
        text = f.read().decode("utf-8", errors="replace")
    for line in text.split("\n"):
        parts = line.split("\t")
        if len(parts) >= 2:
            try:
                out.append((parts[0], int(parts[1])))
            except ValueError:
                continue
    return out


def main():
    check_only = "--check" in sys.argv
    entries = load_entries(EN_DICT)
    valid = set(EXTRA_OK)
    with open(WHITELIST, encoding="utf-8", errors="replace") as f:
        for line in f:
            w = line.strip().lower()
            if w:
                valid.add(w)

    kept = [e for e in entries if e[0] in valid]
    kept.sort(key=lambda e: (-e[1], e[0]))
    print("entries={} kept={} dropped={}".format(len(entries), len(kept), len(entries) - len(kept)))
    probes = ["me", "the", "there", "hello", "ther", "ter", "teri", "hannah"]
    present = {w for w, _ in kept}
    for p in probes:
        print("  {}: {}".format(p, "kept" if p in present else "dropped"))
    if check_only:
        return

    payload = "\n".join("{}\t{}".format(w, f) for w, f in kept) + "\n"
    with gzip.open(EN_DICT, "wb", compresslevel=9) as f:
        f.write(payload.encode("utf-8"))
    print("written: {} ({:.1f} KB)".format(EN_DICT, os.path.getsize(EN_DICT) / 1024.0))


if __name__ == "__main__":
    main()