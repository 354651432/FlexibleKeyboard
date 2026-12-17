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
import android.graphics.PixelFormat;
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
import android.view.WindowManager;
import android.view.Window;
import android.view.inputmethod.CursorAnchorInfo;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.ExtractedText;
import android.view.inputmethod.ExtractedTextRequest;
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
import android.widget.Toast;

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
public class FlexibleKeyboardInputMethodService extends InputMethodService {

    // =========================================================================
    // 1. 可调配置常量（配色/尺寸统一见 ImeTheme）
    // =========================================================================

    private static final String PREFS_NAME = "flexible_ime_prefs";
    /** 老版本存在 SharedPreferences 里的键名（仅供 SettingsDb 一次性迁移） */
    /** 中文方案：false = 微软双拼，true = 全拼 */
    /** 英文模式：是否开启补全（空格/Tab 补全提示词） */
    /** 候选窗里 Shift+Backspace 删掉的词（编码\u0001词，分号分隔） */
    /** Shift+Backspace 二次确认的有效期（毫秒） */
    private static final long PENDING_DELETE_WINDOW_MS = 10000L;

    /** 复用的轻提示 Toast，保证同一时刻只显示最新一条提示 */
    private Toast mHintToast;

    /**
     * requestShowSelf 的强制显示标志位（SHOW_EXPLICIT | SHOW_IMPLICIT = 3）：
     * 蓝牙键盘断开后立即把输入法窗口拉回来，保证虚拟键盘第一时间出现。
     */
    private static final int FORCE_SHOW_INPUT_FLAGS = 3;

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
    /** 编码内部的光标位置（0..mComposing.length()）：Ctrl+F/B 挪它，退格/输入都按它前后进行 */
    int mComposingCaret = 0;
    /** 编码在编辑器里的绝对起点，用于把光标摆回编码内部 */
    int mComposingStart = 0;
    final List<Candidate> mAllCandidates = new ArrayList<>();
    final List<Candidate> mCurrentPageCandidates = new ArrayList<>();
    final List<Integer> mPageStarts = new ArrayList<>();
    int mPageIndex = 0;
    /** bar 形态下高亮的候选（当前页内的下标，←→ 可移动） */
    int mBarSel = 0;

    /** 输入法核心模式状态 */
    boolean mIsChineseMode = true;       // true=中文(双拼或全拼), false=English
    /** 当前中文方案：false = 微软双拼（默认），true = 全拼 */
    boolean mFullPinyin = false;
    /** 英文模式下的「补全」开关：开=空格/Tab 补全提示词；关=纯打字，空格就是空格 */
    boolean mEnCompletion = true;
    boolean mChinesePunctuation = true;  // true=中文全角标点, false=英文半角标点
    boolean mHardwareKeyboardActive = false;
    /** 供 onConfigurationChanged 判断"硬件键盘真的插拔了"，旋转屏幕不算 */
    private boolean mLastHwActiveForConfig = false;
    boolean mForceShowSoftKeyboard = false;
    boolean mForceHideSoftKeyboard = false;
    boolean mShowCandidateExpanded = false;

    int mSoftShiftState = SHIFT_OFF;
    boolean mHwShiftDown = false;
    boolean mHwCtrlDown = false;
    /** Alt 码输入（仿 Windows：按住 Alt 敲十进制码点，松开 Alt 上屏该字符） */
    private boolean mHwAltDown = false;
    private final StringBuilder mHwAltCodeBuf = new StringBuilder();
    /**
     * Alt 码输入的兜底提交：按住 Alt 敲完数字后，有些 ROM 不会把 Alt 抬起事件交给输入法，
     * 所以最后一位数字后 1.5 秒内没有新数字就自动提交，保证一定上屏。
     */
    private final android.os.Handler mAltHandler =
            new android.os.Handler(android.os.Looper.getMainLooper());
    private final Runnable mAltCommitTask = new Runnable() {
        @Override
        public void run() {
            commitAltCodePoint();
        }
    };

    /** 候选窗 Shift+Backspace 的待确认状态：第一次按只提示，第二次按才真的删 */
    private String mPendingDeleteCode = null;
    private String mPendingDeleteText = null;
    private long mPendingDeleteAt = 0L;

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
    /** 上次补请求光标锚点的时间（限频，避免每帧都请求） */
    long mLastAnchorRequestMs = 0L;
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

    /** 词库与引擎 */
    final ImeEngine mEngine = new ImeEngine();
    SharedPreferences mPrefs;
    /** 状态默认值 / 用户词 / 屏蔽词的唯一持久化（SQLite） */
    SettingsDb mSettings;
    /** 虚拟键盘按键特效开关（设置页可关） */
    boolean mKeyEffects = true;
    /** 上屏时在光标处喷火花粒子（设置页可关） */
    boolean mCursorParticles = true;

    // =========================================================================
    // 3. 生命周期与蓝牙/物理键盘检测
    // =========================================================================

    @Override
    public void onCreate() {
        // <service> 上的 android:theme 不是合法属性，会被直接忽略；输入法窗口想透明
        // 必须在建窗口之前把主题设进来，否则窗口 format 一直是 OPAQUE，
        // 底层应用透不出来，状态栏那条就变成横跨整屏的灰带
        int imeTheme = getResources().getIdentifier("ImeServiceTheme", "style", getPackageName());
        if (imeTheme != 0) {
            setTheme(imeTheme);
        }
        super.onCreate();
        sInstance = this;
        applyTransparentImeWindow();
        mPrefs = getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
        mSettings = SettingsDb.get(this);
        mEngine.attach(this);
        // 学习/屏蔽变更单条写库（后台线程），不再每次上屏都整份序列化回写 SharedPreferences
        mEngine.setLearningListener(new ImeEngine.LearningListener() {
            @Override
            public void onUserWord(String code, String word, int score) {
                mSettings.putUserWord(code, word, score);
            }

            @Override
            public void onUserWordRemoved(String code, String word) {
                mSettings.deleteUserWord(code, word);
            }

            @Override
            public void onBlockedWord(String code, String word) {
                mSettings.putBlockedWord(code, word);
                // 屏蔽后用户词库里的同一条记录也一并清掉
                mSettings.deleteUserWord(code, word);
            }

            @Override
            public void onBlockedWordRemoved(String code, String word) {
                mSettings.deleteBlockedWord(code, word);
            }
        });
        // 状态默认值全部来自 settings.db（老版本存在 prefs 里，首次启动同步迁移）
        mSettings.migrateFromPrefs(mPrefs);
        // 深色模式：先把配色准备好，输入视图创建时直接用对的那一套
        ImeTheme.applyMode(this, mSettings.getInt(SettingsDb.K_DARK_MODE));
        loadSettingsFromDb(false);
        // 词库较大（内置基础词库 + 社区词库 + 用户词库），放到后台线程加载，
        // 避免输入法首次唤出时界面卡住；真正敲键时 queryChineseShuangpin 内的
        // ensureLoaded() 会等这次加载完成（synchronized）。
        new Thread(() -> {
            // 先恢复「用户删掉的词」，再装载用户词库，删过的词不会被重新装回来
            mEngine.loadBlockedWords(mSettings.loadBlockedWords());
            // 与 ensureLoaded 同锁，保证查询线程不会读到半成品词库
            synchronized (mEngine) {
                mEngine.ensureLoaded();
                mEngine.loadUserWords(mSettings.loadUserWords());
            }
            // 调频记录预热放在后台线程，避免第一次按键时在输入线程上读磁盘
            PickHistoryDb.get(this).warmUp();
        }, "ime-dict-loader").start();
        refreshHardwareKeyboardStatus();
        registerInputDeviceMonitor();
    }

    /** 从 settings.db 读取全部状态（默认值也在库里，缺键时由 SettingsDb 兜底） */
    private void loadSettingsFromDb(boolean reloadWords) {
        boolean oldFull = mFullPinyin;
        boolean oldPunct = mChinesePunctuation;
        boolean oldMode = mIsChineseMode;
        mFullPinyin = mSettings.getBool(SettingsDb.K_FULL_PINYIN);
        mEnCompletion = mSettings.getBool(SettingsDb.K_EN_COMPLETION);
        mFollowCursorEnabled = mSettings.getBool(SettingsDb.K_FOLLOW_CURSOR);
        mChinesePunctuation = mSettings.getBool(SettingsDb.K_CHINESE_PUNCTUATION);
        mIsChineseMode = mSettings.getBool(SettingsDb.K_DEFAULT_CHINESE);
        mKeyEffects = mSettings.getBool(SettingsDb.K_KEY_EFFECTS);
        mCursorParticles = mSettings.getBool(SettingsDb.K_CURSOR_PARTICLES);
        mEngine.setFullPinyin(mFullPinyin);
        // 外观：设置里的选择或系统夜间开关变了，输入视图要按新配色重建一次
        if (ImeTheme.applyMode(this, mSettings.getInt(SettingsDb.K_DARK_MODE))
                && mInputRootView != null) {
            rebuildInputViewForTheme();
        }
        // 设置页改过方案/标点后键帽要重建（符号键 ¥/$、《》/<>、ing 键位都跟着变）
        if (mSoftKeyboardView != null
                && (oldFull != mFullPinyin || oldPunct != mChinesePunctuation || oldMode != mIsChineseMode)) {
            mSoftKeyboardView.rebuildKeys();
        }
        if (reloadWords) {
            reloadLexiconFromDb();
        }
    }

    /** 运行中的输入法实例（设置页改词表后要即时同步给它） */
    private static FlexibleKeyboardInputMethodService sInstance;

    /**
     * 设置页增删了用户词 / 屏蔽词后调用：让正在运行的输入法立刻重装内存词表，
     * 不必等用户把键盘收起来再唤出。
     */
    static void notifyLexiconChanged() {
        final FlexibleKeyboardInputMethodService svc = sInstance;
        if (svc == null) {
            return;
        }
        android.os.Handler h = new android.os.Handler(android.os.Looper.getMainLooper());
        h.post(() -> {
            try {
                svc.reloadLexiconFromDb();
                svc.refreshAllBars();
            } catch (Throwable ignored) {
            }
        });
    }

    /**
     * 设置页切换了「光标粒子」：立刻生效，关掉时顺手把还在飘的粒子窗收掉。
     */
    static void notifyCursorParticlesChanged(final boolean enabled) {
        final FlexibleKeyboardInputMethodService svc = sInstance;
        if (svc == null) {
            return;
        }
        new android.os.Handler(android.os.Looper.getMainLooper()).post(new Runnable() {
            @Override
            public void run() {
                try {
                    svc.mCursorParticles = enabled;
                    if (!enabled) {
                        svc.dismissParticlePopup();
                    }
                } catch (Throwable ignored) {
                }
            }
        });
    }

    /**
     * 设置页切换了外观：立刻换配色并重建输入视图（键盘、状态栏、候选窗都是按
     * 创建时的颜色写进画笔/背景的，只改常量不重建看不见变化）。
     */
    static void notifyThemeChanged() {
        final FlexibleKeyboardInputMethodService svc = sInstance;
        if (svc == null) {
            return;
        }
        new android.os.Handler(android.os.Looper.getMainLooper()).post(new Runnable() {
            @Override
            public void run() {
                try {
                    svc.applyThemeAndRebuild();
                } catch (Throwable ignored) {
                }
            }
        });
    }

    private void applyThemeAndRebuild() {
        if (mSettings != null) {
            ImeTheme.applyMode(this, mSettings.getInt(SettingsDb.K_DARK_MODE));
        }
        rebuildInputViewForTheme();
    }

    /** 按当前配色重建输入视图，保留候选内容与键盘显隐状态 */
    private void rebuildInputViewForTheme() {
        if (mInputRootView == null) {
            return;
        }
        dismissCursorPopup();
        dismissEmojiPicker();
        View newRoot = onCreateInputView();
        setInputView(newRoot);
        updateCandidateBarVisibility();
        refreshAllBars();
        if (mCursorPopupActive) {
            repositionCursorPopup();
        }
    }

    /** 设置页可能增删了用户词/屏蔽词：重新装一遍内存词表（几百条，开销可忽略） */
    private void reloadLexiconFromDb() {
        if (mSettings == null) {
            return;
        }
        mEngine.clearBlockedWordMemory();
        mEngine.clearUserLearned();
        mEngine.loadBlockedWords(mSettings.loadBlockedWords());
        mEngine.loadUserWords(mSettings.loadUserWords());
    }

    // =========================================================================
    // 蓝牙/物理键盘实时监控（拔插即生效，无需重进输入法）
    // =========================================================================

    private InputManager mInputManager;
    private InputManager.InputDeviceListener mInputDeviceListener;

    private void registerInputDeviceMonitor() {
        if (mInputDeviceListener != null) {
            return;
        }
        try {
            mInputManager = (InputManager) getSystemService(Context.INPUT_SERVICE);
            if (mInputManager == null) {
                return;
            }
            mInputDeviceListener = new InputManager.InputDeviceListener() {
                @Override
                public void onInputDeviceAdded(int deviceId) {
                    onPhysicalKeyboardMaybeChanged();
                }

                @Override
                public void onInputDeviceRemoved(int deviceId) {
                    onPhysicalKeyboardMaybeChanged();
                }

                @Override
                public void onInputDeviceChanged(int deviceId) {
                    onPhysicalKeyboardMaybeChanged();
                }
            };
            mInputManager.registerInputDeviceListener(mInputDeviceListener,
                    new Handler(Looper.getMainLooper()));
        } catch (Exception ignored) {
        }
    }

    private void unregisterInputDeviceMonitor() {
        try {
            if (mInputManager != null && mInputDeviceListener != null) {
                mInputManager.unregisterInputDeviceListener(mInputDeviceListener);
            }
        } catch (Exception ignored) {
        } finally {
            mInputDeviceListener = null;
        }
    }

