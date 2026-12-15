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

/** 输入法各视图：光标候选窗、状态栏、展开候选面板、虚拟软键盘 */

final class StatusCandidateBarView extends LinearLayout {

    private final FlexibleKeyboardInputMethodService ime;

    private int dp(float v) {
        return ImeTheme.dp(getContext(), v);
    }

    private float sp(float v) {
        return ImeTheme.sp(getContext(), v);
    }

    private final TextView mKbBadge;
    private final TextView mComposeBadge;
    private final TextView mSchemeBadge;
    private final TextView mCompletionBadge;
    private final TextView mModeBadge;
    private final TextView mPunctBadge;
    private final TextView mEmojiBadge;
    private final TextView mDeviceBadge;
    private final TextView mSettingsBadge;

    private final LinearLayout mCandRow;
    private final LinearLayout mCandidateStrip;
    private final TextView mEmptyHint;
    private final TextView mPrevBtn;
    private final TextView mNextBtn;

    StatusCandidateBarView(FlexibleKeyboardInputMethodService ime, Context context) {
        super(context);
        this.ime = ime;
        setOrientation(VERTICAL);
        // 整栏不再铺满宽度的底色，改由 20% 宽度的状态条自身带底色，避免看起来“没变短”
        setBackgroundColor(Color.TRANSPARENT);

        // --- 状态栏：只保留状态本身（中 / 。 / ⌨），整行靠右对齐 ---
        LinearLayout topRow = new LinearLayout(context);
        topRow.setOrientation(HORIZONTAL);
        topRow.setGravity(Gravity.CENTER_VERTICAL | Gravity.END);
        topRow.setPadding(0, 0, dp(6), 0);

        // 虚拟键盘状态徽章（软键盘 / 蓝牙键盘），点一下切换软键盘显隐
        // 位置在声母/韵母之后（见下方 addView），显示为键盘图标
        mKbBadge = createPill(context, "⌨", COLOR_PILL_BG, COLOR_ACCENT_GREEN);
        mKbBadge.setTextSize(TypedValue.COMPLEX_UNIT_SP, 17f);
        mKbBadge.setMinWidth(dp(38));
        mKbBadge.setMinHeight(dp(30));
        mKbBadge.setOnClickListener(v -> ime.toggleKeyboardVisibilityMode());
        mKbBadge.setOnLongClickListener(v -> {
            ime.openImeSettingsPage();
            return true;
        });

        // 当前声母/韵母状态（输入过程中实时更新，无输入时隐藏）
        mComposeBadge = createPill(context, "", COLOR_PILL_BG, COLOR_ACCENT_BLUE);
        mComposeBadge.setVisibility(GONE);
        mComposeBadge.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f);
        mComposeBadge.setMaxWidth(dp(300));
        mComposeBadge.setEllipsize(android.text.TextUtils.TruncateAt.START);
        mComposeBadge.setSingleLine(true);
        topRow.addView(mComposeBadge, marginRight(dp(4)));

        // 键盘状态图标（紧跟声母/韵母之后）：软键盘显示中 / 已收起到蓝牙键盘
        topRow.addView(mKbBadge, marginRight(dp(4)));

        // 中文方案（双拼 / 全拼），点一下切换；英文模式下不显示（英文没有拼音方案）
        mSchemeBadge = createPill(context, "双拼", COLOR_PILL_BG, COLOR_ACCENT_BLUE);
        mSchemeBadge.setOnClickListener(v -> ime.toggleFullPinyin());
        topRow.addView(mSchemeBadge, marginRight(dp(4)));

        mModeBadge = createPill(context, "中", COLOR_ACCENT_BLUE, Color.WHITE);
        mModeBadge.setOnClickListener(v -> ime.toggleChineseEnglishMode());
        // 长按中/英 = 打开设置页
        mModeBadge.setOnLongClickListener(v -> {
            ime.openImeSettingsPage();
            return true;
        });
        topRow.addView(mModeBadge, marginRight(dp(4)));

        // 英文模式补全开关：紧跟在「EN」之后，Tab 键同形图标 ↹，开=绿色，关=灰色
        mCompletionBadge = createPill(context, "↹", COLOR_PILL_BG, COLOR_ACCENT_GREEN);
        mCompletionBadge.setTextSize(TypedValue.COMPLEX_UNIT_SP, 17f);
        mCompletionBadge.setMinWidth(dp(38));
        mCompletionBadge.setMinHeight(dp(30));
        mCompletionBadge.setVisibility(GONE);
        mCompletionBadge.setOnClickListener(v -> ime.toggleEnCompletion());
        mCompletionBadge.setOnLongClickListener(v -> {
            ime.openImeSettingsPage();
            return true;
        });
        topRow.addView(mCompletionBadge, marginRight(dp(4)));

