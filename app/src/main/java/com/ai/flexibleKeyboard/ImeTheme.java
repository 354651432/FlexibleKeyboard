package com.ai.flexibleKeyboard;

import android.content.Context;
import android.graphics.Color;
import android.util.DisplayMetrics;
import android.util.TypedValue;

/**
 * 统一的外观与尺寸常量（配色、栏高、键高、状态栏宽度比例等）。
 * 所有视图与服务共用同一份定义，避免散落在各处。
 */
final class ImeTheme {

    private ImeTheme() {
    }

    // 配色（浅蓝风格）
    static final int COLOR_BAR_BG = 0xFFF3F5F8;
    static final int COLOR_DIVIDER = 0xFFDCE1E8;
    static final int COLOR_KB_BG = 0xFFE6E9EE;
    static final int COLOR_KEY_BG = 0xFFFFFFFF;
    static final int COLOR_KEY_FUNC_BG = 0xFFD2D8E2;
    static final int COLOR_KEY_PRESSED = 0xFFC5D5EA;
    static final int COLOR_KEY_SHADOW = 0xFFB8C0CC;
    static final int COLOR_ACCENT_BLUE = 0xFF2B7DE9;
    static final int COLOR_ACCENT_GREEN = 0xFF2E9B63;
    static final int COLOR_TEXT_DARK = 0xFF1E293B;
    static final int COLOR_TEXT_MUTED = 0xFF64748B;
    static final int COLOR_PILL_BG = 0xFFE3E8F0;
    static final int COLOR_PILL_ACCENT_BG = 0xFFE8F0FE;
    static final int COLOR_TEXT_CANDIDATE_TOP = 0xFF0F172A;

    // 尺寸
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