package app.kankantv.player;

import android.content.Context;
import android.content.SharedPreferences;
import android.database.Cursor;
import android.database.DatabaseUtils;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteStatement;
import android.net.Network;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.regex.Pattern;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/** A local outbox for completed HTTP checks. Playback and channel metadata never enter it. */
final class AutoReports {
    private static final String FILE = "http-outbox.db";
    private static final long WEEK = 7L * 86400000;
    private static final int LIMIT = 28000;
    private static final int BATCH = 2000;
    private static final Pattern HASH = Pattern.compile("[a-f0-9]{64}");
    private static final AtomicBoolean sending = new AtomicBoolean();
    private static final AtomicLong generation = new AtomicLong();

    private AutoReports() {}

    // A change of destination must never reroute a previously authorized packet.
    private static final class Route {
        final boolean home;
        final String scope, profile, region, carrier;

        Route(Context c, boolean family) {
            home = family;
            String source = Node.profile(c);
            profile = "extra".equals(source) ? "custom" : source;
            region = Node.region(c);
            carrier = Node.carrier(c);
            String destination = family ? Node.prefs(c).getString(ReportSync.HOST, "") : ReportSync.DEFAULT_ORIGIN;
            String key = home + "|" + destination + "|" + source + "|" + region + "|" + carrier;
            scope = UUID.nameUUIDFromBytes(key.getBytes(StandardCharsets.UTF_8)).toString();
        }

        boolean matches(JSONObject packet) {
            return "http".equals(packet.optString("metric")) && (home
                    ? !packet.has("profile") && !packet.has("region") && !packet.has("carrier")
                    : profile.equals(packet.optString("profile")) && region.equals(packet.optString("region"))
                    && carrier.equals(packet.optString("carrier")));
        }

        JSONObject packet(JSONArray rows) throws JSONException {
            JSONObject packet = new JSONObject().put("metric", "http").put("samples", rows);
            if (!home) packet.put("profile", profile).put("region", region).put("carrier", carrier);
            return packet;
        }

        boolean active(Context c, long epoch) {
            Route current = route(c);
            return generation.get() == epoch && current != null && scope.equals(current.scope);
        }
    }

    private static Route route(Context c) {
        boolean family = ReportSync.privateMode(c);
        if (!family && !Node.prefs(c).getBoolean("communityAuto", false)) return null;
        return new Route(c, family);
    }

    private static SQLiteDatabase open(Context c) {
        SQLiteDatabase db = c.openOrCreateDatabase(FILE, Context.MODE_PRIVATE, null);
        try {
            db.execSQL("CREATE TABLE IF NOT EXISTS checks (scope TEXT, id TEXT, time INTEGER, " +
                    "status INTEGER, ms INTEGER, sent INTEGER DEFAULT 0, PRIMARY KEY(scope,id,time))");
            db.execSQL("CREATE INDEX IF NOT EXISTS pending ON checks(scope,sent,time)");
            db.execSQL("CREATE INDEX IF NOT EXISTS expiry ON checks(time)");
            db.delete("checks", "time<=?", new String[]{Long.toString(System.currentTimeMillis() - WEEK)});
            return db;
        } catch (RuntimeException e) {
            db.close();
            throw e;
        }
    }

    static synchronized void clear(Context c) {
        generation.incrementAndGet();
        c.deleteDatabase(FILE);
    }

    static int pending(Context c) {
        Route route = route(c);
        if (route == null || !c.getDatabasePath(FILE).exists()) return 0;
        synchronized (AutoReports.class) {
            try (SQLiteDatabase db = open(c)) {
                return (int) DatabaseUtils.longForQuery(db,
                        "SELECT COUNT(*) FROM checks WHERE scope=? AND sent=0 AND time<=?",
                        new String[]{route.scope, Long.toString(System.currentTimeMillis())});
            } catch (RuntimeException e) {
                return 0;
            }
        }
    }

