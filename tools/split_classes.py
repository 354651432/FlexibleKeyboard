# -*- coding: utf-8 -*-
"""把 ImeModel.java / ImeViews.java 按顶层类再拆成独立源文件（避免 auxiliaryclass 警告）"""
import io
import os
import re

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
SRC = os.path.join(ROOT, "app", "src", "main", "java", "com", "ai", "flexibleKeyboard")


def split(path, keep_doc):
    text = io.open(path, encoding="utf-8").read()
    lines = text.splitlines()
    # 头部 = 到第一个 "final class " 之前
    head_end = next(i for i, ln in enumerate(lines) if ln.startswith("final class "))
    header = "\n".join(lines[:head_end])
    body = lines[head_end:]
    chunks = []
    cur = []
    for ln in body:
        if ln.startswith("final class ") and cur:
            chunks.append(cur)
            cur = [ln]
        else:
            if not (not cur and ln.strip() == ""):
                cur.append(ln)
    if cur:
        chunks.append(cur)
    out = []
    for ch in chunks:
        name = re.match(r"final class (\w+)", ch[0]).group(1)
        content = header.rstrip("\n") + "\n\n" + "\n".join(ch).rstrip("\n") + "\n"
        fp = os.path.join(SRC, name + ".java")
        io.open(fp, "w", encoding="utf-8", newline="\n").write(content)
        out.append((name, fp))
    os.remove(path)
    return out


MODEL_HDR_NOTE = "/** 候选词/词库条目模型 */\n"
print(split(os.path.join(SRC, "ImeModel.java"), MODEL_HDR_NOTE))
print(split(os.path.join(SRC, "ImeViews.java"), ""))