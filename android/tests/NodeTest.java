package app.kankantv.player;

import android.app.job.JobInfo;
import android.app.job.JobScheduler;
import android.net.*;
import android.net.wifi.*;
import android.content.Context;
import org.junit.*;
import org.junit.runner.RunWith;
import org.robolectric.*;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.*;
import static org.junit.Assert.*;
import static org.robolectric.Shadows.shadowOf;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = {30,35})
public class NodeTest {
    @Test public void initialScreenAndPermissions() {
        MainActivity main=Robolectric.buildActivity(MainActivity.class).setup().get();
        assertFalse(Node.busy);
        assertFalse(MonitorJob.scheduled(main));
        assertTrue(main.entries.size()>0);
        assertEquals("先绑定家里的 Wi-Fi", main.headline.getText().toString());
        assertEquals("0", main.tried.getText().toString());
        assertFalse(Node.start(main,true,()->{}));
    }

    @Test public void requireSelectedNetworkAndRejectCellular() {
        Context ctx=RuntimeEnvironment.getApplication();
        ConnectivityManager cm=ctx.getSystemService(ConnectivityManager.class);
        NetworkInfo info=ShadowNetworkInfo.newInstance(NetworkInfo.DetailedState.CONNECTED,
            ConnectivityManager.TYPE_WIFI,0,true,NetworkInfo.State.CONNECTED);
        shadowOf(cm).setActiveNetworkInfo(info);
        Network wifi=cm.getActiveNetwork();
        assertNotNull(wifi);
        NetworkCapabilities caps=ShadowNetworkCapabilities.newInstance();
        shadowOf(caps).addTransportType(NetworkCapabilities.TRANSPORT_WIFI);
        shadowOf(cm).setNetworkCapabilities(wifi,caps);
        WifiInfo current=ShadowWifiInfo.newInstance();
        shadowOf(current).setSSID("Home");
        shadowOf(ctx.getSystemService(WifiManager.class)).setConnectionInfo(current);
        Node.prefs(ctx).edit().putString("home","Other").commit();
        assertFalse(Node.atHome(ctx));
        Node.prefs(ctx).edit().putString("home","Home").commit();
        assertTrue(Node.atHome(ctx));
        shadowOf(caps).addTransportType(NetworkCapabilities.TRANSPORT_CELLULAR);
        assertNull(Node.wifi(ctx));
        assertFalse(Node.start(ctx,true,()->{}));
    }

    @Test public void backgroundScheduleIsPersistentAndCancellable() {
        Context ctx=RuntimeEnvironment.getApplication();
        assertTrue(MonitorJob.schedule(ctx,true));
        JobInfo job=ctx.getSystemService(JobScheduler.class).getAllPendingJobs().get(0);
        assertTrue(job.isRequireCharging());
        assertTrue(job.isPeriodic());
        assertTrue(job.isPersisted());
        assertEquals(86400000L,job.getIntervalMillis());
        assertTrue(MonitorJob.schedule(ctx,false));
        assertFalse(MonitorJob.scheduled(ctx));
    }

    @Test public void badImportPreservesLastListAndExportOmitsUrls() throws Exception {
        Context ctx=RuntimeEnvironment.getApplication();
        String content="#EXTM3U\n#EXTINF:-1,News\nhttps://example.org/a\n#EXTINF:-1,News\nhttps://example.org/b\n";
        Node.save(ctx,content.getBytes("UTF-8"),true);
        assertThrows(java.io.IOException.class,()->Node.save(ctx,new byte[0],true));
        java.util.List<Catalog.Entry> entries=Node.load(ctx);
        assertEquals(2,entries.size());
        Node.prefs(ctx).edit().putString(Node.resultKey(ctx,entries.get(1).id), "{\"ok\":true,\"time\":"+System.currentTimeMillis()+"}").commit();
        assertFalse(Node.report(ctx,entries).toString().contains("example.org"));
        assertEquals(entries.get(1).id,Catalog.parse(Node.ranked(ctx)).get(0).id);
    }

    @Test public void syncIsOptInAndOnlyAcceptsHttpsOrigins() {
        Context ctx=RuntimeEnvironment.getApplication();
        assertFalse(Node.prefs(ctx).contains(ReportSync.HOST));
        assertEquals("https://node.example.org", ReportSync.origin(ReportSync.DEFAULT_ORIGIN));
        assertFalse(Node.start(ctx,true,true,()->{}));
        assertEquals("https://example.org:9443",ReportSync.origin("https://example.org:9443/"));
        for(String bad:new String[]{"http://example.org","https://user@example.org","https://example.org/x",
                "https://example.org?query","https://example.org#token","https://example.org:0","relative"}) {
            assertThrows(IllegalArgumentException.class,()->ReportSync.origin(bad));
        }
    }

