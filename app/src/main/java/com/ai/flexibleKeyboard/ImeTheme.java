package com.ai.flexibleKeyboard;

import android.content.Context;
import android.content.res.Configuration;
import android.graphics.Color;
import android.util.DisplayMetrics;
import android.util.TypedValue;

/**
 * 统一的外观与尺寸常量（配色、栏高、键高、状态栏宽度比例等）。
 * 所有视图与服务共用同一份定义，避免散落在各处。
 *
 * <p>配色分浅色 / 深色两套：{@link #applyMode(Context, int)} 按「跟随系统 / 浅色 / 深色」
 * 刷新下面这些字段，视图只要重建就会用上新配色。
 */
final class ImeTheme {

    private ImeTheme() {
    }

    // ---------------------------------------------------------------- 外观模式

    /** 跟随系统夜间模式 */
    static final int MODE_SYSTEM = 0;
    /** 强制浅色 */
    static final int MODE_LIGHT = 1;
    /** 强制深色 */
    static final int MODE_DARK = 2;

    private static boolean sDark = false;
    private static boolean sApplied = false;

    static boolean isDark() {
        return sDark;
    }

    /** 把设置里的模式 + 系统夜间开关合成「是不是深色」 */
    static boolean resolveDark(Context context, int mode) {
        return resolveDark(context == null ? null : context.getResources().getConfiguration(), mode);
    }

    static boolean resolveDark(Configuration config, int mode) {
        if (mode == MODE_DARK) {
            return true;
        }
        if (mode == MODE_LIGHT) {
            return false;
        }
        if (config == null) {
            return false;
        }
        int night = config.uiMode & Configuration.UI_MODE_NIGHT_MASK;
        return night == Configuration.UI_MODE_NIGHT_YES;
    }

    /** 应用配色，返回「深色状态是否发生了变化」（视图需要重建） */
    static boolean applyMode(Context context, int mode) {
        return applyMode(context == null ? null : context.getResources().getConfiguration(), mode);
    }

    static boolean applyMode(Configuration config, int mode) {
        boolean dark = resolveDark(config, mode);
        boolean changed = !sApplied || dark != sDark;
        sDark = dark;
        sApplied = true;
        applyColors(dark);
        return changed;
    }

    // ---------------------------------------------------------------- 配色
    // 键盘、状态栏、候选窗（输入法侧）
    static int COLOR_BAR_BG = 0xFFF3F5F8;
    static int COLOR_DIVIDER = 0xFFDCE1E8;
    static int COLOR_KB_BG = 0xFFE6E9EE;
    static int COLOR_KEY_BG = 0xFFFFFFFF;
    static int COLOR_KEY_FUNC_BG = 0xFFD2D8E2;
    static int COLOR_KEY_PRESSED = 0xFFC5D5EA;
    static int COLOR_KEY_SHADOW = 0xFFB8C0CC;
    static int COLOR_ACCENT_BLUE = 0xFF2B7DE9;
    static int COLOR_ACCENT_GREEN = 0xFF2E9B63;
    static int COLOR_TEXT_DARK = 0xFF1E293B;
    static int COLOR_TEXT_MUTED = 0xFF64748B;
    static int COLOR_PILL_BG = 0xFFE3E8F0;
    static int COLOR_PILL_ACCENT_BG = 0xFFE8F0FE;
    static int COLOR_TEXT_CANDIDATE_TOP = 0xFF0F172A;

    // 视图里用到的零星颜色，集中到这里，深色模式才能一起换
    static int COLOR_CARD_BG = 0xFFFFFFFF;
    static int COLOR_KEY_HINT = 0xFF7C8B9E;
    static int COLOR_KEY_HINT_ON = 0xFF9AA7B8;
    static int COLOR_FADED = 0xFFB0BAC8;
    static int COLOR_PILL_DIM = 0xFFDDE2EA;
    static int COLOR_SEL_TEXT = 0xFF1D4ED8;
    static int COLOR_ON_ACCENT = 0xFFFFFFFF;
    static int COLOR_CHIP_BG = 0xFFF1F5F9;

