package com.ai.flexibleKeyboard;

import android.os.SystemClock;
import android.view.KeyEvent;
import android.view.inputmethod.ExtractedText;
import android.view.inputmethod.ExtractedTextRequest;
import android.view.inputmethod.InputConnection;

/**
 * bash / readline 习惯的编辑键。
 *
 * 只服务「文字已经上屏」的场景：不碰 composing，也不改输入法的拼音编码状态。
 *
 * 移动：
 *   Ctrl+A 行首            Ctrl+E 行尾
 *   Ctrl+F 右移一字符      Ctrl+B 左移一字符
 *   Alt+F / Ctrl+→ 右移一词   Alt+B / Ctrl+← 左移一词
 *   Ctrl+P 上一行          Ctrl+N 下一行（只在没有编码时生效，见下）
 *   带 Shift 时保持另一端不动，做区间选择
 *   Ctrl+Shift+A 全选（readline 里没有全选，这里单独留个位置）
 *
 * 删除（被删掉的内容压进 kill ring，Ctrl+Y 贴回来）：
 *   Ctrl+K 删到行尾    Ctrl+U 删到行首
 *   Ctrl+W / Alt+H 删前一个词  Alt+D 删后一个词
 *   Ctrl+D 删光标处一个字符（行为同 Delete）
 *   Ctrl+H 等同退格
 *
 * 其它：
 *   Ctrl+/  撤销（编辑器自己的 undo，一次退一批输入）
 *   Ctrl+Y  贴回 kill ring 最近一条；紧接着再按一次就循环到更早一条（yank-pop）
 *   Alt+Y   只做循环，不新插一段
 *   Ctrl+T  交换光标前后两个字符
 *   Alt+T   交换前后两个词
 *   Alt+U / Alt+L / Alt+C  光标处单词转大写 / 小写 / 首字母大写
 */
final class ReadlineKeys {

    private static final int LINE_START = 1;
    private static final int LINE_END = 2;
    private static final int CHAR_LEFT = 3;
    private static final int CHAR_RIGHT = 4;
    private static final int WORD_LEFT = 5;
    private static final int WORD_RIGHT = 6;
    private static final int SELECT_ALL = 7;
    private static final int KILL_TO_END = 8;
    private static final int KILL_TO_START = 9;
    private static final int KILL_WORD_BACK = 10;
    private static final int KILL_WORD_FWD = 11;
    private static final int KILL_CHAR_FWD = 12;
    private static final int YANK = 13;
    private static final int TRANSPOSE_CHARS = 14;
    private static final int TRANSPOSE_WORDS = 15;
    private static final int UPPER_WORD = 16;
    private static final int LOWER_WORD = 17;
    private static final int CAPITALIZE_WORD = 18;
    private static final int LINE_UP = 19;
    private static final int LINE_DOWN = 20;
    private static final int UNDO = 21;
    private static final int YANK_POP = 22;
    private static final int BACKSPACE = 23;
    /** Ctrl+Alt+F：forward-sexp */
    private static final int SEXP_FORWARD = 24;
    /** Ctrl+Alt+B：backward-sexp */
    private static final int SEXP_BACKWARD = 25;
    /** Ctrl+Alt+K：kill-sexp */
    private static final int SEXP_KILL = 26;
    /** Ctrl+Alt+U：backward-up-list */
    private static final int BACKWARD_UP_LIST = 27;
    /** Alt+P：backward-paragraph（按段向上） */
    private static final int PARAGRAPH_UP = 28;
    /** Alt+N：forward-paragraph（按段向下） */
    private static final int PARAGRAPH_DOWN = 29;
    /** Alt+W：copy-region，只把选区放进 kill ring，不删除 */
    private static final int COPY_REGION = 30;

    /** kill ring：下标 0 是最新一条，满了从尾部丢；连续 Ctrl+Y 沿下标往后走 */
    private static final java.util.ArrayList<String> sKillRing = new java.util.ArrayList<>();
    private static final int KILL_RING_MAX = 32;

    /** 上一次 yank 在编辑器里占的区间 [sYankStart, sYankEnd)，用来做循环替换 */
    private static int sYankIndex = -1;
    private static int sYankStart = -1;
    private static int sYankEnd = -1;

