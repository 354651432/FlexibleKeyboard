package com.ai.flexibleKeyboard;

import static com.ai.flexibleKeyboard.ImeTheme.*;

import android.content.Context;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.text.SpannableString;
import android.text.Spanned;
import android.text.TextUtils;
import android.text.style.ForegroundColorSpan;
import android.text.style.RelativeSizeSpan;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.List;

/**
 * 提示词窗口：同一个 View 负责两种形态
 * <ul>
 *   <li>bar（默认）：标签 + 编码 + Tab 补全提示 + 一行横向候选；</li>
 *   <li>tab（↓ / Ctrl+N 展开）：同一个卡片里把候选铺成多行网格，↑↓ 换行、←→ 换列。</li>
 * </ul>
 * 选中项回到第一列时再按 ↑ / Ctrl+P 收回到 bar。
 */
final class CursorCandidatePopupView extends LinearLayout {

    private final FlexibleKeyboardInputMethodService ime;

    private int dp(float v) {
        return ImeTheme.dp(getContext(), v);
    }

    private final TextView mModeTag;
    private final TextView mCodePreview;
    private final TextView mTabChip;
    private final LinearLayout mBody;

    /** tab 形态下被选中的格子（下标对应 mAllCandidates） */
    private final List<TextView> mCells = new ArrayList<>();
    /** bar 形态下的横向候选条（用于实测宽度） */
    private LinearLayout mStrip;
    private TextView mPrevBtn;
    private TextView mNextBtn;
    private HorizontalScrollView mBarScroll;

    CursorCandidatePopupView(FlexibleKeyboardInputMethodService ime, Context context) {
        super(context);
        this.ime = ime;
        setOrientation(VERTICAL);
        setPadding(dp(8), dp(6), dp(8), dp(6));

        GradientDrawable cardBg = new GradientDrawable();
        cardBg.setColor(COLOR_CARD_BG);
        cardBg.setCornerRadius(dp(10));
        cardBg.setStroke(dp(1), COLOR_FIELD_STROKE);
        setBackground(cardBg);

        // 上行：模式 + 编码 + Tab 默认补全提示
        LinearLayout headerRow = new LinearLayout(context);
        headerRow.setOrientation(HORIZONTAL);
        headerRow.setGravity(Gravity.CENTER_VERTICAL);

        mModeTag = new TextView(context);
        mModeTag.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f);
        mModeTag.setTypeface(Typeface.DEFAULT_BOLD);
        mModeTag.setTextColor(COLOR_ON_ACCENT);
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
        mCodePreview.setEllipsize(TextUtils.TruncateAt.END);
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
        tabBg.setColor(COLOR_PILL_ACCENT_BG);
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

