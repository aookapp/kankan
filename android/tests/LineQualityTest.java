package app.kankantv.player;

import android.content.Context;
import android.content.SharedPreferences;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.NetworkInfo;
import android.os.Looper;
import app.kankantv.player.Catalog.Entry;
import app.kankantv.player.LineQuality.Display;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.TimeUnit;
import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.ShadowNetworkCapabilities;
import org.robolectric.shadows.ShadowNetworkInfo;
import org.robolectric.util.ReflectionHelpers;
import static org.junit.Assert.*;
import static org.robolectric.Shadows.shadowOf;

@RunWith(RobolectricTestRunner.class)
@Config(sdk={23,27,35})
public class LineQualityTest {
    private static final String DATA="#EXTM3U\n#EXTINF:-1,示例\nhttps://example.org/one\n"
            +"#EXTINF:-1,示例\nhttps://example.org/two\n#EXTINF:-1,示例\nhttps://example.org/three\n";
    private Context app;
    private Network wifi;
    private Entry one,two,three;
    private SharedPreferences prefs;
    private AppConfig previous;

    @Before public void setup()throws Exception{
        app=RuntimeEnvironment.getApplication();
        previous=ReflectionHelpers.getStaticField(AppConfig.class,"loaded");
        JSONObject settings=new JSONObject().put("regionalQuality",true)
                .put("serviceBase","https://quality.example.org").put("serviceLocation","测试")
                .put("subscriptionBase","https://feed.example.org");
        ReflectionHelpers.setStaticField(AppConfig.class,"loaded",ReflectionHelpers.callConstructor(
                AppConfig.class,ReflectionHelpers.ClassParameter.from(JSONObject.class,settings)));
        TestAccess.accept(app);
        Regional.invalidate();
        Node.busy=Node.watching=false;
        ConnectivityManager cm=app.getSystemService(ConnectivityManager.class);
        shadowOf(cm).setActiveNetworkInfo(ShadowNetworkInfo.newInstance(NetworkInfo.DetailedState.CONNECTED,
                ConnectivityManager.TYPE_WIFI,0,true,NetworkInfo.State.CONNECTED));
        wifi=cm.getActiveNetwork();
        NetworkCapabilities caps=ShadowNetworkCapabilities.newInstance();
        shadowOf(caps).addTransportType(NetworkCapabilities.TRANSPORT_WIFI);
        shadowOf(cm).setNetworkCapabilities(wifi,caps);
        assertEquals(wifi,Node.wifi(app));
        prefs=Node.prefs(app);
        assertTrue(Regional.select(app,new Regional.Area("41","mobile"),false,wifi,true));
        prefs.edit().putString("profile","cn").commit();
        Lists.put(app,"cn",DATA.getBytes(StandardCharsets.UTF_8));
        List<Entry> entries=Lists.one(app,"cn");
        one=entries.get(0);two=entries.get(1);three=entries.get(2);
    }
    @After public void cleanup(){
        Regional.invalidate();
        ReflectionHelpers.setStaticField(AppConfig.class,"loaded",previous);
    }

    private JSONObject sample(int passes,int samples,int ms)throws Exception{
        return new JSONObject().put("networkScope",ChannelGuide.scope(app))
                .put("ok",true).put("status",206).put("time",System.currentTimeMillis())
                .put("passes",passes).put("samples",samples).put("responseMs",ms);
    }
    private void seed(Entry item,JSONObject row){
        prefs.edit().putString(Node.resultKey(app,item.id),row.toString()).commit();
    }
    private void record(Entry item,Playback.Result r)throws Exception{
        SharedPreferences.Editor save=prefs.edit();
        Node.record(app,prefs,save,item,r);
        save.commit();
    }
    private void unknown(Entry item){
        Display result=LineQuality.describe(app,item);
        assertEquals(-1,result.latencyMs);
        assertEquals(-1,result.score);
        assertEquals("未测",result.simple);
        assertFalse(result.nearby);
    }

