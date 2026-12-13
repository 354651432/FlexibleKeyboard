# 词库说明（DICTIONARY.md）

FlexibleKeyboard 的**代码里不包含任何词条**。所有词条都在 `app/src/main/res/raw/` 下的独立数据文件中，
APK 启动时由 `ImeEngine` 用 `GZIPInputStream` 读取。要换词库，只替换这些文件（或重跑生成脚本）即可，不需要改 Java 代码。

## 1. 数据文件格式

| 文件 | 格式（UTF-8，TAB 分列） | 当前规模 |
| --- | --- | --- |
| `zh_dict.gz` | `词<TAB>拼'音<TAB>频度`，多字词音节用 `'` 分隔，须与字数相等 | 126,273 行 / 约 1.07 MB |
| `sogou_dict.gz` | 同上（搜狗社区词库） | 350,000 行 / 约 4.5 MB |
| `wiki_names.gz` | 同上（维基百科条目名裁剪出的专有名词） | 519,405 行 / 约 3.7 MB |
| `en_dict.gz` | `word<TAB>频度`，全小写，**已按真实词表过滤** | 36,905 词 / 约 180 KB |
| `next_suggest.gz` | `上文词<TAB>联想1|联想2|...` | 15 组 |
| `files/user_dict.tsv.gz`（运行时生成） | 同 `zh_dict.gz`，用户导入的搜狗词库 | 视导入内容 |

频度只用于同音/同前缀排序，量级 100~9500 即可；单字约 120~1000，词语约 300~9500。

## 2. 内置词库来源

由 `tools/build_dict.py` 从以下开源数据生成（原始文件在 `tools/dictsrc/`，不入包）：

