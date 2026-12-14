package com.ai.flexibleKeyboard;

import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteOpenHelper;
import android.util.Log;

import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * 候选词动态调频记录（SQLite 持久化）。
 *
 * <p>参考主流拼音输入法的调频规则：
 * <ul>
 *   <li>同一编码下最近一次上屏的词，下次直接置顶（记忆上屏）；</li>
 *   <li>累计上屏次数越多，加权越高；</li>
 *   <li>近期使用过的词额外加权，长期不用自然回落；</li>
 *   <li>记录上一次选择的位次，用于「记得上次在第几个」的场景。</li>
 * </ul>
 *
 * <p>数据落在 {@code files/picks.db}，与内存缓存同步；写盘走单线程后台队列，不阻塞输入。
 */
final class PickHistoryDb extends SQLiteOpenHelper {

    private static final String DB_NAME = "picks.db";
    private static final int DB_VERSION = 1;
    private static final String TAG = "PickHistoryDb";
    private static final String TABLE = "picks";
    private static final int MAX_ROWS = 30000;
    /** 内存缓存里的编码数上限（DB 会 prune，内存也要跟上，否则长期使用只增不减） */
    private static final int MAX_CACHE_CODES = 4000;

    static final class Rec {
        int cnt;
        long lastAt;
        int lastPos;

        Rec(int cnt, long lastAt, int lastPos) {
            this.cnt = cnt;
            this.lastAt = lastAt;
            this.lastPos = lastPos;
        }
    }

    private static volatile PickHistoryDb sInstance;

    static PickHistoryDb get(Context context) {
        PickHistoryDb inst = sInstance;
        if (inst == null) {
            synchronized (PickHistoryDb.class) {
                inst = sInstance;
                if (inst == null) {
                    inst = new PickHistoryDb(context.getApplicationContext());
                    sInstance = inst;
                }
            }
        }
        return inst;
    }

    /** code -> (word -> Rec)，按插入顺序做 FIFO 淘汰，防止长期使用只增不减 */
    private final Map<String, Map<String, Rec>> mCache = new java.util.LinkedHashMap<>();
    private final ExecutorService mWriter = Executors.newSingleThreadExecutor();
    private volatile boolean mCacheLoaded = false;
    private volatile SQLiteDatabase mDb;
    /** 上屏计数：每写 N 次才做一次 COUNT(*) 判断是否需要 prune，避免每次选词都全表扫描 */
    private int mWritesSincePrune = 0;
    private static final int PRUNE_CHECK_EVERY = 128;

    private PickHistoryDb(Context context) {
        super(context, DB_NAME, null, DB_VERSION);
    }

    @Override
    public void onCreate(SQLiteDatabase db) {
        db.execSQL("CREATE TABLE IF NOT EXISTS " + TABLE + " ("
                + "code TEXT NOT NULL,"
                + "word TEXT NOT NULL,"
                + "cnt INTEGER NOT NULL DEFAULT 0,"
                + "last_at INTEGER NOT NULL DEFAULT 0,"
                + "last_pos INTEGER NOT NULL DEFAULT 0,"
                + "PRIMARY KEY(code, word))");
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_picks_last ON " + TABLE + "(last_at)");
    }

    @Override
    public void onUpgrade(SQLiteDatabase db, int oldVersion, int newVersion) {
        // 不再 DROP：调频历史属于用户数据，宁可保留旧表结构也不整表清空
        try {
            db.execSQL("CREATE TABLE IF NOT EXISTS " + TABLE + " ("
                    + "code TEXT NOT NULL,"
                    + "word TEXT NOT NULL,"
                    + "cnt INTEGER NOT NULL DEFAULT 0,"
                    + "last_at INTEGER NOT NULL DEFAULT 0,"
                    + "last_pos INTEGER NOT NULL DEFAULT 0,"
                    + "PRIMARY KEY(code, word))");
            db.execSQL("CREATE INDEX IF NOT EXISTS idx_picks_last ON " + TABLE + "(last_at)");
        } catch (Exception e) {
            Log.w(TAG, "onUpgrade 失败", e);
        }
    }

    private SQLiteDatabase db() {
        if (mDb == null) {
            synchronized (this) {
                if (mDb == null) {
                    mDb = getWritableDatabase();
                }
            }
        }
        return mDb;
    }

    /** 预热：把历史记录读进内存缓存（供输入线程零延迟查询）。 */
    void warmUp() {
        if (mCacheLoaded) {
            return;
        }
        synchronized (mCache) {
            if (mCacheLoaded) {
                return;
            }
            Cursor c = null;
            try {
                c = db().query(TABLE,
                        new String[]{"code", "word", "cnt", "last_at", "last_pos"},
                        null, null, null, null, "last_at DESC", String.valueOf(MAX_ROWS));
                while (c.moveToNext()) {
                    String code = c.getString(0);
                    String word = c.getString(1);
                    Map<String, Rec> m = mCache.get(code);
                    if (m == null) {
                        m = new HashMap<>(4);
                        mCache.put(code, m);
                    }
                    m.put(word, new Rec(c.getInt(2), c.getLong(3), c.getInt(4)));
                }
            } catch (Exception ignored) {
                // 读失败不影响输入，退化为无历史记录
            } finally {
                if (c != null) {
                    c.close();
                }
            }
            mCacheLoaded = true;
        }
    }

