package com.zyro.downloader;

import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteOpenHelper;

import java.util.ArrayList;
import java.util.List;

public final class Db extends SQLiteOpenHelper {
    public static final String QUEUED = "QUEUED";
    public static final String DOWNLOADING = "DOWNLOADING";
    public static final String PAUSED = "PAUSED";
    public static final String COMPLETED = "COMPLETED";
    public static final String FAILED = "FAILED";
    public static final String CANCELLED = "CANCELLED";

    public static final class Item {
        public long id;
        public String url = "", filename = "", kind = LinkLogic.OTHER, mime = "";
        public String status = QUEUED, uri = "", error = "", extra = "", debug = "";
        public long total = -1, downloaded = 0, speed = 0, created = 0;

        public int percent() {
            if (total <= 0) return -1;
            return (int) Math.min(100, downloaded * 100 / total);
        }
        public boolean isActive() {
            return QUEUED.equals(status) || DOWNLOADING.equals(status) || PAUSED.equals(status);
        }
    }

    private static Db instance;

    public static synchronized Db get(Context ctx) {
        if (instance == null) instance = new Db(ctx.getApplicationContext());
        return instance;
    }

    private Db(Context ctx) {
        super(ctx, "zyro.db", null, 3);
    }

    @Override public void onCreate(SQLiteDatabase db) {
        db.execSQL("CREATE TABLE downloads(" +
            "id INTEGER PRIMARY KEY AUTOINCREMENT,url TEXT,filename TEXT,kind TEXT,mime TEXT," +
            "status TEXT,uri TEXT,error TEXT,total INTEGER,downloaded INTEGER,speed INTEGER,created INTEGER,extra TEXT,debug TEXT)");
    }

    @Override public void onUpgrade(SQLiteDatabase db, int oldV, int newV) {
        if (oldV < 2) {
            try { db.execSQL("ALTER TABLE downloads ADD COLUMN extra TEXT DEFAULT ''"); }
            catch (Exception ignored) { }
        }
        if (oldV < 3) {
            try { db.execSQL("ALTER TABLE downloads ADD COLUMN debug TEXT DEFAULT ''"); }
            catch (Exception ignored) { }
        }
    }

    private ContentValues values(Item it) {
        ContentValues v = new ContentValues();
        v.put("url", it.url); v.put("filename", it.filename); v.put("kind", it.kind);
        v.put("mime", it.mime); v.put("status", it.status); v.put("uri", it.uri);
        v.put("error", it.error); v.put("total", it.total); v.put("downloaded", it.downloaded);
        v.put("speed", it.speed); v.put("created", it.created); v.put("extra", it.extra);
        v.put("debug", it.debug == null ? "" : it.debug);
        return v;
    }

    public synchronized long insert(Item it) {
        it.created = System.currentTimeMillis();
        it.id = getWritableDatabase().insert("downloads", null, values(it));
        return it.id;
    }

    public synchronized void update(Item it) {
        getWritableDatabase().update("downloads", values(it), "id=?",
            new String[]{String.valueOf(it.id)});
    }

    public synchronized void delete(long id) {
        getWritableDatabase().delete("downloads", "id=?", new String[]{String.valueOf(id)});
    }

    private Item read(Cursor c) {
        Item it = new Item();
        it.id = c.getLong(0); it.url = c.getString(1); it.filename = c.getString(2);
        it.kind = c.getString(3); it.mime = c.getString(4); it.status = c.getString(5);
        it.uri = c.getString(6); it.error = c.getString(7); it.total = c.getLong(8);
        it.downloaded = c.getLong(9); it.speed = c.getLong(10); it.created = c.getLong(11);
        it.extra = c.getColumnCount() > 12 ? c.getString(12) : "";
        it.debug = c.getColumnCount() > 13 && c.getString(13) != null ? c.getString(13) : "";
        if (it.url == null) it.url = "";
        if (it.filename == null) it.filename = "";
        if (it.kind == null) it.kind = LinkLogic.OTHER;
        if (it.mime == null) it.mime = "";
        if (it.uri == null) it.uri = "";
        if (it.error == null) it.error = "";
        if (it.extra == null) it.extra = "";
        if (it.debug == null) it.debug = "";
        return it;
    }

    private static final String COLS = "id,url,filename,kind,mime,status,uri,error,total,downloaded,speed,created,extra,debug";

