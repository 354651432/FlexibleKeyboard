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

final class CursorCandidatePopupView extends LinearLayout {

    private final SogouImeService ime;

    private int dp(float v) {
        return ImeTheme.dp(getContext(), v);
    }

    private float sp(float v) {
        return ImeTheme.sp(getContext(), v);
    }

    private final TextView mModeTag;
    private final TextView mCodePreview;
    private final TextView mTabChip;
    private final LinearLayout mCandidateStrip;
    private final TextView mPrevBtn;
    private final TextView mNextBtn;

    CursorCandidatePopupView(SogouImeService ime, Context context) {
        super(context);
        this.ime = ime;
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
        mTabChip.setOnClickListener(v -> ime.handleTabCompletion());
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
        mPrevBtn.setOnClickListener(v -> ime.prevPage());
        candRow.addView(mPrevBtn);

        mNextBtn = new TextView(context);
        mNextBtn.setText("=›");
        mNextBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        mNextBtn.setTypeface(Typeface.DEFAULT_BOLD);
        mNextBtn.setPadding(dp(5), dp(3), dp(5), dp(3));
        mNextBtn.setOnClickListener(v -> ime.nextPage());
        candRow.addView(mNextBtn);

        addView(candRow, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));
    }

    void refresh() {
        mModeTag.setText(ime.mIsChineseMode ? "双拼" : "EN");
        ((GradientDrawable) mModeTag.getBackground())
                .setColor(ime.mIsChineseMode ? COLOR_ACCENT_BLUE : COLOR_ACCENT_GREEN);

        String raw = ime.mComposing.toString();
        if (raw.isEmpty()) {
            mCodePreview.setText("联想词");
        } else if (ime.mIsChineseMode) {
            mCodePreview.setText(raw + " · " + ime.mEngine.formatPinyinPreview(raw));
        } else {
            mCodePreview.setText(raw);
        }

        Candidate def = ime.getDefaultPromptCandidate();
        if (def != null) {
            mTabChip.setVisibility(VISIBLE);
            mTabChip.setText("Tab ↹ " + def.text);
        } else {
            mTabChip.setVisibility(GONE);
        }

        ime.populateCandidateStrip(mCandidateStrip, 15.5f);
        mPrevBtn.setTextColor(ime.hasPrevPage() ? COLOR_ACCENT_BLUE : 0xFFB0BAC8);
        mNextBtn.setTextColor(ime.hasNextPage() ? COLOR_ACCENT_BLUE : 0xFFB0BAC8);
    }
}
