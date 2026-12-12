package com.ai.flexibleKeyboard;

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
import android.provider.Settings;
import android.text.InputType;
import android.text.SpannableString;
import android.text.Spanned;
import android.text.TextUtils;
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

/**
 * 单文件安卓原生输入法（类搜狗体验）
 *
 * 已实现功能：
 * 1. 设备支持：虚拟软键盘 + 蓝牙/外接物理键盘；蓝牙键盘模式下仅显示输入法状态栏与候选提示词栏
 * 2. 中文模式：微软双拼（含声母/韵母/零声母规则、简拼前缀提示、Viterbi 整句解码、词组与下一句联想、自造词词频记忆）
 * 3. 英文模式：带单词提示与前缀/纠错联想（候选词统一小写显示）
 * 4. 快捷键：
 *    - Shift + Space：切换中/英文
 *    - Tab 键：一键补全当前默认提示词（第1候选）
 *    - 数字键 1~9：直接选择当前页对应候选词
 *    - - / = 键：上一页 / 下一页翻页
 *    - Enter 键：存在未上屏输入时，直接将全部原始输入文本上屏；否则执行正常换行/发送
 *    - Ctrl + . ：切换中/英文标点
 *    - Space：中文选第1候选上屏；英文提交当前输入文本+空格
 *    - Esc：清空当前编码
 * 5. 光标跟随：通过 CursorAnchorInfo 将候选提示框自动放到光标后方/右下方，不支持光标定位的应用自动回退到底部候选栏
 */
public class SogouImeService extends InputMethodService {

    // =========================================================================
    // 1. 可调配置常量（可按需直接修改）
    // =========================================================================

    private static final String PREFS_NAME = "sogou_ime_prefs";
    private static final String PREF_USER_WORDS = "user_words_v1";

    /** 每页最多显示候选词数量（受屏幕宽度自适应，最大不超过 9 个以配合 1~9 选择） */
    private static final int MAX_PAGE_SIZE = 9;
    /** 候选栏最小保证每页数量 */
    private static final int MIN_PAGE_SIZE = 1;
    /** 虚拟键盘单行按键高度（dp） */
    private static final int KEY_ROW_HEIGHT_DP = 48;
    /** 状态与候选栏高度（dp） */
    private static final int STATUS_HEIGHT_DP = 32;
    private static final int CANDIDATE_HEIGHT_DP = 42;

    // 配色方案（类搜狗浅蓝风格）
    private static final int COLOR_BAR_BG = 0xFFF3F5F8;
    private static final int COLOR_DIVIDER = 0xFFDCE1E8;
    private static final int COLOR_KB_BG = 0xFFE6E9EE;
    private static final int COLOR_KEY_BG = 0xFFFFFFFF;
    private static final int COLOR_KEY_FUNC_BG = 0xFFD2D8E2;
    private static final int COLOR_KEY_PRESSED = 0xFFC5D5EA;
    private static final int COLOR_KEY_SHADOW = 0xFFB8C0CC;
    private static final int COLOR_ACCENT_BLUE = 0xFF2B7DE9;
    private static final int COLOR_ACCENT_GREEN = 0xFF2E9B63;
    private static final int COLOR_TEXT_DARK = 0xFF1E293B;
    private static final int COLOR_TEXT_MUTED = 0xFF64748B;
    private static final int COLOR_PILL_BG = 0xFFE3E8F0;

    // =========================================================================
    // 2. 运行时状态
    // =========================================================================

    private final StringBuilder mComposing = new StringBuilder();
    private final List<Candidate> mAllCandidates = new ArrayList<>();
    private final List<Candidate> mCurrentPageCandidates = new ArrayList<>();
    private final List<Integer> mPageStarts = new ArrayList<>();
    private int mPageIndex = 0;

    /** 输入法核心模式状态 */
    private boolean mIsChineseMode = true;       // true=微软双拼, false=English
    private boolean mChinesePunctuation = true;  // true=中文全角标点, false=英文半角标点
    private boolean mHardwareKeyboardActive = false;
    private boolean mForceShowSoftKeyboard = false;
    private boolean mForceHideSoftKeyboard = false;
    private boolean mShowCandidateExpanded = false;

    /** Shift / 大小写状态 */
    private static final int SHIFT_OFF = 0;
    private static final int SHIFT_ONCE = 1;
    private static final int SHIFT_LOCK = 2;
    private int mSoftShiftState = SHIFT_OFF;
    private boolean mHwShiftDown = false;
    private boolean mHwCtrlDown = false;

    /** 虚拟键盘子面板：0=字母(含双拼提示), 1=数字/符号 */
    private int mKeyboardLayoutMode = 0;

    /** 智能成对引号状态与智能小数点状态 */
    private boolean mQuoteDoubleOpen = true;
    private boolean mQuoteSingleOpen = true;
    private boolean mAutoSpacePending = false;
    private String mLastCommittedChinese = "";

    /** 拦截按键抬起记录，防止已处理快捷键透传 */
    private final Set<Integer> mSwallowedKeyUps = new HashSet<>();

    /** 光标跟随候选窗状态 */
    private boolean mFollowCursorEnabled = true;
    private boolean mHasValidCursorAnchor = false;
    private float mCursorScreenX = 0f;
    private float mCursorScreenTopY = 0f;
    private float mCursorScreenBottomY = 0f;
    private boolean mCursorPopupActive = false;
    private EditorInfo mCurrentEditorInfo = null;
    private PopupWindow mCursorPopup;
    private CursorCandidatePopupView mCursorPopupView;

    /** UI 视图引用（统一挂在 InputView 内，蓝牙模式下隐藏软键盘区域仅保留状态与候选栏） */
    private StatusCandidateBarView mSoftBarView;
    private LinearLayout mInputRootView;
    private SoftKeyboardView mSoftKeyboardView;
    private ExpandedCandidateView mExpandedCandidateView;

    /** 词库与引擎 */
    private final ImeEngine mEngine = new ImeEngine();
    private SharedPreferences mPrefs;

    // =========================================================================
    // 3. 生命周期与蓝牙/物理键盘检测
    // =========================================================================

    @Override
    public void onCreate() {
        super.onCreate();
        mPrefs = getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
        mEngine.ensureLoaded();
        mEngine.loadUserWords(mPrefs.getString(PREF_USER_WORDS, ""));
        refreshHardwareKeyboardStatus();
    }

    @Override
    public void onConfigurationChanged(Configuration newConfig) {
        super.onConfigurationChanged(newConfig);
        boolean prev = mHardwareKeyboardActive;
        refreshHardwareKeyboardStatus();
        if (prev != mHardwareKeyboardActive) {
            mForceShowSoftKeyboard = false;
            mForceHideSoftKeyboard = false;
            updateInputViewShown();
        }
        refreshAllBars();
    }

    @Override
    public boolean onEvaluateFullscreenMode() {
        // 永不进入全屏覆盖模式，保证在手机/蓝牙键盘下界面清爽
        return false;
    }

    @Override
    public boolean onEvaluateInputViewShown() {
        refreshHardwareKeyboardStatus();
        // 始终允许显示 InputView 容器（蓝牙键盘时通过隐藏 mSoftKeyboardView 来只展示状态栏+候选栏），
        // 避免部分 Android 机型/ROM 在返回 false 时完全不弹出 CandidatesView 导致候选框不可见。
        return true;
    }

    @Override
    public boolean onShowInputRequested(int flags, boolean configChange) {
        return true;
    }

    private boolean shouldShowSoftKeyboardKeys() {
        if (mForceShowSoftKeyboard) {
            return true;
        }
        if (mForceHideSoftKeyboard || mHardwareKeyboardActive) {
            return false;
        }
        return true;
    }