    private ReadlineKeys() {
    }

    /**
     * 只负责识别和判断，不认识就返回 false，让调用方走原来的逻辑。
     *
     * @return true 表示已经处理过，调用方要把这个按键吞掉
     */
    static boolean handle(FlexibleKeyboardInputMethodService ime, int keyCode, KeyEvent event,
                          boolean ctrl, boolean alt, boolean shift) {
        if (!ctrl && !alt) {
            return false;
        }
        InputConnection ic = ime.getCurrentInputConnection();
        if (ic == null) {
            return false;
        }
        // Ctrl+P / Ctrl+N / Ctrl+/：有编码（拼音或英文补全）或候选列表还开着时不动，
        // 交回候选的上一行/下一行；文字已经上屏（没有编码也没有候选）才拿来操作
        if (ctrl && (keyCode == KeyEvent.KEYCODE_P || keyCode == KeyEvent.KEYCODE_N
                || keyCode == KeyEvent.KEYCODE_SLASH)) {
            if (ime.mComposing.length() > 0 || !ime.mAllCandidates.isEmpty()
                    || ime.mShowCandidateExpanded) {
                return false;
            }
        }
        // Alt+H 是删前一个词，同样不能和拼音编码抢：有编码时交回原来的逻辑
        if (alt && keyCode == KeyEvent.KEYCODE_H && ime.mComposing.length() > 0) {
            return false;
        }
        // Alt+N / Alt+P 是段落移动，逻辑同 Ctrl+P/N：还有编码或候选时交回候选上下选
        if (alt && (keyCode == KeyEvent.KEYCODE_N || keyCode == KeyEvent.KEYCODE_P)
                && (ime.mComposing.length() > 0 || !ime.mAllCandidates.isEmpty())) {
            return false;
        }
        int action = actionFor(ctrl, alt, keyCode, shift);
        if (action == 0) {
            return false;
        }
        // 编码（拼音、英文补全）还没上屏时：
        //   移动类 → 只挪「编码内部」的光标（Ctrl+F/B 一位，Alt+F/B / Ctrl+A/E 到两端），
        //            这样能改编码中间打错的键，候选也不会错乱（之前直接 setSelection
        //            会把光标移出编码区间，编辑器丢掉 composing，而 mComposing 还留旧码）；
        //   其它类 → 先把编码落字再执行，它们要的是正文。
        if (action != BACKSPACE && ime.mComposing.length() > 0) {
            int delta = 0;
            boolean toEdge = false;
            switch (action) {
                case CHAR_LEFT:
                    delta = -1;
                    break;
                case CHAR_RIGHT:
                    delta = 1;
                    break;
                case WORD_LEFT:
                case LINE_START:
                    delta = -1;
                    toEdge = true;
                    break;
                case WORD_RIGHT:
                case LINE_END:
                    delta = 1;
                    toEdge = true;
                    break;
                default:
                    break;
            }
            if (delta != 0) {
                return ime.moveComposingCaret(delta, toEdge);
            }
            if (!ime.commitComposingForReadline()) {
                return true;
            }
        }
        return apply(ime, ic, action, shift);
    }

