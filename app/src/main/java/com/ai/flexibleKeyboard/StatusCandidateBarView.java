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

    private final TextView mKbBadge;
    private final TextView mComposeBadge;
    private final TextView mModeBadge;
    private final TextView mPunctBadge;
    private final TextView mEmojiBadge;
    private final TextView mDeviceBadge;

    private final LinearLayout mCandRow;
    private final LinearLayout mCandidateStrip;
    private final TextView mEmptyHint;
    private final TextView mPrevBtn;
    private final TextView mNextBtn;

    StatusCandidateBarView(SogouImeService ime, Context context) {
        super(context);
        this.ime = ime;
        setOrientation(VERTICAL);
        // 整栏不再铺满宽度的底色，改由 20% 宽度的状态条自身带底色，避免看起来“没变短”
        setBackgroundColor(Color.TRANSPARENT);

        // --- 状态栏：只保留状态本身（中 / 。 / ⌨），整行靠右对齐 ---
        LinearLayout topRow = new LinearLayout(context);
        topRow.setOrientation(HORIZONTAL);
        topRow.setGravity(Gravity.CENTER_VERTICAL | Gravity.END);
        topRow.setPadding(0, 0, dp(2), 0);

        // 虚拟键盘状态徽章（软键盘 / 蓝牙键盘），点一下切换软键盘显隐
        mKbBadge = createPill(context, "软键盘", COLOR_PILL_BG, COLOR_ACCENT_GREEN);
        mKbBadge.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
        mKbBadge.setOnClickListener(v -> ime.toggleKeyboardVisibilityMode());
        mKbBadge.setOnLongClickListener(v -> {
            ime.openImeSettingsPage();
            return true;
        });
        topRow.addView(mKbBadge, marginRight(dp(4)));

        // 当前声母/韵母状态（输入过程中实时更新，无输入时隐藏）
        mComposeBadge = createPill(context, "", COLOR_PILL_BG, COLOR_ACCENT_BLUE);
        mComposeBadge.setVisibility(GONE);
        mComposeBadge.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f);
        mComposeBadge.setMaxWidth(dp(190));
        mComposeBadge.setSingleLine(true);
        topRow.addView(mComposeBadge, marginRight(dp(4)));

        mModeBadge = createPill(context, "中", COLOR_ACCENT_BLUE, Color.WHITE);
        mModeBadge.setOnClickListener(v -> ime.toggleChineseEnglishMode());
        // 长按中/英 = 打开设置页
        mModeBadge.setOnLongClickListener(v -> {
            ime.openImeSettingsPage();
            return true;
        });
        topRow.addView(mModeBadge, marginRight(dp(4)));

        mPunctBadge = createPill(context, "。", COLOR_PILL_BG, COLOR_TEXT_DARK);
        mPunctBadge.setOnClickListener(v -> ime.togglePunctuationWithHint());
        topRow.addView(mPunctBadge, marginRight(dp(4)));

        // 表情入口（状态栏常驻，蓝牙键盘模式下也能打开表情窗）
        mEmojiBadge = createPill(context, "😀", COLOR_PILL_BG, COLOR_TEXT_DARK);
        mEmojiBadge.setOnClickListener(v -> ime.showEmojiPicker());
        topRow.addView(mEmojiBadge, marginRight(dp(4)));

        // ⌨ = 切换系统输入法（长按 = 软键盘显隐，供蓝牙键盘用户临时呼出）
        mDeviceBadge = createPill(context, "⌨", COLOR_PILL_BG, COLOR_ACCENT_BLUE);
        mDeviceBadge.setOnClickListener(v -> ime.showSystemImePicker());
        mDeviceBadge.setOnLongClickListener(v -> {
            ime.toggleKeyboardVisibilityMode();
            return true;
        });
        topRow.addView(mDeviceBadge);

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
        // 虚拟键盘状态：软键盘显示中 / 已收起到蓝牙键盘
        boolean softKeys = ime.shouldShowSoftKeyboardKeys();
        if (softKeys) {
            mKbBadge.setText("软键盘");
            mKbBadge.setTextColor(COLOR_ACCENT_GREEN);
        } else {
            mKbBadge.setText(ime.mHardwareKeyboardActive ? "蓝牙键盘" : "软键盘收");
            mKbBadge.setTextColor(COLOR_TEXT_MUTED);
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

        // 标点徽章
        mPunctBadge.setText(ime.mChinesePunctuation ? "。" : ".");
        // 英文模式也常驻显示（英文固定半角），让用户始终能看到当前标点状态
        mPunctBadge.setVisibility(VISIBLE);
        mPunctBadge.setTextColor(ime.mIsChineseMode ? COLOR_TEXT_DARK : COLOR_TEXT_MUTED);

        // ⌨ 徽章：统一切换系统输入法（软键盘显隐移到长按），不再兼作设备状态显示
        mDeviceBadge.setText("⌨");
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

        mPrevBtn.setTextColor(ime.hasPrevPage() ? COLOR_ACCENT_BLUE : 0xFFB0BAC8);
        mNextBtn.setTextColor(ime.hasNextPage() ? COLOR_ACCENT_BLUE : 0xFFB0BAC8);
    }
}