    @Override
    public View onCreateInputView() {
        mInputRootView = new LinearLayout(this);
        mInputRootView.setOrientation(LinearLayout.VERTICAL);
        mInputRootView.setBackgroundColor(COLOR_KB_BG);
        mInputRootView.setLayoutParams(new ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        mSoftBarView = new StatusCandidateBarView(this);
        mInputRootView.addView(mSoftBarView, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        mExpandedCandidateView = new ExpandedCandidateView(this);
        mExpandedCandidateView.setVisibility(View.GONE);
        mInputRootView.addView(mExpandedCandidateView, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(200)));

        mSoftKeyboardView = new SoftKeyboardView(this);
        mInputRootView.addView(mSoftKeyboardView, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        refreshAllBars();
        return mInputRootView;
    }

    @Override
    public View onCreateCandidatesView() {
        return null;
    }

    @Override
    public void onStartInput(EditorInfo attribute, boolean restarting) {
        super.onStartInput(attribute, restarting);
        mCurrentEditorInfo = attribute;
        mHasValidCursorAnchor = false;
        dismissCursorPopup();
        resetComposingState(false);
        refreshHardwareKeyboardStatus();
        mAutoSpacePending = false;
        mLastCommittedChinese = "";
        updateCandidateBarVisibility();
        requestCursorMonitor();
        refreshAllBars();
    }

    @Override
    public void onStartInputView(EditorInfo info, boolean restarting) {
        super.onStartInputView(info, restarting);
        mCurrentEditorInfo = info;
        mShowCandidateExpanded = false;
        updateCandidateBarVisibility();
        requestCursorMonitor();
        if (mSoftKeyboardView != null) {
            mSoftKeyboardView.invalidate();
        }
        refreshAllBars();
    }

    @Override
    public void onWindowShown() {
        super.onWindowShown();
        refreshHardwareKeyboardStatus();
        updateCandidateBarVisibility();
        requestCursorMonitor();
        refreshAllBars();
    }

    @Override
    public void onFinishInput() {
        super.onFinishInput();
        mHasValidCursorAnchor = false;
        mCurrentEditorInfo = null;
        dismissCursorPopup();
        resetComposingState(false);
        mShowCandidateExpanded = false;
        setCandidatesViewShown(false);
    }

    @Override
    public void onFinishInputView(boolean finishingInput) {
        super.onFinishInputView(finishingInput);
        dismissCursorPopup();
        resetComposingState(true);
    }

    @Override
    public void onDestroy() {
        dismissCursorPopup();
        super.onDestroy();
    }

    @Override
    public void onUpdateCursorAnchorInfo(CursorAnchorInfo cursorAnchorInfo) {
        super.onUpdateCursorAnchorInfo(cursorAnchorInfo);
        if (cursorAnchorInfo == null) {
            return;
        }
        float localX = cursorAnchorInfo.getInsertionMarkerHorizontal();
        float localTop = cursorAnchorInfo.getInsertionMarkerTop();
        float localBottom = cursorAnchorInfo.getInsertionMarkerBottom();
        int flags = cursorAnchorInfo.getInsertionMarkerFlags();
        boolean visible = (flags == 0) || ((flags & CursorAnchorInfo.FLAG_HAS_VISIBLE_REGION) != 0);
        if (!visible || Float.isNaN(localX) || Float.isNaN(localBottom)) {
            return;
        }
        float[] pts = new float[]{
                localX,
                Float.isNaN(localTop) ? localBottom : localTop,
                localX,
                localBottom
        };
        cursorAnchorInfo.getMatrix().mapPoints(pts);

        boolean wasPopupActive = mCursorPopupActive;
        mCursorScreenX = pts[0];
        mCursorScreenTopY = pts[1];
        mCursorScreenBottomY = pts[3];
        mHasValidCursorAnchor = true;

        if (!mAllCandidates.isEmpty() && mFollowCursorEnabled) {
            if (!wasPopupActive) {
                mCursorPopupActive = true;
                paginateCandidates();
            }
            refreshAllBars();
        }
    }

    private void requestCursorMonitor() {
        InputConnection ic = getCurrentInputConnection();
        if (ic != null) {
            ic.requestCursorUpdates(InputConnection.CURSOR_UPDATE_IMMEDIATE
                    | InputConnection.CURSOR_UPDATE_MONITOR);
        }
    }

    @Override
    public void onUpdateSelection(int oldSelStart, int oldSelEnd,
                                  int newSelStart, int newSelEnd,
                                  int candidatesStart, int candidatesEnd) {
        super.onUpdateSelection(oldSelStart, oldSelEnd, newSelStart, newSelEnd, candidatesStart, candidatesEnd);
        if (mComposing.length() > 0 && (newSelStart != candidatesEnd || newSelEnd != candidatesEnd)) {
            if (candidatesStart != -1 && candidatesEnd != -1) {
                mComposing.setLength(0);
                mAllCandidates.clear();
                mCurrentPageCandidates.clear();
                mPageIndex = 0;
                refreshAllBars();
            }
        }
    }

    /**
     * 检测是否处于物理/蓝牙键盘连接状态。
     * 同时检测系统 Configuration 以及 InputManager 物理全键盘设备，兼容各类 Android ROM。
     */
    private void refreshHardwareKeyboardStatus() {
        Configuration config = getResources().getConfiguration();
        boolean byConfig = (config.keyboard != Configuration.KEYBOARD_NOKEYS
                && config.keyboard != Configuration.KEYBOARD_UNDEFINED
                && config.hardKeyboardHidden == Configuration.HARDKEYBOARDHIDDEN_NO);

        boolean byDevice = false;
        try {
            InputManager im = (InputManager) getSystemService(Context.INPUT_SERVICE);
            if (im != null) {
                for (int id : im.getInputDeviceIds()) {
                    InputDevice dev = im.getInputDevice(id);
                    if (dev != null && !dev.isVirtual()
                            && dev.getKeyboardType() == InputDevice.KEYBOARD_TYPE_ALPHABETIC) {
                        byDevice = true;
                        break;
                    }
                }
            }
        } catch (Exception ignored) {
        }
        mHardwareKeyboardActive = byConfig || byDevice;
    }

    private void updateCandidateBarVisibility() {
        setCandidatesViewShown(false);
        if (mSoftKeyboardView != null) {
            mSoftKeyboardView.setVisibility(
                    (shouldShowSoftKeyboardKeys() && !mShowCandidateExpanded) ? View.VISIBLE : View.GONE);
        }
    }

    private void toggleKeyboardVisibilityMode() {
        if (shouldShowSoftKeyboardKeys()) {
            mForceShowSoftKeyboard = false;
            mForceHideSoftKeyboard = true;
        } else {
            mForceHideSoftKeyboard = false;
            mForceShowSoftKeyboard = true;
        }
        updateCandidateBarVisibility();
        refreshAllBars();
    }

    private void openImeSettingsPage() {
        Intent intent = new Intent(this, MainActivity.class);
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        startActivity(intent);
    }

    // =========================================================================
    // 4. 蓝牙/物理键盘事件处理
    // =========================================================================

    @Override
    public boolean onKeyDown(int keyCode, KeyEvent event) {
        // 如果收到非虚拟按键事件，立即识别为蓝牙/外接键盘已激活
        if (event.getDeviceId() > 0) {
            InputDevice dev = event.getDevice();
            if (dev != null && !dev.isVirtual() && !mHardwareKeyboardActive) {
                mHardwareKeyboardActive = true;
                mForceShowSoftKeyboard = false;
                updateCandidateBarVisibility();
            }
        }
        // 确保蓝牙键盘敲击时输入法状态栏窗口保持唤醒
        if (!isInputViewShown()) {
            requestShowSelf(0);
        }

        if (keyCode == KeyEvent.KEYCODE_SHIFT_LEFT || keyCode == KeyEvent.KEYCODE_SHIFT_RIGHT) {
            mHwShiftDown = true;
            refreshAllBars();
            return super.onKeyDown(keyCode, event);
        }
        if (keyCode == KeyEvent.KEYCODE_CTRL_LEFT || keyCode == KeyEvent.KEYCODE_CTRL_RIGHT) {
            mHwCtrlDown = true;
            return super.onKeyDown(keyCode, event);
        }

        boolean shiftPressed = mHwShiftDown || event.isShiftPressed();
        boolean ctrlPressed = mHwCtrlDown || event.isCtrlPressed();
        boolean altOrMeta = event.isAltPressed() || event.isMetaPressed();

        // 系统快捷键（Ctrl+C / Ctrl+V / Alt+Tab 等）直接放行，但 Ctrl+. 切换中英标点
        if (ctrlPressed) {
            if (keyCode == KeyEvent.KEYCODE_PERIOD) {
                mChinesePunctuation = !mChinesePunctuation;
                refreshAllBars();
                swallow(keyCode);
                return true;
            }
            return super.onKeyDown(keyCode, event);
        }
        if (altOrMeta) {
            return super.onKeyDown(keyCode, event);
        }

        // 1) Shift + Space：切换中英文
        if (keyCode == KeyEvent.KEYCODE_SPACE && shiftPressed) {
            handleModeToggleFromShortcut();
            swallow(keyCode);
            return true;
        }

        // 2) Enter：有未上屏输入时，直接将全部输入文本上屏
        if (keyCode == KeyEvent.KEYCODE_ENTER || keyCode == KeyEvent.KEYCODE_NUMPAD_ENTER) {
            if (mComposing.length() > 0) {
                commitRawComposingDirectly();
                swallow(keyCode);
                return true;
            }
            return super.onKeyDown(keyCode, event);
        }

        // 3) Escape：清空当前未上屏输入
        if (keyCode == KeyEvent.KEYCODE_ESCAPE) {
            if (mComposing.length() > 0) {
                resetComposingState(true);
                swallow(keyCode);
                return true;
            }
            return super.onKeyDown(keyCode, event);
        }

        // 4) Backspace：优先删除编码缓冲
        if (keyCode == KeyEvent.KEYCODE_DEL) {
            if (mComposing.length() > 0) {
                handleBackspace();
                swallow(keyCode);
                return true;
            }
            return super.onKeyDown(keyCode, event);
        }

        // 4.5) Tab：一键补全当前默认提示词（第1候选）
        if (keyCode == KeyEvent.KEYCODE_TAB && !shiftPressed) {
            if (handleTabCompletion()) {
                swallow(keyCode);
                return true;
            }
            return super.onKeyDown(keyCode, event);
        }

        // 5) 存在未上屏编码时的候选词数字选择 & - = 分页 & Space 上屏
        if (mComposing.length() > 0) {
            int digit = mapKeyCodeToDigit1To9(keyCode);
            if (digit >= 1 && !shiftPressed) {
                int idx = digit - 1;
                if (idx < mCurrentPageCandidates.size()) {
                    selectCandidate(mCurrentPageCandidates.get(idx));
                } else if (!mCurrentPageCandidates.isEmpty()) {
                    // 超出本页条数时，上屏当前第1候选并追加该数字（与搜狗一致）
                    selectCandidate(mCurrentPageCandidates.get(0));
                    commitCharWithSmartState((char) ('0' + digit));
                }
                swallow(keyCode);
                return true;
            }

            if (keyCode == KeyEvent.KEYCODE_MINUS && !shiftPressed) {
                prevPage();
                swallow(keyCode);
                return true;
            }

            if (keyCode == KeyEvent.KEYCODE_EQUALS && !shiftPressed) {
                nextPage();
                swallow(keyCode);
                return true;
            }

            if (keyCode == KeyEvent.KEYCODE_PAGE_UP) {
                prevPage();
                swallow(keyCode);
                return true;
            }

            if (keyCode == KeyEvent.KEYCODE_PAGE_DOWN) {
                nextPage();
                swallow(keyCode);
                return true;
            }

            if (keyCode == KeyEvent.KEYCODE_SPACE) {
                handleSpaceKey();
                swallow(keyCode);
                return true;
            }
        }

        // 6) 字母键 A-Z
        if (keyCode >= KeyEvent.KEYCODE_A && keyCode <= KeyEvent.KEYCODE_Z) {
            char lower = (char) ('a' + (keyCode - KeyEvent.KEYCODE_A));
            boolean upper = shiftPressed ^ event.isCapsLockOn();
            if (mIsChineseMode) {
                // 中文模式下 Shift+字母 且当前无编码时，直接输出大写字母方便中英混输
                if (shiftPressed && mComposing.length() == 0) {
                    commitTextDirect(String.valueOf(Character.toUpperCase(lower)));
                } else {
                    appendComposingChar(lower);
                }
            } else {
                appendComposingChar(upper ? Character.toUpperCase(lower) : lower);
            }
            swallow(keyCode);
            return true;
        }

        // 7) 微软双拼中的 ';' 键（韵母 ing 键位）以及英文模式下的撇号 '''
        if (keyCode == KeyEvent.KEYCODE_SEMICOLON && !shiftPressed) {
            if (mIsChineseMode && mComposing.length() > 0 && mEngine.canAppendSemicolonShuangpin(mComposing.toString())) {
                appendComposingChar(';');
                swallow(keyCode);
                return true;
            }
        }
        if (keyCode == KeyEvent.KEYCODE_APOSTROPHE && !shiftPressed) {
            if (!mIsChineseMode && mComposing.length() > 0) {
                appendComposingChar('\'');
                swallow(keyCode);
                return true;
            }
        }

        // 8) 空格（空编码时）
        if (keyCode == KeyEvent.KEYCODE_SPACE) {
            handleSpaceKey();
            swallow(keyCode);
            return true;
        }

        // 9) 标点符号键（处理中文全角标点与候选自动顶字上屏）
        int unicode = event.getUnicodeChar(event.getMetaState());
        if (unicode >= 32 && unicode <= 126) {
            char ch = (char) unicode;
            if (!Character.isLetterOrDigit(ch)) {
                handleSymbolInput(ch);
                swallow(keyCode);
                return true;
            } else if (Character.isDigit(ch)) {
                // 空编码状态下输入数字（如 0 或 1-9）
                mAutoSpacePending = false;
                commitCharWithSmartState(ch);
                swallow(keyCode);
                return true;
            }
        }

        return super.onKeyDown(keyCode, event);
    }

    @Override
    public boolean onKeyUp(int keyCode, KeyEvent event) {
        if (keyCode == KeyEvent.KEYCODE_SHIFT_LEFT || keyCode == KeyEvent.KEYCODE_SHIFT_RIGHT) {
            mHwShiftDown = false;
            refreshAllBars();
        } else if (keyCode == KeyEvent.KEYCODE_CTRL_LEFT || keyCode == KeyEvent.KEYCODE_CTRL_RIGHT) {
            mHwCtrlDown = false;
        }
        if (mSwallowedKeyUps.remove(keyCode)) {
            return true;
        }
        return super.onKeyUp(keyCode, event);
    }

    private void swallow(int keyCode) {
        mSwallowedKeyUps.add(keyCode);
    }

    private int mapKeyCodeToDigit1To9(int keyCode) {
        if (keyCode >= KeyEvent.KEYCODE_1 && keyCode <= KeyEvent.KEYCODE_9) {
            return keyCode - KeyEvent.KEYCODE_1 + 1;
        }
        if (keyCode >= KeyEvent.KEYCODE_NUMPAD_1 && keyCode <= KeyEvent.KEYCODE_NUMPAD_9) {
            return keyCode - KeyEvent.KEYCODE_NUMPAD_1 + 1;
        }
        return -1;
    }

    // =========================================================================
    // 5. 核心输入、候选词生成、分页与上屏逻辑
    // =========================================================================

    private void handleModeToggleFromShortcut() {
        if (mComposing.length() > 0) {
            commitRawComposingDirectly();
        }
        toggleChineseEnglishMode();
    }

    private void toggleChineseEnglishMode() {
        if (mComposing.length() > 0) {
            commitRawComposingDirectly();
        }
        mIsChineseMode = !mIsChineseMode;
        mSoftShiftState = SHIFT_OFF;
        mAutoSpacePending = false;
        mAllCandidates.clear();
        mCurrentPageCandidates.clear();
        mPageIndex = 0;
        if (mSoftKeyboardView != null) {
            mSoftKeyboardView.invalidate();
        }
        refreshAllBars();
    }

    private void togglePunctuationMode() {
        mChinesePunctuation = !mChinesePunctuation;
        refreshAllBars();
    }

    private void appendComposingChar(char ch) {
        if (!mHasValidCursorAnchor) {
            requestCursorMonitor();
        }
        mAutoSpacePending = false;
        mComposing.append(ch);
        updateComposingTextInEditor();
        recomputeCandidates();
    }

    /**
     * Tab 补全默认提示词：
     * - 存在未上屏编码时，直接选中第1候选词上屏
     * - 空编码但有下一词联想提示且非密码/单行跳转框时，补全默认联想词
     */
    private boolean handleTabCompletion() {
        Candidate defaultCand = getDefaultPromptCandidate();
        if (mComposing.length() > 0) {
            if (defaultCand != null) {
                selectCandidate(defaultCand);
            } else {
                commitRawComposingDirectly();
            }
            return true;
        }
        if (defaultCand != null && shouldAllowTabNextWord()) {
            selectCandidate(defaultCand);
            return true;
        }
        return false;
    }

    private Candidate getDefaultPromptCandidate() {
        if (!mCurrentPageCandidates.isEmpty()) {
            return mCurrentPageCandidates.get(0);
        }
        if (!mAllCandidates.isEmpty()) {
            return mAllCandidates.get(0);
        }
        return null;
    }

    private boolean shouldAllowTabNextWord() {
        if (mCurrentEditorInfo == null) {
            return true;
        }
        int variation = mCurrentEditorInfo.inputType & InputType.TYPE_MASK_VARIATION;
        if (variation == InputType.TYPE_TEXT_VARIATION_PASSWORD
                || variation == InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD
                || variation == InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD) {
            return false;
        }
        int action = mCurrentEditorInfo.imeOptions & EditorInfo.IME_MASK_ACTION;
        boolean multiLine = (mCurrentEditorInfo.inputType & InputType.TYPE_TEXT_FLAG_MULTI_LINE) != 0;
        return multiLine || action != EditorInfo.IME_ACTION_NEXT;
    }

    private void toggleFollowCursorMode() {
        mFollowCursorEnabled = !mFollowCursorEnabled;
        if (!mFollowCursorEnabled) {
            dismissCursorPopup();
        } else {
            requestCursorMonitor();
        }
        paginateCandidates();
        refreshAllBars();
    }

    private void handleBackspace() {
        if (mComposing.length() > 0) {
            mComposing.deleteCharAt(mComposing.length() - 1);
            if (mComposing.length() == 0) {
                resetComposingState(true);
            } else {
                updateComposingTextInEditor();
                recomputeCandidates();
            }
            return;
        }
        mAutoSpacePending = false;
        InputConnection ic = getCurrentInputConnection();
        if (ic != null) {
            CharSequence selected = ic.getSelectedText(0);
            if (!TextUtils.isEmpty(selected)) {
                ic.commitText("", 1);
            } else {
                ic.deleteSurroundingText(1, 0);
            }
        }
        if (mIsChineseMode) {
            mLastCommittedChinese = "";
            recomputeNextWordSuggestions();
        }
    }

    private void handleSpaceKey() {
        if (mComposing.length() == 0) {
            mAutoSpacePending = false;
            commitTextDirect(" ");
            return;
        }
        if (mIsChineseMode) {
            if (!mCurrentPageCandidates.isEmpty()) {
                selectCandidate(mCurrentPageCandidates.get(0));
            } else if (!mAllCandidates.isEmpty()) {
                selectCandidate(mAllCandidates.get(0));
            } else {
                commitRawComposingDirectly();
            }
        } else {
            // 英文模式按空格：保留用户实际输入文本上屏并加空格，避免强行误纠错；需要提示词可直接按数字键 1~9 选择
            String raw = mComposing.toString();
            commitTextDirect(raw + " ");
            mComposing.setLength(0);
            mAllCandidates.clear();
            mCurrentPageCandidates.clear();
            mPageIndex = 0;
            mEngine.learnEnglishWord(raw.toLowerCase(Locale.ROOT));
            refreshAllBars();
        }
    }

    /**
     * 回车键直接全部输入文本上屏
     */
    private void commitRawComposingDirectly() {
        if (mComposing.length() == 0) {
            return;
        }
        String raw = mComposing.toString();
        mComposing.setLength(0);
        mAllCandidates.clear();
        mCurrentPageCandidates.clear();
        mPageIndex = 0;
        mShowCandidateExpanded = false;
        mAutoSpacePending = false;

        InputConnection ic = getCurrentInputConnection();
        if (ic != null) {
            ic.commitText(raw, 1);
            ic.finishComposingText();
        }
        refreshAllBars();
    }

    private void handleSymbolInput(char asciiSymbol) {
        if (mComposing.length() > 0) {
            if (mIsChineseMode && !mAllCandidates.isEmpty()) {
                Candidate top = !mCurrentPageCandidates.isEmpty()
                        ? mCurrentPageCandidates.get(0) : mAllCandidates.get(0);
                commitCandidateInternal(top, true);
            } else {
                commitRawComposingDirectly();
            }
        }

        // 英文刚通过候选词自动追加过空格，紧跟标点时自动收回多余空格
        if (mAutoSpacePending && (asciiSymbol == ',' || asciiSymbol == '.'
                || asciiSymbol == '!' || asciiSymbol == '?' || asciiSymbol == ';'
                || asciiSymbol == ':' || asciiSymbol == ')')) {
            InputConnection ic = getCurrentInputConnection();
            if (ic != null) {
                CharSequence before = ic.getTextBeforeCursor(1, 0);
                if (before != null && " ".contentEquals(before)) {
                    ic.deleteSurroundingText(1, 0);
                }
            }
        }
        mAutoSpacePending = false;

        String output = convertPunctuationIfNeeded(asciiSymbol);
        commitTextDirect(output);
    }

    private String convertPunctuationIfNeeded(char ch) {
        if (!mIsChineseMode || !mChinesePunctuation) {
            return String.valueOf(ch);
        }
        switch (ch) {
            case ',': return "，";
            case '.': {
                // 智能小数点：前一个字符是数字时输出英文句点 '.'
                InputConnection ic = getCurrentInputConnection();
                if (ic != null) {
                    CharSequence prev = ic.getTextBeforeCursor(1, 0);
                    if (prev != null && prev.length() == 1 && Character.isDigit(prev.charAt(0))) {
                        return ".";
                    }
                }
                return "。";
            }
            case '?': return "？";
            case '!': return "！";
            case ':': return "：";
            case ';': return "；";
            case '(': return "（";
            case ')': return "）";
            case '<': return "《";
            case '>': return "》";
            case '\\': return "、";
            case '^': return "……";
            case '_': return "——";
            case '~': return "～";
            case '"': {
                String res = mQuoteDoubleOpen ? "“" : "”";
                mQuoteDoubleOpen = !mQuoteDoubleOpen;
                return res;
            }
            case '\'': {
                String res = mQuoteSingleOpen ? "‘" : "’";
                mQuoteSingleOpen = !mQuoteSingleOpen;
                return res;
            }
            default:
                return String.valueOf(ch);
        }
    }

    private void commitCharWithSmartState(char ch) {
        mAutoSpacePending = false;
        commitTextDirect(String.valueOf(ch));
    }

    private void commitTextDirect(String text) {
        InputConnection ic = getCurrentInputConnection();
        if (ic != null) {
            ic.commitText(text, 1);
        }
    }

    private void updateComposingTextInEditor() {
        InputConnection ic = getCurrentInputConnection();
        if (ic != null) {
            SpannableString ss = new SpannableString(mComposing.toString());
            ss.setSpan(new UnderlineSpan(), 0, ss.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            ic.setComposingText(ss, 1);
        }
    }

    private void resetComposingState(boolean finishInEditor) {
        mComposing.setLength(0);
        mAllCandidates.clear();
        mCurrentPageCandidates.clear();
        mPageStarts.clear();
        mPageIndex = 0;
        mShowCandidateExpanded = false;
        if (finishInEditor) {
            InputConnection ic = getCurrentInputConnection();
            if (ic != null) {
                ic.finishComposingText();
            }
        }
        refreshAllBars();
    }

    private void recomputeCandidates() {
        mAllCandidates.clear();
        mPageIndex = 0;
        String query = mComposing.toString();
        if (query.isEmpty()) {
            recomputeNextWordSuggestions();
            return;
        }
        if (mIsChineseMode) {
            mAllCandidates.addAll(mEngine.queryChineseShuangpin(query));
        } else {
            mAllCandidates.addAll(mEngine.queryEnglish(query));
        }
        paginateCandidates();
        refreshAllBars();
    }

    private void recomputeNextWordSuggestions() {
        mAllCandidates.clear();
        mPageIndex = 0;
        if (mIsChineseMode && !mLastCommittedChinese.isEmpty()) {
            mAllCandidates.addAll(mEngine.queryNextChineseSuggestions(mLastCommittedChinese));
        }
        paginateCandidates();
        refreshAllBars();
    }

    private void selectCandidate(Candidate cand) {
        commitCandidateInternal(cand, false);
    }

    private void commitCandidateInternal(Candidate cand, boolean fromPunctuation) {
        if (cand == null) {
            return;
        }
        InputConnection ic = getCurrentInputConnection();
        if (mIsChineseMode) {
            if (ic != null) {
                ic.commitText(cand.text, 1);
            }
            if (cand.consumedKeys > 0 && cand.consumedKeys <= mComposing.length()) {
                String consumedCode = mComposing.substring(0, cand.consumedKeys);
                mEngine.learnChinesePhrase(consumedCode, cand.text);
                saveUserWords();
                mComposing.delete(0, cand.consumedKeys);
            } else {
                mComposing.setLength(0);
            }
            mLastCommittedChinese = cand.text;
            mAutoSpacePending = false;

            if (mComposing.length() > 0 && !fromPunctuation) {
                updateComposingTextInEditor();
                recomputeCandidates();
            } else {
                if (ic != null) {
                    ic.finishComposingText();
                }
                mComposing.setLength(0);
                mShowCandidateExpanded = false;
                if (!fromPunctuation) {
                    recomputeNextWordSuggestions();
                } else {
                    mAllCandidates.clear();
                    paginateCandidates();
                    refreshAllBars();
                }
            }
        } else {
            // 英文模式：候选词统一为小写，选中后直接上屏并附带空格
            String out = cand.text.toLowerCase(Locale.ROOT);
            if (ic != null) {
                ic.commitText(fromPunctuation ? out : (out + " "), 1);
                ic.finishComposingText();
            }
            mEngine.learnEnglishWord(out);
            mComposing.setLength(0);
            mAllCandidates.clear();
            mCurrentPageCandidates.clear();
            mPageIndex = 0;
            mShowCandidateExpanded = false;
            mAutoSpacePending = !fromPunctuation;
            refreshAllBars();
        }
    }

    private void prevPage() {
        if (mPageIndex > 0) {
            mPageIndex--;
            applyCurrentPageSlice();
            refreshAllBars();
        }
    }

    private void nextPage() {
        if (mPageIndex + 1 < mPageStarts.size()) {
            mPageIndex++;
            applyCurrentPageSlice();
            refreshAllBars();
        }
    }

    private boolean hasPrevPage() {
        return mPageIndex > 0;
    }

    private boolean hasNextPage() {
        return mPageIndex + 1 < mPageStarts.size();
    }

    /**
     * 基于当前候选栏可用宽度计算分页边界，保证每页 1..9 条不截断、不溢出，
     * 与键盘数字键 1..9 一一对应。
     */
    private void paginateCandidates() {
        mPageStarts.clear();
        mCurrentPageCandidates.clear();
        if (mAllCandidates.isEmpty()) {
            return;
        }

        int barWidthPx = getActiveCandidateBarWidthPx();
        Paint paint = new Paint();
        paint.setTextSize(sp(16));

        int idx = 0;
        while (idx < mAllCandidates.size()) {
            mPageStarts.add(idx);
            int usedWidth = 0;
            int countOnPage = 0;
            while (idx < mAllCandidates.size() && countOnPage < MAX_PAGE_SIZE) {
                Candidate c = mAllCandidates.get(idx);
                String badge = (countOnPage + 1) + ".";
                int itemWidth = (int) Math.ceil(paint.measureText(badge + c.text)) + dp(22);
                if (countOnPage >= MIN_PAGE_SIZE && usedWidth + itemWidth > barWidthPx) {
                    break;
                }
                usedWidth += itemWidth;
                countOnPage++;
                idx++;
            }
        }

        if (mPageIndex >= mPageStarts.size()) {
            mPageIndex = Math.max(0, mPageStarts.size() - 1);
        }
        applyCurrentPageSlice();
    }

    private void applyCurrentPageSlice() {
        mCurrentPageCandidates.clear();
        if (mPageStarts.isEmpty()) {
            return;
        }
        int start = mPageStarts.get(mPageIndex);
        int end = (mPageIndex + 1 < mPageStarts.size()) ? mPageStarts.get(mPageIndex + 1) : mAllCandidates.size();
        for (int i = start; i < end; i++) {
            mCurrentPageCandidates.add(mAllCandidates.get(i));
        }
    }

    private boolean canUseCursorPopup() {
        return mFollowCursorEnabled && mHasValidCursorAnchor && !mShowCandidateExpanded;
    }

    private int getMaxCursorPopupWidthPx() {
        DisplayMetrics dm = getResources().getDisplayMetrics();
        return Math.min(dm.widthPixels - dp(20), dp(350));
    }

    private int getActiveCandidateBarWidthPx() {
        DisplayMetrics dm = getResources().getDisplayMetrics();
        if (canUseCursorPopup()) {
            return Math.max(dp(160), getMaxCursorPopupWidthPx() - dp(76));
        }
        int screenW = dm.widthPixels;
        // 预留右侧分页按钮 < > 与展开按钮 ⌄ 的宽度
        int reserved = dp(96);
        return Math.max(dp(180), screenW - reserved);
    }

    private void refreshAllBars() {
        boolean prevPopupActive = mCursorPopupActive;
        updateCursorPopup();
        if (prevPopupActive != mCursorPopupActive && !mAllCandidates.isEmpty()) {
            paginateCandidates();
            if (mCursorPopupActive && mCursorPopupView != null) {
                mCursorPopupView.refresh();
                repositionCursorPopup();
            }
        }
        if (mSoftBarView != null) {
            mSoftBarView.refresh();
        }
        if (mExpandedCandidateView != null) {
            mExpandedCandidateView.setVisibility(mShowCandidateExpanded && !mAllCandidates.isEmpty()
                    ? View.VISIBLE : View.GONE);
            if (mShowCandidateExpanded) {
                mExpandedCandidateView.refresh();
            }
        }
        if (mSoftKeyboardView != null) {
            mSoftKeyboardView.setVisibility(
                    (shouldShowSoftKeyboardKeys() && !mShowCandidateExpanded) ? View.VISIBLE : View.GONE);
            mSoftKeyboardView.invalidate();
        }
    }

    private View getActivePopupAnchorView() {
        return mSoftBarView != null ? mSoftBarView : mInputRootView;
    }

    private void updateCursorPopup() {
        if (!canUseCursorPopup() || mAllCandidates.isEmpty()) {
            dismissCursorPopup();
            return;
        }
        View anchor = getActivePopupAnchorView();
        if (anchor == null || anchor.getWindowToken() == null || !anchor.isAttachedToWindow()) {
            mCursorPopupActive = false;
            if (anchor != null) {
                anchor.post(this::refreshAllBars);
            }
            return;
        }

        if (mCursorPopup == null) {
            mCursorPopupView = new CursorCandidatePopupView(this);
            mCursorPopup = new PopupWindow(mCursorPopupView,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    false);
            mCursorPopup.setTouchable(true);
            mCursorPopup.setOutsideTouchable(false);
            mCursorPopup.setInputMethodMode(PopupWindow.INPUT_METHOD_NOT_NEEDED);
            mCursorPopup.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
            mCursorPopup.setAttachedInDecor(false);
            mCursorPopup.setClippingEnabled(true);
            if (Build.VERSION.SDK_INT >= 29) {
                mCursorPopup.setIsLaidOutInScreen(true);
                mCursorPopup.setIsClippedToScreen(true);
            }
            mCursorPopup.setElevation(dp(8));
        }

        mCursorPopupActive = true;
        mCursorPopupView.refresh();
        repositionCursorPopup();
    }

    private void repositionCursorPopup() {
        if (mCursorPopup == null || mCursorPopupView == null || !mCursorPopupActive) {
            return;
        }
        View anchor = getActivePopupAnchorView();
        if (anchor == null || anchor.getWindowToken() == null || !anchor.isAttachedToWindow()) {
            return;
        }

        DisplayMetrics dm = getResources().getDisplayMetrics();
        int screenW = dm.widthPixels;
        int screenH = dm.heightPixels;
        int maxW = getMaxCursorPopupWidthPx();

        mCursorPopupView.measure(
                View.MeasureSpec.makeMeasureSpec(maxW, View.MeasureSpec.AT_MOST),
                View.MeasureSpec.makeMeasureSpec(screenH / 2, View.MeasureSpec.AT_MOST));
        int popupW = Math.max(dp(150), Math.min(maxW, mCursorPopupView.getMeasuredWidth()));
        int popupH = Math.max(dp(44), mCursorPopupView.getMeasuredHeight());

        // 放到光标后方（右下方），右边界不足时自动向左对齐，下方被键盘/底部遮挡时自动翻到光标上方
        int x = Math.round(mCursorScreenX) + dp(6);
        int maxX = Math.max(dp(6), screenW - popupW - dp(6));
        if (x > maxX) {
            x = maxX;
        }
        if (x < dp(6)) {
            x = dp(6);
        }

        int reservedBottom = dp(48);
        if (mInputRootView != null && mInputRootView.getHeight() > 0) {
            reservedBottom = mInputRootView.getHeight() + dp(6);
        }
        int availableBottomY = screenH - reservedBottom;

        int belowY = Math.round(mCursorScreenBottomY) + dp(4);
        int aboveY = Math.round(mCursorScreenTopY) - popupH - dp(4);
        int y = (belowY + popupH <= availableBottomY) ? belowY : Math.max(dp(24), aboveY);

        if (!mCursorPopup.isShowing()) {
            mCursorPopup.setWidth(popupW);
            mCursorPopup.setHeight(popupH);
            mCursorPopup.showAtLocation(anchor, Gravity.TOP | Gravity.START, x, y);
        } else {
            mCursorPopup.update(x, y, popupW, popupH);
        }
    }

    private void dismissCursorPopup() {
        mCursorPopupActive = false;
        if (mCursorPopup != null && mCursorPopup.isShowing()) {
            try {
                mCursorPopup.dismiss();
            } catch (Exception ignored) {
            }
        }
    }

    private void saveUserWords() {
        if (mPrefs != null) {
            mPrefs.edit().putString(PREF_USER_WORDS, mEngine.exportUserWords()).apply();
        }
    }

    // =========================================================================
    // 6. 候选数据结构 & 微软双拼 + 英文提示词引擎
    // =========================================================================

    private static final class Candidate {
        final String text;
        final int consumedKeys;
        final int score;
        final boolean isSentenceOrPhrase;

        Candidate(String text, int consumedKeys, int score, boolean isSentenceOrPhrase) {
            this.text = text;
            this.consumedKeys = consumedKeys;
            this.score = score;
            this.isSentenceOrPhrase = isSentenceOrPhrase;
        }
    }

    private static final class WordEntry {
        final String word;
        final String pinyinJoined; // 用 "'" 分隔，如 "jin'tian"
        final int freq;

        WordEntry(String word, String pinyinJoined, int freq) {
            this.word = word;
            this.pinyinJoined = pinyinJoined;
            this.freq = freq;
        }
    }

    private static final class CharEntry {
        final String ch;
        final int freq;

        CharEntry(String ch, int freq) {
            this.ch = ch;
            this.freq = freq;
        }
    }

    private static final class EnEntry {
        final String word;
        int freq;

        EnEntry(String word, int freq) {
            this.word = word;
            this.freq = freq;
        }
    }

    /**
     * 内置输入法引擎：
     * - 微软双拼全表映射（声母 zh=v, ch=i, sh=u; 韵母全映射 + 零声母 o 引导）
     * - Viterbi 动态规划整句解码
     * - 下一词/句子联想
     * - 英文前缀提示 & 纠错（全小写展示）
     */
    private static final class ImeEngine {
        private boolean mLoaded = false;

        /** 所有合法标准全拼集合 */
        private final Set<String> mValidPinyins = new HashSet<>();
        /** 全拼 -> 汉字列表（按词频降序） */
        private final Map<String, List<CharEntry>> mPinyinChars = new HashMap<>();
        /** 完整拼音串（如 "jin'tian"） -> 词条/句子列表 */
        private final Map<String, List<WordEntry>> mPinyinWords = new HashMap<>();
        /** 首音节 -> 词条列表（用于尾部奇数半音节简拼提示，如输入 jnt 时提示 今天） */
        private final Map<String, List<WordEntry>> mFirstSyllableWords = new HashMap<>();
        /** 上文词 -> 联想下一词/句列表 */
        private final Map<String, List<String>> mNextSuggestions = new HashMap<>();
        /** 用户自造词/调频记忆：双拼串 -> (词 -> 额外加权) */
        private final LinkedHashMap<String, LinkedHashMap<String, Integer>> mUserLearned =
                new LinkedHashMap<>(64, 0.75f, true);

        /** 英文词库（统一小写） */
        private final List<EnEntry> mEnWords = new ArrayList<>();
        private final Map<String, EnEntry> mEnLookup = new HashMap<>();

        /** 微软双拼韵母键 -> 候选韵母数组 */
        private static final Map<Character, String[]> MS_FINALS = new HashMap<>();
        static {
            MS_FINALS.put('a', new String[]{"a"});
            MS_FINALS.put('b', new String[]{"ou"});
            MS_FINALS.put('c', new String[]{"iao"});
            MS_FINALS.put('d', new String[]{"iang", "uang"});
            MS_FINALS.put('e', new String[]{"e"});
            MS_FINALS.put('f', new String[]{"en"});
            MS_FINALS.put('g', new String[]{"eng"});
            MS_FINALS.put('h', new String[]{"ang"});
            MS_FINALS.put('i', new String[]{"i"});
            MS_FINALS.put('j', new String[]{"an"});
            MS_FINALS.put('k', new String[]{"ao"});
            MS_FINALS.put('l', new String[]{"ai"});
            MS_FINALS.put('m', new String[]{"ian"});
            MS_FINALS.put('n', new String[]{"in"});
            MS_FINALS.put('o', new String[]{"o", "uo"});
            MS_FINALS.put('p', new String[]{"un"});
            MS_FINALS.put('q', new String[]{"iu"});
            MS_FINALS.put('r', new String[]{"uan", "er"});
            MS_FINALS.put('s', new String[]{"ong", "iong"});
            MS_FINALS.put('t', new String[]{"ue", "ve"});
            MS_FINALS.put('u', new String[]{"u"});
            MS_FINALS.put('v', new String[]{"ui", "v"});
            MS_FINALS.put('w', new String[]{"ia", "ua"});
            MS_FINALS.put('x', new String[]{"ie"});
            MS_FINALS.put('y', new String[]{"uai", "ing"});
            MS_FINALS.put(';', new String[]{"ing"});
            MS_FINALS.put('z', new String[]{"ei"});
        }

        synchronized void ensureLoaded() {
            if (mLoaded) {
                return;
            }
            loadZhChars();
            loadZhWordsAndSentences();
            loadNextSuggestions();
            loadEnWords();
            sortDictionaries();
            mLoaded = true;
        }

        private void sortDictionaries() {
            Comparator<CharEntry> charCmp = (a, b) -> Integer.compare(b.freq, a.freq);
            for (List<CharEntry> list : mPinyinChars.values()) {
                Collections.sort(list, charCmp);
            }
            Comparator<WordEntry> wordCmp = (a, b) -> Integer.compare(b.freq, a.freq);
            for (List<WordEntry> list : mPinyinWords.values()) {
                Collections.sort(list, wordCmp);
            }
            for (List<WordEntry> list : mFirstSyllableWords.values()) {
                Collections.sort(list, wordCmp);
            }
            Collections.sort(mEnWords, (a, b) -> Integer.compare(b.freq, a.freq));
        }

        boolean canAppendSemicolonShuangpin(String currentComposing) {
            if (currentComposing.length() % 2 != 1) {
                return false;
            }
            char initial = Character.toLowerCase(currentComposing.charAt(currentComposing.length() - 1));
            return !decodePair(initial, ';').isEmpty();
        }

        /**
         * 将微软双拼双字符（声母键 + 韵母键）解码为合法全拼列表
         */
        List<String> decodePair(char c1, char c2) {
            c1 = Character.toLowerCase(c1);
            c2 = Character.toLowerCase(c2);
            List<String> out = new ArrayList<>(2);

            // 1. 微软双拼零声母规则：o + 韵母键
            if (c1 == 'o') {
                String[] finals = MS_FINALS.get(c2);
                if (finals != null) {
                    for (String f : finals) {
                        if (mValidPinyins.contains(f)) {
                            out.add(f);
                        }
                    }
                }
                if (c2 == 'u' && mValidPinyins.contains("ou") && !out.contains("ou")) {
                    out.add("ou");
                }
                return out;
            }

            // 兼容自然零声母双拼输入：aa->a, ee->e, ai->ai, an->an, ao->ao, ei->ei, en->en, er->er
            if (c1 == 'a' || c1 == 'e') {
                String direct = "" + c1 + c2;
                if (c1 == c2) {
                    String single = String.valueOf(c1);
                    if (mValidPinyins.contains(single)) {
                        out.add(single);
                    }
                } else if (mValidPinyins.contains(direct)) {
                    out.add(direct);
                }
                if (c1 == 'a' && c2 == 'h' && mValidPinyins.contains("ang")) {
                    out.add("ang");
                }
                if (c1 == 'e' && c2 == 'g' && mValidPinyins.contains("eng")) {
                    out.add("eng");
                }
                return out;
            }

            // 2. 普通声母 + 韵母
            String initial;
            if (c1 == 'v') {
                initial = "zh";
            } else if (c1 == 'i') {
                initial = "ch";
            } else if (c1 == 'u') {
                initial = "sh";
            } else if (c1 >= 'a' && c1 <= 'z') {
                initial = String.valueOf(c1);
            } else {
                return out;
            }

            String[] finals = MS_FINALS.get(c2);
            if (finals == null) {
                return out;
            }
            for (String f : finals) {
                String py = initial + f;
                if (mValidPinyins.contains(py)) {
                    out.add(py);
                } else if (f.equals("ve") && mValidPinyins.contains(initial + "ue")) {
                    // 兼容 j/q/x/y/n/l + t -> jue/que/xue/yue/nue/lue
                    out.add(initial + "ue");
                }
            }
            return out;
        }

        /**
         * 根据尾部的单个声母键，返回所有以该双拼声母开头的全拼提示（用于奇数长度提示词）
         */
        List<String> initialsForKey(char key) {
            key = Character.toLowerCase(key);
            if (key == 'v') return Collections.singletonList("zh");
            if (key == 'i') return Collections.singletonList("ch");
            if (key == 'u') return Collections.singletonList("sh");
            if (key == 'o') return Arrays.asList("a", "e", "o");
            if (key >= 'a' && key <= 'z') return Collections.singletonList(String.valueOf(key));
            return Collections.emptyList();
        }

        /**
         * 格式化双拼解码后的可读拼音提示（显示在候选栏上方，如 "ni'hao'..."）
         */
        String formatPinyinPreview(String raw) {
            if (raw == null || raw.isEmpty()) {
                return "";
            }
            StringBuilder sb = new StringBuilder();
            int len = raw.length();
            int pairs = len / 2;
            for (int i = 0; i < pairs; i++) {
                if (i > 0) sb.append('\'');
                char a = raw.charAt(i * 2);
                char b = raw.charAt(i * 2 + 1);
                List<String> pyList = decodePair(a, b);
                if (!pyList.isEmpty()) {
                    sb.append(pyList.get(0));
                } else {
                    sb.append(a).append(b);
                }
            }
            if (len % 2 == 1) {
                if (pairs > 0) sb.append('\'');
                char last = raw.charAt(len - 1);
                List<String> inits = initialsForKey(last);
                sb.append(inits.isEmpty() ? String.valueOf(last) : inits.get(0));
            }
            return sb.toString();
        }

        /**
         * 微软双拼核心查询：整句 Viterbi 解码 + 用户记忆 + 词组 + 奇数位简拼提示 + 单字
         */
        List<Candidate> queryChineseShuangpin(String raw) {
            ensureLoaded();
            String code = raw.toLowerCase(Locale.ROOT);
            int len = code.length();
            int pairs = len / 2;
            boolean hasTrailingOdd = (len % 2 == 1);

            List<Candidate> results = new ArrayList<>();
            Set<String> seen = new HashSet<>();

            if (pairs == 0 && hasTrailingOdd) {
                // 仅输入了 1 个声母键：给出该声母下最高频的常用字/双字词提示
                List<String> inits = initialsForKey(code.charAt(0));
                List<Candidate> singleHint = new ArrayList<>();
                for (String init : inits) {
                    for (Map.Entry<String, List<CharEntry>> e : mPinyinChars.entrySet()) {
                        if (matchesInitial(e.getKey(), init) && !e.getValue().isEmpty()) {
                            CharEntry top = e.getValue().get(0);
                            singleHint.add(new Candidate(top.ch, 1, top.freq, false));
                        }
                    }
                }
                Collections.sort(singleHint, (a, b) -> Integer.compare(b.score, a.score));
                for (int i = 0; i < Math.min(20, singleHint.size()); i++) {
                    Candidate c = singleHint.get(i);
                    if (seen.add(c.text)) results.add(c);
                }
                return results;
            }

            // 为每个双字符位置解码候选拼音
            List<List<String>> posPinyins = new ArrayList<>(pairs);
            for (int i = 0; i < pairs; i++) {
                List<String> pys = decodePair(code.charAt(i * 2), code.charAt(i * 2 + 1));
                posPinyins.add(pys);
            }

            // 0. 用户已记忆的自造词/短语优先置顶
            LinkedHashMap<String, Integer> learnedMap = mUserLearned.get(code);
            if (learnedMap != null) {
                List<Map.Entry<String, Integer>> learnedList = new ArrayList<>(learnedMap.entrySet());
                Collections.sort(learnedList, (a, b) -> Integer.compare(b.getValue(), a.getValue()));
                for (Map.Entry<String, Integer> e : learnedList) {
                    if (seen.add(e.getKey())) {
                        results.add(new Candidate(e.getKey(), pairs * 2, 1000000 + e.getValue(), true));
                    }
                }
            }

            // 1. 尾部存在奇数声母键时，增加 "已有音节 + 尾部声母" 的词组/句子补全提示
            if (hasTrailingOdd) {
                char oddChar = code.charAt(len - 1);
                List<String> oddInits = initialsForKey(oddChar);
                if (pairs == 1 && !posPinyins.get(0).isEmpty()) {
                    for (String firstPy : posPinyins.get(0)) {
                        List<WordEntry> wList = mFirstSyllableWords.get(firstPy);
                        if (wList != null) {
                            for (WordEntry w : wList) {
                                String[] parts = w.pinyinJoined.split("'");
                                if (parts.length == 2 && matchesAnyInitial(parts[1], oddInits)) {
                                    if (seen.add(w.word)) {
                                        results.add(new Candidate(w.word, len, w.freq + 5000, true));
                                    }
                                }
                            }
                        }
                    }
                }
            }

            // 2. 全长词库精确匹配（支持超长常用整句）
            if (pairs >= 2) {
                List<String> fullKeys = expandPinyinKeys(posPinyins, 0, pairs);
                for (String key : fullKeys) {
                    List<WordEntry> wList = mPinyinWords.get(key);
                    if (wList != null) {
                        for (WordEntry w : wList) {
                            if (seen.add(w.word)) {
                                results.add(new Candidate(w.word, pairs * 2, w.freq + 20000, true));
                            }
                        }
                    }
                }
            }

            // 3. Viterbi 动态规划整句拼装（2个音节及以上时自动组合最优整句）
            if (pairs >= 2) {
                List<Candidate> sentences = runViterbiSentence(posPinyins, pairs);
                for (Candidate s : sentences) {
                    if (seen.add(s.text)) {
                        results.add(s);
                    }
                }
            }

            // 4. 从第0音节开始的前缀多字词（按音节长度由长到短排列，选词后自动保留剩余编码）
            for (int subLen = Math.min(pairs, 4); subLen >= 2; subLen--) {
                List<String> subKeys = expandPinyinKeys(posPinyins, 0, subLen);
                List<Candidate> subCands = new ArrayList<>();
                for (String key : subKeys) {
                    List<WordEntry> wList = mPinyinWords.get(key);
                    if (wList != null) {
                        for (WordEntry w : wList) {
                            subCands.add(new Candidate(w.word, subLen * 2, w.freq + subLen * 1500, true));
                        }
                    }
                }
                Collections.sort(subCands, (a, b) -> Integer.compare(b.score, a.score));
                for (Candidate c : subCands) {
                    if (seen.add(c.text)) {
                        results.add(c);
                    }
                }
            }

            // 5. 第0音节的单字候选
            if (!posPinyins.get(0).isEmpty()) {
                List<CharEntry> chars = new ArrayList<>();
                for (String py : posPinyins.get(0)) {
                    List<CharEntry> list = mPinyinChars.get(py);
                    if (list != null) {
                        chars.addAll(list);
                    }
                }
                Collections.sort(chars, (a, b) -> Integer.compare(b.freq, a.freq));
                for (CharEntry ce : chars) {
                    if (seen.add(ce.ch)) {
                        results.add(new Candidate(ce.ch, 2, ce.freq, false));
                    }
                }
            }

            return results;
        }

        /**
         * Viterbi 束搜索（Beam Search）整句解码：在各音节切分点上连接词语与高频单字，
         * 输出评分最高的前 3 条完整句子候选。
         */
        private List<Candidate> runViterbiSentence(List<List<String>> posPinyins, int pairs) {
            final int beamSize = 6;
            List<List<SentenceNode>> dp = new ArrayList<>(pairs + 1);
            for (int i = 0; i <= pairs; i++) {
                dp.add(new ArrayList<>());
            }
            dp.get(0).add(new SentenceNode("", 0));

            for (int i = 0; i < pairs; i++) {
                List<SentenceNode> curStates = dp.get(i);
                if (curStates.isEmpty()) {
                    continue;
                }
                // 尝试从位置 i 跨 1..4 个音节的词/字
                int maxSpan = Math.min(4, pairs - i);
                for (int span = maxSpan; span >= 1; span--) {
                    List<String> keys = expandPinyinKeys(posPinyins, i, i + span);
                    if (span >= 2) {
                        for (String key : keys) {
                            List<WordEntry> wList = mPinyinWords.get(key);
                            if (wList != null) {
                                int limit = Math.min(3, wList.size());
                                for (int k = 0; k < limit; k++) {
                                    WordEntry w = wList.get(k);
                                    // 多字词显著加权，使整句优先使用词语而非零散单字
                                    double stepScore = Math.log(w.freq + 10.0) + span * 6.5;
                                    for (SentenceNode prev : curStates) {
                                        dp.get(i + span).add(new SentenceNode(
                                                prev.text + w.word, prev.score + stepScore));
                                    }
                                }
                            }
                        }
                    } else {
                        for (String py : keys) {
                            List<CharEntry> cList = mPinyinChars.get(py);
                            if (cList != null) {
                                int limit = Math.min(3, cList.size());
                                for (int k = 0; k < limit; k++) {
                                    CharEntry ce = cList.get(k);
                                    double stepScore = Math.log(ce.freq + 2.0) + 1.0;
                                    for (SentenceNode prev : curStates) {
                                        dp.get(i + 1).add(new SentenceNode(
                                                prev.text + ce.ch, prev.score + stepScore));
                                    }
                                }
                            }
                        }
                    }
                }

                // 对后续各层剪枝保留 Beam
                for (int j = i + 1; j <= Math.min(pairs, i + 4); j++) {
                    pruneBeam(dp.get(j), beamSize);
                }
            }

            List<SentenceNode> finals = dp.get(pairs);
            pruneBeam(finals, 3);
            List<Candidate> out = new ArrayList<>();
            for (SentenceNode node : finals) {
                out.add(new Candidate(node.text, pairs * 2, (int) (node.score * 100) + 15000, true));
            }
            return out;
        }

        private void pruneBeam(List<SentenceNode> list, int limit) {
            if (list.size() <= 1) {
                return;
            }
            Collections.sort(list, (a, b) -> Double.compare(b.score, a.score));
            List<SentenceNode> dedup = new ArrayList<>(limit);
            Set<String> seen = new HashSet<>();
            for (SentenceNode n : list) {
                if (seen.add(n.text)) {
                    dedup.add(n);
                    if (dedup.size() >= limit) {
                        break;
                    }
                }
            }
            list.clear();
            list.addAll(dedup);
        }

        private static final class SentenceNode {
            final String text;
            final double score;

            SentenceNode(String text, double score) {
                this.text = text;
                this.score = score;
            }
        }

        private List<String> expandPinyinKeys(List<List<String>> posPinyins, int start, int end) {
            List<String> keys = new ArrayList<>();
            keys.add("");
            for (int i = start; i < end; i++) {
                List<String> pys = posPinyins.get(i);
                if (pys.isEmpty()) {
                    return Collections.emptyList();
                }
                List<String> next = new ArrayList<>(keys.size() * pys.size());
                for (String prefix : keys) {
                    for (String py : pys) {
                        next.add(prefix.isEmpty() ? py : (prefix + "'" + py));
                    }
                }
                keys = next;
                if (keys.size() > 16) {
                    keys = keys.subList(0, 16);
                }
            }
            return keys;
        }

        private boolean matchesAnyInitial(String syllable, List<String> inits) {
            for (String init : inits) {
                if (matchesInitial(syllable, init)) {
                    return true;
                }
            }
            return false;
        }

        private boolean matchesInitial(String syllable, String init) {
            if (init.equals("zh") || init.equals("ch") || init.equals("sh")) {
                return syllable.startsWith(init);
            }
            if (init.equals("z") || init.equals("c") || init.equals("s")) {
                return syllable.startsWith(init) && !syllable.startsWith(init + "h");
            }
            return syllable.startsWith(init);
        }

        List<Candidate> queryNextChineseSuggestions(String lastWord) {
            ensureLoaded();
            List<Candidate> out = new ArrayList<>();
            List<String> list = mNextSuggestions.get(lastWord);
            if (list == null && lastWord.length() > 1) {
                list = mNextSuggestions.get(lastWord.substring(lastWord.length() - 1));
            }
            if (list != null) {
                int rank = 100;
                for (String w : list) {
                    out.add(new Candidate(w, 0, rank--, true));
                }
            }
            return out;
        }

        void learnChinesePhrase(String shuangpinCode, String text) {
            if (shuangpinCode == null || shuangpinCode.length() < 2 || text == null || text.isEmpty()) {
                return;
            }
            LinkedHashMap<String, Integer> map = mUserLearned.get(shuangpinCode);
            if (map == null) {
                map = new LinkedHashMap<>();
                mUserLearned.put(shuangpinCode, map);
            }
            int prev = map.containsKey(text) ? map.get(text) : 0;
            map.put(text, prev + 10);
            while (mUserLearned.size() > 120) {
                String oldestKey = mUserLearned.keySet().iterator().next();
                mUserLearned.remove(oldestKey);
            }
        }

        String exportUserWords() {
            StringBuilder sb = new StringBuilder();
            for (Map.Entry<String, LinkedHashMap<String, Integer>> entry : mUserLearned.entrySet()) {
                for (Map.Entry<String, Integer> w : entry.getValue().entrySet()) {
                    if (sb.length() > 0) sb.append(';');
                    sb.append(entry.getKey()).append(':').append(w.getKey()).append(':').append(w.getValue());
                }
            }
            return sb.toString();
        }

        void loadUserWords(String serialized) {
            if (serialized == null || serialized.isEmpty()) {
                return;
            }
            String[] items = serialized.split(";");
            for (String item : items) {
                String[] parts = item.split(":");
                if (parts.length == 3) {
                    try {
                        String code = parts[0];
                        String text = parts[1];
                        int score = Integer.parseInt(parts[2]);
                        LinkedHashMap<String, Integer> map = mUserLearned.get(code);
                        if (map == null) {
                            map = new LinkedHashMap<>();
                            mUserLearned.put(code, map);
                        }
                        map.put(text, score);
                    } catch (NumberFormatException ignored) {
                    }
                }
            }
        }

        /**
         * 英文提示词查询：统一返回小写提示词，优先精确匹配，其次高频前缀，再其次轻量容错匹配
         */
        List<Candidate> queryEnglish(String raw) {
            ensureLoaded();
            String q = raw.toLowerCase(Locale.ROOT);
            List<Candidate> out = new ArrayList<>();
            Set<String> seen = new HashSet<>();

            EnEntry exact = mEnLookup.get(q);
            if (exact != null) {
                seen.add(exact.word);
                out.add(new Candidate(exact.word, raw.length(), exact.freq + 500000, false));
            }

            // 前缀匹配：未命中精确词时，将最高频补全词置为第 1 默认候选，方便直接按 Tab 补全
            for (EnEntry e : mEnWords) {
                if (e.word.startsWith(q) && seen.add(e.word)) {
                    out.add(new Candidate(e.word, raw.length(), e.freq, false));
                    if (out.size() >= 36) {
                        break;
                    }
                }
            }

            // 若前缀命中过少，补充轻量拼写容错（编辑距离 <= 1）
            if (out.size() < 6 && q.length() >= 3) {
                for (EnEntry e : mEnWords) {
                    if (Math.abs(e.word.length() - q.length()) <= 1
                            && e.word.charAt(0) == q.charAt(0)
                            && editDistanceAtMostOne(q, e.word)
                            && seen.add(e.word)) {
                        out.add(new Candidate(e.word, raw.length(), e.freq / 2, false));
                        if (out.size() >= 18) {
                            break;
                        }
                    }
                }
            }

            // 保留用户输入的小写原词以便通过数字键选中（若无任何联想词则自然位于第 1 位）
            if (seen.add(q)) {
                int insertPos = Math.min(out.size(), 4);
                out.add(insertPos, new Candidate(q, raw.length(), 100, false));
            }
            return out;
        }

        void learnEnglishWord(String wordLower) {
            if (wordLower == null || wordLower.length() < 2) {
                return;
            }
            EnEntry e = mEnLookup.get(wordLower);
            if (e != null) {
                e.freq += 100;
            } else if (wordLower.matches("[a-z']+")) {
                EnEntry added = new EnEntry(wordLower, 600);
                mEnWords.add(added);
                mEnLookup.put(wordLower, added);
            }
        }

        private boolean editDistanceAtMostOne(String a, String b) {
            int la = a.length();
            int lb = b.length();
            if (Math.abs(la - lb) > 1) return false;
            if (la == lb) {
                int diff = 0;
                for (int i = 0; i < la; i++) {
                    if (a.charAt(i) != b.charAt(i) && ++diff > 1) return false;
                }
                return diff == 1;
            }
            String s = la < lb ? a : b;
            String l = la < lb ? b : a;
            int i = 0, j = 0, diffs = 0;
            while (i < s.length() && j < l.length()) {
                if (s.charAt(i) != l.charAt(j)) {
                    if (++diffs > 1) return false;
                    j++;
                } else {
                    i++;
                    j++;
                }
            }
            return true;
        }

        private void addChars(String pinyin, String chars, int baseFreq) {
            mValidPinyins.add(pinyin);
            List<CharEntry> list = mPinyinChars.get(pinyin);
            if (list == null) {
                list = new ArrayList<>(chars.length());
                mPinyinChars.put(pinyin, list);
            }
            int f = baseFreq;
            for (int i = 0; i < chars.length(); i++) {
                list.add(new CharEntry(String.valueOf(chars.charAt(i)), Math.max(1, f)));
                f = Math.max(1, f - 18);
            }
        }

        private void addWords(String packed) {
            // 格式: "词语|pin'yin|权重 词语2|pin'yin2|权重 ..."
            String[] items = packed.split(" ");
            for (String item : items) {
                if (item.isEmpty()) continue;
                String[] parts = item.split("\\|");
                if (parts.length < 2) continue;
                String word = parts[0];
                String py = parts[1];
                int freq = (parts.length >= 3) ? Integer.parseInt(parts[2]) : 1000;
                WordEntry we = new WordEntry(word, py, freq);

                List<WordEntry> list = mPinyinWords.get(py);
                if (list == null) {
                    list = new ArrayList<>();
                    mPinyinWords.put(py, list);
                }
                list.add(we);

                int sep = py.indexOf('\'');
                if (sep > 0) {
                    String firstPy = py.substring(0, sep);
                    List<WordEntry> fList = mFirstSyllableWords.get(firstPy);
                    if (fList == null) {
                        fList = new ArrayList<>();
                        mFirstSyllableWords.put(firstPy, fList);
                    }
                    fList.add(we);
                }
            }
        }

        private void addNextGroup(String key, String... suggestions) {
            mNextSuggestions.put(key, Arrays.asList(suggestions));
        }

        private void addEnChunk(String spaceSeparatedWords, int startFreq) {
            int f = startFreq;
            for (String w : spaceSeparatedWords.split(" ")) {
                if (w.isEmpty()) continue;
                String lw = w.toLowerCase(Locale.ROOT);
                if (!mEnLookup.containsKey(lw)) {
                    EnEntry e = new EnEntry(lw, Math.max(10, f));
                    mEnWords.add(e);
                    mEnLookup.put(lw, e);
                }
                f = Math.max(10, f - 4);
            }
        }

        // =====================================================================
        // 7. 内置词库数据（分块加载，便于按需扩充增删）
        // =====================================================================

        private void loadZhChars() {
            loadZhCharsPart1();
            loadZhCharsPart2();
            loadZhCharsPart3();
            loadZhCharsPart4();
        }

        private void loadZhCharsPart1() {
            addChars("a", "啊阿呵腌", 900);
            addChars("ai", "爱哀埃挨矮艾癌碍哎", 950);
            addChars("an", "安按案暗岸俺氨鞍", 950);
            addChars("ang", "昂", 500);
            addChars("ao", "奥傲熬澳凹袄", 700);
            addChars("ba", "把吧八爸巴罢霸拔坝芭疤", 980);
            addChars("bai", "百白败摆拜柏掰", 950);
            addChars("ban", "班办半板版般搬拌伴颁斑", 950);
            addChars("bang", "帮棒榜绑傍旁磅", 900);
            addChars("bao", "包保报宝抱暴薄爆饱胞剥雹", 950);
            addChars("bei", "被北备背杯倍悲贝碑卑", 960);
            addChars("ben", "本奔笨苯", 920);
            addChars("beng", "崩蹦泵绷", 700);
            addChars("bi", "比必笔币毕闭避鼻壁碧逼臂", 960);
            addChars("bian", "边变便遍编辩扁鞭贬辨", 950);
            addChars("biao", "表标彪飙", 900);
            addChars("bie", "别憋瘪", 880);
            addChars("bin", "宾滨彬斌濒", 750);
            addChars("bing", "并病冰兵饼秉丙", 920);
            addChars("bo", "波博播拨伯玻剥脖搏薄泊", 900);
            addChars("bu", "不部步布补捕怖簿", 1000);
            addChars("ca", "擦", 700);
            addChars("cai", "才菜采彩财猜裁踩", 950);
            addChars("can", "参餐残惨灿惭蚕", 880);
            addChars("cang", "藏仓苍舱沧", 850);
            addChars("cao", "草操曹槽糙", 850);
            addChars("ce", "策测侧册厕", 880);
            addChars("cen", "参岑", 500);
            addChars("ceng", "曾层蹭", 850);
            addChars("cha", "查差茶插察叉刹", 920);
            addChars("chai", "拆柴差", 750);
            addChars("chan", "产缠禅阐颤铲馋蝉", 880);
            addChars("chang", "长常场唱厂肠尝畅昌偿", 960);
            addChars("chao", "超朝抄潮吵炒钞嘲巢", 900);
            addChars("che", "车撤彻扯澈", 920);
            addChars("chen", "陈沉称晨趁尘臣衬", 900);
            addChars("cheng", "成城程称承诚乘盛惩橙撑", 960);
            addChars("chi", "吃持迟池尺齿赤斥翅", 950);
            addChars("chong", "重充冲虫崇宠", 900);
            addChars("chou", "抽愁丑臭仇筹酬稠", 850);
            addChars("chu", "出初处除楚触储础厨", 980);
            addChars("chuai", "揣", 600);
            addChars("chuan", "传穿船川串喘", 900);
            addChars("chuang", "创窗床闯疮", 900);
            addChars("chui", "吹垂锤炊", 800);
            addChars("chun", "春纯蠢唇醇", 880);
            addChars("chuo", "戳", 650);
            addChars("ci", "此词次刺辞瓷磁慈雌赐", 940);
            addChars("cong", "从聪丛匆葱", 940);
            addChars("cou", "凑", 700);
            addChars("cu", "粗促醋簇", 800);
            addChars("cuan", "窜攒", 600);
            addChars("cui", "催脆翠崔摧粹", 820);
            addChars("cun", "存村寸", 880);
            addChars("cuo", "错措搓挫", 920);
        }

        private void loadZhCharsPart2() {
            addChars("da", "大打达搭答", 990);
            addChars("dai", "带代待袋呆戴贷殆", 950);
            addChars("dan", "但单担弹蛋淡旦诞氮", 950);
            addChars("dang", "当党挡档荡", 950);
            addChars("dao", "到道导倒刀岛盗稻悼", 980);
            addChars("de", "的地得德", 1000);
            addChars("dei", "得", 600);
            addChars("deng", "等登灯邓凳澄", 950);
            addChars("di", "的地第低底帝弟敌递滴", 980);
            addChars("dia", "嗲", 400);
            addChars("dian", "点电店典垫颠淀", 960);
            addChars("diao", "调掉吊雕叼", 880);
            addChars("die", "跌爹叠蝶碟", 850);
            addChars("ding", "定顶订丁盯鼎", 930);
            addChars("diu", "丢", 750);
            addChars("dong", "动东懂冬洞董冻", 960);
            addChars("dou", "都斗豆抖逗陡", 950);
            addChars("du", "度读都独毒堵肚渡赌督", 950);
            addChars("duan", "断短段端锻", 900);
            addChars("dui", "对队堆兑", 960);
            addChars("dun", "顿盾蹲吨敦钝", 820);
            addChars("duo", "多朵躲夺惰堕", 960);
            addChars("e", "额恶俄饿鹅哦", 880);
            addChars("ei", "诶", 700);
            addChars("en", "恩嗯", 850);
            addChars("eng", "嗯鞥", 650);
            addChars("er", "而二儿耳尔", 960);
            addChars("fa", "发法罚乏伐阀", 970);
            addChars("fan", "反饭翻烦犯范凡返繁番", 950);
            addChars("fang", "方放房防访仿芳坊", 960);
            addChars("fei", "非飞费肥废肺匪", 940);
            addChars("fen", "分份粉奋愤纷芬坟", 950);
            addChars("feng", "风封丰峰疯锋奉缝", 940);
            addChars("fo", "佛", 750);
            addChars("fou", "否", 850);
            addChars("fu", "服福复付副府富父妇负附夫扶幅", 960);
            addChars("ga", "嘎尬", 600);
            addChars("gai", "改该盖概钙", 940);
            addChars("gan", "干感敢赶甘肝杆", 950);
            addChars("gang", "刚钢港岗纲杠", 920);
            addChars("gao", "高告搞稿糕膏", 950);
            addChars("ge", "个各格歌哥割革隔胳", 980);
            addChars("gei", "给", 970);
            addChars("gen", "跟根", 940);
            addChars("geng", "更耕颈梗", 940);
            addChars("gong", "工公共功供攻宫贡", 960);
            addChars("gou", "够购狗构沟勾", 930);
            addChars("gu", "古故顾股骨固鼓姑估谷孤", 940);
            addChars("gua", "挂刮瓜寡", 860);
            addChars("guai", "怪乖拐", 860);
            addChars("guan", "关管观官惯馆冠罐", 960);
            addChars("guang", "光广逛", 920);
            addChars("gui", "规贵归鬼柜轨桂", 920);
            addChars("gun", "滚棍", 820);
            addChars("guo", "国过果锅郭裹", 980);
            addChars("ha", "哈", 900);
            addChars("hai", "还海害孩咳嗨", 970);
            addChars("han", "汉寒含喊汗韩旱憾", 930);
            addChars("hang", "行航杭", 900);
            addChars("hao", "好号毫豪耗浩", 990);
            addChars("he", "和何合河喝核盒贺", 980);
            addChars("hei", "黑嘿", 900);
            addChars("hen", "很狠恨痕", 960);
            addChars("heng", "横恒衡哼", 860);
            addChars("hong", "红洪宏轰虹", 920);
            addChars("hou", "后候厚猴喉", 950);
            addChars("hu", "护呼互户湖胡虎糊忽乎", 940);
            addChars("hua", "话化花画划滑华", 960);
            addChars("huai", "坏怀淮", 900);
            addChars("huan", "还换欢环患缓幻唤", 940);
            addChars("huang", "黄皇慌荒晃谎", 910);
            addChars("hui", "会回汇灰挥毁惠辉悔", 980);
            addChars("hun", "婚混魂昏浑", 880);
            addChars("huo", "活火或货获伙霍", 950);
        }

        private void loadZhCharsPart3() {
            addChars("ji", "机几及己记计集极给季基级技既即急际纪继绩鸡积", 980);
            addChars("jia", "家加假价架甲驾嫁佳夹嘉", 980);
            addChars("jian", "见间件建简坚检减尖肩兼监鉴键践剑", 970);
            addChars("jiang", "将讲江降奖疆姜蒋", 950);
            addChars("jiao", "教叫交较校角觉脚焦胶娇骄", 960);
            addChars("jie", "接结解节界姐街借介阶戒届洁", 970);
            addChars("jin", "今进金近紧尽仅禁劲斤", 980);
            addChars("jing", "经精京惊静境镜竟敬净景警晶", 970);
            addChars("jiong", "窘炯", 600);
            addChars("jiu", "就九久酒救究旧纠舅", 980);
            addChars("ju", "局具句居举巨聚拒剧距俱据", 960);
            addChars("juan", "卷捐圈倦", 850);
            addChars("jue", "觉决绝绝掘爵", 940);
            addChars("jun", "军均君菌俊", 900);
            addChars("ka", "卡咖喀", 860);
            addChars("kai", "开凯慨", 960);
            addChars("kan", "看刊堪砍勘", 960);
            addChars("kang", "康抗扛", 880);
            addChars("kao", "考靠烤", 920);
            addChars("ke", "可科克客课刻颗渴壳", 980);
            addChars("ken", "肯啃恳", 850);
            addChars("keng", "坑吭", 800);
            addChars("kong", "空控恐孔", 940);
            addChars("kou", "口扣抠", 920);
            addChars("ku", "苦哭库酷裤枯", 910);
            addChars("kua", "夸跨", 850);
            addChars("kuai", "快块筷会", 950);
            addChars("kuan", "款宽", 900);
            addChars("kuang", "况狂框矿旷", 900);
            addChars("kui", "亏愧溃馈", 850);
            addChars("kun", "困昆捆", 880);
            addChars("kuo", "扩括阔", 880);
            addChars("la", "拉啦辣蜡", 930);
            addChars("lai", "来赖莱", 980);
            addChars("lan", "蓝兰懒拦览栏烂篮", 920);
            addChars("lang", "浪狼郎朗廊", 880);
            addChars("lao", "老劳牢捞", 940);
            addChars("le", "了乐勒", 990);
            addChars("lei", "类累雷泪", 940);
            addChars("leng", "冷愣", 900);
            addChars("li", "里理力立历利离例礼李丽励", 980);
            addChars("lia", "俩", 820);
            addChars("lian", "连联练脸链怜廉", 950);
            addChars("liang", "两亮量良凉粮辆", 960);
            addChars("liao", "了料聊疗辽", 930);
            addChars("lie", "列烈裂猎劣", 880);
            addChars("lin", "林临邻淋", 900);
            addChars("ling", "另领零灵令铃凌龄", 940);
            addChars("liu", "六流留刘柳溜", 950);
            addChars("lo", "咯", 600);
            addChars("long", "龙隆笼", 910);
            addChars("lou", "楼漏露搂", 880);
            addChars("lu", "路录陆露鲁卢炉鹿", 940);
            addChars("luan", "乱卵", 860);
            addChars("lue", "略掠", 820);
            addChars("lun", "论轮伦", 900);
            addChars("luo", "落罗洛络螺", 920);
            addChars("lv", "率绿旅律虑履驴", 920);
            addChars("ma", "吗妈马码麻骂嘛", 970);
            addChars("mai", "买卖迈脉麦埋", 940);
            addChars("man", "满慢漫蛮", 930);
            addChars("mang", "忙盲茫芒", 910);
            addChars("mao", "毛猫冒帽貌贸", 920);
            addChars("me", "么", 980);
            addChars("mei", "没每美妹眉梅煤媒", 980);
            addChars("men", "们门闷", 970);
            addChars("meng", "梦猛盟蒙萌", 920);
            addChars("mi", "米密秘迷蜜弥", 920);
            addChars("mian", "面免棉眠勉", 940);
            addChars("miao", "秒妙描苗庙", 900);
            addChars("mie", "灭", 820);
            addChars("min", "民敏", 910);
            addChars("ming", "明名命鸣", 960);
            addChars("miu", "谬", 600);
            addChars("mo", "模末莫摸磨魔墨默", 920);
            addChars("mou", "某谋", 880);
            addChars("mu", "目母木幕模牧墓", 930);
        }

        private void loadZhCharsPart4() {
            addChars("na", "那拿哪纳呐", 970);
            addChars("nai", "乃奶耐奈", 880);
            addChars("nan", "难南男", 950);
            addChars("nang", "囊", 650);
            addChars("nao", "脑闹恼", 900);
            addChars("ne", "呢", 950);
            addChars("nei", "内", 930);
            addChars("nen", "嫩", 780);
            addChars("neng", "能", 980);
            addChars("ni", "你呢拟泥逆尼", 990);
            addChars("nian", "年念粘", 960);
            addChars("niang", "娘酿", 820);
            addChars("niao", "鸟尿", 820);
            addChars("nie", "捏", 760);
            addChars("nin", "您", 940);
            addChars("ning", "宁凝", 850);
            addChars("niu", "牛扭纽", 880);
            addChars("nong", "农浓弄", 900);
            addChars("nou", "耨", 300);
            addChars("nu", "努怒奴", 880);
            addChars("nuan", "暖", 860);
            addChars("nue", "虐", 750);
            addChars("nuo", "诺挪", 820);
            addChars("nv", "女", 940);
            addChars("o", "哦噢", 850);
            addChars("ou", "欧偶呕", 880);
            addChars("pa", "怕爬趴帕", 900);
            addChars("pai", "拍排派牌", 920);
            addChars("pan", "盘判盼攀叛", 900);
            addChars("pang", "旁胖庞", 880);
            addChars("pao", "跑泡炮抛袍", 910);
            addChars("pei", "配陪培赔佩", 900);
            addChars("pen", "喷盆", 840);
            addChars("peng", "朋碰捧棚膨", 920);
            addChars("pi", "批皮疲脾屁匹劈", 910);
            addChars("pian", "片篇骗偏", 920);
            addChars("piao", "票飘漂", 900);
            addChars("pie", "撇", 750);
            addChars("pin", "品拼贫频", 920);
            addChars("ping", "平评瓶凭屏苹", 940);
            addChars("po", "破迫坡泼颇婆", 900);
            addChars("pou", "剖", 650);
            addChars("pu", "普铺扑葡朴", 910);
            addChars("qi", "起其期七气奇器齐企启旗妻骑欺", 980);
            addChars("qia", "恰卡", 800);
            addChars("qian", "前钱千签欠浅迁牵谦", 960);
            addChars("qiang", "强枪抢墙腔", 920);
            addChars("qiao", "桥敲巧乔瞧悄", 900);
            addChars("qie", "且切窃", 900);
            addChars("qin", "亲琴侵勤秦", 910);
            addChars("qing", "请清情轻青晴庆倾", 970);
            addChars("qiong", "穷", 850);
            addChars("qiu", "求球秋", 940);
            addChars("qu", "去区取趣曲趋驱", 970);
            addChars("quan", "全权劝圈泉", 940);
            addChars("que", "却确缺雀", 930);
            addChars("qun", "群裙", 880);
            addChars("ran", "然染燃", 940);
            addChars("rang", "让", 960);
            addChars("rao", "绕扰饶", 850);
            addChars("re", "热惹", 910);
            addChars("ren", "人认任忍仁", 990);
            addChars("reng", "仍扔", 880);
            addChars("ri", "日", 960);
            addChars("rong", "容融荣", 910);
            addChars("rou", "肉柔", 880);
            addChars("ru", "如入乳辱", 960);
            addChars("ruan", "软", 900);
            addChars("rui", "瑞锐", 850);
            addChars("run", "润", 850);
            addChars("ruo", "若弱", 900);
            addChars("sa", "撒洒", 840);
            addChars("sai", "赛塞", 880);
            addChars("san", "三散伞", 950);
            addChars("sang", "丧桑", 800);
            addChars("sao", "扫骚", 840);
            addChars("se", "色涩瑟", 910);
            addChars("sen", "森", 820);
            addChars("seng", "僧", 750);
            addChars("sha", "沙杀傻啥", 910);
            addChars("shai", "晒筛", 820);
            addChars("shan", "山删闪善衫扇", 930);
            addChars("shang", "上商伤赏尚", 980);
            addChars("shao", "少烧稍哨绍", 940);
            addChars("she", "设社射涉舍舌蛇", 930);
            addChars("shei", "谁", 880);
            addChars("shen", "什么身深神审申伸慎", 980);
            addChars("sheng", "生声胜升省剩圣盛", 970);
            addChars("shi", "是时事十使实市识师式史室试示势适失石", 1000);
            addChars("shou", "手收受首守售瘦兽", 960);
            addChars("shu", "书数输熟属术树述舒鼠束叔", 960);
            addChars("shua", "刷耍", 840);
            addChars("shuai", "帅摔衰甩", 860);
            addChars("shuan", "栓", 700);
            addChars("shuang", "双爽霜", 900);
            addChars("shui", "水谁睡税", 960);
            addChars("shun", "顺瞬", 900);
            addChars("shuo", "说硕", 970);
            addChars("si", "四思死司私丝似斯寺", 950);
            addChars("song", "送松宋", 920);
            addChars("sou", "搜", 880);
            addChars("su", "速素苏诉俗宿塑", 920);
            addChars("suan", "算酸", 920);
            addChars("sui", "虽随岁碎", 930);
            addChars("sun", "损孙", 860);
            addChars("suo", "所锁缩索", 950);
            addChars("ta", "他她它塔踏塌", 990);
            addChars("tai", "太台态抬泰", 970);
            addChars("tan", "谈探叹弹贪摊碳", 920);
            addChars("tang", "汤糖堂躺趟唐", 900);
            addChars("tao", "套逃讨桃陶掏", 910);
            addChars("te", "特", 950);
            addChars("teng", "疼腾", 880);
            addChars("ti", "提题体替踢梯", 960);
            addChars("tian", "天田甜添填", 980);
            addChars("tiao", "条跳挑调", 940);
            addChars("tie", "铁贴", 890);
            addChars("ting", "听停挺厅", 950);
            addChars("tong", "同通统痛童铜筒", 960);
            addChars("tou", "头投透偷", 940);
            addChars("tu", "图土突途涂吐兔", 930);
            addChars("tuan", "团", 900);
            addChars("tui", "推退腿", 920);
            addChars("tun", "吞囤", 780);
            addChars("tuo", "脱托拖妥", 890);
            addChars("wa", "挖哇瓦娃袜", 880);
            addChars("wai", "外歪", 940);
            addChars("wan", "完万晚玩碗弯湾顽", 970);
            addChars("wang", "网望往忘王旺亡", 960);
            addChars("wei", "为位微未味围维卫威伟违尾", 980);
            addChars("wen", "问文闻稳温吻蚊", 970);
            addChars("weng", "翁嗡", 720);
            addChars("wo", "我握窝卧", 1000);
            addChars("wu", "无五物务误舞武屋吴雾恶", 970);
            addChars("xi", "系西喜细息洗吸习戏希惜席", 970);
            addChars("xia", "下夏吓瞎狭霞", 970);
            addChars("xian", "先现显线限险鲜县闲献", 970);
            addChars("xiang", "想向像项相香乡箱享响", 980);
            addChars("xiao", "小笑消效校销晓肖", 980);
            addChars("xie", "些写谢协鞋血斜", 960);
            addChars("xin", "新心信辛欣", 970);
            addChars("xing", "行性星形兴幸姓醒刑", 970);
            addChars("xiong", "兄胸雄", 890);
            addChars("xiu", "修休秀袖臭", 910);
            addChars("xu", "需许续序虚须徐", 950);
            addChars("xuan", "选宣悬旋", 920);
            addChars("xue", "学雪血", 960);
            addChars("xun", "寻讯训迅询巡", 900);
            addChars("ya", "呀压亚牙押鸭雅", 920);
            addChars("yan", "眼言研严演验延烟颜盐沿", 960);
            addChars("yang", "样养阳洋扬央氧", 970);
            addChars("yao", "要药摇咬腰邀耀", 980);
            addChars("ye", "也业夜页叶爷野", 980);
            addChars("yi", "一以已意议义移易医衣依艺亿疑益遗", 1000);
            addChars("yin", "因引音印银阴饮", 960);
            addChars("ying", "应英影营迎硬赢", 960);
            addChars("yo", "哟", 750);
            addChars("yong", "用永拥勇泳", 960);
            addChars("you", "有又由游油友右优优忧邮", 990);
            addChars("yu", "于与语余育预遇鱼雨玉羽域", 970);
            addChars("yuan", "元原远员院圆愿源", 960);
            addChars("yue", "月越约阅乐跃", 960);
            addChars("yun", "云运允许韵孕", 930);
            addChars("za", "杂砸咋", 840);
            addChars("zai", "在再载灾", 990);
            addChars("zan", "咱赞暂", 900);
            addChars("zang", "脏葬", 820);
            addChars("zao", "早造遭糟澡枣", 940);
            addChars("ze", "则责择泽", 910);
            addChars("zei", "贼", 760);
            addChars("zen", "怎", 940);
            addChars("zeng", "增赠曾", 900);
            addChars("zha", "扎炸眨渣", 840);
            addChars("zhai", "摘窄债", 840);
            addChars("zhan", "展站占战粘", 930);
            addChars("zhang", "长张章涨账丈掌", 950);
            addChars("zhao", "找着照招赵召", 960);
            addChars("zhe", "这着者折遮", 990);
            addChars("zhei", "这", 700);
            addChars("zhen", "真针阵镇振震", 960);
            addChars("zheng", "正整政争证症挣", 970);
            addChars("zhi", "之只知制直指至质治值支纸止职执志", 990);
            addChars("zhong", "中种重众钟终忠", 980);
            addChars("zhou", "周州洲昼", 920);
            addChars("zhu", "主住注助著猪珠柱祝", 970);
            addChars("zhua", "抓", 850);
            addChars("zhuai", "拽", 700);
            addChars("zhuan", "转专赚砖", 920);
            addChars("zhuang", "装状撞壮", 920);
            addChars("zhui", "追坠", 880);
            addChars("zhun", "准", 930);
            addChars("zhuo", "桌捉", 860);
            addChars("zi", "自子字资紫仔", 970);
            addChars("zong", "总宗纵综棕", 940);
            addChars("zou", "走奏", 940);
            addChars("zu", "组足族祖阻租", 940);
            addChars("zuan", "钻", 840);
            addChars("zui", "最嘴罪醉", 960);
            addChars("zun", "尊遵", 860);
            addChars("zuo", "做作坐左座昨", 980);
        }

        private void loadZhWordsAndSentences() {
            addWords("你好|ni'hao|9500 谢谢|xie'xie|9200 什么|shen'me|9400 可以|ke'yi|9400 没有|mei'you|9400 不是|bu'shi|9300 就是|jiu'shi|9200 "
                    + "今天|jin'tian|9300 明天|ming'tian|9000 昨天|zuo'tian|8800 现在|xian'zai|9200 以后|yi'hou|8800 以前|yi'qian|8700 "
                    + "怎么|zen'me|9300 为什么|wei'shen'me|9100 怎么样|zen'me'yang|8900 我们|wo'men|9500 你们|ni'men|9000 他们|ta'men|9000 "
                    + "自己|zi'ji|9100 大家|da'jia|9000 知道|zhi'dao|9300 觉得|jue'de|9100 认为|ren'wei|8900 希望|xi'wang|9000 "
                    + "需要|xu'yao|9100 应该|ying'gai|9100 已经|yi'jing|9200 正在|zheng'zai|9000 准备|zhun'bei|8900 开始|kai'shi|9100 "
                    + "结束|jie'shu|8800 完成|wan'cheng|9000 问题|wen'ti|9200 时间|shi'jian|9200 地方|di'fang|8900 时候|shi'hou|9100 "
                    + "因为|yin'wei|9100 所以|suo'yi|9100 如果|ru'guo|9100 虽然|sui'ran|8800 但是|dan'shi|9100 然后|ran'hou|9000 "
                    + "而且|er'qie|8900 非常|fei'chang|9200 特别|te'bie|8900 真的|zhen'de|9000 确实|que'shi|8800 可能|ke'neng|9100 "
                    + "肯定|ken'ding|8900 一定|yi'ding|9100 必须|bi'xu|8900 一直|yi'zhi|9000 总是|zong'shi|8700 经常|jing'chang|8800 "
                    + "刚才|gang'cai|8700 马上|ma'shang|8900 赶紧|gan'jin|8700 慢慢|man'man|8600 仔细|zi'xi|8500 认真|ren'zhen|8600");

            addWords("输入法|shu'ru'fa|9300 微软双拼|wei'ruan'shuang'pin|9400 蓝牙键盘|lan'ya'jian'pan|9300 虚拟键盘|xu'ni'jian'pan|9100 "
                    + "双拼|shuang'pin|9200 手机|shou'ji|9100 电脑|dian'nao|9100 安卓|an'zhuo|9100 系统|xi'tong|9000 软件|ruan'jian|9000 "
                    + "代码|dai'ma|9000 开发|kai'fa|9000 测试|ce'shi|9000 功能|gong'neng|9000 设置|she'zhi|9000 候选词|hou'xuan'ci|9100 "
                    + "工作|gong'zuo|9200 学习|xue'xi|9100 生活|sheng'huo|9000 公司|gong'si|9000 朋友|peng'you|9100 家人|jia'ren|8900 "
                    + "同学|tong'xue|8800 同事|tong'shi|8800 老师|lao'shi|9000 学生|xue'sheng|8900 喜欢|xi'huan|9200 开心|kai'xin|9000 "
                    + "高兴|gao'xing|8900 担心|dan'xin|8700 明白|ming'bai|9000 理解|li'jie|8900 忘记|wang'ji|8700 记得|ji'de|8900 "
                    + "相信|xiang'xin|8800 支持|zhi'chi|9000 同意|tong'yi|8800 选择|xuan'ze|9000 决定|jue'ding|8900 计划|ji'hua|8800 "
                    + "安排|an'pai|8800 联系|lian'xi|8900 通知|tong'zhi|8700 解决|jie'jue|9000 处理|chu'li|8900 检查|jian'cha|8900 "
                    + "修改|xiu'gai|9000 更新|geng'xin|8900 下载|xia'zai|8900 上传|shang'chuan|8800 安装|an'zhuang|8900 打开|da'kai|9000 "
                    + "关闭|guan'bi|8900 删除|shan'chu|8900 保存|bao'cun|9000 发送|fa'song|9000 查看|cha'kan|8900 搜索|sou'suo|9000 "
                    + "帮助|bang'zhu|8900 建议|jian'yi|8900 体验|ti'yan|8900 效果|xiao'guo|8900 性能|xing'neng|8800 速度|su'du|8900 "
                    + "天气|tian'qi|9200 不错|bu'cuo|9100 真不错|zhen'bu'cuo|9000 吃饭|chi'fan|9000 睡觉|shui'jiao|8900 休息|xiu'xi|8900 "
                    + "加油|jia'you|9000 再见|zai'jian|9000 欢迎|huan'ying|9000 抱歉|bao'qian|8900 没关系|mei'guan'xi|9100 不好意思|bu'hao'yi'si|9200 "
                    + "早上好|zao'shang'hao|9100 晚上好|wan'shang'hao|9000 晚安|wan'an|9000 收到|shou'dao|9000 好的|hao'de|9300 请问|qing'wen|9100 "
                    + "中国|zhong'guo|9200 北京|bei'jing|9000 上海|shang'hai|9000 广州|guang'zhou|8800 深圳|shen'zhen|8900 杭州|hang'zhou|8800");

            // 常用整句与长短语（配合 Viterbi 解码，直接整句命中）
            addWords("今天天气真不错|jin'tian'tian'qi'zhen'bu'cuo|9800 "
                    + "今天天气怎么样|jin'tian'tian'qi'zen'me'yang|9700 "
                    + "我想吃饭了|wo'xiang'chi'fan'le|9500 "
                    + "你在干什么|ni'zai'gan'shen'me|9600 "
                    + "你在干嘛|ni'zai'gan'ma|9500 "
                    + "吃饭了吗|chi'fan'le'ma|9600 "
                    + "你好请问|ni'hao'qing'wen|9500 "
                    + "请问怎么走|qing'wen'zen'me'zou|9500 "
                    + "非常感谢|fei'chang'gan'xie|9600 "
                    + "麻烦你了|ma'fan'ni'le|9500 "
                    + "稍等一下|shao'deng'yi'xia|9600 "
                    + "等一下|deng'yi'xia|9400 "
                    + "马上就来|ma'shang'jiu'lai|9500 "
                    + "好的收到|hao'de'shou'dao|9500 "
                    + "我知道了|wo'zhi'dao'le|9600 "
                    + "我明白了|wo'ming'bai'le|9600 "
                    + "早点休息|zao'dian'xiu'xi|9500 "
                    + "明天见|ming'tian'jian|9400 "
                    + "没问题|mei'wen'ti|9500 "
                    + "没问题的|mei'wen'ti'de|9500 "
                    + "太棒了|tai'bang'le|9400 "
                    + "怎么样|zen'me'yang|9300 "
                    + "怎么回事|zen'me'hui'shi|9400 "
                    + "发生了什么|fa'sheng'le'shen'me|9500 "
                    + "需要帮忙吗|xu'yao'bang'mang'ma|9500 "
                    + "我想想|wo'xiang'xiang|9200 "
                    + "我看看|wo'kan'kan|9200 "
                    + "发给我|fa'gei'wo|9300 "
                    + "发给你|fa'gei'ni|9300 "
                    + "什么时候|shen'me'shi'hou|9500 "
                    + "多少钱|duo'shao'qian|9400 "
                    + "在哪里|zai'na'li|9400 "
                    + "祝你开心|zhu'ni'kai'xin|9400 "
                    + "一路顺风|yi'lu'shun'feng|9400 "
                    + "万事如意|wan'shi'ru'yi|9400 "
                    + "心想事成|xin'xiang'shi'cheng|9400 "
                    + "人工智能|ren'gong'zhi'neng|9300 "
                    + "自然语言|zi'ran'yu'yan|9000 "
                    + "输入体验|shu'ru'ti'yan|9000 "
                    + "工作效率|gong'zuo'xiao'lv|9100");
        }

        private void loadNextSuggestions() {
            addNextGroup("你好", "请问", "吗", "呀", "谢谢", "最近怎么样");
            addNextGroup("今天", "天气", "怎么样", "忙吗", "开心", "真不错");
            addNextGroup("明天", "见", "早上", "下午", "安排", "休息");
            addNextGroup("请问", "您", "怎么", "一下", "在哪里", "什么时候");
            addNextGroup("谢谢", "你", "大家", "帮忙", "老板", "啦");
            addNextGroup("不好", "意思");
            addNextGroup("没有", "问题", "关系", "时间", "收到");
            addNextGroup("好的", "收到", "没问题", "谢谢", "马上");
            addNextGroup("我们", "一起", "现在", "可以", "去", "开始");
            addNextGroup("可以", "吗", "的", "了", "试试", "发给我");
            addNextGroup("正在", "处理", "测试", "准备", "路上", "学习");
            addNextGroup("非常", "感谢", "开心", "不错", "好", "重要");
            addNextGroup("天气", "真不错", "怎么样", "变冷了", "很好");
            addNextGroup("你", "好", "在干嘛", "吃饭了吗", "觉得呢");
            addNextGroup("我", "知道了", "明白了", "想想", "看看", "觉得");
        }

        private void loadEnWords() {
            addEnChunk("the be to of and a in that have i it for not on with he as you do at "
                    + "this but his by from they we say her she or an will my one all would there their what "
                    + "so up out if about who get which go me when make can like time no just him know take "
                    + "people into year your good some could them see other than then now look only come its over "
                    + "think also back after use two how our work first well way even new want because any these "
                    + "give day most us are is was were been has had did does doing made said got went took "
                    + "hello world android keyboard bluetooth input method chinese english language text message "
                    + "code java kotlin python build test debug run app screen view button space enter shift "
                    + "page next previous select number word phrase sentence candidate prompt suggestion", 5000);

            addEnChunk("about above across action actually add address after again against age ago agree ahead air "
                    + "almost alone along already also always among amount analysis and another answer any anyone "
                    + "anything appear apply approach area argue arm around arrive art article artist as ask "
                    + "assume attack attention attorney audience author authority available avoid away baby back "
                    + "bad bag ball bank bar base be beat beautiful because become bed before begin behavior "
                    + "behind believe benefit best better between beyond big bill billion bit black blood blue "
                    + "board body book born both box boy break bring brother budget build building business "
                    + "but buy by call camera campaign can cancer candidate capital car card care career carry "
                    + "case catch cause cell center central century certain certainly chair challenge chance "
                    + "change character charge check child choice choose church citizen city civil claim class "
                    + "clear clearly close coach cold collection college color come commercial common community "
                    + "company compare computer concern condition conference congress consider consumer contain "
                    + "continue control cost could country couple course court cover create crime cultural culture "
                    + "cup current customer cut dark data daughter day dead deal death debate decade decide "
                    + "decision deep defense degree democrat democratic describe design despite detail determine "
                    + "develop development die difference different difficult dinner direction director discover "
                    + "discuss discussion disease do doctor dog door down draw dream drive drop drug during "
                    + "each early east easy eat economic economy edge education effect effort eight either "
                    + "election else employee end energy enjoy enough enter entire environment environmental "
                    + "especially establish even evening event ever every everybody everyone everything evidence "
                    + "exactly example executive exist expect experience expert explain eye face fact factor "
                    + "fail fall family far fast father fear federal feel feeling few field fight figure fill "
                    + "film final finally financial find fine finger finish fire firm first fish five floor fly "
                    + "focus follow food foot for force foreign forget form former forward four free friend from "
                    + "front full fund future game garden gas general generation get girl give glass go goal good "
                    + "government great green ground group grow growth guess gun guy hair half hand hang happen "
                    + "happy hard have he head health hear heart heat heavy help her here herself high him himself "
                    + "his history hit hold home hope hospital hot hotel hour house how however huge human hundred "
                    + "husband i idea identify if image imagine impact important improve in include including "
                    + "increase indeed indicate individual industry information inside instead institution interest "
                    + "interesting international interview into investment involve issue it item its itself job "
                    + "join just keep key kid kill kind kitchen know knowledge land language large last late later "
                    + "laugh law lawyer lay lead leader learn least leave left leg legal less let letter level "
                    + "lie life light like likely line list listen little live local long look lose loss lot love "
                    + "low machine magazine main maintain major majority make man manage management manager many "
                    + "market marriage material matter may maybe me mean measure media medical meet meeting member "
                    + "memory mention message method middle might military million mind minute miss mission model "
                    + "modern moment money month more morning most mother mouth move movement movie mr mrs much "
                    + "music must my myself name nation national natural nature near nearly necessary need network "
                    + "never new news newspaper next nice night no none nor north not note nothing notice now "
                    + "number occur of off offer office officer official often oh oil ok old on once one only onto "
                    + "open operation opportunity option or order organization other others our out outside over "
                    + "own owner page pain painting paper parent part participant particular particularly partner "
                    + "party pass past patient pattern pay peace people per perform performance perhaps period "
                    + "person personal phone physical pick picture piece place plan plant play player pm point "
                    + "police policy political politics poor popular population position positive possible power "
                    + "practice prepare present president pressure pretty prevent price private probably problem "
                    + "process produce product production professional professor program project property protect "
                    + "prove provide public pull purpose push put quality question quick quickly quite race radio "
                    + "raise range rate rather reach read ready real reality realize really reason receive recent "
                    + "recently recognize record red reduce reflect region relate relationship religious remain "
                    + "remember remove report represent republican require research resource respond response "
                    + "responsibility rest result return reveal rich right rise risk road rock role room rule run "
                    + "safe same save say scene school science scientist score sea season seat second section "
                    + "security see seek seem sell send senior sense series serious serve service set seven "
                    + "several sex sexual shake share she shoot short shot should shoulder show side sign "
                    + "significant similar simple simply since sing single sister sit site situation six size "
                    + "skill skin small smile so social society soldier some somebody someone something sometimes "
                    + "son song soon sort sound source south southern space speak special specific speech spend "
                    + "sport spring staff stage stand standard star start state statement station stay step still "
                    + "stock stop store story strategy street strong structure student study stuff style subject "
                    + "success successful such suddenly suffer suggest summer support sure surface system table "
                    + "take talk task tax teach teacher team technology television tell ten tend term test than "
                    + "thank that the their them themselves then theory there these they thing think third this "
                    + "those though thought thousand threat three through throughout throw thus time to today "
                    + "together tonight too top total touch toward town trade traditional training travel treat "
                    + "treatment tree trial trip trouble true truth try turn tv two type under understand unit "
                    + "until up upon us use usually value various very victim view violence visit voice vote wait "
                    + "walk wall want war watch water way we weapon wear week weight well west western what "
                    + "whatever when where whether which while white who whole whom whose why wide wife will win "
                    + "wind window wish with within without woman wonder word work worker world worry would write "
                    + "writer wrong yard yeah year yes yet you young your yourself", 3500);

            addEnChunk("algorithm application architecture archive async authentication backend benchmark boolean "
                    + "browser buffer callback class click client cloud compile component config connection console "
                    + "container context controller cookie crash create database debug default deploy device "
                    + "dialog dictionary directory disable display document domain download edit editor element "
                    + "email enable encode encrypt endpoint engine enum error event exception execute export "
                    + "extension feature field file filter firmware flag folder font format framework function "
                    + "gateway git github gradle graphic handler hardware header helper host http https icon "
                    + "import index info init initialize input install instance integer interface internet item "
                    + "json kernel key keyboard layout library link linux list load local log login logout loop "
                    + "manager manifest map memory menu merge metadata method mobile mode module monitor mouse "
                    + "navigate network node null object offline online open option output override package page "
                    + "panel parameter parse parser password patch path pattern permission pixel plugin pointer "
                    + "port preference prefix preview print private process profile project property protocol "
                    + "provider proxy public query queue random read record redirect refresh register release "
                    + "remote remove render replace report repository request reset resource response restart "
                    + "restore result return review route router runtime save scan schema scope script scroll "
                    + "search section secure select send sensor server service session setting setup share shell "
                    + "shortcut show signal size slice socket software sort source space span split sql stack "
                    + "start state static status step storage stream string struct style submit subscribe summary "
                    + "support switch sync syntax system tab table tag target template terminal test thread "
                    + "timeout timer timestamp title toggle token tool toolbar tooltip topic trace track "
                    + "transfer transform transition translate tree trigger trim type ui undo unit unlock update "
                    + "upgrade upload url user utility validate value variable vector verify version video view "
                    + "virtual warning web website widget width wifi window wire workspace write xml zoom", 2600);
        }
    }

    // =========================================================================
    // 8. UI 视图：状态栏 + 候选词栏 + 展开面板 + 虚拟软键盘
    // =========================================================================

    private void populateCandidateStrip(LinearLayout strip, float textSizeSp) {
        strip.removeAllViews();
        for (int i = 0; i < mCurrentPageCandidates.size(); i++) {
            final Candidate c = mCurrentPageCandidates.get(i);
            TextView item = new TextView(this);
            String numPrefix = (i + 1) + ".";
            SpannableString ss = new SpannableString(numPrefix + c.text);
            ss.setSpan(new android.text.style.ForegroundColorSpan(
                            i == 0 ? COLOR_ACCENT_BLUE : COLOR_TEXT_MUTED),
                    0, numPrefix.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            ss.setSpan(new android.text.style.RelativeSizeSpan(0.8f),
                    0, numPrefix.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            item.setText(ss);
            item.setTextSize(TypedValue.COMPLEX_UNIT_SP, textSizeSp);
            item.setTextColor(i == 0 ? 0xFF0F172A : COLOR_TEXT_DARK);
            if (i == 0) {
                item.setTypeface(Typeface.DEFAULT_BOLD);
                GradientDrawable bg = new GradientDrawable();
                bg.setColor(0xFFE8F0FE);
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

    /**
     * 跟随光标的候选提示悬浮窗（显示在光标后方/右下方）：
     * - 上行：模式小标 + 输入编码与双拼解析 + [Tab ↹ 默认提示词] 一键补全按钮
     * - 下行：1~9 带编号候选词 + ‹- / =› 翻页按钮
     */
    private final class CursorCandidatePopupView extends LinearLayout {
        private final TextView mModeTag;
        private final TextView mCodePreview;
        private final TextView mTabChip;
        private final LinearLayout mCandidateStrip;
        private final TextView mPrevBtn;
        private final TextView mNextBtn;

        CursorCandidatePopupView(Context context) {
            super(context);
            setOrientation(VERTICAL);
            setPadding(dp(8), dp(6), dp(8), dp(6));

            GradientDrawable cardBg = new GradientDrawable();
            cardBg.setColor(Color.WHITE);
            cardBg.setCornerRadius(dp(10));
            cardBg.setStroke(dp(1), 0xFFCBD5E1);
            setBackground(cardBg);

            // 上行：模式 + 编码 + Tab 默认补全提示
            LinearLayout headerRow = new LinearLayout(context);
            headerRow.setOrientation(HORIZONTAL);
            headerRow.setGravity(Gravity.CENTER_VERTICAL);

            mModeTag = new TextView(context);
            mModeTag.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f);
            mModeTag.setTypeface(Typeface.DEFAULT_BOLD);
            mModeTag.setTextColor(Color.WHITE);
            mModeTag.setPadding(dp(6), dp(2), dp(6), dp(2));
            GradientDrawable tagBg = new GradientDrawable();
            tagBg.setColor(COLOR_ACCENT_BLUE);
            tagBg.setCornerRadius(dp(6));
            mModeTag.setBackground(tagBg);
            LayoutParams tagLp = new LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT);
            tagLp.rightMargin = dp(6);
            headerRow.addView(mModeTag, tagLp);

            mCodePreview = new TextView(context);
            mCodePreview.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
            mCodePreview.setTextColor(COLOR_ACCENT_BLUE);
            mCodePreview.setSingleLine(true);
            mCodePreview.setEllipsize(TextUtils.TruncateAt.START);
            headerRow.addView(mCodePreview, new LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f));

            mTabChip = new TextView(context);
            mTabChip.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f);
            mTabChip.setTypeface(Typeface.DEFAULT_BOLD);
            mTabChip.setTextColor(COLOR_ACCENT_BLUE);
            mTabChip.setPadding(dp(6), dp(2), dp(6), dp(2));
            mTabChip.setSingleLine(true);
            mTabChip.setMaxWidth(dp(135));
            mTabChip.setEllipsize(TextUtils.TruncateAt.END);
            GradientDrawable tabBg = new GradientDrawable();
            tabBg.setColor(0xFFE8F0FE);
            tabBg.setCornerRadius(dp(6));
            mTabChip.setBackground(tabBg);
            mTabChip.setOnClickListener(v -> handleTabCompletion());
            LayoutParams tabLp = new LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT);
            tabLp.leftMargin = dp(6);
            headerRow.addView(mTabChip, tabLp);

            LayoutParams hLp = new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT);
            hLp.bottomMargin = dp(4);
            addView(headerRow, hLp);

            View divider = new View(context);
            divider.setBackgroundColor(COLOR_DIVIDER);
            LayoutParams divLp = new LayoutParams(LayoutParams.MATCH_PARENT, 1);
            divLp.bottomMargin = dp(4);
            addView(divider, divLp);

            // 下行：候选列表 + 翻页
            LinearLayout candRow = new LinearLayout(context);
            candRow.setOrientation(HORIZONTAL);
            candRow.setGravity(Gravity.CENTER_VERTICAL);

            HorizontalScrollView hScroll = new HorizontalScrollView(context);
            hScroll.setHorizontalScrollBarEnabled(false);
            mCandidateStrip = new LinearLayout(context);
            mCandidateStrip.setOrientation(HORIZONTAL);
            mCandidateStrip.setGravity(Gravity.CENTER_VERTICAL);
            hScroll.addView(mCandidateStrip, new FrameLayout.LayoutParams(
                    LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT));
            candRow.addView(hScroll, new LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f));

            mPrevBtn = new TextView(context);
            mPrevBtn.setText("‹-");
            mPrevBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
            mPrevBtn.setTypeface(Typeface.DEFAULT_BOLD);
            mPrevBtn.setPadding(dp(5), dp(3), dp(5), dp(3));
            mPrevBtn.setOnClickListener(v -> prevPage());
            candRow.addView(mPrevBtn);

            mNextBtn = new TextView(context);
            mNextBtn.setText("=›");
            mNextBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
            mNextBtn.setTypeface(Typeface.DEFAULT_BOLD);
            mNextBtn.setPadding(dp(5), dp(3), dp(5), dp(3));
            mNextBtn.setOnClickListener(v -> nextPage());
            candRow.addView(mNextBtn);

            addView(candRow, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));
        }

        void refresh() {
            mModeTag.setText(mIsChineseMode ? "双拼" : "EN");
            ((GradientDrawable) mModeTag.getBackground())
                    .setColor(mIsChineseMode ? COLOR_ACCENT_BLUE : COLOR_ACCENT_GREEN);

            String raw = mComposing.toString();
            if (raw.isEmpty()) {
                mCodePreview.setText("联想词");
            } else if (mIsChineseMode) {
                mCodePreview.setText(raw + " · " + mEngine.formatPinyinPreview(raw));
            } else {
                mCodePreview.setText(raw);
            }

            Candidate def = getDefaultPromptCandidate();
            if (def != null) {
                mTabChip.setVisibility(VISIBLE);
                mTabChip.setText("Tab ↹ " + def.text);
            } else {
                mTabChip.setVisibility(GONE);
            }

            populateCandidateStrip(mCandidateStrip, 15.5f);
            mPrevBtn.setTextColor(hasPrevPage() ? COLOR_ACCENT_BLUE : 0xFFB0BAC8);
            mNextBtn.setTextColor(hasNextPage() ? COLOR_ACCENT_BLUE : 0xFFB0BAC8);
        }
    }

