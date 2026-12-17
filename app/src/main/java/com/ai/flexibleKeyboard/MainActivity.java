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
import android.view.animation.DecelerateInterpolator;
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

/** 桌面入口：启用/切换输入法、输入测试区、双拼键位说明 */
public class MainActivity extends Activity {
    private TextView mStatusText;
    private EditText mTestInput;
    private TextView mDictStatusText;

    // 侧边导航（抽屉）相关
    private FrameLayout mShell;
    private LinearLayout mDrawer;
    private View mScrim;
    private LinearLayout mPage;
    private LinearLayout mLeftPane;
    private View mColDivider;
    private LinearLayout mRightPane;
    private TextView mMenuBtn;
    private boolean mLeftVisible = true;
    private TextView mTitleBar;
    private TextView mPrevBtn;
    private TextView mNextBtn;
    private TextView mPageIndicator;
    private LinearLayout mDrawerNavList;
    private LinearLayout mDrawerStatusBox;
    private ScrollView mContentScroll;
    private LinearLayout mPagerRoot;
    private EditText mSearchBox;
    private final List<LinearLayout> mNavRows = new ArrayList<>();
    private final List<TextView> mNavValues = new ArrayList<>();
    private final List<LinearLayout> mSections = new ArrayList<>();
    private final List<String> mSectionTitles = new ArrayList<>();
    private final List<TextView> mNavItems = new ArrayList<>();
    private int mCurrentSection = 0;
    /** 切换外观后要 recreate()，这里记住重建前停在哪一页 */
    private static int sRestoreSection = -1;
    private boolean mDrawerOpen = false;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        // 深色模式要在 super.onCreate 之前定下来：对话框、EditText 光标等跟着 Activity 主题走
        int darkMode = SettingsDb.get(this).getInt(SettingsDb.K_DARK_MODE);
        ImeTheme.applyMode(this, darkMode);
        setTheme(ImeTheme.isDark()
                ? android.R.style.Theme_Material_NoActionBar
                : android.R.style.Theme_Material_Light_NoActionBar);
        super.onCreate(savedInstanceState);

        // ---------------- 平板式双栏：左菜单 + 右内容（参考系统设置） ----------------
        final int statusBarH = statusBarHeight();
        mShell = new FrameLayout(this);
        mShell.setBackgroundColor(COLOR_PAGE_BG);

        mPage = new LinearLayout(this);
        mPage.setOrientation(LinearLayout.HORIZONTAL);
        mPage.setBackgroundColor(COLOR_PAGE_BG);
        mShell.addView(mPage, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        // ---- 左栏：标题 + 搜索 + 分类列表 + 常驻状态 ----
        LinearLayout leftPane = new LinearLayout(this);
        leftPane.setOrientation(LinearLayout.VERTICAL);
        leftPane.setBackgroundColor(COLOR_CARD_BG);

        TextView leftTitle = new TextView(this);
        leftTitle.setText("设置");
        leftTitle.setTextSize(TypedValue.COMPLEX_UNIT_SP, 24);
        leftTitle.setTypeface(Typeface.DEFAULT_BOLD);
        leftTitle.setTextColor(COLOR_TEXT_MAIN);
        leftTitle.setPadding(actDp(20), actDp(12) + statusBarH, actDp(20), actDp(10));
        leftPane.addView(leftTitle, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        mSearchBox = new EditText(this);
        mSearchBox.setHint("搜索");
        mSearchBox.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        mSearchBox.setSingleLine(true);
        mSearchBox.setTextColor(COLOR_TEXT_MAIN);
        mSearchBox.setHintTextColor(COLOR_TEXT_HINT);
        mSearchBox.setPadding(actDp(14), actDp(9), actDp(14), actDp(9));
        mSearchBox.setBackground(searchBoxBg());
        mSearchBox.addTextChangedListener(new android.text.TextWatcher() {
            @Override
            public void beforeTextChanged(CharSequence s, int st, int c, int a) {
            }

            @Override
            public void onTextChanged(CharSequence s, int st, int b, int c) {
            }

            @Override
            public void afterTextChanged(android.text.Editable s) {
                filterNav(s.toString().trim());
            }
        });
        LinearLayout.LayoutParams searchLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        searchLp.leftMargin = actDp(16);
        searchLp.rightMargin = actDp(16);
        searchLp.bottomMargin = actDp(8);
        leftPane.addView(mSearchBox, searchLp);

        ScrollView navScroll = new ScrollView(this);
        LinearLayout navList = new LinearLayout(this);
        navList.setOrientation(LinearLayout.VERTICAL);
        navList.setPadding(0, actDp(6), 0, actDp(10));
        navScroll.addView(navList, new ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        leftPane.addView(navScroll, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        mDrawerNavList = navList;

        View leftDivider = new View(this);
        leftDivider.setBackgroundColor(COLOR_BORDER);
        leftPane.addView(leftDivider, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, actDp(1)));

        LinearLayout footer = new LinearLayout(this);
        footer.setOrientation(LinearLayout.VERTICAL);
        footer.setBackgroundColor(COLOR_FIELD_BG);
        footer.setPadding(actDp(20), actDp(12), actDp(20), actDp(14));

        TextView footerTitle = new TextView(this);
        footerTitle.setText("常驻状态");
        footerTitle.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
        footerTitle.setTypeface(Typeface.DEFAULT_BOLD);
        footerTitle.setTextColor(COLOR_TEXT_MUTED);
        footer.addView(footerTitle);

        mDrawerStatusBox = new LinearLayout(this);
        mDrawerStatusBox.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams boxLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        boxLp.topMargin = actDp(6);
        footer.addView(mDrawerStatusBox, boxLp);
        leftPane.addView(footer, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        mLeftPane = leftPane;
        mPage.addView(leftPane, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.MATCH_PARENT, 0.34f));

        View colDivider = new View(this);
        colDivider.setBackgroundColor(COLOR_BORDER);
        mColDivider = colDivider;
        mPage.addView(colDivider, new LinearLayout.LayoutParams(
                actDp(1), ViewGroup.LayoutParams.MATCH_PARENT));

        // ---- 右栏：当前分类标题 + 内容 ----
        LinearLayout rightPane = new LinearLayout(this);
        rightPane.setOrientation(LinearLayout.VERTICAL);
        rightPane.setBackgroundColor(COLOR_PAGE_BG);

        LinearLayout titleRow = new LinearLayout(this);
        titleRow.setOrientation(LinearLayout.HORIZONTAL);
        titleRow.setGravity(Gravity.CENTER_VERTICAL);
        titleRow.setPadding(actDp(18), actDp(8) + statusBarH, actDp(8), actDp(6));

        mMenuBtn = new TextView(this);
        mMenuBtn.setText("☰");
        mMenuBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 19);
        mMenuBtn.setGravity(Gravity.CENTER);
        mMenuBtn.setTextColor(COLOR_TEXT_MAIN);
        mMenuBtn.setOnClickListener(v -> toggleLeftPane());
        titleRow.addView(mMenuBtn, new LinearLayout.LayoutParams(actDp(42), actDp(42)));

        mTitleBar = new TextView(this);
        mTitleBar.setText("设置");
        mTitleBar.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16);
        mTitleBar.setTypeface(Typeface.DEFAULT_BOLD);
        mTitleBar.setTextColor(COLOR_TEXT_MAIN);
        mTitleBar.setPadding(actDp(4), 0, 0, 0);
        titleRow.addView(mTitleBar, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        mPrevBtn = new TextView(this);
        mPrevBtn.setText("‹");
        mPrevBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 22);
        mPrevBtn.setGravity(Gravity.CENTER);
        mPrevBtn.setTextColor(COLOR_TEXT_SUB);
        mPrevBtn.setOnClickListener(v -> showSection(mCurrentSection - 1));
        titleRow.addView(mPrevBtn, new LinearLayout.LayoutParams(actDp(44), actDp(44)));

        mPageIndicator = new TextView(this);
        mPageIndicator.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        mPageIndicator.setTextColor(COLOR_TEXT_MUTED);
        mPageIndicator.setGravity(Gravity.CENTER);
        mPageIndicator.setPadding(actDp(4), 0, actDp(4), 0);
        titleRow.addView(mPageIndicator);

        mNextBtn = new TextView(this);
        mNextBtn.setText("›");
        mNextBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 22);
        mNextBtn.setGravity(Gravity.CENTER);
        mNextBtn.setTextColor(COLOR_TEXT_SUB);
        mNextBtn.setOnClickListener(v -> showSection(mCurrentSection + 1));
        titleRow.addView(mNextBtn, new LinearLayout.LayoutParams(actDp(44), actDp(44)));

