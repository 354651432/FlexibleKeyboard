# -*- coding: utf-8 -*-
"""把单文件输入法拆分为多个源文件（一次性重构工具）。

产物：
  ImeModel.java        候选词/词库条目模型
  ImeEngine.java       双拼解码 + 候选生成 + 词库文件加载
  ImeViews.java        展开候选面板 / 光标候选窗 / 状态栏 / 软键盘（4 个顶层包内类）
  MainActivity.java    桌面入口页
  SogouImeService.java 仅保留服务本体（生命周期、按键分发、上屏逻辑、UI 组装）
"""
import io
import os
import re

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
SRC = os.path.join(ROOT, "app", "src", "main", "java", "com", "ai", "flexibleKeyboard")
MAIN = os.path.join(SRC, "SogouImeService.java")

lines = io.open(MAIN, encoding="utf-8").read().splitlines()


def seg(a, b):
    """1-based 闭区间取行"""
    return lines[a - 1:b]


def join(items):
    return "\n".join(items)


def strip_indent(items):
    """去掉一层 4 空格缩进"""
    out = []
    for ln in items:
        out.append(ln[4:] if ln.startswith("    ") else ln)
    return out


# ---------------------------------------------------------------- ImeModel
models = join(strip_indent(seg(1316, 1360)))
models = re.sub(r"private static final class", "final class", models)

io.open(os.path.join(SRC, "ImeModel.java"), "w", encoding="utf-8", newline="\n").write(
    "package com.ai.flexibleKeyboard;\n\n"
    "/** 候选词与词库条目模型（供引擎与各视图共用） */\n"
    + models + "\n")

# --------------------------------------------------------------- ImeEngine
engine_body = join(strip_indent(seg(1370, 2015)))
engine_body = engine_body.replace("private static final class ImeEngine", "final class ImeEngine")
engine_body = engine_body.replace("private static final class SentenceNode", "static final class SentenceNode")

# ensureLoaded 改为完全从词库文件加载
old_ensure = re.search(r"synchronized void ensureLoaded\(\) \{.*?\n        \}", engine_body, re.S).group(0)
new_ensure = '''synchronized void ensureLoaded() {
        if (mLoaded) {
            return;
        }
        loadZhDictFile();
        loadEnDictFile();
        loadNextSuggestionsFile();
        sortDictionaries();
        mLoaded = true;
    }'''
engine_body = engine_body.replace(old_ensure, new_ensure)

