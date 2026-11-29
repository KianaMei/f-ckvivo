package dev.xhook.nav;

import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteOpenHelper;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import dev.xhook.Runtime;

/**
 * 永久浏览历史 SQLite 仓库（无条数上限，持久保存在宿主私有目录
 * {@code databases/xhook_browsing_history.db}）。
 *
 * <p>设计要点：</p>
 * <ul>
 *   <li>开启 WAL 模式，读写并发不阻塞 X 主线程；所有写入通过单线程后台守护执行器串行落盘；</li>
 *   <li>以 {@code UNIQUE(kind, item_key)} 做原位去重置顶：重复浏览仅刷新 {@code visited_at}
 *       并递增 {@code visit_count}，且通过 {@code CASE} 保留已有的作者名、句柄与正文摘要，
 *       避免从历史列表按 {@code FromId} 跳回原帖时冲掉已保存的正文摘要；</li>
 *   <li>支持全量无限期检索（按作者/句柄/正文/链接关键字）与分页加载，上万条记录仍毫秒级响应。</li>
 * </ul>
 */
public final class HistoryStore {
    public static final String DB_NAME = "xhook_browsing_history.db";
    private static final int DB_VERSION = 1;

    private static final String UPSERT_SQL =
            "INSERT INTO history(kind, item_key, url, author_name, author_handle, snippet, visited_at, visit_count) "
                    + "VALUES (?, ?, ?, ?, ?, ?, ?, 1) "
                    + "ON CONFLICT(kind, item_key) DO UPDATE SET "
                    + "url = CASE "
                    + "  WHEN excluded.url != '' AND excluded.url NOT LIKE '%/i/status/%' "
                    + "       AND (history.url = '' OR history.url LIKE '%/i/status/%') THEN excluded.url "
                    + "  WHEN history.url = '' THEN excluded.url "
                    + "  ELSE history.url END, "
                    + "author_name = CASE WHEN excluded.author_name != '' THEN excluded.author_name ELSE history.author_name END, "
                    + "author_handle = CASE WHEN excluded.author_handle != '' THEN excluded.author_handle ELSE history.author_handle END, "
                    + "snippet = CASE WHEN excluded.snippet != '' THEN excluded.snippet ELSE history.snippet END, "
                    + "visited_at = excluded.visited_at, "
                    + "visit_count = history.visit_count + 1";

