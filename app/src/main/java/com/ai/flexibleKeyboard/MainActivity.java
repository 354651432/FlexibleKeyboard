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

/** 桌面入口：启用/切换输入法、输入测试区、双拼键位说明 */
public class MainActivity extends Activity {
    private TextView mStatusText;
    private EditText mTestInput;
    private TextView mDictStatusText;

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
        title.setText("FlexibleKeyboard");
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

        // 词库卡片：内置词库说明 + 搜狗细胞词库导入
        LinearLayout dictCard = createCard();
        dictCard.addView(createSectionTitle("词库（文件驱动，非内嵌代码）"));

        TextView dictInfo = new TextView(this);
        dictInfo.setText("内置：res/raw/zh_dict.gz（单字+词）、en_dict.gz、next_suggest.gz\n"
                + "可导入：搜狗 .scel 细胞词库，或 Sougou_dict_spider 爬虫输出的合并 txt（每行 'ni'hao 你好）\n"
                + "词条来源见工程根目录 DICTIONARY.md，任何词库都可由脚本重新生成");
        dictInfo.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
        dictInfo.setTextColor(COLOR_TEXT_MUTED);
        dictInfo.setPadding(0, actDp(4), 0, actDp(8));
        dictCard.addView(dictInfo);

        mDictStatusText = new TextView(this);
        mDictStatusText.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f);
        mDictStatusText.setPadding(actDp(10), actDp(8), actDp(10), actDp(8));
        GradientDrawable dsBg = new GradientDrawable();
        dsBg.setColor(0xFFEAF6EE);
        dsBg.setCornerRadius(actDp(8));
        mDictStatusText.setBackground(dsBg);
        dictCard.addView(mDictStatusText);

        LinearLayout dictBtnRow = new LinearLayout(this);
        dictBtnRow.setOrientation(LinearLayout.HORIZONTAL);
        dictBtnRow.setPadding(0, actDp(10), 0, 0);

        Button importBtn = createActionButton("导入词库 (.scel / .txt)", 0xFF334155, Color.WHITE);
        importBtn.setOnClickListener(v -> pickScelFile());
        LinearLayout.LayoutParams ibLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        ibLp.rightMargin = actDp(8);
        dictBtnRow.addView(importBtn, ibLp);

        Button clearDictBtn = createActionButton("清空导入词库", 0xFFE2E8F0, COLOR_TEXT_DARK);
        clearDictBtn.setOnClickListener(v -> {
            ScelImporter.clearUserDict(this);
            refreshDictStatus("已清空导入词库，重启输入法后生效");
        });
        dictBtnRow.addView(clearDictBtn, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        dictCard.addView(dictBtnRow);

        root.addView(dictCard, cardLayoutParams());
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
                ? "已导入搜狗词库 " + n + " 条（存放于应用私有目录，不上传、不随包分发）"
                : "尚未导入外部词库：可导入任意 .scel 细胞词库，或 Sougou_dict_spider 爬虫合并出的 txt";
        mDictStatusText.setText(extra == null ? base : base + "\n" + extra);
    }
}