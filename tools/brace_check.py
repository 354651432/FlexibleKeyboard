# -*- coding: utf-8 -*-
"""粗略花括号配平检查（跳过字符串与注释）"""
import io
import sys


def depth_report(path):
    src = io.open(path, encoding="utf-8").read()
    depth = 0
    i = 0
    line = 1
    in_s = None
    in_line_c = False
    in_block_c = False
    prev = ""
    out = []
    while i < len(src):
        c = src[i]
        nxt = src[i + 1] if i + 1 < len(src) else ""
        if c == "\n":
            line += 1
            in_line_c = False
        elif in_line_c:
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
            if depth < 0:
                out.append("negative at line %d" % line)
                depth = 0
        prev = c
        i += 1
    out.append("final depth %d" % depth)
    # 顶层成员起始行（depth 从 0->1 处）
    return "\n".join(out)


for p in sys.argv[1:]:
    print(p, depth_report(p))