package com.ai.flexibleKeyboard;

/**
 * Emacs 风格的 sexp 边界扫描，供 readline / emacs 键位复用。
 *
 * <p>一个 sexp 在这里指：一对括号（含其中全部内容，可嵌套）、一段带引号的字符串，
 * 或者一串同类字符（词、标点）。纯 Java，无 Android 依赖，便于单测。</p>
 *
 * <p>括号匹配前先用一次性状态机标出「哪些字符在字符串里」，
 * 这样 {@code "c)d"} 里的右括号不会参与配对。</p>
 */
final class Sexps {

    /** 成对括号：开 */
    private static final String OPEN = "([{（【《「『";
    /** 成对括号：闭，与 OPEN 一一对应 */
    private static final String CLOSE = ")]}）】》」』";

    private Sexps() {
    }

    /** C-M-f：跳到光标后一个 sexp 的末尾；没有则停在文末 */
    static int forward(CharSequence t, int pos) {
        int n = t.length();
        int i = Math.max(0, Math.min(pos, n));
        while (i < n && isSpace(t.charAt(i))) {
            i++;
        }
        if (i >= n) {
            return n;
        }
        boolean[] inString = stringMask(t);
        char c = t.charAt(i);
        if (inString[i]) {
            // 已经在字符串里：直接走到这段字符串结束
            while (i < n && inString[i]) {
                i++;
            }
            return i;
        }
        if (isQuote(c)) {
            // 落在一个未闭合的引号上，退化成走一个字符
            return i + 1;
        }
        int open = OPEN.indexOf(c);
        if (open >= 0) {
            return matchForward(t, inString, i, c, CLOSE.charAt(open));
        }
        if (CLOSE.indexOf(c) >= 0) {
            return i + 1;
        }
        if (isWordChar(c)) {
            while (i < n && isWordChar(t.charAt(i))) {
                i++;
            }
            return i;
        }
        while (i < n && isPunctRun(t.charAt(i))) {
            i++;
        }
        return i;
    }

    /** C-M-b：跳到光标前一个 sexp 的开头；没有则停在文首 */
    static int backward(CharSequence t, int pos) {
        int n = t.length();
        int i = Math.max(0, Math.min(pos, n));
        while (i > 0 && isSpace(t.charAt(i - 1))) {
            i--;
        }
        if (i <= 0) {
            return 0;
        }
        boolean[] inString = stringMask(t);
        if (inString[i - 1]) {
            // 光标在字符串末尾（或其中）：回到这段字符串的开引号
            while (i > 0 && inString[i - 1]) {
                i--;
            }
            return i;
        }
        char c = t.charAt(i - 1);
        int close = CLOSE.indexOf(c);
        if (close >= 0) {
            // 停在配对的左括号上（Emacs 的 backward-sexp 落在 "(" 处）
            return matchBackward(t, inString, i - 1, OPEN.charAt(close), c);
        }
        if (OPEN.indexOf(c) >= 0) {
            return i - 1;
        }
        if (isWordChar(c)) {
            while (i > 0 && isWordChar(t.charAt(i - 1))) {
                i--;
            }
            return i;
        }
        while (i > 0 && isPunctRun(t.charAt(i - 1))) {
            i--;
        }
        return i;
    }

    /**
     * C-M-u：跳到包住光标的那一层括号的左边（backward-up-list）。
     * 已经不在任何括号里则不动，返回原位置。
     */
    static int backwardUpList(CharSequence t, int pos) {
        int n = t.length();
        int i = Math.max(0, Math.min(pos, n));
        boolean[] inString = stringMask(t);
        int depth = 0;
        while (i > 0) {
            if (inString[i - 1]) {
                while (i > 0 && inString[i - 1]) {
                    i--;
                }
                continue;
            }
            char c = t.charAt(i - 1);
            int close = CLOSE.indexOf(c);
            if (close >= 0) {
                depth++;
            } else if (OPEN.indexOf(c) >= 0) {
                if (depth == 0) {
                    return i - 1;
                }
                depth--;
            }
            i--;
        }
        return Math.max(0, Math.min(pos, n));
    }

    /** 从开括号 i 向后找到配对的闭括号，返回闭括号之后一位 */
    private static int matchForward(CharSequence t, boolean[] inString, int i, char open, char close) {
        int n = t.length();
        int depth = 1;
        int k = i + 1;
        while (k < n) {
            if (inString[k]) {
                k++;
                continue;
            }
            char c = t.charAt(k);
            if (c == open) {
                depth++;
            } else if (c == close) {
                depth--;
                if (depth == 0) {
                    return k + 1;
                }
            }
            k++;
        }
        return n;
    }

    /** 从闭括号 i 向前找配对的左括号，返回其下标；找不到返回 i */
    private static int matchBackward(CharSequence t, boolean[] inString, int i, char open, char close) {
        int depth = 1;
        int k = i - 1;
        while (k >= 0) {
            if (inString[k]) {
                k--;
                continue;
            }
            char c = t.charAt(k);
            if (c == close) {
                depth++;
            } else if (c == open) {
                depth--;
                if (depth == 0) {
                    return k;
                }
            }
            k--;
        }
        return i;
    }

    /**
     * 标出每个字符是否位于一对引号之内（含引号本身）。
     * 只认双引号和中文引号，单引号/反引号按普通字符处理，避免 don't 这类撇号把后文全吞掉。
     */
    private static boolean[] stringMask(CharSequence t) {
        int n = t.length();
        boolean[] mask = new boolean[n];
        char closing = 0;
        boolean inside = false;
        for (int i = 0; i < n; i++) {
            char c = t.charAt(i);
            if (!inside) {
                if (c == '"' || c == '\u201c' || c == '\u2018') {
                    inside = true;
                    closing = closingQuoteOf(c);
                    mask[i] = true;
                }
            } else {
                mask[i] = true;
                if (c == '\\' && i + 1 < n && closing == '"') {
                    mask[++i] = true;
                    continue;
                }
                if (c == closing) {
                    inside = false;
                    closing = 0;
                }
            }
        }
        return mask;
    }

    /** 中文左引号变成右引号；ASCII 双引号自己配自己 */
    private static char closingQuoteOf(char c) {
        switch (c) {
            case '\u201c':
                return '\u201d';
            case '\u2018':
                return '\u2019';
            default:
                return c;
        }
    }

    private static boolean isQuote(char c) {
        return c == '"' || c == '\u201c' || c == '\u201d' || c == '\u2018' || c == '\u2019'
                || c == '\'' || c == '`';
    }

    private static boolean isSpace(char c) {
        return Character.isWhitespace(c);
    }

    private static boolean isWordChar(char c) {
        return Character.isLetterOrDigit(c) || c == '_' || c == '$' || c == '-' || c == '.'
                || c == ':' || c == '#' || c == '@' || c == '%' || c == '&' || c == '+'
                || c == '=' || c == '*' || c == '/' || c == '\\' || c == '|' || c == '!'
                || c == '?' || c == '~' || c == '^' || c > 0x2E80;
    }

    /** 标点串：连续的非空白、非括号、非引号、非词字符 */
    private static boolean isPunctRun(char c) {
        return !isSpace(c) && !isQuote(c) && OPEN.indexOf(c) < 0 && CLOSE.indexOf(c) < 0
                && !isWordChar(c);
    }
}