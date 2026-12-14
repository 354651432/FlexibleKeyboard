package com.ai.flexibleKeyboard;

import static com.ai.flexibleKeyboard.ImeTheme.*;

import android.app.Activity;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.res.Configuration;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.GradientDrawable;
import android.hardware.input.InputManager;
import android.inputmethodservice.InputMethodService;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.provider.Settings;
import android.text.InputType;
import android.text.SpannableString;
import android.text.Spanned;
import android.text.TextUtils;
import android.text.style.RelativeSizeSpan;
import android.text.style.UnderlineSpan;
import android.util.DisplayMetrics;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.InputDevice;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.inputmethod.CursorAnchorInfo;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputConnection;
import android.view.inputmethod.InputMethodInfo;
import android.view.inputmethod.InputMethodManager;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.PopupWindow;
import android.widget.ScrollView;
import android.widget.TextView;

import java.io.BufferedInputStream;
import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.zip.GZIPInputStream;

/** 输入法各视图：光标候选窗、状态栏、展开候选面板、虚拟软键盘 */

final class SoftKeyboardView extends View {

    private final FlexibleKeyboardInputMethodService ime;

    private int dp(float v) {
        return ImeTheme.dp(getContext(), v);
    }

    private float sp(float v) {
        return ImeTheme.sp(getContext(), v);
    }

    private static final int CODE_SHIFT = -1;
    private static final int CODE_BACKSPACE = -2;
    private static final int CODE_NUM_SWITCH = -3;
    private static final int CODE_MODE_SWITCH = -4;
    /** L 键右侧专用 ing 键 */
    private static final int CODE_ING = -5;
    /** 切到表情/符号面板 */
    private static final int CODE_EMOJI_SWITCH = -6;
    /** 切回字母面板 */
    private static final int CODE_ALPHA_SWITCH = -7;
    private static final int CODE_SPACE = 32;
    private static final int CODE_ENTER = 10;

    private final List<KeyDef> mKeys = new ArrayList<>();
    private KeyDef mActiveKey = null;
    private final Handler mRepeatHandler = new Handler(Looper.getMainLooper());
    private final Runnable mBackspaceRepeater = new Runnable() {
        @Override
        public void run() {
            if (mActiveKey != null && mActiveKey.code == CODE_BACKSPACE) {
                ime.handleBackspace();
                mRepeatHandler.postDelayed(this, 65);
            }
        }
    };

    private final Paint mBgPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint mShadowPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint mLabelPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint mHintPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint mFxPaint = new Paint(Paint.ANTI_ALIAS_FLAG);

    private int mLastWidth = 0;

    // ---- 按键动效：按下缩放 + 触点扩散水波 + 抬手闪光（纯时间驱动，不引第三方动画库） ----
    /** 按下水波时长 */
    private static final long FX_RIPPLE_MS = 320L;
    /** 抬手闪光时长 */
    private static final long FX_FLASH_MS = 150L;
    /** 按下键缩放回落时长 */
    private static final long FX_POP_MS = 90L;
    /** 同时存在的特效上限，防止连按时堆积 */
    private static final int FX_MAX = 8;

    private static final class KeyFx {
        final RectF rect;
        final float originX;
        final float originY;
        final long start;
        final long duration;
        final boolean ripple;
        /** 水波颜色：白底键用蓝波，蓝色主键/选中态用白波 */
        final int color;

        KeyFx(RectF rect, float originX, float originY, long start, long duration, boolean ripple,
              int color) {
            this.rect = rect;
            this.originX = originX;
            this.originY = originY;
            this.start = start;
            this.duration = duration;
            this.ripple = ripple;
            this.color = color;
        }
    }

    private final List<KeyFx> mFxList = new ArrayList<>();
    private long mPressAt = 0L;

    // ---- 硬件（蓝牙）键盘按键映射到虚拟键的联动高亮 ----
    /** 蓝牙键盘敲一下，对应虚拟键保持"按下"高亮的时长 */
    private static final long HW_PRESS_MS = 110L;
    private KeyDef mHwKey = null;
    private long mHwAt = 0L;

    // ---- 键盘上横向滑动移动光标 ----
    /** 横向滑动超过该距离（dp）判定为"滑光标"而不是点键 */
    private static final int CURSOR_DRAG_SLOP_DP = 22;
    /** 每滑动该距离（dp）光标走一格 */
    private static final int CURSOR_DRAG_STEP_DP = 10;
    private boolean mCursorDragging = false;
    private float mDownX = 0f;
    private float mDownY = 0f;
    private float mLastMoveX = 0f;
    private float mDragAccum = 0f;

