package app.kankantv.player;

import android.app.job.JobInfo;
import android.app.job.JobScheduler;
import android.net.*;
import android.content.ComponentName;
import android.content.SharedPreferences;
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
    @Before public void authorize(){
        Node.busy=Node.watching=Node.syncing=false;
        Regional.invalidate();
        TestAccess.accept(RuntimeEnvironment.getApplication());
    }
    @Test public void initialScreenAndPermissions() {
        Context app=RuntimeEnvironment.getApplication();
        shadowOf(app.getSystemService(ConnectivityManager.class)).setActiveNetworkInfo(null);
        MainActivity main=Robolectric.buildActivity(MainActivity.class).setup().get();
        assertFalse(Node.busy);
        assertFalse(MonitorJob.scheduled(main));
        assertTrue(main.entries.size()>0);
        assertEquals("等待连接网络",main.headline.getText().toString());
        assertEquals("自动共享线路质量",main.syncToggle.getText().toString());
        assertEquals("0", main.tried.getText().toString());
        assertFalse(Node.start(main,true,()->{}));
    }

    @Test public void activeWifiNeedsNoSsidAndRejectsCellularAndVpn() {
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
        assertEquals(wifi,Node.wifi(ctx));
        assertTrue(Node.unmetered(ctx,wifi));
        assertFalse(Node.unmetered(ctx,null));
        assertFalse(Node.unmetered(ctx,ShadowNetwork.newInstance(1024)));
        Node.prefs(ctx).edit().putString("home","Retired network").commit();
        assertEquals(wifi,Node.wifi(ctx));
        assertTrue(Node.unmetered(ctx,wifi));
        shadowOf(caps).addTransportType(NetworkCapabilities.TRANSPORT_VPN);
        assertNull(Node.wifi(ctx));
        assertFalse(Node.unmetered(ctx,wifi));
        shadowOf(caps).removeTransportType(NetworkCapabilities.TRANSPORT_VPN);
        shadowOf(caps).addTransportType(NetworkCapabilities.TRANSPORT_CELLULAR);
        assertNull(Node.wifi(ctx));
        assertFalse(Node.start(ctx,true,()->{}));
    }

    @Test @Config(sdk={23,27,35})
    public void onlyDefaultVpnCanPlayWithoutGrantingMonitoringOrLocalAddressAccess() throws Exception {
        Context app=RuntimeEnvironment.getApplication();
        ConnectivityManager cm=app.getSystemService(ConnectivityManager.class);
        shadowOf(cm).setActiveNetworkInfo(ShadowNetworkInfo.newInstance(NetworkInfo.DetailedState.CONNECTED,
                ConnectivityManager.TYPE_WIFI,0,true,NetworkInfo.State.CONNECTED));
        Network link=cm.getActiveNetwork();
        NetworkCapabilities caps=ShadowNetworkCapabilities.newInstance();
        shadowOf(caps).addTransportType(NetworkCapabilities.TRANSPORT_VPN);
        shadowOf(cm).setNetworkCapabilities(link,caps);
        String url="https://example.org/news";
        for(int transport:new int[]{-1,NetworkCapabilities.TRANSPORT_WIFI}){
            if(transport>=0)shadowOf(caps).addTransportType(transport);
            assertTrue(Node.vpn(app));
            assertEquals(link,Node.viewNetwork(app));
            assertNull(Node.wifi(app));
            assertFalse(Node.unmetered(app,link));
            assertFalse(Node.start(app,true,()->{}));
            assertFalse(Node.start(app,false,()->{}));
            assertTrue(CarrierMedia.allowed(app,link,null,url));
            assertFalse(CarrierMedia.allowed(app,ShadowNetwork.newInstance(930),null,url));
            assertFalse(CarrierMedia.allowed(app,link,null,"http://127.0.0.1/video"));
            assertFalse(CarrierMedia.addressAllowed(null,url,java.net.InetAddress.getByAddress(new byte[]{10,1,2,3})));
            assertFalse(CarrierMedia.addressAllowed(null,url,java.net.InetAddress.getByAddress(
                    new byte[]{(byte)198,18,0,1})));
        }
        shadowOf(caps).addTransportType(NetworkCapabilities.TRANSPORT_CELLULAR);
        assertNull(Node.viewNetwork(app));
        assertNull(Node.wifi(app));
        assertFalse(CarrierMedia.allowed(app,link,null,url));
        shadowOf(caps).removeTransportType(NetworkCapabilities.TRANSPORT_CELLULAR);
        shadowOf(caps).removeTransportType(NetworkCapabilities.TRANSPORT_VPN);
        assertFalse(Node.vpn(app));
        assertEquals(link,Node.wifi(app));
        assertEquals(link,Node.viewNetwork(app));
    }

    @Test public void backgroundScheduleIsPersistentAndCancellable() {
        Context ctx=RuntimeEnvironment.getApplication();
        assertTrue(MonitorJob.schedule(ctx,true));
        JobInfo job=ctx.getSystemService(JobScheduler.class).getAllPendingJobs().get(0);
        assertTrue(job.isRequireCharging());
        assertEquals(JobInfo.NETWORK_TYPE_UNMETERED,job.getNetworkType());
        assertTrue(MonitorJob.scheduled(ctx));
        MonitorJob.migrate(ctx);
        assertTrue(MonitorJob.scheduled(ctx));
        assertTrue(job.isPeriodic());
        assertTrue(job.isPersisted());
        assertEquals(86400000L,job.getIntervalMillis());
        assertTrue(MonitorJob.schedule(ctx,false));
        assertFalse(MonitorJob.scheduled(ctx));
    }

    @Test @Config(sdk={23,27,35})
    public void upgradeRetiresOldJobsWithoutReusingPrivateSettings() throws Exception {
        Context c=RuntimeEnvironment.getApplication();
        SharedPreferences p=Node.prefs(c);
        p.edit().putString("home","old network").putString(ReportSync.HOST,"https://example.org")
            .putString("sync.sealed","old ciphertext").putString("sync.iv","old iv")
            .putBoolean("subscription",true).putString("lastStation","kept")
            .putBoolean("communityAuto",true).commit();
        Lists.put(c,"channels",PlaybackRefreshTest.list("AB",1));
        JobScheduler scheduler=c.getSystemService(JobScheduler.class);
        for(int id:new int[]{2301,2302}){
            JobInfo.Builder old=new JobInfo.Builder(id,new ComponentName(c,MonitorJob.class))
                .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY).setRequiresCharging(true).setPersisted(true);
            if(id==2301)old.setPeriodic(86400000L);else old.setMinimumLatency(900000L);
            assertEquals(JobScheduler.RESULT_SUCCESS,scheduler.schedule(old.build()));
        }
        assertFalse(MonitorJob.scheduled(c));
        MonitorJob.migrate(c);
        assertTrue(scheduler.getAllPendingJobs().isEmpty());
        Lists.migrate(c);
        assertEquals("41",Node.region(c));assertEquals("mobile",Node.carrier(c));
        assertFalse(Regional.auto(c));
        assertEquals("kept",p.getString("lastStation",""));
        assertEquals(2,Node.henan(c).size());
        assertTrue(Terms.testing(c));
        assertFalse(ReportSync.enabled(c));
        ReportSync.setEnabled(c,true);
        assertTrue(ReportSync.enabled(c));
        ReportSync.setEnabled(c,false);
        assertFalse(ReportSync.enabled(c));
        assertEquals("https://example.org",p.getString(ReportSync.HOST,""));
        assertEquals("old ciphertext",p.getString("sync.sealed",""));
        assertEquals("old iv",p.getString("sync.iv",""));
        assertTrue(MonitorJob.schedule(c,true));assertTrue(MonitorJob.scheduled(c));
        assertTrue(MonitorJob.schedule(c,false));
    }

    @Test public void legacySettingsNeverReplaceAnExplicitAreaOrProfile(){
        Context c=RuntimeEnvironment.getApplication();
        Node.prefs(c).edit().putString(ReportSync.HOST,"https://old.example.org")
                .putString("region","44").putString("carrier","telecom").commit();
        Lists.migrate(c);
        assertEquals("44",Node.region(c));assertEquals("telecom",Node.carrier(c));
        Node.prefs(c).edit().putString("profile","cn").commit();
        Lists.migrate(c);assertEquals("cn",Node.profile(c));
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
        assertEquals("https://node.example.org", ReportSync.origin(AppConfig.service(ctx)));
        assertFalse(ReportSync.enabled(ctx));
        assertEquals("https://example.org:9443",ReportSync.origin("https://example.org:9443/"));
        for(String bad:new String[]{"http://example.org","https://user@example.org","https://example.org/x",
                "https://example.org?query","https://example.org#token","https://example.org:0","relative"}) {
            assertThrows(IllegalArgumentException.class,()->ReportSync.origin(bad));
        }
    }

    @Test public void syncPayloadOnlyIncludesRecentQualityFields() throws Exception {
        Context ctx=RuntimeEnvironment.getApplication();
        String m3u="#EXTM3U\n#EXTINF:-1,PrivateChannel\nhttps://example.org/live\n"+
            "#EXTINF:-1,Other\nhttps://example.org/other\n#EXTINF:-1,Stale\nhttps://example.org/stale\n";
        Lists.migrate(ctx);
        Lists.put(ctx,"cn",m3u.getBytes("UTF-8"));
        SharedPreferences p=Node.prefs(ctx);
        p.edit().putString("profile","cn").putString("home","PrivateWifi").commit();
        java.util.List<Catalog.Entry> feeds=Node.load(ctx);
        assertEquals("139b4f435dd98910a9212c5c9c0623706d0767bd7d502116ff3298511b5a89c6",feeds.get(0).id);
        SharedPreferences.Editor save=p.edit();
        Node.record(ctx,p,save,feeds.get(0),new Playback.Result(206,500,"PrivateReason"));
        Node.record(ctx,p,save,feeds.get(1),new Playback.Result(404,15,"Missing"));
        Node.record(ctx,p,save,feeds.get(2),new Playback.Result(200,20,"OK"));
        save.commit();
        long now=System.currentTimeMillis();
        String first=Node.resultKey(ctx,feeds.get(0).id),stale=Node.resultKey(ctx,feeds.get(2).id);
        p.edit().putString(first,new org.json.JSONObject(p.getString(first,"")).put("redirects",2)
            .put("ssid","PrivateWifi").put("url",feeds.get(0).url).toString())
            .putString(stale,new org.json.JSONObject(p.getString(stale,"")).put("time",now-7L*86400000).toString())
            .commit();
        org.json.JSONObject payload=ReportSync.batches(ctx,now).get(0);
        assertEquals("http",payload.getString("metric"));
        org.json.JSONArray samples=payload.getJSONArray("samples");
        assertEquals(2,samples.length());
        assertEquals(5,samples.getJSONObject(0).length());
        assertEquals(500,samples.getJSONObject(0).getInt("responseMs"));
        assertEquals(206,samples.getJSONObject(0).getInt("status"));
        assertFalse(samples.getJSONObject(1).getBoolean("ok"));
        assertFalse(payload.toString().contains("Private"));
        assertFalse(payload.toString().contains("example.org"));
        assertFalse(payload.toString().contains("firstMs"));
    }

    @Test public void redirectsStopOnARepeatedAddressWithoutStrippingQueries() throws Exception {
        Playback.Hops hops=new Playback.Hops();
        java.net.URL url=new java.net.URL("https://example.org/a?variant=1");
        assertTrue(hops.visit(url));
        assertTrue(hops.visit(new java.net.URL(url,"/a?variant=2")));
        assertFalse(hops.visit(new java.net.URL(url,"/a?variant=1")));
        assertTrue(new Playback.Hops().visit(url));
    }

    @Test public void obviousWebResponsesNeverRankAsWorkingMedia() {
        for(String type:new String[]{"Text/HTML; charset=utf-8","application/xhtml+xml",
                "application/json","application/problem+json; charset=UTF-8"}){
            Playback.Result page=Playback.response(200,340,2,type);
            assertFalse(page.ok);
            assertEquals(0,page.status);
            assertEquals(2,page.redirects);
        }
        for(String type:new String[]{null,"application/octet-stream","text/plain","application/vnd.apple.mpegurl","video/MP2T"}){
            Playback.Result media=Playback.response(206,340,2,type);
            assertTrue(media.ok);assertEquals(340,media.responseMs);assertEquals(2,media.redirects);
        }
        assertEquals(403,Playback.response(403,14,0,"text/html").status);
    }

    @Test public void onlyHeadersDetermineReachability() throws Exception {
        for (int code:new int[]{200,206,204,301,401,403,404,429,500,503}) {
            java.net.HttpURLConnection connection=new java.net.HttpURLConnection(new java.net.URL("https://example.org/news.m3u8")){
                public int getResponseCode(){return code;}
                public boolean usingProxy(){return false;}
                public void disconnect(){}
                public void connect(){}
                public java.io.InputStream getInputStream(){throw new AssertionError("unexpected body read");}
            };
            assertEquals(code,Playback.headers(connection,4000));
            assertEquals("bytes=0-0",connection.getRequestProperty("Range"));
            assertFalse(connection.getInstanceFollowRedirects());
            assertEquals(code==200||code==206,new Playback.Result(code,50,"").ok);
        }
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
        Node.prefs(c).edit().putString("region","41").putString("carrier","mobile").commit();
        Catalog.Entry e=Node.henan(c).get(0);
        String key=Node.resultKey(c,e.id);
        SharedPreferences p=Node.prefs(c);
        SharedPreferences.Editor save=p.edit();
        Node.record(c,p,save,e,new Playback.Result(403,20,"not-sent"));
        save.commit();
        long now=System.currentTimeMillis();
        org.json.JSONObject packet=ReportSync.batches(c,now).get(0);
        assertEquals("41",packet.getString("region"));
        assertEquals("mobile",packet.getString("carrier"));
        assertFalse(packet.toString().contains("not-sent"));
        assertEquals("http",packet.getString("metric"));
        assertFalse(packet.toString().contains("http:"));
        assertFalse(packet.toString().contains("https:"));
        assertFalse(packet.toString().contains("url"));
        Node.prefs(c).edit().putString(ReportSync.HOST,AppConfig.service(c)).commit();
        assertFalse(ReportSync.enabled(c));
        assertEquals("41",ReportSync.batches(c,now).get(0).getString("region"));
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
        assertTrue(a.syncToggle.isFocusable());
        assertEquals("自动共享线路质量",a.syncToggle.getText().toString());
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
        assertEquals(n,Node.wifi(a));
        assertFalse(Node.start(a,false,()->{}));
        shadowOf(caps).addTransportType(NetworkCapabilities.TRANSPORT_VPN);
        assertNull(Node.wifi(a));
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
        Node.prefs(c).edit().putString("profile","all")
            .putString("region","41").putString("carrier","mobile").commit();
        java.util.List<Catalog.Entry> items=Node.load(c);
        java.util.Set<String> visited=java.util.concurrent.ConcurrentHashMap.newKeySet();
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
        java.util.concurrent.atomic.AtomicInteger calls=new java.util.concurrent.atomic.AtomicInteger();
        Node.run(c,n,true,new java.util.concurrent.atomic.AtomicBoolean(),(ctx,net,url,signal)->{
            if(calls.incrementAndGet()>25) signal.set(true);
            return Playback.Result.failed("cancelled");
        });
        int left=Node.remaining(c,items);
        assertTrue(left>0 && left<items.size());
        Node.run(c,n,true,new java.util.concurrent.atomic.AtomicBoolean(),simulated);
        assertEquals(left,visited.size());
        assertEquals(0,Node.remaining(c,items));
    }
}
