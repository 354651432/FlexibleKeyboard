package com.ai.flexibleKeyboard;

import android.content.Context;
import android.text.TextUtils;

import java.io.BufferedInputStream;
import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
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

final class ImeEngine {

    private static final int FORMAT_BUFFER = 1 << 16;

    private boolean mLoaded = false;
    /** 中文方案：false = 微软双拼（默认），true = 全拼 */
    private boolean mFullPinyin = false;

    void setFullPinyin(boolean full) {
        mFullPinyin = full;
    }

    boolean isFullPinyin() {
        return mFullPinyin;
    }
    /** 用于读取 res/raw 下的词库数据文件（代码内不内嵌任何词条） */
    private Context mAppContext = null;

    /** 候选词调频记录（SQLite），为空表示尚未 attach */
    private PickHistoryDb mPicks = null;

    void attach(Context context) {
        mAppContext = context.getApplicationContext();
        if (mAppContext != null) {
            mPicks = PickHistoryDb.get(mAppContext);
            mSettings = SettingsDb.get(mAppContext);
        }
    }

    /** settings.db 句柄（状态默认值 / 用户词 / 屏蔽词的唯一持久化位置） */
    private SettingsDb mSettings = null;

    SettingsDb settings() {
        return mSettings;
    }

    /** 学习/删除回调：让服务端把变更单条写进 settings.db，不再整份序列化回写预置文件 */
    interface LearningListener {
        void onUserWord(String code, String word, int score);

        void onUserWordRemoved(String code, String word);

        void onBlockedWord(String code, String word);

        void onBlockedWordRemoved(String code, String word);
    }

    private LearningListener mLearningListener = null;

    void setLearningListener(LearningListener listener) {
        mLearningListener = listener;
    }

    /** 所有合法标准全拼集合 */
    private final Set<String> mValidPinyins = new HashSet<>();
    /** 全拼 -> 汉字列表（按词频降序） */
    private final Map<String, List<CharEntry>> mPinyinChars = new HashMap<>();
    /** 完整拼音串（如 "jin'tian"） -> 词条/句子列表 */
    private final Map<String, List<WordEntry>> mPinyinWords = new HashMap<>();
    /** 首音节 -> 词条列表（用于尾部奇数半音节简拼提示，如输入 jnt 时提示 今天） */
    private final Map<String, List<WordEntry>> mFirstSyllableWords = new HashMap<>();
    /** 上文词 -> 联想下一词/句列表 */
    private final Map<String, List<String>> mNextSuggestions = new HashMap<>();
    /** 用户自造词/调频记忆：双拼串 -> (词 -> 额外加权) */
    private final LinkedHashMap<String, LinkedHashMap<String, Integer>> mUserLearned =
            new LinkedHashMap<>(64, 0.75f, true);

    /** 用户主动删掉的词（编码 \u0001 词），持久化后不再出现在候选里 */
    private final LinkedHashSet<String> mBlockedWords = new LinkedHashSet<>();
    /**
     * 屏蔽词的「词面」集合。屏蔽是词级的：删掉「你」以后，不管用户用哪个编码
     * （ni / n / 全拼 / 双拼）都不该再看到它，否则换个打法它就又冒出来了。
     */
    private final java.util.HashSet<String> mBlockedTexts = new java.util.HashSet<>();

    /** 英文词库（统一小写） */
    private final List<EnEntry> mEnWords = new ArrayList<>();
    private final Map<String, EnEntry> mEnLookup = new HashMap<>();

    /**
     * 微软双拼韵母键 -> 候选韵母数组（严格按微软双拼方案）。
     *
     * <p>要点：ing 只在 {@code ;} 键；{@code y} 是 uai / ü（不是 ing）；{@code v} 作声母是 zh，
     * 作韵母是 ui；ü 系列记作 v/ve/van/vn（需按声母再转换，词库里 ü 写作 v）。
     */
    private static final Map<Character, String[]> MS_FINALS = new HashMap<>();
    static {
        MS_FINALS.put('a', new String[]{"a"});
        MS_FINALS.put('b', new String[]{"ou"});
        MS_FINALS.put('c', new String[]{"iao"});
        MS_FINALS.put('d', new String[]{"iang", "uang"});
        MS_FINALS.put('e', new String[]{"e"});
        MS_FINALS.put('f', new String[]{"en"});
        MS_FINALS.put('g', new String[]{"eng"});
        MS_FINALS.put('h', new String[]{"ang"});
        MS_FINALS.put('i', new String[]{"i"});
        MS_FINALS.put('j', new String[]{"an"});
        MS_FINALS.put('k', new String[]{"ao"});
        MS_FINALS.put('l', new String[]{"ai"});
        MS_FINALS.put('m', new String[]{"ian"});
        MS_FINALS.put('n', new String[]{"in"});
        MS_FINALS.put('o', new String[]{"o", "uo"});
        MS_FINALS.put('p', new String[]{"un", "vn"});
        MS_FINALS.put('q', new String[]{"iu"});
        MS_FINALS.put('r', new String[]{"uan", "er", "van"});
        MS_FINALS.put('s', new String[]{"ong", "iong"});
        MS_FINALS.put('t', new String[]{"ve"});
        MS_FINALS.put('u', new String[]{"u"});
        MS_FINALS.put('v', new String[]{"ui"});
        MS_FINALS.put('w', new String[]{"ia", "ua"});
        MS_FINALS.put('x', new String[]{"ie"});
        MS_FINALS.put('y', new String[]{"uai", "v"});
        MS_FINALS.put(';', new String[]{"ing"});
        MS_FINALS.put('z', new String[]{"ei"});
    }

    /** 零声母（o + 韵母键）对应的独立音节；ü 系列统一写作 yu/yue/yuan/yun */
    private static final Map<String, String> ZERO_INITIAL_SYLLABLE = new HashMap<>();
    static {
        ZERO_INITIAL_SYLLABLE.put("a", "a");
        ZERO_INITIAL_SYLLABLE.put("o", "o");
        ZERO_INITIAL_SYLLABLE.put("e", "e");
        ZERO_INITIAL_SYLLABLE.put("i", "yi");
        ZERO_INITIAL_SYLLABLE.put("u", "wu");
        ZERO_INITIAL_SYLLABLE.put("v", "yu");
        ZERO_INITIAL_SYLLABLE.put("ai", "ai");
        ZERO_INITIAL_SYLLABLE.put("ei", "ei");
        ZERO_INITIAL_SYLLABLE.put("ao", "ao");
        ZERO_INITIAL_SYLLABLE.put("ou", "ou");
        ZERO_INITIAL_SYLLABLE.put("an", "an");
        ZERO_INITIAL_SYLLABLE.put("en", "en");
        ZERO_INITIAL_SYLLABLE.put("ang", "ang");
        ZERO_INITIAL_SYLLABLE.put("eng", "eng");
        ZERO_INITIAL_SYLLABLE.put("er", "er");
        ZERO_INITIAL_SYLLABLE.put("ia", "ya");
        ZERO_INITIAL_SYLLABLE.put("ie", "ye");
        ZERO_INITIAL_SYLLABLE.put("iao", "yao");
        ZERO_INITIAL_SYLLABLE.put("iu", "you");
        ZERO_INITIAL_SYLLABLE.put("ian", "yan");
        ZERO_INITIAL_SYLLABLE.put("in", "yin");
        ZERO_INITIAL_SYLLABLE.put("iang", "yang");
        ZERO_INITIAL_SYLLABLE.put("ing", "ying");
        ZERO_INITIAL_SYLLABLE.put("iong", "yong");
        ZERO_INITIAL_SYLLABLE.put("ua", "wa");
        ZERO_INITIAL_SYLLABLE.put("uo", "wo");
        ZERO_INITIAL_SYLLABLE.put("uai", "wai");
        ZERO_INITIAL_SYLLABLE.put("ui", "wei");
        ZERO_INITIAL_SYLLABLE.put("uan", "wan");
        ZERO_INITIAL_SYLLABLE.put("un", "wen");
        ZERO_INITIAL_SYLLABLE.put("uang", "wang");
        ZERO_INITIAL_SYLLABLE.put("ve", "yue");
        ZERO_INITIAL_SYLLABLE.put("van", "yuan");
        ZERO_INITIAL_SYLLABLE.put("vn", "yun");
    }

