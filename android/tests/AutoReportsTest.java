package app.kankantv.player;

import android.content.Context;
import android.content.SharedPreferences;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = {30, 35})
public class AutoReportsTest {
    private Context context;
    private SharedPreferences prefs;
    private Catalog.Entry entry;
    private long now;
    private final AtomicBoolean cancel = new AtomicBoolean();

    @Before public void setup() throws Exception {
        context = RuntimeEnvironment.getApplication();
        prefs = Node.prefs(context);
        prefs.edit().clear().commit();
        AutoReports.clear(context);
        Lists.migrate(context);
        prefs.edit().putString("region", "41").putString("carrier", "mobile").commit();
        String m3u = "#EXTM3U\n#EXTINF:-1,PrivateChannel\nhttps://example.org/live?secret=private\n";
        Node.save(context, m3u.getBytes(StandardCharsets.UTF_8), true);
        entry = Node.load(context).get(0);
        now = System.currentTimeMillis() - 30000;
    }

    private void measurement(Catalog.Entry item, long time, int status, int ms) throws Exception {
        JSONObject local = new JSONObject().put("status", status).put("responseMs", ms)
                .put("time", time).put("ok", status == 200 || status == 206)
                .put("channel", "PrivateChannel").put("url", item.url).put("ssid", "PrivateWifi")
                .put("watched", true).put("deviceId", "PrivateId").put("firstMs", 777);
        prefs.edit().putString(Node.resultKey(context, item.id), local.toString()).commit();
    }

    @Test public void communityRequiresIndependentPermissionAndCompletedMeasurements() throws Exception {
        prefs.edit().putBoolean("httpConsent", true).commit();
        measurement(entry, now, 206, 150);
        AutoReports.enqueue(context);
        prefs.edit().putBoolean("communityAuto", true).commit();
        assertEquals(0, AutoReports.pending(context));
        prefs.edit().putString(Node.resultKey(context, entry.id), "{\"ok\":true,\"time\":" + now + "}").commit();
        AutoReports.enqueue(context);
        measurement(entry, now - 7L * 86400000, 200, 50);
        AutoReports.enqueue(context);
        measurement(entry, now, 700, 20);
        AutoReports.enqueue(context);
        measurement(entry, now, 200, 60001);
        AutoReports.enqueue(context);
        assertEquals(0, AutoReports.pending(context));
        measurement(entry, now, 200, 20);
        AutoReports.enqueue(context);
        assertEquals(1, AutoReports.pending(context));
        prefs.edit().remove("communityAuto").commit();
        AutoReports.flush(context, null, cancel, (c, p, n, flag, packet, count) -> {
            throw new AssertionError("Revoked community consent");
        });
        AutoReports.clear(context);
        prefs.edit().putBoolean("communityAuto", true).commit();
        assertEquals(0, AutoReports.pending(context));
    }

    @Test public void retainDistinctRoundsUntilAcknowledgementAndOnlySendWhitelist() throws Exception {
        prefs.edit().putBoolean("communityAuto", true).commit();
        measurement(entry, now, 206, 40);
        AutoReports.enqueue(context);
        AutoReports.enqueue(context);
        measurement(entry, now + 1, 0, 60000);
        AutoReports.enqueue(context);
        assertEquals(2, AutoReports.pending(context));
        AutoReports.flush(context, null, cancel);
        assertEquals(2, AutoReports.pending(context));
        assertTrue(prefs.getLong(ReportSync.TIME, 0) > 0);
        AtomicInteger attempts = new AtomicInteger();
        AutoReports.Sender sender = (c, p, n, flag, packet, count) -> {
            assertEquals(2, count);
            assertEquals(5, packet.length());
            assertEquals("http", packet.getString("metric"));
            assertEquals("41", packet.getString("region"));
            assertEquals("mobile", packet.getString("carrier"));
            assertEquals("custom", packet.getString("profile"));
            JSONArray rows = packet.getJSONArray("samples");
            for (int i = 0; i < rows.length(); ++i) {
                JSONObject row = rows.getJSONObject(i);
                assertEquals(5, row.length());
                assertEquals(entry.id, row.getString("id"));
                assertEquals(now + i, row.getLong("time"));
                assertEquals(i == 0, row.getBoolean("ok"));
                assertEquals(i == 0 ? 206 : 0, row.getInt("status"));
                assertEquals(i == 0 ? 40 : 60000, row.getInt("responseMs"));
            }
            assertFalse(packet.toString().contains("Private"));
            assertFalse(packet.toString().contains("example.org"));
            if (attempts.incrementAndGet() == 1) throw new IOException("PrivateInfo");
            return 0; // Successful retry, both samples already stored by the server.
        };
        cancel.set(true);
        AutoReports.flush(context, null, cancel, sender);
        assertEquals(0, attempts.get());
        cancel.set(false);
        AutoReports.flush(context, null, cancel, sender);
        assertFalse(prefs.getString(ReportSync.STATUS, "").contains("PrivateInfo"));
        assertEquals(2, AutoReports.pending(context));
        AutoReports.flush(context, null, cancel, sender);
        AutoReports.enqueue(context);
        AutoReports.flush(context, null, cancel, sender);
        assertEquals(2, attempts.get());
        assertEquals(0, AutoReports.pending(context));
    }

    @Test public void familyQueueCannotBeForwardedToCommunityOrAnotherHost() throws Exception {
        String home = "https://home.example.org";
        prefs.edit().putString("profile", "hn").putString(ReportSync.HOST, home).commit();
        Catalog.Entry hn = Node.henan(context).get(0);
        measurement(hn, now, 200, 30);
        AutoReports.enqueue(context);
        assertEquals(1, AutoReports.pending(context));
        AutoReports.Sender blocked = (c, p, n, flag, packet, count) -> {
            throw new AssertionError("Unexpected destination");
        };
        prefs.edit().putString(ReportSync.HOST, "https://other.example.org").commit();
        AutoReports.flush(context, null, cancel, blocked);
        prefs.edit().putBoolean("communityOnly", true).putBoolean("communityAuto", true).commit();
        AutoReports.flush(context, null, cancel, blocked);
        prefs.edit().putString(ReportSync.HOST, home).remove("communityOnly").commit();
        assertEquals(1, AutoReports.pending(context));
        AutoReports.flush(context, null, cancel, (c, p, n, flag, packet, count) -> {
            assertEquals(2, packet.length());
            assertEquals("http", packet.getString("metric"));
            assertEquals(hn.id, packet.getJSONArray("samples").getJSONObject(0).getString("id"));
            return count;
        });
        assertEquals(0, AutoReports.pending(context));
    }

    @Test public void clearingDuringFlushDoesNotResurrectQueueOrStatus() throws Exception {
        prefs.edit().putBoolean("communityAuto", true).commit();
        measurement(entry, now, 206, 70);
        AutoReports.enqueue(context);
        AutoReports.flush(context, null, cancel, (c, p, n, flag, packet, count) -> {
            AutoReports.clear(c);
            p.edit().remove(ReportSync.TIME).remove(ReportSync.STATUS).commit();
            return count;
        });
        assertEquals(0, AutoReports.pending(context));
        assertFalse(prefs.contains(ReportSync.TIME));
        assertFalse(prefs.contains(ReportSync.STATUS));
    }
}
