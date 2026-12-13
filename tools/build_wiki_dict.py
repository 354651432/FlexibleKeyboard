# -*- coding: utf-8 -*-
"""从中文维基百科全部条目名生成 IME 专有名词/百科词库。

输入：tools/dictsrc/zhwiki_titles.gz（zhwiki-latest-all-titles-in-ns0.gz）
输出：app/src/main/res/raw/wiki_dict.gz   词<TAB>拼'音<TAB>频度

只保留 2-6 个汉字组成的纯汉字标题（人名、地名、术语、作品名等），
把维基的内部页面（分类:/模板:/文件: 等）与带括号注释的消歧义标题全部丢掉。
频度统一给 900，低于 zh_dict 的常用字/词，保证不会压过日常用词。
"""
import gzip
import os
import sys

from pypinyin import lazy_pinyin

HERE = os.path.dirname(os.path.abspath(__file__))
ROOT = os.path.dirname(HERE)
SRC = os.path.join(HERE, 'dictsrc', 'zhwiki_titles.gz')
OUT = os.path.join(ROOT, 'app', 'src', 'main', 'res', 'raw', 'wiki_dict.gz')

SKIP_PREFIX = ('分类:', '模板:', '文件:', '图像:', '维基百科:', '帮助:', '主题:',
               '门户:', '讨论:', '用户:', '草稿:', '模块:', 'MediaWiki:', '特殊:',
               '媒体:', '条目:', 'Category:', 'Template:', 'File:', 'Wikipedia:')
BAD_CHARS = set('()（）[]【】{}<>《》「」『』、，。：:；;,./\\|·—–-_#*~`@!?！？\'"“”‘’％%+=&$^')

FREQ = 900
MIN_LEN = 2
MAX_LEN = 6


def is_hanzi(ch):
    return '\u4e00' <= ch <= '\u9fff'


def clean(title):
    t = title.strip().replace('_', ' ')
    if not t or len(t) < MIN_LEN or len(t) > MAX_LEN:
        return None
    if t.startswith(SKIP_PREFIX):
        return None
    for ch in t:
        if ch in BAD_CHARS or not is_hanzi(ch):
            return None
    return t


def main():
    if not os.path.exists(SRC):
        print('缺少输入文件: %s' % SRC)
        return 1
    seen = {}
    total = 0
    with gzip.open(SRC, 'rt', encoding='utf-8', errors='replace') as f:
        for line in f:
            total += 1
            w = clean(line)
            if w and w not in seen:
                seen[w] = None
            if total % 200000 == 0:
                print('扫描 %d 行，候选 %d 条' % (total, len(seen)), flush=True)
    print('总行 %d，纯汉字标题去重后 %d 条' % (total, len(seen)), flush=True)

    out_lines = []
    for i, w in enumerate(seen):
        py = lazy_pinyin(w)
        if len(py) != len(w):
            continue
        out_lines.append('%s\t%s\t%d' % (w, "'".join(py), FREQ))
        if (i + 1) % 200000 == 0:
            print('转换拼音 %d / %d' % (i + 1, len(seen)), flush=True)

    out_lines.sort()
    with gzip.open(OUT, 'wt', encoding='utf-8', compresslevel=9) as f:
        f.write('\n'.join(out_lines))
        f.write('\n')
    print('写出 %s，词条 %d，文件 %.2f MB' % (
        OUT, len(out_lines), os.path.getsize(OUT) / 1024.0 / 1024.0), flush=True)
    return 0


if __name__ == '__main__':
    sys.exit(main())