    /** 把按键映射成动作常量；不认识返回 0，交回调用方走原来的逻辑 */
    private static int actionFor(boolean ctrl, boolean alt, int keyCode, boolean shift) {
        // Ctrl+Alt 这一组是 Emacs 的 M-C-*（sexp 级操作），优先于单独的 Ctrl / Alt
        if (ctrl && alt) {
            switch (keyCode) {
                case KeyEvent.KEYCODE_F:
                    return SEXP_FORWARD;
                case KeyEvent.KEYCODE_B:
                    return SEXP_BACKWARD;
                case KeyEvent.KEYCODE_K:
                    return SEXP_KILL;
                case KeyEvent.KEYCODE_U:
                    return BACKWARD_UP_LIST;
                case KeyEvent.KEYCODE_Y:
                    // Emacs 的 M-y：只做 yank-pop（和 Alt+Y 等价）
                    return YANK_POP;
                default:
                    return 0;
            }
        }
        if (ctrl) {
            switch (keyCode) {
                case KeyEvent.KEYCODE_A:
                    return shift ? SELECT_ALL : LINE_START;
                case KeyEvent.KEYCODE_E:
                    return LINE_END;
                case KeyEvent.KEYCODE_F:
                    return CHAR_RIGHT;
                case KeyEvent.KEYCODE_B:
                    return CHAR_LEFT;
                case KeyEvent.KEYCODE_K:
                    return KILL_TO_END;
                case KeyEvent.KEYCODE_U:
                    return KILL_TO_START;
                case KeyEvent.KEYCODE_W:
                    return KILL_WORD_BACK;
                case KeyEvent.KEYCODE_D:
                    return KILL_CHAR_FWD;
                case KeyEvent.KEYCODE_Y:
                    return YANK;
                case KeyEvent.KEYCODE_T:
                    return TRANSPOSE_CHARS;
                case KeyEvent.KEYCODE_P:
                    return LINE_UP;
                case KeyEvent.KEYCODE_N:
                    return LINE_DOWN;
                case KeyEvent.KEYCODE_SLASH:
                    return UNDO;
                case KeyEvent.KEYCODE_H:
                    return BACKSPACE;
                case KeyEvent.KEYCODE_DPAD_LEFT:
                    return WORD_LEFT;
                case KeyEvent.KEYCODE_DPAD_RIGHT:
                    return WORD_RIGHT;
                default:
                    return 0;
            }
        }
        switch (keyCode) {
            case KeyEvent.KEYCODE_F:
                return WORD_RIGHT;
            case KeyEvent.KEYCODE_B:
                return WORD_LEFT;
            case KeyEvent.KEYCODE_D:
                return KILL_WORD_FWD;
            case KeyEvent.KEYCODE_H:
                return KILL_WORD_BACK;
            case KeyEvent.KEYCODE_T:
                return TRANSPOSE_WORDS;
            case KeyEvent.KEYCODE_U:
                return UPPER_WORD;
            case KeyEvent.KEYCODE_L:
                return LOWER_WORD;
            case KeyEvent.KEYCODE_C:
                return CAPITALIZE_WORD;
            case KeyEvent.KEYCODE_Y:
                return YANK_POP;
            case KeyEvent.KEYCODE_N:
                return PARAGRAPH_DOWN;
            case KeyEvent.KEYCODE_P:
                return PARAGRAPH_UP;
            case KeyEvent.KEYCODE_W:
                return COPY_REGION;
            default:
                return 0;
        }
    }