    @Test public void syncPayloadOnlyIncludesRecentQualityFields() throws Exception {
        Context ctx=RuntimeEnvironment.getApplication();
        long now=System.currentTimeMillis();
        java.util.List<Catalog.Entry> feeds=Catalog.parse("#EXTM3U\n#EXTINF:-1,PrivateChannel\nhttps://example.org/live\n"+
            "#EXTINF:-1,Other\nhttps://example.org/other\n#EXTINF:-1,Stale\nhttps://example.org/stale\n");
        assertEquals("139b4f435dd98910a9212c5c9c0623706d0767bd7d502116ff3298511b5a89c6",feeds.get(0).id);
        Node.prefs(ctx).edit().putString("home","PrivateWifi")
            .putString("r."+feeds.get(0).id,new org.json.JSONObject().put("time",now)
                .put("ok",true).put("firstMs",500).put("width",1280).put("height",720)
                .put("reason","PrivateReason").put("ssid","PrivateWifi").put("url",feeds.get(0).url).toString())
            .putString("r."+feeds.get(1).id,new org.json.JSONObject().put("time",now).put("ok",false).toString())
            .putString("r."+feeds.get(2).id,new org.json.JSONObject().put("time",now-7L*86400000).put("ok",false).toString())
            .commit();
        org.json.JSONObject payload=ReportSync.payload(Node.prefs(ctx),feeds,now);
        assertEquals(1,payload.length());
        org.json.JSONArray samples=payload.getJSONArray("samples");
        assertEquals(2,samples.length());
        assertEquals(6,samples.getJSONObject(0).length());
        assertEquals(500,samples.getJSONObject(0).getInt("firstMs"));
        assertEquals(-1,samples.getJSONObject(1).getInt("firstMs"));
        assertFalse(payload.toString().contains("Private"));
        assertFalse(payload.toString().contains("example.org"));
        assertEquals(payload.toString(),ReportSync.payload(Node.prefs(ctx),feeds,now).toString());
    }

    @Test public void bothListsAndResumption() throws Exception {
        Context c=RuntimeEnvironment.getApplication();
        Lists.migrate(c);
        Node.prefs(c).edit().putString("region","41").putString("carrier","mobile").commit();
        java.util.List<Catalog.Entry> items=Node.load(c);
        java.util.Set<String> ids=new java.util.HashSet<>();
        for(Catalog.Entry e:Node.henan(c))ids.add(e.id);
        int hn=ids.size();
        for(Catalog.Entry e:Lists.one(c,"cn"))ids.add(e.id);
        assertTrue(hn>20);
        assertTrue(ids.size()>hn);
        assertEquals(ids.size(),items.size());
        java.util.List<Catalog.Entry> full=Node.plan(c,items);
        assertEquals(items.size(),full.size());
        System.out.println("HN="+hn+", CN="+Lists.one(c,"cn").size()+", merged="+full.size());
        Node.prefs(c).edit().putInt(Node.offsetKey(c),17).putInt(Node.resumeKey(c),full.size()-17)
            .putInt(Node.resumeKey(c)+".stamp",Node.listStamp(items)).commit();
        assertEquals(full.subList(17,full.size()),Node.plan(c,items));
        Node.prefs(c).edit().putString("region","44").commit();
        assertEquals(Lists.one(c,"cn").size(),Node.load(c).size());
        assertEquals(0,Node.remaining(c,items));
        String custom="#EXTM3U\n#EXTINF:-1,Local\nhttps://example.org/live\n";
        Lists.save(c,Lists.localId(c),custom.getBytes("UTF-8"),false);
        assertEquals(1,Lists.local(c).size());
        assertEquals(Lists.one(c,"cn").size()+1,Node.load(c).size());
        Node.prefs(c).edit().putString("region","32").commit();
        assertTrue(Lists.local(c).isEmpty());
        Node.prefs(c).edit().putString("region","44").commit();
        assertEquals(1,Lists.local(c).size());
    }

    @Test public void publicUploadAndPrivateResultsStaySeparate() throws Exception {
        Context c=RuntimeEnvironment.getApplication();
        Lists.migrate(c);
        long now=System.currentTimeMillis();
        Node.prefs(c).edit().putString("region","41").putString("carrier","mobile").commit();
        Catalog.Entry e=Node.henan(c).get(0);
        String key=Node.resultKey(c,e.id);
        Node.prefs(c).edit().putString(key,new org.json.JSONObject().put("time",now)
            .put("ok",false).put("url",e.url).put("ssid","not-sent").toString()).commit();
        org.json.JSONObject packet=ReportSync.batches(c,now).get(0);
        assertEquals("41",packet.getString("region"));
        assertEquals("mobile",packet.getString("carrier"));
        assertFalse(packet.toString().contains("not-sent"));
        assertFalse(packet.toString().contains("http"));
        Node.prefs(c).edit().putString(ReportSync.HOST,ReportSync.DEFAULT_ORIGIN).commit();
        assertTrue(ReportSync.privateMode(c));
        assertFalse(ReportSync.batches(c,now).get(0).has("region"));
        Node.prefs(c).edit().putBoolean("communityOnly",true).commit();
        assertFalse(ReportSync.privateMode(c));
        Node.prefs(c).edit().putString("carrier","telecom").commit();
        assertNotEquals(key,Node.resultKey(c,e.id));
        assertTrue(ReportSync.batches(c,now).isEmpty());
    }