        rightPane.addView(titleRow, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        mContentScroll = new ScrollView(this);
        mContentScroll.setBackgroundColor(COLOR_PAGE_BG);
        mContentScroll.setFillViewport(true);
        rightPane.addView(mContentScroll, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(actDp(16), actDp(14), actDp(16), actDp(28));
        mPagerRoot = root;
        mContentScroll.addView(root, new ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        mRightPane = rightPane;
        mPage.addView(rightPane, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.MATCH_PARENT, 0.66f));

        // 标题与状态卡片
        LinearLayout headerCard = createCard();
        TextView title = new TextView(this);
        title.setText("FlexibleKeyboard");
        title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 21);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        title.setTextColor(COLOR_TEXT_MAIN);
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
        stBg.setColor(COLOR_INFO_BG);
        stBg.setCornerRadius(actDp(8));
        mStatusText.setBackground(stBg);
        headerCard.addView(mStatusText);

        LinearLayout btnRow1 = new LinearLayout(this);
        btnRow1.setOrientation(LinearLayout.HORIZONTAL);
        btnRow1.setPadding(0, actDp(12), 0, 0);

        Button enableBtn = createActionButton("1. 启用输入法", COLOR_ACCENT_BLUE, COLOR_ON_ACCENT);
        enableBtn.setOnClickListener(v -> {
            try {
                startActivity(new Intent(Settings.ACTION_INPUT_METHOD_SETTINGS));
            } catch (Exception ignored) {
            }
        });
        LinearLayout.LayoutParams b1Lp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        b1Lp.rightMargin = actDp(8);
        btnRow1.addView(enableBtn, b1Lp);

        Button switchBtn = createActionButton("2. 切换输入法", COLOR_ACCENT_GREEN, COLOR_ON_ACCENT);
        switchBtn.setOnClickListener(v -> {
            InputMethodManager imm = (InputMethodManager) getSystemService(Context.INPUT_METHOD_SERVICE);
            if (imm != null) {
                imm.showInputMethodPicker();
            }
        });
        btnRow1.addView(switchBtn, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        headerCard.addView(btnRow1);

        Button appInfoBtn = createActionButton("应用详情 / 卸载应用", COLOR_BORDER, COLOR_TEXT_DARK);
        appInfoBtn.setOnClickListener(v -> {
            Intent intent = new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS);
            intent.setData(Uri.parse("package:" + getPackageName()));
            startActivity(intent);
        });
        LinearLayout.LayoutParams infoLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        infoLp.topMargin = actDp(8);
        headerCard.addView(appInfoBtn, infoLp);

        newSection(root, "服务状态", true).addView(headerCard, cardLayoutParams());

        // 词库卡片：内置词库说明 + 厂商细胞词库导入
        LinearLayout dictCard = createCard();
        dictCard.addView(createSectionTitle("词库（文件驱动，非内嵌代码）"));

        TextView dictInfo = new TextView(this);
        dictInfo.setText("内置：res/raw/zh_dict.gz（单字+词）、en_dict.gz、next_suggest.gz\n"
                + "可导入：.scel 细胞词库，或纯文本词库 txt（每行 'ni'hao 你好）\n"
                + "词条来源见工程根目录 DICTIONARY.md，任何词库都可由脚本重新生成");
        dictInfo.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
        dictInfo.setTextColor(COLOR_TEXT_MUTED);
        dictInfo.setPadding(0, actDp(4), 0, actDp(8));
        dictCard.addView(dictInfo);

        mDictStatusText = new TextView(this);
        mDictStatusText.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f);
        mDictStatusText.setPadding(actDp(10), actDp(8), actDp(10), actDp(8));
        GradientDrawable dsBg = new GradientDrawable();
        dsBg.setColor(COLOR_GOOD_BG);
        dsBg.setCornerRadius(actDp(8));
        mDictStatusText.setBackground(dsBg);
        dictCard.addView(mDictStatusText);

        LinearLayout dictBtnRow = new LinearLayout(this);
        dictBtnRow.setOrientation(LinearLayout.HORIZONTAL);
        dictBtnRow.setPadding(0, actDp(10), 0, 0);

        Button importBtn = createActionButton("导入词库 (.scel / .txt)", COLOR_BTN_SOLID, COLOR_ON_ACCENT);
        importBtn.setOnClickListener(v -> pickScelFile());
        LinearLayout.LayoutParams ibLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        ibLp.rightMargin = actDp(8);
        dictBtnRow.addView(importBtn, ibLp);