LOADERS = r'''
    // =====================================================================
    // 词库加载：全部来自 res/raw 下的独立数据文件，代码内不含任何词条
    //   zh_dict.gz        词<TAB>拼'音<TAB>频度        （单字与词语）
    //   en_dict.gz        word<TAB>频度
    //   next_suggest.gz   上文词<TAB>联想词1|联想词2|...
    // 数据来源见工程根目录 DICTIONARY.md（rime-ice / FrequencyWords）
    // =====================================================================

    private InputStream openRawGz(String resName) {
        if (mAppContext == null) {
            return null;
        }
        try {
            int id = mAppContext.getResources()
                    .getIdentifier(resName, "raw", mAppContext.getPackageName());
            if (id == 0) {
                return null;
            }
            return new GZIPInputStream(new BufferedInputStream(
                    mAppContext.getResources().openRawResource(id), FORMAT_BUFFER), FORMAT_BUFFER);
        } catch (Exception e) {
            return null;
        }
    }

    private BufferedReader openRawReader(String resName) {
        InputStream is = openRawGz(resName);
        if (is == null) {
            return null;
        }
        try {
            return new BufferedReader(new InputStreamReader(is, "UTF-8"), FORMAT_BUFFER);
        } catch (Exception e) {
            return null;
        }
    }

    private void loadZhDictFile() {
        BufferedReader br = openRawReader("zh_dict");
        if (br == null) {
            return;
        }
        try {
            String line;
            while ((line = br.readLine()) != null) {
                int t1 = line.indexOf('\t');
                if (t1 <= 0) {
                    continue;
                }
                int t2 = line.indexOf('\t', t1 + 1);
                if (t2 < 0) {
                    continue;
                }
                int freq;
                try {
                    freq = Integer.parseInt(line.substring(t2 + 1).trim());
                } catch (NumberFormatException e) {
                    continue;
                }
                addDictEntry(line.substring(0, t1), line.substring(t1 + 1, t2), freq);
            }
        } catch (Exception ignored) {
        } finally {
            closeQuietly(br);
        }
    }

    private void addDictEntry(String word, String pinyinJoined, int freq) {
        if (word.isEmpty() || pinyinJoined.isEmpty()) {
            return;
        }
        String[] syllables = pinyinJoined.split("'");
        if (syllables.length != word.length()) {
            return;
        }
        for (String s : syllables) {
            if (!s.isEmpty()) {
                mValidPinyins.add(s);
            }
        }
        if (word.length() == 1) {
            List<CharEntry> list = mPinyinChars.get(pinyinJoined);
            if (list == null) {
                list = new ArrayList<>(8);
                mPinyinChars.put(pinyinJoined, list);
            }
            for (CharEntry ce : list) {
                if (ce.ch.equals(word)) {
                    return;
                }
            }
            list.add(new CharEntry(word, Math.max(1, freq)));
            return;
        }
        WordEntry we = new WordEntry(word, pinyinJoined, Math.max(50, freq));
        List<WordEntry> list = mPinyinWords.get(pinyinJoined);
        if (list == null) {
            list = new ArrayList<>(4);
            mPinyinWords.put(pinyinJoined, list);
        }
        list.add(we);
        List<WordEntry> fList = mFirstSyllableWords.get(syllables[0]);
        if (fList == null) {
            fList = new ArrayList<>(8);
            mFirstSyllableWords.put(syllables[0], fList);
        }
        fList.add(we);
    }

    private void loadEnDictFile() {
        BufferedReader br = openRawReader("en_dict");
        if (br == null) {
            return;
        }
        try {
            String line;
            while ((line = br.readLine()) != null) {
                int tab = line.indexOf('\t');
                if (tab <= 0) {
                    continue;
                }
                String word = line.substring(0, tab);
                if (word.isEmpty() || mEnLookup.containsKey(word)) {
                    continue;
                }
                int freq;
                try {
                    freq = Integer.parseInt(line.substring(tab + 1).trim());
                } catch (NumberFormatException e) {
                    continue;
                }
                EnEntry entry = new EnEntry(word, Math.max(10, freq));
                mEnWords.add(entry);
                mEnLookup.put(word, entry);
            }
        } catch (Exception ignored) {
        } finally {
            closeQuietly(br);
        }
    }

    private void loadNextSuggestionsFile() {
        BufferedReader br = openRawReader("next_suggest");
        if (br == null) {
            return;
        }
        try {
            String line;
            while ((line = br.readLine()) != null) {
                int tab = line.indexOf('\t');
                if (tab <= 0) {
                    continue;
                }
                String key = line.substring(0, tab);
                String[] items = line.substring(tab + 1).split("\\|");
                List<String> list = new ArrayList<>(items.length);
                for (String item : items) {
                    if (!item.isEmpty()) {
                        list.add(item);
                    }
                }
                if (!list.isEmpty()) {
                    mNextSuggestions.put(key, list);
                }
            }
        } catch (Exception ignored) {
        } finally {
            closeQuietly(br);
        }
    }

    private void closeQuietly(BufferedReader br) {
        if (br != null) {
            try {
                br.close();
            } catch (Exception ignored) {
            }
        }
    }
'''

io.open(os.path.join(SRC, "ImeEngine.java"), "w", encoding="utf-8", newline="\n").write(
    "package com.ai.flexibleKeyboard;\n\n"
    "import android.content.Context;\n"
    "import android.text.TextUtils;\n\n"
    "import java.io.BufferedInputStream;\n"
    "import java.io.BufferedReader;\n"
    "import java.io.InputStream;\n"
    "import java.io.InputStreamReader;\n"
    "import java.util.ArrayList;\n"
    "import java.util.Arrays;\n"
    "import java.util.Collections;\n"
    "import java.util.Comparator;\n"
    "import java.util.HashMap;\n"
    "import java.util.HashSet;\n"
    "import java.util.LinkedHashMap;\n"
    "import java.util.List;\n"
    "import java.util.Locale;\n"
    "import java.util.Map;\n"
    "import java.util.Set;\n"
    "import java.util.zip.GZIPInputStream;\n\n"
    "final class ImeEngine {\n\n"
    "    private static final int FORMAT_BUFFER = 1 << 16;\n\n"
    + engine_body + "\n" + LOADERS + "}\n")