        mPunctBadge = createPill(context, "。", COLOR_PILL_BG, COLOR_TEXT_DARK);
        mPunctBadge.setOnClickListener(v -> ime.togglePunctuationWithHint());
        topRow.addView(mPunctBadge, marginRight(dp(4)));

        // 表情入口（状态栏常驻，蓝牙键盘模式下也能打开表情窗）
        mEmojiBadge = createPill(context, "😀", COLOR_PILL_BG, COLOR_TEXT_DARK);
        mEmojiBadge.setOnClickListener(v -> ime.showEmojiPicker());
        topRow.addView(mEmojiBadge, marginRight(dp(4)));

        // 🌐 = 切换系统输入法（长按 = 软键盘显隐，供蓝牙键盘用户临时呼出）
        mDeviceBadge = createPill(context, "🌐", COLOR_PILL_BG, COLOR_ACCENT_BLUE);
        mDeviceBadge.setTextSize(TypedValue.COMPLEX_UNIT_SP, 17f);
        mDeviceBadge.setMinWidth(dp(38));
        mDeviceBadge.setMinHeight(dp(30));
        mDeviceBadge.setOnClickListener(v -> ime.showSystemImePicker());
        mDeviceBadge.setOnLongClickListener(v -> {
            ime.toggleKeyboardVisibilityMode();
            return true;
        });
        topRow.addView(mDeviceBadge, marginRight(dp(4)));

        // ⚙ = 设置入口（和长按其它徽章进设置等价，但这里给个显式按钮）
        mSettingsBadge = createPill(context, "⚙", COLOR_PILL_BG, COLOR_TEXT_DARK);
        mSettingsBadge.setTextSize(TypedValue.COMPLEX_UNIT_SP, 19f);
        mSettingsBadge.setMinWidth(dp(38));
        mSettingsBadge.setMinHeight(dp(30));
        mSettingsBadge.setContentDescription("设置");
        mSettingsBadge.setOnClickListener(v -> ime.openImeSettingsPage());
        topRow.addView(mSettingsBadge);

        // 整行按内容收窄并靠右；状态栏不再占满宽度
        LinearLayout.LayoutParams topLp = new LayoutParams(
                LayoutParams.WRAP_CONTENT, dp(STATUS_HEIGHT_DP));
        topLp.gravity = Gravity.END;
        addView(topRow, topLp);

        // --- 候选词栏：默认隐藏（候选词由光标跟随候选窗呈现），仅在候选窗无法显示时作为保底出现 ---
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
        mPrevBtn.setOnClickListener(v -> ime.prevPage());
        mCandRow.addView(mPrevBtn);

        mNextBtn = createNavBtn(context, "=›");
        mNextBtn.setOnClickListener(v -> ime.nextPage());
        mCandRow.addView(mNextBtn);

