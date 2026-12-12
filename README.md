# FlexibleKeyboard

Android 原生输入法：**微软双拼**中文整句输入 + 英文前缀提示，无第三方依赖（Java 8，minSdk 24）。

## 工程结构

```
app/src/main/java/com/ai/flexibleKeyboard/
  SogouImeService.java          输入法服务本体：生命周期、物理/蓝牙键盘事件、上屏与翻页、UI 组装
  ImeEngine.java                双拼解码（声母/韵母表、半音节、Viterbi 整句）+ 候选排序 + 词库文件加载
  Candidate.java                候选词模型
  WordEntry.java                多字词条目
  CharEntry.java                单字条目
  EnEntry.java                  英文词条目
  ImeTheme.java                 配色与尺寸常量（状态栏 20% 宽、候选窗 2 倍宽等），dp/sp 工具
  StatusCandidateBarView.java   顶部状态栏 + 候选条（含 ⇄ 切换系统输入法）
  CursorCandidatePopupView.java 光标跟随候选窗
  ExpandedCandidateView.java    展开候选网格
  SoftKeyboardView.java         自绘软键盘（第 2 行 l 后为专用 ing 键）
  ScelImporter.java             搜狗细胞词库 .scel 导入（本地解析，不随包分发）
  PickHistoryDb.java            候选词调频记录（SQLite: files/picks.db）
  MainActivity.java             桌面入口：启用/切换输入法、输入测试、词库导入、键位表

app/src/main/res/raw/
  zh_dict.gz                    中文基础词库（词 / 拼音 / 频度）
  sogou_dict.gz                 内置搜狗社区词库（zispace/ciku-ime-sogou 转换，35 万条）
  en_dict.gz                    英文词库（词 / 频度）
  next_suggest.gz               下一词联想
```

## 状态栏与候选

- 状态栏只保留状态本身（声母/韵母 → ⌨ 键盘状态图标 → 双拼/全拼 → 中/EN → ↹ 补全开关 → 。→ 😀 → 🌐）并整体靠右对齐，不再有底部候选行与分隔线；
- 英文模式下不显示「双拼 / 全拼」（英文没有拼音方案），该位置改为「补全」开关药丸；
- 键盘状态用 ⌨ 图标表示（软键盘显示中为绿色，收起到蓝牙键盘为灰色），字号比普通药丸更大，点一下切换软键盘显隐；
- 候选词统一在光标跟随候选窗里出现；只有在候选窗无法显示时，底部候选行才作为保底临时出现；
- 长按「中」打开设置页，长按「⌨」也打开设置页。

## 中文方案：微软双拼 / 全拼

- 状态栏「双拼 / 全拼」药丸一点即切，选择写入 `SharedPreferences`（`full_pinyin_v1`），下次唤出仍然生效；
- 两种方案共用同一套词库、整句 Viterbi、SQLite 调频；
- 全拼按音节切分（支持 `ni'hao` 显式分隔），尾部半截按声母提示未完成音节（如 `nih` → 你/尼…，`ni'h` → 你好）；
- 全拼下软键盘不画声母/韵母提示，空格键标注「全拼 (空格)」。

## 英文模式：补全开关

- 状态栏在英文模式下显示补全开关图标 `⇥`（绿色=开，灰色=关），点一下切换，写入 `SharedPreferences`（`en_completion_v1`）；也可以用 `Ctrl + .` 切换；
- **开**：英文空格 = 上屏当前高亮的候选（默认第 1 条，通常就是你在敲的词，`me` + 空格 → `me`），想补成更长的词用 `Tab`；候选窗显示前缀补全列表；
- **关**：英文就是纯打字，空格只补一个空格（`helo` + 空格 → `helo `），不弹候选窗；需要原串 + 空格时仍可用 `Ctrl+空格`。

## 候选词动态调频（SQLite）

每次上屏都会记录 `(双拼编码 → 词, 次数, 最近时间, 上次位次)` 到 `files/picks.db`，排序规则参考搜狗：

1. 同一编码下**最近一次上屏的词直接置顶**（记忆上屏，14 天内有效）；
2. 累计上屏次数越多加权越高（上限 4000，避免老词永久霸榜）；
3. 近 7 天用过的词额外加权，越近越高；
4. 其余候选保持原词频顺序（稳定排序，不会打乱词典次序）。