# ------------------------------------------------------------------ 视图抽取
VIEW_METHODS = [
    "populateCandidateStrip", "selectCandidate", "getDefaultPromptCandidate",
    "hasPrevPage", "hasNextPage", "prevPage", "nextPage",
    "handleTabCompletion", "resetComposingState", "toggleChineseEnglishMode",
    "togglePunctuationMode", "toggleKeyboardVisibilityMode", "toggleFollowCursorMode",
    "openImeSettingsPage", "showSystemImePicker", "shouldShowSoftKeyboardKeys",
    "handleBackspace", "handleSpaceKey", "handleModeToggleFromShortcut",
    "commitRawComposingDirectly", "appendComposingChar", "commitTextDirect",
    "commitCharWithSmartState", "handleSymbolInput", "handleIngKey",
    "sendDefaultEditorAction", "sendDownUpKeyEvents", "refreshAllBars",
]
VIEW_FIELDS = [
    "mComposing", "mAllCandidates", "mCurrentPageCandidates", "mIsChineseMode",
    "mChinesePunctuation", "mFollowCursorEnabled", "mShowCandidateExpanded",
    "mCursorPopupActive", "mCursorPopup", "mEngine", "mSoftShiftState", "mKeyboardLayoutMode",
]


def qualify(src):
    """把服务成员引用改写为 ime.xxx"""
    for name in VIEW_FIELDS + VIEW_METHODS:
        src = re.sub(r"(?<![\w.$])" + name + r"\b", "ime." + name, src)
    src = re.sub(r"(?<![\w.])SHIFT_(OFF|ONCE|LOCK)\b", r"SogouImeService.SHIFT_\1", src)
    return src


def make_view(start, end, class_name, extends):
    body = join(strip_indent(seg(start, end)))
    body = body.replace("private final class %s extends %s {" % (class_name, extends),
                        "final class %s extends %s {" % (class_name, extends))
    body = body.replace("%s(Context context) {" % class_name,
                        "%s(SogouImeService ime, Context context) {" % class_name)
    # 构造函数内 super(...) 之后注入宿主引用
    body = re.sub(r"(super\(context\);\n)", r"\1        this.ime = ime;\n", body, count=1)
    body = qualify(body)
    header = (
        "final class %s extends %s {\n\n"
        "    private final SogouImeService ime;\n\n"
        "    private int dp(float v) {\n"
        "        return ImeTheme.dp(getContext(), v);\n"
        "    }\n\n"
        "    private float sp(float v) {\n"
        "        return ImeTheme.sp(getContext(), v);\n"
        "    }\n" % (class_name, extends)
    )
    # 去掉原类声明行，保留其余
    idx = body.index("{") + 1
    rest = body[idx:]
    return header + rest + "\n"


views = [
    (2892, 3022, "CursorCandidatePopupView", "LinearLayout"),
    (3029, 3272, "StatusCandidateBarView", "LinearLayout"),
    (3277, 3322, "ExpandedCandidateView", "ScrollView"),
    (3330, 3729, "SoftKeyboardView", "View"),
]

views_src = (
    "package com.ai.flexibleKeyboard;\n\n"
    "import static com.ai.flexibleKeyboard.ImeTheme.*;\n\n"
    "import android.content.Context;\n"
    "import android.graphics.Canvas;\n"
    "import android.graphics.Color;\n"
    "import android.graphics.Paint;\n"
    "import android.graphics.RectF;\n"
    "import android.graphics.Typeface;\n"
    "import android.graphics.drawable.GradientDrawable;\n"
    "import android.os.Handler;\n"
    "import android.os.Looper;\n"
    "import android.text.SpannableString;\n"
    "import android.text.Spanned;\n"
    "import android.text.TextUtils;\n"
    "import android.util.TypedValue;\n"
    "import android.view.Gravity;\n"
    "import android.view.MotionEvent;\n"
    "import android.view.View;\n"
    "import android.view.ViewGroup;\n"
    "import android.widget.FrameLayout;\n"
    "import android.widget.HorizontalScrollView;\n"
    "import android.widget.LinearLayout;\n"
    "import android.widget.ScrollView;\n"
    "import android.widget.TextView;\n\n"
    "/** 输入法各视图：光标候选窗、状态栏、展开候选面板、虚拟软键盘 */\n"
)
for args in views:
    views_src += make_view(*args) + "\n"

io.open(os.path.join(SRC, "ImeViews.java"), "w", encoding="utf-8", newline="\n").write(views_src)

# -------------------------------------------------------------- MainActivity
act = join(strip_indent(seg(3756, 4040)))
act = act.replace("public static final class MainActivity extends Activity {",
                  "public class MainActivity extends Activity {")