    /**
     * 顶部状态与候选词一体化栏：
     * - 上半部：状态信息（中/英切换、标点切换、蓝牙/软键盘切换、光标跟随开关、编码预览、Tab补全、清屏）
     * - 下半部：1~9 带编号候选词 + 上下页按钮（- / =）+ 展开箭头（当光标跟随悬浮窗激活时自动折叠以避免重复）
     */
    private final class StatusCandidateBarView extends LinearLayout {
        private final TextView mModeBadge;
        private final TextView mPunctBadge;
        private final TextView mDeviceBadge;
        private final TextView mFollowBadge;
        private final TextView mComposingPreview;
        private final TextView mTabBtn;
        private final TextView mClearBtn;
        private final TextView mSettingsBtn;

        private final View mMidLine;
        private final LinearLayout mCandRow;
        private final LinearLayout mCandidateStrip;
        private final TextView mEmptyHint;
        private final TextView mPrevBtn;
        private final TextView mNextBtn;
        private final TextView mExpandBtn;

        StatusCandidateBarView(Context context) {
            super(context);
            setOrientation(VERTICAL);
            setBackgroundColor(COLOR_BAR_BG);

            View topLine = new View(context);
            topLine.setBackgroundColor(COLOR_DIVIDER);
            addView(topLine, new LayoutParams(LayoutParams.MATCH_PARENT, 1));

            // --- 状态栏 ---
            LinearLayout statusRow = new LinearLayout(context);
            statusRow.setOrientation(HORIZONTAL);
            statusRow.setGravity(Gravity.CENTER_VERTICAL);
            statusRow.setPadding(dp(6), dp(3), dp(6), dp(3));

            mModeBadge = createPill(context, "中·双拼", COLOR_ACCENT_BLUE, Color.WHITE);
            mModeBadge.setOnClickListener(v -> toggleChineseEnglishMode());
            statusRow.addView(mModeBadge, marginRight(dp(4)));

            mPunctBadge = createPill(context, "中.", COLOR_PILL_BG, COLOR_TEXT_DARK);
            mPunctBadge.setOnClickListener(v -> togglePunctuationMode());
            statusRow.addView(mPunctBadge, marginRight(dp(4)));

            mDeviceBadge = createPill(context, "⌨ 软键", COLOR_PILL_BG, COLOR_TEXT_DARK);
            mDeviceBadge.setOnClickListener(v -> toggleKeyboardVisibilityMode());
            statusRow.addView(mDeviceBadge, marginRight(dp(4)));

            mFollowBadge = createPill(context, "光标后", COLOR_PILL_BG, COLOR_TEXT_DARK);
            mFollowBadge.setOnClickListener(v -> toggleFollowCursorMode());
            statusRow.addView(mFollowBadge, marginRight(dp(5)));

            mComposingPreview = new TextView(context);
            mComposingPreview.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
            mComposingPreview.setTextColor(COLOR_ACCENT_BLUE);
            mComposingPreview.setSingleLine(true);
            mComposingPreview.setEllipsize(TextUtils.TruncateAt.START);
            LinearLayout.LayoutParams prevLp = new LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f);
            statusRow.addView(mComposingPreview, prevLp);