## 键位提示随输入位次切换

键盘右上角的小提示随编码长度动态切换：编码长度为**偶数**（第 1、3、5… 次按键）显示**声母**（含 `v=zh`、`o=零声母`），长度为**奇数**（第 2、4、6… 次）显示**韵母**（`iu/ia/ua/üe/uai/ü/…`）。

词库格式、来源与许可见 [DICTIONARY.md](DICTIONARY.md)。**代码内不含任何词条**，换词库只需替换 raw 文件。

## 构建

```powershell
powershell -ExecutionPolicy Bypass -File build_apk.ps1
```

输出 `app/build/app-debug.apk`（aapt2 → javac（编译 `app/src/main/java` 下全部源文件）→ d8 → zipalign → apksigner 自签名）。

## 操作

| 操作 | 说明 |
| --- | --- |
| Shift + Space | 中 / 英切换 |
| 状态栏「双拼 / 全拼」 | 中文方案切换（微软双拼 ↔ 全拼，会被记住）；英文模式下该位置换成「补全」开关 |
| 状态栏 `⇥` | 英文模式补全开关（开：空格/Tab 补全；关：空格就是空格） |
| Tab | 补全光标当前选中的候选 |
| 1 ~ 9 | 选择当前页候选（tab 形态作用于当前高亮行） |
| 方向键 | 有候选时 ↑↓ 换行、←→ 换列；没有候选（含英文关闭补全的纯打字）时移动光标，按住 Shift 就是扩展选区 |
| - / = | 同 ↑ / ↓：上一行 / 下一行（第一行按 ↑ 收回 bar） |
| Enter | 上屏当前选中候选；没有候选时原串上屏 |
| Ctrl + . | 中文：中英标点切换；英文：补全开关（同状态栏「补全」药丸） |
| Ctrl + , | 打开表情窗口 |
| Ctrl + Space | 结束补全：原串上屏并追加一个空格 |
| Ctrl + 删除 / Ctrl + Backspace | 按词删：有编码时先整段丢弃编码（不留半截拼音、候选同时清空），没有编码时中文删掉刚上屏的整词、英文删到上一个空格 |
| Space | 中文上屏当前选中候选；英文在「补全」开启时上屏当前高亮的候选（默认第 1 条，通常就是刚敲的词，`me` + 空格 → `me`），关闭时只输入空格 |
| Tab | 英文补全到更长的词（跳过原串回显，`helo` + Tab → `heloise`） |
| Esc | 清空编码 / 收起候选面板 |
| `( [ { ' " < >` | IDE 行为：自动补右半边并停在中间；下一个字符已经是右半边时只挪光标，不重复插入。英文用 ASCII `()` `[]` `{}` `''` `""`；中文+全角标点用 `（）` `【】` `“”` `‘’` `《》` |
| 状态栏 🌐 | 调起系统输入法选择器（长按 = 软键盘显隐） |

## 双拼键位（严格微软双拼）

| 键 | 韵母 | 键 | 韵母 |
| --- | --- | --- | --- |
| Q | iu | A | a |
| W | ia / ua | S | ong / iong |
| E | e | D | iang / uang |
| R | uan / er / üan | F | en |
| T | üe | G | eng |
| Y | uai / ü | H | ang |
| U | u（声母 sh） | J | an |
| I | i（声母 ch） | K | ao |
| O | o / uo（零声母） | L | ai |
| P | un / ün | ; | ing |
| Z | ei | V | ui（声母 zh） |
| X | ie | B | ou |
| C | iao | N | in |
| M | ian | | |

- **零声母**一律 `O + 韵母键`：安=OJ、爱=OL、应=O;、雨=OY、月=OT、云=OP
- **ing 只在 `;` 键**（软键盘 L 右侧的专用 ing 键等价于 `;`）；`y` 键是 uai / ü，不产生 ing
- `ü` 在 `y` 键：`nv`/`lv` 打 n+y / l+y，`ju/jue/juan/jun` 打 j+y / j+t / j+r / j+p

## 词库导入

「词库」卡片支持两种文件：`.scel` 细胞词库，或
[Sougou_dict_spider](https://github.com/StuPeter/Sougou_dict_spider) 爬虫合并出的 `.txt`（每行 `'ni'hao 你好`）。
详见 [DICTIONARY.md](DICTIONARY.md)。