    /** 蓝牙/物理键盘接入或断开：自动刷新状态、软键盘显隐与候选窗锚点 */
    private void onPhysicalKeyboardMaybeChanged() {
        boolean prev = mHardwareKeyboardActive;
        refreshHardwareKeyboardStatus();
        if (prev == mHardwareKeyboardActive) {
            return;
        }
        // 键盘种类变化后窗口布局会变，旧锚点不可再用
        mHasValidCursorAnchor = false;
        dismissCursorPopup();
        mForceShowSoftKeyboard = false;
        mForceHideSoftKeyboard = false;
        if (mHardwareKeyboardActive) {
            // 接入外接键盘：收起虚拟键盘（保留状态栏）
            updateCandidateBarVisibility();
        } else {
            // 断开外接键盘：立刻判定软键盘可用并把输入法窗口重新拉起，
            // 否则要等下一次编辑框焦点变化才出现虚拟键盘（表现为“没有第一时间显示”）
            mForceShowSoftKeyboard = true;
            updateCandidateBarVisibility();
            requestShowSelf(FORCE_SHOW_INPUT_FLAGS);
            if (mSoftKeyboardView != null) {
                mSoftKeyboardView.requestLayout();
                mSoftKeyboardView.invalidate();
            }
        }
        requestCursorMonitor();
        refreshAllBars();
        showTransientHint(mHardwareKeyboardActive
                ? "蓝牙/物理键盘已连接：软键盘自动收起"
                : "蓝牙/物理键盘已断开：软键盘自动恢复");
    }

