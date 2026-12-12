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

    private final SogouImeService ime;

    private int dp(float v) {
        return ImeTheme.dp(getContext(), v);
    }

    private float sp(float v) {
        return ImeTheme.sp(getContext(), v);
    }

    private final TextView mModeBadge;
    private final TextView mPunctBadge;
    private final TextView mDeviceBadge;
    private final TextView mFollowBadge;
    private final TextView mComposingPreview;
    private final TextView mTabBtn;
    private final TextView mClearBtn;
    private final TextView mSettingsBtn;
    private final TextView mSwitchImeBtn;

    private final View mMidLine;
    private final LinearLayout mCandRow;
    private final LinearLayout mCandidateStrip;
    private final TextView mEmptyHint;
    private final TextView mPrevBtn;
    private final TextView mNextBtn;
    private final TextView mExpandBtn;

    StatusCandidateBarView(SogouImeService ime, Context context) {
        super(context);
        this.ime = ime;
        setOrientation(VERTICAL);
        // 整栏不再铺满宽度的底色，改由 20% 宽度的状态条自身带底色，避免看起来“没变短”
        setBackgroundColor(Color.TRANSPARENT);

        // --- 状态栏（标签条宽度固定为系统窗口宽度的 20%，仅显示符号，不显示中文提示文字） ---
        DisplayMetrics statusDm = getResources().getDisplayMetrics();
        int statusBarWidthPx = Math.max(dp(STATUS_BAR_MIN_WIDTH_DP),
                Math.round(statusDm.widthPixels * STATUS_BAR_WIDTH_RATIO));

        // 整行：左侧 20% 宽标签条 + 紧随其后的提示词 + 右侧控制药丸
        // 提示词不再放在 20% 窄条内部（那样会被徽章挤出可视区，看起来“提示词没有了”）
        LinearLayout topRow = new LinearLayout(context);
        topRow.setOrientation(HORIZONTAL);
        topRow.setGravity(Gravity.CENTER_VERTICAL);

        LinearLayout statusRow = new LinearLayout(context);
        statusRow.setOrientation(HORIZONTAL);
        statusRow.setGravity(Gravity.CENTER_VERTICAL);
        statusRow.setPadding(dp(6), dp(3), dp(4), dp(3));

        mModeBadge = createPill(context, "中", COLOR_ACCENT_BLUE, Color.WHITE);
        mModeBadge.setOnClickListener(v -> ime.toggleChineseEnglishMode());
        statusRow.addView(mModeBadge, marginRight(dp(4)));

        mPunctBadge = createPill(context, "。", COLOR_PILL_BG, COLOR_TEXT_DARK);
        mPunctBadge.setOnClickListener(v -> ime.togglePunctuationMode());
        statusRow.addView(mPunctBadge, marginRight(dp(4)));

        mDeviceBadge = createPill(context, "⌨", COLOR_PILL_BG, COLOR_TEXT_DARK);
        mDeviceBadge.setOnClickListener(v -> ime.toggleKeyboardVisibilityMode());
        statusRow.addView(mDeviceBadge, marginRight(dp(4)));

        mFollowBadge = createPill(context, "◎", COLOR_PILL_BG, COLOR_TEXT_DARK);
        mFollowBadge.setOnClickListener(v -> ime.toggleFollowCursorMode());
        statusRow.addView(mFollowBadge, marginRight(dp(5)));

        HorizontalScrollView statusScroll = new HorizontalScrollView(context);
        statusScroll.setHorizontalScrollBarEnabled(false);
        statusScroll.setFillViewport(false);
        GradientDrawable statusBg = new GradientDrawable();
        statusBg.setColor(COLOR_BAR_BG);
        statusBg.setCornerRadius(dp(8));
        statusBg.setStroke(dp(1), COLOR_DIVIDER);
        statusScroll.setBackground(statusBg);
        statusScroll.addView(statusRow, new FrameLayout.LayoutParams(
                LayoutParams.WRAP_CONTENT, LayoutParams.MATCH_PARENT));
        topRow.addView(statusScroll, new LayoutParams(statusBarWidthPx, dp(STATUS_HEIGHT_DP)));

        // 标签后的提示词：编码 · 双拼解码拼音。宽度按内容走（不撑满整行），过长才省略
        mComposingPreview = new TextView(context);
        mComposingPreview.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f);
        mComposingPreview.setTextColor(COLOR_ACCENT_BLUE);
        mComposingPreview.setSingleLine(true);
        mComposingPreview.setEllipsize(TextUtils.TruncateAt.END);
        mComposingPreview.setGravity(Gravity.CENTER_VERTICAL);
        mComposingPreview.setMaxWidth(dp(170));
        LinearLayout.LayoutParams prevLp = new LayoutParams(
                LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT);
        prevLp.leftMargin = dp(6);
        prevLp.rightMargin = dp(6);
        topRow.addView(mComposingPreview, prevLp);

        mTabBtn = createPill(context, "↹", 0xFFE8F0FE, COLOR_ACCENT_BLUE);
        mTabBtn.setOnClickListener(v -> ime.handleTabCompletion());
        topRow.addView(mTabBtn, marginRight(dp(4)));

        mClearBtn = createPill(context, "✕", COLOR_PILL_BG, COLOR_TEXT_MUTED);
        mClearBtn.setOnClickListener(v -> ime.resetComposingState(true));
        topRow.addView(mClearBtn, marginRight(dp(4)));

        mSettingsBtn = createPill(context, "⚙", COLOR_PILL_BG, COLOR_TEXT_DARK);
        mSettingsBtn.setOnClickListener(v -> ime.openImeSettingsPage());
        topRow.addView(mSettingsBtn, marginRight(dp(4)));

        // 切换系统输入法入口（弹出系统输入法选择器）
        mSwitchImeBtn = createPill(context, "⇄", COLOR_PILL_BG, COLOR_ACCENT_BLUE);
        mSwitchImeBtn.setOnClickListener(v -> ime.showSystemImePicker());
        topRow.addView(mSwitchImeBtn);

        // 整行按内容收窄（wrap_content），只有标签条本身是 20% 宽，不会再把状态栏拉成整条
        addView(topRow, new LayoutParams(LayoutParams.WRAP_CONTENT, dp(STATUS_HEIGHT_DP)));

        // 分隔线跟随状态条宽度，保持“短状态栏”的视觉
        mMidLine = new View(context);
        mMidLine.setBackgroundColor(COLOR_DIVIDER);
        addView(mMidLine, new LayoutParams(statusBarWidthPx, 1));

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
        mPrevBtn.setOnClickListener(v -> ime.prevPage());
        mCandRow.addView(mPrevBtn);

        mNextBtn = createNavBtn(context, "=›");
        mNextBtn.setOnClickListener(v -> ime.nextPage());
        mCandRow.addView(mNextBtn);

        mExpandBtn = createNavBtn(context, "⌄");
        mExpandBtn.setOnClickListener(v -> {
            if (!ime.mAllCandidates.isEmpty() && ime.shouldShowSoftKeyboardKeys()) {
                ime.mShowCandidateExpanded = !ime.mShowCandidateExpanded;
                ime.refreshAllBars();
            }
        });
        mCandRow.addView(mExpandBtn);

        addView(mCandRow, new LayoutParams(LayoutParams.MATCH_PARENT, dp(CANDIDATE_HEIGHT_DP)));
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
        // 中英模式徽章（点击可直接切换）
        mModeBadge.setText(ime.mIsChineseMode ? "中" : "EN");
        GradientDrawable modeBg = (GradientDrawable) mModeBadge.getBackground();
        modeBg.setColor(ime.mIsChineseMode ? COLOR_ACCENT_BLUE : COLOR_ACCENT_GREEN);

        // 标点徽章
        mPunctBadge.setText(ime.mChinesePunctuation ? "。" : ".");
        mPunctBadge.setVisibility(ime.mIsChineseMode ? VISIBLE : GONE);

        // 设备状态徽章（仅符号）
        mDeviceBadge.setText(ime.shouldShowSoftKeyboardKeys() ? "⌨" : "⌨⊘");

        // 光标跟随开关徽章（仅符号）
        mFollowBadge.setText(ime.mFollowCursorEnabled ? "◎" : "▣");
        GradientDrawable followBg = (GradientDrawable) mFollowBadge.getBackground();
        followBg.setColor(ime.mFollowCursorEnabled ? 0xFFE8F0FE : COLOR_PILL_BG);
        mFollowBadge.setTextColor(ime.mFollowCursorEnabled ? COLOR_ACCENT_BLUE : COLOR_TEXT_DARK);

        // 编码与拼音实时预览
        String raw = ime.mComposing.toString();
        if (raw.isEmpty()) {
            mComposingPreview.setText("");
            mClearBtn.setVisibility(GONE);
        } else {
            if (ime.mIsChineseMode) {
                String decoded = ime.mEngine.formatPinyinPreview(raw);
                mComposingPreview.setText(raw + " · " + decoded);
            } else {
                mComposingPreview.setText(raw);
            }
            mClearBtn.setVisibility(VISIBLE);
        }

        Candidate def = ime.getDefaultPromptCandidate();
        mTabBtn.setVisibility(def != null ? VISIBLE : GONE);
        if (def != null) {
            mTabBtn.setText("↹");
        }

        // 仅当光标悬浮窗确已展示时才折叠底部候选行；否则保持底部候选行可见作为保底
        boolean hideBottomCandRow = ime.mCursorPopupActive
                && ime.mCursorPopup != null
                && ime.mCursorPopup.isShowing()
                && !ime.mShowCandidateExpanded;
        mMidLine.setVisibility(hideBottomCandRow ? GONE : VISIBLE);
        mCandRow.setVisibility(hideBottomCandRow ? GONE : VISIBLE);
        if (hideBottomCandRow) {
            return;
        }

        // 候选词填充（状态栏不再显示任何中文提示文案）
        if (ime.mCurrentPageCandidates.isEmpty()) {
            mCandidateStrip.removeAllViews();
            mEmptyHint.setText("");
            mEmptyHint.setVisibility(GONE);
        } else {
            mEmptyHint.setVisibility(GONE);
            ime.populateCandidateStrip(mCandidateStrip, 16f);
        }

        mPrevBtn.setTextColor(ime.hasPrevPage() ? COLOR_ACCENT_BLUE : 0xFFB0BAC8);
        mNextBtn.setTextColor(ime.hasNextPage() ? COLOR_ACCENT_BLUE : 0xFFB0BAC8);
        mExpandBtn.setVisibility(ime.shouldShowSoftKeyboardKeys() && !ime.mAllCandidates.isEmpty() ? VISIBLE : GONE);
        mExpandBtn.setText(ime.mShowCandidateExpanded ? "⌃" : "⌄");
    }
}