            mTabBtn = createPill(context, "Tab↹", 0xFFE8F0FE, COLOR_ACCENT_BLUE);
            mTabBtn.setOnClickListener(v -> handleTabCompletion());
            statusRow.addView(mTabBtn, marginRight(dp(4)));

            mClearBtn = createPill(context, "清空", COLOR_PILL_BG, COLOR_TEXT_MUTED);
            mClearBtn.setOnClickListener(v -> resetComposingState(true));
            statusRow.addView(mClearBtn, marginRight(dp(4)));

            mSettingsBtn = createPill(context, "⚙设置", COLOR_PILL_BG, COLOR_TEXT_DARK);
            mSettingsBtn.setOnClickListener(v -> openImeSettingsPage());
            statusRow.addView(mSettingsBtn);

            addView(statusRow, new LayoutParams(LayoutParams.MATCH_PARENT, dp(STATUS_HEIGHT_DP)));

            mMidLine = new View(context);
            mMidLine.setBackgroundColor(COLOR_DIVIDER);
            addView(mMidLine, new LayoutParams(LayoutParams.MATCH_PARENT, 1));

            // --- 候选词栏 ---
            mCandRow = new LinearLayout(context);
            mCandRow.setOrientation(HORIZONTAL);
            mCandRow.setGravity(Gravity.CENTER_VERTICAL);
            mCandRow.setPadding(dp(6), 0, dp(4), 0);

