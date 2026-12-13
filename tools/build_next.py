# -*- coding: utf-8 -*-
"""从源码中的 addNextGroup 调用生成 res/raw/next_suggest.gz（联想词独立数据文件）"""
import gzip
import io
import os
import re

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
SRC = os.path.join(ROOT, "app", "src", "main", "java", "com", "ai", "flexibleKeyboard", "FlexibleKeyboardInputMethodService.java")
OUT = os.path.join(ROOT, "app", "src", "main", "res", "raw", "next_suggest.gz")

lines = io.open(SRC, encoding="utf-8").read().splitlines()
txt = "\n".join(lines)
pairs = re.findall(r'addNextGroup\("([^"]+)",([^;]*)\);', txt)
rows = []
for key, rest in pairs:
    items = re.findall(r'"([^"]+)"', rest)
    rows.append(key + "\t" + "|".join(items))
data = ("\n".join(rows) + "\n").encode("utf-8")
os.makedirs(os.path.dirname(OUT), exist_ok=True)
with gzip.open(OUT, "wb", compresslevel=9) as f:
    f.write(data)
print(len(rows), "rows", os.path.getsize(OUT), "bytes")
print(data.decode("utf-8"))