io.open(os.path.join(SRC, "MainActivity.java"), "w", encoding="utf-8", newline="\n").write(
    "package com.ai.flexibleKeyboard;\n\n"
    "import static com.ai.flexibleKeyboard.ImeTheme.*;\n\n"
    "import android.app.Activity;\n"
    "import android.content.ComponentName;\n"
    "import android.content.Context;\n"
    "import android.content.Intent;\n"
    "import android.graphics.Color;\n"
    "import android.graphics.Typeface;\n"
    "import android.graphics.drawable.GradientDrawable;\n"
    "import android.net.Uri;\n"
    "import android.os.Bundle;\n"
    "import android.provider.Settings;\n"
    "import android.util.TypedValue;\n"
    "import android.view.Gravity;\n"
    "import android.view.ViewGroup;\n"
    "import android.view.inputmethod.InputMethodInfo;\n"
    "import android.view.inputmethod.InputMethodManager;\n"
    "import android.widget.Button;\n"
    "import android.widget.EditText;\n"
    "import android.widget.LinearLayout;\n"
    "import android.widget.ScrollView;\n"
    "import android.widget.TextView;\n\n"
    "/** 桌面入口：启用/切换输入法、输入测试区、双拼键位说明 */\n"
    + act + "\n")

# ------------------------------------------------------- 新 SogouImeService
svc_head = seg(1, 86)
svc_body = seg(87, 1311)
# 去掉常量区（由 ImeTheme 提供）
start = None
end = None
for i, ln in enumerate(svc_body):
    if "1. 可调配置常量" in ln:
        start = i
    if "2. 运行时状态" in ln:
        end = i
        break
assert start is not None and end is not None
const_block = "\n".join(svc_body[start - 1:end + 2])
new_const = """    // =========================================================================
    // 1. 可调配置常量（配色/尺寸统一见 ImeTheme）
    // =========================================================================

    private static final String PREFS_NAME = "sogou_ime_prefs";
    private static final String PREF_USER_WORDS = "user_words_v1";

    /** 每页最多显示候选词数量（配合 1~9 选择） */
    private static final int MAX_PAGE_SIZE = 9;
    /** 候选栏最小保证每页数量 */
    private static final int MIN_PAGE_SIZE = 1;

    /** Shift 状态 */
    static final int SHIFT_OFF = 0;
    static final int SHIFT_ONCE = 1;
    static final int SHIFT_LOCK = 2;

    // =========================================================================
    // 2. 运行时状态
    // =========================================================================
"""
svc_text = "\n".join(svc_body)
svc_text = svc_text.replace(const_block, new_const)
# 去掉旧的 SHIFT 常量定义（已上移）
svc_text = re.sub(
    r"    /\*\* Shift / 大小写状态 \*/\n(?:    private static final int SHIFT_\w+ = \d;\n)+",
    "", svc_text)

# 字段改为包内可见，供独立视图类访问
FIELD_NAMES = [
    "mComposing", "mAllCandidates", "mCurrentPageCandidates", "mPageStarts", "mPageIndex",
    "mIsChineseMode", "mChinesePunctuation", "mHardwareKeyboardActive",
    "mForceShowSoftKeyboard", "mForceHideSoftKeyboard", "mShowCandidateExpanded",
    "mSoftShiftState", "mHwShiftDown", "mHwCtrlDown", "mKeyboardLayoutMode",
    "mQuoteDoubleOpen", "mQuoteSingleOpen", "mAutoSpacePending", "mLastCommittedChinese",
    "mSwallowedKeyUps", "mFollowCursorEnabled", "mHasValidCursorAnchor",
    "mCursorScreenX", "mCursorScreenTopY", "mCursorScreenBottomY", "mCursorPopupActive",
    "mCurrentEditorInfo", "mCursorPopup", "mCursorPopupView", "mSoftBarView",
    "mInputRootView", "mSoftKeyboardView", "mExpandedCandidateView", "mEngine", "mPrefs",
]
for f in FIELD_NAMES:
    svc_text = re.sub(r"\n(\s*)private (final |static )?([\w<>\[\], .]+ )?" + f + r"\b",
                      lambda m: "\n" + m.group(1) + (m.group(2) or "") + (m.group(3) or "") + f, svc_text)

# 供视图调用的方法改为包内可见
METHOD_NAMES = VIEW_METHODS + ["dp", "sp", "paginateCandidates", "applyCurrentPageSlice"]
for m in METHOD_NAMES:
    svc_text = re.sub(r"\n(\s*)private (static )?(final )?([\w<>\[\], .]+ )?" + m + r"\(",
                      lambda mm: "\n" + mm.group(1) + (mm.group(2) or "") + (mm.group(3) or "")
                      + (mm.group(4) or "") + m + "(", svc_text)