    private static boolean apply(FlexibleKeyboardInputMethodService ime, InputConnection ic,
                                 int action, boolean shift) {
        // 上下移动交给编辑器自己处理（列位置、换行测量都由它算），这里只转发一个方向键
        if (action == LINE_UP || action == LINE_DOWN) {
            boolean down = action == LINE_DOWN;
            // 已经在首行 / 末行时不要再把方向键递给编辑器：
            // 那会让焦点跳出当前输入框（TextView 会把 DPAD_DOWN 当 focus 导航），
            // 光标也就跟着离开正在编辑的地方。这里直接吃掉按键。
            ExtractedText et = ic.getExtractedText(new ExtractedTextRequest(), 0);
            if (et != null && et.text != null) {
                CharSequence t = et.text;
                int len = t.length();
                int pos = clamp(et.selectionStart, 0, len);
                if (down) {
                    if (indexOfNewline(t, pos) < 0) {
                        return true;          // 已经在最后一行
                    }
                } else {
                    if (lastNewlineBefore(t, pos) < 0) {
                        return true;          // 已经在第一行
                    }
                }
            }
            return sendVertical(ic, down, shift);
        }
        // 撤销：优先用编辑器的 undo 通道（菜单动作），编辑器不认再退一步发 Ctrl+Z
        if (action == UNDO) {
            return undo(ic);
        }
        // Ctrl+H 就是退格：直接借输入法自己的退格路径，有编码先删编码，和普通退格完全一致
        if (action == BACKSPACE) {
            ime.handleBackspace();
            return true;
        }
        // 除 yank 之外的动作都会打断「连续 yank 循环」这条链
        if (action != YANK && action != YANK_POP) {
            sYankIndex = -1;
        }
        // ExtractedText 是唯一能同时拿到「全文 + 绝对光标位置」的接口；
        // 拿不到（部分自绘输入框、个别 WebView）就不消费，保持系统原本的行为
        ExtractedText et = ic.getExtractedText(new ExtractedTextRequest(), 0);
        if (et == null || et.text == null) {
            return false;
        }
        CharSequence t = et.text;
        int len = t.length();
        int selStart = clamp(et.selectionStart, 0, len);
        int selEnd = clamp(et.selectionEnd, 0, len);
        int s = Math.min(selStart, selEnd);
        int e = Math.max(selStart, selEnd);
        boolean hasSelection = s != e;

        if (action == SELECT_ALL) {
            return ic.setSelection(0, len);
        }
        // sexp 级移动：括号 / 字符串 / 词这些结构化单位，见 Sexps
        if (action == SEXP_FORWARD) {
            return moveCursor(ic, Sexps.forward(t, hasSelection ? e : selEnd), selStart, shift);
        }
        if (action == SEXP_BACKWARD) {
            return moveCursor(ic, Sexps.backward(t, hasSelection ? s : selStart), selStart, shift);
        }
        if (action == BACKWARD_UP_LIST) {
            return moveCursor(ic, Sexps.backwardUpList(t, hasSelection ? s : selStart), selStart, shift);
        }
        if (action == SEXP_KILL) {
            int kFrom = hasSelection ? s : selStart;
            int kTo = hasSelection ? e : Sexps.forward(t, selStart);
            if (kTo <= kFrom) {
                // 文末没有可删的 sexp，但组合键仍要吃键
                return true;
            }
            sKillRing.add(0, t.subSequence(kFrom, kTo).toString());
            if (sKillRing.size() > KILL_RING_MAX) {
                sKillRing.remove(sKillRing.size() - 1);
            }
            sYankIndex = -1;
            return replaceRange(ic, kFrom, kTo, "");
        }
        if (action == COPY_REGION) {
            // Alt+W：只复制进 kill ring，不动正文；没有选区就复制到下一个 sexp 末尾
            int cFrom = hasSelection ? s : selStart;
            int cTo = hasSelection ? e : Sexps.forward(t, selStart);
            if (cTo <= cFrom) {
                return true;
            }
            pushKill(t.subSequence(cFrom, cTo).toString());
            return true;
        }
        if (action == YANK || action == YANK_POP) {
            return yank(ic, s, e, hasSelection, action == YANK_POP);
        }
        if (action == TRANSPOSE_CHARS) {
            return transposeChars(ic, t, hasSelection ? e : selStart);
        }
        if (action == TRANSPOSE_WORDS) {
            return transposeWords(ic, t, s, e, hasSelection);
        }
        if (action == UPPER_WORD || action == LOWER_WORD || action == CAPITALIZE_WORD) {
            return changeCase(ic, t, hasSelection ? e : selStart, action);
        }

        // 移动类：有选区时以选区的活动端为基准，Shift 保持锚点不动
        switch (action) {
            case LINE_START:
                return moveCursor(ic, lineStart(t, hasSelection ? e : selStart), selStart, shift);
            case LINE_END:
                return moveCursor(ic, lineEnd(t, hasSelection ? e : selEnd), selStart, shift);
            case CHAR_LEFT:
                return moveCursor(ic, hasSelection ? s : Math.max(0, selStart - 1), selStart, shift);
            case CHAR_RIGHT:
                return moveCursor(ic, hasSelection ? e : charRight(t, selEnd), selStart, shift);
            case WORD_LEFT:
                return moveCursor(ic, prevWord(t, hasSelection ? s : selStart), selStart, shift);
            case WORD_RIGHT:
                return moveCursor(ic, nextWord(t, hasSelection ? e : selEnd), selStart, shift);
            case PARAGRAPH_UP:
                return moveCursor(ic, prevParagraph(t, hasSelection ? s : selStart), selStart, shift);
            case PARAGRAPH_DOWN:
                return moveCursor(ic, nextParagraph(t, hasSelection ? e : selEnd), selStart, shift);
            default:
                break;
        }

        // 删除类：有选区时先只删选区，readline 的 K/U/W 也是这个顺序
        int from;
        int to;
        if (hasSelection) {
            from = s;
            to = e;
        } else {
            switch (action) {
                case KILL_TO_END:
                    from = selStart;
                    to = lineEnd(t, selStart);
                    if (to <= from && to < len && t.charAt(to) == '\n') {
                        // 已经在行尾（空行也是行尾）：kill-line 这时删换行本身，
                        // 空行上就是把这个空行去掉、把下一行提上来
                        to = to + 1;
                    }
                    break;
                case KILL_TO_START:
                    from = lineStart(t, selStart);
                    to = selStart;
                    if (from >= to && from > 0 && t.charAt(from - 1) == '\n') {
                        // 已经在行首（空行也是行首）：backward-kill-line 这时删前一行
                        // 的换行本身，把当前行并到上一行末尾
                        from = from - 1;
                    }
                    break;
                case KILL_WORD_BACK:
                    from = prevBoundary(ime, t, selStart);
                    to = selStart;
                    break;
                case KILL_WORD_FWD:
                    from = selStart;
                    to = nextBoundary(ime, t, selStart);
                    break;
                case KILL_CHAR_FWD:
                    from = selStart;
                    to = charRight(t, selStart);
                    break;
                default:
                    return false;
            }
        }
        if (to <= from) {
            // 光标已经在词/行边界上，没有可删的东西；但组合键仍要吃掉，
            // 否则字母会漏进编辑器（Alt+D 在行尾变成输入一个 d）
            return true;
        }
        sKillRing.add(0, t.subSequence(from, to).toString());
        if (sKillRing.size() > KILL_RING_MAX) {
            sKillRing.remove(sKillRing.size() - 1);
        }
        sYankIndex = -1;
        return replaceRange(ic, from, to, "");
    }