| 来源 | 用途 | 许可 |
| --- | --- | --- |
| [iDvel/rime-ice](https://github.com/iDvel/rime-ice) `cn_dicts/8105.dict.yaml` | 常用汉字（带字频） | GPL-3.0 |
| 同上 `cn_dicts/41448.dict.yaml` | 生僻字补充 | GPL-3.0 |
| 同上 `cn_dicts/base.dict.yaml` | 词语（按词频取前 80,000 条） | GPL-3.0 |
| 同上 `cn_dicts/others.dict.yaml` | 口语/多音容错词（可按需并入） | GPL-3.0 |
| [hermitdave/FrequencyWords](https://github.com/hermitdave/FrequencyWords) `en_50k.txt` | 英文词频 | MIT |
| [dwyl/english-words](https://github.com/dwyl/english-words) `words_alpha.txt` | 英文白名单（过滤掉字幕词频表里的碎片/人名，如 `ther`） | MIT |

> `en_50k.txt` 是字幕词频表，里面混着大量不是单词的碎片和人名（`ther`/`ter`/`hannah`/`marcus`…），
> 直接入包会让补全候选出现「敲的不是词却当成词」。所以用 `tools/filter_en_words.py` 以 `words_alpha.txt`
> 做白名单二次过滤：46,684 → 36,905 词（丢掉的 9,779 条里绝大多数是专名和字幕碎片）。
> 代价是个别口语缩写（`hmm`/`kinda`/`outta`/`nothin`）和小众网络词会被一起丢掉——宁可少，不要假。

> 因为随包分发的是 GPL-3.0 词库，**对外发布 APK 时需同时提供源码或书面声明**（GPL-3.0 的传染性要求）。
> 若需闭源商用，请把 `build_dict.py` 的来源换成 CC-BY / MIT / 自建词库后重新生成。

重新生成：

```powershell
python tools\build_dict.py        # 生成 zh_dict.gz / en_dict.gz
python tools\filter_en_words.py   # en_dict.gz 白名单过滤（剔除 ther 这类非单词）
python tools\verify_dict.py       # 校验：bad=0 且探针词命中
python tools\build_next.py        # 生成 next_suggest.gz
```

> 重跑 `build_dict.py` 会把 `en_dict.gz` 覆盖回未过滤版本，记得紧接着跑一次 `filter_en_words.py`。

`tools/dictsrc/` 内文件从 jsDelivr 镜像下载（GitHub raw 直连在本机不可用）：

```
https://fastly.jsdelivr.net/gh/iDvel/rime-ice@main/cn_dicts/base.dict.yaml
https://fastly.jsdelivr.net/gh/hermitdave/FrequencyWords@master/content/2018/en/en_50k.txt
```

## 3. 关于「搜狗词库」——能用的和不能用的

**不能**：搜狗官方细胞词库 `.scel` 是专有二进制格式，官方未给出再分发授权，**不能内置进 APK 分发**。
（`rime-ice` 里的 `double_pinyin_sogou.schema.yaml` 只是「搜狗双拼键位方案」，不是词库；
`cn_dicts/tencent.dict.yaml` 是腾讯词向量、且不带拼音，无法直接使用。）

**能**：本版已实现 `.scel` 导入 —— 你自己下载的搜狗词库可以合法地导入到手机本地使用：

1. 打开 FlexibleKeyboard → 「词库」卡片 → **导入搜狗词库 (.scel)**
2. 选择手机里的 `.scel` 文件（可先在 `pinyin.sogou.com/dict/` 下载任意细胞词库）
3. 解析后写入应用私有目录 `files/user_dict.tsv.gz`，重启输入法后与新词条合并生效

实现见 `ScelImporter.java`，格式依据（小端、UTF-16LE）：

- `0x130` 词库名 / `0x338` 类型 / `0x540` 说明 / `0xD40` 示例（均为定长 UTF-16 区段）
- `0x1540` 固定头 `0x9D010000`，其后为拼音表 `(index:u16, byteLen:u16, str)` 列表，至 `0x2628`
- `0x2628` 起为词条表：`{ 同音词数:u16, 拼音字节数:u16, 拼音索引:u16×n, 词条×m }`，
  单词条为 `{ 词长:u16, 词, 附加信息长度:u16, 附加信息 }`

已验证：`tools/make_test_scel.py` 合成样本经 `tools/sceltest` 的 JVM 用例解析，词与拼音均正确还原。

**也能**：导入 [StuPeter/Sougou_dict_spider](https://github.com/StuPeter/Sougou_dict_spider) 爬取合并出的文本词库。

该仓库本身只是爬虫（MIT），不含词库数据，需要你自己跑一遍产出词条：

```powershell
git clone https://github.com/StuPeter/Sougou_dict_spider
pip install -r Sougou_dict_spider\requirements.txt
python Sougou_dict_spider\main.py        # 改好 main.py 里的 SavePath / txtSavePath 再跑，下载 + scel2txt
python Sougou_dict_spider\Mergetxt.py    # 把分类目录合并成一个 txt
```

产物每行形如 `'ni'hao 你好`（`Scel2Txt.py` 的 `py + " " + word`）。把它拷进手机，在
「词库」卡片 → **导入词库 (.scel / .txt)** 里选中即可，解析后写入 `files/user_dict.tsv.gz`。

解析实现见 `ScelImporter.importAny()`：

- 自动识别二进制 `.scel`（`0x1540` 处 `0x9D 0x01` 魔数）与文本词库，二选一解析
- 文本格式兼容：拼音在前/词在前、空格/制表符/逗号分隔、`#` 注释、UTF-8（含 BOM）与 GBK
- `ü` 统一按 `v` 归一（`lü` → `lv`），并只收「音节数 == 字数」的词条，与内置词库约束一致

JVM 用例：`tools/dpstest/com/ai/flexibleKeyboard/TxtDictTest.java`（`parseTxt` 过滤与归一）。

## 4. 内置搜狗社区词库（sogou_dict.gz）

来源：`https://github.com/zispace/ciku-ime-sogou`（搜狗词库 txt 集合，1.28 万个文件、约 306 MB）。
本工程只取其中 38 个「官方推荐 / 大全 / 词汇 / 常用 / 综合 / 专业 / 术语」类词库（约 45 MB），转换、去重、
按频度截取前 35 万条后打成 `app/src/main/res/raw/sogou_dict.gz`（约 4.5 MB），随 APK 分发，运行时由
`ImeEngine.loadSogouDictFile()` 载入（与 `zh_dict.gz` 同一套解析，起步时在后台线程加载）。

转换脚本：`tools/build_ciku.py`

- `tools/ciku_tree.json`：仓库文件清单（GitHub Trees API 抓取一次即可）
- 下载走 jsDelivr（`gcore.jsdelivr.net`）镜像，多线程，断点续传（已下过的文件跳过）
- 原始行格式 `词 <TAB> 拼音(空格分隔) <TAB> 序号`，脚本转为 `词 <TAB> 拼'音 <TAB> 频度`
- 只保留 `音节数 == 字数`、纯汉字、2~8 字的词条；`ü` 统一写作 `v`

校验：`python tools/verify_sogou.py`（输出行数、坏行数、音节数、字长分布）。

## 4b. 百科专名词库（wiki_names.gz）

原因：`zh_dict` + `sogou_dict` 都没有收录人名/专有名词，「祖冲之」「张居正」这种词根本查不到，
而整句拼装（Viterbi）每个音节只取 6 个高频单字，「祖」排不进前列，于是怎么打都出不来。

来源：[中文维基百科](https://dumps.wikimedia.org/zhwiki/latest/) 条目名 dump
`zhwiki-latest-all-titles-in-ns0.gz`（CC BY-SA 4.0）。只取标题里 2~6 个纯汉字的条目：

1. `python tools\build_wiki_dict.py` —— 下载后的 dump 放在 `tools/dictsrc/zhwiki_titles.gz`，
   过滤掉分类:/模板:/文件: 等内部页面和带括号的消歧义标题，用 `pypinyin` 逐字注音，产出中间文件
   `tools/dictsrc/wiki_dict_full.gz`（158 万条 / 14 MB，不入包）
2. `python tools\trim_wiki_dict.py` —— 裁剪成能进手机的规模：2 字条目全留，3~4 字条目要求首字是百家姓
   （复姓整串匹配），得到 `app/src/main/res/raw/wiki_names.gz`（51.9 万条 / 3.7 MB）

频度统一写 900，低于 `zh_dict` 的常用字词，所以不会把日常用词顶掉；`ImeEngine.loadWikiNamesFile()`
在后台线程里跟其他词库一起载入（实测 zh_dict 0.30s + sogou 0.99s + wiki 1.18s ≈ 2.9s，一次性）。

## 5. 相关文件

- `tools/build_ciku.py` 搜狗社区词库下载 + 转换（生成 sogou_dict.gz）
- `tools/build_wiki_dict.py` 维基百科条目名 → 全量专名词库（中间产物）
- `tools/trim_wiki_dict.py` 全量专名词库裁剪 → `wiki_names.gz`
- `tools/verify_sogou.py` 搜狗词库校验
- `tools/sogou_dl.py` 直连搜狗官网的并发 .scel 爬虫（备用方案，受站点限速影响较慢）
- `tools/build_dict.py` 词库生成（中文/英文）
- `tools/verify_dict.py` 词库校验
- `tools/build_next.py` 联想词生成
- `tools/make_test_scel.py` + `tools/sceltest/` .scel 解析用例
- `tools/refactor_split.py`、`tools/split_classes.py`、`tools/fix_imports.py` 单文件拆分辅助脚本（一次性使用）