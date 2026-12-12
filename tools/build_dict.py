# -*- coding: utf-8 -*-
"""把开源词库（rime-ice 中文、FrequencyWords 英文）转换为 FlexibleKeyboard 使用的紧凑词库。

输出：
  app/src/main/res/raw/zh_dict.gz   每行: 词<TAB>拼'音<TAB>频度
  app/src/main/res/raw/en_dict.gz   每行: word<TAB>频度

数据来源（均 MIT / CC 授权，可自由分发）：
  中文: iDvel/rime-ice  cn_dicts/8105.dict.yaml（带字频的单字）
                       cn_dicts/41448.dict.yaml（大字库单字）
                       cn_dicts/base.dict.yaml（带词频的词语）
  英文: hermitdave/FrequencyWords  content/2018/en/en_50k.txt
"""
import gzip
import io
import math
import os

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
SRC = os.path.join(ROOT, "tools", "dictsrc")
OUT_DIR = os.path.join(ROOT, "app", "src", "main", "res", "raw")

MAX_WORDS = 80000        # 中文词条上限（按词频从高到低保留）
MAX_EN_WORDS = 50000     # 英文词条上限


def iter_yaml_entries(path):
    started = False
    with io.open(path, encoding="utf-8") as f:
        for line in f:
            line = line.rstrip("\n")
            if not started:
                if line.strip() == "...":
                    started = True
                continue
            if not line or line.startswith("#"):
                continue
            yield line.split("\t")


def char_freq(weight):
    """单字频度：井号权重取对数压缩到 150~1000 区间（与内置字库量级对齐）"""
    if weight is None:
        return 120
    return min(1000, 150 + int(200 * math.log10(max(1, weight) + 1)))


def word_freq(weight):
    """词语频度：压缩到 300~9500，保留开源词库内部的词频排序关系"""
    return min(9500, 300 + int(500 * math.log10(max(1, weight) + 1)))


def build_zh():
    out = []
    seen = set()

    # 1) 通用规范汉字（带字频）
    for parts in iter_yaml_entries(os.path.join(SRC, "8105.dict.yaml")):
        if len(parts) < 2:
            continue
        word, py = parts[0], parts[1].replace(" ", "'")
        if len(word) != 1:
            continue
        w = None
        if len(parts) >= 3:
            try:
                w = int(parts[2])
            except ValueError:
                w = None
        key = (word, py)
        if key in seen:
            continue
        seen.add(key)
        out.append((word, py, char_freq(w)))

    # 2) 大字库单字（补齐生僻字，低频）
    for parts in iter_yaml_entries(os.path.join(SRC, "41448.dict.yaml")):
        if len(parts) < 2:
            continue
        word, py = parts[0], parts[1].replace(" ", "'")
        if len(word) != 1:
            continue
        key = (word, py)
        if key in seen:
            continue
        seen.add(key)
        out.append((word, py, char_freq(None)))

    char_count = len(out)

    # 3) 词语：按词频从高到低保留前 MAX_WORDS 条
    words = []
    with io.open(os.path.join(SRC, "base.dict.yaml"), encoding="utf-8") as f:
        started = False
        for line in f:
            line = line.rstrip("\n")
            if not started:
                if line.strip() == "...":
                    started = True
                continue
            if not line or line.startswith("#"):
                continue
            parts = line.split("\t")
            if len(parts) < 3:
                continue
            word, py = parts[0], parts[1].replace(" ", "'")
            if len(word) < 2 or len(word) > 8:
                continue
            if not all("\u4e00" <= ch <= "\u9fff" for ch in word):
                continue
            if not py or py.count("'") + 1 != len(word):
                continue
            try:
                w = int(parts[2])
            except ValueError:
                continue
            if w < 2:
                continue
            words.append((w, word, py))

    words.sort(key=lambda t: -t[0])
    kept = 0
    for w, word, py in words:
        key = (word, py)
        if key in seen:
            continue
        seen.add(key)
        out.append((word, py, word_freq(w)))
        kept += 1
        if kept >= MAX_WORDS:
            break

    os.makedirs(OUT_DIR, exist_ok=True)
    path = os.path.join(OUT_DIR, "zh_dict.gz")
    with gzip.open(path, "wb", compresslevel=9) as g:
        for word, py, freq in out:
            g.write(("%s\t%s\t%d\n" % (word, py, freq)).encode("utf-8"))
    print("zh: chars=%d words=%d total=%d bytes=%d"
          % (char_count, kept, len(out), os.path.getsize(path)))


def build_en():
    out = []
    seen = set()
    src = os.path.join(SRC, "en_50k.txt")
    with io.open(src, encoding="utf-8") as f:
        for line in f:
            parts = line.split()
            if len(parts) != 2:
                continue
            w = parts[0].lower()
            if not w or len(w) > 15:
                continue
            if not all("a" <= ch <= "z" for ch in w):
                continue
            try:
                c = int(parts[1])
            except ValueError:
                continue
            if w in seen:
                continue
            seen.add(w)
            freq = min(4900, 200 + int(300 * math.log10(c + 1)))
            out.append((w, freq))
            if len(out) >= MAX_EN_WORDS:
                break

    path = os.path.join(OUT_DIR, "en_dict.gz")
    with gzip.open(path, "wb", compresslevel=9) as g:
        for w, freq in out:
            g.write(("%s\t%d\n" % (w, freq)).encode("utf-8"))
    print("en: words=%d bytes=%d" % (len(out), os.path.getsize(path)))


if __name__ == "__main__":
    build_zh()
    build_en()