    // 设置页（Activity 侧）
    static int COLOR_PAGE_BG = 0xFFF4F6FA;
    static int COLOR_BORDER = 0xFFE2E8F0;
    static int COLOR_TEXT_MAIN = 0xFF0F172A;
    static int COLOR_TEXT_SUB = 0xFF334155;
    static int COLOR_TEXT_HINT = 0xFF94A3B8;
    static int COLOR_FIELD_BG = 0xFFF8FAFC;
    static int COLOR_FIELD_STROKE = 0xFFCBD5E1;
    static int COLOR_PILL_SOFT = 0xFFF1F5F9;
    static int COLOR_OK_BG = 0xFFDCFCE7;
    static int COLOR_OK_TEXT = 0xFF166534;
    static int COLOR_ERR_BG = 0xFFFEE2E2;
    static int COLOR_ERR_TEXT = 0xFF991B1B;
    static int COLOR_BTN_SOLID = 0xFF334155;
    static int COLOR_GREEN = 0xFF16A34A;
    static int COLOR_RED = 0xFFDC2626;
    static int COLOR_INFO_BG = 0xFFE8F0FE;
    static int COLOR_INFO_TEXT = 0xFF1E3A8A;
    static int COLOR_GOOD_BG = 0xFFEAF6EE;

    private static void applyColors(boolean dark) {
        if (!dark) {
            COLOR_BAR_BG = 0xFFF3F5F8;
            COLOR_DIVIDER = 0xFFDCE1E8;
            COLOR_KB_BG = 0xFFE6E9EE;
            COLOR_KEY_BG = 0xFFFFFFFF;
            COLOR_KEY_FUNC_BG = 0xFFD2D8E2;
            COLOR_KEY_PRESSED = 0xFFC5D5EA;
            COLOR_KEY_SHADOW = 0xFFB8C0CC;
            COLOR_ACCENT_BLUE = 0xFF2B7DE9;
            COLOR_ACCENT_GREEN = 0xFF2E9B63;
            COLOR_TEXT_DARK = 0xFF1E293B;
            COLOR_TEXT_MUTED = 0xFF64748B;
            COLOR_PILL_BG = 0xFFE3E8F0;
            COLOR_PILL_ACCENT_BG = 0xFFE8F0FE;
            COLOR_TEXT_CANDIDATE_TOP = 0xFF0F172A;

            COLOR_CARD_BG = 0xFFFFFFFF;
            COLOR_KEY_HINT = 0xFF7C8B9E;
            COLOR_KEY_HINT_ON = 0xFF9AA7B8;
            COLOR_FADED = 0xFFB0BAC8;
            COLOR_PILL_DIM = 0xFFDDE2EA;
            COLOR_SEL_TEXT = 0xFF1D4ED8;
            COLOR_ON_ACCENT = 0xFFFFFFFF;
            COLOR_CHIP_BG = 0xFFF1F5F9;

            COLOR_PAGE_BG = 0xFFF4F6FA;
            COLOR_BORDER = 0xFFE2E8F0;
            COLOR_TEXT_MAIN = 0xFF0F172A;
            COLOR_TEXT_SUB = 0xFF334155;
            COLOR_TEXT_HINT = 0xFF94A3B8;
            COLOR_FIELD_BG = 0xFFF8FAFC;
            COLOR_FIELD_STROKE = 0xFFCBD5E1;
            COLOR_PILL_SOFT = 0xFFF1F5F9;
            COLOR_OK_BG = 0xFFDCFCE7;
            COLOR_OK_TEXT = 0xFF166534;
            COLOR_ERR_BG = 0xFFFEE2E2;
            COLOR_ERR_TEXT = 0xFF991B1B;
            COLOR_BTN_SOLID = 0xFF334155;
            COLOR_GREEN = 0xFF16A34A;
            COLOR_RED = 0xFFDC2626;
            COLOR_INFO_BG = 0xFFE8F0FE;
            COLOR_INFO_TEXT = 0xFF1E3A8A;
            COLOR_GOOD_BG = 0xFFEAF6EE;
        } else {
            COLOR_BAR_BG = 0xFF15181D;
            COLOR_DIVIDER = 0xFF2A313B;
            COLOR_KB_BG = 0xFF0F1216;
            COLOR_KEY_BG = 0xFF262D36;
            COLOR_KEY_FUNC_BG = 0xFF1B2027;
            COLOR_KEY_PRESSED = 0xFF3B4A5C;
            COLOR_KEY_SHADOW = 0xFF07090C;
            COLOR_ACCENT_BLUE = 0xFF4C8DFF;
            COLOR_ACCENT_GREEN = 0xFF34D399;
            COLOR_TEXT_DARK = 0xFFE7EDF6;
            COLOR_TEXT_MUTED = 0xFF93A1B5;
            COLOR_PILL_BG = 0xFF232A33;
            COLOR_PILL_ACCENT_BG = 0xFF1B2E4A;
            COLOR_TEXT_CANDIDATE_TOP = 0xFFF1F5F9;

            COLOR_CARD_BG = 0xFF181D24;
            COLOR_KEY_HINT = 0xFF8894A6;
            COLOR_KEY_HINT_ON = 0xFFA8B4C4;
            COLOR_FADED = 0xFF66707C;
            COLOR_PILL_DIM = 0xFF2A313B;
            COLOR_SEL_TEXT = 0xFF8AB4FF;
            COLOR_ON_ACCENT = 0xFFFFFFFF;
            COLOR_CHIP_BG = 0xFF232A33;

            COLOR_PAGE_BG = 0xFF101317;
            COLOR_BORDER = 0xFF2A313B;
            COLOR_TEXT_MAIN = 0xFFE7EDF6;
            COLOR_TEXT_SUB = 0xFFC3CBD6;
            COLOR_TEXT_HINT = 0xFF77839A;
            COLOR_FIELD_BG = 0xFF1E242C;
            COLOR_FIELD_STROKE = 0xFF39414C;
            COLOR_PILL_SOFT = 0xFF232A33;
            COLOR_OK_BG = 0xFF12331F;
            COLOR_OK_TEXT = 0xFF6EE7A0;
            COLOR_ERR_BG = 0xFF3A1B1B;
            COLOR_ERR_TEXT = 0xFFFCA5A5;
            COLOR_BTN_SOLID = 0xFF2E3742;
            COLOR_GREEN = 0xFF34D399;
            COLOR_RED = 0xFFF87171;
            COLOR_INFO_BG = 0xFF17263C;
            COLOR_INFO_TEXT = 0xFF93C5FD;
            COLOR_GOOD_BG = 0xFF122A1C;
        }
    }