    public synchronized Item getItem(long id) {
        Cursor c = getReadableDatabase().rawQuery(
            "SELECT " + COLS + " FROM downloads WHERE id=?", new String[]{String.valueOf(id)});
        try { return c.moveToFirst() ? read(c) : null; } finally { c.close(); }
    }

    public synchronized List<Item> list(String filterKind, String search, boolean completedOnly, int limit) {
        return list(filterKind, search, completedOnly, limit, "newest");
    }

    /** filterKind null = all. completedOnly for History. sort: newest/oldest/name/size_desc/size_asc. */
    public synchronized List<Item> list(String filterKind, String search, boolean completedOnly, int limit, String sort) {
        StringBuilder sql = new StringBuilder("SELECT " + COLS + " FROM downloads WHERE 1=1");
        List<String> args = new ArrayList<>();
        if (completedOnly) sql.append(" AND status='COMPLETED'");
        if (filterKind != null) { sql.append(" AND kind=?"); args.add(filterKind); }
        if (search != null && !search.trim().isEmpty()) {
            sql.append(" AND filename LIKE ?");
            args.add("%" + search.trim() + "%");
        }
        sql.append(" ORDER BY ").append(LinkLogic.sortOrderSql(sort));
        if (limit > 0) sql.append(" LIMIT ").append(limit);
        Cursor c = getReadableDatabase().rawQuery(sql.toString(), args.toArray(new String[0]));
        List<Item> out = new ArrayList<>();
        try { while (c.moveToNext()) out.add(read(c)); } finally { c.close(); }
        return out;
    }

    public synchronized boolean hasCompletedUrl(String url) {
        Cursor c = getReadableDatabase().rawQuery(
            "SELECT id FROM downloads WHERE url=? AND status='COMPLETED' LIMIT 1",
            new String[]{url});
        try { return c.moveToFirst(); } finally { c.close(); }
    }

    public synchronized long[] completedStats() {
        Cursor c = getReadableDatabase().rawQuery(
            "SELECT COUNT(*), COALESCE(SUM(total),0) FROM downloads WHERE status='COMPLETED'", null);
        try {
            if (c.moveToFirst()) return new long[]{c.getLong(0), c.getLong(1)};
            return new long[]{0, 0};
        } finally { c.close(); }
    }

    public synchronized boolean hasActiveUrl(String url) {
        Cursor c = getReadableDatabase().rawQuery(
            "SELECT id FROM downloads WHERE url=? AND status IN ('QUEUED','DOWNLOADING','PAUSED') LIMIT 1",
            new String[]{url});
        try { return c.moveToFirst(); } finally { c.close(); }
    }

    /** Same source URL may legitimately have separate audio/video format jobs. */
    public synchronized boolean hasActiveUrl(String url, String extra) {
        Cursor c = getReadableDatabase().rawQuery(
            "SELECT id FROM downloads WHERE url=? AND extra=? AND status IN ('QUEUED','DOWNLOADING','PAUSED') LIMIT 1",
            new String[]{url, extra == null ? "" : extra});
        try { return c.moveToFirst(); } finally { c.close(); }
    }

    public synchronized List<Item> activeItems() {
        Cursor c = getReadableDatabase().rawQuery(
            "SELECT " + COLS + " FROM downloads WHERE status IN ('QUEUED','DOWNLOADING') ORDER BY id DESC", null);
        List<Item> out = new ArrayList<>();
        try { while (c.moveToNext()) out.add(read(c)); } finally { c.close(); }
        return out;
    }

    /** Completed audio in history order, for the audio player queue. */
    public synchronized List<Item> completedAudio() {
        return list(LinkLogic.AUDIO, null, true, 0, "newest");
    }

    /** Downloads left in DOWNLOADING/QUEUED by a killed process become PAUSED so they can resume. */
    public synchronized void recoverInterruptedIfIdle(Context ctx) {
        if (DownloadService.idle()) recoverInterrupted();
    }

    private void recoverInterrupted() {
        ContentValues v = new ContentValues();
        v.put("status", PAUSED);
        v.put("speed", 0);
        getWritableDatabase().update("downloads", v,
            "status IN ('DOWNLOADING','QUEUED')", null);
        ContentValues platform = new ContentValues();
        platform.put("total", -1);
        platform.put("downloaded", 0);
        platform.put("error", "Paused. Platform streams restart from the beginning when resumed.");
        getWritableDatabase().update("downloads", platform,
            "status='PAUSED' AND extra LIKE 'ytdlp:%'", null);
    }
}