    @Test public void sampleFloorWilsonAndLatencyApplyInInputOrder()throws Exception{
        seed(one,sample(5,5,54));
        seed(two,sample(20,20,54));
        seed(three,sample(20,20,3900));
        List<Display> items=LineQuality.describeAll(app,Arrays.asList(two,three,one));
        assertEquals(3,items.size());
        assertEquals(84,items.get(0).score);
        assertEquals(68,items.get(1).score);
        assertEquals(56,items.get(2).score);
        assertTrue(items.get(0).detail.contains("54 毫秒"));
        assertFalse(items.get(0).detail.contains("画质"));
        seed(one,sample(4,4,77));
        Display few=LineQuality.describe(app,one);
        assertEquals(-1,few.score);
        assertEquals(77,few.latencyMs);
        assertTrue(few.detail.contains("样本少"));
        seed(one,sample(1,10,1));
        assertEquals(2,LineQuality.describe(app,one).score);
        assertTrue(LineQuality.describeAll(app,Collections.emptyList()).isEmpty());
    }

    @Test public void firstFrameAndFailuresHavePriorityOverProbeResults()throws Exception{
        ChannelGuide.played(app,one,1200);
        Display startup=LineQuality.describe(app,one);
        assertEquals("开播 1.2 秒",startup.detail);
        assertEquals("播过",startup.simple);
        assertEquals(-1,startup.score);
        assertEquals(1200,startup.latencyMs);
        assertTrue(startup.startup);
        seed(one,sample(20,20,54));
        assertTrue(LineQuality.describe(app,one).detail.startsWith("开播"));
        ChannelGuide.failed(app,one);
        Display cooldown=LineQuality.describe(app,one);
        assertEquals("暂缓",cooldown.simple);
        assertEquals(-1,cooldown.score);
        assertEquals(-1,cooldown.latencyMs);
        ChannelGuide.feedback(app).edit().putLong(ChannelGuide.scope(app)+one.id,
                (System.currentTimeMillis()-601000L)<<16).commit();
        assertEquals(84,LineQuality.describe(app,one).score);
        record(one,new Playback.Result(0,4000,"响应超时"));
        assertEquals("本机超时",LineQuality.describe(app,one).detail);
        assertEquals(-1,LineQuality.describe(app,one).score);
        record(one,new Playback.Result(403,234,"not-for-display"));
        assertEquals("本机 HTTP 403",LineQuality.describe(app,one).detail);
    }

    @Test public void manualModeScopesMeasurementsToThisNetworkAndNeverExportsTheMarker()throws Exception{
        assertFalse(Regional.auto(app));
        record(two,new Playback.Result(206,77,"HTTP 206"));
        Display first=LineQuality.describe(app,two);
        assertEquals(77,first.latencyMs);
        assertEquals(-1,first.score);
        assertEquals(two.id,ChannelGuide.load(app).get(0).sources.get(0).id);
        JSONObject local=new JSONObject(prefs.getString(Node.resultKey(app,two.id),""));
        assertEquals(ChannelGuide.scope(app),local.getString("networkScope"));
        JSONArray report=Node.report(app,Collections.singletonList(two));
        assertEquals(1,report.length());
        assertFalse(report.getJSONObject(0).has("networkScope"));
        JSONObject wire=ReportSync.batches(app,System.currentTimeMillis()).get(0).getJSONArray("samples").getJSONObject(0);
        assertEquals(5,wire.length());
        assertFalse(wire.has("networkScope"));
        assertFalse(wire.has("sourceScope"));
        seed(two,local.put("networkScope","different").put("samples",40).put("passes",40));
        unknown(two);
        assertEquals(one.id,ChannelGuide.load(app).get(0).sources.get(0).id);
        assertEquals(0,Node.report(app,Collections.singletonList(two)).length());
        assertTrue(ReportSync.batches(app,System.currentTimeMillis()).isEmpty());
        record(two,new Playback.Result(200,83,"HTTP 200"));
        assertEquals(1,new JSONObject(prefs.getString(Node.resultKey(app,two.id),"")).getInt("samples"));
    }