    private static volatile HistoryStore instance;
    private final DbHelper helper;
    private final ExecutorService io = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "XHook-HistoryIO");
        t.setDaemon(true);
        return t;
    });

    private HistoryStore(Context appContext) {
        Context safe = appContext.getApplicationContext() != null
                ? appContext.getApplicationContext() : appContext;
        this.helper = new DbHelper(safe);
    }

    public static HistoryStore get(Context context) {
        HistoryStore current = instance;
        if (current != null) {
            return current;
        }
        synchronized (HistoryStore.class) {
            if (instance == null && context != null) {
                instance = new HistoryStore(context);
            }
            return instance;
        }
    }

    public ExecutorService executor() {
        return io;
    }

    /** 异步永久写入/去重置顶（绝不阻塞 X UI 线程）。 */
    public void recordAsync(HistoryRecord record) {
        if (record == null || record.itemKey.isEmpty() || record.url.isEmpty()) {
            return;
        }
        io.execute(() -> recordSync(record));
    }

    public void recordSync(HistoryRecord record) {
        if (record == null || record.itemKey.isEmpty() || record.url.isEmpty()) {
            return;
        }
        try {
            SQLiteDatabase db = helper.getWritableDatabase();
            db.execSQL(UPSERT_SQL, new Object[]{
                    record.kind,
                    record.itemKey,
                    record.url,
                    record.authorName,
                    record.authorHandle,
                    record.snippet,
                    record.visitedAt
            });
        } catch (Throwable throwable) {
            Runtime.error("HistoryStore record failed", throwable);
        }
    }

    /** 分页查询（{@code kindFilter} 为 null/空表示全部；{@code keyword} 匹配作者/句柄/正文/链接）。 */
    public List<HistoryRecord> query(String kindFilter, String keyword, int limit, int offset) {
        List<HistoryRecord> out = new ArrayList<>();
        try {
            SQLiteDatabase db = helper.getReadableDatabase();
            StringBuilder where = new StringBuilder();
            List<String> args = new ArrayList<>();
            buildWhere(kindFilter, keyword, where, args);

            String sql = "SELECT id, kind, item_key, url, author_name, author_handle, snippet, visited_at, visit_count "
                    + "FROM history"
                    + (where.length() > 0 ? " WHERE " + where : "")
                    + " ORDER BY visited_at DESC, id DESC LIMIT ? OFFSET ?";
            args.add(String.valueOf(Math.max(1, limit)));
            args.add(String.valueOf(Math.max(0, offset)));

            try (Cursor c = db.rawQuery(sql, args.toArray(new String[0]))) {
                while (c.moveToNext()) {
                    out.add(new HistoryRecord(
                            c.getLong(0),
                            c.getString(1),
                            c.getString(2),
                            c.getString(3),
                            c.getString(4),
                            c.getString(5),
                            c.getString(6),
                            c.getLong(7),
                            c.getInt(8)));
                }
            }
        } catch (Throwable throwable) {
            Runtime.error("HistoryStore query failed", throwable);
            return Collections.emptyList();
        }
        return out;
    }

    public int count(String kindFilter, String keyword) {
        try {
            SQLiteDatabase db = helper.getReadableDatabase();
            StringBuilder where = new StringBuilder();
            List<String> args = new ArrayList<>();
            buildWhere(kindFilter, keyword, where, args);
            String sql = "SELECT COUNT(*) FROM history"
                    + (where.length() > 0 ? " WHERE " + where : "");
            try (Cursor c = db.rawQuery(sql, args.toArray(new String[0]))) {
                if (c.moveToFirst()) {
                    return c.getInt(0);
                }
            }
        } catch (Throwable throwable) {
            Runtime.error("HistoryStore count failed", throwable);
        }
        return 0;
    }

    public void deleteById(long id) {
        try {
            SQLiteDatabase db = helper.getWritableDatabase();
            db.delete("history", "id = ?", new String[]{String.valueOf(id)});
        } catch (Throwable throwable) {
            Runtime.error("HistoryStore delete failed", throwable);
        }
    }

    public void clearAll() {
        try {
            SQLiteDatabase db = helper.getWritableDatabase();
            db.delete("history", null, null);
        } catch (Throwable throwable) {
            Runtime.error("HistoryStore clear failed", throwable);
        }
    }

    private static void buildWhere(String kindFilter,
                                   String keyword,
                                   StringBuilder where,
                                   List<String> args) {
        if (kindFilter != null && !kindFilter.isEmpty()) {
            where.append("kind = ?");
            args.add(kindFilter);
        }
        if (keyword != null) {
            String kw = keyword.trim();
            if (!kw.isEmpty()) {
                if (where.length() > 0) {
                    where.append(" AND ");
                }
                String like = "%" + escapeLike(kw) + "%";
                where.append("(author_name LIKE ? ESCAPE '\\' "
                        + "OR author_handle LIKE ? ESCAPE '\\' "
                        + "OR snippet LIKE ? ESCAPE '\\' "
                        + "OR url LIKE ? ESCAPE '\\')");
                args.add(like);
                args.add(like);
                args.add(like);
                args.add(like);
            }
        }
    }

    private static String escapeLike(String raw) {
        return raw.replace("\\", "\\\\")
                .replace("%", "\\%")
                .replace("_", "\\_");
    }

    private static final class DbHelper extends SQLiteOpenHelper {
        DbHelper(Context context) {
            super(context, DB_NAME, null, DB_VERSION);
            setWriteAheadLoggingEnabled(true);
        }

        @Override
        public void onCreate(SQLiteDatabase db) {
            db.execSQL("CREATE TABLE IF NOT EXISTS history ("
                    + "id INTEGER PRIMARY KEY AUTOINCREMENT, "
                    + "kind TEXT NOT NULL, "
                    + "item_key TEXT NOT NULL, "
                    + "url TEXT NOT NULL, "
                    + "author_name TEXT NOT NULL DEFAULT '', "
                    + "author_handle TEXT NOT NULL DEFAULT '', "
                    + "snippet TEXT NOT NULL DEFAULT '', "
                    + "visited_at INTEGER NOT NULL, "
                    + "visit_count INTEGER NOT NULL DEFAULT 1, "
                    + "UNIQUE(kind, item_key)"
                    + ")");
            db.execSQL("CREATE INDEX IF NOT EXISTS idx_history_visited "
                    + "ON history(visited_at DESC, id DESC)");
            db.execSQL("CREATE INDEX IF NOT EXISTS idx_history_kind_visited "
                    + "ON history(kind, visited_at DESC, id DESC)");
        }

        @Override
        public void onUpgrade(SQLiteDatabase db, int oldVersion, int newVersion) {
        }
    }
}
