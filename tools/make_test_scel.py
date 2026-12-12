# -*- coding: utf-8 -*-
"""构造一个最小可用的 .scel 样本，用于验证 ScelImporter.parse 的偏移与字段解析"""
import os
import struct

OUT = os.path.join(os.path.dirname(os.path.abspath(__file__)), "test_sample.scel")

buf = bytearray(b"\x00" * 0x2628)


def w16(pos, v):
    struct.pack_into("<H", buf, pos, v)


# 0x130 名称
name = "测试词库"
for i, ch in enumerate(name):
    w16(0x130 + i * 2, ord(ch))

# 拼音表：0x1540 固定头 0x9D010000，随后 (index, len, str)
struct.pack_into("<I", buf, 0x1540, 0x0000019D)
pinyins = ["ni", "hao", "shi", "jie"]
pos = 0x1544
for idx, py in enumerate(pinyins):
    w16(pos, idx)
    w16(pos + 2, len(py) * 2)
    for i, ch in enumerate(py):
        w16(pos + 4 + i * 2, ord(ch))
    pos += 4 + len(py) * 2

assert pos <= 0x2628, hex(pos)

# 词条表
body = bytearray()


def emit_group(word_pinyin_pairs, py_index):
    """一组同音词"""
    g = bytearray()
    struct.pack_into("<H", g, 0, len(word_pinyin_pairs)) if False else None
    g += struct.pack("<H", len(word_pinyin_pairs))          # 同音词数
    g += struct.pack("<H", len(py_index) * 2)               # 拼音字节数
    for i in py_index:
        g += struct.pack("<H", i)
    for word in word_pinyin_pairs:
        g += struct.pack("<H", len(word) * 2)
        for ch in word:
            g += struct.pack("<H", ord(ch))
        g += struct.pack("<H", 10)                          # 附加信息长度
        g += struct.pack("<I", 1) + b"\x00" * 6
    return g


body += emit_group(["你好"], [0, 1])
body += emit_group(["世界", "视界"], [2, 3])
buf += body

with open(OUT, "wb") as f:
    f.write(buf)
print("sample:", OUT, len(buf), "bytes")