    @Override
    public void onConfigurationChanged(Configuration newConfig) {
        super.onConfigurationChanged(newConfig);
        boolean wasShown = isInputViewShown();
        // 系统「深色模式」开关切换（跟随系统时）会走到这里
        if (mSettings != null
                && ImeTheme.applyMode(newConfig, mSettings.getInt(SettingsDb.K_DARK_MODE))
                && mInputRootView != null) {
            rebuildInputViewForTheme();
        }
        refreshHardwareKeyboardStatus();
        // 旋转屏幕也会走到这里，但硬件键盘是否"真插拔"要单独判断：
        // 以前只要 mHardwareKeyboardActive 变化就清掉 mForceShowSoftKeyboard，
        // 结果竖屏下被系统判成有硬件键盘 → 软键盘面板直接被藏起来（"旋转后键盘消失"）。
        boolean hwChanged = (mLastHwActiveForConfig != mHardwareKeyboardActive);
        mLastHwActiveForConfig = mHardwareKeyboardActive;
        if (hwChanged) {
            // 物理键盘插拔会改变窗口布局，锚点一并重置
            mHasValidCursorAnchor = false;
            dismissCursorPopup();
            requestCursorMonitor();
            if (!mHardwareKeyboardActive) {
                mForceHideSoftKeyboard = false;
                mForceShowSoftKeyboard = true;
                requestShowSelf(FORCE_SHOW_INPUT_FLAGS);
            }
        }
        // 旋转后宽高都变了：键位缓存的宽度作废，必须重建，否则整块面板按旧宽度绘制甚至画不出来
        if (mSoftKeyboardView != null) {
            mSoftKeyboardView.rebuildKeys();
        }
        // 旋转瞬间子 View 仍带着旧宽度（有的 ROM 不会重新测量输入法窗口），
        // 这里在下一帧把输入视图重新挂一次，强制按新屏幕尺寸重新测量，否则键会按旧宽度画到屏幕外
        final View inputRoot = mInputRootView;
        if (inputRoot != null) {
            inputRoot.post(new Runnable() {
                @Override
                public void run() {
                    if (mInputRootView != inputRoot) return;
                    inputRoot.setLayoutParams(new LinearLayout.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
                    inputRoot.requestLayout();
                    setInputView(inputRoot);
                    if (mSoftKeyboardView != null) {
                        mSoftKeyboardView.rebuildKeys();
                    }
                    refreshAllBars();
                }
            });
        }
        updateInputViewShown();
        updateCandidateBarVisibility();
        // 旋转前输入法是在显示的，系统却把它收起了（部分 ROM 会这样）：主动再要一次
        if (wasShown && !isInputViewShown() && !mForceHideSoftKeyboard) {
            requestShowSelf(FORCE_SHOW_INPUT_FLAGS);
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
        // 但没有任何可编辑目标时不该弹：type == TYPE_NULL / 无输入类别 / 无 InputConnection。
        return hasEditableTarget();
    }

    @Override
    public boolean onShowInputRequested(int flags, boolean configChange) {
        // 有些 app 会对不可编辑的容器显式 showSoftInput，这里同样拦掉
        return hasEditableTarget();
    }

    /**
     * 当前编辑器是否真的有地方可以输入（有字符光标）。
     * 只拦「确定不可编辑」的情况，不认识的目标一律放行，避免某些 ROM 上报异常时键盘彻底不弹。
     */
    private boolean hasEditableTarget() {
        EditorInfo ei = getCurrentInputEditorInfo();
        if (ei == null) {
            return true;
        }
        if (ei.inputType == InputType.TYPE_NULL) {
            return false;
        }
        int cls = ei.inputType & InputType.TYPE_MASK_CLASS;
        if (cls == 0) {
            return false;
        }
        // initialSelStart/End 都为负：编辑器明确表示没有光标（只读区域、占位文本等）
        if (ei.initialSelStart < 0 && ei.initialSelEnd < 0) {
            return false;
        }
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
        // 根布局透明：状态栏只占自身内容的宽度，不再是横跨整屏的一条深色底色；
        // 键盘区域的底色由 SoftKeyboardView 自己带
        mInputRootView.setBackgroundColor(Color.TRANSPARENT);
        mInputRootView.setLayoutParams(new ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        mSoftBarView = new StatusCandidateBarView(this, this);
        mInputRootView.addView(mSoftBarView, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        // 候选面板只有光标旁的一个弹窗：bar 与 tab 由同一个 View 渲染，形态随 mShowCandidateExpanded 切换

        mSoftKeyboardView = new SoftKeyboardView(this, this);
        mSoftKeyboardView.setBackgroundColor(COLOR_KB_BG);
        mInputRootView.addView(mSoftKeyboardView, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        refreshAllBars();
        // 键盘显隐、横竖屏切换都会改变输入法窗口高度，之前算出的弹窗位置随即失效：
        // 布局变化后重新摆一次，避免面板/候选窗压到键盘或跑出屏幕
        mInputRootView.addOnLayoutChangeListener((v, left, top, right, bottom, oldLeft, oldTop, oldRight, oldBottom) -> {
            if (mCursorPopupActive) {
                repositionCursorPopup();
            }
        });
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
        // 旋转屏幕/应用重启输入连接（restarting=true）时，编辑框里的编码还在，
        // 不能把内部编码状态清掉，否则状态栏的声母/韵母和候选会凭空消失
        if (!restarting) {
            resetComposingState(false);
        }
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
        // 设置页刚改过的状态立刻生效（读的是 settings.db 里的几行小表，开销可忽略）
        loadSettingsFromDb(true);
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
        applyTransparentImeWindow();
        // 窗口显示后系统会再 apply 一次自己的 attributes，把 format/背景覆盖回去，
        // 所以等一帧过去再补一次
        if (mInputRootView != null) {
            mInputRootView.postDelayed(new Runnable() {
                @Override
                public void run() {
                    applyTransparentImeWindow();
                }
            }, 120);
        }
        // 窗口重新出现（例如从蓝牙键盘切回软键盘、或软键盘重新弹出）时，
        // 旧的屏幕坐标已失效，重置锚点并重新申请光标位置
        mHasValidCursorAnchor = false;
        dismissCursorPopup();
        refreshHardwareKeyboardStatus();
        updateCandidateBarVisibility();
        requestCursorMonitor();
        refreshAllBars();
    }

    /**
     * 输入法窗口自身不要底色：状态栏只占它自己的内容宽度，
     * 剩下的地方要能看见下面的应用界面，而不是一条横跨整屏的灰条。
     * 键盘区域的底色由 SoftKeyboardView 自己负责。
     */
    private void applyTransparentImeWindow() {
        Window win;
        try {
            win = getWindow().getWindow();
        } catch (Throwable t) {
            win = null;
        }
        if (win == null) {
            return;
        }
        // 每一步单独兜住：任何一步抛异常都不能让后面的设置被跳过，
        // 否则窗口会一直留着系统默认的 #303030 底色
        try {
            win.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
        } catch (Throwable ignored) {
        }
        try {
            win.getDecorView().setBackground(null);
            win.getDecorView().setBackgroundColor(Color.TRANSPARENT);
        } catch (Throwable ignored) {
        }
        try {
            // 系统给 IME 套的那几层容器（SoftInputWindow → decor → content）也可能带底色，
            // 只清到 mInputRootView 之前，不动我们自己画的 bar 和键盘
            clearContainerBackgrounds(win.getDecorView());
        } catch (Throwable ignored) {
        }
        try {
            win.clearFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND);
        } catch (Throwable ignored) {
        }
        try {
            // 窗口 format 必须是 TRANSLUCENT，否则即使背景是透明色，
            // 系统给 IME 窗口建的 surface 仍然不透明，底下会透出一层灰
            WindowManager.LayoutParams lp = win.getAttributes();
            lp.format = PixelFormat.TRANSLUCENT;
            lp.dimAmount = 0f;
            win.setAttributes(lp);
        } catch (Throwable ignored) {
        }
    }

    /** 把输入法窗口外层容器的底色清掉；mInputRootView 及其子树保持原样 */
    private void clearContainerBackgrounds(View v) {
        if (!(v instanceof ViewGroup)) {
            return;
        }
        ViewGroup vg = (ViewGroup) v;
        for (int i = 0; i < vg.getChildCount(); i++) {
            View child = vg.getChildAt(i);
            if (child == mInputRootView) {
                continue;
            }
            child.setBackgroundColor(Color.TRANSPARENT);
            clearContainerBackgrounds(child);
        }
    }

    @Override
    public void onFinishInput() {
        super.onFinishInput();
        flushSingleStreak();
        // 按键抬起记录必须清掉：一旦某次 key-up 没送达（ROM 吞键 / 切输入法），
        // 残留的 keyCode 会把下一次正常按键的抬起事件当成"已处理"，表现为偶发按键失灵
        mSwallowedKeyUps.clear();
        mHwShiftDown = false;
        mHwCtrlDown = false;
        mHwAltDown = false;
        mHwAltCodeBuf.setLength(0);
        mAltHandler.removeCallbacks(mAltCommitTask);
        mHasValidCursorAnchor = false;
        mCurrentEditorInfo = null;
        dismissCursorPopup();
        dismissEmojiPicker();
        dismissParticlePopup();
        resetComposingState(false);
        mShowCandidateExpanded = false;
        setCandidatesViewShown(false);
    }

    @Override
    public void onUnbindInput() {
        super.onUnbindInput();
        // 输入框没了（切换页面 / 输入框被 GONE / 焦点转移）：编码与候选窗都不该再挂着
        mHasValidCursorAnchor = false;
        dismissCursorPopup();
    }

    @Override
    public void onWindowHidden() {
        super.onWindowHidden();
        dismissCursorPopup();
        dismissEmojiPicker();
    }

    @Override
    public void onFinishInputView(boolean finishingInput) {
        super.onFinishInputView(finishingInput);
        dismissCursorPopup();
        dismissEmojiPicker();
        resetComposingState(true);
    }

    @Override
    public void onDestroy() {
        if (sInstance == this) {
            sInstance = null;
        }
        unregisterInputDeviceMonitor();
        // 掐掉所有挂起的 UI/键盘回调，避免 Service 销毁后仍被 Handler 持有
        mAltHandler.removeCallbacks(mAltCommitTask);
        mSwallowedKeyUps.clear();
        if (mHintToast != null) {
            mHintToast.cancel();
            mHintToast = null;
        }
        dismissCursorPopup();
        dismissEmojiPicker();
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
            // 光标已不可见（输入框失焦 / 滚出可视区 / 选择框消失）：候选窗跟着收起
            mHasValidCursorAnchor = false;
            dismissCursorPopup();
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

        // 移动类命令执行后，锚点会回调一次新位置：把「旧 → 新」这段画成拖尾光点
        if (mCursorMoveMarked) {
            mCursorMoveMarked = false;
            float dx = mCursorScreenX - mMarkCursorX;
            float dy = mCursorScreenBottomY - mMarkCursorY;
            if (dx * dx + dy * dy >= (float) dp(3) * dp(3)) {
                spawnCursorGlide(mMarkCursorX, mMarkCursorY, mCursorScreenX, mCursorScreenBottomY);
            }
        }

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
        if (newSelStart < 0 || newSelEnd < 0) {
            // 没有光标了（输入框被移除/失焦/只读）：候选窗和键盘都收起
            mHasValidCursorAnchor = false;
            dismissCursorPopup();
            if (isInputViewShown()) {
                requestHideSelf(0);
            }
            return;
        }
        if (mComposing.length() > 0 && (newSelStart != candidatesEnd || newSelEnd != candidatesEnd)) {
            // 光标落在编码区间「内部」（Ctrl+F/B 正在改编码）时不算打断：
            // 只把编码内的光标位置同步过来，编码和候选都保留。
            if (candidatesStart >= 0 && newSelStart == newSelEnd
                    && newSelStart >= candidatesStart && newSelStart <= candidatesEnd) {
                mComposingStart = candidatesStart;
                mComposingCaret = newSelStart - candidatesStart;
                return;
            }
            if (candidatesStart != -1 && candidatesEnd != -1) {
                mComposing.setLength(0);
                mComposingCaret = 0;
                mAllCandidates.clear();
                mCurrentPageCandidates.clear();
                mPageIndex = 0;
                refreshAllBars();
            }
        } else if (mComposing.length() > 0 && candidatesStart >= 0) {
            // 光标在编码末尾：顺手把编码起点记下来
            mComposingStart = candidatesStart;
        }
        if (mComposing.length() > 0 && candidatesStart < 0) {
            // 编辑器报告「没有 composing 区间了」（文字被外部整段清空/替换时就是这样）：
            // 核对真实文本，编码已经不在就丢掉，免得状态栏和候选都按陈旧的编码算
            verifyComposingStillInEditor();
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
            mSoftKeyboardView.setVisibility(shouldShowSoftKeyboardKeys() ? View.VISIBLE : View.GONE);
            if (!shouldShowSoftKeyboardKeys()) {
                // 蓝牙键盘模式下也允许展开候选，只收起面板形态即可（弹窗本身由光标候选窗负责）
                if (mShowCandidateExpanded) {
                    mShowCandidateExpanded = false;
                    mExpandedSel = -1;
                }
            }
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
        // 键盘显隐切换会改变输入法窗口高度/位置，旧的光标锚点随即失效：
        // 必须丢弃旧锚点并重新申请光标位置，否则候选浮窗会停在上一次的位置（不在光标后）
        mHasValidCursorAnchor = false;
        dismissCursorPopup();
        requestCursorMonitor();
        updateCandidateBarVisibility();
        refreshAllBars();
    }

    void openImeSettingsPage() {
        Intent intent = new Intent(this, MainActivity.class);
        // 设置页已经开过就复用它并带到前台，别叠一堆同名的界面
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK
                | Intent.FLAG_ACTIVITY_SINGLE_TOP
                | Intent.FLAG_ACTIVITY_CLEAR_TOP);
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
    // 3.5 表情选择窗口（独立弹窗，仿 Windows Win+.）
    // =========================================================================

    private PopupWindow mEmojiPopup;
    private EmojiPickerView mEmojiPickerView;
    private int mEmojiShowRetry = 0;

    // ---------------- 光标处粒子特效（参考 Atom 的输入火焰） ----------------

    private PopupWindow mParticlePopup;
    private ParticleBurstView mParticleView;
    /** 光标移动动效：动之前记下旧坐标，锚点回调时把「旧 → 新」这段画成拖尾光点 */
    private boolean mCursorMoveMarked = false;
    private float mMarkCursorX = 0f;
    private float mMarkCursorY = 0f;

    /** 记下这次操作的起点光标（只对「移动类」命令调用，打字不触发动效） */
    void markCursorMove() {
        if (!mCursorParticles || !mHasValidCursorAnchor) {
            mCursorMoveMarked = false;
            return;
        }
        mMarkCursorX = mCursorScreenX;
        mMarkCursorY = mCursorScreenBottomY;
        mCursorMoveMarked = true;
    }

    /** 粒子层窗口：跟着某块屏幕矩形走，不可触摸、不抢焦点，粒子散尽后自动收起 */
    private void showParticleOverlay(int left, int top, int w, int h) {
        View anchor = getActivePopupAnchorView();
        if (anchor == null || anchor.getWindowToken() == null || !anchor.isAttachedToWindow()) {
            return;
        }
        if (mParticlePopup == null) {
            mParticleView = new ParticleBurstView(this);
            mParticleView.setOnSettled(this::dismissParticlePopup);
            mParticlePopup = new PopupWindow(mParticleView, w, h, false);
            mParticlePopup.setTouchable(false);
            mParticlePopup.setFocusable(false);
            mParticlePopup.setOutsideTouchable(false);
            mParticlePopup.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
            mParticlePopup.setInputMethodMode(PopupWindow.INPUT_METHOD_NOT_NEEDED);
            mParticlePopup.setClippingEnabled(false);
            if (Build.VERSION.SDK_INT >= 29) {
                mParticlePopup.setIsLaidOutInScreen(true);
            }
        }
        if (!mParticlePopup.isShowing()) {
            mParticlePopup.setWidth(w);
            mParticlePopup.setHeight(h);
            mParticlePopup.showAtLocation(anchor, Gravity.TOP | Gravity.START, left, top);
        } else {
            mParticlePopup.update(left, top, w, h);
        }
    }

    /**
     * 光标从一个位置跳到另一个位置时，画一个从旧位置滑到新位置的拖尾光点，
     * 让人能看清光标「飞」到哪里去了（Ctrl+A/E、按段移动、滑动移光标这些都走这里）。
     */
    void spawnCursorGlide(float fromX, float fromY, float toX, float toY) {
        if (!mCursorParticles) {
            return;
        }
        DisplayMetrics dm = getResources().getDisplayMetrics();
        // 中文字宽按 18sp 估：位移不超过 minChars 个字宽就没必要播动效
        float charW = dm.scaledDensity * 18f;
        boolean glideOn = mSettings.getBool(SettingsDb.K_GLIDE_FX);
        int minChars = mSettings.getInt(SettingsDb.K_GLIDE_MIN_CHARS);
        float dist = (float) Math.hypot(toX - fromX, toY - fromY);
        if (!glideOn || dist <= Math.max(0, minChars) * charW) {
            return;
        }
        int pad = dp(56);
        int left = (int) Math.floor(Math.min(fromX, toX)) - pad;
        int top = (int) Math.floor(Math.min(fromY, toY)) - pad;
        int right = (int) Math.ceil(Math.max(fromX, toX)) + pad;
        int bottom = (int) Math.ceil(Math.max(fromY, toY)) + pad;
        int w = Math.max(dp(320), right - left);
        int h = Math.max(dp(240), bottom - top);
        // 起点尽量贴着两点之间，再夹回屏幕内（Windows/系统会给窗口位置做钳制）
        int x = Math.min(left, Math.max(0, dm.widthPixels - w));
        int y = Math.min(top, Math.max(0, dm.heightPixels - h));
        x = Math.max(0, x);
        y = Math.max(0, y);
        showParticleOverlay(x, y, w, h);
        if (mParticleView == null) {
            return;
        }
        mParticleView.applyGlideSettings(glideOn,
                mSettings.getInt(SettingsDb.K_GLIDE_VERT),
                mSettings.getInt(SettingsDb.K_GLIDE_AMP),
                mSettings.getInt(SettingsDb.K_GLIDE_DUR),
                mSettings.getInt(SettingsDb.K_GLIDE_THREADS),
                minChars,
                charW);
        mParticleView.glide(fromX - x, fromY - y, toX - x, toY - y);
    }

    /**
     * 在光标的底部喷一簇火花。窗口不可触摸、不抢焦点，粒子散尽后自动收起，
     * 所以即使一直留在光标旁也不会影响输入。
     */
    void spawnCursorParticles() {
        if (!mCursorParticles || !mHasValidCursorAnchor) {
            return;
        }
        // 光标化雷正在播：这时窗口是按 A→B 整段拉大的，再塞一簇火花会把窗口尺寸缩回去，
        // 屏幕上看就是光标「跳」了一下，所以这一下火花直接丢掉
        if (mParticleView != null && mParticleView.isGlideRunning()) {
            return;
        }
        int w = dp(320);
        int h = dp(240);
        DisplayMetrics dm = getResources().getDisplayMetrics();
        int x = Math.round(mCursorScreenX) - w / 2;
        int y = Math.round(mCursorScreenBottomY) - h + dp(16);
        x = Math.max(0, Math.min(x, Math.max(0, dm.widthPixels - w)));
        y = Math.max(0, Math.min(y, Math.max(0, dm.heightPixels - h)));

        showParticleOverlay(x, y, w, h);
        if (mParticleView == null) {
            return;
        }
        // 喷发点按「光标在窗口内的真实相对位置」算：
        // 窗口贴屏幕边时会被系统夹回屏内，此时光标相对窗口已经偏了，
        // 若仍按窗口中心喷，粒子就会出现在离光标很远的地方
        float bx = mCursorScreenX - x;
        float by = mCursorScreenBottomY - y - dp(2);
        float margin = dp(26);
        bx = Math.max(margin, Math.min(bx, w - margin));
        by = Math.max(margin, Math.min(by, h - margin));
        mParticleView.burst(bx, by, 22);
    }

    private void dismissParticlePopup() {
        if (mParticlePopup != null && mParticlePopup.isShowing()) {
            try {
                mParticlePopup.dismiss();
            } catch (Exception ignored) {
            }
        }
    }

    void showEmojiPicker() {
        if (mInputRootView == null) {
            return;
        }
        dismissCursorPopup();
        if (mEmojiPopup == null) {
            mEmojiPickerView = new EmojiPickerView(this, this);
            mEmojiPopup = new PopupWindow(mEmojiPickerView,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    false);
            mEmojiPopup.setOutsideTouchable(true);
            mEmojiPopup.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
            mEmojiPopup.setInputMethodMode(PopupWindow.INPUT_METHOD_NEEDED);
            mEmojiPopup.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_UNCHANGED);
        }
        DisplayMetrics dm = getResources().getDisplayMetrics();
        int screenW = dm.widthPixels;
        int screenH = dm.heightPixels;
        // 窗口大小按内容算（8 列网格 + 标题 + 页签），不再铺满屏幕宽高
        int w = Math.min(Math.round(screenW * 0.94f), mEmojiPickerView.contentWidthPx());

        // 整个输入法窗口（状态栏 + 键盘）的高度，表情窗必须完全落在它上方，
        // 否则会盖住状态栏。窗口还没测量完时（高度为 0）先等一帧再算，避免算错位置/算出极小高度。
        if (mInputRootView == null || mInputRootView.getHeight() <= 0) {
            if (mEmojiShowRetry < 3) {
                mEmojiShowRetry++;
                if (mInputRootView != null) {
                    mInputRootView.postDelayed(this::showEmojiPicker, 60);
                }
                return;
            }
        }
        mEmojiShowRetry = 0;
        int imeH = (mInputRootView != null && mInputRootView.getHeight() > 0)
                ? mInputRootView.getHeight() : dp(200);
        int yOffset = imeH + dp(6);
        // 高度按内容算，但不超过「键盘上方的可用高度」，否则弹窗会顶出屏幕
        int availableH = Math.max(dp(240), screenH - yOffset - dp(12));
        int h = Math.min(availableH, mEmojiPickerView.contentHeightPx());

        if (!mEmojiPopup.isShowing()) {
            mEmojiPopup.setWidth(w);
            mEmojiPopup.setHeight(h);
            mEmojiPopup.showAtLocation(mInputRootView, Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL, 0, yOffset);
        } else {
            mEmojiPopup.update(0, 0, w, h);
        }
        showTransientHint("表情窗口：方向键选择 · Enter 插入 · Tab 换页签 · Esc 关闭");
    }

    /** 表情窗的键盘操作：方向键移动选中格，Enter 插入，Tab 切页签，Esc 关闭 */
    private boolean handleEmojiPopupKey(int keyCode) {
        if (mEmojiPickerView == null) {
            return false;
        }
        switch (keyCode) {
            case KeyEvent.KEYCODE_DPAD_UP:
                mEmojiPickerView.moveSelection(0, -1);
                return true;
            case KeyEvent.KEYCODE_DPAD_DOWN:
                mEmojiPickerView.moveSelection(0, 1);
                return true;
            case KeyEvent.KEYCODE_DPAD_LEFT:
                mEmojiPickerView.moveSelection(-1, 0);
                return true;
            case KeyEvent.KEYCODE_DPAD_RIGHT:
                mEmojiPickerView.moveSelection(1, 0);
                return true;
            case KeyEvent.KEYCODE_DPAD_CENTER:
            case KeyEvent.KEYCODE_ENTER:
            case KeyEvent.KEYCODE_NUMPAD_ENTER:
                mEmojiPickerView.commitSelected();
                return true;
            case KeyEvent.KEYCODE_TAB:
                mEmojiPickerView.nextTab();
                return true;
            case KeyEvent.KEYCODE_ESCAPE:
            case KeyEvent.KEYCODE_DEL:
            case KeyEvent.KEYCODE_FORWARD_DEL:
                dismissEmojiPicker();
                return true;
            default:
                return false;
        }
    }

    void dismissEmojiPicker() {
        if (mEmojiPopup != null && mEmojiPopup.isShowing()) {
            try {
                mEmojiPopup.dismiss();
            } catch (Exception ignored) {
            }
        }
    }

    /** 表情/符号插入：有未上屏编码时先上屏编码，再插入表情（避免表情被并进编码） */
    void commitEmoji(String text) {
        if (text == null || text.isEmpty()) {
            return;
        }
        if (mComposing.length() > 0) {
            commitRawComposingDirectly();
        }
        InputConnection ic = getCurrentInputConnection();
        if (ic != null) {
            ic.commitText(text, 1);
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

        // 虚拟键盘展开时，蓝牙键盘的每一次有效敲击都让对应虚拟键亮一下（按压缩放 + 水波）
        // 带 Ctrl/Alt/Meta 的组合键不算正常输入，不触发联动
        if (mSoftKeyboardView != null && mSoftKeyboardView.getVisibility() == View.VISIBLE
                && !mHwCtrlDown && !event.isCtrlPressed()
                && !mHwAltDown && !event.isAltPressed() && !event.isMetaPressed()) {
            mSoftKeyboardView.flashHardwareKey(keyCode);
        }

        if (keyCode == KeyEvent.KEYCODE_SHIFT_LEFT || keyCode == KeyEvent.KEYCODE_SHIFT_RIGHT) {
            mHwShiftDown = true;
            // 虚拟键面跟着物理 shift 变：英文模式下字母键显示大写
            refreshAllBars();
            return super.onKeyDown(keyCode, event);
        }
        // 部分蓝牙栈在组合键事件里不带 shift meta（例如 Shift+Backspace 的 DEL 事件），
        // 这条组合键的 shift 判定要用「兜底校正之前」的状态，否则 Shift+Backspace 永远不生效。
        boolean shiftComboForDel = (keyCode == KeyEvent.KEYCODE_DEL || keyCode == KeyEvent.KEYCODE_FORWARD_DEL)
                && (mHwShiftDown || event.isShiftPressed());
        if (keyCode == KeyEvent.KEYCODE_ALT_LEFT || keyCode == KeyEvent.KEYCODE_ALT_RIGHT) {
            mHwAltDown = true;
            return super.onKeyDown(keyCode, event);
        }
        if (keyCode == KeyEvent.KEYCODE_CTRL_LEFT || keyCode == KeyEvent.KEYCODE_CTRL_RIGHT) {
            mHwCtrlDown = true;
            return super.onKeyDown(keyCode, event);
        }
        // 兜底校正：蓝牙栈 / 部分 ROM 会吞掉 shift 的抬起事件，导致键面一直停在大写。
        // 任何一个非修饰键的事件里，只要 meta 里没有任何修饰符，就把 shift 状态收回来。
        // 按住 Ctrl / Alt 期间不校正：组合键（Shift+Alt+N、Ctrl+Shift+A 等）的事件里常常不带
        // shift meta，提前收回来会让 Shift 修饰彻底失效。
        if (mHwShiftDown && !event.isShiftPressed() && !event.isCtrlPressed()
                && !event.isAltPressed() && !event.isMetaPressed()
                && !mHwAltDown && !mHwCtrlDown) {
            mHwShiftDown = false;
            refreshAllBars();
        }

        boolean shiftPressed = shiftComboForDel || mHwShiftDown || event.isShiftPressed();
        boolean ctrlPressed = mHwCtrlDown || event.isCtrlPressed();
        boolean altOrMeta = event.isAltPressed() || event.isMetaPressed();

        // 表情窗打开时，方向键 / Enter / Tab / Esc 交给表情窗（上下左右移动选中，Enter 上屏）
        if (mEmojiPopup != null && mEmojiPopup.isShowing() && handleEmojiPopupKey(keyCode)) {
            swallow(keyCode);
            return true;
        }

        // 系统快捷键（Ctrl+C / Ctrl+V / Alt+Tab 等）直接放行，但 Ctrl+. 切标点、Ctrl+, 开表情、
// Ctrl+P/N 上下选候选、Ctrl+空格 结束补全并输入一个空格
        if (ctrlPressed) {
            // readline（bash）习惯的光标移动：Ctrl+A/E/F/B、Ctrl+←/→，带 Shift 做选择。
            // 只对已上屏的文字生效，完全不参与拼音编码状态。
            // Ctrl+Alt（Emacs 的 M-C-*）另有一组 sexp 级操作，所以这里要把 Alt 状态一起传下去。
            markCursorMove();
            if (ReadlineKeys.handle(this, keyCode, event, true,
                    altOrMeta || mHwAltDown, shiftPressed)) {
                swallow(keyCode);
                return true;
            }
            // 没走 readline（Ctrl+. / Ctrl+, / Ctrl+空格等）：这次不算光标移动，别让下一次锚点回调误触发拖尾
            mCursorMoveMarked = false;
            if (keyCode == KeyEvent.KEYCODE_PERIOD) {
                // 中文：全角/半角标点切换；英文：切换「补全」开关
                if (mIsChineseMode) {
                    togglePunctuationWithHint();
                } else {
                    toggleEnCompletion();
                }
                swallow(keyCode);
                return true;
            }
            if (keyCode == KeyEvent.KEYCODE_COMMA) {
                // Ctrl+, 切换表情窗：没开就打开，开着就关掉
                if (mEmojiPopup != null && mEmojiPopup.isShowing()) {
                    dismissEmojiPicker();
                } else {
                    showEmojiPicker();
                }
                swallow(keyCode);
                return true;
            }
            if (keyCode == KeyEvent.KEYCODE_SPACE) {
                handleCtrlSpaceCommit();
                swallow(keyCode);
                return true;
            }
            if (keyCode == KeyEvent.KEYCODE_A) {
                swallow(keyCode);
                return true;
            }
            if (keyCode == KeyEvent.KEYCODE_P) {
                // Ctrl+P 与 ↑ 同义：上一行；已在第一列时收起 tab
                moveCandidateSelection(-EXPANDED_COLS);
                swallow(keyCode);
                return true;
            }
            if (keyCode == KeyEvent.KEYCODE_N) {
                // Ctrl+N 与 ↓ 同义：展开 tab / 下一行
                moveCandidateSelection(EXPANDED_COLS);
                swallow(keyCode);
                return true;
            }
            if (keyCode == KeyEvent.KEYCODE_DEL || keyCode == KeyEvent.KEYCODE_FORWARD_DEL) {
                // Ctrl+Backspace 不删词库里的词：中文与普通退格一致（先删编码再删字符）；
                // 英文只把当前这一整个英文词从编辑器里删掉，同样不动候选词库
                if (mIsChineseMode) {
                    // 中文：有编码先清空编码（候选框收起），没有编码就删光标前已上屏的整词；
                    // 注意：不删候选词库条目（那是 Shift+Backspace 的事）
                    deleteWholeWordKeepDict();
                } else {
                    deleteEnglishWordByCtrl();
                }
                swallow(keyCode);
                return true;
            }
            return super.onKeyDown(keyCode, event);
        }
        // Shift + Backspace：删「词」（候选词带二次确认；无候选时按整词删除）
        if (shiftPressed && (keyCode == KeyEvent.KEYCODE_DEL || keyCode == KeyEvent.KEYCODE_FORWARD_DEL)) {
            handleWordDelete();
            swallow(keyCode);
            return true;
        }
        if (altOrMeta || mHwAltDown) {
            // readline 的 Alt+F / Alt+B（词级左右移动），带 Shift 做选择
            markCursorMove();
            if (ReadlineKeys.handle(this, keyCode, event, false, true, shiftPressed)) {
                swallow(keyCode);
                return true;
            }
            mCursorMoveMarked = false;
            // Alt+Backspace 同样不删词库里的词，只做普通退格（与拼音一致）
            if (keyCode == KeyEvent.KEYCODE_DEL || keyCode == KeyEvent.KEYCODE_FORWARD_DEL) {
                if (mHwAltCodeBuf.length() > 0) {
                    mHwAltCodeBuf.setLength(0);
                    mAltHandler.removeCallbacks(mAltCommitTask);
                }
                deleteWholeWordKeepDict();
                swallow(keyCode);
                return true;
            }
            // 松开 Alt（或最后一位数字后 1.5 秒没有新数字）时把该码点对应的字符上屏
            int d = digitFromKeyCode(keyCode);
            if (d >= 0 && (mHwAltDown || event.isAltPressed())) {
                if (mHwAltCodeBuf.length() < 8) {
                    mHwAltCodeBuf.append((char) ('0' + d));
                }
                mAltHandler.removeCallbacks(mAltCommitTask);
                mAltHandler.postDelayed(mAltCommitTask, 1500L);
                swallow(keyCode);
                return true;
            }
            // Alt 按着时敲了别的键：不吞，交给系统（Alt+Tab / Alt+F4 之类）
            if (mHwAltCodeBuf.length() > 0) {
                mHwAltCodeBuf.setLength(0);
            }
            mAltHandler.removeCallbacks(mAltCommitTask);
            return super.onKeyDown(keyCode, event);
        }

        // 方向键：有候选时 ↑↓ 换行（跨一整行）、←→ 换列（一格）；
        // 没候选（含英文关闭补全的纯打字）时把方向键交回编辑器移动光标，按住 Shift 则扩展选区
        boolean hasCandidates = !mAllCandidates.isEmpty() || mShowCandidateExpanded
                || mComposing.length() > 0;
        if (keyCode == KeyEvent.KEYCODE_DPAD_UP || keyCode == KeyEvent.KEYCODE_DPAD_DOWN
                || keyCode == KeyEvent.KEYCODE_DPAD_LEFT || keyCode == KeyEvent.KEYCODE_DPAD_RIGHT) {
            if (hasCandidates) {
                if (keyCode == KeyEvent.KEYCODE_DPAD_UP) {
                    moveCandidateSelection(-EXPANDED_COLS);
                } else if (keyCode == KeyEvent.KEYCODE_DPAD_DOWN) {
                    moveCandidateSelection(EXPANDED_COLS);
                } else if (keyCode == KeyEvent.KEYCODE_DPAD_LEFT) {
                    moveCandidateSelection(-1);
                } else {
                    moveCandidateSelection(1);
                }
                swallow(keyCode);
                return true;
            }
            if (isCursorAtEditorEdge(keyCode)) {
                // 已经在文本开头/结尾：不再把方向键递给编辑器，否则焦点会被移出文本框
                swallow(keyCode);
                return true;
            }
            if (sendEditorArrow(keyCode, shiftPressed || event.isShiftPressed())) {
                swallow(keyCode);
                return true;
            }
        }

        // 1) Shift + Space：切换中英文
        if (keyCode == KeyEvent.KEYCODE_SPACE && shiftPressed) {
            handleModeToggleFromShortcut();
            swallow(keyCode);
            return true;
        }

        // 2) Enter：面板展开时上屏高亮候选；否则有未上屏输入时直接上屏
        if (keyCode == KeyEvent.KEYCODE_ENTER || keyCode == KeyEvent.KEYCODE_NUMPAD_ENTER) {
            if (commitExpandedSelection()) {
                swallow(keyCode);
                return true;
            }
            if (commitBarSelection()) {
                swallow(keyCode);
                return true;
            }
            if (mComposing.length() > 0) {
                commitRawComposingDirectly();
                swallow(keyCode);
                return true;
            }
            return super.onKeyDown(keyCode, event);
        }

        // 3) Escape：先收起候选面板，再清空未上屏输入
        if (keyCode == KeyEvent.KEYCODE_ESCAPE) {
            if (mShowCandidateExpanded) {
                collapseCandidatePanel();
                swallow(keyCode);
                return true;
            }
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
            // 光标夹在自动补全的成对符号中间时，一次删掉左右两个
            InputConnection pairIc = getCurrentInputConnection();
            if (pairIc != null && deleteAutoPairAtCursor(pairIc)) {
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
            // 展开面板里：数字只作用于当前高亮行，1~9 对应那一行从左到右的 9 个
            if (mShowCandidateExpanded && !shiftPressed) {
                int d = mapKeyCodeToDigit1To9(keyCode);
                if (d >= 1 && selectExpandedByDigit(d)) {
                    swallow(keyCode);
                    return true;
                }
            }
            int digit = mapKeyCodeToDigit1To9(keyCode);
            if (digit >= 1 && !shiftPressed) {
                int idx = digit - 1;
                if (idx < mCurrentPageCandidates.size()) {
                    selectCandidate(mCurrentPageCandidates.get(idx));
                } else if (!mCurrentPageCandidates.isEmpty()) {
                    // 超出本页条数时，上屏当前第1候选并追加该数字（与主流输入法一致）
                    selectCandidate(mCurrentPageCandidates.get(0));
                    commitCharWithSmartState((char) ('0' + digit));
                }
                swallow(keyCode);
                return true;
            }

            // `-` / `=` 与 ↓ / ↑ 完全一样：`-` 同 ↑（上一行 / 第一行时收起 tab），`=` 同 ↓（展开 tab / 下一行）
            if (keyCode == KeyEvent.KEYCODE_MINUS && !shiftPressed) {
                moveCandidateSelection(-EXPANDED_COLS);
                swallow(keyCode);
                return true;
            }

            if (keyCode == KeyEvent.KEYCODE_EQUALS && !shiftPressed) {
                moveCandidateSelection(EXPANDED_COLS);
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
            // 虚拟键盘的 shift（锁死 / 一次性）对物理键盘生效：屏幕键面大写时，敲蓝牙键盘也出大写。
            // 中文模式不参与（否则会把拼音打成大写字母），仍只看物理 shift。
            boolean softShift = !mIsChineseMode && mSoftShiftState != SHIFT_OFF;
            boolean upper = shiftPressed ^ event.isCapsLockOn() ^ softShift;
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
            // 一次性 shift：用掉一个大写就回小写；锁死状态保持不动
            if (mSoftShiftState == SHIFT_ONCE) {
                mSoftShiftState = SHIFT_OFF;
                refreshAllBars();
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

        // 反引号 ` (Shift+` = ~)：英文模式下当普通字符处理，继续留在编码里查补全，
        // 不再直接上屏打断候选（中文模式仍按标点流程走）
        if (keyCode == KeyEvent.KEYCODE_GRAVE && !mIsChineseMode) {
            appendComposingChar(shiftPressed ? '~' : '`');
            swallow(keyCode);
            return true;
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
                // 成对符号按 IDE 行为补全（左半边自动补右半边，光标停在中间；下一个字符已经是
                // 右半边时只挪光标）。英文用 ASCII，中文+全角标点用 （）【】“”‘’《》
                if (isPairedSymbol(ch)) {
                    if (handlePairedSymbol(ch)) {
                        swallow(keyCode);
                        return true;
                    }
                }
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
        // 部分 ROM 会把 Ctrl+Space 的按下事件截走（切输入法快捷键），只把抬起事件留给输入法；
        // 所以抬起时再兜底一次：Ctrl 仍按着 + 空格抬起 = 结束补全并输入一个空格
        boolean ctrlHeld = mHwCtrlDown || event.isCtrlPressed();
        if (keyCode == KeyEvent.KEYCODE_SPACE && ctrlHeld
                && !mSwallowedKeyUps.remove(keyCode)) {
            handleCtrlSpaceCommit();
            return true;
        }
        if (keyCode == KeyEvent.KEYCODE_SHIFT_LEFT || keyCode == KeyEvent.KEYCODE_SHIFT_RIGHT) {
            mHwShiftDown = false;
            refreshAllBars();
        } else if (keyCode == KeyEvent.KEYCODE_ALT_LEFT || keyCode == KeyEvent.KEYCODE_ALT_RIGHT) {
            mHwAltDown = false;
            mAltHandler.removeCallbacks(mAltCommitTask);
            commitAltCodePoint();
            return true;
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

    /** 数字键（主键盘 0-9 / 小键盘 0-9）对应的数字，非数字键返回 -1 */
    private int digitFromKeyCode(int keyCode) {
        if (keyCode >= KeyEvent.KEYCODE_0 && keyCode <= KeyEvent.KEYCODE_9) {
            return keyCode - KeyEvent.KEYCODE_0;
        }
        if (keyCode >= KeyEvent.KEYCODE_NUMPAD_0 && keyCode <= KeyEvent.KEYCODE_NUMPAD_9) {
            return keyCode - KeyEvent.KEYCODE_NUMPAD_0;
        }
        return -1;
    }

    /** Alt 码输入收尾：把累积的十进制码点转成字符上屏 */
    private void commitAltCodePoint() {
        if (mHwAltCodeBuf.length() == 0) {
            return;
        }
        String digits = mHwAltCodeBuf.toString();
        mHwAltCodeBuf.setLength(0);
        int cp;
        try {
            cp = Integer.parseInt(digits);
        } catch (NumberFormatException e) {
            return;
        }
        if (cp <= 0 || cp > 0x10FFFF || (cp >= 0xD800 && cp <= 0xDFFF)) {
            return;
        }
        if (mComposing.length() > 0) {
            commitRawComposingDirectly();
        }
        mAutoSpacePending = false;
        commitTextDirect(new String(Character.toChars(cp)));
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
        flushSingleStreak();
        if (mComposing.length() > 0) {
            commitRawComposingDirectly();
        }
        mIsChineseMode = !mIsChineseMode;
        if (mSettings != null) {
            // 中英状态也作为默认值存库：下次唤出输入法沿用上次的模式（设置页可改默认值）
            mSettings.setBoolAsync(SettingsDb.K_DEFAULT_CHINESE, mIsChineseMode);
        }
        mSoftShiftState = SHIFT_OFF;
        mAutoSpacePending = false;
        mAllCandidates.clear();
        mCurrentPageCandidates.clear();
        mPageIndex = 0;
        if (mSoftKeyboardView != null) {
            // 中英切换后符号键要跟着变：英文模式强制英文半角符号（¥→$、《》→<>、“”→""）
            mSoftKeyboardView.rebuildKeys();
        }
        refreshAllBars();
    }

    void togglePunctuationMode() {
        mChinesePunctuation = !mChinesePunctuation;
        if (mSettings != null) {
            mSettings.setBoolAsync(SettingsDb.K_CHINESE_PUNCTUATION, mChinesePunctuation);
        }
        // 全角/半角同时切换符号键：¥ ↔ $、<> ↔ 《》、引号 ↔ 中文引号…，键帽要重画
        if (mSoftKeyboardView != null) {
            mSoftKeyboardView.rebuildKeys();
        }
        refreshAllBars();
        showTransientHint(mChinesePunctuation
                ? "标点：全角中文 。，、？"
                : "标点：半角英文 .,?");
    }

    /** 符号键在当前全角/半角状态下的键帽文字（¥/$、《》/<>、中文引号…） */
    String symbolKeyLabel(char ascii) {
        boolean full = mIsChineseMode && mChinesePunctuation;
        switch (ascii) {
            case '¥': return full ? "¥" : "$";
            case '<': return full ? "《" : "<";
            case '>': return full ? "》" : ">";
            case '"': return full ? "“ ”" : "\"";
            case '\'': return full ? "‘ ’" : "'";
            case ',': return full ? "，" : ",";
            case '.': return full ? "。" : ".";
            case '?': return full ? "？" : "?";
            case '!': return full ? "！" : "!";
            case ':': return full ? "：" : ":";
            case ';': return full ? "；" : ";";
            case '(': return full ? "（" : "(";
            case ')': return full ? "）" : ")";
            case '\\': return full ? "、" : "\\";
            case '^': return full ? "……" : "^";
            case '_': return full ? "——" : "_";
            case '~': return full ? "～" : "~";
            default: return String.valueOf(ascii);
        }
    }

    /** 符号键真正上屏的字符：货币符号跟随全角/半角切换，其余走既有标点转换 */
    private String symbolOutputFor(char ch) {
        if (ch == '¥') {
            return (mIsChineseMode && mChinesePunctuation) ? "¥" : "$";
        }
        return convertPunctuationIfNeeded(ch);
    }

    /** 中文方案切换：微软双拼 ↔ 全拼（会被记住，下次唤出仍然生效） */
    void toggleFullPinyin() {
        if (mComposing.length() > 0) {
            commitRawComposingDirectly();
        }
        mFullPinyin = !mFullPinyin;
        mEngine.setFullPinyin(mFullPinyin);
        if (mSettings != null) {
            mSettings.setBoolAsync(SettingsDb.K_FULL_PINYIN, mFullPinyin);
        }
        mAllCandidates.clear();
        mCurrentPageCandidates.clear();
        mPageIndex = 0;
        if (mSoftKeyboardView != null) {
            // 全拼下没有 ing 键，键帽要重建（该位置换成「，」）
            mSoftKeyboardView.rebuildKeys();
        }
        refreshAllBars();
        showTransientHint(mFullPinyin ? "中文方案：全拼" : "中文方案：微软双拼");
    }

    /** 英文模式：开关「补全」。关掉后英文就是纯打字，空格就是空格，候选窗不再弹提示词 */
    void toggleEnCompletion() {
        if (mComposing.length() > 0) {
            commitRawComposingDirectly();
        }
        mEnCompletion = !mEnCompletion;
        if (mSettings != null) {
            mSettings.setBoolAsync(SettingsDb.K_EN_COMPLETION, mEnCompletion);
        }
        mAllCandidates.clear();
        mCurrentPageCandidates.clear();
        mPageIndex = 0;
        refreshAllBars();
        showTransientHint(mEnCompletion ? "英文补全：开" : "英文补全：关");
    }

    /** 轻量提示（不抢焦点、不影响输入），用于 Ctrl+. 这类没有界面回显的切换 */
    void showTransientHint(String text) {
        try {
            // 复用同一个 Toast：连按两次 Shift+Backspace 时，「再按一次…」要被「已删除…」立刻替换掉，
            // 否则新提示排在旧提示后面，看起来像没生效
            if (mHintToast != null) {
                mHintToast.cancel();
            }
            mHintToast = Toast.makeText(this, text, Toast.LENGTH_SHORT);
            mHintToast.show();
        } catch (Exception ignored) {
        }
    }

    /** Ctrl+. 与状态栏「。」药丸共用：中文模式切换全角/半角并给出提示；英文模式固定半角，只提示 */
    void togglePunctuationWithHint() {
        if (!mIsChineseMode) {
            showTransientHint("英文模式固定半角标点，切回中文后生效（中文当前："
                    + (mChinesePunctuation ? "全角" : "半角") + "）");
            return;
        }
        togglePunctuationMode();
    }

    /**
     * 校验编辑器里是否还留着我这一份编码。
     *
     * 外部把输入框内容整段清掉/替换时（程序 setText、测试页「清空测试文本」、切换输入框），
     * 编辑器里的 composing 没了，但 mComposing 还在，之后状态栏的「声母/韵母」、候选、
     * 甚至下一次插入的位置都会错。这里拿编辑器真实文本比对一次，对不上就把编码丢掉。
     *
     * @return true 表示编码仍然有效（或本来就没有编码）
     */
    boolean verifyComposingStillInEditor() {
        int n = mComposing.length();
        if (n == 0) {
            return true;
        }
        InputConnection ic = getCurrentInputConnection();
        if (ic == null) {
            resetStaleComposing();
            return false;
        }
        ExtractedText et = ic.getExtractedText(new ExtractedTextRequest(), 0);
        if (et == null || et.text == null) {
            return true;
        }
        CharSequence t = et.text;
        String code = mComposing.toString();
        // 1) 记下的起点处还是这串编码
        int start = mComposingStart;
        if (start >= 0 && start + n <= t.length()
                && code.contentEquals(t.subSequence(start, start + n))) {
            return true;
        }
        // 2) 起点失效了，再看光标前面是不是正好这串
        int sel = et.selectionStart;
        if (sel >= n && sel <= t.length()
                && code.contentEquals(t.subSequence(sel - n, sel))) {
            mComposingStart = sel - n;
            return true;
        }
        resetStaleComposing();
        return false;
    }

    /** 编辑器里的编码已经不存在：把输入法这边的编码/候选一起清掉 */
    private void resetStaleComposing() {
        mComposing.setLength(0);
        mComposingCaret = 0;
        mAllCandidates.clear();
        mCurrentPageCandidates.clear();
        mPageIndex = 0;
        mShowCandidateExpanded = false;
        mExpandedSel = -1;
        refreshAllBars();
    }

    void appendComposingChar(char ch) {
        // 拼音/补全模式下先确认编辑器里还留着这份编码（外部清空文本会留下陈旧编码）
        if (mIsChineseMode || mEnCompletion) {
            verifyComposingStillInEditor();
        }
        // 英文模式 + 关闭补全 = 纯打字：字符直接上屏，不进 composing，
        // 否则编辑器里会显示一条 composing 下划线（用户明确不要）
        if (!mIsChineseMode && !mEnCompletion) {
            commitTextDirect(String.valueOf(ch));
            if (mComposing.length() > 0) {
                mComposing.setLength(0);
            }
            mAllCandidates.clear();
            mCurrentPageCandidates.clear();
            mPageIndex = 0;
            refreshAllBars();
            return;
        }
        if (!mHasValidCursorAnchor) {
            requestCursorMonitor();
        }
        mAutoSpacePending = false;
        // 按编码内的光标位置插入：Ctrl+F/B 挪过光标后，新按键要落在那个位置
        int at = Math.max(0, Math.min(mComposingCaret, mComposing.length()));
        mComposing.insert(at, ch);
        mComposingCaret = at + 1;
        updateComposingTextInEditor();
        recomputeCandidates();
    }

    /**
     * Tab 补全默认提示词：
     * - 存在未上屏编码时，直接选中第1候选词上屏
     * - 空编码但有下一词联想提示且非密码/单行跳转框时，补全默认联想词
     */
    boolean handleTabCompletion() {
        if (mComposing.length() > 0) {
            // Tab 补全的是「光标当前选中的那一条」：tab 里是 mExpandedSel，bar 里是 mBarSel
            if (mShowCandidateExpanded && mExpandedSel >= 0 && commitExpandedSelection()) {
                return true;
            }
            if (mBarSel > 0 && commitBarSelection()) {
                return true;
            }
        }
        Candidate defaultCand = pickCompletionCandidate();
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

    /**
     * Tab / 空格补全用的候选：跳过与当前输入完全一样的「原串回显」，取真正的提示词；
     * 只有「echo 之外没有别的候选」时才用回显（等同于按原串上屏）。
     */
    Candidate pickCompletionCandidate() {
        if (mCurrentPageCandidates.isEmpty()) {
            return mAllCandidates.isEmpty() ? null : mAllCandidates.get(0);
        }
        String raw = mComposing.toString().toLowerCase(Locale.ROOT);
        for (Candidate c : mCurrentPageCandidates) {
            if (c.text == null) {
                continue;
            }
            if (!raw.isEmpty() && c.text.toLowerCase(Locale.ROOT).equals(raw)) {
                continue;
            }
            return c;
        }
        return mCurrentPageCandidates.get(0);
    }

    /** 光标位置选中的候选：tab 取 mExpandedSel，bar 取 mBarSel，都没有则退回第 1 条 */
    Candidate getCursorCandidate() {
        if (mShowCandidateExpanded) {
            if (mExpandedSel >= 0 && mExpandedSel < expandedVisibleCount()) {
                return mAllCandidates.get(mExpandedSel);
            }
        } else if (!mCurrentPageCandidates.isEmpty()) {
            int i = Math.max(0, Math.min(mBarSel, mCurrentPageCandidates.size() - 1));
            return mCurrentPageCandidates.get(i);
        }
        return getDefaultPromptCandidate();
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
        if (mSettings != null) {
            mSettings.setBoolAsync(SettingsDb.K_FOLLOW_CURSOR, mFollowCursorEnabled);
        }
        if (!mFollowCursorEnabled) {
            dismissCursorPopup();
        } else {
            requestCursorMonitor();
        }
        paginateCandidates();
        refreshAllBars();
    }

    void handleBackspace() {
        // 退格说明「连续单字」的串断了
        flushSingleStreak();
        // 表情窗打开时，删除键只负责退出表情窗（不删编辑器里的文字）
        if (mEmojiPopup != null && mEmojiPopup.isShowing()) {
            dismissEmojiPicker();
            return;
        }
        if (mComposing.length() > 0 && !verifyComposingStillInEditor()) {
            // 编码在编辑器里已经不存在（被外部清空/替换）：按普通退格处理下面已上屏的文字
        }
        if (mComposing.length() > 0) {
            // 删编码内光标前面那个字母；光标已在编码最前面时没有可删的
            if (mComposingCaret <= 0) {
                return;
            }
            int idx = Math.min(mComposingCaret, mComposing.length()) - 1;
            mComposing.deleteCharAt(idx);
            mComposingCaret = idx;
            if (mComposing.length() == 0) {
                // 删到最后一个键时不要把它上屏：直接把编辑框里的编码抹掉
                InputConnection ic = getCurrentInputConnection();
                if (ic != null) {
                    ic.setComposingText("", 1);
                    ic.finishComposingText();
                }
                resetComposingState(false);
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
            } else if (!deleteAutoPairAtCursor(ic)) {
                ic.deleteSurroundingText(1, 0);
            }
        }
        if (mIsChineseMode) {
            mLastCommittedChinese = "";
            recomputeNextWordSuggestions();
        }
    }

    /**
     * Ctrl/Alt+Backspace：有编码先把整段编码清掉（候选框收起）；没有编码就删光标前「已上屏的一个词」。
     * 与 Shift+Backspace 的区别：这里只删编辑器里的字，不删候选词库、不写屏蔽词。
     */
    private void deleteWholeWordKeepDict() {
        clearPendingDelete();
        InputConnection ic = getCurrentInputConnection();
        if (mComposing.length() > 0) {
            if (ic != null) {
                ic.setComposingText("", 1);
                ic.finishComposingText();
            }
            resetComposingState(false);
            return;
        }
        if (ic == null) {
            resetComposingState(false);
            return;
        }
        CharSequence selected = ic.getSelectedText(0);
        if (!TextUtils.isEmpty(selected)) {
            ic.commitText("", 1);
        } else {
            int n = measureWordDeleteLength(ic, mLastCommittedChinese);
            if (n > 0) {
                ic.deleteSurroundingText(n, 0);
            }
        }
        resetComposingState(false);
        mLastCommittedChinese = "";
    }

    /** 普通退格：有编码先删编码，否则删光标前一个字符（成对符号一起删），不碰词库 */
    private void deletePlainBackspace() {
        if (mComposing.length() > 0) {
            handleBackspace();
            return;
        }
        InputConnection ic = getCurrentInputConnection();
        if (ic == null) {
            return;
        }
        if (deleteAutoPairAtCursor(ic)) {
            return;
        }
        CharSequence sel = ic.getSelectedText(0);
        if (sel != null && sel.length() > 0) {
            ic.commitText("", 1);
            return;
        }
        ic.deleteSurroundingText(1, 0);
    }

    /**
     * 英文模式的 Ctrl+Backspace：跟拼音删编码一个意思——把正在输入的整段英文从编辑器里删掉，
     * 不做候选词删除、不写屏蔽词库。有选区就先清选区，没有编码就删到上一个空白。
     */
    private void deleteEnglishWordByCtrl() {
        mAutoSpacePending = false;
        flushSingleStreak();
        clearPendingDelete();
        InputConnection ic = getCurrentInputConnection();
        if (ic == null) {
            resetComposingState(false);
            return;
        }
        CharSequence selected = ic.getSelectedText(0);
        if (!TextUtils.isEmpty(selected)) {
            ic.commitText("", 1);
            resetComposingState(false);
            return;
        }
        if (mComposing.length() > 0) {
            // 正在输入的英文整段（含补全前缀）一次性丢掉，候选窗随之消失
            ic.setComposingText("", 1);
            ic.finishComposingText();
            resetComposingState(false);
            return;
        }
        int n = measureWordDeleteLength(ic, "");
        if (n > 0) {
            ic.deleteSurroundingText(n, 0);
        }
        resetComposingState(false);
    }

    /**
     * Ctrl/Alt/Shift + Backspace 共用：按「词」删。
     * - 有编码且有候选：删掉当前高亮那条候选词（二次确认）
     * - 有编码：整段编码直接丢弃（不能删成半截拼音），候选一并清空
     * - 无编码：中文整词（最近上屏的候选）优先，英文删到上一个空格，纯标点/汉字退化为删一个字
     */
    private void handleWordDelete() {
        mAutoSpacePending = false;
        flushSingleStreak();
        // 候选窗正在显示候选时：Ctrl/Alt/Shift+Backspace = 删掉当前高亮那条候选词（带二次确认）
        if (mComposing.length() > 0 && !mCurrentPageCandidates.isEmpty()) {
            deleteSelectedCandidateWord();
            return;
        }
        clearPendingDelete();
        InputConnection ic = getCurrentInputConnection();
        if (mComposing.length() > 0) {
            if (ic != null) {
                // setComposingText("") + finishComposingText() = 把还没上屏的编码整段丢掉
                ic.setComposingText("", 1);
                ic.finishComposingText();
            }
            resetComposingState(false);
            // 注意：不清 mLastCommittedChinese —— 它是「已上屏的那个词」，和残留编码无关，
            // 清掉会导致下一次 Shift+Backspace 找不到词边界，只能删一个字
            return;
        }
        if (ic == null) {
            resetComposingState(false);
            return;
        }
        String hint = mLastCommittedChinese;
        CharSequence selected = ic.getSelectedText(0);
        if (!TextUtils.isEmpty(selected)) {
            ic.commitText("", 1);
        } else {
            int n = measureWordDeleteLength(ic, hint);
            if (n > 0) {
                ic.deleteSurroundingText(n, 0);
            }
        }
        resetComposingState(false);
        // 词已删掉，提示词同步作废，避免下一次再按老词长去删
        mLastCommittedChinese = "";
    }

    /**
     * 候选窗里的 Shift+Backspace：删掉「当前高亮的那条候选词」，二次确认后生效。
     * 第一次按只提示，5 秒内再按同一条才真正删除（删掉后该编码下不再出现，也不会被重新学回来）。
     */
    private void deleteSelectedCandidateWord() {
        Candidate cand;
        String code;
        if (mShowCandidateExpanded && mExpandedSel >= 0 && mExpandedSel < expandedVisibleCount()) {
            // tab 形态：高亮在整张候选表里的下标
            cand = mAllCandidates.get(mExpandedSel);
            code = consumedCodeFor(cand);
        } else {
            int idx = Math.max(0, Math.min(mBarSel, mCurrentPageCandidates.size() - 1));
            cand = mCurrentPageCandidates.get(idx);
            code = consumedCodeFor(cand);
        }
        if (cand == null || code.isEmpty()) {
            return;
        }
        if (cand.isQuick) {
            // 快捷输入是按当前时间算出来的动态候选，没有词条可删，也不该被屏蔽
            clearPendingDelete();
            showTransientHint("快捷输入不支持删除");
            return;
        }
        String text = cand.text;
        long now = android.os.SystemClock.uptimeMillis();
        boolean confirming = mPendingDeleteText != null
                && mPendingDeleteText.equals(text)
                && mPendingDeleteCode != null
                && mPendingDeleteCode.equals(code)
                && (now - mPendingDeleteAt) <= PENDING_DELETE_WINDOW_MS;
        if (!confirming) {
            mPendingDeleteCode = code;
            mPendingDeleteText = text;
            mPendingDeleteAt = now;
            showTransientHint("再按一次 Shift+Backspace 删除「" + text + "」");
            return;
        }
        clearPendingDelete();
        // 无论这个词来自用户词库还是内置词库，都必须真正屏蔽：
        // 只删用户词条目的话，内置词库里的同一个字还会照样出现在候选里，
        // 用户就会觉得「删了根本没用」。blockWord 内部同时会把用户词条目剔除。
        boolean userWord = mEngine.isUserWord(code, text);
        mEngine.blockWord(code, text);
        // 历史调频也要清掉，否则它靠「用得多的词优先」又被顶回来
        PickHistoryDb.get(this).forget(code, text);
        showTransientHint(userWord ? "已删除「" + text + "」" : "已屏蔽「" + text + "」");
        mBarSel = 0;
        mExpandedSel = 0;
        recomputeCandidates();
    }

    /** 一条候选实际吃掉的编码（编码为空时退回整段 composing） */
    private String consumedCodeFor(Candidate cand) {
        if (cand == null) {
            return "";
        }
        if (cand.consumedKeys > 0 && cand.consumedKeys <= mComposing.length()) {
            return mComposing.substring(0, cand.consumedKeys);
        }
        return mComposing.toString();
    }

    private void clearPendingDelete() {
        mPendingDeleteCode = null;
        mPendingDeleteText = null;
        mPendingDeleteAt = 0L;
    }
    /** 计算 Shift+Backspace 需要往前删的字符数（至少 1） */
    private int measureWordDeleteLength(InputConnection ic, String hint) {
        CharSequence cs = ic.getTextBeforeCursor(128, 0);
        if (cs == null || cs.length() == 0) {
            return 1;
        }
        String s = cs.toString();
        // 中文：光标前正好是刚上屏的那个词，就整词删掉
        if (hint != null && !hint.isEmpty() && s.endsWith(hint)) {
            return hint.length();
        }
        int i = s.length();
        while (i > 0 && Character.isWhitespace(s.charAt(i - 1))) {
            i--;
        }
        int trailingWs = s.length() - i;
        if (i == 0) {
            // 前面全是空白：把空白清掉，但至少删 1 个
            return Math.max(1, trailingWs);
        }
        char last = s.charAt(i - 1);
        if (isCjkChar(last)) {
            // 汉字没有空格分界，硬删整段会把整句吞掉，退回删一个字
            return trailingWs + 1;
        }
        // 英文/数字：删到上一个空白为止
        while (i > 0 && !Character.isWhitespace(s.charAt(i - 1))) {
            i--;
        }
        return Math.max(1, s.length() - i);
    }

    private static boolean isCjkChar(char c) {
        return (c >= 0x3000 && c <= 0x303F)     // CJK 标点
                || (c >= 0x3400 && c <= 0x4DBF) // 扩展 A
                || (c >= 0x4E00 && c <= 0x9FFF) // 基本区
                || (c >= 0xF900 && c <= 0xFAFF) // 兼容区
                || (c >= 0xFF00 && c <= 0xFFEF); // 全角
    }

    /**
     * 软键盘 L 键右侧的专用 “ing” 键：
     * - 中文双拼：优先按韵母键 ';'（声母后接 ing），零声母/新音节时按 "o"+"y" 组成 ing
     * - 英文模式：直接补上 ing 三个字母
     */
    void handleIngKey() {
        if (mIsChineseMode && !mFullPinyin) {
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
            // 空格上屏「光标当前选中」的那一条：tab 里是高亮格，bar 里是 ←→ 挪到的那条
            if (mShowCandidateExpanded && mExpandedSel >= 0 && commitExpandedSelection()) {
                return;
            }
            if (mBarSel > 0 && commitBarSelection()) {
                return;
            }
            if (!mCurrentPageCandidates.isEmpty()) {
                selectCandidate(mCurrentPageCandidates.get(0));
            } else if (!mAllCandidates.isEmpty()) {
                selectCandidate(mAllCandidates.get(0));
            } else {
                commitRawComposingDirectly();
            }
        } else {
            // 英文模式：关了补全就是纯打字，空格直接补一个空格
            if (!mEnCompletion) {
                String raw = mComposing.toString();
                commitTextDirect(raw + " ");
                mComposing.setLength(0);
                mAllCandidates.clear();
                mCurrentPageCandidates.clear();
                mPageIndex = 0;
                mEngine.learnEnglishWord(raw.toLowerCase(Locale.ROOT));
                refreshAllBars();
                return;
            }
            // 英文模式：空格 = 上屏「当前高亮」的那条候选（默认第 1 条，很可能就是你刚敲的词本身，
            // 例如 me + 空格 → me，而不是被补成 mean）；想补成更长的词按 Tab 或直接选候选
            if (!mCurrentPageCandidates.isEmpty()) {
                int idx = Math.max(0, Math.min(mBarSel, mCurrentPageCandidates.size() - 1));
                selectCandidate(mCurrentPageCandidates.get(idx));
            } else {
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
    }

    /** Ctrl+空格：结束补全（不上屏候选），把当前原串直接上屏并追加一个空格 */
    void handleCtrlSpaceCommit() {
        String raw = mComposing.toString();
        if (raw.isEmpty()) {
            commitTextDirect(" ");
            return;
        }
        mComposing.setLength(0);
        mAllCandidates.clear();
        mCurrentPageCandidates.clear();
        mPageIndex = 0;
        mShowCandidateExpanded = false;
        mExpandedSel = -1;
        mBarSel = 0;
        commitTextDirect(raw + " ");
        if (!mIsChineseMode) {
            mEngine.learnEnglishWord(raw.toLowerCase(Locale.ROOT));
        }
        refreshAllBars();
    }

    /**
     * readline 编辑键（Ctrl+F/B、Ctrl+K/U/W、Alt+D 等）进来时，如果还有没上屏的编码，
     * 先把编码结束掉：优先上屏当前选中的候选，没有选中就把原始编码上屏。
     *
     * 为什么不直接放着编码去移光标：setSelection 落到编码区间外，编辑器会把 composing
     * 打断，而 mComposing 还留着旧码，后续候选就全对不上；可如果什么都不做，这些键在
     * 输入过程中又完全没反应。所以这里统一「先落字、再执行动作」。
     *
     * @return true 表示编码已经清空，可以继续执行编辑动作
     */
    boolean commitComposingForReadline() {
        if (mComposing.length() == 0) {
            return false;
        }
        if (mShowCandidateExpanded && mExpandedSel >= 0 && commitExpandedSelection()) {
            return mComposing.length() == 0;
        }
        // bar 默认高亮第 1 条（mBarSel == 0 也是它），所以这里直接按当前页第 1 条上屏
        if (mBarSel > 0 && commitBarSelection()) {
            return mComposing.length() == 0;
        }
        if (!mCurrentPageCandidates.isEmpty()) {
            selectCandidate(mCurrentPageCandidates.get(0));
        }
        if (mComposing.length() > 0) {
            commitRawComposingDirectly();
        }
        return mComposing.length() == 0;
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
        mComposingCaret = 0;
        mAllCandidates.clear();
        mCurrentPageCandidates.clear();
        mPageIndex = 0;
        mShowCandidateExpanded = false;
        mExpandedSel = -1;
        mAutoSpacePending = false;

        InputConnection ic = getCurrentInputConnection();
        if (ic != null) {
            ic.commitText(raw, 1);
            ic.finishComposingText();
        }
        refreshAllBars();
    }

    // ---------------------------------------------------------------- 成对符号（IDE 行为）

    /** 参与自动配对的符号（按键上的 ASCII 形态）：( ) [ ] { } ' " < > */
    private static boolean isPairedSymbol(char ch) {
        return ch == '(' || ch == '[' || ch == '{' || ch == '\'' || ch == '"'
                || ch == ')' || ch == ']' || ch == '}' || ch == '<' || ch == '>';
    }

    /**
     * 退格时，如果光标正好在两个成对符号中间（左半边在光标前、右半边紧跟光标后），
     * 说明这对符号是自动补全出来的，一起删掉（IDE 行为）。
     * 返回 true 表示已经删过，不需要再走普通退格。
     */
    private boolean deleteAutoPairAtCursor(InputConnection ic) {
        CharSequence before = ic.getTextBeforeCursor(2, 0);
        CharSequence after = ic.getTextAfterCursor(2, 0);
        if (before == null || after == null || before.length() == 0 || after.length() == 0) {
            return false;
        }
        char prev = before.charAt(before.length() - 1);
        char next = after.charAt(0);
        if (!isPairLeft(prev) || !isMatchingRight(prev, next)) {
            return false;
        }
        ic.deleteSurroundingText(1, 1);
        return true;
    }

    /** 可能是成对符号左半边的字符 */
    private static boolean isPairLeft(char c) {
        return c == '(' || c == '[' || c == '{' || c == '<' || c == '"' || c == '\''
                || c == '（' || c == '【' || c == '｛' || c == '《' || c == '“' || c == '‘';
    }

    /** left 的右半边是不是 right */
    private static boolean isMatchingRight(char left, char right) {
        switch (left) {
            case '(': return right == ')';
            case '（': return right == '）';
            case '[': return right == ']';
            case '【': return right == '】';
            case '{': return right == '}';
            case '｛': return right == '｝';
            case '<': return right == '>';
            case '《': return right == '》';
            case '"': return right == '"';
            case '\'': return right == '\'';
            case '“': return right == '”';
            case '‘': return right == '’';
            default: return false;
        }
    }

    /**
     * 按键字符 → 实际要上屏的「左+右」。
     * 返回值 char[]{open, close}；只敲右半边时 open = 0；不参与配对返回 null。
     * 英文模式用 ASCII；中文模式且开了中文标点时用全角标点（（）【】“”‘’《》）。
     */
    private char[] pairFor(char ch) {
        boolean fullWidth = mIsChineseMode && mChinesePunctuation;
        switch (ch) {
            case '(': return fullWidth ? new char[]{'（', '）'} : new char[]{'(', ')'};
            case ')': return new char[]{0, fullWidth ? '）' : ')'};
            case '[': return fullWidth ? new char[]{'【', '】'} : new char[]{'[', ']'};
            case ']': return new char[]{0, fullWidth ? '】' : ']'};
            case '{': return fullWidth ? null : new char[]{'{', '}'};
            case '}': return fullWidth ? null : new char[]{0, '}'};
            case '"': return fullWidth ? new char[]{'“', '”'} : new char[]{'"', '"'};
            case '\'': return fullWidth ? new char[]{'‘', '’'} : new char[]{'\'', '\''};
            case '<': return fullWidth ? new char[]{'《', '》'} : null;
            case '>': return fullWidth ? new char[]{0, '》'} : null;
            default: return null;
        }
    }

    /** 可以「成对」但不能「嵌套」的引号左半边 */
    private static boolean isQuoteLeft(char c) {
        return c == '"' || c == '\'' || c == '“' || c == '‘';
    }

    /**
     * 成对符号，模仿 IDE：
     * - 敲左半边：直接上屏「左+右」，光标回到中间
     * - 光标下一个字符正好是本对的右半边：不重复插入，只把光标右移一格
     * - 只敲右半边（如 `)`）：下一个是 `）` 就跳过去，否则补一个右半边
     */
    private boolean handlePairedSymbol(char ch) {
        InputConnection ic = getCurrentInputConnection();
        if (ic == null) {
            return false;
        }
        char[] pair = pairFor(ch);
        if (pair == null) {
            return false;
        }
        mAutoSpacePending = false;
        char open = pair[0];
        char close = pair[1];

        // 有选区：用符号把选区包起来（不删选区内容）
        CharSequence sel = ic.getSelectedText(0);
        if (sel != null && sel.length() > 0) {
            // 先把编辑器里的组合区结束掉，否则 commitText 只会替换组合区、选区内容被重复插一遍
            ic.finishComposingText();
            if (mComposing.length() > 0) {
                resetComposingState(false);
            }
            CharSequence sel2 = ic.getSelectedText(0);
            if (sel2 != null && sel2.length() > 0) {
                String wrapped = (open == 0 ? "" : String.valueOf(open)) + sel2
                        + String.valueOf(close);
                ic.commitText(wrapped, 1);
                refreshAllBars();
                return true;
            }
            sel = null;
        }

        // 有未上屏编码时先按「打标点」的老规矩处理：中文把当前候选顶上屏，英文原串上屏，
        // 配对符号接在后面，不会把符号混进编码里
        if (mComposing.length() > 0) {
            if (mIsChineseMode && !mAllCandidates.isEmpty()) {
                Candidate top = !mCurrentPageCandidates.isEmpty()
                        ? mCurrentPageCandidates.get(0) : mAllCandidates.get(0);
                if (top != null) {
                    commitCandidateInternal(top, true);
                }
            }
            if (mComposing.length() > 0) {
                String raw = mComposing.toString();
                mComposing.setLength(0);
                mAllCandidates.clear();
                mCurrentPageCandidates.clear();
                mPageIndex = 0;
                mShowCandidateExpanded = false;
                mExpandedSel = -1;
                mBarSel = 0;
                ic.commitText(raw, 1);
            }
        }
        ic.finishComposingText();

        CharSequence after = ic.getTextAfterCursor(1, 0);
        boolean nextIsClose = after != null && after.length() == 1 && after.charAt(0) == close;
        // 光标前一个字符就是同一种左半边（形如 "(|)"）说明要往里再套一层，
        // 这时不能只跳过后面的右半边，否则永远打不出嵌套的括号
        CharSequence before = ic.getTextBeforeCursor(1, 0);
        boolean prevIsSameOpen = open != 0 && before != null && before.length() == 1
                && before.charAt(0) == open;

        // 引号和括号不一样：括号要能往里套（a((b))），引号不能套（"""" 没有意义），
        // 所以在 "" 中间再按引号只跳过右引号，光标移到引号后面
        if (nextIsClose && (!prevIsSameOpen || isQuoteLeft(open))) {
            // 后面已经是右半边了：只挪光标，不产生新字符
            sendArrowKey(ic, KeyEvent.KEYCODE_DPAD_RIGHT);
        } else if (open == 0) {
            ic.commitText(String.valueOf(close), 1);
        } else {
            ic.commitText(String.valueOf(open) + close, 1);
            sendArrowKey(ic, KeyEvent.KEYCODE_DPAD_LEFT);
        }
        refreshAllBars();
        return true;
    }

    /**
     * 往编辑器里补发一个方向键（改光标位置，不经过输入法的按键处理）。
     * 顺手清掉 Shift 的 meta：像 Shift+`<` 出「《》」时，Shift 还按着，
     * 不清的话编辑器会把左移当成「扩展选区」，把刚补上的书名号选中。
     */
    private void sendArrowKey(InputConnection ic, int keyCode) {
        sendEditorArrow(ic, keyCode, false);
    }

    /** 光标是否已经顶到文本边界（顶到了就别再把方向键递给编辑器，免得焦点跑出输入框） */
    private boolean isCursorAtEditorEdge(int keyCode) {
        InputConnection ic = getCurrentInputConnection();
        if (ic == null) {
            return true;
        }
        CharSequence sel = ic.getSelectedText(0);
        if (sel != null && sel.length() > 0) {
            // 有选区时方向键是「收选区」，可以正常下发
            return false;
        }
        if (keyCode == KeyEvent.KEYCODE_DPAD_LEFT) {
            CharSequence before = ic.getTextBeforeCursor(1, 0);
            return before == null || before.length() == 0;
        }
        if (keyCode == KeyEvent.KEYCODE_DPAD_RIGHT) {
            CharSequence after = ic.getTextAfterCursor(1, 0);
            return after == null || after.length() == 0;
        }
        return false;
    }

    /** 虚拟键盘上横向滑动时用：把光标向左/右挪一格（有未上屏编码时不动，避免打断输入） */
    void moveCursorByOne(boolean right) {
        if (mComposing.length() > 0) {
            return;
        }
        int keyCode = right ? KeyEvent.KEYCODE_DPAD_RIGHT : KeyEvent.KEYCODE_DPAD_LEFT;
        if (isCursorAtEditorEdge(keyCode)) {
            return;
        }
        sendEditorArrow(keyCode, false);
    }

    /** 给编辑器发方向键；extend = 按住 Shift 时的选区扩展 */
    private boolean sendEditorArrow(int keyCode, boolean extend) {
        return sendEditorArrow(getCurrentInputConnection(), keyCode, extend);
    }

    private boolean sendEditorArrow(InputConnection ic, int keyCode, boolean extend) {
        if (ic == null) {
            return false;
        }
        if (!extend) {
            ic.clearMetaKeyStates(KeyEvent.META_SHIFT_ON
                    | KeyEvent.META_SHIFT_LEFT_ON | KeyEvent.META_SHIFT_RIGHT_ON);
        }
        int meta = extend ? KeyEvent.META_SHIFT_ON : 0;
        // 方向键类的光标移动：动之前记下起点，锚点回调时画一次拖尾光点
        markCursorMove();
        long now = android.os.SystemClock.uptimeMillis();
        ic.sendKeyEvent(new KeyEvent(now, now, KeyEvent.ACTION_DOWN, keyCode, 0, meta));
        ic.sendKeyEvent(new KeyEvent(now, now, KeyEvent.ACTION_UP, keyCode, 0, meta));
        return true;
    }

    void handleSymbolInput(char asciiSymbol) {
        // 成对符号（引号/括号/书名号）走 IDE 式补全，和蓝牙键盘同一套逻辑：
        // 左半边自动补右半边、光标停在中间；后面已经是右半边就只挪光标
        if (isPairedSymbol(asciiSymbol) && handlePairedSymbol(asciiSymbol)) {
            return;
        }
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

        String output = symbolOutputFor(asciiSymbol);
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
        // 直接上屏（标点/空格/英文字符/Alt 码等）说明「连续单字」的串断了
        flushSingleStreak();
        // 粒子用「上屏前」的光标位置：commit 之后光标坐标要等应用回调才更新，会喷偏
        // 纯空白（空格/Tab）不算打字动作，喷火花只会让人觉得光标「跳」了一下
        boolean blank = text == null || text.trim().isEmpty();
        if (!blank) {
            spawnCursorParticles();
        }
        InputConnection ic = getCurrentInputConnection();
        if (ic != null) {
            ic.commitText(text, 1);
        }
    }

    private void updateComposingTextInEditor() {
        InputConnection ic = getCurrentInputConnection();
        if (ic == null) {
            return;
        }
        SpannableString ss = new SpannableString(mComposing.toString());
        ss.setSpan(new UnderlineSpan(), 0, ss.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        ic.setComposingText(ss, 1);
        // setComposingText 之后光标落在编码末尾，这里记下编码起点，并把光标摆回编码内部
        ExtractedText et = ic.getExtractedText(new ExtractedTextRequest(), 0);
        if (et != null && et.selectionStart >= ss.length()) {
            mComposingStart = et.selectionStart - ss.length();
            int caret = Math.min(mComposingCaret, ss.length());
            if (caret != ss.length()) {
                ic.setSelection(mComposingStart + caret, mComposingStart + caret);
            }
        }
    }

    /**
     * 在编码内部移动光标（Ctrl+F / Ctrl+B，Alt+F / Alt+B 到两端，Ctrl+A / Ctrl+E 到首尾）。
     *
     * @param delta -1 左移一位，+1 右移一位
     * @param toEdge 直接跳到首（delta &lt; 0）或尾（delta &gt; 0）
     * @return true 表示编码存在、按键已消费
     */
    boolean moveComposingCaret(int delta, boolean toEdge) {
        if (mComposing.length() == 0) {
            return false;
        }
        int target = toEdge ? (delta > 0 ? mComposing.length() : 0) : mComposingCaret + delta;
        target = Math.max(0, Math.min(target, mComposing.length()));
        // 已经在边界上：按键照样吃掉，免得漏成字母
        if (target == mComposingCaret) {
            return true;
        }
        mComposingCaret = target;
        InputConnection ic = getCurrentInputConnection();
        if (ic != null && mComposingStart >= 0) {
            ic.setSelection(mComposingStart + target, mComposingStart + target);
        }
        return true;
    }

    void resetComposingState(boolean finishInEditor) {
        mComposing.setLength(0);
        mComposingCaret = 0;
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
        // 候选集要重算了，「待确认删除」作废
        clearPendingDelete();
        mPageIndex = 0;
        // 候选集变了，面板里的高亮回到第 1 条（面板本身保持展开状态）
        mExpandedSel = 0;
        String query = mComposing.toString();
        if (query.isEmpty()) {
            recomputeNextWordSuggestions();
            return;
        }
        if (mIsChineseMode) {
            // 快捷输入（riqi/shijian/xingqi/jintian/zuotian/mingtian 的全拼或双拼键串）：
            // 只给 1 条当前值，格式取自设置页
            int quickKind = QuickInput.kindOf(query);
            if (quickKind != QuickInput.KIND_NONE) {
                int dateFmt = mSettings == null ? 0 : mSettings.getInt(SettingsDb.K_QUICK_DATE);
                int timeFmt = mSettings == null ? 0 : mSettings.getInt(SettingsDb.K_QUICK_TIME);
                int weekFmt = mSettings == null ? 0 : mSettings.getInt(SettingsDb.K_QUICK_WEEK);
                String quickText = QuickInput.textFor(quickKind, dateFmt, timeFmt, weekFmt);
                if (!quickText.isEmpty()) {
                    mAllCandidates.add(Candidate.quick(quickText, query.length()));
                }
            }
            mAllCandidates.addAll(mEngine.queryChineseShuangpin(query));
        } else if (mEnCompletion) {
            mAllCandidates.addAll(mEngine.queryEnglish(query));
        }
        // 用户在候选窗里删掉的词不再出现（快捷输入不经词库过滤）
        mAllCandidates.removeIf(c -> c == null
                || (!c.isQuick && mEngine.isBlockedWord(consumedCodeFor(c), c.text)));
        paginateCandidates();
        refreshAllBars();
    }

    private void recomputeNextWordSuggestions() {
        mAllCandidates.clear();
        mPageIndex = 0;
        if (mIsChineseMode && !mLastCommittedChinese.isEmpty()) {
            mAllCandidates.addAll(mEngine.queryNextChineseSuggestions(mLastCommittedChinese));
            // 下一词推荐也要过屏蔽：否则刚删掉的词会从「联想」里又冒出来
            mAllCandidates.removeIf(c -> c == null
                    || (!c.isQuick && mEngine.isBlockedWord(null, c.text)));
        }
        paginateCandidates();
        refreshAllBars();
    }

    void selectCandidate(Candidate cand) {
        commitCandidateInternal(cand, false);
    }

    // ---------------------------------------------------------------- 用户词库：连续单字成词

    /** 连续选中上屏的单字（多字拼起来才作为用户词入库） */
    private final StringBuilder mStreakText = new StringBuilder();
    private final StringBuilder mStreakCode = new StringBuilder();
    private long mStreakAt = 0L;
    /** 两次单字上屏之间超过这个时间就认为不在同一个词里 */
    private static final long STREAK_WINDOW_MS = 10000L;

    /** 中文候选上屏后的用户词库处理 */
    private void onChineseCommitForUserDict(String consumedCode, String text) {
        if (text == null || text.isEmpty()) {
            return;
        }
        boolean singleChar = text.codePointCount(0, text.length()) == 1 && isCjkChar(text.charAt(0));
        if (!singleChar) {
            // 选的是整词：先把之前攒的单字落库，再把这个词本身记为用户词
            flushSingleStreak();
            mEngine.learnChinesePhrase(consumedCode, text);
            return;
        }
        long now = android.os.SystemClock.uptimeMillis();
        if (mStreakText.length() > 0 && now - mStreakAt > STREAK_WINDOW_MS) {
            flushSingleStreak();
        }
        mStreakText.append(text);
        mStreakCode.append(consumedCode);
        mStreakAt = now;
    }

    /** 把连续选中的多个单字作为一个词写入用户词库（单个字不入库） */
    private void flushSingleStreak() {
        if (mStreakText.length() == 0) {
            return;
        }
        String text = mStreakText.toString();
        String code = mStreakCode.toString();
        int count = text.codePointCount(0, text.length());
        mStreakText.setLength(0);
        mStreakCode.setLength(0);
        mStreakAt = 0L;
        if (count < 2) {
            return;
        }
        // 用户明确选出来的组合，不再校验编码与字数是否严格对应
        mEngine.learnUserPhrase(code, text);
    }

    private void commitCandidateInternal(Candidate cand, boolean fromPunctuation) {
        if (cand == null) {
            return;
        }
        // 同上：用上屏前的光标位置喷粒子
        spawnCursorParticles();
        InputConnection ic = getCurrentInputConnection();
        if (mIsChineseMode) {
            if (cand.isQuick) {
                // 快捷输入：直接上屏当前值，不进用户词库、不参与调频
                if (ic != null) {
                    ic.commitText(cand.text, 1);
                    ic.finishComposingText();
                }
                mComposing.setLength(0);
                mAllCandidates.clear();
                mCurrentPageCandidates.clear();
                mPageIndex = 0;
                mShowCandidateExpanded = false;
                mExpandedSel = -1;
                mBarSel = 0;
                mLastCommittedChinese = "";
                mAutoSpacePending = false;
                refreshAllBars();
                return;
            }
            if (ic != null) {
                ic.commitText(cand.text, 1);
            }
            if (cand.consumedKeys > 0 && cand.consumedKeys <= mComposing.length()) {
                String consumedCode = mComposing.substring(0, cand.consumedKeys);
                // 用户词库：连续选「单字」上屏时先攒着，攒够两个字以上再把整串作为一个词入库；
                // 选整词上屏则直接作为用户词学习
                onChineseCommitForUserDict(consumedCode, cand.text);
                // 候选词动态调频：记录上屏次数与位次，落 SQLite
                int pos = mAllCandidates.indexOf(cand);
                mEngine.recordPick(consumedCode, cand.text, pos < 0 ? 0 : pos);
                mComposing.delete(0, cand.consumedKeys);
                mComposingCaret = mComposing.length();
            } else {
                mComposing.setLength(0);
                mComposingCaret = 0;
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
                mComposingCaret = 0;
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
            mComposingCaret = 0;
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
        // 换页后高亮回到第一条，避免指向上一页残留的下标
        mBarSel = 0;
    }

    private boolean canUseCursorPopup() {
        // 输入法窗口已经不在前台（键盘收起 / 切到别的输入法）时不再弹候选窗
        return mFollowCursorEnabled && mHasValidCursorAnchor && isInputViewShown();
    }

    /** 候选窗最大宽度：屏幕宽度的 90%（按内容自适应，内容更长时才截到这里） */
    private int getMaxCursorPopupWidthPx() {
        DisplayMetrics dm = getResources().getDisplayMetrics();
        return Math.min(dm.widthPixels - dp(8), Math.round(dm.widthPixels * 0.9f));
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

    /**
     * 状态栏展示的「当前声母/韵母」。
     * 双拼按两键一个音节：奇数位=声母键，偶数位=韵母键。
     * 奇数长度显示刚按下的声母，偶数长度显示这一对解出的声母+韵母。
     */
    String currentShuangpinStatus() {
        if (!mIsChineseMode || mComposing.length() == 0) {
            return "";
        }
        if (mFullPinyin) {
            return mEngine.describeFullPinyinTail(mComposing.toString());
        }
        int n = mComposing.length();
        // 只提示光标所在的那一个音节：光标在编码内部时按 mComposingCaret 定位，
        // 落在第 gi 组（每两键一组：声母 + 韵母）。
        int caret = Math.max(0, Math.min(mComposingCaret, n));
        int gi = (caret <= 0) ? 0 : (caret - 1) / 2;
        int base = gi * 2;
        if (base >= n) {
            base = Math.max(0, n - 1);
        }
        String initial = ImeEngine.initialLabelOf(mComposing.charAt(base));
        String finalLabel = (base + 1 < n) ? ImeEngine.finalLabelOf(mComposing.charAt(base + 1)) : "";
        StringBuilder sb = new StringBuilder();
        // 中文完整写法：声母 b·韵母 u
        if (!initial.isEmpty()) {
            sb.append("声母 ").append(initial);
        }
        if (!finalLabel.isEmpty()) {
            if (sb.length() > 0) {
                sb.append("·");
            }
            sb.append("韵母 ").append(finalLabel);
        }
        return sb.toString();
    }

    /** 提示词窗 tab 形态下的高亮下标（-1 表示未展开 / bar 形态） */
    int mExpandedSel = -1;

    /** tab 形态列数（每行格数）：一行 9 个，正好对应键盘 1~9 */
    static final int EXPANDED_COLS = 9;
    /** tab 形态最多铺几行候选 */
    static final int EXPANDED_ROWS = 3;
    /** tab 形态最多展示的候选数（每行编号 1~9，键盘上正好有 9 个数字键） */
    static final int EXPANDED_MAX = EXPANDED_COLS * EXPANDED_ROWS;

    /** tab 形态里实际展示的候选数 */
    int expandedVisibleCount() {
        return Math.min(mAllCandidates.size(), EXPANDED_MAX);
    }

    /**
     * 候选提示窗的方向移动。同一个 view 两种形态：
     * bar（默认）→ ←→ 在当前页候选里挪动高亮，↓ / Ctrl+N 展开为 tab；
     * tab 内 ↑↓ 换行、←→ 换列；tab 内已在第一列时 ↑ / Ctrl+P 收回 bar。
     */
    void moveCandidateSelection(int delta) {
        if (mAllCandidates.isEmpty()) {
            return;
        }
        // 换了高亮的那条候选，之前「待确认删除」就作废
        clearPendingDelete();
        boolean rowMove = Math.abs(delta) > 1;
        if (!mShowCandidateExpanded) {
            // bar 形态
            if (!rowMove) {
                int size = mCurrentPageCandidates.size();
                if (size == 0) {
                    return;
                }
                mBarSel = Math.max(0, Math.min(mBarSel + delta, size - 1));
                refreshAllBars();
                return;
            }
            if (delta < 0) {
                // bar 形态没有“上一行”，↑ 不动
                return;
            }
            mShowCandidateExpanded = true;
            // bar 里已经用 ←→ 挪到第几列，展开后 tab 的高亮就停在同一列
            int pageStart = mPageStarts.isEmpty() ? 0
                    : mPageStarts.get(Math.min(mPageIndex, mPageStarts.size() - 1));
            int target = pageStart + Math.max(0, mBarSel);
            mExpandedSel = Math.max(0, Math.min(target, Math.max(0, expandedVisibleCount() - 1)));
            refreshAllBars();
            return;
        }
        int size = expandedVisibleCount();
        int selNow = Math.max(0, mExpandedSel);
        int col = selNow % EXPANDED_COLS;
        int row = selNow / EXPANDED_COLS;
        if (delta < 0 && row == 0) {
            // 已经在第一行（上面没有行了）：↑ / Ctrl+P 收起 tab，回 bar，列号保持在原来那一列
            mBarSel = col;
            mShowCandidateExpanded = false;
            mExpandedSel = -1;
            refreshAllBars();
            return;
        }
        int next = mExpandedSel + delta;
        if (next < 0 || next > size - 1) {
            if (rowMove) {
                // 换行越界不动（已在首行 / 末行）
                return;
            }
            next = Math.max(0, Math.min(next, size - 1));
        }
        mExpandedSel = next;
        refreshAllBars();
    }

    /** tab 形态下 Enter：上屏当前高亮候选 */
    boolean commitExpandedSelection() {
        if (!mShowCandidateExpanded || mExpandedSel < 0 || mExpandedSel >= expandedVisibleCount()) {
            return false;
        }
        Candidate cand = mAllCandidates.get(mExpandedSel);
        mShowCandidateExpanded = false;
        mExpandedSel = -1;
        selectCandidate(cand);
        return true;
    }

    /** tab 形态下数字键：只作用于当前高亮行，1~9 对应那一行从左到右的 9 个 */
    boolean selectExpandedByDigit(int digit) {
        if (!mShowCandidateExpanded || digit < 1 || digit > EXPANDED_COLS) {
            return false;
        }
        int row = Math.max(0, mExpandedSel) / EXPANDED_COLS;
        int idx = row * EXPANDED_COLS + (digit - 1);
        if (idx < 0 || idx >= expandedVisibleCount()) {
            return false;
        }
        Candidate cand = mAllCandidates.get(idx);
        mShowCandidateExpanded = false;
        mExpandedSel = -1;
        selectCandidate(cand);
        return true;
    }

    /** bar 形态下 Enter/Space：上屏 ←→ 选中的那一条（高亮仍在第 1 个时返回 false，保持原有行为） */
    boolean commitBarSelection() {
        if (mShowCandidateExpanded || mBarSel <= 0 || mBarSel >= mCurrentPageCandidates.size()) {
            return false;
        }
        Candidate cand = mCurrentPageCandidates.get(mBarSel);
        mBarSel = 0;
        selectCandidate(cand);
        return true;
    }

    /** 收起候选面板（回到 bar，保留编码，不丢输入） */
    void collapseCandidatePanel() {
        mShowCandidateExpanded = false;
        mExpandedSel = -1;
        refreshAllBars();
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
        if (mSoftKeyboardView != null) {
            // 候选窗是独立弹窗，不参与输入法窗口测量（任务栏位置保持不动）
            mSoftKeyboardView.setVisibility(shouldShowSoftKeyboardKeys() ? View.VISIBLE : View.GONE);
            mSoftKeyboardView.invalidate();
        }
    }

    private View getActivePopupAnchorView() {
        return mSoftBarView != null ? mSoftBarView : mInputRootView;
    }

    private void updateCursorPopup() {
        if (!mHasValidCursorAnchor && mFollowCursorEnabled) {
            // 切软/硬键盘、重新绑定输入法后光标锚点会失效，而应用不一定再推一次：
            // 这里主动补请求（限频），否则候选窗会一直不出现
            long now = System.currentTimeMillis();
            if (now - mLastAnchorRequestMs > 400) {
                mLastAnchorRequestMs = now;
                requestCursorMonitor();
            }
        }
        if (!canUseCursorPopup() || mAllCandidates.isEmpty()) {
            dismissCursorPopup();
            return;
        }
        // 输入完成（编码已上屏/被清空）后不保留提示词窗口：只有正在编码时才显示
        if (mComposing.length() == 0) {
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
        // 宽度按候选词实际内容自适应（不再恒为最大宽），上限为屏幕 90%
        int contentW = mCursorPopupView.contentWidthPx();
        int popupW = Math.max(dp(110), Math.min(maxW, contentW));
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

        // tab 形态内容较高：高度不能越过键盘上沿，否则弹窗会被裁掉/压键盘
        int maxPopupH = Math.max(dp(80), availableBottomY - dp(24));
        if (popupH > maxPopupH) {
            popupH = maxPopupH;
        }

        int belowY = Math.round(mCursorScreenBottomY) + dp(4);
        int aboveY = Math.round(mCursorScreenTopY) - popupH - dp(4);
        int y;
        if (belowY + popupH <= availableBottomY) {
            y = belowY;
        } else if (aboveY >= dp(24)) {
            y = aboveY;
        } else {
            y = availableBottomY - popupH;
        }
        y = Math.max(dp(24), Math.min(y, Math.max(dp(24), availableBottomY - popupH)));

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


    // =========================================================================
    // 9. 供视图使用的公共工具
    // =========================================================================

    int dp(float v) {
        return ImeTheme.dp(this, v);
    }

    float sp(float v) {
        return ImeTheme.sp(this, v);
    }

    /** 候选词条：编号 + 词，←→ 选中的那条高亮 */
    void populateCandidateStrip(LinearLayout strip, float textSizeSp) {
        strip.removeAllViews();
        int selected = Math.max(0, Math.min(mBarSel, mCurrentPageCandidates.size() - 1));
        for (int i = 0; i < mCurrentPageCandidates.size(); i++) {
            final Candidate c = mCurrentPageCandidates.get(i);
            TextView item = new TextView(this);
            String numPrefix = (i + 1) + ".";
            SpannableString ss = new SpannableString(numPrefix + c.text);
            ss.setSpan(new android.text.style.ForegroundColorSpan(
                            i == selected ? ImeTheme.COLOR_ACCENT_BLUE : ImeTheme.COLOR_TEXT_MUTED),
                    0, numPrefix.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            ss.setSpan(new android.text.style.RelativeSizeSpan(0.8f),
                    0, numPrefix.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            item.setText(ss);
            item.setTextSize(TypedValue.COMPLEX_UNIT_SP, textSizeSp);
            item.setTextColor(i == selected ? ImeTheme.COLOR_TEXT_CANDIDATE_TOP : ImeTheme.COLOR_TEXT_DARK);
            if (i == selected) {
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
