#!/usr/bin/env python
# -*- coding: utf-8 -*-
"""从 zispace/ciku-ime-sogou 抓取搜狗词库 txt，转成本工程词典格式并打包进 res/raw。

原始文件行格式： 词<TAB>拼音(空格分隔)<TAB>序号
产出文件行格式： 词<TAB>拼'音<TAB>频度      （与 zh_dict.gz 一致）

下载走 jsDelivr（gcore 节点），并发 + 断点跳过大文件重复下载。
"""
import base64
import gzip
import json
import os
import re
import sys
import threading
import time
import urllib.parse
from concurrent.futures import ThreadPoolExecutor

import requests

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
TREE = os.path.join(ROOT, "tools", "ciku_tree.json")
CACHE = os.path.join(ROOT, "tools", "dictsrc", "ciku")
OUT_GZ = os.path.join(ROOT, "app", "src", "main", "res", "raw", "sogou_dict.gz")
MIRRORS = [
    "https://gcore.jsdelivr.net/gh/zispace/ciku-ime-sogou@main/",
    "https://cdn.jsdelivr.net/gh/zispace/ciku-ime-sogou@main/",
]

MAX_TOTAL_BYTES = 45 * 1024 * 1024     # 下载总量上限
MAX_PER_CATEGORY = 8                   # 每个大类最多取几个词库文件
MAX_ENTRIES = 350000                   # 最终词条上限（控制启动解析耗时与包体）

GOOD_WORDS = ("官方推荐", "大全", "词汇", "常用", "综合", "专业", "术语",
              "词典", "地名", "词库", "学习", "基础")
BAD_WORDS = ("大写", "名录", "名单", "小说", "数字", "XP", "企业", "公司",
             "诗词名句", "生僻", "全拼")

_local = threading.local()
_lock = threading.Lock()
_done = {"n": 0, "bytes": 0}


def sess():
    s = getattr(_local, "s", None)
    if s is None:
        s = requests.Session()
        s.headers.update({"User-Agent": "Mozilla/5.0"})
        _local.s = s
    return s


def pick_files(tree):
    cand = []
    for b in tree:
        p = b["path"]
        if not p.endswith(".txt"):
            continue
        cat = p.split("/")[0]
        if cat in (".gitignore", "README.md"):
            continue
        size = b.get("size", 0)
        if size < 80_000 or size > 2_500_000:
            continue
        name = p.rsplit("/", 1)[-1]
        if any(w in p for w in BAD_WORDS):
            continue
        score = sum(1 for w in GOOD_WORDS if w in name)
        if score == 0:
            continue
        cand.append((score, size, cat, p))
    # 每个大类内按 (关键词命中数, 体积) 排序，取前若干个
    by_cat = {}
    for score, size, cat, p in cand:
        by_cat.setdefault(cat, []).append((score, size, p))
    chosen = []
    for cat, items in by_cat.items():
        items.sort(key=lambda x: (-x[0], -x[1]))
        chosen.extend((cat, p, size) for score, size, p in items[:MAX_PER_CATEGORY])
    # 总量控制：优先保留命中强的
    chosen.sort(key=lambda x: -x[2])
    total, keep = 0, []
    for cat, p, size in chosen:
        if total + size > MAX_TOTAL_BYTES:
            continue
        keep.append((cat, p, size))
        total += size
    return keep, total


def fetch(item):
    cat, path, size = item
    dst_dir = os.path.join(CACHE, cat)
    os.makedirs(dst_dir, exist_ok=True)
    dst = os.path.join(dst_dir, re.sub(r'[\\/:*?"<>|]+', "-", path.rsplit("/", 1)[-1]))
    if os.path.exists(dst) and os.path.getsize(dst) > size * 0.9:
        with _lock:
            _done["n"] += 1
            _done["bytes"] += os.path.getsize(dst)
        return dst
    q = urllib.parse.quote(path)
    for host in MIRRORS:
        try:
            r = sess().get(host + q, timeout=120)
            if r.status_code == 200 and len(r.content) > 1000:
                with open(dst, "wb") as f:
                    f.write(r.content)
                with _lock:
                    _done["n"] += 1
                    _done["bytes"] += len(r.content)
                    n, b = _done["n"], _done["bytes"]
                if n % 10 == 0:
                    print("下载 %d 个 / %.1f MB" % (n, b / 1048576.0), flush=True)
                return dst
        except Exception:
            continue
    print("FAIL %s" % path, flush=True)
    return None


CJK = re.compile(r"^[\u4e00-\u9fff]+$")


def norm_pinyin(py):
    py = py.strip().lower()
    py = py.replace("ü", "v").replace("u:", "v")
    py = re.sub(r"[^a-z ]+", "", py)
    parts = [p for p in py.split(" ") if p]
    return "'".join(parts)


def parse_file(path):
    out = []
    try:
        with open(path, "r", encoding="utf-8", errors="ignore") as f:
            for line in f:
                line = line.strip("\r\n")
                if not line or line.startswith("#"):
                    continue
                cols = line.split("\t")
                if len(cols) < 2:
                    cols = re.split(r"\s{2,}|\s+", line, maxsplit=2)
                    if len(cols) < 2:
                        continue
                word = cols[0].strip()
                py = norm_pinyin(cols[1])
                freq = 800
                if len(cols) > 2:
                    m = re.search(r"\d+", cols[2])
                    if m:
                        freq = int(m.group(0))
                if not word or not py:
                    continue
                if not CJK.match(word):
                    continue
                if not (1 <= len(word) <= 8):
                    continue
                if py.count("'") + 1 != len(word):
                    continue
                # 序号越小越常用（搜狗的排序号），换算成“越大越常用”
                f2 = max(60, min(3000, 3200 - min(freq, 3000)))
                out.append((word, py, f2))
    except Exception as e:
        print("parse fail %s: %s" % (path, e), flush=True)
    return out


def main():
    tree = json.load(open(TREE, encoding="utf-8"))
    files, total = pick_files(tree)
    print("选中 %d 个词库文件, 合计 %.1f MB" % (len(files), total / 1048576.0), flush=True)
    os.makedirs(CACHE, exist_ok=True)

    t0 = time.time()
    with ThreadPoolExecutor(max_workers=10) as pool:
        paths = [p for p in pool.map(fetch, files) if p]
    print("下载完成 %d/%d 个, %.1f MB, %.1f s" % (
        len(paths), len(files), _done["bytes"] / 1048576.0, time.time() - t0), flush=True)

    entries = {}
    for p in paths:
        for word, py, f in parse_file(p):
            key = word
            old = entries.get(key)
            if old is None or f > old[1]:
                entries[key] = (py, f)
    print("词条去重后 %d 条" % len(entries), flush=True)

    items = sorted(entries.items(), key=lambda kv: -kv[1][1])[:MAX_ENTRIES]
    os.makedirs(os.path.dirname(OUT_GZ), exist_ok=True)
    with gzip.open(OUT_GZ, "wt", encoding="utf-8", compresslevel=9) as f:
        for word, (py, freq) in items:
            f.write("%s\t%s\t%d\n" % (word, py, freq))
    print("写出 %s, 词条 %d, 文件 %.2f MB" % (
        OUT_GZ, len(items), os.path.getsize(OUT_GZ) / 1048576.0), flush=True)


if __name__ == "__main__":
    main()