    @Test @Config(qualifiers="zh-rCN-w960dp-h540dp-land-television-mdpi")
    public void changingLinksIsolatesMeasurementsResumeAndQuietProgress() throws Exception {
        ConnectivityManager cm=app.getSystemService(ConnectivityManager.class);
        List<Entry> entries=Node.load(app);
        String key=Node.resultKey(app,two.id),offset=Node.offsetKey(app),resume=Node.resumeKey(app);
        record(two,new Playback.Result(206,71,"HTTP 206"));
        prefs.edit().putInt(offset,1).putInt(resume,2).putInt(resume+".stamp",Node.listStamp(entries))
                .putLong("quiet."+offset+".finished",System.currentTimeMillis()).commit();
        assertEquals(2,Node.remaining(app,entries));
        assertEquals(1,Node.report(app,entries).length());
        assertEquals(1,ReportSync.batches(app,System.currentTimeMillis()).size());

        shadowOf(cm).setActiveNetworkInfo(ShadowNetworkInfo.newInstance(NetworkInfo.DetailedState.CONNECTED,
                ConnectivityManager.TYPE_ETHERNET,0,true,NetworkInfo.State.CONNECTED));
        Network wired=cm.getActiveNetwork();
        NetworkCapabilities next=ShadowNetworkCapabilities.newInstance();
        shadowOf(next).addTransportType(NetworkCapabilities.TRANSPORT_ETHERNET);
        shadowOf(cm).setNetworkCapabilities(wired,next);
        assertEquals(wired,Node.wifi(app));
        assertNotEquals(wifi,wired);
        assertFalse(Node.unmetered(app,wifi));
        assertNotEquals(key,Node.resultKey(app,two.id));
        assertNotEquals(offset,Node.offsetKey(app));
        assertNotEquals(resume,Node.resumeKey(app));
        assertFalse(prefs.contains("quiet."+Node.offsetKey(app)+".finished"));
        assertEquals(0,Node.remaining(app,entries));
        assertEquals(entries,Node.plan(app,entries));
        assertEquals(0,Node.report(app,entries).length());
        assertTrue(ReportSync.batches(app,System.currentTimeMillis()).isEmpty());
        unknown(two);
        record(two,new Playback.Result(200,160,"HTTP 200"));
        assertEquals(160,LineQuality.describe(app,two).latencyMs);
        assertEquals(1,new JSONObject(prefs.getString(Node.resultKey(app,two.id),"")).getInt("samples"));
        assertEquals(71,new JSONObject(prefs.getString(key,"")).getInt("responseMs"));
    }

    @Test public void staleLinkResultsNeverCommitDuringManualDetection()throws Exception{
        // Use the existing three-entry fixture so multiple in-flight results face the same switch.
        ConnectivityManager cm=app.getSystemService(ConnectivityManager.class);
        NetworkCapabilities caps=cm.getNetworkCapabilities(wifi);
        java.util.concurrent.atomic.AtomicBoolean signal=new java.util.concurrent.atomic.AtomicBoolean();
        String cursor=Node.offsetKey(app),resume=Node.resumeKey(app);
        String prefix=Node.resultKey(app,"");
        Node.run(app,wifi,true,signal,(c,n,url,cancel)->{
            synchronized(cm) {
                shadowOf(caps).addTransportType(NetworkCapabilities.TRANSPORT_CELLULAR);
                shadowOf(cm).setNetworkCapabilities(wifi,caps);
            }
            return new Playback.Result(200,24,"HTTP 200");
        });
        assertTrue(signal.get());
        assertFalse(prefs.contains(cursor));
        assertFalse(prefs.contains(resume));
        for(Entry candidate:java.util.Arrays.asList(one,two,three))assertFalse(prefs.contains(prefix+candidate.id));
    }