    SoftKeyboardView(FlexibleKeyboardInputMethodService ime, Context context) {
        super(context);
        this.ime = ime;
        mLabelPaint.setTextAlign(Paint.Align.CENTER);
        mHintPaint.setTextAlign(Paint.Align.RIGHT);
    }

    private final class KeyDef {
        final String label;
        final String shuangpinHint;
        final int code;
        final boolean isFunc;
        final boolean isPrimary;
        /** 非空时按下即上屏该文本（表情/符号键） */
        final String commitText;
        final RectF rect = new RectF();

        KeyDef(String label, String shuangpinHint, int code, boolean isFunc, boolean isPrimary) {
            this(label, shuangpinHint, code, isFunc, isPrimary, null);
        }

        KeyDef(String label, String shuangpinHint, int code, boolean isFunc, boolean isPrimary,
               String commitText) {
            this.label = label;
            this.shuangpinHint = shuangpinHint;
            this.code = code;
            this.isFunc = isFunc;
            this.isPrimary = isPrimary;
            this.commitText = commitText;
        }
    }

    /** 面板行数：字母 4 行、数字符号 5 行（108 键标准键盘上的符号全量，表情已独立成窗口） */
    private int rowCount() {
        return ime != null && ime.mKeyboardLayoutMode != 0 ? 5 : 4;
    }

    /** 符号面板 5 行时页高不够，行高收一点，避免最后一行被屏幕底边裁掉 */
    private int currentRowHeightDp() {
        return ime != null && ime.mKeyboardLayoutMode != 0 ? KEY_ROW_HEIGHT_DP - 8 : KEY_ROW_HEIGHT_DP;
    }

    @Override
    protected void onDetachedFromWindow() {
        // 长按退格期间被移除（旋转/切布局/输入视图重挂）时，ACTION_UP 可能收不到，
        // mActiveKey 仍停在退格上，重复 Runnable 会每 65ms 自循环并一直持有本 View 与 Service。
        mRepeatHandler.removeCallbacks(mBackspaceRepeater);
        mActiveKey = null;
        mHwKey = null;
        mPressAt = 0L;
        mFxList.clear();
        super.onDetachedFromWindow();
    }