        Button clearDictBtn = createActionButton("清空导入词库", COLOR_BORDER, COLOR_TEXT_DARK);
        clearDictBtn.setOnClickListener(v -> {
            ScelImporter.clearUserDict(this);
            refreshDictStatus("已清空导入词库，重启输入法后生效");
        });
        dictBtnRow.addView(clearDictBtn, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        dictCard.addView(dictBtnRow);

        newSection(root, "词库", false).addView(dictCard, cardLayoutParams());
        refreshDictStatus(null);

        // 输入测试卡片
        LinearLayout testCard = createCard();
        TextView testTitle = createSectionTitle("输入测试区");
        testCard.addView(testTitle);

        mTestInput = new EditText(this);
        // 明确允许任意文本（含表情/emoji）：部分机型默认输入类型会过滤非 BMP 字符
        mTestInput.setInputType(android.text.InputType.TYPE_CLASS_TEXT
                | android.text.InputType.TYPE_TEXT_FLAG_MULTI_LINE
                | android.text.InputType.TYPE_TEXT_FLAG_CAP_SENTENCES);
        mTestInput.setHint("点击此处测试：微软双拼整句(如 jntmtmqivfbuco)、英文小写提示、Tab补全默认词、Shift+Space切中英、1~9选词、-/=上下选行( - 上 · = 下 )、Enter原串上屏");
        mTestInput.setMinLines(3);
        mTestInput.setGravity(Gravity.TOP | Gravity.START);
        mTestInput.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
        mTestInput.setTextColor(COLOR_TEXT_DARK);
        mTestInput.setPadding(actDp(10), actDp(10), actDp(10), actDp(10));
        GradientDrawable etBg = new GradientDrawable();
        etBg.setColor(COLOR_FIELD_BG);
        etBg.setCornerRadius(actDp(8));
        etBg.setStroke(actDp(1), COLOR_FIELD_STROKE);
        mTestInput.setBackground(etBg);
        LinearLayout.LayoutParams etLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        etLp.topMargin = actDp(8);
        testCard.addView(mTestInput, etLp);

        LinearLayout testBtnRow = new LinearLayout(this);
        testBtnRow.setOrientation(LinearLayout.HORIZONTAL);
        testBtnRow.setPadding(0, actDp(8), 0, 0);

        Button focusBtn = createActionButton("聚焦测试框", COLOR_ACCENT_BLUE, COLOR_ON_ACCENT);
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

        Button clearTestBtn = createActionButton("清空测试文本", COLOR_BORDER, COLOR_TEXT_DARK);
        clearTestBtn.setOnClickListener(v -> mTestInput.setText(""));
        testBtnRow.addView(clearTestBtn, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        testCard.addView(testBtnRow);

        newSection(root, "输入测试", false).addView(testCard, cardLayoutParams());

        // 微软双拼方案键位图卡片
        LinearLayout keymapCard = createCard();
        keymapCard.addView(createSectionTitle("微软双拼方案键位图"));

        TextView kmHint = new TextView(this);
        kmHint.setText("声母：zh→V  ch→I  sh→U  其余声母同字母；零声母：O + 韵母键（安=OJ 爱=OL 应=O;）");
        kmHint.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        kmHint.setTextColor(COLOR_TEXT_MUTED);
        kmHint.setPadding(0, actDp(4), 0, actDp(8));
        keymapCard.addView(kmHint);

        addKeymapRow(keymapCard, new String[][]{
                {"Q", "q / iu"}, {"W", "w / ia·ua"}, {"E", "e"}, {"R", "r / uan·er"}, {"T", "t / üe"},
                {"Y", "y / uai·ü"}, {"U", "sh / u"}, {"I", "ch / i"}, {"O", "零 / o·uo"}, {"P", "p / un·ün"}
        });
        addKeymapRow(keymapCard, new String[][]{
                {"A", "a"}, {"S", "s / ong·iong"}, {"D", "d / iang·uang"}, {"F", "f / en"}, {"G", "g / eng"},
                {"H", "h / ang"}, {"J", "j / an"}, {"K", "k / ao"}, {"L", "l / ai"}, {";", "ing 韵母"}
        });
        addKeymapRow(keymapCard, new String[][]{
                {"Z", "z / ei"}, {"X", "x / ie"}, {"C", "c / iao"}, {"V", "zh / ui"},
                {"B", "b / ou"}, {"N", "n / in"}, {"M", "m / ian"}
        });

        TextView keyboardHint = new TextView(this);
        keyboardHint.setText("键盘提示随按键位次切换：第 1、3、5… 次按键（该打声母）显示「声母」，"
                + "第 2、4、6… 次按键（该打韵母）只显示「韵母」，不会再混着显示声母。");
        keyboardHint.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        keyboardHint.setTextColor(COLOR_TEXT_MUTED);
        keyboardHint.setPadding(0, actDp(6), 0, 0);
        keymapCard.addView(keyboardHint);

        TextView shortcuts = new TextView(this);
        shortcuts.setText("快捷键：Shift+Space 中英切换 · Tab 补全默认词 · 1~9 选词 · -/= 上下选行（- 同 ↑ · = 同 ↓） · Enter 原串直接上屏 · Ctrl+. 中英标点\n软键盘：L 键右侧为专用 ing 键（双拼自动补齐 ing）");
        shortcuts.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        shortcuts.setTextColor(COLOR_TEXT_DARK);
        shortcuts.setPadding(0, actDp(8), 0, 0);
        keymapCard.addView(shortcuts);

        TextView quick = new TextView(this);
        quick.setText("快捷输入：双拼键串 riqi 日期 · uijm 时间 · x;qi 星期 · jntm/zotm/m;tm 今天/昨天/明天（格式见「快捷输入」）");
        quick.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        quick.setTextColor(COLOR_TEXT_DARK);
        quick.setPadding(0, actDp(8), 0, 0);
        keymapCard.addView(quick);

        newSection(root, "键位与快捷键", false).addView(keymapCard, cardLayoutParams());

        // 输入法状态（默认值存 SQLite，App 里直接配）
        addSettingsCard(newSection(root, "输入状态", false));
        // 光标移动动效（光标化雷）的全部参数
        addGlideFxCard(newSection(root, "光标动效", false));
        // 用户自定义词 / 屏蔽词 的可视化编辑
        addWordsCard(newSection(root, "用户词库", false), false);
        addWordsCard(newSection(root, "屏蔽词", false), true);
        addQuickInputCard(newSection(root, "快捷输入", false));

        applySectionOrder(root, new String[]{
                "服务状态", "输入状态", "光标动效", "词库", "用户词库", "屏蔽词", "输入测试",
                "键位与快捷键", "快捷输入"});
        buildNavItems();
        // 切换外观后重建：回到原来那一页
        int restore = sRestoreSection;
        sRestoreSection = -1;
        showSection(restore >= 0 && restore < mSections.size() ? restore : 0);
        // 竖屏默认收起左栏，横屏默认并排展开
        mLeftVisible = !isPortrait();
        applyPaneLayout();

        setContentView(mShell);
        // 根容器自己吃焦点：否则第一个 EditText（搜索框）会默认获得焦点，一进页面键盘就弹出来
        mShell.setFocusableInTouchMode(true);
        mShell.requestFocus();
        refreshImeStatus();
        refreshDrawerStatus();
        updateNavSummaries();
        refreshWords(false);
        refreshWords(true);
    }

    // ------------------------------------------------------- 侧边导航

    /** 按给定标题顺序重排分组（导航与内容顺序一致） */
    private void applySectionOrder(LinearLayout parent, String[] order) {
        List<LinearLayout> secs = new ArrayList<>();
        List<String> titles = new ArrayList<>();
        for (String title : order) {
            int idx = mSectionTitles.indexOf(title);
            if (idx >= 0) {
                secs.add(mSections.get(idx));
                titles.add(title);
            }
        }
        // 未列出的（新增分类）追加到末尾，避免丢失
        for (int i = 0; i < mSections.size(); i++) {
            if (!titles.contains(mSectionTitles.get(i))) {
                secs.add(mSections.get(i));
                titles.add(mSectionTitles.get(i));
            }
        }
        parent.removeAllViews();
        for (LinearLayout s : secs) {
            parent.addView(s, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        }
        mSections.clear();
        mSections.addAll(secs);
        mSectionTitles.clear();
        mSectionTitles.addAll(titles);
    }

    private int statusBarHeight() {
        int resId = getResources().getIdentifier("status_bar_height", "dimen", "android");
        return resId > 0 ? getResources().getDimensionPixelSize(resId) : actDp(24);
    }

    /** 新建一个分类分组；同时登记到导航栏 */
    private LinearLayout newSection(LinearLayout parent, String title, boolean visible) {
        LinearLayout sec = new LinearLayout(this);
        sec.setOrientation(LinearLayout.VERTICAL);
        sec.setVisibility(visible ? View.VISIBLE : View.GONE);
        parent.addView(sec, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        mSections.add(sec);
        mSectionTitles.add(title);
        return sec;
    }

    private void buildNavItems() {
        mDrawerNavList.removeAllViews();
        mNavItems.clear();
        mNavRows.clear();
        mNavValues.clear();
        for (int i = 0; i < mSectionTitles.size(); i++) {
            final int index = i;
            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setPadding(actDp(20), actDp(13), actDp(14), actDp(13));

            TextView name = new TextView(this);
            name.setText(mSectionTitles.get(i));
            name.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
            name.setTextColor(COLOR_TEXT_SUB);
            row.addView(name, new LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

            TextView value = new TextView(this);
            value.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
            value.setTextColor(COLOR_TEXT_HINT);
            value.setSingleLine(true);
            row.addView(value);

            TextView arrow = new TextView(this);
            arrow.setText("›");
            arrow.setTextSize(TypedValue.COMPLEX_UNIT_SP, 18);
            arrow.setTextColor(COLOR_TEXT_HINT);
            arrow.setPadding(actDp(8), 0, 0, 0);
            row.addView(arrow);

            row.setOnClickListener(v -> {
                showSection(index);
                if (mLeftVisible && isPortrait()) {
                    // 竖屏下左栏是整页列表，选中分类后自动回到内容页
                    mLeftVisible = false;
                    applyPaneLayout();
                }
            });
            LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            rlp.leftMargin = actDp(8);
            rlp.rightMargin = actDp(8);
            rlp.bottomMargin = actDp(1);
            mDrawerNavList.addView(row, rlp);

            mNavItems.add(name);
            mNavRows.add(row);
            mNavValues.add(value);
        }
        updateNavSummaries();
    }

    /** 左栏每行右侧的当前值摘要（参考系统设置右侧的取值提示） */
    private void updateNavSummaries() {
        if (mNavValues.isEmpty()) {
            return;
        }
        boolean enabled = false;
        String myPkg = getPackageName();
        InputMethodManager imm = (InputMethodManager) getSystemService(Context.INPUT_METHOD_SERVICE);
        if (imm != null) {
            for (InputMethodInfo info : imm.getEnabledInputMethodList()) {
                if (myPkg.equals(info.getPackageName())) {
                    enabled = true;
                    break;
                }
            }
        }
        String defId = Settings.Secure.getString(getContentResolver(), Settings.Secure.DEFAULT_INPUT_METHOD);
        boolean isDefault = defId != null && defId.startsWith(myPkg + "/");
        SettingsDb db = stateDb();
        int userCount = 0;
        int blockedCount = 0;
        boolean fullPinyin = false;
        try {
            userCount = db.countUserWords();
            blockedCount = db.countBlockedWords();
            fullPinyin = db.getBool(SettingsDb.K_FULL_PINYIN);
        } catch (Exception ignored) {
        }

        for (int i = 0; i < mNavValues.size() && i < mSectionTitles.size(); i++) {
            String title = mSectionTitles.get(i);
            String summary = "";
            if ("服务状态".equals(title)) {
                summary = enabled ? (isDefault ? "已启用" : "未设为默认") : "未启用";
            } else if ("输入状态".equals(title)) {
                summary = fullPinyin ? "全拼" : "双拼";
            } else if ("词库".equals(title)) {
                summary = "内置";
            } else if ("用户词库".equals(title)) {
                summary = userCount + " 条";
            } else if ("屏蔽词".equals(title)) {
                summary = blockedCount + " 条";
            } else if ("快捷输入".equals(title)) {
                summary = QuickInput.textFor(QuickInput.KIND_DATE, db.getInt(SettingsDb.K_QUICK_DATE),
                        db.getInt(SettingsDb.K_QUICK_TIME), db.getInt(SettingsDb.K_QUICK_WEEK));
            }
            mNavValues.get(i).setText(summary);
        }
    }

    @Override
    public void onConfigurationChanged(Configuration newConfig) {
        super.onConfigurationChanged(newConfig);
        // 旋转后按方向重置左栏：竖屏收起、横屏并排展开
        mLeftVisible = newConfig.orientation != Configuration.ORIENTATION_PORTRAIT;
        applyPaneLayout();
    }

    private boolean isPortrait() {
        return getResources().getConfiguration().orientation
                == Configuration.ORIENTATION_PORTRAIT;
    }

    private void toggleLeftPane() {
        mLeftVisible = !mLeftVisible;
        applyPaneLayout();
    }

    /**
     * 左栏布局：
     * 横屏展开 = 左 34% + 右 66%；横屏收起 = 右栏整宽；
     * 竖屏展开 = 左栏整页列表（右栏隐藏）；竖屏收起 = 只显示右栏。
     */
    private void applyPaneLayout() {
        if (mLeftPane == null || mRightPane == null) {
            return;
        }
        boolean portrait = isPortrait();
        if (mLeftVisible) {
            mLeftPane.setVisibility(View.VISIBLE);
            LinearLayout.LayoutParams llp = (LinearLayout.LayoutParams) mLeftPane.getLayoutParams();
            if (portrait) {
                llp.width = ViewGroup.LayoutParams.MATCH_PARENT;
                llp.weight = 0f;
                mRightPane.setVisibility(View.GONE);
                if (mColDivider != null) {
                    mColDivider.setVisibility(View.GONE);
                }
            } else {
                llp.width = 0;
                llp.weight = 0.34f;
                mRightPane.setVisibility(View.VISIBLE);
                LinearLayout.LayoutParams rlp = (LinearLayout.LayoutParams) mRightPane.getLayoutParams();
                rlp.width = 0;
                rlp.weight = 0.66f;
                mRightPane.setLayoutParams(rlp);
                if (mColDivider != null) {
                    mColDivider.setVisibility(View.VISIBLE);
                }
            }
            mLeftPane.setLayoutParams(llp);
        } else {
            mLeftPane.setVisibility(View.GONE);
            if (mColDivider != null) {
                mColDivider.setVisibility(View.GONE);
            }
            mRightPane.setVisibility(View.VISIBLE);
            LinearLayout.LayoutParams rlp = (LinearLayout.LayoutParams) mRightPane.getLayoutParams();
            rlp.width = ViewGroup.LayoutParams.MATCH_PARENT;
            rlp.weight = 0f;
            mRightPane.setLayoutParams(rlp);
        }
        if (mMenuBtn != null) {
            // 横屏展开时左栏常驻，☰ 只作为收起入口；其余情况都是展开入口
            mMenuBtn.setVisibility(View.VISIBLE);
        }
    }

    /** 左栏搜索：按分类名过滤 */
    private void filterNav(String q) {
        String key = q == null ? "" : q.toLowerCase(Locale.ROOT);
        for (int i = 0; i < mNavRows.size() && i < mSectionTitles.size(); i++) {
            String title = mSectionTitles.get(i).toLowerCase(Locale.ROOT);
            mNavRows.get(i).setVisibility(key.isEmpty() || title.contains(key) ? View.VISIBLE : View.GONE);
        }
    }

    private GradientDrawable searchBoxBg() {
        GradientDrawable gd = new GradientDrawable();
        gd.setColor(COLOR_PILL_SOFT);
        gd.setCornerRadius(actDp(20));
        return gd;
    }

    private void showSection(int index) {
        if (index < 0 || index >= mSections.size()) {
            return;
        }
        // 切分类时无条件收键盘：设置页里除了输入框都没有光标，
        // 键盘留着会挡住内容、候选窗还会飘在新页面上
        View focus = getCurrentFocus();
        if (focus != null) {
            focus.clearFocus();
        }
        InputMethodManager imm = (InputMethodManager) getSystemService(Context.INPUT_METHOD_SERVICE);
        if (imm != null) {
            View tokenView = focus != null ? focus : getWindow().getDecorView();
            imm.hideSoftInputFromWindow(tokenView.getWindowToken(), 0);
        }
        if (mShell != null) {
            mShell.requestFocus();
        }
        mCurrentSection = index;
        for (int i = 0; i < mSections.size(); i++) {
            mSections.get(i).setVisibility(i == index ? View.VISIBLE : View.GONE);
        }
        for (int i = 0; i < mNavItems.size() && i < mNavRows.size(); i++) {
            TextView name = mNavItems.get(i);
            boolean sel = (i == index);
            name.setTextColor(sel ? COLOR_ACCENT_BLUE : COLOR_TEXT_SUB);
            name.setTypeface(sel ? Typeface.DEFAULT_BOLD : Typeface.DEFAULT);
            GradientDrawable bg = new GradientDrawable();
            bg.setColor(sel ? COLOR_INFO_BG : Color.TRANSPARENT);
            bg.setCornerRadius(actDp(10));
            mNavRows.get(i).setBackground(bg);
        }
        if (index < mSectionTitles.size()) {
            mTitleBar.setText(mSectionTitles.get(index));
        }
        if (mPageIndicator != null) {
            mPageIndicator.setText((index + 1) + " / " + mSections.size());
        }
        if (mPrevBtn != null) {
            boolean can = index > 0;
            mPrevBtn.setAlpha(can ? 1f : 0.25f);
            mPrevBtn.setEnabled(can);
        }
        if (mNextBtn != null) {
            boolean can = index < mSections.size() - 1;
            mNextBtn.setAlpha(can ? 1f : 0.25f);
            mNextBtn.setEnabled(can);
        }
        mContentScroll.scrollTo(0, 0);
        updateNavSummaries();
    }

    private GradientDrawable rippleSelectableBg() {
        GradientDrawable gd = new GradientDrawable();
        gd.setColor(0x00000000);
        gd.setCornerRadius(actDp(22));
        return gd;
    }

    @Override
    public void onBackPressed() {
        if (mCurrentSection != 0) {
            showSection(0);
            return;
        }
        super.onBackPressed();
    }

    @Override
    public boolean dispatchTouchEvent(MotionEvent ev) {
        if (ev.getAction() == MotionEvent.ACTION_DOWN) {
            View focused = getCurrentFocus();
            if (focused instanceof EditText) {
                int[] loc = new int[2];
                focused.getLocationOnScreen(loc);
                boolean inside = ev.getRawX() >= loc[0] && ev.getRawX() <= loc[0] + focused.getWidth()
                        && ev.getRawY() >= loc[1] && ev.getRawY() <= loc[1] + focused.getHeight();
                if (!inside) {
                    // 点在输入框外：没有光标的地方不要键盘
                    focused.clearFocus();
                    InputMethodManager imm =
                            (InputMethodManager) getSystemService(Context.INPUT_METHOD_SERVICE);
                    if (imm != null) {
                        imm.hideSoftInputFromWindow(focused.getWindowToken(), 0);
                    }
                    if (mShell != null) {
                        mShell.requestFocus();
                    }
                }
            }
        }
        return super.dispatchTouchEvent(ev);
    }

    @Override
    protected void onResume() {
        super.onResume();
        refreshImeStatus();
        refreshDrawerStatus();
        // 从输入法里学词/删词回来，列表要跟着变
        refreshWords(false);
        refreshWords(true);
        updateNavSummaries();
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
        mStatusText.setTextColor((enabled && isDefault) ? COLOR_OK_TEXT : COLOR_INFO_TEXT);
        ((GradientDrawable) mStatusText.getBackground())
                .setColor((enabled && isDefault) ? COLOR_OK_BG : COLOR_INFO_BG);
    }

    /** 抽屉底部的常驻状态：启用/默认 + 关键开关的当前值 */
    private void refreshDrawerStatus() {
        if (mDrawerStatusBox == null) {
            return;
        }
        mDrawerStatusBox.removeAllViews();

        boolean enabled = false;
        boolean isDefault = false;
        String myPkg = getPackageName();
        InputMethodManager imm = (InputMethodManager) getSystemService(Context.INPUT_METHOD_SERVICE);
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

        addStatusRow("输入法", enabled ? "已启用" : "未启用", enabled);
        addStatusRow("默认输入法", isDefault ? "已设为默认" : "未设为默认", isDefault);

        SettingsDb db = stateDb();
        addStatusRow("中文方案", db.getBool(SettingsDb.K_FULL_PINYIN) ? "全拼" : "双拼", true);
        addStatusRow("英文补全", db.getBool(SettingsDb.K_EN_COMPLETION) ? "开" : "关", true);
        addStatusRow("启动模式", db.getBool(SettingsDb.K_DEFAULT_CHINESE) ? "中文" : "英文", true);
    }

    private void addStatusRow(String label, String value, boolean ok) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(0, actDp(3), 0, actDp(3));

        TextView dot = new TextView(this);
        dot.setText("●");
        dot.setTextSize(TypedValue.COMPLEX_UNIT_SP, 9);
        dot.setTextColor(ok ? COLOR_GREEN : COLOR_RED);
        dot.setPadding(0, 0, actDp(6), 0);
        row.addView(dot);

        TextView name = new TextView(this);
        name.setText(label);
        name.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        name.setTextColor(COLOR_TEXT_MUTED);
        row.addView(name, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView val = new TextView(this);
        val.setText(value);
        val.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        val.setTypeface(Typeface.DEFAULT_BOLD);
        val.setTextColor(ok ? COLOR_TEXT_SUB : COLOR_RED);
        row.addView(val);

        mDrawerStatusBox.addView(row, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
    }

    private LinearLayout createCard() {
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setPadding(actDp(14), actDp(14), actDp(14), actDp(14));
        GradientDrawable gd = new GradientDrawable();
        gd.setColor(COLOR_CARD_BG);
        gd.setCornerRadius(actDp(12));
        gd.setStroke(actDp(1), COLOR_BORDER);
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
        tv.setTextColor(COLOR_TEXT_MAIN);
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
            gd.setColor(COLOR_PILL_SOFT);
            gd.setCornerRadius(actDp(6));
            gd.setStroke(actDp(1), COLOR_FIELD_STROKE);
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

    // ------------------------------------------------------- 输入法状态（SQLite）

    private SettingsDb mStateDb;
    /** 快捷输入三行按钮的刷新器（改格式时一起刷新，保证显示的都是当前真实值） */
    private final List<Runnable> mQuickRefreshers = new ArrayList<>();
    private LinearLayout mUserWordsBox;
    private LinearLayout mBlockedWordsBox;
    private TextView mUserWordsStatus;
    private TextView mBlockedWordsStatus;

    private SettingsDb stateDb() {
        if (mStateDb == null) {
            mStateDb = SettingsDb.get(this);
        }
        return mStateDb;
    }

    /** 全部状态默认值都存在 settings.db，这里逐项做成开关 */
    private void addSettingsCard(LinearLayout root) {
        LinearLayout card = createCard();
        card.addView(createSectionTitle("输入法状态（默认值存 SQLite，改完立即生效）"));

        TextView hint = new TextView(this);
        hint.setText("下面每一项都是启动默认值：输入法里用快捷键/状态栏改过的状态也会写回这张表。");
        hint.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        hint.setTextColor(COLOR_TEXT_MUTED);
        hint.setPadding(0, actDp(4), 0, actDp(6));
        card.addView(hint);

        addToggleRow(card, SettingsDb.K_FULL_PINYIN, "中文方案", "双拼", "全拼");
        addToggleRow(card, SettingsDb.K_EN_COMPLETION, "英文补全", "关", "开");
        addToggleRow(card, SettingsDb.K_FOLLOW_CURSOR, "候选窗跟随光标", "关", "开");
        addToggleRow(card, SettingsDb.K_CHINESE_PUNCTUATION, "中文标点", "半角", "全角");
        addToggleRow(card, SettingsDb.K_DEFAULT_CHINESE, "启动输入模式", "英文", "中文");
        addToggleRow(card, SettingsDb.K_KEY_EFFECTS, "按键特效", "关", "开");
        addToggleRow(card, SettingsDb.K_CURSOR_PARTICLES, "光标粒子特效", "关", "开");
        addThemeRow(card);

        root.addView(card, cardLayoutParams());
    }

    /** 光标移动动效（光标化雷）：开关 + 全部可调参数 */
    private void addGlideFxCard(LinearLayout root) {
        LinearLayout card = createCard();
        card.addView(createSectionTitle("光标化雷（光标移动时的动效）"));

        TextView hint = new TextView(this);
        hint.setText("光标从 A 跳到 B 时，A 处的竖条被抽成几缕电、朝移动方向流散消失，"
                + "随后在 B 处倒放重现、重新凝聚成竖条。\n"
                + "位移不超过「最小位移」设定的字符数时，完全不播动效，光标直接落位。");
        hint.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        hint.setTextColor(COLOR_TEXT_MUTED);
        hint.setPadding(0, actDp(4), 0, actDp(6));
        card.addView(hint);

        addToggleRow(card, SettingsDb.K_GLIDE_FX, "开关", "关", "开");
        addNumberRow(card, SettingsDb.K_GLIDE_VERT, "纵向张开", 0, 130, 5, "%");
        addNumberRow(card, SettingsDb.K_GLIDE_AMP, "强度", 40, 180, 10, "%");
        addNumberRow(card, SettingsDb.K_GLIDE_DUR, "时长", 380, 1400, 60, " ms");
        addNumberRow(card, SettingsDb.K_GLIDE_THREADS, "电丝数量", 4, 16, 1, " 根");
        addNumberRow(card, SettingsDb.K_GLIDE_MIN_CHARS, "最小位移", 0, 8, 1, " 字");

        root.addView(card, cardLayoutParams());
    }

    /** 一行数值：名称 + 「− 值 +」，点一下按档位增减，越界回到另一端 */
    private void addNumberRow(LinearLayout card, final String key, String label,
                              final int min, final int max, final int step, final String suffix) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(0, actDp(5), 0, actDp(5));

        TextView name = new TextView(this);
        name.setText(label);
        name.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f);
        name.setTextColor(COLOR_TEXT_DARK);
        row.addView(name, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        final int[] holder = {clampInt(stateDb().getInt(key), min, max)};
        final TextView value = new TextView(this);
        value.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f);
        value.setTextColor(COLOR_TEXT_MUTED);
        value.setMinWidth(actDp(62));
        value.setGravity(Gravity.END | Gravity.CENTER_VERTICAL);
        value.setPadding(0, 0, actDp(6), 0);
        value.setText(holder[0] + suffix);

        Button minus = createActionButton("−", COLOR_BORDER, COLOR_TEXT_DARK);
        minus.setOnClickListener(v -> {
            holder[0] = holder[0] - step < min ? max : holder[0] - step;
            stateDb().set(key, String.valueOf(holder[0]));
            value.setText(holder[0] + suffix);
        });
        Button plus = createActionButton("+", COLOR_BORDER, COLOR_TEXT_DARK);
        plus.setOnClickListener(v -> {
            holder[0] = holder[0] + step > max ? min : holder[0] + step;
            stateDb().set(key, String.valueOf(holder[0]));
            value.setText(holder[0] + suffix);
        });
        row.addView(minus, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        row.addView(value);
        row.addView(plus, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        card.addView(row);
    }

    private static int clampInt(int v, int min, int max) {
        return v < min ? min : (v > max ? max : v);
    }

    /** 一行开关：左边名称，右边按钮显示当值，点一下翻转并存库 */
    private void addToggleRow(LinearLayout card, final String key, String label,
                              final String offText, final String onText) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(0, actDp(5), 0, actDp(5));

        TextView name = new TextView(this);
        name.setText(label);
        name.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f);
        name.setTextColor(COLOR_TEXT_DARK);
        row.addView(name, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        final Button btn = createActionButton("", COLOR_BORDER, COLOR_TEXT_DARK);
        btn.setMinWidth(actDp(78));
        btn.setOnClickListener(v -> {
            boolean next = !stateDb().getBool(key);
            stateDb().setBool(key, next);
            btn.setText(next ? onText : offText);
            btn.setBackground(roundedBg(next ? COLOR_OK_BG : COLOR_BORDER));
            // 光标粒子这类只在输入法运行时要用的开关，改完立刻推过去，不用等键盘重开
            if (SettingsDb.K_CURSOR_PARTICLES.equals(key)) {
                FlexibleKeyboardInputMethodService.notifyCursorParticlesChanged(next);
            }
        });
        boolean cur = stateDb().getBool(key);
        btn.setText(cur ? onText : offText);
        btn.setBackground(roundedBg(cur ? COLOR_OK_BG : COLOR_BORDER));
        row.addView(btn, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        card.addView(row);
    }


    /** 一行三选一：外观（跟随系统 / 浅色 / 深色），改完立刻重建设置页并把配色推给输入法 */
    private void addThemeRow(LinearLayout card) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(0, actDp(5), 0, actDp(5));

        TextView name = new TextView(this);
        name.setText("外观");
        name.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f);
        name.setTextColor(COLOR_TEXT_DARK);
        row.addView(name, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        final String[] labels = {"跟随系统", "浅色", "深色"};
        int cur = clampThemeMode(stateDb().getInt(SettingsDb.K_DARK_MODE));
        Button btn = createActionButton(labels[cur], COLOR_BORDER, COLOR_TEXT_DARK);
        btn.setMinWidth(actDp(110));
        btn.setOnClickListener(v -> {
            int next = (clampThemeMode(stateDb().getInt(SettingsDb.K_DARK_MODE)) + 1) % 3;
            stateDb().set(SettingsDb.K_DARK_MODE, String.valueOf(next));
            ImeTheme.applyMode(this, next);
            // 输入法那边可能正开着：直接换配色，不用等它重新弹出
            FlexibleKeyboardInputMethodService.notifyThemeChanged();
            // 设置页自己也要换：重建界面并停在当前分类
            sRestoreSection = mCurrentSection;
            recreate();
        });
        row.addView(btn, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        card.addView(row);
    }

    private static int clampThemeMode(int mode) {
        return (mode < 0 || mode > 2) ? ImeTheme.MODE_SYSTEM : mode;
    }

    /** 快捷输入：编码触发的日期/时间/星期，输出格式在这里配 */
    private void addQuickInputCard(LinearLayout root) {
        LinearLayout card = createCard();
        card.addView(createSectionTitle("快捷输入（每项只给 1 条候选）"));

        TextView hint = new TextView(this);
        hint.setText("中文模式敲完编码，第 1 条候选就是当前值，选中直接上屏（不进用户词库、不调频）。\n"
                + "右边显示的就是按该格式渲染的当前值，点一下换下一种格式。\n"
                + "双拼键串：riqi 日期 · uijm 时间 · x;qi 星期 · jntm 今天 · zotm 昨天 · m;tm 明天\n"
                + "全拼模式：直接打 riqi / shijian / xingqi / jintian / zuotian / mingtian");
        hint.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        hint.setTextColor(COLOR_TEXT_MUTED);
        hint.setPadding(0, actDp(4), 0, actDp(6));
        card.addView(hint);

        addCycleRow(card, SettingsDb.K_QUICK_DATE, "日期", QuickInput.KIND_DATE);
        addCycleRow(card, SettingsDb.K_QUICK_TIME, "时间", QuickInput.KIND_TIME);
        addCycleRow(card, SettingsDb.K_QUICK_WEEK, "星期", QuickInput.KIND_WEEK);

        root.addView(card, cardLayoutParams());
    }

    /** 一行多选一：按钮上直接显示按当前格式渲染的真实值，点一下换下一种格式 */
    private void addCycleRow(LinearLayout card, final String key, String label, final int kind) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(0, actDp(5), 0, actDp(5));

        TextView name = new TextView(this);
        name.setText(label);
        name.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f);
        name.setTextColor(COLOR_TEXT_DARK);
        row.addView(name, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        final Button btn = createActionButton("", COLOR_BORDER, COLOR_TEXT_DARK);
        btn.setMinWidth(actDp(110));
        // 真实值：日期/时间/星期都按各自当前格式渲染，改任一行就把三行一起刷新
        final Runnable refresh = () -> btn.setText(QuickInput.textFor(kind,
                stateDb().getInt(SettingsDb.K_QUICK_DATE),
                stateDb().getInt(SettingsDb.K_QUICK_TIME),
                stateDb().getInt(SettingsDb.K_QUICK_WEEK)));
        mQuickRefreshers.add(refresh);
        refresh.run();

        btn.setOnClickListener(v -> {
            int cur = stateDb().getInt(key);
            int count = Math.max(1, QuickInput.formatCount(kind));
            if (cur < 0 || cur >= count) {
                cur = 0;
            }
            stateDb().set(key, String.valueOf((cur + 1) % count));
            for (Runnable r : mQuickRefreshers) {
                r.run();
            }
            updateNavSummaries();
        });
        row.addView(btn, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        card.addView(row);
    }

    private GradientDrawable roundedBg(int color) {
        GradientDrawable gd = new GradientDrawable();
        gd.setColor(color);
        gd.setCornerRadius(actDp(8));
        return gd;
    }

    // ------------------------------------------------- 用户自定义词 / 屏蔽词编辑

    private static final int WORD_LIST_LIMIT = 60;

    private void addWordsCard(LinearLayout root, boolean blocked) {
        LinearLayout card = createCard();
        card.addView(createSectionTitle(blocked ? "屏蔽词（删掉的候选词）" : "用户自定义词（自己学出来的词）"));

        TextView hint = new TextView(this);
        hint.setText(blocked
                ? "这些词在候选里被 Shift+Backspace 删掉后不再出现，也不会被重新学回来。解除后立即恢复。"
                : "连续选多个单字上屏 / 选整词时自动入库。删掉某条后该词不再作为用户词置顶。");
        hint.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        hint.setTextColor(COLOR_TEXT_MUTED);
        hint.setPadding(0, actDp(4), 0, actDp(6));
        card.addView(hint);

        TextView status = new TextView(this);
        status.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
        status.setTextColor(COLOR_TEXT_DARK);
        status.setPadding(0, 0, 0, actDp(6));
        card.addView(status);

        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        card.addView(box);

        LinearLayout btnRow = new LinearLayout(this);
        btnRow.setOrientation(LinearLayout.HORIZONTAL);
        btnRow.setPadding(0, actDp(8), 0, 0);

        Button addBtn = createActionButton("添加", COLOR_BTN_SOLID, COLOR_ON_ACCENT);
        addBtn.setOnClickListener(v -> showAddWordDialog(blocked));
        LinearLayout.LayoutParams aLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        aLp.rightMargin = actDp(8);
        btnRow.addView(addBtn, aLp);

        Button refreshBtn = createActionButton("刷新", COLOR_BORDER, COLOR_TEXT_DARK);
        refreshBtn.setOnClickListener(v -> refreshWords(blocked));
        LinearLayout.LayoutParams rLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        rLp.rightMargin = actDp(8);
        btnRow.addView(refreshBtn, rLp);

        Button clearBtn = createActionButton("清空", COLOR_ERR_BG, COLOR_ERR_TEXT);
        clearBtn.setOnClickListener(v -> {
            if (blocked) {
                stateDb().clearBlockedWords();
                FlexibleKeyboardInputMethodService.notifyLexiconChanged();
            } else {
                stateDb().clearUserWords();
            }
            refreshWords(blocked);
        });
        btnRow.addView(clearBtn, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        card.addView(btnRow);

        if (blocked) {
            mBlockedWordsBox = box;
            mBlockedWordsStatus = status;
        } else {
            mUserWordsBox = box;
            mUserWordsStatus = status;
        }
        root.addView(card, cardLayoutParams());
    }

    private void refreshWords(boolean blocked) {
        LinearLayout box = blocked ? mBlockedWordsBox : mUserWordsBox;
        TextView status = blocked ? mBlockedWordsStatus : mUserWordsStatus;
        if (box == null || status == null) {
            return;
        }
        box.removeAllViews();
        List<SettingsDb.Item> items = blocked
                ? stateDb().listBlockedWords(WORD_LIST_LIMIT)
                : stateDb().listUserWords(WORD_LIST_LIMIT);
        int total = blocked ? stateDb().countBlockedWords() : stateDb().countUserWords();
        status.setText("共 " + total + " 条" + (total > items.size()
                ? "（下面只列前 " + items.size() + " 条）" : ""));

        if (items.isEmpty()) {
            TextView empty = new TextView(this);
            empty.setText("（空）");
            empty.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
            empty.setTextColor(COLOR_TEXT_MUTED);
            box.addView(empty);
            updateNavSummaries();
            return;
        }
        for (final SettingsDb.Item it : items) {
            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setPadding(0, actDp(3), 0, actDp(3));

            TextView tv = new TextView(this);
            boolean noCode = it.code == null || it.code.isEmpty();
            tv.setText(noCode ? it.word : (it.code + "  →  " + it.word));
            tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
            tv.setTextColor(COLOR_TEXT_DARK);
            row.addView(tv, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

            Button edit = createActionButton("编辑", COLOR_BORDER, COLOR_TEXT_DARK);
            edit.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
            edit.setOnClickListener(v -> showEditWordDialog(blocked, it));
            LinearLayout.LayoutParams editLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            editLp.rightMargin = actDp(6);
            row.addView(edit, editLp);

            Button del = createActionButton(blocked ? "解除" : "删除", COLOR_BORDER, COLOR_TEXT_DARK);
            del.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
            del.setOnClickListener(v -> {
                if (blocked) {
                    stateDb().deleteBlockedWordNow(it.code, it.word);
                    FlexibleKeyboardInputMethodService.notifyLexiconChanged();
                } else {
                    stateDb().deleteUserWordNow(it.code, it.word);
                }
                refreshWords(blocked);
            });
            row.addView(del, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            box.addView(row);
        }
        // 左侧导航的「n 条」跟着一起变
        updateNavSummaries();
    }

    /** 编辑一条已有词条：改编码 / 改词，保存时先删旧记录再写新记录 */
    private void showEditWordDialog(final boolean blocked, final SettingsDb.Item item) {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(actDp(16), actDp(8), actDp(16), 0);

        final EditText codeInput = new EditText(this);
        codeInput.setHint(blocked ? "编码（可留空）" : "编码（双拼/全拼）");
        codeInput.setText(item.code == null ? "" : item.code);
        codeInput.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        box.addView(codeInput);

        final EditText wordInput = new EditText(this);
        wordInput.setHint(blocked ? "要屏蔽的词" : "词");
        wordInput.setText(item.word == null ? "" : item.word);
        wordInput.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        box.addView(wordInput);

        new android.app.AlertDialog.Builder(this)
                .setTitle(blocked ? "编辑屏蔽词" : "编辑用户词")
                .setView(box)
                .setPositiveButton("保存", (d, w) -> {
                    String code = codeInput.getText().toString().trim();
                    String word = wordInput.getText().toString().trim();
                    if (word.isEmpty() || (!blocked && code.isEmpty())) {
                        return;
                    }
                    if (blocked) {
                        stateDb().deleteBlockedWordNow(item.code, item.word);
                        stateDb().putBlockedWordNow(code, word);
                        FlexibleKeyboardInputMethodService.notifyLexiconChanged();
                    } else {
                        stateDb().deleteUserWordNow(item.code, item.word);
                        stateDb().putUserWordNow(code, word, 10);
                    }
                    refreshWords(blocked);
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private void showAddWordDialog(final boolean blocked) {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(actDp(16), actDp(8), actDp(16), 0);

        final EditText codeInput = new EditText(this);
        codeInput.setHint(blocked ? "编码（可留空，屏蔽对所有编码生效）" : "编码（双拼/全拼，如 jntm）");
        codeInput.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        box.addView(codeInput);

        final EditText wordInput = new EditText(this);
        wordInput.setHint(blocked ? "要屏蔽的词（如 你）" : "词（至少 2 个字）");
        wordInput.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        box.addView(wordInput);

        new android.app.AlertDialog.Builder(this)
                .setTitle(blocked ? "添加屏蔽词" : "添加用户词")
                .setView(box)
                .setPositiveButton("保存", (d, w) -> {
                    String code = codeInput.getText().toString().trim();
                    String word = wordInput.getText().toString().trim();
                    if (word.isEmpty() || (!blocked && code.isEmpty())) {
                        return;
                    }
                    if (blocked) {
                        stateDb().putBlockedWordNow(code, word);
                        FlexibleKeyboardInputMethodService.notifyLexiconChanged();
                    } else {
                        stateDb().putUserWordNow(code, word, 10);
                    }
                    refreshWords(blocked);
                })
                .setNegativeButton("取消", null)
                .show();
    }

    // ------------------------------------------------------------ 词库导入

    private static final int REQ_SCEL = 1001;

    private void pickScelFile() {
        Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        intent.addCategory(Intent.CATEGORY_OPENABLE);
        intent.setType("*/*");
        try {
            startActivityForResult(intent, REQ_SCEL);
        } catch (Exception e) {
            refreshDictStatus("当前系统没有可用的文件选择器，请先用文件管理器把 .scel 放到手机上再试");
        }
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode != REQ_SCEL || resultCode != RESULT_OK || data == null || data.getData() == null) {
            return;
        }
        final Uri uri = data.getData();
        refreshDictStatus("正在导入，请稍候…");
        new Thread(() -> {
            String msg;
            try {
                int added = ScelImporter.importAny(this, uri);
                int total = ScelImporter.countUserDict(this);
                msg = (added > 0 ? "导入成功，新增 " + added + " 条" : "词条已存在，无新增")
                        + "；当前导入词库共 " + total + " 条。重启输入法（或重新聚焦输入框）后生效。";
            } catch (Exception e) {
                msg = "导入失败：" + (e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage());
            }
            final String finalMsg = msg;
            runOnUiThread(() -> refreshDictStatus(finalMsg));
        }, "scel-import").start();
    }

    private void refreshDictStatus(String extra) {
        if (mDictStatusText == null) {
            return;
        }
        int n = ScelImporter.countUserDict(this);
        String base = n > 0
                ? "已导入词库 " + n + " 条（存放于应用私有目录，不上传、不随包分发）"
                : "尚未导入外部词库：可导入任意 .scel 细胞词库，或纯文本词库 txt";
        mDictStatusText.setText(extra == null ? base : base + "\n" + extra);
    }
}