    synchronized void ensureLoaded() {
        if (mLoaded) {
            return;
        }
        long t0 = System.currentTimeMillis();
        loadZhDictFile();
        loadCommunityDictFile();
        loadWikiNamesFile();
        loadUserDictFile();
        loadEnDictFile();
        loadNextSuggestionsFile();
        sortDictionaries();
        if (mPicks != null) {
            try {
                mPicks.warmUp();
            } catch (Exception ignored) {
            }
        }
        mLoaded = true;
        android.util.Log.d("ImeEngine", "dict loaded in "
                + (System.currentTimeMillis() - t0) + "ms, words=" + mPinyinWords.size()
                + ", chars=" + mPinyinChars.size());
    }

    private void sortDictionaries() {
        Comparator<CharEntry> charCmp = (a, b) -> Integer.compare(b.freq, a.freq);
        for (List<CharEntry> list : mPinyinChars.values()) {
            Collections.sort(list, charCmp);
        }
        Comparator<WordEntry> wordCmp = (a, b) -> Integer.compare(b.freq, a.freq);
        for (List<WordEntry> list : mPinyinWords.values()) {
            Collections.sort(list, wordCmp);
        }
        for (List<WordEntry> list : mFirstSyllableWords.values()) {
            Collections.sort(list, wordCmp);
        }
        Collections.sort(mEnWords, (a, b) -> Integer.compare(b.freq, a.freq));
    }

    boolean canAppendSemicolonShuangpin(String currentComposing) {
        if (currentComposing.length() % 2 != 1) {
            return false;
        }
        char initial = Character.toLowerCase(currentComposing.charAt(currentComposing.length() - 1));
        return !decodePair(initial, ';').isEmpty();
    }

    /**
     * 将微软双拼双字符（声母键 + 韵母键）解码为合法全拼列表
     */
    List<String> decodePair(char c1, char c2) {
        c1 = Character.toLowerCase(c1);
        c2 = Character.toLowerCase(c2);
        List<String> out = new ArrayList<>(3);

        // 1. 零声母：严格按微软双拼，只有 o + 韵母键这一种写法
        //    （不再兼容 aa/ee/ai/an/ao/ei/en/er 这类自然码写法）
        if (c1 == 'o') {
            String[] zeroFinals = MS_FINALS.get(c2);
            if (zeroFinals != null) {
                for (String f : zeroFinals) {
                    String syl = ZERO_INITIAL_SYLLABLE.get(f);
                    if (syl != null && mValidPinyins.contains(syl) && !out.contains(syl)) {
                        out.add(syl);
                    }
                }
            }
            return out;
        }

        // 2. 声母 + 韵母
        //    a / e 不是声母（零声母一律 o + 韵母键），避免 ai / ao / ei 这类自然码写法漏进来
        if (c1 == 'a' || c1 == 'e') {
            return out;
        }
        String initial;
        if (c1 == 'v') {
            initial = "zh";
        } else if (c1 == 'i') {
            initial = "ch";
        } else if (c1 == 'u') {
            initial = "sh";
        } else if (c1 >= 'a' && c1 <= 'z') {
            initial = String.valueOf(c1);
        } else {
            return out;
        }

        String[] finals = MS_FINALS.get(c2);
        if (finals == null) {
            return out;
        }
        for (String f : finals) {
            String py = buildSyllable(initial, f);
            if (py != null && mValidPinyins.contains(py) && !out.contains(py)) {
                out.add(py);
            }
        }
        return out;
    }

    /** 状态栏用：该键作声母时对应的实际声母（v=zh、i=ch、u=sh、o=零声母）。 */
    static String initialLabelOf(char key) {
        char c = Character.toLowerCase(key);
        if (c == 'v') {
            return "zh";
        }
        if (c == 'i') {
            return "ch";
        }
        if (c == 'u') {
            return "sh";
        }
        if (c == 'o') {
            return "零声母";
        }
        if (c >= 'a' && c <= 'z') {
            return String.valueOf(c);
        }
        return "";
    }

    /** 状态栏用：该键作韵母键时对应的韵母，多义用 / 连接（如 ian、iang/uang）。 */
    static String finalLabelOf(char key) {
        String[] finals = MS_FINALS.get(Character.toLowerCase(key));
        if (finals == null) {
            return "";
        }
        if (finals.length == 1) {
            return finals[0].replace("ve", "üe").replace("van", "üan")
                    .replace("vn", "ün").replace("v", "ü");
        }
        StringBuilder sb = new StringBuilder();
        for (String f : finals) {
            if (sb.length() > 0) {
                sb.append('/');
            }
            sb.append(f.replace("ve", "üe").replace("van", "üan")
                    .replace("vn", "ün").replace("v", "ü"));
        }
        return sb.toString();
    }

    /**
     * 把「声母 + 韵母（ü 记作 v）」拼成词库里的合法全拼写法。
     *
     * <ul>
     *   <li>j / q / x / y + ü 系列：yu、jue、quan、xun（ü 写作 u）</li>
     *   <li>n / l + ü 系列：nv、lv、nve、lve（词库沿用 v 记法）</li>
     *   <li>其余声母不能跟 ü 相拼，返回 null</li>
     * </ul>
     */
    private String buildSyllable(String initial, String finalRaw) {
        if (finalRaw.indexOf('v') >= 0) {
            if ("j".equals(initial) || "q".equals(initial) || "x".equals(initial) || "y".equals(initial)) {
                return initial + finalRaw.replace('v', 'u');
            }
            if ("n".equals(initial) || "l".equals(initial)) {
                return initial + finalRaw;
            }
            return null;
        }
        return initial + finalRaw;
    }

    /**
     * 根据尾部的单个声母键，返回所有以该双拼声母开头的全拼提示（用于奇数长度提示词）
     */
    List<String> initialsForKey(char key) {
        key = Character.toLowerCase(key);
        if (key == 'v') return Collections.singletonList("zh");
        if (key == 'i') return Collections.singletonList("ch");
        if (key == 'u') return Collections.singletonList("sh");
        if (key == 'o') return Arrays.asList("a", "e", "o");
        if (key >= 'a' && key <= 'z') return Collections.singletonList(String.valueOf(key));
        return Collections.emptyList();
    }