        LayoutParams candLp = new LayoutParams(LayoutParams.MATCH_PARENT, dp(CANDIDATE_HEIGHT_DP));
        candLp.topMargin = dp(2);
        addView(mCandRow, candLp);
        mCandRow.setVisibility(GONE);
    }

    @Override
    protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
        super.onMeasure(widthMeasureSpec, heightMeasureSpec);
        // 状态栏高度锁死：恒为 STATUS_HEIGHT_DP；只有保底候选行出现时才额外加一行
        int h = dp(STATUS_HEIGHT_DP);
        if (mCandRow != null && mCandRow.getVisibility() == VISIBLE) {
            h += dp(CANDIDATE_HEIGHT_DP) + dp(2);
        }
        setMeasuredDimension(getMeasuredWidth(), h);
    }

    private TextView createPill(Context ctx, String text, int bgColor, int fgColor) {
        TextView tv = new TextView(ctx);
        tv.setText(text);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f);
        tv.setTypeface(Typeface.DEFAULT_BOLD);
        tv.setTextColor(fgColor);
        // 加大点击热区：内边距 + 最小宽高，避免图标太小点不中
        tv.setPadding(dp(9), dp(5), dp(9), dp(5));
        tv.setMinWidth(dp(34));
        tv.setMinHeight(dp(30));
        tv.setGravity(Gravity.CENTER);
        GradientDrawable gd = new GradientDrawable();
        gd.setColor(bgColor);
        gd.setCornerRadius(dp(13));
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
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
        tv.setTypeface(Typeface.DEFAULT_BOLD);
        tv.setGravity(Gravity.CENTER);
        tv.setMinWidth(dp(34));
        tv.setMinHeight(dp(34));
        tv.setPadding(dp(5), dp(5), dp(5), dp(5));
        return tv;
    }

    void refresh() {
        // 虚拟键盘状态（图标）：软键盘显示中 = 绿色键盘图标；已收起到蓝牙键盘 = 灰色
        boolean softKeys = ime.shouldShowSoftKeyboardKeys();
        mKbBadge.setText("⌨");
        if (softKeys) {
            mKbBadge.setTextColor(COLOR_ACCENT_GREEN);
        } else {
            mKbBadge.setTextColor(ime.mHardwareKeyboardActive ? COLOR_TEXT_MUTED : COLOR_FADED);
        }

        // 中文方案徽章：只在中文模式显示；英文模式换成「补全」开关
        mSchemeBadge.setVisibility(ime.mIsChineseMode ? VISIBLE : GONE);
        mSchemeBadge.setText(ime.mFullPinyin ? "全拼" : "双拼");
        mSchemeBadge.setTextColor(ime.mFullPinyin ? COLOR_ACCENT_GREEN : COLOR_ACCENT_BLUE);

        // 英文模式：显示补全开关图标 ⇥（开=绿色 + 常态底色，关=灰色 + 更灰的底色，看得出是「已关」）
        if (ime.mIsChineseMode) {
            mCompletionBadge.setVisibility(GONE);
        } else {
            mCompletionBadge.setVisibility(VISIBLE);
            mCompletionBadge.setText("↹");
            mCompletionBadge.setTextColor(ime.mEnCompletion ? COLOR_ACCENT_GREEN : COLOR_TEXT_MUTED);
            GradientDrawable compBg = (GradientDrawable) mCompletionBadge.getBackground();
            compBg.setColor(ime.mEnCompletion ? COLOR_PILL_BG : COLOR_PILL_DIM);
        }

        // 当前声母/韵母状态
        String composeStatus = ime.currentShuangpinStatus();
        if (composeStatus.isEmpty()) {
            mComposeBadge.setVisibility(GONE);
        } else {
            mComposeBadge.setText(composeStatus);
            mComposeBadge.setVisibility(VISIBLE);
        }

        // 中英模式徽章（点击可直接切换）
        mModeBadge.setText(ime.mIsChineseMode ? "中" : "EN");
        GradientDrawable modeBg = (GradientDrawable) mModeBadge.getBackground();
        modeBg.setColor(ime.mIsChineseMode ? COLOR_ACCENT_BLUE : COLOR_ACCENT_GREEN);

        // 标点徽章：只有中文模式才有全角/半角之分，英文固定半角，不显示
        mPunctBadge.setText(ime.mChinesePunctuation ? "。" : ".");
        mPunctBadge.setVisibility(ime.mIsChineseMode ? VISIBLE : GONE);
        mPunctBadge.setTextColor(COLOR_TEXT_DARK);

        // 🌐 徽章：切换系统输入法（软键盘显隐在长按）
        mDeviceBadge.setText("🌐");
        boolean hwKeyboard = !ime.shouldShowSoftKeyboardKeys();
        mDeviceBadge.setTextColor(hwKeyboard ? COLOR_TEXT_MUTED : COLOR_ACCENT_BLUE);

        // 状态栏只显示状态：不显示编码/拼音提示词，高度锁死

        // 状态栏不再有底部候选行；只有当光标跟随候选窗没能显示（如无有效光标锚点、
        // 或用户关掉了跟随）时，才把候选行作为保底显示出来，避免“只能打不能选”。
        boolean popupShowing = ime.mCursorPopupActive
                && ime.mCursorPopup != null
                && ime.mCursorPopup.isShowing();
        // 只有正在编码时才需要保底候选行；上屏完成后候选（联想词）不再占据任务栏，
        // 保持状态栏高度恒定
        boolean fallbackRow = !popupShowing && !ime.mShowCandidateExpanded
                && ime.mComposing.length() > 0
                && !ime.mCurrentPageCandidates.isEmpty();
        mCandRow.setVisibility(fallbackRow ? VISIBLE : GONE);
        if (!fallbackRow) {
            return;
        }

        if (ime.mCurrentPageCandidates.isEmpty()) {
            mCandidateStrip.removeAllViews();
            mEmptyHint.setText("");
            mEmptyHint.setVisibility(GONE);
        } else {
            mEmptyHint.setVisibility(GONE);
            ime.populateCandidateStrip(mCandidateStrip, 16f);
        }

        mPrevBtn.setTextColor(ime.hasPrevPage() ? COLOR_ACCENT_BLUE : COLOR_FADED);
        mNextBtn.setTextColor(ime.hasNextPage() ? COLOR_ACCENT_BLUE : COLOR_FADED);
    }
}