            HorizontalScrollView hScroll = new HorizontalScrollView(context);
            hScroll.setHorizontalScrollBarEnabled(false);
            mCandidateStrip = new LinearLayout(context);
            mCandidateStrip.setOrientation(HORIZONTAL);
            mCandidateStrip.setGravity(Gravity.CENTER_VERTICAL);
            hScroll.addView(mCandidateStrip, new FrameLayout.LayoutParams(
                    LayoutParams.WRAP_CONTENT, LayoutParams.MATCH_PARENT));

            mEmptyHint = new TextView(context);
            mEmptyHint.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
            mEmptyHint.setTextColor(COLOR_TEXT_MUTED);
            mEmptyHint.setPadding(dp(6), 0, dp(6), 0);

            FrameLayout candContainer = new FrameLayout(context);
            candContainer.addView(hScroll, new FrameLayout.LayoutParams(
                    LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));
            candContainer.addView(mEmptyHint, new FrameLayout.LayoutParams(
                    LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));

            mCandRow.addView(candContainer, new LayoutParams(0, LayoutParams.MATCH_PARENT, 1f));

            mPrevBtn = createNavBtn(context, "‹-");
            mPrevBtn.setOnClickListener(v -> prevPage());
            mCandRow.addView(mPrevBtn);

            mNextBtn = createNavBtn(context, "=›");
            mNextBtn.setOnClickListener(v -> nextPage());
            mCandRow.addView(mNextBtn);

