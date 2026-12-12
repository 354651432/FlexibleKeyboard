# -*- coding: utf-8 -*-
"""统一各源文件的 import 区（避免手工遗漏导致 cannot find symbol）"""
import io
import os

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
SRC = os.path.join(ROOT, "app", "src", "main", "java", "com", "ai", "flexibleKeyboard")

ANDROID = [
    "android.app.Activity",
    "android.content.ComponentName",
    "android.content.Context",
    "android.content.Intent",
    "android.content.SharedPreferences",
    "android.content.res.Configuration",
    "android.graphics.Canvas",
    "android.graphics.Color",
    "android.graphics.Paint",
    "android.graphics.RectF",
    "android.graphics.Typeface",
    "android.graphics.drawable.ColorDrawable",
    "android.graphics.drawable.GradientDrawable",
    "android.hardware.input.InputManager",
    "android.inputmethodservice.InputMethodService",
    "android.net.Uri",
    "android.os.Build",
    "android.os.Bundle",
    "android.os.Handler",
    "android.os.Looper",
    "android.provider.Settings",
    "android.text.InputType",
    "android.text.SpannableString",
    "android.text.Spanned",
    "android.text.TextUtils",
    "android.text.style.RelativeSizeSpan",
    "android.text.style.UnderlineSpan",
    "android.util.DisplayMetrics",
    "android.util.TypedValue",
    "android.view.Gravity",
    "android.view.InputDevice",
    "android.view.KeyEvent",
    "android.view.MotionEvent",
    "android.view.View",
    "android.view.ViewGroup",
    "android.view.inputmethod.CursorAnchorInfo",
    "android.view.inputmethod.EditorInfo",
    "android.view.inputmethod.InputConnection",
    "android.view.inputmethod.InputMethodInfo",
    "android.view.inputmethod.InputMethodManager",
    "android.widget.Button",
    "android.widget.EditText",
    "android.widget.FrameLayout",
    "android.widget.HorizontalScrollView",
    "android.widget.LinearLayout",
    "android.widget.PopupWindow",
    "android.widget.ScrollView",
    "android.widget.TextView",
]
JAVA = [
    "java.io.BufferedInputStream",
    "java.io.BufferedReader",
    "java.io.InputStream",
    "java.io.InputStreamReader",
    "java.util.ArrayList",
    "java.util.Arrays",
    "java.util.Collections",
    "java.util.Comparator",
    "java.util.HashMap",
    "java.util.HashSet",
    "java.util.LinkedHashMap",
    "java.util.LinkedHashSet",
    "java.util.List",
    "java.util.Locale",
    "java.util.Map",
    "java.util.Set",
    "java.util.zip.GZIPInputStream",
]

BLOCK = ("import static com.ai.flexibleKeyboard.ImeTheme.*;\n\n"
         + "".join("import %s;\n" % x for x in ANDROID)
         + "\n"
         + "".join("import %s;\n" % x for x in JAVA))

TARGETS = [
    "SogouImeService.java",
    "MainActivity.java",
    "CursorCandidatePopupView.java",
    "StatusCandidateBarView.java",
    "ExpandedCandidateView.java",
    "SoftKeyboardView.java",
]

for name in TARGETS:
    p = os.path.join(SRC, name)
    lines = io.open(p, encoding="utf-8").read().splitlines()
    idx = [i for i, ln in enumerate(lines) if ln.startswith("import")]
    first, last = min(idx), max(idx)
    new = lines[:first] + BLOCK.splitlines() + lines[last + 1:]
    io.open(p, "w", encoding="utf-8", newline="\n").write("\n".join(new) + "\n")
    print("imports fixed:", name)