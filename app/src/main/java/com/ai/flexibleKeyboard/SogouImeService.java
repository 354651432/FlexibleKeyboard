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

    // =========================================================================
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


    final StringBuilder mComposing = new StringBuilder();
    final List<Candidate> mAllCandidates = new ArrayList<>();
    final List<Candidate> mCurrentPageCandidates = new ArrayList<>();
    final List<Integer> mPageStarts = new ArrayList<>();
    int mPageIndex = 0;

    /** 输入法核心模式状态 */
    boolean mIsChineseMode = true;       // true=微软双拼, false=English
    boolean mChinesePunctuation = true;  // true=中文全角标点, false=英文半角标点
    boolean mHardwareKeyboardActive = false;
    boolean mForceShowSoftKeyboard = false;
    boolean mForceHideSoftKeyboard = false;
    boolean mShowCandidateExpanded = false;

    int mSoftShiftState = SHIFT_OFF;
    boolean mHwShiftDown = false;
    boolean mHwCtrlDown = false;

    /** 虚拟键盘子面板：0=字母(含双拼提示), 1=数字/符号 */
    int mKeyboardLayoutMode = 0;

    /** 智能成对引号状态与智能小数点状态 */
    boolean mQuoteDoubleOpen = true;
    boolean mQuoteSingleOpen = true;
    boolean mAutoSpacePending = false;
    String mLastCommittedChinese = "";

    /** 拦截按键抬起记录，防止已处理快捷键透传 */
    final Set<Integer> mSwallowedKeyUps = new HashSet<>();

    /** 光标跟随候选窗状态 */
    boolean mFollowCursorEnabled = true;
    boolean mHasValidCursorAnchor = false;
    float mCursorScreenX = 0f;
    float mCursorScreenTopY = 0f;
    float mCursorScreenBottomY = 0f;
    boolean mCursorPopupActive = false;
    EditorInfo mCurrentEditorInfo = null;
    PopupWindow mCursorPopup;
    CursorCandidatePopupView mCursorPopupView;

    /** UI 视图引用（统一挂在 InputView 内，蓝牙模式下隐藏软键盘区域仅保留状态与候选栏） */
    StatusCandidateBarView mSoftBarView;
    LinearLayout mInputRootView;
    SoftKeyboardView mSoftKeyboardView;
    ExpandedCandidateView mExpandedCandidateView;

    /** 词库与引擎 */
    final ImeEngine mEngine = new ImeEngine();
    SharedPreferences mPrefs;

    // =========================================================================
    // 3. 生命周期与蓝牙/物理键盘检测
    // =========================================================================

    @Override
    public void onCreate() {
        super.onCreate();
        mPrefs = getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
        mEngine.attach(this);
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

    boolean shouldShowSoftKeyboardKeys() {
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

        mSoftBarView = new StatusCandidateBarView(this, this);
        mInputRootView.addView(mSoftBarView, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        mExpandedCandidateView = new ExpandedCandidateView(this, this);
        mExpandedCandidateView.setVisibility(View.GONE);
        mInputRootView.addView(mExpandedCandidateView, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(200)));

        mSoftKeyboardView = new SoftKeyboardView(this, this);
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

    void toggleKeyboardVisibilityMode() {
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

    void openImeSettingsPage() {
        Intent intent = new Intent(this, MainActivity.class);
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        startActivity(intent);
    }

    /** 任务栏（输入法状态栏）里的“切换系统输入法”入口：直接弹出系统输入法选择器 */
    void showSystemImePicker() {
        try {
            InputMethodManager imm =
                    (InputMethodManager) getSystemService(Context.INPUT_METHOD_SERVICE);
            if (imm != null) {
                imm.showInputMethodPicker();
            }
        } catch (Exception ignored) {
        }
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

    void handleModeToggleFromShortcut() {
        if (mComposing.length() > 0) {
            commitRawComposingDirectly();
        }
        toggleChineseEnglishMode();
    }

    void toggleChineseEnglishMode() {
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

    void togglePunctuationMode() {
        mChinesePunctuation = !mChinesePunctuation;
        refreshAllBars();
    }

    void appendComposingChar(char ch) {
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
    boolean handleTabCompletion() {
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

    Candidate getDefaultPromptCandidate() {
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

    void toggleFollowCursorMode() {
        mFollowCursorEnabled = !mFollowCursorEnabled;
        if (!mFollowCursorEnabled) {
            dismissCursorPopup();
        } else {
            requestCursorMonitor();
        }
        paginateCandidates();
        refreshAllBars();
    }

    void handleBackspace() {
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

    /**
     * 软键盘 L 键右侧的专用 “ing” 键：
     * - 中文双拼：优先按韵母键 ';'（声母后接 ing），零声母/新音节时按 "o"+"y" 组成 ing
     * - 英文模式：直接补上 ing 三个字母
     */
    void handleIngKey() {
        if (mIsChineseMode) {
            String cur = mComposing.toString();
            if (cur.length() % 2 == 1 && mEngine.canAppendSemicolonShuangpin(cur)) {
                appendComposingChar(';');
            } else if (cur.length() % 2 == 0) {
                // 零声母 ing：严格按微软双拼用 o + ; （ying）
                appendComposingChar('o');
                appendComposingChar(';');
            } else {
                appendComposingChar(';');
            }
        } else {
            appendComposingChar('i');
            appendComposingChar('n');
            appendComposingChar('g');
        }
    }

    void handleSpaceKey() {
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
    void commitRawComposingDirectly() {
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

    void handleSymbolInput(char asciiSymbol) {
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

    void commitCharWithSmartState(char ch) {
        mAutoSpacePending = false;
        commitTextDirect(String.valueOf(ch));
    }

    void commitTextDirect(String text) {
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

    void resetComposingState(boolean finishInEditor) {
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

    void selectCandidate(Candidate cand) {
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

    void prevPage() {
        if (mPageIndex > 0) {
            mPageIndex--;
            applyCurrentPageSlice();
            refreshAllBars();
        }
    }

    void nextPage() {
        if (mPageIndex + 1 < mPageStarts.size()) {
            mPageIndex++;
            applyCurrentPageSlice();
            refreshAllBars();
        }
    }

    boolean hasPrevPage() {
        return mPageIndex > 0;
    }

    boolean hasNextPage() {
        return mPageIndex + 1 < mPageStarts.size();
    }

    /**
     * 基于当前候选栏可用宽度计算分页边界，保证每页 1..9 条不截断、不溢出，
     * 与键盘数字键 1..9 一一对应。
     */
    void paginateCandidates() {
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

    void applyCurrentPageSlice() {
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
        return Math.min(dm.widthPixels - dp(20), dp(CURSOR_POPUP_MAX_WIDTH_DP));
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

    void refreshAllBars() {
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
            mCursorPopupView = new CursorCandidatePopupView(this, this);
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
