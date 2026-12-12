#!/usr/bin/env python
# -*- coding: utf-8 -*-
"""并发抓取搜狗输入法词库（.scel）。

站点结构（与 Sougou_dict_spider 一致，但改为并发、无 5s 睡眠）：
  大类 https://pinyin.sogou.com/dict/cate/index/{cid}
    -> 小类链接（div.cate_no_child / cate_has_child 下的 a）
      -> 列表页 {小类url}/default/{n}，每页 10 个词库（div.dict_dl_btn）

用法：
  python tools/sogou_dl.py                # 全量抓取（受 MAX_FILES / MAX_PAGES 限制）
  python tools/sogou_dl.py --probe        # 只打印发现的小类/页数，不下载
"""
import os
import re
import sys
import time
import threading
from concurrent.futures import ThreadPoolExecutor
from urllib.parse import unquote

import requests
from bs4 import BeautifulSoup

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
OUT = os.path.join(ROOT, "tools", "dictsrc", "sogou_scel")
LOG = os.path.join(ROOT, "tools", "sogou_dl.log")

CATEGORIES = [
    ("城市信息", "167"), ("生活百科", "389"), ("自然科学", "1"), ("社会科学", "76"),
    ("医学医药", "132"), ("工程应用", "96"), ("人文科学", "31"), ("艺术设计", "154"),
    ("运动休闲", "367"), ("农林渔畜", "127"), ("电子游戏", "436"), ("娱乐休闲", "403"),
]

MAX_PAGES_PER_SUBCAT = 40      # 每个小类最多翻 40 页（400 个词库），0 表示不限
MAX_FILES = 20000              # 总量上限
WORKERS_LIST = 12
WORKERS_DL = 12

_UA = ("Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 "
       "(KHTML, like Gecko) Chrome/120.0 Safari/537.36")
HEADERS = {"User-Agent": _UA, "Accept-Language": "zh-CN,zh;q=0.9"}
_local = threading.local()
_lock = threading.Lock()
_counters = {"listed": 0, "saved": 0, "skipped": 0, "failed": 0}


def session():
    s = getattr(_local, "s", None)
    if s is None:
        s = requests.Session()
        s.headers.update(HEADERS)
        _local.s = s
    return s


def get(url, tries=3):
    last = None
    for _ in range(tries):
        try:
            r = session().get(url, timeout=20)
            if r.status_code == 200:
                r.encoding = r.apparent_encoding or "utf-8"
                return r
            last = "HTTP %s" % r.status_code
        except Exception as e:  # noqa
            last = str(e)
        time.sleep(0.5)
    log("FAIL get %s (%s)" % (url, last))
    return None


def log(msg):
    line = "[%s] %s" % (time.strftime("%H:%M:%S"), msg)
    with _lock:
        print(line, flush=True)
        with open(LOG, "a", encoding="utf-8") as f:
            f.write(line + "\n")


def safe_name(name):
    name = re.sub(r'[\\/:*?"<>|\r\n\t]+', "-", name).strip()
    return name[:80] or "dict"


def subcats(cid):
    """返回小类 [(名称, url)]"""
    r = get("https://pinyin.sogou.com/dict/cate/index/%s" % cid)
    if r is None:
        return []
    soup = BeautifulSoup(r.text, "html.parser")
    out = []
    seen = set()
    for div in soup.find_all("div", class_=re.compile("cate_(no_child|has_child)")):
        a = div.find("a")
        if not a or not a.get("href"):
            continue
        url = "https://pinyin.sogou.com" + a["href"]
        if url in seen:
            continue
        seen.add(url)
        name = div.get_text().replace("\n", "").strip() or url.rsplit("/", 1)[-1]
        out.append((name, url))
    return out


def max_page(url):
    r = get(url)
    if r is None:
        return 1
    soup = BeautifulSoup(r.text, "html.parser")
    box = soup.find("div", id="dict_page_list")
    if box is None:
        return 1
    nums = [a.get_text(strip=True) for a in box.find_all("a")]
    best = 1
    for t in nums:
        if t.isdigit():
            best = max(best, int(t))
    return best


def page_links(url):
    """列表页 -> [(名称, 下载url)]"""
    r = get(url)
    if r is None:
        return []
    soup = BeautifulSoup(r.text, "html.parser")
    out = []
    for div in soup.find_all("div", class_="dict_dl_btn"):
        a = div.find("a")
        if not a or not a.get("href"):
            continue
        href = a["href"]
        if href.startswith("//"):
            href = "https:" + href
        m = re.search(r'name=(.*)$', href)
        raw = unquote(m.group(1), "utf-8") if m else href.rsplit("/", 1)[-1]
        out.append((safe_name(raw), href))
    return out


def download(item):
    cat, sub, name, url = item
    d = os.path.join(OUT, cat, safe_name(sub))
    path = os.path.join(d, name + ".scel")
    if os.path.exists(path) and os.path.getsize(path) > 512:
        with _lock:
            _counters["skipped"] += 1
        return
    os.makedirs(d, exist_ok=True)
    try:
        r = session().get(url, timeout=30)
        if r.status_code != 200 or len(r.content) < 512:
            raise RuntimeError("HTTP %s / %d bytes" % (r.status_code, len(r.content)))
        tmp = path + ".part"
        with open(tmp, "wb") as f:
            f.write(r.content)
        os.replace(tmp, path)
        with _lock:
            _counters["saved"] += 1
            n = _counters["saved"]
        if n % 50 == 0:
            log("已保存 %d 个 .scel" % n)
    except Exception as e:  # noqa
        with _lock:
            _counters["failed"] += 1
        log("FAIL dl %s (%s)" % (name, e))


def main():
    probe = "--probe" in sys.argv
    os.makedirs(OUT, exist_ok=True)
    log("=== start (probe=%s) ===" % probe)

    jobs = []  # (cat, sub_name, dict_name, url)
    with ThreadPoolExecutor(max_workers=WORKERS_LIST) as pool:
        for cat, cid in CATEGORIES:
            subs = subcats(cid)
            log("大类 %s(%s) 小类 %d 个" % (cat, cid, len(subs)))
            pages_futs = []
            for sub, url in subs:
                pages_futs.append((sub, url, pool.submit(max_page, url)))
            for sub, url, fut in pages_futs:
                try:
                    pages = fut.result()
                except Exception:
                    pages = 1
                if MAX_PAGES_PER_SUBCAT:
                    pages = min(pages, MAX_PAGES_PER_SUBCAT)
                if probe:
                    log("  小类 %-16s %d 页 -> %s" % (sub, pages, url))
                    continue
                page_futs = [pool.submit(page_links, "%s/default/%d" % (url, p))
                             for p in range(1, pages + 1)]
                for pf in page_futs:
                    try:
                        links = pf.result()
                    except Exception:
                        links = []
                    for name, dl in links:
                        if len(jobs) >= MAX_FILES:
                            break
                        jobs.append((cat, sub, name, dl))
                log("  小类 %-16s %d 页, 累计 %d 个词库" % (sub, pages, len(jobs)))
                if len(jobs) >= MAX_FILES:
                    log("达到 MAX_FILES=%d，停止枚举" % MAX_FILES)
                    break
            if len(jobs) >= MAX_FILES:
                break

    if probe:
        log("probe done")
        return

    log("开始下载 %d 个 .scel" % len(jobs))
    with ThreadPoolExecutor(max_workers=WORKERS_DL) as pool:
        list(pool.map(download, jobs))

    log("完成: saved=%d skipped=%d failed=%d" % (
        _counters["saved"], _counters["skipped"], _counters["failed"]))


if __name__ == "__main__":
    main()