    @Test @Config(qualifiers="w960dp-h540dp-land-television-mdpi")
    public void tvRemoteAndWiredNetwork() {
        MainActivity a=Robolectric.buildActivity(MainActivity.class).setup().get();
        assertTrue(a.tv);
        assertTrue(a.full.isFocusable());
        assertTrue(a.pickProfile.isFocusable());
        assertTrue(a.syncNow.isFocusable());
        assertEquals(a.pickProfile.getId(),a.full.getNextFocusRightId());
        assertTrue(a.pickProfile.requestFocusFromTouch());
        a.pickProfile.dispatchKeyEvent(new android.view.KeyEvent(0,android.view.KeyEvent.KEYCODE_DPAD_CENTER));
        a.pickProfile.dispatchKeyEvent(new android.view.KeyEvent(1,android.view.KeyEvent.KEYCODE_DPAD_CENTER));
        assertTrue(ShadowAlertDialog.getLatestAlertDialog().isShowing());
        ShadowAlertDialog.getLatestAlertDialog().dismiss();
        assertEquals(android.view.View.GONE,a.auto.getVisibility());
        assertFalse(MonitorJob.schedule(a,true));
        ConnectivityManager cm=a.getSystemService(ConnectivityManager.class);
        NetworkInfo ni=ShadowNetworkInfo.newInstance(NetworkInfo.DetailedState.CONNECTED,
            ConnectivityManager.TYPE_ETHERNET,0,true,NetworkInfo.State.CONNECTED);
        shadowOf(cm).setActiveNetworkInfo(ni);
        Network n=cm.getActiveNetwork();
        NetworkCapabilities caps=ShadowNetworkCapabilities.newInstance();
        shadowOf(caps).addTransportType(NetworkCapabilities.TRANSPORT_ETHERNET);
        shadowOf(cm).setNetworkCapabilities(n,caps);
        assertTrue(Node.atHome(a));
        assertFalse(Node.start(a,false,()->{}));
        shadowOf(caps).addTransportType(NetworkCapabilities.TRANSPORT_VPN);
        assertFalse(Node.atHome(a));
    }

    @Test public void entireCombinedListRunsWithoutABatchLimit() throws Exception {
        Context c=RuntimeEnvironment.getApplication();
        ConnectivityManager cm=c.getSystemService(ConnectivityManager.class);
        NetworkInfo info=ShadowNetworkInfo.newInstance(NetworkInfo.DetailedState.CONNECTED,
            ConnectivityManager.TYPE_WIFI,0,true,NetworkInfo.State.CONNECTED);
        shadowOf(cm).setActiveNetworkInfo(info);
        Network n=cm.getActiveNetwork();
        NetworkCapabilities caps=ShadowNetworkCapabilities.newInstance();
        shadowOf(caps).addTransportType(NetworkCapabilities.TRANSPORT_WIFI);
        shadowOf(cm).setNetworkCapabilities(n,caps);
        WifiInfo wifi=ShadowWifiInfo.newInstance();
        shadowOf(wifi).setSSID("Lab");
        shadowOf(c.getSystemService(WifiManager.class)).setConnectionInfo(wifi);
        Node.prefs(c).edit().putString("home","Lab").putString("profile","all")
            .putString("region","41").putString("carrier","mobile").commit();
        java.util.List<Catalog.Entry> items=Node.load(c);
        java.util.Set<String> visited=new java.util.HashSet<>();
        Node.Player simulated=(ctx,net,url,signal)->{
            assertTrue(visited.add(url));
            return Playback.Result.failed("offline fixture");
        };
        Node.run(c,n,true,new java.util.concurrent.atomic.AtomicBoolean(),simulated);
        assertTrue(visited.size()>20);
        assertEquals(items.size(),visited.size());
        assertEquals(items.size(),Node.current);
        assertEquals(0,Node.remaining(c,items));
        assertEquals(items.size(),Node.report(c,items).length());
        System.out.println("Full offline cycle: "+visited.size()+" distinct addresses");
        visited.clear();
        Node.run(c,n,true,new java.util.concurrent.atomic.AtomicBoolean(),(ctx,net,url,signal)->{
            if(visited.size()==25) { signal.set(true);return Playback.Result.failed("cancelled"); }
            return simulated.play(ctx,net,url,signal);
        });
        assertEquals(items.size()-25,Node.remaining(c,items));
        Node.run(c,n,true,new java.util.concurrent.atomic.AtomicBoolean(),simulated);
        assertEquals(items.size(),visited.size());
        assertEquals(0,Node.remaining(c,items));
    }
}
