# -*- coding: utf-8 -*-
import io
import sys

path = sys.argv[1]
lo, hi = int(sys.argv[2]), int(sys.argv[3])
src = io.open(path, encoding="utf-8").read()
depth = 0
line = 1
i = 0
in_s = None
in_line_c = False
in_block_c = False
while i < len(src):
    c = src[i]
    nxt = src[i + 1] if i + 1 < len(src) else ""
    if c == "\n":
        if lo <= line <= hi:
            print("%4d |%2d| %s" % (line, depth, src_line))
        line += 1
        in_line_c = False
        src_line = ""
        i += 1
        continue
    if lo <= line <= hi:
        src_line = (src_line if "src_line" in dir() else "") + c
    if in_line_c:
        pass
    elif in_block_c:
        if c == "*" and nxt == "/":
            in_block_c = False
            i += 1
    elif in_s:
        if c == "\\":
            i += 1
        elif c == in_s:
            in_s = None
    elif c == "/" and nxt == "/":
        in_line_c = True
    elif c == "/" and nxt == "*":
        in_block_c = True
        i += 1
    elif c in "\"'":
        in_s = c
    elif c == "{":
        depth += 1
    elif c == "}":
        depth -= 1
    i += 1
print("%4d |%2d| %s" % (line, depth, src_line if "src_line" in dir() else ""))