    /** 往 kill ring 里压一条（下标 0 最新），并把 yank 循环链断开 */
    private static void pushKill(String text) {
        sKillRing.add(0, text);
        if (sKillRing.size() > KILL_RING_MAX) {
            sKillRing.remove(sKillRing.size() - 1);
        }
        sYankIndex = -1;
    }

    /** 移动光标；带 Shift 时锚点留在原地，形成或延长选区 */
    private static boolean moveCursor(InputConnection ic, int target, int anchor, boolean shift) {
        return shift ? ic.setSelection(anchor, target) : ic.setSelection(target, target);
    }

    /**
     * Ctrl+Y / Alt+Y。
     *
     * 位置紧接在上一次 yank 的内容末尾（中间没有别的编辑）时，就是在同一段文字上循环：
     * 把刚才贴进去的换成本地 kill ring 里更早一条，到下一条又绕回最新那条。
     * 否则是新的 yank：插入最近一条，并记下它在编辑器里占的区间，供后续循环替换。
     */
    private static boolean yank(InputConnection ic, int s, int e, boolean hasSelection,
                                boolean popOnly) {
        if (sKillRing.isEmpty()) {
            return false;
        }
        boolean continuing = sYankIndex >= 0 && !hasSelection && s == sYankEnd
                && sYankStart >= 0 && sYankStart <= sYankEnd;
        if (continuing) {
            sYankIndex = (sYankIndex + 1) % sKillRing.size();
            String next = sKillRing.get(sYankIndex);
            boolean ok = replaceRange(ic, sYankStart, sYankEnd, next);
            if (ok) {
                sYankEnd = sYankStart + next.length();
            }
            return ok;
        }
        if (popOnly) {
            // 没有可循环的 yank 段，Alt+Y 什么都不做
            return false;
        }
        String text = sKillRing.get(0);
        sYankIndex = 0;
        if (hasSelection) {
            ic.setSelection(s, e);
        }
        ic.commitText(text, 1);
        sYankStart = s;
        sYankEnd = s + text.length();
        return true;
    }

    /** Ctrl+P / Ctrl+N：让编辑器自己上下走一行，带 Shift 时扩展选区 */
    private static boolean sendVertical(InputConnection ic, boolean down, boolean shift) {
        int code = down ? KeyEvent.KEYCODE_DPAD_DOWN : KeyEvent.KEYCODE_DPAD_UP;
        int meta = shift ? KeyEvent.META_SHIFT_ON : 0;
        long now = SystemClock.uptimeMillis();
        ic.sendKeyEvent(new KeyEvent(now, now, KeyEvent.ACTION_DOWN, code, 0, meta));
        ic.sendKeyEvent(new KeyEvent(now, now, KeyEvent.ACTION_UP, code, 0, meta));
        return true;
    }

