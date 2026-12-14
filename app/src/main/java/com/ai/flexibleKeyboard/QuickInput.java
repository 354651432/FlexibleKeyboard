package com.ai.flexibleKeyboard;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.Locale;

/**
 * 快捷输入（参考搜狗输入法的“快捷输入”）：中文模式下敲完整个编码，
 * 候选第一条即时给出当前的日期 / 时间 / 星期等，选中即上屏当时的值。
 *
 * 编码同时兼容「全拼」与「微软双拼键串」（双拼键串即实际 composing 的按键序列）：
 *   日期  riqi        riqi
 *   时间  shijian     uijm        （sh→u, i→i, jian→jm）
 *   星期  xingqi      x;qi        （xing→x;）
 *   今天  jintian     jntm
 *   昨天  zuotian     zotm
 *   明天  mingtian    m;tm
 *
 * 每个编码只给 1 条候选，输出格式在设置页「快捷输入」里配置。
 */
final class QuickInput {

    private QuickInput() {
    }

    static final int KIND_NONE = -1;
    static final int KIND_DATE = 0;
    static final int KIND_TIME = 1;
    static final int KIND_WEEK = 2;
    static final int KIND_TODAY = 3;
    static final int KIND_YESTERDAY = 4;
    static final int KIND_TOMORROW = 5;

    /** 设置页可选的输出格式（索引即存库的值） */
    static final String[] DATE_FORMATS = {"yyyy-MM-dd", "yyyy/MM/dd", "yyyy年M月d日", "M月d日"};
    static final String[] TIME_FORMATS = {"HH:mm", "HH:mm:ss", "上午/下午 h:mm", "H时mm分", "H点mm分"};
    static final String[] WEEK_FORMATS = {"星期一", "周一", "Monday", "yyyy-MM-dd 星期一"};

    /** 触发编码：全拼 / 双拼键串 / 类型 */
    private static final Object[][] TRIGGERS = {
            {"riqi", "riqi", KIND_DATE},
            {"shijian", "uijm", KIND_TIME},
            {"xingqi", "x;qi", KIND_WEEK},
            {"jintian", "jntm", KIND_TODAY},
            {"zuotian", "zotm", KIND_YESTERDAY},
            {"mingtian", "m;tm", KIND_TOMORROW},
    };

    private static final String[] WEEK_CN = {
            "星期一", "星期二", "星期三", "星期四", "星期五", "星期六", "星期日"
    };
    private static final String[] WEEK_SHORT = {
            "周一", "周二", "周三", "周四", "周五", "周六", "周日"
    };
    private static final String[] WEEK_EN = {
            "Monday", "Tuesday", "Wednesday", "Thursday", "Friday", "Saturday", "Sunday"
    };

    /** 编码命中的快捷输入类型；没命中返回 {@link #KIND_NONE} */
    static int kindOf(String code) {
        if (code == null || code.isEmpty()) {
            return KIND_NONE;
        }
        String c = code.toLowerCase(Locale.ROOT);
        for (Object[] t : TRIGGERS) {
            if (c.equals(t[0]) || c.equals(t[1])) {
                return (Integer) t[2];
            }
        }
        return KIND_NONE;
    }

    /** 某类型可选的格式数量 */
    static int formatCount(int kind) {
        if (kind == KIND_DATE || kind == KIND_TODAY || kind == KIND_YESTERDAY
                || kind == KIND_TOMORROW) {
            return DATE_FORMATS.length;
        }
        if (kind == KIND_TIME) {
            return TIME_FORMATS.length;
        }
        if (kind == KIND_WEEK) {
            return WEEK_FORMATS.length;
        }
        return 1;
    }

    /** 按类型与配置的格式生成当前值文本 */
    static String textFor(int kind, int dateFmt, int timeFmt, int weekFmt) {
        LocalDate today = LocalDate.now();
        switch (kind) {
            case KIND_TIME:
                return formatTime(LocalDateTime.now(), timeFmt);
            case KIND_DATE:
                return formatDate(today, dateFmt);
            case KIND_WEEK:
                return formatWeek(today, weekFmt);
            case KIND_TODAY:
                return formatDate(today, dateFmt);
            case KIND_YESTERDAY:
                return formatDate(today.minusDays(1), dateFmt);
            case KIND_TOMORROW:
                return formatDate(today.plusDays(1), dateFmt);
            default:
                return "";
        }
    }

    private static String formatDate(LocalDate d, int fmt) {
        switch (fmt) {
            case 1:
                return d.format(DateTimeFormatter.ofPattern("yyyy/MM/dd", Locale.ROOT));
            case 2:
                return d.format(DateTimeFormatter.ofPattern("yyyy年M月d日", Locale.ROOT));
            case 3:
                return d.format(DateTimeFormatter.ofPattern("M月d日", Locale.ROOT));
            case 0:
            default:
                return d.format(DateTimeFormatter.ofPattern("yyyy-MM-dd", Locale.ROOT));
        }
    }

    private static String formatTime(LocalDateTime t, int fmt) {
        switch (fmt) {
            case 1:
                return t.format(DateTimeFormatter.ofPattern("HH:mm:ss", Locale.ROOT));
            case 2:
                return (t.getHour() < 12 ? "上午" : "下午")
                        + t.format(DateTimeFormatter.ofPattern("h:mm", Locale.ROOT));
            case 3:
                return t.format(DateTimeFormatter.ofPattern("H时mm分", Locale.ROOT));
            case 4:
                return t.format(DateTimeFormatter.ofPattern("H点mm分", Locale.ROOT));
            case 0:
            default:
                return t.format(DateTimeFormatter.ofPattern("HH:mm", Locale.ROOT));
        }
    }

    private static String formatWeek(LocalDate d, int fmt) {
        int i = d.getDayOfWeek().getValue() - 1;
        switch (fmt) {
            case 1:
                return WEEK_SHORT[i];
            case 2:
                return WEEK_EN[i];
            case 3:
                return formatDate(d, 0) + " " + WEEK_CN[i];
            case 0:
            default:
                return WEEK_CN[i];
        }
    }
}