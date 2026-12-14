package app.kankantv.player;

import android.content.Context;
import android.content.SharedPreferences;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.NetworkInfo;
import android.os.Looper;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.ShadowNetworkCapabilities;
import org.robolectric.shadows.ShadowNetworkInfo;
import org.robolectric.util.ReflectionHelpers;
import static org.junit.Assert.*;
import static org.robolectric.Shadows.shadowOf;

/** Real scheduler, measurements and SQLite outbox. Neither transport opens a connection. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk={27,35})
public class QuietChecksTest {
    private Context app;
    private AppConfig previous;
    private SharedPreferences prefs;
    private ConnectivityManager manager;
    private Network wifi;
    private QuietChecks quiet;
    private final List<String> requests=new ArrayList<>();
    private final List<JSONObject> sent=new ArrayList<>();
    private Runnable duringCheck;
    private boolean reject;

    private Network connect(int billingType,int transport) {
        shadowOf(manager).setActiveNetworkInfo(ShadowNetworkInfo.newInstance(NetworkInfo.DetailedState.CONNECTED,
                billingType,0,true,NetworkInfo.State.CONNECTED));
        Network network=manager.getActiveNetwork();
        NetworkCapabilities caps=ShadowNetworkCapabilities.newInstance();
        shadowOf(caps).addTransportType(transport);
        shadowOf(manager).setNetworkCapabilities(network,caps);
        return network;
    }

    private void playlist(int count)throws Exception{
        StringBuilder input=new StringBuilder("#EXTM3U\n");
        for(int i=0;i<count;i++)input.append("#EXTINF:-1,Station ").append(i)
                .append("\nhttps://example.org/line-").append(i).append(".m3u8\n");
        Lists.put(app,"cn",input.toString().getBytes(StandardCharsets.UTF_8));
    }

    private Playback.Result probe(Context c,Network link,String url,AtomicBoolean stop){
        assertEquals(wifi,link);
        assertFalse(stop.get());
        assertTrue(url.startsWith("https://example.org/line-"));
        requests.add(url);
        if(duringCheck!=null)duringCheck.run();
        return new Playback.Result(206,55,"offline sample");
    }
    private int send(Context c,SharedPreferences p,Network link,AtomicBoolean stop,
                     JSONObject body,int count)throws Exception{
        assertEquals(wifi,link);
        assertTrue(Node.unmetered(c,link));
        assertTrue(ReportSync.enabled(c));
        assertTrue(p.getBoolean("quietChecks",true));
        assertFalse(stop.get());
        assertTrue(count>0);
        assertEquals(count,body.getJSONArray("samples").length());
        assertFalse(body.toString().contains("example.org"));
        assertFalse(body.toString().contains("networkScope"));
        sent.add(body);
        if(reject)throw new IOException("offline");
        return count;
    }
    private static void tick(long ms){
        shadowOf(Looper.getMainLooper()).idleFor(ms,TimeUnit.MILLISECONDS);
    }
    private String key(){return "quiet."+Node.offsetKey(app);}

    @Before public void start()throws Exception{
        app=RuntimeEnvironment.getApplication();
        previous=ReflectionHelpers.getStaticField(AppConfig.class,"loaded");
        JSONObject settings=new JSONObject().put("serviceBase","https://quality.example.org")
                .put("serviceLocation","测试地区").put("playlists",new JSONArray().put("cn"));
        ReflectionHelpers.setStaticField(AppConfig.class,"loaded",ReflectionHelpers.callConstructor(
                AppConfig.class,ReflectionHelpers.ClassParameter.from(JSONObject.class,settings)));
        prefs=Node.prefs(app);
        prefs.edit().clear().commit();
        TestAccess.accept(app);
        AutoReports.clear(app);
        Regional.invalidate();
        Node.busy=Node.syncing=false;
        Node.watching=true;
        manager=app.getSystemService(ConnectivityManager.class);
        wifi=connect(ConnectivityManager.TYPE_WIFI,NetworkCapabilities.TRANSPORT_WIFI);
        assertTrue(Node.unmetered(app,wifi));
        prefs.edit().putBoolean(Terms.GEO,false).putString("profile","cn")
                .putString("region","41").putString("carrier","mobile").commit();
        playlist(3);
        ReportSync.setEnabled(app,true);
        quiet=new QuietChecks(app,this::probe,this::send,Runnable::run);
    }
    @After public void end(){
        if(quiet!=null)quiet.stop();
        Node.watching=Node.busy=Node.syncing=false;
        AutoReports.clear(app);
        Regional.invalidate();
        ReflectionHelpers.setStaticField(AppConfig.class,"loaded",previous);
    }

    @Test public void waitsForStablePlaybackThenBatchesAtFiveMinutesAndCompletion()throws Exception{
        playlist(64);
        quiet.stable();
        tick(10000);quiet.stable();
        tick(19999);assertTrue(requests.isEmpty());assertTrue(sent.isEmpty());
        tick(1);assertEquals(1,requests.size());assertEquals(1,sent.size());
        assertEquals(1,sent.get(0).getJSONArray("samples").length());
        tick(QuietChecks.SYNC_INTERVAL-1);
        assertEquals(60,requests.size());assertEquals(1,sent.size());
        tick(1);assertEquals(61,requests.size());assertEquals(2,sent.size());
        assertEquals(60,sent.get(1).getJSONArray("samples").length());
        tick(15000);assertEquals(64,requests.size());assertEquals(3,sent.size());
        assertEquals(3,sent.get(2).getJSONArray("samples").length());
        Set<String> ids=new HashSet<>();
        for(JSONObject batch:sent){
            JSONArray samples=batch.getJSONArray("samples");
            for(int i=0;i<samples.length();i++)assertTrue(ids.add(samples.getJSONObject(i).getString("id")));
        }
        assertEquals(64,ids.size());
        assertEquals(0,AutoReports.pending(app));
        assertTrue(prefs.getLong(key()+".finished",0)>0);
        tick(QuietChecks.SYNC_INTERVAL);
        assertEquals(64,requests.size());assertEquals(3,sent.size());
    }

    @Test public void retriesSavedOutboxAfterSweepWithoutNewMeasurements()throws Exception{
        playlist(1);
        reject=true;
        quiet.stable();tick(30000);
        assertEquals(1,AutoReports.pending(app));assertEquals(1,sent.size());
        prefs.edit().remove(Node.resultKey(app,Node.load(app).get(0).id)).commit();
        reject=false;
        tick(QuietChecks.SYNC_INTERVAL-1);
        assertEquals(1,sent.size());
        tick(1);
        assertEquals(2,sent.size());
        assertEquals(sent.get(0).toString(),sent.get(1).toString());
        assertEquals(1,requests.size());assertEquals(0,AutoReports.pending(app));
    }

    @Test public void disabledQuietChecksDoNotProbeOrFlushPendingRows()throws Exception{
        playlist(1);
        reject=true;
        quiet.stable();tick(30000);
        assertEquals(1,AutoReports.pending(app));
        prefs.edit().putBoolean("quietChecks",false).commit();
        reject=false;
        tick(QuietChecks.SYNC_INTERVAL);quiet.stable();tick(60000);
        assertEquals(1,sent.size());assertEquals(1,requests.size());
        assertEquals(1,AutoReports.pending(app));
        prefs.edit().putBoolean("quietChecks",true).commit();
        quiet.stable();tick(30000);
        assertEquals(2,sent.size());assertEquals(1,requests.size());
    }

    @Test public void sharingCanBeRevokedWhileKeepingLocalChecks(){
        ReportSync.setEnabled(app,false);
        quiet.stable();tick(30000);
        assertEquals(1,requests.size());assertTrue(sent.isEmpty());
        assertEquals(1,Node.report(app,Node.load(app)).length());
        ReportSync.setEnabled(app,true);
        duringCheck=()->ReportSync.setEnabled(app,false);
        tick(5000);
        assertEquals(2,requests.size());assertTrue(sent.isEmpty());
        assertEquals(2,Node.report(app,Node.load(app)).length());
        assertEquals(0,AutoReports.pending(app));
        prefs.edit().putBoolean(Terms.TEST,false).commit();
        tick(60000);
        assertEquals(2,requests.size());
    }

    @Test public void privateListsNeverEnterTheAutomaticSweepOrItsOutbox()throws Exception{
        byte[] privateList=PlaybackRefreshTest.list("P",1);
        Lists.saveExtra(app,privateList);
        quiet.stable();tick(30000);
        assertTrue(requests.isEmpty());assertTrue(sent.isEmpty());
        quiet.stop();
        Node.save(app,privateList,true);
        quiet.stable();tick(30000);
        assertTrue(requests.isEmpty());assertTrue(sent.isEmpty());
        quiet.stop();
        prefs.edit().putString("profile","all").commit();
        assertEquals(4,Node.load(app).size());
        quiet.stable();tick(30000);
        assertEquals(1,requests.size());assertEquals(1,sent.size());
        assertEquals("all",sent.get(0).getString("profile"));
        assertFalse(sent.get(0).toString().contains(Catalog.parse(new String(privateList,StandardCharsets.UTF_8)).get(0).id));
    }

    @Test public void meteredOrIneligibleNetworksCannotStartChecks(){
        // Simulate a Wi-Fi transport marked billable by the network manager.
        Network metered=connect(ConnectivityManager.TYPE_MOBILE,NetworkCapabilities.TRANSPORT_WIFI);
        assertEquals(metered,Node.wifi(app));assertTrue(manager.isActiveNetworkMetered());
        assertFalse(Node.unmetered(app,metered));
        quiet.stable();tick(30000);
        connect(ConnectivityManager.TYPE_MOBILE,NetworkCapabilities.TRANSPORT_CELLULAR);
        tick(30000);
        assertTrue(requests.isEmpty());assertTrue(sent.isEmpty());
        wifi=connect(ConnectivityManager.TYPE_WIFI,NetworkCapabilities.TRANSPORT_WIFI);
        Node.busy=true;tick(30000);
        Node.busy=false;Node.watching=false;tick(30000);
        assertTrue(requests.isEmpty());assertTrue(sent.isEmpty());
        Node.watching=true;tick(30000);
        assertEquals(1,requests.size());assertEquals(1,sent.size());
    }

    @Test public void networkOrScopeChangesBeforeCommitDiscardTheProbe(){
        String original=key();
        duringCheck=()->shadowOf(manager).setActiveNetworkInfo(null);
        quiet.stable();tick(30000);
        assertEquals(1,requests.size());assertTrue(sent.isEmpty());
        assertFalse(prefs.contains(original));
        wifi=connect(ConnectivityManager.TYPE_WIFI,NetworkCapabilities.TRANSPORT_WIFI);
        duringCheck=()->prefs.edit().putString("carrier","telecom").commit();
        tick(5000);assertEquals(2,requests.size());
        assertFalse(prefs.contains(original));assertFalse(prefs.contains(key()));
        assertTrue(sent.isEmpty());
        duringCheck=null;tick(5000);
        assertEquals(3,requests.size());assertEquals(1,sent.size());
        assertEquals("telecom",sent.get(0).optString("carrier"));
    }

    @Test public void stoppingPendingOrInFlightWorkCannotAdvanceTheCursor(){
        ArrayDeque<Runnable> jobs=new ArrayDeque<>();
        quiet=new QuietChecks(app,this::probe,this::send,jobs::add);
        quiet.stable();tick(30000);
        assertEquals(1,jobs.size());
        quiet.stop();quiet.stable();
        jobs.remove().run();tick(29999);
        assertTrue(requests.isEmpty());assertTrue(jobs.isEmpty());
        tick(1);assertEquals(1,jobs.size());
        duringCheck=quiet::stop;
        jobs.remove().run();tick(60000);
        assertEquals(1,requests.size());assertTrue(sent.isEmpty());
        assertFalse(prefs.contains(key()));assertTrue(jobs.isEmpty());
        assertEquals(0,Node.report(app,Node.load(app)).length());
    }

    @Test public void channelChangeBufferingPauseAndBackgroundRespectTheStableWindow(){
        Node.watching=false;
        try(ActivityController<LiveActivityTest.Harness> control=Robolectric
                .buildActivity(LiveActivityTest.Harness.class).setup()){
            LiveActivityTest.Harness a=control.get();
            a.quiet=quiet;
            a.openLast();assertTrue(a.rendering);
            tick(10000);a.step(1);
            tick(21000);assertTrue(requests.isEmpty());
            a.events.onBuffering();tick(42000);
            assertTrue(requests.isEmpty());assertTrue(sent.isEmpty());
            a.events.onPlaying();tick(31000);
            assertEquals(1,requests.size());assertEquals(1,sent.size());
            a.togglePlay();assertTrue(a.paused);tick(45000);
            assertEquals(1,requests.size());
            a.togglePlay();a.events.onPlaying();tick(31000);
            assertEquals(2,requests.size());
            control.pause().stop();tick(65000);
            assertFalse(Node.watching);assertEquals(2,requests.size());assertEquals(1,sent.size());
        }
    }
}