            mExpandBtn = createNavBtn(context, "⌄");
            mExpandBtn.setOnClickListener(v -> {
                if (!mAllCandidates.isEmpty() && shouldShowSoftKeyboardKeys()) {
                    mShowCandidateExpanded = !mShowCandidateExpanded;
                    refreshAllBars();
                }
            });
            mCandRow.addView(mExpandBtn);

            addView(mCandRow, new LayoutParams(LayoutParams.MATCH_PARENT, dp(CANDIDATE_HEIGHT_DP)));
        }

        private TextView createPill(Context ctx, String text, int bgColor, int fgColor) {
            TextView tv = new TextView(ctx);
            tv.setText(text);
            tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f);
            tv.setTypeface(Typeface.DEFAULT_BOLD);
            tv.setTextColor(fgColor);
            tv.setPadding(dp(6), dp(2), dp(6), dp(2));
            tv.setGravity(Gravity.CENTER);
            GradientDrawable gd = new GradientDrawable();
            gd.setColor(bgColor);
            gd.setCornerRadius(dp(10));
            tv.setBackground(gd);
            return tv;
        }

        private LayoutParams marginRight(int px) {
            LayoutParams lp = new LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT);
            lp.rightMargin = px;
            return lp;
        }

        private TextView createNavBtn(Context ctx, String label) {
            TextView tv = new TextView(ctx);
            tv.setText(label);
            tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
            tv.setTypeface(Typeface.DEFAULT_BOLD);
            tv.setGravity(Gravity.CENTER);
            tv.setMinWidth(dp(28));
            tv.setPadding(dp(4), dp(4), dp(4), dp(4));
            return tv;
        }

        void refresh() {
            // 中英模式徽章（点击可直接切换）
            mModeBadge.setText(mIsChineseMode ? "中·双拼" : "英·EN");
            GradientDrawable modeBg = (GradientDrawable) mModeBadge.getBackground();
            modeBg.setColor(mIsChineseMode ? COLOR_ACCENT_BLUE : COLOR_ACCENT_GREEN);

            // 标点徽章
            mPunctBadge.setText(mChinesePunctuation ? "中." : "En.");
            mPunctBadge.setVisibility(mIsChineseMode ? VISIBLE : GONE);

            // 设备状态徽章
            if (mHardwareKeyboardActive && !shouldShowSoftKeyboardKeys()) {
                mDeviceBadge.setText("⌨蓝牙");
            } else if (mHardwareKeyboardActive) {
                mDeviceBadge.setText("⌨软+蓝");
            } else if (shouldShowSoftKeyboardKeys()) {
                mDeviceBadge.setText("⌨软键");
            } else {
                mDeviceBadge.setText("⌨展开");
            }

            // 光标跟随开关徽章
            mFollowBadge.setText(mFollowCursorEnabled ? "光标后" : "固定栏");
            GradientDrawable followBg = (GradientDrawable) mFollowBadge.getBackground();
            followBg.setColor(mFollowCursorEnabled ? 0xFFE8F0FE : COLOR_PILL_BG);
            mFollowBadge.setTextColor(mFollowCursorEnabled ? COLOR_ACCENT_BLUE : COLOR_TEXT_DARK);

            // 编码与拼音实时预览
            String raw = mComposing.toString();
            if (raw.isEmpty()) {
                mComposingPreview.setText("");
                mClearBtn.setVisibility(GONE);
            } else {
                if (mIsChineseMode) {
                    String decoded = mEngine.formatPinyinPreview(raw);
                    mComposingPreview.setText(raw + " · " + decoded);
                } else {
                    mComposingPreview.setText(raw);
                }
                mClearBtn.setVisibility(VISIBLE);
            }

            Candidate def = getDefaultPromptCandidate();
            mTabBtn.setVisibility(def != null ? VISIBLE : GONE);
            if (def != null) {
                mTabBtn.setText("Tab↹");
            }

            // 仅当光标悬浮窗确已展示时才折叠底部候选行；否则保持底部候选行可见作为保底
            boolean hideBottomCandRow = mCursorPopupActive
                    && mCursorPopup != null
                    && mCursorPopup.isShowing()
                    && !mShowCandidateExpanded;
            mMidLine.setVisibility(hideBottomCandRow ? GONE : VISIBLE);
            mCandRow.setVisibility(hideBottomCandRow ? GONE : VISIBLE);
            if (hideBottomCandRow) {
                return;
            }

            // 候选词填充
            if (mCurrentPageCandidates.isEmpty()) {
                mCandidateStrip.removeAllViews();
                mEmptyHint.setVisibility(VISIBLE);
                if (mIsChineseMode) {
                    mEmptyHint.setText("微软双拼 · Tab补全默认词 · Shift+Space切英文 · 1~9选词 · -/=翻页");
                } else {
                    mEmptyHint.setText("English(lowercase) · Tab补全 · Shift+Space切中文 · 1~9选词 · Enter原串上屏");
                }
            } else {
                mEmptyHint.setVisibility(GONE);
                populateCandidateStrip(mCandidateStrip, 16f);
            }

            mPrevBtn.setTextColor(hasPrevPage() ? COLOR_ACCENT_BLUE : 0xFFB0BAC8);
            mNextBtn.setTextColor(hasNextPage() ? COLOR_ACCENT_BLUE : 0xFFB0BAC8);
            mExpandBtn.setVisibility(shouldShowSoftKeyboardKeys() && !mAllCandidates.isEmpty() ? VISIBLE : GONE);
            mExpandBtn.setText(mShowCandidateExpanded ? "⌃" : "⌄");
        }
    }

    /**
     * 候选词展开网格面板（方便触屏大范围浏览生僻字词）
     */
    private final class ExpandedCandidateView extends ScrollView {
        private final LinearLayout mRowsContainer;

        ExpandedCandidateView(Context context) {
            super(context);
            setBackgroundColor(COLOR_BAR_BG);
            mRowsContainer = new LinearLayout(context);
            mRowsContainer.setOrientation(LinearLayout.VERTICAL);
            mRowsContainer.setPadding(dp(8), dp(6), dp(8), dp(8));
            addView(mRowsContainer, new LayoutParams(
                    LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));
        }

        void refresh() {
            mRowsContainer.removeAllViews();
            int cols = 4;
            LinearLayout currentRow = null;
            for (int i = 0; i < mAllCandidates.size(); i++) {
                if (i % cols == 0) {
                    currentRow = new LinearLayout(getContext());
                    currentRow.setOrientation(LinearLayout.HORIZONTAL);
                    LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(
                            LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT);
                    rlp.bottomMargin = dp(6);
                    mRowsContainer.addView(currentRow, rlp);
                }
                final Candidate c = mAllCandidates.get(i);
                TextView cell = new TextView(getContext());
                cell.setText(c.text);
                cell.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16);
                cell.setTextColor(COLOR_TEXT_DARK);
                cell.setGravity(Gravity.CENTER);
                cell.setPadding(dp(4), dp(8), dp(4), dp(8));
                android.graphics.drawable.GradientDrawable gd =
                        new android.graphics.drawable.GradientDrawable();
                gd.setColor(Color.WHITE);
                gd.setCornerRadius(dp(6));
                cell.setBackground(gd);
                cell.setOnClickListener(v -> selectCandidate(c));
                LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(
                        0, LayoutParams.WRAP_CONTENT, 1f);
                clp.rightMargin = dp(6);
                currentRow.addView(cell, clp);
            }
        }
    }

    /**
     * 虚拟软键盘视图：
     * - 字母布局：支持微软双拼按键副标提示（如 Q=iu, H=ang, V=zh/ui），长按退格连续删除
     * - 数字符号布局：支持 0~9 及中英文常用标点
     * - Shift + Space 支持在软键盘上切换中英文
     */
    private final class SoftKeyboardView extends View {
        private static final int CODE_SHIFT = -1;
        private static final int CODE_BACKSPACE = -2;
        private static final int CODE_NUM_SWITCH = -3;
        private static final int CODE_MODE_SWITCH = -4;
        private static final int CODE_SPACE = 32;
        private static final int CODE_ENTER = 10;

        private final List<KeyDef> mKeys = new ArrayList<>();
        private KeyDef mActiveKey = null;
        private final Handler mRepeatHandler = new Handler(Looper.getMainLooper());
        private final Runnable mBackspaceRepeater = new Runnable() {
            @Override
            public void run() {
                if (mActiveKey != null && mActiveKey.code == CODE_BACKSPACE) {
                    handleBackspace();
                    mRepeatHandler.postDelayed(this, 65);
                }
            }
        };

        private final Paint mBgPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint mShadowPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint mLabelPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint mHintPaint = new Paint(Paint.ANTI_ALIAS_FLAG);

        private int mLastWidth = 0;

        SoftKeyboardView(Context context) {
            super(context);
            mLabelPaint.setTextAlign(Paint.Align.CENTER);
            mHintPaint.setTextAlign(Paint.Align.RIGHT);
        }

        private final class KeyDef {
            final String label;
            final String shuangpinHint;
            final int code;
            final boolean isFunc;
            final boolean isPrimary;
            final RectF rect = new RectF();

            KeyDef(String label, String shuangpinHint, int code, boolean isFunc, boolean isPrimary) {
                this.label = label;
                this.shuangpinHint = shuangpinHint;
                this.code = code;
                this.isFunc = isFunc;
                this.isPrimary = isPrimary;
            }
        }

        @Override
        protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
            int w = MeasureSpec.getSize(widthMeasureSpec);
            int h = dp(KEY_ROW_HEIGHT_DP * 4 + 22);
            setMeasuredDimension(w, h);
        }

        private void buildLayout(int width) {
            mKeys.clear();
            int padX = dp(4);
            int padTop = dp(6);
            int gapX = dp(4);
            int gapY = dp(5);
            int rowH = dp(KEY_ROW_HEIGHT_DP);

            if (mKeyboardLayoutMode == 0) {
                // Row 1: Q..P
                String[] r1 = {"q", "w", "e", "r", "t", "y", "u", "i", "o", "p"};
                String[] h1 = {"iu", "ia/ua", "e", "uan/er", "ue", "uai/ing", "sh/u", "ch/i", "o/uo", "un"};
                addUniformRow(r1, h1, 0, width, padX, padTop, gapX, rowH);

                // Row 2: A..L (两侧微缩)
                String[] r2 = {"a", "s", "d", "f", "g", "h", "j", "k", "l"};
                String[] h2 = {"a", "ong", "ang+", "en", "eng", "ang", "an", "ao", "ai"};
                int inset2 = (width - padX * 2) / 20;
                addUniformRow(r2, h2, 1, width - padX * 2 - inset2 * 2, padX + inset2, padTop + rowH + gapY, gapX, rowH);

                // Row 3: Shift, Z..M, Backspace
                float y3 = padTop + (rowH + gapY) * 2;
                float unit3 = (width - padX * 2 - gapX * 8f) / 10f;
                float x = padX;
                KeyDef shiftKey = new KeyDef("⇧", "", CODE_SHIFT, true, false);
                shiftKey.rect.set(x, y3, x + unit3 * 1.45f, y3 + rowH);
                mKeys.add(shiftKey);
                x += unit3 * 1.45f + gapX;

                String[] r3 = {"z", "x", "c", "v", "b", "n", "m"};
                String[] h3 = {"ei", "ie", "iao", "zh/ui", "ou", "in", "ian"};
                for (int i = 0; i < r3.length; i++) {
                    KeyDef k = new KeyDef(r3[i], h3[i], r3[i].charAt(0), false, false);
                    k.rect.set(x, y3, x + unit3, y3 + rowH);
                    mKeys.add(k);
                    x += unit3 + gapX;
                }
                KeyDef bsKey = new KeyDef("⌫", "", CODE_BACKSPACE, true, false);
                bsKey.rect.set(x, y3, width - padX, y3 + rowH);
                mKeys.add(bsKey);

                // Row 4: 123, 中/英, , , Space, ., Enter
                float y4 = padTop + (rowH + gapY) * 3;
                float usable4 = width - padX * 2 - gapX * 5f;
                float[] w4 = {0.14f, 0.14f, 0.10f, 0.36f, 0.10f, 0.16f};
                String[] l4 = {"123", "中/英", ",", "空格", ".", "回车"};
                int[] c4 = {CODE_NUM_SWITCH, CODE_MODE_SWITCH, ',', CODE_SPACE, '.', CODE_ENTER};
                boolean[] f4 = {true, true, false, false, false, true};
                boolean[] p4 = {false, false, false, false, false, true};
                float cx = padX;
                for (int i = 0; i < l4.length; i++) {
                    float kw = usable4 * w4[i];
                    KeyDef k = new KeyDef(l4[i], "", c4[i], f4[i], p4[i]);
                    k.rect.set(cx, y4, cx + kw, y4 + rowH);
                    mKeys.add(k);
                    cx += kw + gapX;
                }
            } else {
                // 数字符号面板
                String[] s1 = {"1", "2", "3", "4", "5", "6", "7", "8", "9", "0"};
                addCharRow(s1, 0, width, padX, padTop, gapX, rowH);

                String[] s2 = {"-", "=", "/", ":", ";", "(", ")", "!", "?", "@"};
                addCharRow(s2, 1, width, padX, padTop + rowH + gapY, gapX, rowH);

                float y3 = padTop + (rowH + gapY) * 2;
                String[] s3 = {"+", "*", "_", "\"", "'", "<", ">", "~", "\\"};
                float unit3 = (width - padX * 2 - gapX * 9f) / 10.6f;
                float x = padX;
                for (String ch : s3) {
                    KeyDef k = new KeyDef(ch, "", ch.charAt(0), false, false);
                    k.rect.set(x, y3, x + unit3, y3 + rowH);
                    mKeys.add(k);
                    x += unit3 + gapX;
                }
                KeyDef bsKey = new KeyDef("⌫", "", CODE_BACKSPACE, true, false);
                bsKey.rect.set(x, y3, width - padX, y3 + rowH);
                mKeys.add(bsKey);

                float y4 = padTop + (rowH + gapY) * 3;
                float usable4 = width - padX * 2 - gapX * 4f;
                float[] w4 = {0.16f, 0.14f, 0.40f, 0.14f, 0.16f};
                String[] l4 = {"返回", "中/英", "空格", ".", "回车"};
                int[] c4 = {CODE_NUM_SWITCH, CODE_MODE_SWITCH, CODE_SPACE, '.', CODE_ENTER};
                boolean[] f4 = {true, true, false, false, true};
                boolean[] p4 = {false, false, false, false, true};
                float cx = padX;
                for (int i = 0; i < l4.length; i++) {
                    float kw = usable4 * w4[i];
                    KeyDef k = new KeyDef(l4[i], "", c4[i], f4[i], p4[i]);
                    k.rect.set(cx, y4, cx + kw, y4 + rowH);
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

        @Override
        protected void onDraw(Canvas canvas) {
            int w = getWidth();
            if (w <= 0) return;
            if (w != mLastWidth || mKeys.isEmpty()) {
                mLastWidth = w;
                buildLayout(w);
            }

            float radius = dp(6);
            mShadowPaint.setColor(COLOR_KEY_SHADOW);
            mHintPaint.setColor(0xFF7C8B9E);
            mHintPaint.setTextSize(sp(9.5f));

            for (KeyDef k : mKeys) {
                boolean pressed = (k == mActiveKey);
                RectF shadowRect = new RectF(k.rect.left, k.rect.top + dp(1.5f),
                        k.rect.right, k.rect.bottom + dp(1.5f));
                canvas.drawRoundRect(shadowRect, radius, radius, mShadowPaint);

                int bg;
                if (pressed) {
                    bg = COLOR_KEY_PRESSED;
                } else if (k.isPrimary) {
                    bg = COLOR_ACCENT_BLUE;
                } else if (k.code == CODE_SHIFT && mSoftShiftState != SHIFT_OFF) {
                    bg = COLOR_ACCENT_BLUE;
                } else if (k.isFunc) {
                    bg = COLOR_KEY_FUNC_BG;
                } else {
                    bg = COLOR_KEY_BG;
                }
                mBgPaint.setColor(bg);
                canvas.drawRoundRect(k.rect, radius, radius, mBgPaint);

                // 绘制主标签
                String text = resolveDisplayLabel(k);
                boolean lightText = k.isPrimary || (k.code == CODE_SHIFT && mSoftShiftState != SHIFT_OFF);
                mLabelPaint.setColor(lightText ? Color.WHITE : COLOR_TEXT_DARK);
                mLabelPaint.setTextSize(k.label.length() > 1 ? sp(13.5f) : sp(19f));
                mLabelPaint.setTypeface((k.isPrimary || k.code == CODE_SPACE)
                        ? Typeface.DEFAULT_BOLD : Typeface.DEFAULT);
                Paint.FontMetrics fm = mLabelPaint.getFontMetrics();
                float cy = k.rect.centerY() - (fm.ascent + fm.descent) / 2f;
                canvas.drawText(text, k.rect.centerX(), cy, mLabelPaint);

                // 中文双拼模式下显示小巧的微软双拼韵母提示
                if (mIsChineseMode && !k.shuangpinHint.isEmpty()) {
                    canvas.drawText(k.shuangpinHint, k.rect.right - dp(3), k.rect.top + dp(11), mHintPaint);
                }
            }
        }

        private String resolveDisplayLabel(KeyDef k) {
            if (k.code == CODE_SPACE) {
                return mIsChineseMode ? "微软双拼 (空格)" : "English (Space)";
            }
            if (k.code == CODE_MODE_SWITCH) {
                return mIsChineseMode ? "中/英" : "英/中";
            }
            if (k.code == CODE_ENTER) {
                return mComposing.length() > 0 ? "上屏" : "回车";
            }
            if (k.code == CODE_SHIFT) {
                return mSoftShiftState == SHIFT_LOCK ? "⇪" : "⇧";
            }
            if (k.code >= 'a' && k.code <= 'z') {
                if (!mIsChineseMode && mSoftShiftState != SHIFT_OFF) {
                    return k.label.toUpperCase(Locale.ROOT);
                }
                return mIsChineseMode ? k.label.toUpperCase(Locale.ROOT) : k.label;
            }
            return k.label;
        }

        @Override
        public boolean onTouchEvent(MotionEvent event) {
            int action = event.getActionMasked();
            float x = event.getX();
            float y = event.getY();

            if (action == MotionEvent.ACTION_DOWN) {
                mActiveKey = findKey(x, y);
                if (mActiveKey != null && mActiveKey.code == CODE_BACKSPACE) {
                    mRepeatHandler.removeCallbacks(mBackspaceRepeater);
                    mRepeatHandler.postDelayed(mBackspaceRepeater, 380);
                }
                invalidate();
                return true;
            } else if (action == MotionEvent.ACTION_MOVE) {
                KeyDef hit = findKey(x, y);
                if (hit != mActiveKey) {
                    mRepeatHandler.removeCallbacks(mBackspaceRepeater);
                    mActiveKey = hit;
                    invalidate();
                }
                return true;
            } else if (action == MotionEvent.ACTION_UP) {
                mRepeatHandler.removeCallbacks(mBackspaceRepeater);
                KeyDef target = findKey(x, y);
                mActiveKey = null;
                invalidate();
                if (target != null) {
                    dispatchSoftKey(target);
                }
                return true;
            } else if (action == MotionEvent.ACTION_CANCEL) {
                mRepeatHandler.removeCallbacks(mBackspaceRepeater);
                mActiveKey = null;
                invalidate();
                return true;
            }
            return super.onTouchEvent(event);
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
            switch (k.code) {
                case CODE_SHIFT:
                    mSoftShiftState = (mSoftShiftState + 1) % 3;
                    invalidate();
                    break;
                case CODE_BACKSPACE:
                    handleBackspace();
                    break;
                case CODE_NUM_SWITCH:
                    mKeyboardLayoutMode = (mKeyboardLayoutMode == 0) ? 1 : 0;
                    mKeys.clear();
                    invalidate();
                    break;
                case CODE_MODE_SWITCH:
                    toggleChineseEnglishMode();
                    break;
                case CODE_SPACE:
                    // 若虚拟键盘激活了 Shift 再点空格，也支持 Shift+Space 切换中英
                    if (mSoftShiftState != SHIFT_OFF) {
                        mSoftShiftState = SHIFT_OFF;
                        handleModeToggleFromShortcut();
                    } else {
                        handleSpaceKey();
                    }
                    break;
                case CODE_ENTER:
                    if (mComposing.length() > 0) {
                        commitRawComposingDirectly();
                    } else {
                        if (!sendDefaultEditorAction(true)) {
                            sendDownUpKeyEvents(KeyEvent.KEYCODE_ENTER);
                        }
                    }
                    break;
                default:
                    char ch = (char) k.code;
                    if (ch >= 'a' && ch <= 'z') {
                        if (mIsChineseMode) {
                            if (mSoftShiftState != SHIFT_OFF && mComposing.length() == 0) {
                                commitTextDirect(String.valueOf(Character.toUpperCase(ch)));
                                if (mSoftShiftState == SHIFT_ONCE) {
                                    mSoftShiftState = SHIFT_OFF;
                                    invalidate();
                                }
                            } else {
                                appendComposingChar(ch);
                            }
                        } else {
                            boolean upper = (mSoftShiftState != SHIFT_OFF);
                            appendComposingChar(upper ? Character.toUpperCase(ch) : ch);
                            if (mSoftShiftState == SHIFT_ONCE) {
                                mSoftShiftState = SHIFT_OFF;
                                invalidate();
                            }
                        }
                    } else if (Character.isDigit(ch)) {
                        if (mComposing.length() > 0 && ch >= '1' && ch <= '9') {
                            int idx = (ch - '1');
                            if (idx < mCurrentPageCandidates.size()) {
                                selectCandidate(mCurrentPageCandidates.get(idx));
                            } else if (!mCurrentPageCandidates.isEmpty()) {
                                selectCandidate(mCurrentPageCandidates.get(0));
                                commitCharWithSmartState(ch);
                            }
                        } else {
                            commitCharWithSmartState(ch);
                        }
                    } else if (mComposing.length() > 0 && ch == '-') {
                        prevPage();
                    } else if (mComposing.length() > 0 && ch == '=') {
                        nextPage();
                    } else {
                        handleSymbolInput(ch);
                    }
                    break;
            }
        }
    }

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

    // =========================================================================
    // 10. 桌面入口与设置/测试/双拼键位图页面（MainActivity）
    // =========================================================================

    /**
     * 应用桌面图标入口：
     * - 方便在桌面直接长按删除/卸载应用
     * - 引导前往系统设置启用并切换本输入法
     * - 提供实时输入测试框（兼容蓝牙与虚拟键盘）
     * - 完整展示微软双拼键位方案与快捷键说明
     */
    public static final class MainActivity extends Activity {
        private TextView mStatusText;
        private EditText mTestInput;

        @Override
        protected void onCreate(Bundle savedInstanceState) {
            super.onCreate(savedInstanceState);

            ScrollView scroll = new ScrollView(this);
            scroll.setBackgroundColor(0xFFF4F6FA);

            LinearLayout root = new LinearLayout(this);
            root.setOrientation(LinearLayout.VERTICAL);
            root.setPadding(actDp(16), actDp(18), actDp(16), actDp(28));
            scroll.addView(root, new ViewGroup.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

            // 标题与状态卡片
            LinearLayout headerCard = createCard();
            TextView title = new TextView(this);
            title.setText("灵动双拼输入法");
            title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 21);
            title.setTypeface(Typeface.DEFAULT_BOLD);
            title.setTextColor(0xFF0F172A);
            headerCard.addView(title);

            TextView pkgInfo = new TextView(this);
            pkgInfo.setText("包名：" + getPackageName() + " · 微软双拼 + English");
            pkgInfo.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
            pkgInfo.setTextColor(COLOR_TEXT_MUTED);
            pkgInfo.setPadding(0, actDp(4), 0, actDp(10));
            headerCard.addView(pkgInfo);

            mStatusText = new TextView(this);
            mStatusText.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f);
            mStatusText.setPadding(actDp(10), actDp(8), actDp(10), actDp(8));
            GradientDrawable stBg = new GradientDrawable();
            stBg.setColor(0xFFE8F0FE);
            stBg.setCornerRadius(actDp(8));
            mStatusText.setBackground(stBg);
            headerCard.addView(mStatusText);

            LinearLayout btnRow1 = new LinearLayout(this);
            btnRow1.setOrientation(LinearLayout.HORIZONTAL);
            btnRow1.setPadding(0, actDp(12), 0, 0);

            Button enableBtn = createActionButton("1. 启用输入法", COLOR_ACCENT_BLUE, Color.WHITE);
            enableBtn.setOnClickListener(v -> {
                try {
                    startActivity(new Intent(Settings.ACTION_INPUT_METHOD_SETTINGS));
                } catch (Exception ignored) {
                }
            });
            LinearLayout.LayoutParams b1Lp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            b1Lp.rightMargin = actDp(8);
            btnRow1.addView(enableBtn, b1Lp);

            Button switchBtn = createActionButton("2. 切换输入法", COLOR_ACCENT_GREEN, Color.WHITE);
            switchBtn.setOnClickListener(v -> {
                InputMethodManager imm = (InputMethodManager) getSystemService(Context.INPUT_METHOD_SERVICE);
                if (imm != null) {
                    imm.showInputMethodPicker();
                }
            });
            btnRow1.addView(switchBtn, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            headerCard.addView(btnRow1);

            Button appInfoBtn = createActionButton("应用详情 / 卸载应用", 0xFFE2E8F0, COLOR_TEXT_DARK);
            appInfoBtn.setOnClickListener(v -> {
                Intent intent = new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS);
                intent.setData(Uri.parse("package:" + getPackageName()));
                startActivity(intent);
            });
            LinearLayout.LayoutParams infoLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            infoLp.topMargin = actDp(8);
            headerCard.addView(appInfoBtn, infoLp);

            root.addView(headerCard, cardLayoutParams());

            // 输入测试卡片
            LinearLayout testCard = createCard();
            TextView testTitle = createSectionTitle("输入测试区");
            testCard.addView(testTitle);

            mTestInput = new EditText(this);
            mTestInput.setHint("点击此处测试：微软双拼整句(如 jntmtmqivfbuco)、英文小写提示、Tab补全默认词、Shift+Space切中英、1~9选词、-/=翻页、Enter原串上屏");
            mTestInput.setMinLines(3);
            mTestInput.setGravity(Gravity.TOP | Gravity.START);
            mTestInput.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
            mTestInput.setTextColor(COLOR_TEXT_DARK);
            mTestInput.setPadding(actDp(10), actDp(10), actDp(10), actDp(10));
            GradientDrawable etBg = new GradientDrawable();
            etBg.setColor(0xFFF8FAFC);
            etBg.setCornerRadius(actDp(8));
            etBg.setStroke(actDp(1), 0xFFCBD5E1);
            mTestInput.setBackground(etBg);
            LinearLayout.LayoutParams etLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            etLp.topMargin = actDp(8);
            testCard.addView(mTestInput, etLp);

            LinearLayout testBtnRow = new LinearLayout(this);
            testBtnRow.setOrientation(LinearLayout.HORIZONTAL);
            testBtnRow.setPadding(0, actDp(8), 0, 0);

            Button focusBtn = createActionButton("聚焦测试框", COLOR_ACCENT_BLUE, Color.WHITE);
            focusBtn.setOnClickListener(v -> {
                mTestInput.requestFocus();
                InputMethodManager imm = (InputMethodManager) getSystemService(Context.INPUT_METHOD_SERVICE);
                if (imm != null) {
                    imm.showSoftInput(mTestInput, 0);
                }
            });
            LinearLayout.LayoutParams fbLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            fbLp.rightMargin = actDp(8);
            testBtnRow.addView(focusBtn, fbLp);

            Button clearTestBtn = createActionButton("清空测试文本", 0xFFE2E8F0, COLOR_TEXT_DARK);
            clearTestBtn.setOnClickListener(v -> mTestInput.setText(""));
            testBtnRow.addView(clearTestBtn, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            testCard.addView(testBtnRow);

            root.addView(testCard, cardLayoutParams());

            // 微软双拼方案键位图卡片
            LinearLayout keymapCard = createCard();
            keymapCard.addView(createSectionTitle("微软双拼方案键位图"));

            TextView kmHint = new TextView(this);
            kmHint.setText("声母：zh→V  ch→I  sh→U  其余声母同字母；零声母：O + 韵母键（兼容 aa/ee/ai/an/ao/ei/en/er）");
            kmHint.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
            kmHint.setTextColor(COLOR_TEXT_MUTED);
            kmHint.setPadding(0, actDp(4), 0, actDp(8));
            keymapCard.addView(kmHint);

            addKeymapRow(keymapCard, new String[][]{
                    {"Q", "iu"}, {"W", "ia/ua"}, {"E", "e"}, {"R", "uan/er"}, {"T", "ue/ve"},
                    {"Y", "uai/ing"}, {"U", "sh/u"}, {"I", "ch/i"}, {"O", "零/o/uo"}, {"P", "un"}
            });
            addKeymapRow(keymapCard, new String[][]{
                    {"A", "a"}, {"S", "ong/iong"}, {"D", "iang/uang"}, {"F", "en"}, {"G", "eng"},
                    {"H", "ang"}, {"J", "an"}, {"K", "ao"}, {"L", "ai"}, {";", "ing"}
            });
            addKeymapRow(keymapCard, new String[][]{
                    {"Z", "ei"}, {"X", "ie"}, {"C", "iao"}, {"V", "zh/ui/ü"},
                    {"B", "ou"}, {"N", "in"}, {"M", "ian"}
            });

            TextView shortcuts = new TextView(this);
            shortcuts.setText("快捷键：Shift+Space 中英切换 · Tab 补全默认词 · 1~9 选词 · -/= 翻页 · Enter 原串直接上屏 · Ctrl+. 中英标点");
            shortcuts.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
            shortcuts.setTextColor(COLOR_TEXT_DARK);
            shortcuts.setPadding(0, actDp(8), 0, 0);
            keymapCard.addView(shortcuts);

            root.addView(keymapCard, cardLayoutParams());

            setContentView(scroll);
            refreshImeStatus();
        }

        @Override
        protected void onResume() {
            super.onResume();
            refreshImeStatus();
        }

        private void refreshImeStatus() {
            InputMethodManager imm = (InputMethodManager) getSystemService(Context.INPUT_METHOD_SERVICE);
            boolean enabled = false;
            boolean isDefault = false;
            String myPkg = getPackageName();
            if (imm != null) {
                for (InputMethodInfo info : imm.getEnabledInputMethodList()) {
                    if (myPkg.equals(info.getPackageName())) {
                        enabled = true;
                        break;
                    }
                }
            }
            String defId = Settings.Secure.getString(getContentResolver(), Settings.Secure.DEFAULT_INPUT_METHOD);
            if (defId != null) {
                ComponentName cn = ComponentName.unflattenFromString(defId);
                isDefault = (cn != null && myPkg.equals(cn.getPackageName())) || defId.startsWith(myPkg + "/");
            }
            String statusMsg = "系统启用状态：" + (enabled ? "已启用 ✓" : "未启用（请点击“1. 启用输入法”）")
                    + "\n当前默认输入法：" + (isDefault ? "已设为当前输入法 ✓" : "未切换（请点击“2. 切换输入法”）");
            mStatusText.setText(statusMsg);
            mStatusText.setTextColor((enabled && isDefault) ? 0xFF166534 : 0xFF1E3A8A);
            ((GradientDrawable) mStatusText.getBackground())
                    .setColor((enabled && isDefault) ? 0xFFDCFCE7 : 0xFFE8F0FE);
        }

        private LinearLayout createCard() {
            LinearLayout card = new LinearLayout(this);
            card.setOrientation(LinearLayout.VERTICAL);
            card.setPadding(actDp(14), actDp(14), actDp(14), actDp(14));
            GradientDrawable gd = new GradientDrawable();
            gd.setColor(Color.WHITE);
            gd.setCornerRadius(actDp(12));
            gd.setStroke(actDp(1), 0xFFE2E8F0);
            card.setBackground(gd);
            return card;
        }

        private LinearLayout.LayoutParams cardLayoutParams() {
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            lp.bottomMargin = actDp(12);
            return lp;
        }

        private TextView createSectionTitle(String text) {
            TextView tv = new TextView(this);
            tv.setText(text);
            tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16);
            tv.setTypeface(Typeface.DEFAULT_BOLD);
            tv.setTextColor(0xFF0F172A);
            return tv;
        }

        private Button createActionButton(String text, int bgColor, int textColor) {
            Button btn = new Button(this);
            btn.setText(text);
            btn.setAllCaps(false);
            btn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f);
            btn.setTypeface(Typeface.DEFAULT_BOLD);
            btn.setTextColor(textColor);
            GradientDrawable gd = new GradientDrawable();
            gd.setColor(bgColor);
            gd.setCornerRadius(actDp(8));
            btn.setBackground(gd);
            btn.setPadding(actDp(10), actDp(8), actDp(10), actDp(8));
            return btn;
        }

        private void addKeymapRow(LinearLayout parent, String[][] items) {
            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            rlp.bottomMargin = actDp(5);
            for (int i = 0; i < items.length; i++) {
                LinearLayout cell = new LinearLayout(this);
                cell.setOrientation(LinearLayout.VERTICAL);
                cell.setGravity(Gravity.CENTER);
                cell.setPadding(actDp(2), actDp(5), actDp(2), actDp(5));
                GradientDrawable gd = new GradientDrawable();
                gd.setColor(0xFFF1F5F9);
                gd.setCornerRadius(actDp(6));
                gd.setStroke(actDp(1), 0xFFCBD5E1);
                cell.setBackground(gd);

                TextView keyTv = new TextView(this);
                keyTv.setText(items[i][0]);
                keyTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
                keyTv.setTypeface(Typeface.DEFAULT_BOLD);
                keyTv.setTextColor(COLOR_ACCENT_BLUE);
                keyTv.setGravity(Gravity.CENTER);
                cell.addView(keyTv);

                TextView valTv = new TextView(this);
                valTv.setText(items[i][1]);
                valTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 8.5f);
                valTv.setTextColor(COLOR_TEXT_DARK);
                valTv.setGravity(Gravity.CENTER);
                valTv.setSingleLine(true);
                cell.addView(valTv);

                LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(
                        0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
                if (i + 1 < items.length) {
                    clp.rightMargin = actDp(3);
                }
                row.addView(cell, clp);
            }
            parent.addView(row, rlp);
        }

        private int actDp(float v) {
            return Math.round(TypedValue.applyDimension(
                    TypedValue.COMPLEX_UNIT_DIP, v, getResources().getDisplayMetrics()));
        }
    }
}