# 视图构造：宿主 + Context
svc_text = svc_text.replace("new StatusCandidateBarView(this)", "new StatusCandidateBarView(this, this)")
svc_text = svc_text.replace("new CursorCandidatePopupView(this)", "new CursorCandidatePopupView(this, this)")
svc_text = svc_text.replace("new ExpandedCandidateView(this)", "new ExpandedCandidateView(this, this)")
svc_text = svc_text.replace("new SoftKeyboardView(this)", "new SoftKeyboardView(this, this)")

# 追加 dp/sp 与候选条填充（视图共用），并收尾
tail = '''
    // =========================================================================
    // 9. 供视图使用的公共工具
    // =========================================================================

    int dp(float v) {
        return ImeTheme.dp(this, v);
    }

    float sp(float v) {
        return ImeTheme.sp(this, v);
    }

    /** 候选词条：编号 + 词，第 1 条高亮 */
    void populateCandidateStrip(LinearLayout strip, float textSizeSp) {
        strip.removeAllViews();
        for (int i = 0; i < mCurrentPageCandidates.size(); i++) {
            final Candidate c = mCurrentPageCandidates.get(i);
            TextView item = new TextView(this);
            String numPrefix = (i + 1) + ".";
            SpannableString ss = new SpannableString(numPrefix + c.text);
            ss.setSpan(new android.text.style.ForegroundColorSpan(
                            i == 0 ? ImeTheme.COLOR_ACCENT_BLUE : ImeTheme.COLOR_TEXT_MUTED),
                    0, numPrefix.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            ss.setSpan(new android.text.style.RelativeSizeSpan(0.8f),
                    0, numPrefix.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            item.setText(ss);
            item.setTextSize(TypedValue.COMPLEX_UNIT_SP, textSizeSp);
            item.setTextColor(i == 0 ? ImeTheme.COLOR_TEXT_CANDIDATE_TOP : ImeTheme.COLOR_TEXT_DARK);
            if (i == 0) {
                item.setTypeface(Typeface.DEFAULT_BOLD);
                GradientDrawable bg = new GradientDrawable();
                bg.setColor(ImeTheme.COLOR_PILL_ACCENT_BG);
                bg.setCornerRadius(dp(6));
                item.setBackground(bg);
            }
            item.setPadding(dp(7), dp(3), dp(7), dp(3));
            item.setGravity(Gravity.CENTER_VERTICAL);
            item.setOnClickListener(v -> selectCandidate(c));
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            lp.rightMargin = dp(4);
            strip.addView(item, lp);
        }
    }
}
'''

old_dp = '''
    // =========================================================================
    // 9. 尺寸换算辅助
    // =========================================================================

    private int dp(float v) {
        return Math.round(TypedValue.applyDimension(
                TypedValue.COMPLEX_UNIT_DIP, v, getResources().getDisplayMetrics()));
    }

    private float sp(float v) {
        return TypedValue.applyDimension(
                TypedValue.COMPLEX_UNIT_SP, v, getResources().getDisplayMetrics());
    }
'''
svc_text = svc_text.replace(old_dp, "")

header = """package com.ai.flexibleKeyboard;

import static com.ai.flexibleKeyboard.ImeTheme.*;

import android.app.Activity;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.res.Configuration;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.GradientDrawable;
import android.hardware.input.InputManager;
import android.inputmethodservice.InputMethodService;
import android.os.Build;
import android.text.SpannableString;
import android.text.Spanned;
import android.text.TextUtils;
import android.util.DisplayMetrics;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.InputDevice;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.inputmethod.CursorAnchorInfo;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputConnection;
import android.view.inputmethod.InputMethodManager;
import android.widget.LinearLayout;
import android.widget.PopupWindow;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
"""

SERVICE_DOC = '''
/**
 * 微软双拼 + 英文混合输入法服务（FlexibleKeyboard）
 *
 * 职责边界：
 * - 本类只处理输入法服务本体：生命周期、物理/蓝牙键盘事件分发、编码上屏、候选翻页与 UI 组装
 * - 解码与候选生成在 ImeEngine，词库数据来自 res/raw 独立文件（见 DICTIONARY.md）
 * - 界面在 ImeViews（状态栏 / 光标候选窗 / 展开面板 / 软键盘）与 MainActivity
 *
 * 快捷键：Shift+Space 中英切换，Tab 补全默认词，1~9 选词，- / = 翻页，Enter 原串上屏，
 *        Ctrl+. 中英标点，Esc 清空编码
 */
public class SogouImeService extends InputMethodService {
'''

io.open(MAIN, "w", encoding="utf-8", newline="\n").write(
    header + SERVICE_DOC + svc_text + "\n" + tail)

print("split done")