    /**
     * 全拼模式下的可读拼音提示：把连写的全拼按合法音节切开，如 "qingkongce" → "qing'kong'ce"。
     * 优先最长匹配；切不动时原样保留剩余字母，保证提示永不为空。
     */
    private String formatFullPinyinPreview(String raw) {
        String code = raw.toLowerCase(Locale.ROOT);
        ensureLoaded();
        FullSplit sp = splitFullPinyin(code);
        if (sp.syllables.isEmpty()) {
            // 只敲了半截声母，原样显示
            return code;
        }
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < sp.syllables.size(); i++) {
            if (i > 0) sb.append('\'');
            sb.append(sp.syllables.get(i));
        }
        if (!sp.tail.isEmpty()) {
            sb.append('\'').append(sp.tail);
        }
        return sb.toString();
    }

    /**
     * 格式化双拼解码后的可读拼音提示（显示在候选栏上方，如 "ni'hao'..."）
     */
    String formatPinyinPreview(String raw) {
        if (raw == null || raw.isEmpty()) {
            return "";
        }
        if (mFullPinyin) {
            return formatFullPinyinPreview(raw);
        }
        StringBuilder sb = new StringBuilder();
        int len = raw.length();
        int pairs = len / 2;
        for (int i = 0; i < pairs; i++) {
            if (i > 0) sb.append('\'');
            char a = raw.charAt(i * 2);
            char b = raw.charAt(i * 2 + 1);
            List<String> pyList = decodePair(a, b);
            if (!pyList.isEmpty()) {
                sb.append(pyList.get(0));
            } else {
                sb.append(a).append(b);
            }
        }
        if (len % 2 == 1) {
            if (pairs > 0) sb.append('\'');
            char last = raw.charAt(len - 1);
            List<String> inits = initialsForKey(last);
            sb.append(inits.isEmpty() ? String.valueOf(last) : inits.get(0));
        }
        return sb.toString();
    }

    /**
     * 微软双拼核心查询：整句 Viterbi 解码 + 用户记忆 + 词组 + 奇数位简拼提示 + 单字
     */
    List<Candidate> queryChineseShuangpin(String raw) {
        if (mFullPinyin) {
            return queryChineseFullPinyin(raw);
        }
        ensureLoaded();
        String code = raw.toLowerCase(Locale.ROOT);
        int len = code.length();
        int pairs = len / 2;
        boolean hasTrailingOdd = (len % 2 == 1);

        List<Candidate> results = new ArrayList<>();
        Set<String> seen = new HashSet<>();

        if (pairs == 0 && hasTrailingOdd) {
            // 仅输入了 1 个声母键：给出该声母下最高频的常用字/双字词提示
            List<String> inits = initialsForKey(code.charAt(0));
            List<Candidate> singleHint = new ArrayList<>();
            for (String init : inits) {
                for (Map.Entry<String, List<CharEntry>> e : mPinyinChars.entrySet()) {
                    if (matchesInitial(e.getKey(), init) && !e.getValue().isEmpty()) {
                        CharEntry top = e.getValue().get(0);
                        singleHint.add(new Candidate(top.ch, 1, top.freq, false));
                    }
                }
            }
            Collections.sort(singleHint, (a, b) -> Integer.compare(b.score, a.score));
            for (int i = 0; i < Math.min(20, singleHint.size()); i++) {
                Candidate c = singleHint.get(i);
                if (seen.add(c.text)) results.add(c);
            }
            return results;
        }

        // 为每个双字符位置解码候选拼音
        List<List<String>> posPinyins = new ArrayList<>(pairs);
        for (int i = 0; i < pairs; i++) {
            List<String> pys = decodePair(code.charAt(i * 2), code.charAt(i * 2 + 1));
            posPinyins.add(pys);
        }

        // 0. 用户已记忆的自造词/短语优先置顶
        LinkedHashMap<String, Integer> learnedMap = mUserLearned.get(code);
        if (learnedMap != null) {
            List<Map.Entry<String, Integer>> learnedList = new ArrayList<>(learnedMap.entrySet());
            Collections.sort(learnedList, (a, b) -> Integer.compare(b.getValue(), a.getValue()));
            for (Map.Entry<String, Integer> e : learnedList) {
                if (!codeFitsChineseText(code, e.getKey())) {
                    continue;
                }
                if (seen.add(e.getKey())) {
                    results.add(new Candidate(e.getKey(), pairs * 2, 1000000 + e.getValue(), true));
                }
            }
        }

        // 用户已记忆的词排完之后的位置：尾部声母补全从这里插入，排在其他候选前面
        int tailInsertPos = results.size();

        // 1. 尾部存在奇数声母键时，增加 "已有音节 + 尾部声母" 的词组/句子补全提示
        if (hasTrailingOdd) {
            char oddChar = code.charAt(len - 1);
            List<String> oddInits = initialsForKey(oddChar);
            if (pairs == 1 && !posPinyins.get(0).isEmpty()) {
                for (String firstPy : posPinyins.get(0)) {
                    List<WordEntry> wList = mFirstSyllableWords.get(firstPy);
                    if (wList != null) {
                        for (WordEntry w : wList) {
                            String[] parts = w.pinyinJoined.split("'");
                            if (parts.length == 2 && matchesAnyInitial(parts[1], oddInits)) {
                                if (seen.add(w.word)) {
                                    results.add(new Candidate(w.word, len, w.freq + 5000, true));
                                }
                            }
                        }
                    }
                }
            }
        }

        // 2. 全长词库精确匹配（支持超长常用整句）
        if (pairs >= 2) {
            List<String> fullKeys = expandPinyinKeys(posPinyins, 0, pairs);
            for (String key : fullKeys) {
                List<WordEntry> wList = mPinyinWords.get(key);
                if (wList != null) {
                    for (WordEntry w : wList) {
                        if (seen.add(w.word)) {
                            results.add(new Candidate(w.word, pairs * 2, w.freq + 20000, true));
                        }
                    }
                }
            }
        }

        // 3. Viterbi 动态规划整句拼装（2个音节及以上时自动组合最优整句）
        if (pairs >= 2) {
            List<Candidate> sentences = runViterbiSentence(posPinyins, pairs);
            for (Candidate s : sentences) {
                if (seen.add(s.text)) {
                    results.add(s);
                }
            }
        }

        // 4. 从第0音节开始的前缀多字词（按音节长度由长到短排列，选词后自动保留剩余编码）
        for (int subLen = Math.min(pairs, 4); subLen >= 2; subLen--) {
            List<String> subKeys = expandPinyinKeys(posPinyins, 0, subLen);
            List<Candidate> subCands = new ArrayList<>();
            for (String key : subKeys) {
                List<WordEntry> wList = mPinyinWords.get(key);
                if (wList != null) {
                    for (WordEntry w : wList) {
                        subCands.add(new Candidate(w.word, subLen * 2, w.freq + subLen * 1500, true));
                    }
                }
            }
            Collections.sort(subCands, (a, b) -> Integer.compare(b.score, a.score));
            for (Candidate c : subCands) {
                if (seen.add(c.text)) {
                    results.add(c);
                }
            }
        }

        // 4b. 尾部半截声母（奇数长度）的补全：已敲完的音节 + 以该声母开头的下一音节，
        //     如 t;hk|d → ting'hao + d 开头 → 挺好的 / 听好的 …
        //     pairs == 1 的情况在第 1 步已用首音节词表处理，这里覆盖 2 音节及以上。
        //     注意必须放在整词/整句候选之后：兜底要靠 results 里已经算好的前缀渲染结果
        if (hasTrailingOdd && pairs >= 2) {
            List<String> oddInits = initialsForKey(code.charAt(len - 1));
            List<String> prefixKeys = oddInits.isEmpty()
                    ? Collections.<String>emptyList() : expandPinyinKeys(posPinyins, 0, pairs);
            List<Candidate> tailCands = new ArrayList<>();
            // (a) 词库里有「前缀 + 该声母开头的整词」就直接用（挺好的 / 停航灯 …）
            for (String pk : prefixKeys) {
                for (String py : mValidPinyins) {
                    if (!matchesAnyInitial(py, oddInits)) {
                        continue;
                    }
                    List<WordEntry> wList = mPinyinWords.get(pk + "'" + py);
                    if (wList == null) {
                        continue;
                    }
                    for (WordEntry w : wList) {
                        if (seen.add(w.word)) {
                            tailCands.add(new Candidate(w.word, len, w.freq + 4000, true));
                        }
                    }
                }
            }
            Collections.sort(tailCands, (a, b) -> Integer.compare(b.score, a.score));
            // (b) 词库没有整词（长句前缀、新词组合基本都查不到）：拿当前最优的前缀渲染结果
            //     直接接上该声母下的高频单字，如 ce'shi'wen'ben|d → 清空测试文本的 / 到的
            if (tailCands.isEmpty() && oddInits != null && !oddInits.isEmpty()) {
                tailCands = buildTailCharCandidatesFromPrefix(prefixKeys, results, oddInits, len, seen);
            }
            if (!tailCands.isEmpty()) {
                // 用户记忆词之后、其它候选之前；用户仍在敲下一个音节时，续写猜测最有用
                results.addAll(Math.min(tailInsertPos, results.size()), tailCands);
            }
        }

        // 5. 第0音节的单字候选
        if (!posPinyins.get(0).isEmpty()) {
            List<CharEntry> chars = new ArrayList<>();
            for (String py : posPinyins.get(0)) {
                List<CharEntry> list = mPinyinChars.get(py);
                if (list != null) {
                    chars.addAll(list);
                }
            }
            Collections.sort(chars, (a, b) -> Integer.compare(b.freq, a.freq));
            for (CharEntry ce : chars) {
                if (seen.add(ce.ch)) {
                    results.add(new Candidate(ce.ch, 2, ce.freq, false));
                }
            }
        }

        applyPickHistory(code, results);
        return results;
    }

    // ------------------------------------------------------------------ 全拼

    /**
     * 尾部半截声母的兜底补全：词库里没有「前缀 + 该声母开头的整词」时，
     * 拿「当前最优的前缀渲染结果 + 该声母下最高频的单字」拼候选。
     *
     * <p>例：ce'shi|q → 测试 + 前/巧/…；ce'shi'wen'ben|d → 清空测试文本 + 的/到/…
     * 这样不管前缀多长（词库里通常没有这么长的整词），尾键都有提示。
     */
    private List<Candidate> buildTailCharCandidatesFromPrefix(List<String> prefixKeys,
                                                             List<Candidate> prefixResults,
                                                             List<String> inits, int codeLen,
                                                             Set<String> seen) {
        List<Candidate> out = new ArrayList<>();
        // 1) 该声母下最高频的几个单字
        List<CharEntry> tailChars = new ArrayList<>();
        for (String py : mValidPinyins) {
            if (!matchesAnyInitial(py, inits)) {
                continue;
            }
            List<CharEntry> list = mPinyinChars.get(py);
            if (list != null && !list.isEmpty()) {
                tailChars.add(list.get(0));
            }
        }
        if (tailChars.isEmpty()) {
            return out;
        }
        Collections.sort(tailChars, (a, b) -> Integer.compare(b.freq, a.freq));
        if (tailChars.size() > 6) {
            tailChars = tailChars.subList(0, 6);
        }
        // 2) 前缀渲染结果：优先多字词，最多 4 个
        List<String> prefixes = new ArrayList<>();
        if (prefixResults != null) {
            for (Candidate c : prefixResults) {
                if (c.text == null || c.text.isEmpty() || c.text.length() < 2) {
                    continue;
                }
                if (!prefixes.contains(c.text)) {
                    prefixes.add(c.text);
                }
                if (prefixes.size() >= 4) {
                    break;
                }
            }
        }
        if (prefixes.isEmpty() && prefixKeys != null) {
            List<WordEntry> words = new ArrayList<>();
            for (String pk : prefixKeys) {
                List<WordEntry> wList = mPinyinWords.get(pk);
                if (wList != null) {
                    words.addAll(wList);
                }
            }
            Collections.sort(words, (a, b) -> Integer.compare(b.freq, a.freq));
            for (int i = 0; i < Math.min(4, words.size()); i++) {
                prefixes.add(words.get(i).word);
            }
        }
        if (prefixes.isEmpty()) {
            return out;
        }
        // 3) 组合：分数只用来排序，保证顺序 = 前缀优先级 × 字频
        for (int pi = 0; pi < prefixes.size(); pi++) {
            for (int ci = 0; ci < tailChars.size(); ci++) {
                String text = prefixes.get(pi) + tailChars.get(ci).ch;
                if (seen.add(text)) {
                    int score = (100 - pi * 10) * 1000 - ci * 10;
                    out.add(new Candidate(text, codeLen, score, true));
                }
            }
        }
        Collections.sort(out, (a, b) -> Integer.compare(b.score, a.score));
        return out;
    }

    /** 全拼切分结果：已切完的音节 + 每个音节结束处的字符位置 + 尾部半截 */
    private static final class FullSplit {
        final List<String> syllables = new ArrayList<>();
        final List<Integer> spans = new ArrayList<>();
        String tail = "";

        FullSplit() {
            spans.add(0);
        }
    }

    private static final int MAX_FULL_SYL = 6;

    /**
     * 把全拼串按音节切分。优先「切完后剩余部分也能切完」的切法，找不到时把剩余部分当尾部半截
     * （用户还在敲最后一个音节，如 ni'h）。
     */
    private FullSplit splitFullPinyin(String code) {
        FullSplit out = new FullSplit();
        int n = code.length();
        boolean[] ok = new boolean[n + 1];
        ok[n] = true;
        for (int i = n - 1; i >= 0; i--) {
            if (code.charAt(i) == '\'') {
                ok[i] = ok[i + 1];
                continue;
            }
            for (int len = Math.min(MAX_FULL_SYL, n - i); len >= 1; len--) {
                String cand = code.substring(i, i + len);
                if (cand.indexOf('\'') >= 0) {
                    continue;
                }
                if (mValidPinyins.contains(cand) && ok[i + len]) {
                    ok[i] = true;
                    break;
                }
            }
        }
        int i = 0;
        while (i < n) {
            if (code.charAt(i) == '\'') {
                i++;
                out.spans.set(out.spans.size() - 1, i);
                continue;
            }
            int best = -1;
            for (int len = Math.min(MAX_FULL_SYL, n - i); len >= 1; len--) {
                String cand = code.substring(i, i + len);
                if (cand.indexOf('\'') >= 0) {
                    continue;
                }
                if (mValidPinyins.contains(cand) && (i + len == n || ok[i + len])) {
                    best = len;
                    break;
                }
            }
            if (best < 0) {
                // 整串切不完（末尾正在敲的音节，如 "qingkongcec" 里的 "c"）：
                // 先按「这一段本身是合法音节」贪心切走，剩下一截当待定后续，
                // 否则会把整串都当成 tail，导致已敲完的音节也没有候选（全拼增量输入必现）
                for (int len = Math.min(MAX_FULL_SYL, n - i); len >= 1; len--) {
                    String cand = code.substring(i, i + len);
                    if (cand.indexOf('\'') >= 0) {
                        continue;
                    }
                    if (mValidPinyins.contains(cand)) {
                        best = len;
                        break;
                    }
                }
            }
            if (best < 0) {
                out.tail = code.substring(i);
                return out;
            }
            out.syllables.add(code.substring(i, i + best));
            i += best;
            out.spans.add(i);
        }
        return out;
    }

    /**
     * 全拼查询：音节切分后复用同一套词库 / 整句 / 调频逻辑。
     * 候选的 codeLength 记为该词覆盖到的原始字符数（全拼不等长，不能像双拼那样用「音节数×2」）。
     */
    List<Candidate> queryChineseFullPinyin(String raw) {
        ensureLoaded();
        String code = raw == null ? "" : raw.toLowerCase(Locale.ROOT);
        FullSplit sp = splitFullPinyin(code);
        List<Candidate> results = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        int syl = sp.syllables.size();

        if (syl == 0) {
            // 只敲了半截声母：给出该前缀下最高频的单字
            if (!sp.tail.isEmpty()) {
                List<Candidate> hints = new ArrayList<>();
                for (String py : mValidPinyins) {
                    if (!py.startsWith(sp.tail)) {
                        continue;
                    }
                    List<CharEntry> list = mPinyinChars.get(py);
                    if (list != null && !list.isEmpty()) {
                        CharEntry top = list.get(0);
                        hints.add(new Candidate(top.ch, code.length(), top.freq, false));
                    }
                }
                Collections.sort(hints, (a, b) -> Integer.compare(b.score, a.score));
                for (int i = 0; i < Math.min(20, hints.size()); i++) {
                    Candidate c = hints.get(i);
                    if (seen.add(c.text)) {
                        results.add(c);
                    }
                }
            }
            return results;
        }

        List<List<String>> pos = new ArrayList<>(syl);
        for (String s : sp.syllables) {
            pos.add(Collections.singletonList(s));
        }
        int fullLen = sp.spans.get(syl);

        // 0. 用户记忆的自造词优先
        LinkedHashMap<String, Integer> learnedMap = mUserLearned.get(code);
        if (learnedMap != null) {
            List<Map.Entry<String, Integer>> learnedList = new ArrayList<>(learnedMap.entrySet());
            Collections.sort(learnedList, (a, b) -> Integer.compare(b.getValue(), a.getValue()));
            for (Map.Entry<String, Integer> e : learnedList) {
                if (!codeFitsChineseText(code, e.getKey())) {
                    continue;
                }
                if (seen.add(e.getKey())) {
                    results.add(new Candidate(e.getKey(), fullLen, 1000000 + e.getValue(), true));
                }
            }
        }

        int tailInsertPos = results.size();

        if (syl >= 2) {
            // 1. 整串精确词
            for (String key : expandPinyinKeys(pos, 0, syl)) {
                List<WordEntry> wList = mPinyinWords.get(key);
                if (wList == null) {
                    continue;
                }
                for (WordEntry w : wList) {
                    if (seen.add(w.word)) {
                        results.add(new Candidate(w.word, fullLen, w.freq + 20000, true));
                    }
                }
            }
            // 2. 整句
            for (Candidate s : runViterbiSentence(pos, syl)) {
                if (seen.add(s.text)) {
                    results.add(new Candidate(s.text, fullLen, s.score, true));
                }
            }
            // 3. 前缀多字词（选词后自动保留剩余编码）
            for (int subLen = Math.min(syl, 4); subLen >= 2; subLen--) {
                List<Candidate> subCands = new ArrayList<>();
                int codeLen = sp.spans.get(subLen);
                for (String key : expandPinyinKeys(pos, 0, subLen)) {
                    List<WordEntry> wList = mPinyinWords.get(key);
                    if (wList == null) {
                        continue;
                    }
                    for (WordEntry w : wList) {
                        subCands.add(new Candidate(w.word, codeLen, w.freq + subLen * 1500, true));
                    }
                }
                Collections.sort(subCands, (a, b) -> Integer.compare(b.score, a.score));
                for (Candidate c : subCands) {
                    if (seen.add(c.text)) {
                        results.add(c);
                    }
                }
            }
        }

        // 4. 首音节单字
        int firstCodeLen = sp.spans.get(1);
        List<CharEntry> chars = new ArrayList<>();
        for (String py : pos.get(0)) {
            List<CharEntry> list = mPinyinChars.get(py);
            if (list != null) {
                chars.addAll(list);
            }
        }
        Collections.sort(chars, (a, b) -> Integer.compare(b.freq, a.freq));
        for (CharEntry ce : chars) {
            if (seen.add(ce.ch)) {
                results.add(new Candidate(ce.ch, firstCodeLen, ce.freq, false));
            }
        }

        // 5. 尾部半截：已有音节 + 下一音节（半截声母/韵母）的词组提示（如 ni'h → 你好）
        if (!sp.tail.isEmpty() && syl >= 1) {
            if (syl == 1) {
                List<WordEntry> wList = mFirstSyllableWords.get(sp.syllables.get(0));
                if (wList != null) {
                    for (WordEntry w : wList) {
                        String[] parts = w.pinyinJoined.split("'");
                        if (parts.length == 2 && parts[1].startsWith(sp.tail)) {
                            if (seen.add(w.word)) {
                                results.add(new Candidate(w.word, code.length(), w.freq + 5000, true));
                            }
                        }
                    }
                }
            } else if (syl <= 6) {
                // 多音节前缀 + 半截尾音：如 qingkong|d → 清空打… / 清空到…
                List<String> prefixKeys = expandPinyinKeys(pos, 0, syl);
                if (!prefixKeys.isEmpty()) {
                    List<Candidate> tailCands = new ArrayList<>();
                    for (String pk : prefixKeys) {
                        for (String py : mValidPinyins) {
                            if (!py.startsWith(sp.tail)) {
                                continue;
                            }
                            List<WordEntry> wList = mPinyinWords.get(pk + "'" + py);
                            if (wList == null) {
                                continue;
                            }
                            for (WordEntry w : wList) {
                                if (seen.add(w.word)) {
                                    tailCands.add(new Candidate(w.word, code.length(), w.freq + 4000, true));
                                }
                            }
                        }
                    }
                    Collections.sort(tailCands, (a, b) -> Integer.compare(b.score, a.score));
                    if (tailCands.isEmpty()) {
                        // 词库没有整词时用「当前最优前缀 + 尾音高频单字」兜底
                        tailCands = buildTailCharCandidatesFromPrefix(prefixKeys, results,
                                Collections.singletonList(sp.tail), code.length(), seen);
                    }
                    results.addAll(Math.min(tailInsertPos, results.size()), tailCands);
                }
            }
        }

        applyPickHistory(code, results);
        return results;
    }

    /**
     * 状态栏用：全拼模式下当前最后一段的「声母 / 韵母」描述。
     */
    String describeFullPinyinTail(String raw) {
        if (raw == null || raw.isEmpty()) {
            return "";
        }
        String code = raw.toLowerCase(Locale.ROOT);
        FullSplit sp = splitFullPinyin(code);
        boolean pending = !sp.tail.isEmpty();
        String seg;
        if (pending) {
            seg = sp.tail;
        } else if (!sp.syllables.isEmpty()) {
            seg = sp.syllables.get(sp.syllables.size() - 1);
        } else {
            return "";
        }
        if (seg.isEmpty()) {
            return "";
        }
        String initial = initialOfSyllable(seg);
        String fin = seg.substring(initial.length());
        if (initial.isEmpty()) {
            return fin.isEmpty() ? "" : (pending ? "韵母 " + fin + "…" : "韵母 " + fin);
        }
        if (fin.isEmpty()) {
            return "声母 " + initial + (pending ? "（待韵母）" : "");
        }
        return "声母 " + initial + " · 韵母 " + fin + (pending ? "…" : "");
    }

    /** 取音节的声母（zh/ch/sh 算两个字母，零声母返回空串） */
    private static String initialOfSyllable(String syl) {
        if (syl == null || syl.isEmpty()) {
            return "";
        }
        if (syl.startsWith("zh") || syl.startsWith("ch") || syl.startsWith("sh")) {
            return syl.substring(0, 2);
        }
        char c = syl.charAt(0);
        if ("bpmfdtnlgkhjqxrzcsyw".indexOf(c) >= 0) {
            return syl.substring(0, 1);
        }
        return "";
    }

    /** 记录一次上屏（候选词调频）。pos 为该词在候选列表中的位次，0 表示第一位。 */
    void recordPick(String shuangpinCode, String word, int pos) {
        if (mPicks == null || shuangpinCode == null || shuangpinCode.isEmpty()) {
            return;
        }
        try {
            mPicks.record(shuangpinCode, word, pos);
        } catch (Exception ignored) {
        }
    }

    void clearPickHistory() {
        if (mPicks != null) {
            mPicks.clearAll();
        }
    }

    /**
     * 按使用历史重排候选（规则参考主流输入法）：
     * 1) 同一编码下最近上屏的词 → 置顶（记忆上屏）；
     * 2) 累计上屏次数越多加权越高（有上限，避免旧词永久霸榜）；
     * 3) 近 7 天用过的词额外加权，越近越多；
     * 4) 其它候选保持原有词频顺序（稳定排序）。
     */
    private void applyPickHistory(String code, List<Candidate> results) {
        if (mPicks == null || results.size() < 2) {
            return;
        }
        Map<String, PickHistoryDb.Rec> recs;
        try {
            recs = mPicks.forCode(code);
            if (recs.isEmpty()) {
                return;
            }
        } catch (Exception e) {
            return;
        }
        String latest = null;
        long latestAt = -1;
        for (Map.Entry<String, PickHistoryDb.Rec> e : recs.entrySet()) {
            if (e.getValue().lastAt > latestAt) {
                latestAt = e.getValue().lastAt;
                latest = e.getKey();
            }
        }
        final long now = System.currentTimeMillis();
        final String latestWord = latest;
        final long latestAtF = latestAt;
        final long DAY = 24L * 3600 * 1000;
        Comparator<Candidate> cmp = (a, b) -> {
            long sa = a.score + historyBoost(recs, a.text, now, DAY, latestWord, latestAtF);
            long sb = b.score + historyBoost(recs, b.text, now, DAY, latestWord, latestAtF);
            return Long.compare(sb, sa);
        };
        Collections.sort(results, cmp);
    }

    private long historyBoost(Map<String, PickHistoryDb.Rec> recs, String text,
                              long now, long dayMs, String latestWord, long latestAt) {
        PickHistoryDb.Rec r = recs.get(text);
        long boost = 0;
        if (r != null) {
            boost += Math.min(4000, r.cnt * 250L);
            long ageDays = (now - r.lastAt) / dayMs;
            if (ageDays <= 7) {
                boost += (8 - ageDays) * 400L;
            }
        }
        if (latestWord != null && latestWord.equals(text)
                && (now - latestAt) <= 14 * dayMs) {
            // 记忆上屏：上次选过它，这次直接顶到第一
            boost += 5_000_000L;
        }
        return boost;
    }

    /**
     * Viterbi 束搜索（Beam Search）整句解码：在各音节切分点上连接词语与高频单字，
     * 输出评分最高的前 3 条完整句子候选。
     */
    private List<Candidate> runViterbiSentence(List<List<String>> posPinyins, int pairs) {
        final int beamSize = 10;
        List<List<SentenceNode>> dp = new ArrayList<>(pairs + 1);
        for (int i = 0; i <= pairs; i++) {
            dp.add(new ArrayList<>());
        }
        dp.get(0).add(new SentenceNode("", 0));

        for (int i = 0; i < pairs; i++) {
            List<SentenceNode> curStates = dp.get(i);
            if (curStates.isEmpty()) {
                continue;
            }
            // 尝试从位置 i 跨 1..4 个音节的词/字
            int maxSpan = Math.min(4, pairs - i);
            for (int span = maxSpan; span >= 1; span--) {
                List<String> keys = expandPinyinKeys(posPinyins, i, i + span);
                if (span >= 2) {
                    for (String key : keys) {
                        List<WordEntry> wList = mPinyinWords.get(key);
                        if (wList != null) {
                            int limit = Math.min(3, wList.size());
                            for (int k = 0; k < limit; k++) {
                                WordEntry w = wList.get(k);
                                // 多字词显著加权，使整句优先使用词语而非零散单字；
                                // 句首就能切出多字词的方案再补一点分（「提示词」= 提示+词，
                                // 而不是「提+诗词」），更贴合中文的组词直觉
                                double stepScore = Math.log(w.freq + 10.0) + span * 6.5
                                        + (i == 0 ? 5.0 : 0.0);
                                for (SentenceNode prev : curStates) {
                                    dp.get(i + span).add(new SentenceNode(
                                            prev.text + w.word, prev.score + stepScore));
                                }
                            }
                        }
                    }
                } else {
                    for (String py : keys) {
                        List<CharEntry> cList = mPinyinChars.get(py);
                        if (cList != null) {
                            // 单字多取几个：词库没收录的人名/术语（如「祖冲之」）靠单字拼句也要能出来
                            int limit = Math.min(6, cList.size());
                            for (int k = 0; k < limit; k++) {
                                CharEntry ce = cList.get(k);
                                double stepScore = Math.log(ce.freq + 2.0) + 1.0;
                                for (SentenceNode prev : curStates) {
                                    dp.get(i + 1).add(new SentenceNode(
                                            prev.text + ce.ch, prev.score + stepScore));
                                }
                            }
                        }
                    }
                }
            }

            // 对后续各层剪枝保留 Beam
            for (int j = i + 1; j <= Math.min(pairs, i + 4); j++) {
                pruneBeam(dp.get(j), beamSize);
            }
        }

        List<SentenceNode> finals = dp.get(pairs);
        // 多给几条整句候选：候选条有 9 个位置，只留 3 条容易把「提示词」这类
        // 分数差一点点的组合直接剪掉
        pruneBeam(finals, 6);
        List<Candidate> out = new ArrayList<>();
        for (SentenceNode node : finals) {
            out.add(new Candidate(node.text, pairs * 2, (int) (node.score * 100) + 15000, true));
        }
        return out;
    }

    private void pruneBeam(List<SentenceNode> list, int limit) {
        if (list.size() <= 1) {
            return;
        }
        Collections.sort(list, (a, b) -> Double.compare(b.score, a.score));
        List<SentenceNode> dedup = new ArrayList<>(limit);
        Set<String> seen = new HashSet<>();
        for (SentenceNode n : list) {
            if (seen.add(n.text)) {
                dedup.add(n);
                if (dedup.size() >= limit) {
                    break;
                }
            }
        }
        list.clear();
        list.addAll(dedup);
    }

    static final class SentenceNode {
        final String text;
        final double score;

        SentenceNode(String text, double score) {
            this.text = text;
            this.score = score;
        }
    }

    private List<String> expandPinyinKeys(List<List<String>> posPinyins, int start, int end) {
        List<String> keys = new ArrayList<>();
        keys.add("");
        for (int i = start; i < end; i++) {
            List<String> pys = posPinyins.get(i);
            if (pys.isEmpty()) {
                return Collections.emptyList();
            }
            List<String> next = new ArrayList<>(keys.size() * pys.size());
            for (String prefix : keys) {
                for (String py : pys) {
                    next.add(prefix.isEmpty() ? py : (prefix + "'" + py));
                }
            }
            keys = next;
            if (keys.size() > 16) {
                keys = keys.subList(0, 16);
            }
        }
        return keys;
    }

    private boolean matchesAnyInitial(String syllable, List<String> inits) {
        for (String init : inits) {
            if (matchesInitial(syllable, init)) {
                return true;
            }
        }
        return false;
    }

    private boolean matchesInitial(String syllable, String init) {
        if (init.equals("zh") || init.equals("ch") || init.equals("sh")) {
            return syllable.startsWith(init);
        }
        if (init.equals("z") || init.equals("c") || init.equals("s")) {
            return syllable.startsWith(init) && !syllable.startsWith(init + "h");
        }
        return syllable.startsWith(init);
    }

    List<Candidate> queryNextChineseSuggestions(String lastWord) {
        ensureLoaded();
        List<Candidate> out = new ArrayList<>();
        List<String> list = mNextSuggestions.get(lastWord);
        if (list == null && lastWord.length() > 1) {
            list = mNextSuggestions.get(lastWord.substring(lastWord.length() - 1));
        }
        if (list != null) {
            int rank = 100;
            for (String w : list) {
                out.add(new Candidate(w, 0, rank--, true));
            }
        }
        return out;
    }

    /**
     * 一段中文是否真的能由这个编码打出来。学习词库用它做守门员：
     * 例如历史版本曾把「清空」（2 个字）记到编码 ks（1 个音节）下，
     * 之后每次敲 ks 都把「清空」顶在第一位，属于纯拼音硬凑，必须挡住。
     */
    boolean codeFitsChineseText(String code, String text) {
        if (code == null || code.isEmpty() || text == null || text.isEmpty()) {
            return true;
        }
        return codeFitsAsShuangpin(code, text) || codeFitsAsFullPinyin(code, text);
    }

    /** 双拼：字数 == 双键对数（尾部多一个声母键时可多补一个字） */
    private boolean codeFitsAsShuangpin(String code, String text) {
        int chars = text.codePointCount(0, text.length());
        int pairs = code.length() / 2;
        if (pairs == 0) {
            return chars <= 1;
        }
        if (chars == pairs) {
            return true;
        }
        return (code.length() % 2 == 1) && chars == pairs + 1;
    }

    /** 全拼：字数 == 切分出的音节数（尾部存在半截音节时可多补一个字） */
    private boolean codeFitsAsFullPinyin(String code, String text) {
        if (mValidPinyins == null || mValidPinyins.isEmpty()) {
            return false;
        }
        FullSplit sp = splitFullPinyin(code.toLowerCase(Locale.ROOT));
        int chars = text.codePointCount(0, text.length());
        int syl = sp.syllables.size();
        if (syl == 0) {
            return chars <= 1;
        }
        if (chars == syl) {
            return true;
        }
        return !sp.tail.isEmpty() && chars == syl + 1;
    }

    /**
     * 内置词库里是否已经有这个词：同一个编码本来就能直接打出它时，就不该再往用户词库写一份。
     * 否则用户每选一次常用词都会被当成「新词」学一遍，用户词库里全是内置已有的词，
     * 还会把它们顶到候选最前面。
     */
    boolean isBuiltinWord(String code, String text) {
        if (code == null || code.isEmpty() || text == null || text.isEmpty()) {
            return false;
        }
        int chars = text.codePointCount(0, text.length());
        if (chars < 2) {
            return false;
        }
        ensureLoaded();
        String raw = code.toLowerCase(Locale.ROOT);
        try {
            // 双拼：字数 == 双键对数时，还原成完整拼音串再查词表
            int pairs = raw.length() / 2;
            if (pairs == chars) {
                List<List<String>> posPinyins = new ArrayList<>(pairs);
                for (int i = 0; i < pairs; i++) {
                    posPinyins.add(decodePair(raw.charAt(i * 2), raw.charAt(i * 2 + 1)));
                }
                for (String key : expandPinyinKeys(posPinyins, 0, pairs)) {
                    if (wordListContains(mPinyinWords.get(key), text)) {
                        return true;
                    }
                }
            }
            // 全拼：切出的音节数与字数一致时查词表
            if (mValidPinyins != null && !mValidPinyins.isEmpty()) {
                FullSplit sp = splitFullPinyin(raw);
                if (sp.tail.isEmpty() && sp.syllables.size() == chars) {
                    StringBuilder key = new StringBuilder();
                    for (String syl : sp.syllables) {
                        if (key.length() > 0) {
                            key.append((char) 39); // 单引号分隔音节
                        }
                        key.append(syl);
                    }
                    if (wordListContains(mPinyinWords.get(key.toString()), text)) {
                        return true;
                    }
                }
            }
        } catch (RuntimeException ignored) {
        }
        return false;
    }

    private static boolean wordListContains(List<WordEntry> list, String word) {
        if (list == null) {
            return false;
        }
        for (WordEntry w : list) {
            if (w != null && word.equals(w.word)) {
                return true;
            }
        }
        return false;
    }

    /**
     * 中文按词编辑（Alt+D / Ctrl+W）用的词边界查询：某段 2~4 字是否为已知词。
     * 词库本身是「拼音 → 词」的正排，第一次用到时才倒排一份词集合，之后常驻。
     */
    private Set<String> mWordSet;

    boolean isKnownChineseWord(CharSequence t, int start, int end) {
        if (t == null || start < 0 || end > t.length()) {
            return false;
        }
        int len = end - start;
        if (len < 2 || len > 4) {
            return false;
        }
        ensureLoaded();
        if (mWordSet == null) {
            Set<String> set = new HashSet<>();
            for (List<WordEntry> list : mPinyinWords.values()) {
                if (list == null) {
                    continue;
                }
                for (WordEntry w : list) {
                    if (w == null || w.word == null) {
                        continue;
                    }
                    int n = w.word.length();
                    if (n >= 2 && n <= 4) {
                        set.add(w.word);
                    }
                }
            }
            mWordSet = set;
            android.util.Log.d("ImeEngine", "word set built: " + set.size());
        }
        return mWordSet.contains(t.subSequence(start, end).toString());
    }

    void learnChinesePhrase(String shuangpinCode, String text) {
        if (shuangpinCode == null || shuangpinCode.isEmpty() || text == null || text.isEmpty()) {
            return;
        }
        if (!codeFitsChineseText(shuangpinCode, text)) {
            return;
        }
        learnUserPhrase(shuangpinCode, text);
    }

    /**
     * 直接写入用户词库（不校验编码与字数是否严格对应）。
     * 用于「用户连续选多个单字一起上屏」这种组合：编码是各字编码的拼接，字数与音节数不一定对得上。
     */
    void learnUserPhrase(String code, String text) {
        if (code == null || code.isEmpty() || text == null || text.isEmpty()) {
            return;
        }
        // 单个字不进用户词库：只有「多个单字一起上屏」或整词才有价值
        if (text.codePointCount(0, text.length()) < 2) {
            return;
        }
        // 用户删过的词不许再被学习回来
        if (isBlockedWord(code, text)) {
            return;
        }
        // 内置词库里本来就有的词不进用户词库
        if (isBuiltinWord(code, text)) {
            return;
        }
        LinkedHashMap<String, Integer> map = mUserLearned.get(code);
        if (map == null) {
            map = new LinkedHashMap<>();
            mUserLearned.put(code, map);
        }
        int prev = map.containsKey(text) ? map.get(text) : 0;
        map.put(text, prev + 10);
        if (mLearningListener != null) {
            mLearningListener.onUserWord(code, text, prev + 10);
        }
        while (mUserLearned.size() > 120) {
            String oldestKey = mUserLearned.keySet().iterator().next();
            mUserLearned.remove(oldestKey);
        }
    }

    // ---------------- 用户词库 / 屏蔽词的内存操作（持久化由服务端回调负责） ----------------

    /** 该编码下这个词是不是用户自己学出来的词 */
    boolean isUserWord(String code, String text) {
        if (code == null || text == null) {
            return false;
        }
        LinkedHashMap<String, Integer> map = mUserLearned.get(code);
        return map != null && map.containsKey(text);
    }

    /** 从用户词库删掉一个词，返回被删掉的权重（0 表示本来就没有） */
    int removeUserWord(String code, String text) {
        if (code == null || text == null) {
            return 0;
        }
        LinkedHashMap<String, Integer> map = mUserLearned.get(code);
        if (map == null) {
            return 0;
        }
        Integer removed = map.remove(text);
        if (map.isEmpty()) {
            mUserLearned.remove(code);
        }
        if (removed != null && mLearningListener != null) {
            mLearningListener.onUserWordRemoved(code, text);
        }
        return removed == null ? 0 : removed;
    }

    /** 解除屏蔽：允许这个词重新出现、也能重新被学习 */
    boolean unblockWord(String code, String text) {
        if (code == null || text == null) {
            return false;
        }
        boolean removed = mBlockedWords.remove(blockKey(code, text));
        if (removed) {
            rebuildBlockedTexts();
        }
        if (removed && mLearningListener != null) {
            mLearningListener.onBlockedWordRemoved(code, text);
        }
        return removed;
    }

    void clearUserLearned() {
        mUserLearned.clear();
    }

    void clearBlockedWordMemory() {
        mBlockedWords.clear();
        mBlockedTexts.clear();
    }

    /** 由「编码\u0001词」集合重建词面集合（解除屏蔽、裁剪容量后调用） */
    private void rebuildBlockedTexts() {
        mBlockedTexts.clear();
        for (String k : mBlockedWords) {
            int sep = k.indexOf('\u0001');
            if (sep >= 0 && sep + 1 < k.length()) {
                mBlockedTexts.add(k.substring(sep + 1));
            }
        }
    }

    /** 启动时从 settings.db 整表装载用户词 */
    void loadUserWords(List<SettingsDb.Item> items) {
        if (items == null) {
            return;
        }
        for (SettingsDb.Item it : items) {
            if (it == null || it.code == null || it.word == null || it.word.isEmpty()) {
                continue;
            }
            // 清掉历史污染：编码与词对不上的记录直接丢弃（如 ks → 清空）
            if (!codeFitsChineseText(it.code, it.word)) {
                continue;
            }
            // 已删除（屏蔽）的词不再恢复
            if (mBlockedWords.contains(blockKey(it.code, it.word))) {
                continue;
            }
            // 旧版本误存的「单字」用户词直接丢弃
            if (it.word.codePointCount(0, it.word.length()) < 2) {
                continue;
            }
            // 注意：这里不按「内置词库是否已有」删除历史记录。
            // 判定依赖双拼解码，一旦解码歧义就可能把用户自己攒的词误删，代价太大；
            // 内置词拦截只在「新学习」时生效（见 learnUserPhrase）。
            LinkedHashMap<String, Integer> map = mUserLearned.get(it.code);
            if (map == null) {
                map = new LinkedHashMap<>();
                mUserLearned.put(it.code, map);
            }
            map.put(it.word, it.score);
        }
    }

    /** 启动时从 settings.db 整表装载屏蔽词 */
    void loadBlockedWords(List<SettingsDb.Item> items) {
        if (items == null) {
            return;
        }
        for (SettingsDb.Item it : items) {
            if (it != null && it.word != null && !it.word.isEmpty()) {
                // 编码可以为空：屏蔽是词级生效的
                mBlockedWords.add(blockKey(it.code == null ? "" : it.code, it.word));
                mBlockedTexts.add(it.word);
            }
        }
    }

    // ---------------- 候选词删除（屏蔽词） ----------------

    private static String blockKey(String code, String text) {
        return code + '\u0001' + text;
    }

    boolean isBlockedWord(String code, String text) {
        if (text == null || text.isEmpty()) {
            return false;
        }
        // 词级判定：同一个词在任何编码下都算被屏蔽（否则换了打法又出现，用户会认为没生效）
        if (mBlockedTexts.contains(text)) {
            return true;
        }
        return code != null && !code.isEmpty() && mBlockedWords.contains(blockKey(code, text));
    }

    /** 用户在候选窗里删掉的词：从用户词库剔除，并记住不再出现（也不会被再次学习回来） */
    void blockWord(String code, String text) {
        if (code == null || text == null || code.isEmpty() || text.isEmpty()) {
            return;
        }
        mBlockedWords.add(blockKey(code, text));
        mBlockedTexts.add(text);
        LinkedHashMap<String, Integer> map = mUserLearned.get(code);
        if (map != null) {
            map.remove(text);
            if (map.isEmpty()) {
                mUserLearned.remove(code);
            }
        }
        if (mLearningListener != null) {
            mLearningListener.onBlockedWord(code, text);
        }
        while (mBlockedWords.size() > 500) {
            java.util.Iterator<String> it = mBlockedWords.iterator();
            it.next();
            it.remove();
        }
        if (mBlockedWords.size() > 500) {
            // 兜底：裁剪后词面集合重新对齐
            rebuildBlockedTexts();
        }
    }

    /**
     * 英文提示词查询：统一返回小写提示词，优先精确匹配，其次高频前缀，再其次轻量容错匹配
     */
    /** 编码是否只由字母组成（用于判断能不能做拼写容错匹配） */
    private static boolean isLettersOnly(String q) {
        for (int i = 0; i < q.length(); i++) {
            if (!Character.isLetter(q.charAt(i))) {
                return false;
            }
        }
        return true;
    }

    List<Candidate> queryEnglish(String raw) {
        ensureLoaded();
        String q = raw.toLowerCase(Locale.ROOT);
        List<Candidate> out = new ArrayList<>();
        Set<String> seen = new HashSet<>();

        EnEntry exact = mEnLookup.get(q);
        if (exact != null) {
            seen.add(exact.word);
            out.add(new Candidate(exact.word, raw.length(), exact.freq + 500000, false));
        }

        // 前缀匹配：未命中精确词时，将最高频补全词置为第 1 默认候选，方便直接按 Tab 补全
        for (EnEntry e : mEnWords) {
            if (e.word.startsWith(q) && seen.add(e.word)) {
                out.add(new Candidate(e.word, raw.length(), e.freq, false));
                if (out.size() >= 36) {
                    break;
                }
            }
        }

        // 若前缀命中过少，补充轻量拼写容错（编辑距离 <= 1）
        // 注意：编码里带非字母字符（` ' - 等）时不做容错匹配，否则会把 `don\`` 猜成 `don`，
        // 上屏时候选把用户敲的字符吞掉
        if (isLettersOnly(q) && out.size() < 6 && q.length() >= 3) {
            for (EnEntry e : mEnWords) {
                if (Math.abs(e.word.length() - q.length()) <= 1
                        && e.word.charAt(0) == q.charAt(0)
                        && editDistanceAtMostOne(q, e.word)
                        && seen.add(e.word)) {
                    out.add(new Candidate(e.word, raw.length(), e.freq / 2, false));
                    if (out.size() >= 18) {
                        break;
                    }
                }
            }
        }

        // 不再把「用户原串」硬塞进候选表：不是词就不该出现在补全列表里（如 ther）。
        // 只有词库里真实存在的词才会走到上面的精确命中分支。
        return out;
    }

    void learnEnglishWord(String wordLower) {
        if (wordLower == null || wordLower.length() < 2) {
            return;
        }
        EnEntry e = mEnLookup.get(wordLower);
        if (e != null) {
            e.freq += 100;
        } else if (wordLower.matches("[a-z']+")) {
            EnEntry added = new EnEntry(wordLower, 600);
            mEnWords.add(added);
            mEnLookup.put(wordLower, added);
        }
    }

    private boolean editDistanceAtMostOne(String a, String b) {
        int la = a.length();
        int lb = b.length();
        if (Math.abs(la - lb) > 1) return false;
        if (la == lb) {
            int diff = 0;
            for (int i = 0; i < la; i++) {
                if (a.charAt(i) != b.charAt(i) && ++diff > 1) return false;
            }
            return diff == 1;
        }
        String s = la < lb ? a : b;
        String l = la < lb ? b : a;
        int i = 0, j = 0, diffs = 0;
        while (i < s.length() && j < l.length()) {
            if (s.charAt(i) != l.charAt(j)) {
                if (++diffs > 1) return false;
                j++;
            } else {
                i++;
                j++;
            }
        }
        return true;
    }

    // =====================================================================
    // 词库加载：全部来自 res/raw 下的独立数据文件，代码内不含任何词条
    //   zh_dict.gz        词<TAB>拼'音<TAB>频度        （单字与词语）
    //   en_dict.gz        word<TAB>频度
    //   next_suggest.gz   上文词<TAB>联想词1|联想词2|...
    // 数据来源见工程根目录 DICTIONARY.md（rime-ice / FrequencyWords）
    // =====================================================================

    private InputStream openRawGz(String resName) {
        if (mAppContext == null) {
            return null;
        }
        try {
            int id = mAppContext.getResources()
                    .getIdentifier(resName, "raw", mAppContext.getPackageName());
            if (id == 0) {
                return null;
            }
            return new GZIPInputStream(new BufferedInputStream(
                    mAppContext.getResources().openRawResource(id), FORMAT_BUFFER), FORMAT_BUFFER);
        } catch (Exception e) {
            return null;
        }
    }

    private BufferedReader openRawReader(String resName) {
        InputStream is = openRawGz(resName);
        if (is == null) {
            return null;
        }
        try {
            return new BufferedReader(new InputStreamReader(is, "UTF-8"), FORMAT_BUFFER);
        } catch (Exception e) {
            return null;
        }
    }

    private void loadZhDictFile() {
        loadDictFromRaw("zh_dict");
    }

    /** 内置的社区词库（公开语料整理而成），格式与 zh_dict 相同 */
    private void loadCommunityDictFile() {
        loadDictFromRaw("community_dict");
    }

    /**
     * 百科专名词库（由中文维基百科条目名裁剪而来，见 tools/build_wiki_dict.py）。
     * 补上通用词库没有的人名/地名/专有名词，如「祖冲之」「张居正」。
     */
    private void loadWikiNamesFile() {
        loadDictFromRaw("wiki_names");
    }

    private void loadDictFromRaw(String rawName) {
        BufferedReader br = openRawReader(rawName);
        if (br == null) {
            return;
        }
        long t0 = System.currentTimeMillis();
        int before = mPinyinWords.size();
        try {
            String line;
            while ((line = br.readLine()) != null) {
                int t1 = line.indexOf('\t');
                if (t1 <= 0) {
                    continue;
                }
                int t2 = line.indexOf('\t', t1 + 1);
                if (t2 < 0) {
                    continue;
                }
                int freq;
                try {
                    freq = Integer.parseInt(line.substring(t2 + 1).trim());
                } catch (NumberFormatException e) {
                    continue;
                }
                addDictEntry(line.substring(0, t1), line.substring(t1 + 1, t2), freq);
            }
        } catch (Exception ignored) {
        } finally {
            closeQuietly(br);
            android.util.Log.d("ImeEngine", rawName + " loaded in "
                    + (System.currentTimeMillis() - t0) + "ms, keys +"
                    + (mPinyinWords.size() - before));
        }
    }

    private void addDictEntry(String word, String pinyinJoined, int freq) {
        if (word.isEmpty() || pinyinJoined.isEmpty()) {
            return;
        }
        String[] syllables = pinyinJoined.split("'");
        if (syllables.length != word.length()) {
            return;
        }
        for (String s : syllables) {
            if (!s.isEmpty()) {
                mValidPinyins.add(s);
            }
        }
        if (word.length() == 1) {
            List<CharEntry> list = mPinyinChars.get(pinyinJoined);
            if (list == null) {
                list = new ArrayList<>(8);
                mPinyinChars.put(pinyinJoined, list);
            }
            for (CharEntry ce : list) {
                if (ce.ch.equals(word)) {
                    return;
                }
            }
            list.add(new CharEntry(word, Math.max(1, freq)));
            return;
        }
        WordEntry we = new WordEntry(word, pinyinJoined, Math.max(50, freq));
        List<WordEntry> list = mPinyinWords.get(pinyinJoined);
        if (list == null) {
            list = new ArrayList<>(4);
            mPinyinWords.put(pinyinJoined, list);
        }
        list.add(we);
        List<WordEntry> fList = mFirstSyllableWords.get(syllables[0]);
        if (fList == null) {
            fList = new ArrayList<>(8);
            mFirstSyllableWords.put(syllables[0], fList);
        }
        fList.add(we);
    }

    /** 用户导入的词库（如 .scel 转换结果），位于应用私有目录，格式与 zh_dict 相同 */
    private void loadUserDictFile() {
        if (mAppContext == null) {
            return;
        }
        File f = ScelImporter.userDictFile(mAppContext);
        if (!f.exists()) {
            return;
        }
        BufferedReader br = null;
        try {
            br = new BufferedReader(new InputStreamReader(
                    new GZIPInputStream(new FileInputStream(f), FORMAT_BUFFER), "UTF-8"));
            String line;
            while ((line = br.readLine()) != null) {
                int t1 = line.indexOf('\t');
                if (t1 <= 0) {
                    continue;
                }
                int t2 = line.indexOf('\t', t1 + 1);
                if (t2 < 0) {
                    continue;
                }
                int freq;
                try {
                    freq = Integer.parseInt(line.substring(t2 + 1).trim());
                } catch (NumberFormatException e) {
                    continue;
                }
                addDictEntry(line.substring(0, t1), line.substring(t1 + 1, t2), freq);
            }
        } catch (Exception ignored) {
        } finally {
            closeQuietly(br);
        }
    }

    private void loadEnDictFile() {
        BufferedReader br = openRawReader("en_dict");
        if (br == null) {
            return;
        }
        try {
            String line;
            while ((line = br.readLine()) != null) {
                int tab = line.indexOf('\t');
                if (tab <= 0) {
                    continue;
                }
                String word = line.substring(0, tab);
                if (word.isEmpty() || mEnLookup.containsKey(word)) {
                    continue;
                }
                int freq;
                try {
                    freq = Integer.parseInt(line.substring(tab + 1).trim());
                } catch (NumberFormatException e) {
                    continue;
                }
                EnEntry entry = new EnEntry(word, Math.max(10, freq));
                mEnWords.add(entry);
                mEnLookup.put(word, entry);
            }
        } catch (Exception ignored) {
        } finally {
            closeQuietly(br);
        }
    }

    private void loadNextSuggestionsFile() {
        BufferedReader br = openRawReader("next_suggest");
        if (br == null) {
            return;
        }
        try {
            String line;
            while ((line = br.readLine()) != null) {
                int tab = line.indexOf('\t');
                if (tab <= 0) {
                    continue;
                }
                String key = line.substring(0, tab);
                String[] items = line.substring(tab + 1).split("\\|");
                List<String> list = new ArrayList<>(items.length);
                for (String item : items) {
                    if (!item.isEmpty()) {
                        list.add(item);
                    }
                }
                if (!list.isEmpty()) {
                    mNextSuggestions.put(key, list);
                }
            }
        } catch (Exception ignored) {
        } finally {
            closeQuietly(br);
        }
    }

    private void closeQuietly(BufferedReader br) {
        if (br != null) {
            try {
                br.close();
            } catch (Exception ignored) {
            }
        }
    }
}