    /** pos 之后（含 pos）第一个换行符的下标，没有返回 -1 */
    private static int indexOfNewline(CharSequence t, int pos) {
        for (int i = Math.max(0, pos); i < t.length(); i++) {
            if (t.charAt(i) == '\n') {
                return i;
            }
        }
        return -1;
    }

    /** pos 之前最近一个换行符的下标，没有（说明在第一行）返回 -1 */
    private static int lastNewlineBefore(CharSequence t, int pos) {
        for (int i = Math.min(pos, t.length()) - 1; i >= 0; i--) {
            if (t.charAt(i) == '\n') {
                return i;
            }
        }
        return -1;
    }

    /**
     * Ctrl+/ 撤销。
     *
     * Android 的 InputConnection 没有 undo 接口，只能借编辑器的两条既有通道：
     * 先请求上下文菜单里的 undo 动作（TextView 的 UndoManager 会回退一整批输入）；
     * 编辑器不认（返回 false）时补发一个 Ctrl+Z，TextView / 浏览器都认这个组合。
     */
    private static boolean undo(InputConnection ic) {
        boolean ok = ic.performContextMenuAction(android.R.id.undo);
        if (ok) {
            return true;
        }
        long now = SystemClock.uptimeMillis();
        ic.sendKeyEvent(new KeyEvent(now, now, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_Z, 0,
                KeyEvent.META_CTRL_ON));
        ic.sendKeyEvent(new KeyEvent(now, now, KeyEvent.ACTION_UP, KeyEvent.KEYCODE_Z, 0,
                KeyEvent.META_CTRL_ON));
        return true;
    }

    /** Ctrl+T：交换光标前后两个字符，光标随之后移一格（行尾时交换最后两个字符） */
    private static boolean transposeChars(InputConnection ic, CharSequence t, int pos) {
        int len = t.length();
        if (len < 2) {
            return false;
        }
        int a;
        int b;
        if (pos >= 1 && pos < len) {
            a = pos - 1;
            b = pos;
        } else if (pos >= 2) {
            a = pos - 2;
            b = pos - 1;
        } else {
            return false;
        }
        String swapped = "" + t.charAt(b) + t.charAt(a);
        return replaceRange(ic, a, b + 1, swapped);
    }

    /** Alt+T：交换前后两个词，中间空白保持原样 */
    private static boolean transposeWords(InputConnection ic, CharSequence t, int s, int e,
                                          boolean hasSelection) {
        int pos = hasSelection ? e : s;
        int n = t.length();
        int aStart;
        int aEnd;
        int bStart;
        int bEnd;
        if (pos > 0 && isWordChar(t.charAt(pos - 1))) {
            // 光标在词内/词尾：前一个词与光标后的词交换
            aStart = prevWordStrict(t, pos);
            aEnd = pos;
            bStart = pos;
            while (bStart < n && Character.isWhitespace(t.charAt(bStart))) {
                bStart++;
            }
            bEnd = nextWord(t, bStart);
        } else {
            // 光标在词首/行首/空白上：当前词与它后面的词交换
            aStart = pos;
            while (aStart < n && Character.isWhitespace(t.charAt(aStart))) {
                aStart++;
            }
            aEnd = nextWord(t, aStart);
            bStart = aEnd;
            while (bStart < n && Character.isWhitespace(t.charAt(bStart))) {
                bStart++;
            }
            bEnd = nextWord(t, bStart);
        }
        if (aStart >= aEnd || bStart >= bEnd) {
            return false;
        }
        String wordA = t.subSequence(aStart, aEnd).toString();
        String wordB = t.subSequence(bStart, bEnd).toString();
        String gap = t.subSequence(aEnd, bStart).toString();
        return replaceRange(ic, aStart, bEnd, wordB + gap + wordA);
    }

