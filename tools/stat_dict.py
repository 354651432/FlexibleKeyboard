# -*- coding: utf-8 -*-
"""快速统计词库源文件（行数、条目数、样例）"""
import io
import os
import sys

SRC = os.path.join(os.path.dirname(os.path.dirname(os.path.abspath(__file__))), "tools", "dictsrc")

for name in sys.argv[1:]:
    p = os.path.join(SRC, name)
    total = 0
    started = False
    samples = []
    mx = 0
    with io.open(p, encoding="utf-8", errors="replace") as f:
        for line in f:
            if not started:
                if line.strip() == "...":
                    started = True
                continue
            line = line.rstrip("\n")
            if not line or line.startswith("#"):
                continue
            parts = line.split("\t")
            if len(parts) < 2:
                continue
            total += 1
            if len(parts) >= 3:
                try:
                    mx = max(mx, int(parts[2]))
                except ValueError:
                    pass
            if len(samples) < 3:
                samples.append(parts)
    print("%s: entries=%d max_weight=%d samples=%s" % (name, total, mx, samples))