    @Test public void personalImportedAndOfficialEntriesDoNotBorrowEachOthersEvidence()throws Exception{
        Entry personal=Catalog.parse(DATA).get(0);
        Entry imported=personal.fromList("local-41-mobile",Catalog.SourceClass.LOCAL);
        seed(one,sample(20,20,54));
        unknown(personal);
        unknown(imported);
        ChannelGuide.played(app,personal,900);
        assertEquals(900,LineQuality.describe(app,personal).latencyMs);
        assertEquals(54,LineQuality.describe(app,one).latencyMs);
        assertFalse(LineQuality.describe(app,one).startup);
        ChannelGuide.played(app,one,400);
        assertEquals(900,LineQuality.describe(app,personal).latencyMs);
        unknown(imported);
        record(imported,new Playback.Result(200,156,"HTTP 200"));
        assertEquals(156,LineQuality.describe(app,imported).latencyMs);
        assertEquals(-1,LineQuality.describe(app,one).score);
        JSONObject row=Node.report(app,Collections.singletonList(imported)).getJSONObject(0);
        assertFalse(row.has("networkScope"));
        assertFalse(row.has("sourceScope"));
        prefs.edit().putBoolean(Terms.TEST,false).commit();
        unknown(personal);unknown(imported);unknown(one);
    }

    private JSONObject nearbyRow(Entry item,int score,String state)throws Exception{
        return new JSONObject().put("id",item.id).put("score",score).put("state",state);
    }
    @Test public void nearbyReferenceNeverBecomesLocalOrAControlCodeScore()throws Exception{
        assertTrue(Regional.select(app,new Regional.Area("41","mobile"),true,wifi,true));
        JSONArray items=new JSONArray().put(nearbyRow(one,30,"normal")).put(nearbyRow(two,91,"cooldown"))
                .put(nearbyRow(three,66,"recovering"));
        byte[] data=new JSONObject().put("schema",1).put("region","41").put("carrier","mobile")
                .put("ttl",300).put("items",items).toString().getBytes(StandardCharsets.UTF_8);
        NearbyQuality.refresh(app,wifi,()->true,url->data);
        Display reference=LineQuality.describe(app,one);
        assertTrue(reference.nearby);
        assertEquals("同网参考 30 分",reference.detail);
        assertEquals(30,reference.score);
        assertEquals(-1,reference.latencyMs);
        unknown(Catalog.parse(DATA).get(0));
        for(Entry entry:Arrays.asList(two,three)){
            Display state=LineQuality.describe(app,entry);
            assertTrue(state.nearby);
            assertEquals(-1,state.score);
            assertFalse(state.detail.contains("分"));
        }
        record(two,new Playback.Result(206,120,"HTTP 206"));
        assertFalse(LineQuality.describe(app,two).nearby);
        prefs.edit().putBoolean(Terms.TEST,false).commit();
        unknown(one);
        prefs.edit().putBoolean(Terms.TEST,true).commit();
        shadowOf(Looper.getMainLooper()).idleFor(301,TimeUnit.SECONDS);
        unknown(one);
    }

    @Test public void staleInvalidAndUnscopedManualResultsAreNotShown()throws Exception{
        long now=System.currentTimeMillis();
        JSONObject legacy=sample(20,20,20);
        legacy.remove("networkScope");
        for(JSONObject row:new JSONObject[]{legacy,sample(20,20,80).put("time",now-7L*86400000),
                sample(20,20,80).put("time",now+100000),sample(20,20,80).put("status",404),
                sample(21,20,80),sample(1,0,80),sample(1,1,60001),sample(1,1,80).put("passes","9")}){
            seed(one,row);
            unknown(one);
        }
        assertTrue(Regional.select(app,new Regional.Area("41","mobile"),true,wifi,true));
        seed(one,legacy);
        assertEquals(20,LineQuality.describe(app,one).latencyMs);
        Regional.invalidate();
        unknown(one);
    }
}