    @Override
    protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
        int w = effectiveWidth(MeasureSpec.getSize(widthMeasureSpec));
        int h = dp(currentRowHeightDp() * rowCount() + 22);
        setMeasuredDimension(w, h);
    }

    /**
     * 旋转后输入法窗口有时仍带着旧方向的宽度（键会画到屏幕外），
     * 取“视图宽度”和“当前屏幕宽度”的较小值，保证键位永远落在可视区域内
     */
    private int effectiveWidth(int viewWidth) {
        int screen = getResources().getDisplayMetrics().widthPixels;
        if (viewWidth <= 0) return screen;
        if (screen <= 0) return viewWidth;
        return Math.min(viewWidth, screen);
    }

    private void buildLayout(int width) {
        mKeys.clear();
        int padX = dp(4);
        int padTop = dp(6);
        int gapX = dp(4);
        int gapY = dp(5);
        int rowH = dp(currentRowHeightDp());

        if (ime.mKeyboardLayoutMode == 0) {
            // Row 1: Q..P
            String[] r1 = {"q", "w", "e", "r", "t", "y", "u", "i", "o", "p"};
            String[] h1 = {"iu", "ia/ua", "e", "uan/er", "üe", "uai/ü", "u", "i", "o/uo", "un/ün"};
            addUniformRow(r1, h1, 0, width, padX, padTop, gapX, rowH);

            // Row 2: A..L + 专用 ing 键（两侧微缩）
            String[] r2 = {"a", "s", "d", "f", "g", "h", "j", "k", "l"};
            String[] h2 = {"a", "ong", "ang+", "en", "eng", "ang", "an", "ao", "ai"};
            int inset2 = (width - padX * 2) / 24;
            float y2 = padTop + rowH + gapY;
            float kw2 = (width - padX * 2 - inset2 * 2 - (r2.length) * gapX) / (float) (r2.length + 1);
            float x2 = padX + inset2;
            for (int i = 0; i < r2.length; i++) {
                KeyDef k = new KeyDef(r2[i], h2[i], r2[i].charAt(0), false, false);
                k.rect.set(x2, y2, x2 + kw2, y2 + rowH);
                mKeys.add(k);
                x2 += kw2 + gapX;
            }
            KeyDef ingKey;
            if (ime.mIsChineseMode && !ime.mFullPinyin) {
                ingKey = new KeyDef("ing", "", CODE_ING, false, false);
            } else {
                // 全拼/英文不需要 ing 键：这个位置放引号（走成对补全，中文全角 “ ”）
                ingKey = new KeyDef("\"", "", '"', false, false);
            }
            ingKey.rect.set(x2, y2, x2 + kw2, y2 + rowH);
            mKeys.add(ingKey);

            // Row 3: Shift, Z..M, Backspace
            float y3 = padTop + (rowH + gapY) * 2;
            float unit3 = (width - padX * 2 - gapX * 8f) / 10f;
            float x = padX;
            KeyDef shiftKey = new KeyDef("⇧", "", CODE_SHIFT, true, false);
            shiftKey.rect.set(x, y3, x + unit3 * 1.45f, y3 + rowH);
            mKeys.add(shiftKey);
            x += unit3 * 1.45f + gapX;

            String[] r3 = {"z", "x", "c", "v", "b", "n", "m"};
            String[] h3 = {"ei", "ie", "iao", "ui", "ou", "in", "ian"};
            for (int i = 0; i < r3.length; i++) {
                KeyDef k = new KeyDef(r3[i], h3[i], r3[i].charAt(0), false, false);
                k.rect.set(x, y3, x + unit3, y3 + rowH);
                mKeys.add(k);
                x += unit3 + gapX;
            }
            KeyDef bsKey = new KeyDef("⌫", "", CODE_BACKSPACE, true, false);
            bsKey.rect.set(x, y3, width - padX, y3 + rowH);
            mKeys.add(bsKey);

            // Row 4: 123, 😀, 中/英, ,, Space, ., Enter
            float y4 = padTop + (rowH + gapY) * 3;
            float usable4 = width - padX * 2 - gapX * 6f;
            float[] w4 = {0.13f, 0.11f, 0.13f, 0.08f, 0.31f, 0.08f, 0.16f};
            String[] l4 = {"123", "😀", "中/英", ",", "空格", ".", "回车"};
            int[] c4 = {CODE_NUM_SWITCH, CODE_EMOJI_SWITCH, CODE_MODE_SWITCH, ',', CODE_SPACE, '.', CODE_ENTER};
            boolean[] f4 = {true, true, true, false, false, false, true};
            boolean[] p4 = {false, false, false, false, false, false, true};
            float cx = padX;
            for (int i = 0; i < l4.length; i++) {
                float kw = usable4 * w4[i];
                KeyDef k = new KeyDef(l4[i], "", c4[i], f4[i], p4[i]);
                k.rect.set(cx, y4, cx + kw, y4 + rowH);
                mKeys.add(k);
                cx += kw + gapX;
            }
        } else {
            // 数字符号面板：按 108 键标准键盘的全量符号排布（数字 + 全部 ASCII 标点 + ¥ / ·）
            // 键帽跟随"全角/半角"切换：¥ ↔ $、< > ↔ 《 》、引号 ↔ 中文引号…
            String[] s1 = {"1", "2", "3", "4", "5", "6", "7", "8", "9", "0", "¥"};
            addSymbolRow(s1, width, padX, padTop, gapX, rowH);

            String[] s2 = {"!", "@", "#", "$", "%", "^", "&", "*", "(", ")", "-"};
            addSymbolRow(s2, width, padX, padTop + rowH + gapY, gapX, rowH);

            String[] s3 = {"_", "=", "+", "[", "]", "{", "}", "\\", "|", ";", ":"};
            addSymbolRow(s3, width, padX, padTop + (rowH + gapY) * 2, gapX, rowH);

            String[] s4 = {"'", "\"", ",", ".", "<", ">", "/", "?", "`", "~", "·"};
            addSymbolRow(s4, width, padX, padTop + (rowH + gapY) * 3, gapX, rowH);

            float y5 = padTop + (rowH + gapY) * 4;
            float usable5 = width - padX * 2 - gapX * 5f;
            float[] w5 = {0.13f, 0.11f, 0.15f, 0.11f, 0.28f, 0.15f};
            String[] l5 = {"abc", "😀", "中/英", "⌫", "空格", "回车"};
            int[] c5 = {CODE_ALPHA_SWITCH, CODE_EMOJI_SWITCH, CODE_MODE_SWITCH,
                    CODE_BACKSPACE, CODE_SPACE, CODE_ENTER};
            boolean[] f5 = {true, true, true, true, false, true};
            boolean[] p5 = {false, false, false, false, false, true};
            float cx = padX;
            for (int i = 0; i < l5.length; i++) {
                float kw = usable5 * w5[i];
                KeyDef k = new KeyDef(l5[i], "", c5[i], f5[i], p5[i]);
                k.rect.set(cx, y5, cx + kw, y5 + rowH);
                mKeys.add(k);
                cx += kw + gapX;
            }
        }
    }

    private void addUniformRow(String[] labels, String[] hints, int rowIdx,
                               int areaWidth, int startX, float topY, int gapX, int rowH) {
        float kw = (areaWidth - (labels.length - 1) * gapX) / (float) labels.length;
        if (rowIdx == 0) {
            kw = (areaWidth - startX * 2 - (labels.length - 1) * gapX) / (float) labels.length;
        }
        float x = startX;
        for (int i = 0; i < labels.length; i++) {
            KeyDef k = new KeyDef(labels[i], hints[i], labels[i].charAt(0), false, false);
            k.rect.set(x, topY, x + kw, topY + rowH);
            mKeys.add(k);
            x += kw + gapX;
        }
    }

    private void addCharRow(String[] chars, int rowIdx, int width, int padX, float topY, int gapX, int rowH) {
        float kw = (width - padX * 2 - (chars.length - 1) * gapX) / (float) chars.length;
        float x = padX;
        for (String ch : chars) {
            KeyDef k = new KeyDef(ch, "", ch.charAt(0), false, false);
            k.rect.set(x, topY, x + kw, topY + rowH);
            mKeys.add(k);
            x += kw + gapX;
        }
    }

    /** 符号键：键帽文字由 IME 按当前全角/半角状态给出，上屏字符仍是 ASCII 键值 */
    private void addSymbolRow(String[] codes, int width, int padX, float topY, int gapX, int rowH) {
        float kw = (width - padX * 2 - (codes.length - 1) * gapX) / (float) codes.length;
        float x = padX;
        for (String code : codes) {
            char ch = code.charAt(0);
            String label = ime != null ? ime.symbolKeyLabel(ch) : code;
            KeyDef k = new KeyDef(label, "", ch, false, false);
            k.rect.set(x, topY, x + kw, topY + rowH);
            mKeys.add(k);
            x += kw + gapX;
        }
    }

    /** 全角/半角切换后重画键帽 */
    void rebuildKeys() {
        mKeys.clear();
        mLastWidth = 0;
        requestLayout();
        invalidate();
    }

    @Override
    protected void onDraw(Canvas canvas) {
        int w = effectiveWidth(getWidth());
        if (w <= 0) return;
        if (w != mLastWidth || mKeys.isEmpty()) {
            mLastWidth = w;
            buildLayout(w);
        }

        float radius = dp(6);
        mShadowPaint.setColor(COLOR_KEY_SHADOW);
        mHintPaint.setColor(COLOR_KEY_HINT);
        mHintPaint.setTextSize(sp(9.5f));

        long now = SystemClock.uptimeMillis();
        // 过期特效清理
        mFxList.removeIf(fx -> now - fx.start > fx.duration + 16L);

        for (KeyDef k : mKeys) {
            boolean pressed = (k == mActiveKey) || (k == mHwKey && now - mHwAt < HW_PRESS_MS);
            // 按下时轻微内缩（90ms 内回到常态），做出"按下去"的手感
            float inset = 0f;
            if (pressed) {
                float popT = Math.min(1f, (now - mPressAt) / (float) FX_POP_MS);
                inset = dp(1.7f) * (1f - popT * popT);
            }
            RectF body = inset > 0.01f ? new RectF(k.rect.left + inset, k.rect.top + inset,
                    k.rect.right - inset, k.rect.bottom - inset) : k.rect;

            RectF shadowRect = new RectF(body.left, body.top + dp(1.5f),
                    body.right, body.bottom + dp(1.5f));
            canvas.drawRoundRect(shadowRect, radius, radius, mShadowPaint);

            int bg;
            if (pressed) {
                bg = COLOR_KEY_PRESSED;
            } else if (k.isPrimary) {
                bg = COLOR_ACCENT_BLUE;
            } else if (k.code == CODE_SHIFT && shiftVisualOn()) {
                bg = COLOR_ACCENT_BLUE;
            } else if (k.isFunc) {
                bg = COLOR_KEY_FUNC_BG;
            } else {
                bg = COLOR_KEY_BG;
            }
            mBgPaint.setColor(bg);
            canvas.drawRoundRect(body, radius, radius, mBgPaint);

            // 绘制主标签
            String text = resolveDisplayLabel(k);
            boolean lightText = k.isPrimary || (k.code == CODE_SHIFT && shiftVisualOn());
            mLabelPaint.setColor(lightText ? Color.WHITE : COLOR_TEXT_DARK);
            mLabelPaint.setTextSize(k.label.length() > 1 && k.commitText == null ? sp(13.5f) : sp(19f));
            mLabelPaint.setTypeface((k.isPrimary || k.code == CODE_SPACE)
                    ? Typeface.DEFAULT_BOLD : Typeface.DEFAULT);
            Paint.FontMetrics fm = mLabelPaint.getFontMetrics();
            float cy = body.centerY() - (fm.ascent + fm.descent) / 2f;
            canvas.drawText(text, body.centerX(), cy, mLabelPaint);

            // 中文双拼模式下，键位提示随输入位置动态切换：
            // 编码长度为偶数（第 1、3、5… 次按键）提示声母；为奇数（第 2、4、6… 次）提示韵母。
            // 全拼方案下没有声母/韵母键位，不画提示。
            if (ime.mIsChineseMode && !ime.mFullPinyin) {
                boolean expectInitial = (ime.mComposing.length() % 2 == 0);
                String hint = expectInitial ? initialHintOf(k) : k.shuangpinHint;
                if (!hint.isEmpty()) {
                    mHintPaint.setColor(expectInitial ? COLOR_KEY_HINT_ON : COLOR_KEY_HINT);
                    canvas.drawText(hint, body.right - dp(3), body.top + dp(11), mHintPaint);
                }
            }
        }

        drawKeyEffects(canvas, now);

        // 特效未播完 / 按下缩放未走完时继续逐帧刷新
        if (!mFxList.isEmpty() || (mActiveKey != null && now - mPressAt < FX_POP_MS)
                || (mHwKey != null && now - mHwAt < HW_PRESS_MS)) {
            postInvalidateOnAnimation();
        }
    }

    /**
     * 蓝牙/物理键盘敲键时，让虚拟键盘上对应的键也亮一下（外接键盘与软键盘同时可见的场景）。
     * 只做视觉反馈，不影响按键逻辑。
     */
    void flashHardwareKey(int keyCode) {
        if (getVisibility() != VISIBLE || mKeys.isEmpty()) {
            return;
        }
        int virtualCode = virtualCodeOfKeyCode(keyCode);
        if (virtualCode == Integer.MIN_VALUE) {
            return;
        }
        KeyDef target = findKeyByCode(virtualCode);
        // 同一个按键在不同布局下 code 不同，需要回退匹配：
        // 双拼布局里 L 右侧那个键不是 ';' 而是专用的 CODE_ING；全拼/英文布局里同位置是引号 '"' 键
        if (target == null && virtualCode == ';') {
            target = findKeyByCode(CODE_ING);
        }
        if (target == null && virtualCode == '\'') {
            target = findKeyByCode('"');
        }
        if (target == null) {
            return;
        }
        mHwKey = target;
        mHwAt = SystemClock.uptimeMillis();
        addKeyFx(target, target.rect.centerX(), target.rect.centerY(), true);
        invalidate();
    }

    private KeyDef findKeyByCode(int code) {
        for (KeyDef k : mKeys) {
            if (k.code == code) {
                return k;
            }
        }
        return null;
    }

    /** Android 硬件键码 → 虚拟键的 code（未覆盖的键返回 Integer.MIN_VALUE，不产生联动） */
    private int virtualCodeOfKeyCode(int keyCode) {
        if (keyCode >= KeyEvent.KEYCODE_A && keyCode <= KeyEvent.KEYCODE_Z) {
            return 'a' + (keyCode - KeyEvent.KEYCODE_A);
        }
        if (keyCode >= KeyEvent.KEYCODE_0 && keyCode <= KeyEvent.KEYCODE_9) {
            return '0' + (keyCode - KeyEvent.KEYCODE_0);
        }
        switch (keyCode) {
            case KeyEvent.KEYCODE_SPACE:
                return CODE_SPACE;
            case KeyEvent.KEYCODE_DEL:
            case KeyEvent.KEYCODE_FORWARD_DEL:
                return CODE_BACKSPACE;
            case KeyEvent.KEYCODE_ENTER:
            case KeyEvent.KEYCODE_NUMPAD_ENTER:
                return CODE_ENTER;
            case KeyEvent.KEYCODE_SHIFT_LEFT:
            case KeyEvent.KEYCODE_SHIFT_RIGHT:
                return CODE_SHIFT;
            case KeyEvent.KEYCODE_COMMA:
                return ',';
            case KeyEvent.KEYCODE_PERIOD:
                return '.';
            case KeyEvent.KEYCODE_SEMICOLON:
                return ';';
            case KeyEvent.KEYCODE_APOSTROPHE:
                return '\'';
            case KeyEvent.KEYCODE_GRAVE:
                return '`';
            case KeyEvent.KEYCODE_LEFT_BRACKET:
                return '[';
            case KeyEvent.KEYCODE_RIGHT_BRACKET:
                return ']';
            case KeyEvent.KEYCODE_BACKSLASH:
                return '\\';
            case KeyEvent.KEYCODE_SLASH:
                return '/';
            case KeyEvent.KEYCODE_MINUS:
                return '-';
            case KeyEvent.KEYCODE_EQUALS:
                return '=';
            default:
                return Integer.MIN_VALUE;
        }
    }

    /** 绘制按下水波与抬手闪光：都裁剪在按键圆角范围内，颜色跟随键帽深浅取蓝或白 */
    private void drawKeyEffects(Canvas canvas, long now) {
        if (mFxList.isEmpty()) return;
        float radius = dp(6);
        for (KeyFx fx : mFxList) {
            long age = now - fx.start;
            if (age < 0 || age > fx.duration) continue;
            float t = Math.min(1f, age / (float) fx.duration);
            RectF r = fx.rect;

            canvas.save();
            canvas.clipRect(r);
            int base = fx.color;
            if (fx.ripple) {
                // 触点处向外扩散的实心圆，透明度线性衰减
                int alpha = (int) ((1f - t) * 130f);
                if (alpha > 0) {
                    float maxR = (float) Math.hypot(r.width(), r.height()) / 2f;
                    float ease = 1f - (1f - t) * (1f - t);
                    mFxPaint.setStyle(Paint.Style.FILL);
                    mFxPaint.setColor((alpha << 24) | (base & 0x00FFFFFF));
                    canvas.drawCircle(fx.originX, fx.originY, Math.max(dp(1), maxR * ease), mFxPaint);
                }
                // 外圈描边，让水波边缘更清晰
                int edgeAlpha = (int) ((1f - t) * 170f);
                if (edgeAlpha > 0) {
                    float maxR = (float) Math.hypot(r.width(), r.height()) / 2f;
                    float ease = 1f - (1f - t) * (1f - t);
                    mFxPaint.setStyle(Paint.Style.STROKE);
                    mFxPaint.setStrokeWidth(dp(1.5f));
                    mFxPaint.setColor((edgeAlpha << 24) | (base & 0x00FFFFFF));
                    canvas.drawCircle(fx.originX, fx.originY, Math.max(dp(1), maxR * ease), mFxPaint);
                    mFxPaint.setStyle(Paint.Style.FILL);
                }
            } else {
                // 抬手整键闪光
                int alpha = (int) ((1f - t) * 90f);
                if (alpha > 0) {
                    mFxPaint.setColor((alpha << 24) | (base & 0x00FFFFFF));
                    canvas.drawRoundRect(r, radius, radius, mFxPaint);
                }
            }
            canvas.restore();
        }
    }

    /** 声母阶段键位提示：v=zh、i=ch、u=sh 三个双字母声母占位键，o=零声母，a/e 与功能键不给提示。 */
    private String initialHintOf(KeyDef k) {
        if (k.isFunc || k.code == CODE_ING) {
            return "";
        }
        char c = (char) k.code;
        if (c == 'v') {
            return "zh";
        }
        if (c == 'i') {
            return "ch";
        }
        if (c == 'u') {
            return "sh";
        }
        if (c == 'o') {
            return "零";
        }
        if (c >= 'b' && c <= 'z') {
            return String.valueOf(c);
        }
        return "";
    }

    private String resolveDisplayLabel(KeyDef k) {
        if (k.code == CODE_SPACE) {
            return ime.mIsChineseMode
                    ? (ime.mFullPinyin ? "全拼 (空格)" : "微软双拼 (空格)")
                    : (ime.mEnCompletion ? "English (Space)" : "English (空格)");
        }
        if (k.code == CODE_MODE_SWITCH) {
            return ime.mIsChineseMode ? "中/英" : "英/中";
        }
        if (k.code == CODE_ENTER) {
            return ime.mComposing.length() > 0 ? "上屏" : "回车";
        }
        if (k.code == CODE_SHIFT) {
            return ime.mSoftShiftState == FlexibleKeyboardInputMethodService.SHIFT_LOCK ? "⇪" : "⇧";
        }
        if (k.code >= 'a' && k.code <= 'z') {
            if (ime.mIsChineseMode) {
                return k.label.toUpperCase(Locale.ROOT);
            }
            // 英文模式：虚拟键的 shift（一次/锁定）或蓝牙键盘按住 shift 都显示大写，
            // 保证屏幕键面跟物理键盘的 shift 状态一致
            return shiftVisualOn() ? k.label.toUpperCase(Locale.ROOT) : k.label;
        }
        return k.label;
    }

    /** Shift 是否点亮：虚拟键自身的 shift（一次/锁定）或蓝牙键盘正按住 shift（仅英文模式） */
    private boolean shiftVisualOn() {
        if (ime == null) {
            return false;
        }
        if (ime.mSoftShiftState != FlexibleKeyboardInputMethodService.SHIFT_OFF) {
            return true;
        }
        return !ime.mIsChineseMode && ime.mHwShiftDown;
    }

    @Override
    public boolean onTouchEvent(MotionEvent event) {
        int action = event.getActionMasked();
        float x = event.getX();
        float y = event.getY();

        if (action == MotionEvent.ACTION_DOWN) {
            mActiveKey = findKey(x, y);
            mPressAt = SystemClock.uptimeMillis();
            mDownX = x;
            mDownY = y;
            mLastMoveX = x;
            mDragAccum = 0f;
            mCursorDragging = false;
            if (mActiveKey != null) {
                addKeyFx(mActiveKey, x, y, true);
            }
            if (mActiveKey != null && mActiveKey.code == CODE_BACKSPACE) {
                mRepeatHandler.removeCallbacks(mBackspaceRepeater);
                mRepeatHandler.postDelayed(mBackspaceRepeater, 380);
            }
            invalidate();
            return true;
        } else if (action == MotionEvent.ACTION_MOVE) {
            // 横向滑过一定距离：改成"滑动移动光标"，不再当作按键（不选词、不误触）
            if (!mCursorDragging) {
                float dx = x - mDownX;
                float dy = y - mDownY;
                if (Math.abs(dx) > dp(CURSOR_DRAG_SLOP_DP) && Math.abs(dx) > Math.abs(dy)) {
                    mCursorDragging = true;
                    mActiveKey = null;
                    mPressAt = 0L;
                    mRepeatHandler.removeCallbacks(mBackspaceRepeater);
                    mLastMoveX = x;
                    mDragAccum = 0f;
                    invalidate();
                    return true;
                }
            }
            if (mCursorDragging) {
                float step = dp(CURSOR_DRAG_STEP_DP);
                mDragAccum += x - mLastMoveX;
                mLastMoveX = x;
                while (Math.abs(mDragAccum) >= step) {
                    boolean right = mDragAccum > 0;
                    mDragAccum -= right ? step : -step;
                    ime.moveCursorByOne(right);
                }
                return true;
            }
            KeyDef hit = findKey(x, y);
            if (hit != mActiveKey) {
                mRepeatHandler.removeCallbacks(mBackspaceRepeater);
                mActiveKey = hit;
                mPressAt = SystemClock.uptimeMillis();
                if (hit != null) {
                    addKeyFx(hit, x, y, true);
                }
                invalidate();
            }
            return true;
        } else if (action == MotionEvent.ACTION_UP) {
            mRepeatHandler.removeCallbacks(mBackspaceRepeater);
            KeyDef target = findKey(x, y);
            boolean wasDragging = mCursorDragging;
            mActiveKey = null;
            mPressAt = 0L;
            mCursorDragging = false;
            mDragAccum = 0f;
            // 滑光标之后抬手不算点键
            if (target != null && !wasDragging) {
                addKeyFx(target, x, y, false);
                dispatchSoftKey(target);
            }
            invalidate();
            return true;
        } else if (action == MotionEvent.ACTION_CANCEL) {
            mRepeatHandler.removeCallbacks(mBackspaceRepeater);
            mActiveKey = null;
            mPressAt = 0L;
            mCursorDragging = false;
            mDragAccum = 0f;
            invalidate();
            return true;
        }
        return super.onTouchEvent(event);
    }

    /** 登记一个按键特效：ripple=true 为按下水波，false 为抬手闪光 */
    private void addKeyFx(KeyDef k, float x, float y, boolean ripple) {
        if (k == null) return;
        // 设置页「按键特效」关掉时不画任何动效（按键功能不受影响）
        if (ime != null && !ime.mKeyEffects) return;
        float ox = Math.max(k.rect.left, Math.min(k.rect.right, x));
        float oy = Math.max(k.rect.top, Math.min(k.rect.bottom, y));
        long now = SystemClock.uptimeMillis();
        boolean lightKey = k.isPrimary
                || (k.code == CODE_SHIFT && shiftVisualOn());
        int color = lightKey ? 0xFFFFFFFF : COLOR_ACCENT_BLUE;
        mFxList.add(new KeyFx(new RectF(k.rect), ox, oy, now,
                ripple ? FX_RIPPLE_MS : FX_FLASH_MS, ripple, color));
        while (mFxList.size() > FX_MAX) {
            mFxList.remove(0);
        }
        postInvalidateOnAnimation();
    }

    private KeyDef findKey(float x, float y) {
        for (KeyDef k : mKeys) {
            if (k.rect.contains(x, y)) {
                return k;
            }
        }
        return null;
    }

    private void dispatchSoftKey(KeyDef k) {
        // 表情 / 符号键：直接上屏文本
        if (k.commitText != null) {
            ime.commitTextDirect(k.commitText);
            return;
        }
        switch (k.code) {
            case CODE_SHIFT:
                ime.mSoftShiftState = (ime.mSoftShiftState + 1) % 3;
                invalidate();
                break;
            case CODE_BACKSPACE:
                ime.handleBackspace();
                break;
            case CODE_NUM_SWITCH:
                ime.mKeyboardLayoutMode = 1;
                mKeys.clear();
                requestLayout();
                invalidate();
                break;
            case CODE_EMOJI_SWITCH:
                // 表情改为独立窗口（仿 Windows Win+.），不再占用键盘面板
                ime.showEmojiPicker();
                break;
            case CODE_ALPHA_SWITCH:
                ime.mKeyboardLayoutMode = 0;
                mKeys.clear();
                requestLayout();
                invalidate();
                break;
            case CODE_MODE_SWITCH:
                ime.toggleChineseEnglishMode();
                break;
            case CODE_ING:
                ime.handleIngKey();
                break;
            case CODE_SPACE:
                // 若虚拟键盘激活了 Shift 再点空格，也支持 Shift+Space 切换中英
                if (ime.mSoftShiftState != FlexibleKeyboardInputMethodService.SHIFT_OFF) {
                    ime.mSoftShiftState = FlexibleKeyboardInputMethodService.SHIFT_OFF;
                    ime.handleModeToggleFromShortcut();
                } else {
                    ime.handleSpaceKey();
                }
                break;
            case CODE_ENTER:
                if (ime.mComposing.length() > 0) {
                    ime.commitRawComposingDirectly();
                } else {
                    if (!ime.sendDefaultEditorAction(true)) {
                        ime.sendDownUpKeyEvents(KeyEvent.KEYCODE_ENTER);
                    }
                }
                break;
            default:
                char ch = (char) k.code;
                if (ch >= 'a' && ch <= 'z') {
                    if (ime.mIsChineseMode) {
                        if (ime.mSoftShiftState != FlexibleKeyboardInputMethodService.SHIFT_OFF && ime.mComposing.length() == 0) {
                            ime.commitTextDirect(String.valueOf(Character.toUpperCase(ch)));
                            if (ime.mSoftShiftState == FlexibleKeyboardInputMethodService.SHIFT_ONCE) {
                                ime.mSoftShiftState = FlexibleKeyboardInputMethodService.SHIFT_OFF;
                                invalidate();
                            }
                        } else {
                            ime.appendComposingChar(ch);
                        }
                    } else {
                        boolean upper = (ime.mSoftShiftState != FlexibleKeyboardInputMethodService.SHIFT_OFF);
                        ime.appendComposingChar(upper ? Character.toUpperCase(ch) : ch);
                        if (ime.mSoftShiftState == FlexibleKeyboardInputMethodService.SHIFT_ONCE) {
                            ime.mSoftShiftState = FlexibleKeyboardInputMethodService.SHIFT_OFF;
                            invalidate();
                        }
                    }
                } else if (Character.isDigit(ch) && ime.mKeyboardLayoutMode == 0) {
                    if (ime.mComposing.length() > 0 && ch >= '1' && ch <= '9') {
                        int idx = (ch - '1');
                        if (idx < ime.mCurrentPageCandidates.size()) {
                            ime.selectCandidate(ime.mCurrentPageCandidates.get(idx));
                        } else if (!ime.mCurrentPageCandidates.isEmpty()) {
                            ime.selectCandidate(ime.mCurrentPageCandidates.get(0));
                            ime.commitCharWithSmartState(ch);
                        }
                    } else {
                        ime.commitCharWithSmartState(ch);
                    }
                } else if (ime.mComposing.length() > 0 && ch == '-' && ime.mKeyboardLayoutMode == 0) {
                    ime.prevPage();
                } else if (ime.mComposing.length() > 0 && ch == '=' && ime.mKeyboardLayoutMode == 0) {
                    ime.nextPage();
                } else {
                    ime.handleSymbolInput(ch);
                }
                break;
        }
    }
}
