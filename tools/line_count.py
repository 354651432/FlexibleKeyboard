# -*- coding: utf-8 -*-
"""统计各源文件行数"""
import io
import os

D = os.path.join(os.path.dirname(os.path.dirname(os.path.abspath(__file__))),
                 "app", "src", "main", "java", "com", "ai", "flexibleKeyboard")
total = 0
for f in sorted(os.listdir(D)):
    if f.endswith(".java"):
        n = sum(1 for _ in io.open(os.path.join(D, f), encoding="utf-8"))
        total += n
        print("%-32s %5d" % (f, n))
print("TOTAL %d" % total)