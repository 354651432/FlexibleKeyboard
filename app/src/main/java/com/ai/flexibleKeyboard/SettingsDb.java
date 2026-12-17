package com.ai.flexibleKeyboard;

import android.content.ContentValues;
import android.content.Context;
import android.content.SharedPreferences;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteOpenHelper;
import android.util.Log;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * 输入法全部可配置状态的默认值、用户自定义词、屏蔽词，统一存 SQLite（settings.db）。
 *
 * <p>表结构：
 * <ul>
 *   <li>{@code settings(key, value)}：每个状态一项，键名见 {@link #DEFAULTS}，默认值在
 *       {@link #onCreate} 时整表写入，App 设置页直接改这里；</li>
 *   <li>{@code user_words(code, word, score)}：用户自定义词（编码 + 词 + 学习权重）；</li>
 *   <li>{@code blocked_words(code, word)}：用户删掉（屏蔽）的词。</li>
 * </ul>
 *
 * <p>写入分两档：输入法热路径（学习一个词 / 屏掉一个词）走 {@link #exec} 后台单线程，绝不阻塞按键；
 * 设置页的交互式增删用同步方法，保证改完立刻能读到。
 */
final class SettingsDb extends SQLiteOpenHelper {

    private static final String TAG = "SettingsDb";
    private static final String DB_NAME = "settings.db";
    private static final int DB_VERSION = 4;

    private static final String T_SETTINGS = "settings";
    private static final String T_USER_WORDS = "user_words";
    private static final String T_BLOCKED = "blocked_words";

    // ---------------- 状态键名 ----------------
    /** 中文方案：0=微软双拼 1=全拼 */
    static final String K_FULL_PINYIN = "full_pinyin";
    /** 英文补全开关 */
    static final String K_EN_COMPLETION = "en_completion";
    /** 候选窗跟随光标 */
    static final String K_FOLLOW_CURSOR = "follow_cursor";
    /** 中文全角标点 */
    static final String K_CHINESE_PUNCTUATION = "chinese_punctuation";
    /** 启动时的默认中英模式：1=中文 */
    static final String K_DEFAULT_CHINESE = "default_chinese_mode";
    /** 虚拟键盘按键特效 */
    static final String K_KEY_EFFECTS = "key_effects";
    /** 上屏时在光标处喷火花粒子 */
    static final String K_CURSOR_PARTICLES = "cursor_particles";
    /** 光标移动动效（光标化雷）总开关 */
    static final String K_GLIDE_FX = "glide_fx";
    /** 化雷的纵向张开程度（百分比 0-130） */
    static final String K_GLIDE_VERT = "glide_vert";
    /** 化雷的整体强度（百分比 40-180） */
    static final String K_GLIDE_AMP = "glide_amp";
    /** 化雷总时长（毫秒，380-1400） */
    static final String K_GLIDE_DUR = "glide_dur";
    /** 化雷的电丝数量（4-16） */
    static final String K_GLIDE_THREADS = "glide_threads";
    /** 位移不超过这么多字符宽度时不播动效（0-8） */
    static final String K_GLIDE_MIN_CHARS = "glide_min_chars";
    /** 外观：0=跟随系统 1=浅色 2=深色 */
    static final String K_DARK_MODE = "dark_mode";
    /** 快捷输入：日期格式（索引见 QuickInput.DATE_FORMATS） */
    static final String K_QUICK_DATE = "quick_date_format";
    /** 快捷输入：时间格式 */
    static final String K_QUICK_TIME = "quick_time_format";
    /** 快捷输入：星期格式 */
    static final String K_QUICK_WEEK = "quick_week_format";

    /** 所有状态的默认值（顺序即设置页展示顺序） */
    static final Map<String, String> DEFAULTS;

    static {
        LinkedHashMap<String, String> m = new LinkedHashMap<>();
        m.put(K_FULL_PINYIN, "0");
        m.put(K_EN_COMPLETION, "1");
        m.put(K_FOLLOW_CURSOR, "1");
        m.put(K_CHINESE_PUNCTUATION, "1");
        m.put(K_DEFAULT_CHINESE, "1");
        m.put(K_KEY_EFFECTS, "1");
        m.put(K_CURSOR_PARTICLES, "1");
        // 光标移动动效：默认开启，纵向 55%，强度 100%，760ms，8 根电丝，2 字符以内不动
        m.put(K_GLIDE_FX, "1");
        m.put(K_GLIDE_VERT, "55");
        m.put(K_GLIDE_AMP, "100");
        m.put(K_GLIDE_DUR, "760");
        m.put(K_GLIDE_THREADS, "8");
        m.put(K_GLIDE_MIN_CHARS, "2");
        // 外观默认跟随系统夜间模式
        m.put(K_DARK_MODE, "0");
        // 默认中文日期格式 yyyy年M月d日；时间默认 24 小时制 HH:mm；星期默认 星期一
        m.put(K_QUICK_DATE, "2");
        m.put(K_QUICK_TIME, "4");
        m.put(K_QUICK_WEEK, "0");
        DEFAULTS = Collections.unmodifiableMap(m);
    }

    /** 用户词 / 屏蔽词的一条记录 */
    static final class Item {
        final String code;
        final String word;
        final int score;

        Item(String code, String word, int score) {
            this.code = code;
            this.word = word;
            this.score = score;
        }
    }

    private static volatile SettingsDb sInstance;

    static SettingsDb get(Context context) {
        SettingsDb inst = sInstance;
        if (inst == null) {
            synchronized (SettingsDb.class) {
                inst = sInstance;
                if (inst == null) {
                    inst = new SettingsDb(context.getApplicationContext());
                    sInstance = inst;
                }
            }
        }
        return inst;
    }

    private final ExecutorService mWriter = Executors.newSingleThreadExecutor();
    private volatile SQLiteDatabase mDb;

    private SettingsDb(Context context) {
        super(context, DB_NAME, null, DB_VERSION);
    }

    @Override
    public void onCreate(SQLiteDatabase db) {
        db.execSQL("CREATE TABLE IF NOT EXISTS " + T_SETTINGS + " ("
                + "key TEXT PRIMARY KEY NOT NULL,"
                + "value TEXT NOT NULL DEFAULT '')");
        db.execSQL("CREATE TABLE IF NOT EXISTS " + T_USER_WORDS + " ("
                + "code TEXT NOT NULL,"
                + "word TEXT NOT NULL,"
                + "score INTEGER NOT NULL DEFAULT 0,"
                + "updated_at INTEGER NOT NULL DEFAULT 0,"
                + "PRIMARY KEY(code, word))");
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_user_words_score ON " + T_USER_WORDS + "(score DESC)");
        db.execSQL("CREATE TABLE IF NOT EXISTS " + T_BLOCKED + " ("
                + "code TEXT NOT NULL,"
                + "word TEXT NOT NULL,"
                + "updated_at INTEGER NOT NULL DEFAULT 0,"
                + "PRIMARY KEY(code, word))");
        seedDefaults(db);
    }

    /**
     * 升级时不再 DROP 表（旧实现会把用户词库和调频历史全清掉）：
     * 只补建缺失的表并补齐新增的状态默认值。
     */
    @Override
    public void onUpgrade(SQLiteDatabase db, int oldVersion, int newVersion) {
        try {
            db.execSQL("CREATE TABLE IF NOT EXISTS " + T_SETTINGS + " ("
                    + "key TEXT PRIMARY KEY NOT NULL, value TEXT NOT NULL DEFAULT '')");
            db.execSQL("CREATE TABLE IF NOT EXISTS " + T_USER_WORDS + " ("
                    + "code TEXT NOT NULL, word TEXT NOT NULL,"
                    + "score INTEGER NOT NULL DEFAULT 0, updated_at INTEGER NOT NULL DEFAULT 0,"
                    + "PRIMARY KEY(code, word))");
            db.execSQL("CREATE TABLE IF NOT EXISTS " + T_BLOCKED + " ("
                    + "code TEXT NOT NULL, word TEXT NOT NULL,"
                    + "updated_at INTEGER NOT NULL DEFAULT 0, PRIMARY KEY(code, word))");
            seedDefaults(db);
            if (oldVersion < 4) {
                purgeQuickBlockedRows(db);
            }
            if (oldVersion < 3) {
                // v3 起时间默认用「12点52分」这种写法：只迁移仍停在旧默认 HH:mm(0) 的记录
                db.execSQL("UPDATE " + T_SETTINGS + " SET value='4'"
                        + " WHERE key=? AND value='0'", new Object[]{K_QUICK_TIME});
            }
            if (oldVersion < 2) {
                // v1 的日期格式默认是 yyyy-MM-dd(0)，v2 起改为中文格式(2)：
                // 只迁移仍在旧默认值上的记录，用户自己挑过的不动
                db.execSQL("UPDATE " + T_SETTINGS + " SET value='2'"
                        + " WHERE key=? AND value='0'", new Object[]{K_QUICK_DATE});
            }
        } catch (Exception e) {
            Log.w(TAG, "onUpgrade 补表失败", e);
        }
    }

    /**
     * 快捷输入（日期/时间/星期）是动态候选，不该出现在屏蔽词里。
     * 老版本删过它们时会写进 blocked_words，这里把触发编码下的历史脏数据清掉。
     */
    private static void purgeQuickBlockedRows(SQLiteDatabase db) {
        try {
            String[] codes = {"riqi", "shijian", "xingqi", "jintian", "zuotian", "mingtian",
                    "uijm", "x;qi", "jntm", "zotm", "m;tm"};
            StringBuilder in = new StringBuilder();
            for (int i = 0; i < codes.length; i++) {
                if (i > 0) {
                    in.append(',');
                }
                in.append('?');
            }
            Object[] args = new Object[codes.length];
            System.arraycopy(codes, 0, args, 0, codes.length);
            db.execSQL("DELETE FROM " + T_BLOCKED + " WHERE code IN (" + in + ")", args);
        } catch (Exception e) {
            Log.w(TAG, "清理快捷输入屏蔽记录失败", e);
        }
    }

    /** 把默认值补齐（已存在的键不动，保证用户改过的值不被覆盖） */
    private static void seedDefaults(SQLiteDatabase db) {
        for (Map.Entry<String, String> e : DEFAULTS.entrySet()) {
            ContentValues cv = new ContentValues();
            cv.put("key", e.getKey());
            cv.put("value", e.getValue());
            db.insertWithOnConflict(T_SETTINGS, null, cv, SQLiteDatabase.CONFLICT_IGNORE);
        }
    }

    private SQLiteDatabase db() {
        SQLiteDatabase d = mDb;
        if (d == null) {
            synchronized (this) {
                d = mDb;
                if (d == null) {
                    d = getWritableDatabase();
                    mDb = d;
                }
            }
        }
        return d;
    }

    private void exec(Runnable task) {
        try {
            mWriter.execute(task);
        } catch (Exception e) {
            Log.w(TAG, "后台写任务提交失败", e);
        }
    }

    // ------------------------------------------------------------------ 状态

    /** 取一个状态值（不存在时回退到 {@link #DEFAULTS}，再没有就返回空串）。 */
    String get(String key) {
        String def = DEFAULTS.containsKey(key) ? DEFAULTS.get(key) : "";
        Cursor c = null;
        try {
            c = db().query(T_SETTINGS, new String[]{"value"}, "key=?",
                    new String[]{key}, null, null, null, "1");
            if (c != null && c.moveToFirst()) {
                String v = c.getString(0);
                if (v != null) {
                    return v;
                }
            }
        } catch (Exception e) {
            Log.w(TAG, "读取状态失败: " + key, e);
        } finally {
            if (c != null) {
                c.close();
            }
        }
        return def;
    }

    boolean getBool(String key) {
        return "1".equals(get(key));
    }

    int getInt(String key) {
        try {
            return Integer.parseInt(get(key));
        } catch (Exception e) {
            return 0;
        }
    }

    /** 同步写一个状态（设置页用，写完立即可读）。 */
    void set(String key, String value) {
        try {
            ContentValues cv = new ContentValues();
            cv.put("key", key);
            cv.put("value", value == null ? "" : value);
            db().insertWithOnConflict(T_SETTINGS, null, cv, SQLiteDatabase.CONFLICT_REPLACE);
        } catch (Exception e) {
            Log.w(TAG, "写入状态失败: " + key, e);
        }
    }

    void setBool(String key, boolean value) {
        set(key, value ? "1" : "0");
    }

    /** 服务端热路径用：异步写状态，不阻塞按键 */
    void setBoolAsync(final String key, final boolean value) {
        exec(new Runnable() {
            @Override
            public void run() {
                set(key, value ? "1" : "0");
            }
        });
    }

    /** 全部状态快照（设置页展示用） */
    Map<String, String> snapshot() {
        LinkedHashMap<String, String> out = new LinkedHashMap<>();
        out.putAll(DEFAULTS);
        Cursor c = null;
        try {
            c = db().query(T_SETTINGS, new String[]{"key", "value"}, null, null, null, null, null);
            while (c != null && c.moveToNext()) {
                out.put(c.getString(0), c.getString(1));
            }
        } catch (Exception e) {
            Log.w(TAG, "读取状态快照失败", e);
        } finally {
            if (c != null) {
                c.close();
            }
        }
        return out;
    }

    // ------------------------------------------------------------ 用户自定义词

    List<Item> listUserWords(int limit) {
        return queryItems(T_USER_WORDS, limit);
    }

    int countUserWords() {
        return count(T_USER_WORDS);
    }

    /** 输入法启动时整表装载（用户词一般几十~几百条，直接同步读） */
    List<Item> loadUserWords() {
        return queryItems(T_USER_WORDS, 0);
    }

    void putUserWord(final String code, final String word, final int score) {
        if (code == null || word == null || code.isEmpty() || word.isEmpty()) {
            return;
        }
        exec(new Runnable() {
            @Override
            public void run() {
                putUserWordNow(code, word, score);
            }
        });
    }

    void putUserWordNow(String code, String word, int score) {
        try {
            ContentValues cv = new ContentValues();
            cv.put("code", code);
            cv.put("word", word);
            cv.put("score", score);
            cv.put("updated_at", System.currentTimeMillis());
            db().insertWithOnConflict(T_USER_WORDS, null, cv, SQLiteDatabase.CONFLICT_REPLACE);
        } catch (Exception e) {
            Log.w(TAG, "写入用户词失败", e);
        }
    }

    void deleteUserWord(final String code, final String word) {
        exec(new Runnable() {
            @Override
            public void run() {
                deleteUserWordNow(code, word);
            }
        });
    }

    void deleteUserWordNow(String code, String word) {
        try {
            db().delete(T_USER_WORDS, "code=? AND word=?", new String[]{code, word});
        } catch (Exception e) {
            Log.w(TAG, "删除用户词失败", e);
        }
    }

    void clearUserWords() {
        try {
            db().delete(T_USER_WORDS, null, null);
        } catch (Exception e) {
            Log.w(TAG, "清空用户词失败", e);
        }
    }

    // -------------------------------------------------------------- 屏蔽词

    List<Item> listBlockedWords(int limit) {
        return queryItems(T_BLOCKED, limit);
    }

    int countBlockedWords() {
        return count(T_BLOCKED);
    }

    List<Item> loadBlockedWords() {
        return queryItems(T_BLOCKED, 0);
    }

    void putBlockedWord(final String code, final String word) {
        if (code == null || word == null || code.isEmpty() || word.isEmpty()) {
            return;
        }
        exec(new Runnable() {
            @Override
            public void run() {
                putBlockedWordNow(code, word);
            }
        });
    }

    void putBlockedWordNow(String code, String word) {
        try {
            ContentValues cv = new ContentValues();
            cv.put("code", code);
            cv.put("word", word);
            cv.put("updated_at", System.currentTimeMillis());
            db().insertWithOnConflict(T_BLOCKED, null, cv, SQLiteDatabase.CONFLICT_REPLACE);
        } catch (Exception e) {
            Log.w(TAG, "写入屏蔽词失败", e);
        }
    }

    void deleteBlockedWord(final String code, final String word) {
        exec(new Runnable() {
            @Override
            public void run() {
                deleteBlockedWordNow(code, word);
            }
        });
    }

    void deleteBlockedWordNow(String code, String word) {
        try {
            db().delete(T_BLOCKED, "code=? AND word=?", new String[]{code, word});
        } catch (Exception e) {
            Log.w(TAG, "删除屏蔽词失败", e);
        }
    }

    void clearBlockedWords() {
        try {
            db().delete(T_BLOCKED, null, null);
        } catch (Exception e) {
            Log.w(TAG, "清空屏蔽词失败", e);
        }
    }

    // ---------------------------------------------------------------- 内部

    private List<Item> queryItems(String table, int limit) {
        List<Item> out = new ArrayList<>();
        Cursor c = null;
        try {
            String orderColumn = T_USER_WORDS.equals(table) ? "score DESC, updated_at DESC" : "updated_at DESC";
            String limitArg = limit > 0 ? String.valueOf(limit) : null;
            String[] cols = T_USER_WORDS.equals(table)
                    ? new String[]{"code", "word", "score"} : new String[]{"code", "word", "0 AS score"};
            c = db().query(table, cols, null, null, null, null, orderColumn, limitArg);
            while (c.moveToNext()) {
                out.add(new Item(c.getString(0), c.getString(1), c.getInt(2)));
            }
        } catch (Exception e) {
            Log.w(TAG, "查询失败: " + table, e);
        } finally {
            if (c != null) {
                c.close();
            }
        }
        return out;
    }

    private int count(String table) {
        Cursor c = null;
        try {
            c = db().rawQuery("SELECT COUNT(*) FROM " + table, null);
            if (c.moveToFirst()) {
                return c.getInt(0);
            }
        } catch (Exception e) {
            Log.w(TAG, "统计失败: " + table, e);
        } finally {
            if (c != null) {
                c.close();
            }
        }
        return 0;
    }

    /**
     * 老版本把状态和词库存在 SharedPreferences（{@code flexible_ime_prefs}）里，
     * 首次升级到这里时整批搬进 SQLite，搬完写标记，之后不再读 prefs。
     */
    void migrateFromPrefs(SharedPreferences prefs) {
        if (prefs == null || "1".equals(get("migrated_prefs"))) {
            return;
        }
        // 同步执行：调用方（输入法后台加载线程）紧接着就要从 SQLite 装词库，
        // 迁移必须在此之前完成，否则升级后第一次启动会读不到旧词库
        migrateFromPrefsNow(prefs);
    }

    private void migrateFromPrefsNow(SharedPreferences prefs) {
        try {
            if ("1".equals(get("migrated_prefs"))) {
                return;
            }
            // 状态
            putIfPresent("full_pinyin_v1", K_FULL_PINYIN, prefs);
            putIfPresent("en_completion_v1", K_EN_COMPLETION, prefs);

            // 用户词：code:word:score;code:word:score
            String uw = prefs.getString("user_words_v1", "");
            if (uw != null && !uw.isEmpty()) {
                for (String item : uw.split(";")) {
                    String[] p = item.split(":");
                    if (p.length != 3) {
                        continue;
                    }
                    try {
                        putUserWordNow(p[0], p[1], Integer.parseInt(p[2]));
                    } catch (NumberFormatException ignored) {
                    }
                }
            }
            // 屏蔽词：code\u0001word;code\u0001word
            String bw = prefs.getString("blocked_words_v1", "");
            if (bw != null && !bw.isEmpty()) {
                for (String item : bw.split(";")) {
                    int sep = item.indexOf('\u0001');
                    if (sep > 0 && sep < item.length() - 1) {
                        putBlockedWordNow(item.substring(0, sep), item.substring(sep + 1));
                    }
                }
            }
            set("migrated_prefs", "1");
            Log.i(TAG, "SharedPreferences 已迁移到 settings.db");
        } catch (Exception e) {
            Log.w(TAG, "迁移 prefs 失败", e);
        }
    }

    private void putIfPresent(String prefKey, String settingKey, SharedPreferences prefs) {
        try {
            if (prefs.contains(prefKey)) {
                set(settingKey, prefs.getBoolean(prefKey, getBool(settingKey)) ? "1" : "0");
            }
        } catch (Exception ignored) {
        }
    }
}