    /** 取某编码下的历史记录集合（返回快照，绝不把内部可变 Map 暴露给调用方）。 */
    Map<String, Rec> forCode(String code) {
        warmUp();
        synchronized (mCache) {
            Map<String, Rec> m = mCache.get(code);
            if (m == null || m.isEmpty()) {
                return java.util.Collections.<String, Rec>emptyMap();
            }
            return new HashMap<>(m);
        }
    }

    /** 某编码下最近一次上屏的词（用于置顶），没有则 null。 */
    String latestWord(String code) {
        Map<String, Rec> m = forCode(code);
        String best = null;
        long bestAt = -1;
        for (Map.Entry<String, Rec> e : m.entrySet()) {
            if (e.getValue().lastAt > bestAt) {
                bestAt = e.getValue().lastAt;
                best = e.getKey();
            }
        }
        return best;
    }

    /** 记录一次上屏：次数 +1，刷新时间与位次，并异步落库。 */
    void record(final String code, final String word, final int pos) {
        if (code == null || code.isEmpty() || word == null || word.isEmpty()) {
            return;
        }
        final long now = System.currentTimeMillis();
        synchronized (mCache) {
            Map<String, Rec> m = mCache.get(code);
            if (m == null) {
                m = new HashMap<>(4);
                mCache.put(code, m);
            }
            Rec r = m.get(word);
            if (r == null) {
                m.put(word, new Rec(1, now, pos));
            } else {
                r.cnt++;
                r.lastAt = now;
                r.lastPos = pos;
            }
            // 内存缓存也做上限保护：超了就丢掉最早进来的编码（DB 里仍然保留，回查时会再装回来）
            while (mCache.size() > MAX_CACHE_CODES) {
                java.util.Iterator<String> it = mCache.keySet().iterator();
                if (!it.hasNext()) {
                    break;
                }
                it.next();
                it.remove();
            }
        }
        mWriter.execute(() -> {
            try {
                // 一条 SQL 完成「次数 +1 / 刷新时间 / 记录位次」；没命中再插入
                db().execSQL("UPDATE " + TABLE
                                + " SET cnt = cnt + 1, last_at = ?, last_pos = ? WHERE code = ? AND word = ?",
                        new Object[]{now, pos, code, word});
                Cursor hit = null;
                int rows;
                try {
                    hit = db().rawQuery("SELECT changes()", null);
                    rows = hit.moveToFirst() ? hit.getInt(0) : 0;
                } finally {
                    if (hit != null) {
                        hit.close();
                    }
                }
                if (rows == 0) {
                    ContentValues ins = new ContentValues();
                    ins.put("code", code);
                    ins.put("word", word);
                    ins.put("cnt", 1);
                    ins.put("last_at", now);
                    ins.put("last_pos", pos);
                    db().insertWithOnConflict(TABLE, null, ins,
                            SQLiteDatabase.CONFLICT_IGNORE);
                }
                if (++mWritesSincePrune >= PRUNE_CHECK_EVERY) {
                    mWritesSincePrune = 0;
                    pruneIfNeeded();
                }
            } catch (Exception e) {
                Log.w(TAG, "记录调频失败", e);
            }
        });
    }

    private void pruneIfNeeded() {
        try {
            Cursor c = db().rawQuery("SELECT COUNT(*) FROM " + TABLE, null);
            int n = 0;
            if (c.moveToFirst()) {
                n = c.getInt(0);
            }
            c.close();
            if (n > MAX_ROWS) {
                db().execSQL("DELETE FROM " + TABLE + " WHERE rowid IN (SELECT rowid FROM "
                        + TABLE + " ORDER BY last_at ASC LIMIT " + (n - MAX_ROWS) + ")");
            }
        } catch (Exception ignored) {
        }
    }

    /** 清空所有调频记录（设置页/调试用）。 */
    /** 忘掉某条调频记录：词被删除/屏蔽后，别再靠历史权重把它顶回候选前面 */
    void forget(final String code, final String word) {
        if (word == null || word.isEmpty()) {
            return;
        }
        synchronized (mCache) {
            if (code != null && !code.isEmpty()) {
                Map<String, Rec> m = mCache.get(code);
                if (m != null) {
                    m.remove(word);
                }
            } else {
                for (Map<String, Rec> m : mCache.values()) {
                    m.remove(word);
                }
            }
        }
        mWriter.execute(() -> {
            try {
                if (code != null && !code.isEmpty()) {
                    db().delete(TABLE, "code=? AND word=?", new String[]{code, word});
                } else {
                    db().delete(TABLE, "word=?", new String[]{word});
                }
            } catch (Exception e) {
                Log.w(TAG, "清除调频失败", e);
            }
        });
    }

    void clearAll() {
        synchronized (mCache) {
            mCache.clear();
        }
        mWriter.execute(() -> {
            try {
                db().delete(TABLE, null, null);
            } catch (Exception ignored) {
            }
        });
    }
}