    static void enqueue(Context c) {
        long epoch = generation.get();
        Route route = route(c);
        if (route == null) return;
        try {
            long now = System.currentTimeMillis();
            List<JSONObject> packets = ReportSync.batches(c, now);
            if (packets.isEmpty() || !route.active(c, epoch)) return;
            synchronized (AutoReports.class) {
                if (generation.get() != epoch) return;
                try (SQLiteDatabase db = open(c)) {
                    db.beginTransaction();
                    try (SQLiteStatement put = db.compileStatement(
                            "INSERT OR IGNORE INTO checks(scope,id,time,status,ms) VALUES(?,?,?,?,?)")) {
                        put.bindString(1, route.scope);
                        for (JSONObject packet : packets) {
                            if (!route.matches(packet)) return;
                            JSONArray records = packet.getJSONArray("samples");
                            for (int i = 0; i < records.length(); i++) {
                                JSONObject row = records.getJSONObject(i);
                                String id = row.getString("id");
                                long time = row.getLong("time");
                                int status = row.getInt("status"), ms = row.getInt("responseMs");
                                if (!HASH.matcher(id).matches() || time <= now - WEEK || time > now
                                        || (status != 0 && (status < 100 || status > 599))
                                        || ms < 0 || ms > 60000) continue;
                                put.bindString(2, id);
                                put.bindLong(3, time);
                                put.bindLong(4, status);
                                put.bindLong(5, ms);
                                put.executeInsert();
                            }
                        }
                        db.execSQL("DELETE FROM checks WHERE rowid IN (SELECT rowid FROM checks " +
                                "ORDER BY time DESC, rowid DESC LIMIT -1 OFFSET " + LIMIT + ")");
                        db.setTransactionSuccessful();
                    } finally {
                        db.endTransaction();
                    }
                }
            }
        } catch (JSONException | RuntimeException e) {
            stamp(c, epoch, "无法保存待上传记录，请检查本地存储");
        }
    }

    private static synchronized JSONArray batch(Context c, Route route, long epoch) throws JSONException {
        JSONArray rows = new JSONArray();
        if (generation.get() != epoch || !c.getDatabasePath(FILE).exists()) return rows;
        try (SQLiteDatabase db = open(c);
             Cursor cursor = db.rawQuery("SELECT id,time,status,ms FROM checks WHERE scope=? " +
                     "AND sent=0 AND time<=? ORDER BY time,rowid LIMIT " + BATCH,
                     new String[]{route.scope, Long.toString(System.currentTimeMillis())})) {
            while (cursor.moveToNext()) {
                int code = cursor.getInt(2);
                rows.put(new JSONObject().put("id", cursor.getString(0)).put("time", cursor.getLong(1))
                        .put("status", code).put("responseMs", cursor.getInt(3))
                        .put("ok", code == 200 || code == 206));
            }
        }
        return rows;
    }

    // Keep only the deduplication keys until expiry. A successful reply with
    // accepted=0 also acknowledges a retry after an interrupted response.
    private static synchronized void acknowledge(Context c, Route route, JSONArray rows, long epoch)
            throws JSONException {
        if (generation.get() != epoch) return;
        try (SQLiteDatabase db = open(c)) {
            db.beginTransaction();
            try (SQLiteStatement mark = db.compileStatement(
                    "UPDATE checks SET sent=1,status=NULL,ms=NULL WHERE scope=? AND id=? AND time=?")) {
                mark.bindString(1, route.scope);
                for (int i = 0; i < rows.length(); i++) {
                    JSONObject row = rows.getJSONObject(i);
                    mark.bindString(2, row.getString("id"));
                    mark.bindLong(3, row.getLong("time"));
                    mark.executeUpdateDelete();
                }
                db.setTransactionSuccessful();
            } finally {
                db.endTransaction();
            }
        }
    }

    interface Sender {
        int send(Context c, SharedPreferences prefs, Network n, AtomicBoolean cancel,
                 JSONObject packet, int count) throws Exception;
    }

    static String flush(Context c, Network n, AtomicBoolean cancel) {
        return flush(c, n, cancel, ReportSync::send);
    }

    static String flush(Context c, Network n, AtomicBoolean cancel, Sender sender) {
        long epoch = generation.get();
        Route route = route(c);
        if (route == null) return "自动上传未开启";
        if (!sending.compareAndSet(false, true)) return "正在同步检测结果";
        int submitted = 0, accepted = 0;
        try {
            // Bound a single job and respect the community submission quota.
            for (int i = 0; i < 8; i++) {
                JSONArray rows = batch(c, route, epoch);
                if (rows.length() == 0) break;
                if (cancel.get() || !route.active(c, epoch)) return stamp(c, epoch, "上传已暂停");
                int added = sender.send(c, Node.prefs(c), n, cancel, route.packet(rows), rows.length());
                if (added < 0 || added > rows.length()) throw new JSONException("Invalid acknowledgement");
                acknowledge(c, route, rows, epoch);
                submitted += rows.length();
                accepted += added;
            }
            return stamp(c, epoch, submitted == 0 ? "暂无待上传记录"
                    : "已提交 " + submitted + " 条，新增 " + accepted + " 条");
        } catch (Exception e) {
            return stamp(c, epoch, cancel.get() ? "上传已暂停" : "上传未完成，已保留记录待重试");
        } finally {
            sending.set(false);
        }
    }

    private static synchronized String stamp(Context c, long epoch, String message) {
        if (generation.get() == epoch) {
            Node.prefs(c).edit().putString(ReportSync.STATUS, message)
                    .putLong(ReportSync.TIME, System.currentTimeMillis()).apply();
        }
        return message;
    }
}
