package com.ai.flexibleKeyboard;

import static com.ai.flexibleKeyboard.ImeTheme.*;

import android.content.Context;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.widget.GridLayout;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

/**
 * 表情选择窗口（独立 PopupWindow，交互仿 Windows Win+.）：
 * 分类页签 + 网格，点一下插入一个，窗口保持打开可连续插入，点 ✕ 或空白处关闭。
 */
final class EmojiPickerView extends LinearLayout {

    private final FlexibleKeyboardInputMethodService ime;

    private int dp(float v) {
        return ImeTheme.dp(getContext(), v);
    }

    /** 分类：名称 + 内容（每格一个字符/表情）；标点单独走键盘上的「。」键，不进表情窗 */
    private static final String[] TAB_NAMES = {"表情", "手势", "符号"};
    private static final String[][] TAB_ITEMS = {
            {
                    "😀", "😁", "😂", "🤣", "😃", "😄", "😅", "😆",
                    "😉", "😊", "😋", "😎", "😍", "😘", "🥰", "😗",
                    "🙂", "🤗", "🤔", "😐", "😑", "😶", "🙄", "😏",
                    "😣", "😥", "😮", "🤐", "😯", "😪", "😫", "🥱",
                    "😴", "😌", "😛", "😜", "😝", "🤤", "😒", "😓",
                    "😔", "😕", "🙃", "🤑", "😲", "🙁", "😖", "😞",
                    "😟", "😤", "😢", "😭", "😦", "😧", "😨", "😩",
                    "🤯", "😬", "😰", "😱", "🥵", "🥶", "😳", "🤪",
                    "😵", "🤨", "🤫", "😷", "🤒", "🤕", "🤢", "🤮",
                    "🥳", "😈", "🤡", "👻", "💀", "👽", "🤖", "🎃"
            },
            {
                    "👍", "👎", "👌", "✌", "🤞", "🤟", "🤘", "🤙",
                    "👈", "👉", "👆", "👇", "☝", "✋", "🤚", "🖐",
                    "🖖", "👋", "🤝", "🙏", "💪", "👏", "🙌", "👐",
                    "🤲", "🫶", "❤", "🧡", "💛", "💚", "💙", "💜",
                    "🖤", "🤍", "💔", "💕", "💞", "💓", "💗", "💖",
                    "💘", "💝", "💟", "✨", "🔥", "🎉", "🎊", "🌟",
                    "⭐", "💫", "💥", "💦", "💨", "🌈", "☀", "🌙",
                    "🌸", "🌹", "🌺", "🍀", "🍁", "🌻", "🌷", "🌴"
            },
            {
                    "🍺", "☕", "🍵", "🥤", "🍶", "🍔", "🍟", "🍕",
                    "🍜", "🍚", "🍣", "🍰", "🍦", "🍎", "🍌", "🍇",
                    "⚽", "🏀", "🏈", "🎾", "🎮", "🎧", "🎁", "📱",
                    "💻", "⌨", "🖥", "📷", "💰", "💳", "📈", "✅",
                    "❌", "⚠", "❗", "❓", "💡", "🔔", "🔒", "🔑",
                    "🚗", "🚕", "🚌", "🚀", "✈", "🚲", "🏠", "🏢",
                    "🌍", "🗺", "📌", "📎", "✏", "📝", "📚", "🕐",
                    "⏰", "🎵", "🎶", "🎬", "🎤", "🏆", "🥇", "🎯"
            }
    };

    private final GridLayout mGrid;
    private final LinearLayout mTabRow;
    private final ScrollView mScroll;
    private int mTabIndex = 0;
    /** 键盘方向键选中的格子下标（-1 表示无选中） */
    private int mSel = 0;
    private final java.util.List<TextView> mCells = new java.util.ArrayList<>();

    /** 每格边长（dp） */
    private static final int CELL_DP = 38;
    /** 网格最多露出几行，超出滚动（整窗按内容大小显示，不再铺满屏幕） */
    private static final int MAX_VISIBLE_ROWS = 5;
    private static final int COLS = 8;
    private final int mCell;

