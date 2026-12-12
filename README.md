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
  MainActivity.java             桌面入口：启用/切换输入法、输入测试、词库导入、键位表

app/src/main/res/raw/
  zh_dict.gz                    中文词库（词 / 拼音 / 频度）
  en_dict.gz                    英文词库（词 / 频度）
  next_suggest.gz               下一词联想
```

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
| Tab | 补全默认候选（第 1 条） |
| 1 ~ 9 | 选择当前页候选 |
| - / = | 上一页 / 下一页 |
| Enter | 有未上屏编码时原串上屏，否则换行/发送 |
| Ctrl + . | 中英标点切换 |
| Space | 中文上屏第 1 候选；英文上屏当前词 + 空格 |
| Esc | 清空编码 |
| 状态栏 ⇄ | 调起系统输入法选择器 |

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