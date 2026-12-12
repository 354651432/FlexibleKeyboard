# -*- coding: utf-8 -*-
"""校验生成的词库：格式、音节数一致性、常用词覆盖情况与理论加载条数。"""
import gzip
import io
import os

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
ZH = os.path.join(ROOT, "app", "src", "main", "res", "raw", "zh_dict.gz")
EN = os.path.join(ROOT, "app", "src", "main", "res", "raw", "en_dict.gz")

chars = 0
words = 0
bad = 0
keys = set()
samples = {}
probe = ["你好", "世界", "计算机", "输入法", "人工智能", "谢谢", "上海", "我们"]

with gzip.open(ZH, "rb") as g:
    for raw in io.TextIOWrapper(g, encoding="utf-8"):
        line = raw.rstrip("\n")
        parts = line.split("\t")
        if len(parts) != 3:
            bad += 1
            continue
        word, py, freq = parts
        sylls = py.split("'")
        if len(sylls) != len(word):
            bad += 1
            continue
        int(freq)
        if len(word) == 1:
            chars += 1
        else:
            words += 1
            keys.add(py)
        if word in probe and word not in samples:
            samples[word] = (py, freq)

print("zh lines ok: chars=%d words=%d bad=%d distinct_pinyin_keys=%d" % (chars, words, bad, len(keys)))
for w in probe:
    print("  probe", w, samples.get(w))

maxlen = 0
with gzip.open(EN, "rb") as g:
    n = 0
    nonascii = 0
    for raw in io.TextIOWrapper(g, encoding="utf-8"):
        line = raw.rstrip("\n")
        w, f = line.split("\t")
        int(f)
        n += 1
        if not w.isascii():
            nonascii += 1
        maxlen = max(maxlen, len(w))
print("en words=%d nonascii=%d maxlen=%d" % (n, nonascii, maxlen))