    // ---------------------------------------------------------------- 尺寸
    static final int KEY_ROW_HEIGHT_DP = 48;
    static final int STATUS_HEIGHT_DP = 38;
    static final int CANDIDATE_HEIGHT_DP = 42;
    /** 状态栏宽度占系统窗口宽度的比例 */
    static final float STATUS_BAR_WIDTH_RATIO = 0.2f;
    /** 状态栏最小宽度（dp），防止小屏下挤成一条 */
    static final int STATUS_BAR_MIN_WIDTH_DP = 72;
    /** 光标跟随候选窗最大宽度（dp） */
    static final int CURSOR_POPUP_MAX_WIDTH_DP = 700;
    /** 光标跟随候选窗最小宽度（dp） */
    static final int CURSOR_POPUP_MIN_WIDTH_DP = 150;

    static int dp(Context context, float value) {
        return Math.round(TypedValue.applyDimension(
                TypedValue.COMPLEX_UNIT_DIP, value, context.getResources().getDisplayMetrics()));
    }

    static float sp(Context context, float value) {
        return TypedValue.applyDimension(
                TypedValue.COMPLEX_UNIT_SP, value, context.getResources().getDisplayMetrics());
    }

    /** 系统窗口宽度（物理像素），状态栏宽度按此值取比例 */
    static int screenWidth(Context context) {
        DisplayMetrics dm = context.getResources().getDisplayMetrics();
        return dm.widthPixels;
    }

    static int screenHeight(Context context) {
        DisplayMetrics dm = context.getResources().getDisplayMetrics();
        return dm.heightPixels;
    }

    /** 状态栏宽度：系统窗口宽度的 20% */
    static int statusBarWidth(Context context) {
        return Math.max(dp(context, STATUS_BAR_MIN_WIDTH_DP),
                Math.round(screenWidth(context) * STATUS_BAR_WIDTH_RATIO));
    }

    static int transparent() {
        return Color.TRANSPARENT;
    }
}