    /** Alt+U / Alt+L / Alt+C：作用于光标所在的这一个词 */
    private static boolean changeCase(InputConnection ic, CharSequence t, int pos, int action) {
        int n = t.length();
        int from = pos;
        while (from < n && Character.isWhitespace(t.charAt(from))) {
            from++;
        }
        if (from >= n) {
            from = pos;
            while (from > 0 && Character.isWhitespace(t.charAt(from - 1))) {
                from--;
            }
        }
        int start = from;
        while (start > 0 && isWordChar(t.charAt(start - 1))) {
            start--;
        }
        int end = from;
        while (end < n && isWordChar(t.charAt(end))) {
            end++;
        }
        if (start >= end) {
            return false;
        }
        String word = t.subSequence(start, end).toString();
        String out;
        if (action == UPPER_WORD) {
            out = word.toUpperCase();
        } else if (action == LOWER_WORD) {
            out = word.toLowerCase();
        } else {
            out = word.substring(0, 1).toUpperCase()
                    + (word.length() > 1 ? word.substring(1).toLowerCase() : "");
        }
        if (out.equals(word)) {
            return false;
        }
        return replaceRange(ic, start, end, out);
    }

    /** 选中 [from,to) 后用新文本替换；空串即删除。光标落到替换内容之后 */
    private static boolean replaceRange(InputConnection ic, int from, int to, String text) {
        ic.beginBatchEdit();
        boolean ok = ic.setSelection(from, to);
        if (ok) {
            ic.commitText(text, 1);
        }
        ic.endBatchEdit();
        return ok;
    }

    private static int charRight(CharSequence t, int pos) {
        if (pos < 0) {
            return 0;
        }
        if (pos >= t.length()) {
            return t.length();
        }
        // 代理对（emoji 等）整体跨过，避免把半个字符留在光标两边
        if (Character.isHighSurrogate(t.charAt(pos)) && pos + 1 < t.length()
                && Character.isLowSurrogate(t.charAt(pos + 1))) {
            return pos + 2;
        }
        return pos + 1;
    }

    private static int clamp(int v, int min, int max) {
        return v < min ? min : (v > max ? max : v);
    }

    /** 光标所在行的行首（'\n' 之后） */
    private static int lineStart(CharSequence t, int pos) {
        int i = clamp(pos, 0, t.length());
        while (i > 0 && t.charAt(i - 1) != '\n') {
            i--;
        }
        return i;
    }

    /** 光标所在行的行尾（'\n' 之前） */
    private static int lineEnd(CharSequence t, int pos) {
        int n = t.length();
        int i = clamp(pos, 0, n);
        while (i < n && t.charAt(i) != '\n') {
            i++;
        }
        return i;
    }

    /** 行首在 lineStart 处的这一行是否为空行（整行只有空白） */
    private static boolean isBlankLine(CharSequence t, int ls) {
        int le = lineEnd(t, ls);
        for (int i = ls; i < le; i++) {
            if (!Character.isWhitespace(t.charAt(i))) {
                return false;
            }
        }
        return true;
    }

    /** 下一行的行首；已是最后一行则返回文末 */
    private static int nextLineStart(CharSequence t, int ls) {
        int n = t.length();
        int le = lineEnd(t, ls);
        return le < n ? le + 1 : n;
    }

    /** 上一行的行首；已在第一行返回 -1 */
    private static int prevLineStart(CharSequence t, int ls) {
        return ls <= 0 ? -1 : lineStart(t, ls - 1);
    }

    /** 从 ls 这一行向上找到本段第一行的行首（段 = 连续的非空行） */
    private static int paragraphStart(CharSequence t, int ls) {
        int cur = ls;
        while (true) {
            int prev = prevLineStart(t, cur);
            if (prev < 0 || isBlankLine(t, prev)) {
                return cur;
            }
            cur = prev;
        }
    }

    /**
     * Alt+N：下一段开头。
     * 段中按一次走到本段之后的第一个非空行行首；已在最后一段则停在文末。
     */
    private static int nextParagraph(CharSequence t, int pos) {
        int n = t.length();
        int ls = lineStart(t, clamp(pos, 0, n));
        int cur = ls;
        // 先走完当前这段的非空行
        while (!isBlankLine(t, cur)) {
            int next = nextLineStart(t, cur);
            if (next >= n) {
                return n;
            }
            cur = next;
        }
        // 再跳过空行，落在下一段第一行
        while (cur < n && isBlankLine(t, cur)) {
            int next = nextLineStart(t, cur);
            if (next >= n) {
                return n;
            }
            cur = next;
        }
        return cur;
    }