    EmojiPickerView(FlexibleKeyboardInputMethodService ime, Context ctx) {
        super(ctx);
        this.ime = ime;
        mCell = dp(CELL_DP);
        setOrientation(VERTICAL);
        setPadding(dp(10), dp(8), dp(10), dp(10));

        GradientDrawable bg = new GradientDrawable();
        bg.setColor(COLOR_CARD_BG);
        bg.setCornerRadius(dp(12));
        bg.setStroke(dp(1), COLOR_FIELD_STROKE);
        setBackground(bg);

        // 标题行
        LinearLayout titleRow = new LinearLayout(ctx);
        titleRow.setOrientation(HORIZONTAL);
        titleRow.setGravity(Gravity.CENTER_VERTICAL);

        TextView title = new TextView(ctx);
        title.setText("表情");
        title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        title.setTextColor(COLOR_TEXT_DARK);
        titleRow.addView(title, new LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f));

        TextView close = new TextView(ctx);
        close.setText("✕");
        close.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f);
        close.setTypeface(Typeface.DEFAULT_BOLD);
        close.setTextColor(COLOR_TEXT_MUTED);
        close.setGravity(Gravity.CENTER);
        close.setPadding(dp(8), dp(2), dp(8), dp(2));
        close.setMinWidth(dp(32));
        close.setOnClickListener(v -> ime.dismissEmojiPicker());
        titleRow.addView(close);
        addView(titleRow, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));

        // 分类页签
        HorizontalScrollView tabScroll = new HorizontalScrollView(ctx);
        tabScroll.setHorizontalScrollBarEnabled(false);
        mTabRow = new LinearLayout(ctx);
        mTabRow.setOrientation(HORIZONTAL);
        mTabRow.setPadding(0, dp(6), 0, dp(6));
        tabScroll.addView(mTabRow, new LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT));
        for (int i = 0; i < TAB_NAMES.length; i++) {
            final int idx = i;
            TextView chip = new TextView(ctx);
            chip.setText(TAB_NAMES[i]);
            chip.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
            chip.setGravity(Gravity.CENTER);
            chip.setPadding(dp(12), dp(4), dp(12), dp(4));
            chip.setOnClickListener(v -> {
                mTabIndex = idx;
                mSel = 0;
                renderTab();
            });
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT);
            lp.rightMargin = dp(6);
            mTabRow.addView(chip, lp);
        }
        addView(tabScroll, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));

        // 表情网格
        ScrollView scroll = new ScrollView(ctx);
        scroll.setVerticalScrollBarEnabled(true);
        mScroll = scroll;
        mGrid = new GridLayout(ctx);
        mGrid.setColumnCount(COLS);
        // 注意：绝不能 setRowCount(0)，否则 GridLayout 校验 rowSpec 时抛
        // IllegalArgumentException: row span mustn't exceed the row count（点表情必崩）
        // 行数交给自动排布，不显式指定。
        scroll.addView(mGrid, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));
        addView(scroll, new LayoutParams(LayoutParams.MATCH_PARENT, mCell * MAX_VISIBLE_ROWS));

        renderTab();
    }

    /** 当前页签网格实际需要的高度（行数 × 格高，最多露 MAX_VISIBLE_ROWS 行） */
    private int gridHeightPx() {
        int rows = (TAB_ITEMS[mTabIndex].length + COLS - 1) / COLS;
        return Math.min(rows, MAX_VISIBLE_ROWS) * mCell;
    }

    /** 整窗按内容计算宽度：8 列 + 左右内边距 */
    int contentWidthPx() {
        return getPaddingLeft() + getPaddingRight() + COLS * mCell;
    }

    /** 整窗按内容计算高度：标题行 + 页签 + 网格 + 上下内边距 */
    int contentHeightPx() {
        // 直接量一遍真实布局，避免「常量估算」漏掉页签 padding / 字高，导致最后一格被裁一半
        try {
            int w = contentWidthPx();
            measure(MeasureSpec.makeMeasureSpec(w, MeasureSpec.EXACTLY),
                    MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED));
            int measured = getMeasuredHeight();
            if (measured > 0) {
                return measured;
            }
        } catch (RuntimeException ignored) {
        }
        return getPaddingTop() + getPaddingBottom()
                + dp(26)   // 标题行
                + dp(40)   // 页签行（含上下各 6dp 内边距）
                + gridHeightPx();
    }

    private void renderTab() {
        // 页签高亮
        for (int i = 0; i < mTabRow.getChildCount(); i++) {
            TextView chip = (TextView) mTabRow.getChildAt(i);
            boolean on = (i == mTabIndex);
            GradientDrawable gd = new GradientDrawable();
            gd.setColor(on ? COLOR_ACCENT_BLUE : COLOR_CHIP_BG);
            gd.setCornerRadius(dp(10));
            chip.setBackground(gd);
            chip.setTextColor(on ? COLOR_ON_ACCENT : COLOR_TEXT_DARK);
            chip.setTypeface(on ? Typeface.DEFAULT_BOLD : Typeface.DEFAULT);
        }

        mGrid.removeAllViews();
        mCells.clear();
        String[] items = TAB_ITEMS[mTabIndex];
        int cell = mCell;
        // 网格高度跟随当前页签的实际行数（超出最多 5 行后滚动），整窗不再固定占满一屏
        LayoutParams gridScrollLp = (LayoutParams) mScroll.getLayoutParams();
        if (gridScrollLp != null) {
            gridScrollLp.height = gridHeightPx();
            mScroll.setLayoutParams(gridScrollLp);
        }
        for (int i = 0; i < items.length; i++) {
            final String s = items[i];
            final int idx = i;
            TextView tv = new TextView(getContext());
            tv.setText(s);
            tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 21f);
            tv.setGravity(Gravity.CENTER);
            tv.setClickable(true);
            tv.setOnClickListener(v -> {
                mSel = idx;
                applySelection();
                ime.commitEmoji(s);
            });
            GridLayout.LayoutParams lp = new GridLayout.LayoutParams();
            lp.width = cell;
            lp.height = cell;
            mGrid.addView(tv, lp);
            mCells.add(tv);
        }
        if (mSel >= mCells.size()) {
            mSel = Math.max(0, mCells.size() - 1);
        }
        applySelection();
    }

    /** 方向键选择：dCol / dRow 分别为左右、上下位移（原格下标 + 位移） */
    void moveSelection(int dCol, int dRow) {
        int n = mCells.size();
        if (n == 0) {
            return;
        }
        int rows = (n + COLS - 1) / COLS;
        int cur = Math.max(0, Math.min(mSel, n - 1));
        int row = cur / COLS;
        int col = cur % COLS;

        if (dCol != 0) {
            int flat = cur + dCol;
            if (flat < 0) {
                flat = 0;
            }
            if (flat > n - 1) {
                flat = n - 1;
            }
            mSel = flat;
        }
        if (dRow != 0) {
            row += dRow;
            if (row < 0) {
                row = rows - 1;          // 顶行再往上 → 跳到最后一行
            } else if (row >= rows) {
                row = 0;                 // 末行再往下 → 回到第一行
            }
            int idx = row * COLS + col;
            if (idx > n - 1) {
                idx = n - 1;
            }
            mSel = idx;
        }
        applySelection();
        scrollToSelection();
    }

    /** 当前页签循环切换到下一个 */
    void nextTab() {
        mTabIndex = (mTabIndex + 1) % TAB_NAMES.length;
        mSel = 0;
        renderTab();
    }

    /** 上屏方向键选中的那一格 */
    void commitSelected() {
        if (mSel < 0 || mSel >= mCells.size()) {
            return;
        }
        ime.commitEmoji(TAB_ITEMS[mTabIndex][mSel]);
    }

    private void applySelection() {
        for (int i = 0; i < mCells.size(); i++) {
            TextView tv = mCells.get(i);
            GradientDrawable gd = new GradientDrawable();
            gd.setCornerRadius(dp(6));
            gd.setColor(i == mSel ? COLOR_ACCENT_BLUE : Color.TRANSPARENT);
            tv.setBackground(gd);
        }
    }

    private void scrollToSelection() {
        if (mSel < 0 || mSel >= mCells.size()) {
            return;
        }
        final View target = mCells.get(mSel);
        target.post(() -> {
            int h = mScroll.getHeight();
            int top = target.getTop();
            int bottom = top + target.getHeight();
            int sy = mScroll.getScrollY();
            if (top < sy) {
                mScroll.scrollTo(0, top);
            } else if (bottom > sy + h) {
                mScroll.scrollTo(0, bottom - h);
            }
        });
    }
}