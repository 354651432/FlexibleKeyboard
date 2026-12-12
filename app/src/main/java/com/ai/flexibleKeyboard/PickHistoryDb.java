package com.ai.flexibleKeyboard;

import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteOpenHelper;

import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * 候选词动态调频记录（SQLite 持久化）。
 *
 * <p>参考搜狗输入法的调频规则：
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
    private static final String TABLE = "picks";
    private static final int MAX_ROWS = 30000;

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

    /** code -> (word -> Rec) */
    private final Map<String, Map<String, Rec>> mCache = new HashMap<>();
    private final ExecutorService mWriter = Executors.newSingleThreadExecutor();
    private volatile boolean mCacheLoaded = false;
    private SQLiteDatabase mDb;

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
        db.execSQL("DROP TABLE IF EXISTS " + TABLE);
        onCreate(db);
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

    /** 取某编码下的历史记录集合（可能为空，永不为 null）。 */
    Map<String, Rec> forCode(String code) {
        warmUp();
        Map<String, Rec> m;
        synchronized (mCache) {
            m = mCache.get(code);
        }
        return m != null ? m : java.util.Collections.<String, Rec>emptyMap();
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
        }
        mWriter.execute(() -> {
            try {
                ContentValues upd = new ContentValues();
                upd.put("last_at", now);
                upd.put("last_pos", pos);
                int rows = db().update(TABLE, upd, "code=? AND word=?",
                        new String[]{code, word});
                if (rows == 0) {
                    ContentValues ins = new ContentValues();
                    ins.put("code", code);
                    ins.put("word", word);
                    ins.put("cnt", 1);
                    ins.put("last_at", now);
                    ins.put("last_pos", pos);
                    db().insertWithOnConflict(TABLE, null, ins,
                            SQLiteDatabase.CONFLICT_IGNORE);
                } else {
                    db().execSQL("UPDATE " + TABLE + " SET cnt = cnt + 1 WHERE code=? AND word=?",
                            new Object[]{code, word});
                }
                pruneIfNeeded();
            } catch (Exception ignored) {
                // 落库失败仅影响持久化，内存调频仍生效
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