    /**
     * Alt+P：本段开头。
     * 已在段首（或所在行是空行）时跳到上一段开头；没有上一段则回到文首。
     */
    private static int prevParagraph(CharSequence t, int pos) {
        int i = clamp(pos, 0, t.length());
        int ls = lineStart(t, i);
        if (!isBlankLine(t, ls)) {
            int ps = paragraphStart(t, ls);
            if (i > ps) {
                return ps;
            }
        }
        // 已经在段首或空行上：向上越过空行，取上一段的首
        int cur = ls;
        while (true) {
            int prev = prevLineStart(t, cur);
            if (prev < 0) {
                return 0;
            }
            if (isBlankLine(t, prev)) {
                cur = prev;
                continue;
            }
            return paragraphStart(t, prev);
        }
    }

    /** 上一个词的起点：先跳过空白，再把一整段字母数字退完；标点和汉字按单字处理 */
    private static int prevWord(CharSequence t, int pos) {
        int i = clamp(pos, 0, t.length());
        while (i > 0 && Character.isWhitespace(t.charAt(i - 1))) {
            i--;
        }
        if (i == 0) {
            return 0;
        }
        if (isWordChar(t.charAt(i - 1))) {
            while (i > 0 && isWordChar(t.charAt(i - 1))) {
                i--;
            }
        } else {
            i--;
        }
        return i;
    }

    /** 汉字（CJK 基本区 + 扩展 A） */
    private static boolean isHan(char c) {
        return (c >= '\u4E00' && c <= '\u9FFF') || (c >= '\u3400' && c <= '\u4DBF');
    }

    /**
     * 光标之后的词边界。汉字没有天然空格，只能问词库：
     * 从长到短试 4/3/2 字，命中词库就切到那里；都不是词就退一个字。
     */
    private static int nextBoundary(FlexibleKeyboardInputMethodService ime, CharSequence t, int pos) {
        int n = t.length();
        if (pos >= n) {
            return n;
        }
        if (!isHan(t.charAt(pos))) {
            return nextWord(t, pos);
        }
        for (int len = 4; len >= 2; len--) {
            if (pos + len <= n && ime.mEngine.isKnownChineseWord(t, pos, pos + len)) {
                return pos + len;
            }
        }
        return pos + 1;
    }

    /** 光标之前的词边界，规则同 nextBoundary，方向相反 */
    private static int prevBoundary(FlexibleKeyboardInputMethodService ime, CharSequence t, int pos) {
        if (pos <= 0) {
            return 0;
        }
        if (!isHan(t.charAt(pos - 1))) {
            return prevWordStrict(t, pos);
        }
        for (int len = 4; len >= 2; len--) {
            int start = pos - len;
            if (start >= 0 && ime.mEngine.isKnownChineseWord(t, start, pos)) {
                return start;
            }
        }
        return pos - 1;
    }

    /** Ctrl+W 用：只在词内退，光标停在空白上时一并把空白吃掉 */
    private static int prevWordStrict(CharSequence t, int pos) {
        int i = clamp(pos, 0, t.length());
        while (i > 0 && isWordChar(t.charAt(i - 1))) {
            i--;
        }
        if (i == pos) {
            return prevWord(t, pos);
        }
        return i;
    }

    /** 下一个词的最后一个字符之后：先跳过空白，再前进一整段字母数字 */
    private static int nextWord(CharSequence t, int pos) {
        int n = t.length();
        int i = clamp(pos, 0, n);
        while (i < n && Character.isWhitespace(t.charAt(i))) {
            i++;
        }
        if (i >= n) {
            return n;
        }
        if (isWordChar(t.charAt(i))) {
            while (i < n && isWordChar(t.charAt(i))) {
                i++;
            }
        } else {
            i++;
        }
        return i;
    }

    private static boolean isWordChar(char c) {
        return (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z')
                || (c >= '0' && c <= '9') || c == '_';
    }
}