        // 主体：bar（横向一行）或 tab（多行网格）都由它承载，切换形态时只重建它的内容
        mBody = new LinearLayout(context);
        mBody.setOrientation(VERTICAL);
        addView(mBody, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));
    }

    /** 按内容实测所需的宽度（bar 用候选实际字数；tab 用 90% 屏宽） */
    int contentWidthPx() {
        int unspecified = MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED);
        mModeTag.measure(unspecified, unspecified);
        mCodePreview.measure(unspecified, unspecified);
        mTabChip.measure(unspecified, unspecified);

        int headerW = mModeTag.getMeasuredWidth() + dp(6)
                + mCodePreview.getMeasuredWidth()
                + (mTabChip.getVisibility() == VISIBLE ? dp(6) + mTabChip.getMeasuredWidth() : 0);

        int bodyW;
        if (mStrip != null) {
            mStrip.measure(unspecified, unspecified);
            bodyW = mStrip.getMeasuredWidth();
            if (mPrevBtn != null) {
                bodyW += mPrevBtn.getMeasuredWidth();
            }
            if (mNextBtn != null) {
                bodyW += mNextBtn.getMeasuredWidth();
            }
        } else {
            // tab 形态没有横向滚动条：按网格实际内容量宽，别硬拉到 90% 屏宽
            mBody.measure(unspecified, unspecified);
            bodyW = mBody.getMeasuredWidth();
        }
        if (bodyW <= 0) {
            bodyW = dp(120);
        }
        return Math.max(dp(120), Math.max(headerW, bodyW) + getPaddingLeft() + getPaddingRight());
    }

    void refresh() {
        mModeTag.setText(!ime.mIsChineseMode ? "EN" : (ime.mFullPinyin ? "全拼" : "双拼"));
        ((GradientDrawable) mModeTag.getBackground())
                .setColor(ime.mIsChineseMode ? COLOR_ACCENT_BLUE : COLOR_ACCENT_GREEN);

        String raw = ime.mComposing.toString();
        if (raw.isEmpty()) {
            mCodePreview.setText("联想词");
        } else if (ime.mIsChineseMode) {
            // 中文（全拼/双拼）都在编码后面跟一段可读拼音提示，双拼按声韵键解码，全拼按音节切分
            String preview = ime.mEngine.formatPinyinPreview(raw);
            mCodePreview.setText(preview.isEmpty() || preview.equalsIgnoreCase(raw)
                    ? raw : raw + " · " + preview);
        } else {
            mCodePreview.setText(raw);
        }

        Candidate def = ime.getCursorCandidate();
        if (def != null && !raw.isEmpty() && def.text != null && def.text.equalsIgnoreCase(raw)) {
            // 光标停在「原串回显」上时，Tab 提示显示真正会被补全的词
            def = ime.pickCompletionCandidate();
        }
        if (def != null) {
            mTabChip.setVisibility(VISIBLE);
            mTabChip.setText("Tab ↹ " + def.text);
        } else {
            mTabChip.setVisibility(GONE);
        }

        mCells.clear();
        mBody.removeAllViews();
        mStrip = null;
        mPrevBtn = null;
        mNextBtn = null;
        if (ime.mShowCandidateExpanded) {
            buildTabBody();
        } else {
            buildBarBody();
        }
    }

    // ------------------------------------------------------------------ bar

    private void buildBarBody() {
        LinearLayout candRow = new LinearLayout(getContext());
        candRow.setOrientation(HORIZONTAL);
        candRow.setGravity(Gravity.CENTER_VERTICAL);

        HorizontalScrollView hScroll = new HorizontalScrollView(getContext());
        hScroll.setHorizontalScrollBarEnabled(false);
        mBarScroll = hScroll;
        mStrip = new LinearLayout(getContext());
        mStrip.setOrientation(HORIZONTAL);
        mStrip.setGravity(Gravity.CENTER_VERTICAL);
        hScroll.addView(mStrip, new FrameLayout.LayoutParams(
                LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT));
        candRow.addView(hScroll, new LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f));

        mPrevBtn = new TextView(getContext());
        mPrevBtn.setText("‹-");
        mPrevBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        mPrevBtn.setTypeface(Typeface.DEFAULT_BOLD);
        mPrevBtn.setPadding(dp(5), dp(3), dp(5), dp(3));
        mPrevBtn.setOnClickListener(v -> ime.prevPage());
        candRow.addView(mPrevBtn);

        mNextBtn = new TextView(getContext());
        mNextBtn.setText("=›");
        mNextBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        mNextBtn.setTypeface(Typeface.DEFAULT_BOLD);
        mNextBtn.setPadding(dp(5), dp(3), dp(5), dp(3));
        mNextBtn.setOnClickListener(v -> ime.nextPage());
        candRow.addView(mNextBtn);

        mBody.addView(candRow, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));

        // bar 与 tab 用同一套格子（makeCell），字体/内边距/高亮完全一致，
        // 否则两种形态看起来像两个控件、“大小不一样”
        mStrip.removeAllViews();
        int barSel = Math.max(0, ime.mBarSel);
        for (int i = 0; i < ime.mCurrentPageCandidates.size(); i++) {
            Candidate c = ime.mCurrentPageCandidates.get(i);
            TextView cell = makeCell(c, (i + 1) + ".", i == barSel, true);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT);
            lp.rightMargin = dp(2);
            mStrip.addView(cell, lp);
        }
        mPrevBtn.setTextColor(ime.hasPrevPage() ? COLOR_ACCENT_BLUE : COLOR_FADED);
        mNextBtn.setTextColor(ime.hasNextPage() ? COLOR_ACCENT_BLUE : COLOR_FADED);

        // ←→ 挪动高亮时把选中的候选滚进可视区
        final int sel = Math.max(0, ime.mBarSel);
        final HorizontalScrollView scroll = hScroll;
        scroll.post(() -> {
            if (sel >= mStrip.getChildCount()) {
                return;
            }
            View child = mStrip.getChildAt(sel);
            int left = child.getLeft() - dp(4);
            scroll.smoothScrollTo(Math.max(0, left), 0);
        });
    }

    // 候选字号的唯一定义：bar 与 tab 都由 makeCell 建格子，字体/内边距/高亮完全一致，
    // 否则两种形态看起来像两个控件、大小也对不上
    private static final float CAND_TEXT_SP = 15.5f;

    /** bar 与 tab 共用的候选格子；showNumber=false 时序号占位但透明（保证各列对齐） */
    private TextView makeCell(Candidate c, String numPrefix, boolean selected, boolean showNumber) {
        TextView cell = new TextView(getContext());
        if (numPrefix != null && !numPrefix.isEmpty()) {
            SpannableString ss = new SpannableString(numPrefix + c.text);
            int prefixColor;
            if (!showNumber) {
                prefixColor = Color.TRANSPARENT;
            } else {
                prefixColor = selected ? COLOR_SEL_TEXT : COLOR_TEXT_MUTED;
            }
            ss.setSpan(new ForegroundColorSpan(prefixColor),
                    0, numPrefix.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            ss.setSpan(new RelativeSizeSpan(0.8f),
                    0, numPrefix.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            cell.setText(ss);
        } else {
            cell.setText(c.text);
        }
        cell.setTextSize(TypedValue.COMPLEX_UNIT_SP, CAND_TEXT_SP);
        cell.setSingleLine(true);
        cell.setEllipsize(TextUtils.TruncateAt.END);
        cell.setTextColor(selected ? COLOR_SEL_TEXT : COLOR_TEXT_DARK);
        cell.setTypeface(selected ? Typeface.DEFAULT_BOLD : Typeface.DEFAULT);
        // 左对齐：序号占位后所有行的词都从同一条竖线开始，网格才对得齐
        cell.setGravity(Gravity.CENTER_VERTICAL | Gravity.START);
        cell.setPadding(dp(7), dp(4), dp(7), dp(4));
        GradientDrawable gd = new GradientDrawable();
        gd.setColor(selected ? COLOR_PILL_ACCENT_BG : Color.TRANSPARENT);
        gd.setCornerRadius(dp(6));
        cell.setBackground(gd);
        cell.setOnClickListener(v -> ime.selectCandidate(c));
        return cell;
    }

    // ------------------------------------------------------------------ tab

    private void buildTabBody() {
        int cols = FlexibleKeyboardInputMethodService.EXPANDED_COLS;
        int count = ime.expandedVisibleCount();
        int sel = Math.max(0, ime.mExpandedSel);
        int selRow = sel / cols;
        LinearLayout row = null;
        for (int i = 0; i < count; i++) {
            if (i % cols == 0) {
                row = new LinearLayout(getContext());
                row.setOrientation(HORIZONTAL);
                LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(
                        LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT);
                if (i > 0) {
                    rlp.topMargin = dp(2);
                }
                mBody.addView(row, rlp);
            }
            final Candidate c = ime.mAllCandidates.get(i);
            final boolean selected = (i == sel);
            int rowIndex = i / cols;
            // 序号始终占位（非当前行用透明色），这样每列都能上下对齐
            boolean showNumber = (rowIndex == selRow);

            // 序号格式必须与 bar 完全一致（"1." 不带空格），否则 tab 每格都多一个空格宽度，
            // 9 列叠加后整块网格就比 bar 明显更宽
            TextView cell = makeCell(c, (i % cols + 1) + ".", selected, showNumber);
            LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(
                    LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT);
            clp.leftMargin = (i % cols == 0) ? 0 : dp(2);
            row.addView(cell, clp);
            mCells.add(cell);
        }

        // 按列统一宽度：同一列取该列最宽的格子，既保证上下对齐，又不会让整块网格
        // 比 bar 形态（自然宽度）更宽 —— 之前用「所有格子最宽值」会把每格都撑到最长词那么宽
        int[] colW = new int[Math.max(1, cols)];
        int cellH = 0;
        int unspecified = MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED);
        for (int i = 0; i < mCells.size(); i++) {
            TextView cell = mCells.get(i);
            cell.measure(unspecified, unspecified);
            int col = i % cols;
            if (col < colW.length) {
                colW[col] = Math.max(colW[col], cell.getMeasuredWidth());
            }
            cellH = Math.max(cellH, cell.getMeasuredHeight());
        }
        for (int i = 0; i < mCells.size(); i++) {
            LinearLayout.LayoutParams lp = (LinearLayout.LayoutParams) mCells.get(i).getLayoutParams();
            int col = i % cols;
            lp.width = (col < colW.length) ? colW[col] : LayoutParams.WRAP_CONTENT;
            lp.height = cellH;
            mCells.get(i).setLayoutParams(lp);
        }
    }
}