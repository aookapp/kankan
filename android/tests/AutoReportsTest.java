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
        TestAccess.accept(context);
        AutoReports.clear(context);
        Lists.migrate(context);
        prefs.edit().putString("region", "41").putString("carrier", "mobile").commit();
        String m3u = "#EXTM3U\n#EXTINF:-1,PrivateChannel\nhttps://example.org/live?secret=private\n";
        Lists.put(context,"cn",m3u.getBytes(StandardCharsets.UTF_8));
        prefs.edit().putString("profile","cn").commit();
        entry = Node.load(context).get(0);
        now = System.currentTimeMillis() - 30000;
    }

    @Test public void freeUseIsClearBeforeAcceptingTerms() {
        prefs.edit().remove(Terms.REVIEW).commit();
        assertTrue(Terms.text(context).startsWith("播放器永久免费，无需购买或付费激活。"));
        assertFalse(Terms.ready(context));
    }

    private void measurement(Catalog.Entry item, long time, int status, int ms) throws Exception {
        JSONObject local = new JSONObject().put("status", status).put("responseMs", ms)
                .put("time", time).put("ok", status == 200 || status == 206)
                .put("networkScope",ChannelGuide.scope(context)).put("channel", "PrivateChannel").put("url", item.url).put("ssid", "PrivateWifi")
                .put("watched", true).put("deviceId", "PrivateId").put("firstMs", 777);
        prefs.edit().putString(Node.resultKey(context, item.id), local.toString()).commit();
    }

    @Test public void playbackOnlyCannotQueueOrForwardOldMeasurements() throws Exception {
        Terms.choose(context,false,false);
        prefs.edit().putBoolean("communityAuto",true).putString(ReportSync.HOST,"https://node.example.org").commit();
        measurement(entry,now,200,25);
        assertFalse(ReportSync.enabled(context));
        AutoReports.enqueue(context);
        assertEquals(0,AutoReports.pending(context));
        AutoReports.flush(context,null,cancel,(ctx,p,n,s,packet,count)->{
            throw new AssertionError("Unexpected sender without testing permission");
        });
    }

    @Test public void previousServiceConsentCannotAuthorizeANewDestination() throws Exception {
        prefs.edit().putBoolean("communityAuto",true).putBoolean("httpConsent",true)
            .putString(Terms.SCOPE,"previous-destination").commit();
        assertFalse(Terms.ready(context));
        assertFalse(Terms.online(context));
        assertFalse(Terms.testing(context));
        measurement(entry,now,200,20);
        AutoReports.enqueue(context);
        assertEquals(0,AutoReports.pending(context));
        Terms.choose(context,true,false);
        assertTrue(Terms.ready(context));
        assertTrue(Terms.testing(context));
        assertFalse(Terms.online(context));
        assertFalse(prefs.getBoolean("communityAuto",false));
        assertFalse(prefs.getBoolean("httpConsent",false));
    }

    @Test public void revokingAutomaticLocationPreservesManualChoices() {
        prefs.edit().putBoolean(Regional.AUTO,false).commit();
        Terms.choose(context,false,false);
        assertEquals("41",Node.region(context));
        assertEquals("mobile",Node.carrier(context));
        prefs.edit().putBoolean(Regional.AUTO,true).commit();
        Terms.choose(context,true,true);
        Terms.choose(context,true,false);
        assertEquals("00",Node.region(context));
        assertEquals("unknown",Node.carrier(context));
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
            assertEquals("cn", packet.getString("profile"));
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

    @Test public void retiredConfigurationCannotAuthorizeOrRerouteMeasurements() throws Exception {
        prefs.edit().putString(ReportSync.HOST, "https://home.example.org").putBoolean("httpConsent",true)
            .putBoolean("communityAuto",true).commit();
        assertFalse(ReportSync.enabled(context));
        measurement(entry,now,200,30);
        AutoReports.enqueue(context);
        assertEquals(0,AutoReports.pending(context));
        ReportSync.setEnabled(context,true);
        assertTrue(ReportSync.enabled(context));
        AutoReports.enqueue(context);
        assertEquals("Do not backfill local history",0,AutoReports.pending(context));
        measurement(entry,System.currentTimeMillis(),200,33);
        AutoReports.enqueue(context);
        assertEquals(1,AutoReports.pending(context));
        prefs.edit().putString(ReportSync.HOST,"https://other.example.org").apply();
        AtomicInteger calls=new AtomicInteger();
        AutoReports.flush(context,null,cancel,(c,p,n,flag,packet,count)->{
            calls.incrementAndGet();
            assertEquals(5,packet.length());
            assertEquals("cn",packet.getString("profile"));
            assertFalse(packet.toString().contains("example.org"));
            return count;
        });
        assertEquals(1,calls.get());assertEquals(0,AutoReports.pending(context));
        ReportSync.setEnabled(context,false);
        assertFalse(ReportSync.enabled(context));
        assertFalse(prefs.contains(ReportSync.TIME));
    }

    @Test public void importsAndOtherNetworksStayLocalEvenIfAnAddressMatches() throws Exception {
        prefs.edit().putBoolean("communityAuto",true).commit();
        String data="#EXTM3U\n#EXTINF:-1,Imported\n"+entry.url+"\n";
        Node.save(context,data.getBytes(StandardCharsets.UTF_8),true);
        Catalog.Entry imported=Node.load(context).get(0);
        assertEquals(entry.id,imported.id);
        assertFalse(ReportSync.shareable(imported));
        SharedPreferences.Editor save=prefs.edit();
        Node.record(context,prefs,save,imported,new Playback.Result(200,60,"HTTP 200"));
        save.commit();
        assertTrue(ReportSync.batches(context,System.currentTimeMillis()).isEmpty());
        prefs.edit().putString("profile","cn").commit();
        assertTrue(ReportSync.batches(context,System.currentTimeMillis()).isEmpty());
        measurement(entry,now,206,70);
        String key=Node.resultKey(context,entry.id);
        JSONObject other=new JSONObject(prefs.getString(key,"")).put("networkScope","other");
        prefs.edit().putString(key,other.toString()).commit();
        AutoReports.enqueue(context);
        assertEquals(0,AutoReports.pending(context));
        measurement(entry,now,206,70);
        AutoReports.enqueue(context);
        assertEquals(1,AutoReports.pending(context));
        ReportSync.setEnabled(context,false);
        assertFalse(context.getDatabasePath("http-outbox.db").exists());
        assertTrue(prefs.contains(key));
    }

    @Test public void shortViewingSubmitsEarlyAndLongViewingBatchesUntilCompletion() {
        long start=900000L;
        assertTrue(QuietChecks.due(start,0,false));
        assertFalse(QuietChecks.due(start+5000,start,false));
        assertFalse(QuietChecks.due(start+QuietChecks.SYNC_INTERVAL-1,start,false));
        assertTrue(QuietChecks.due(start+QuietChecks.SYNC_INTERVAL,start,false));
        assertTrue(QuietChecks.due(start+10000,start,true));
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
