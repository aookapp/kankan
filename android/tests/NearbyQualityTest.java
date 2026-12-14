package app.kankantv.player;

import android.content.Context;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.NetworkInfo;
import android.os.Looper;
import java.io.IOException;
import java.lang.reflect.Constructor;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.*;
import org.junit.runner.RunWith;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.ShadowNetworkCapabilities;
import org.robolectric.shadows.ShadowNetworkInfo;
import org.robolectric.util.ReflectionHelpers;
import static org.junit.Assert.*;
import static org.robolectric.Shadows.shadowOf;

@RunWith(RobolectricTestRunner.class)
@Config(sdk={27,35})
public class NearbyQualityTest {
    private Context app;
    private Network wifi;
    private String a,b;
    private int calls;
    private AppConfig previous;
    private static final String DATA="#EXTM3U\n#EXTINF:-1,Station\nhttps://example.org/one.m3u8\n"+
            "#EXTINF:-1,Station\nhttps://example.org/two.m3u8\n";

    @Before public void setup() throws Exception{
        app=RuntimeEnvironment.getApplication();
        previous=ReflectionHelpers.getStaticField(AppConfig.class,"loaded");
        Regional.invalidate();
        Constructor<AppConfig> constructor=AppConfig.class.getDeclaredConstructor(JSONObject.class);
        constructor.setAccessible(true);
        AppConfig config=constructor.newInstance(new JSONObject().put("regionalQuality",true)
                .put("serviceBase","https://quality.example.org").put("serviceLocation","测试")
                .put("subscriptionBase","https://feed.example.org"));
        ReflectionHelpers.setStaticField(AppConfig.class,"loaded",config);
        TestAccess.accept(app);
        Node.busy=false;Node.watching=false;
        ConnectivityManager manager=app.getSystemService(ConnectivityManager.class);
        shadowOf(manager).setActiveNetworkInfo(ShadowNetworkInfo.newInstance(NetworkInfo.DetailedState.CONNECTED,
                ConnectivityManager.TYPE_WIFI,0,true,NetworkInfo.State.CONNECTED));
        wifi=manager.getActiveNetwork();
        NetworkCapabilities caps=ShadowNetworkCapabilities.newInstance();
        shadowOf(caps).addTransportType(NetworkCapabilities.TRANSPORT_WIFI);
        shadowOf(manager).setNetworkCapabilities(wifi,caps);
        assertEquals(wifi,Node.wifi(app));
        Lists.migrate(app);
        assertTrue(Regional.select(app,new Regional.Area("41","mobile"),true,wifi,true));
        Node.prefs(app).edit().putString("profile","cn").commit();
        Lists.put(app,"cn",DATA.getBytes(StandardCharsets.UTF_8));
        a=Lists.one(app,"cn").get(0).id;b=Lists.one(app,"cn").get(1).id;
    }

    @After public void finish(){
        Regional.invalidate();
        ReflectionHelpers.setStaticField(AppConfig.class,"loaded",previous);
    }
    private JSONObject row(String id,int score,String state)throws Exception{
        return new JSONObject().put("id",id).put("score",score).put("state",state);
    }
    private JSONObject response()throws Exception{
        return new JSONObject().put("schema",1).put("region","41").put("carrier","mobile").put("ttl",1800)
                .put("items",new JSONArray().put(row(a,0,"cooldown")).put(row(b,87,"normal")));
    }
    private byte[] bytes(JSONObject root){return root.toString().getBytes(StandardCharsets.UTF_8);}
    private void fetch(JSONObject root){
        NearbyQuality.refresh(app,wifi,()->true,url->{
            assertEquals("https://quality.example.org/v1/nearby",url);
            calls++;
            return bytes(root);
        });
    }
    private ChannelGuide.Channel channel(){
        return ChannelGuide.load(app).get(0);
    }
    @Test public void onlyAValidatedMatchingAreaCanInfluenceAnUnmeasuredLine() throws Exception {
        assertEquals(a,channel().sources.get(0).id);
        fetch(response());fetch(response());
        assertEquals(1,calls);
        ChannelGuide.Channel preferred=channel();
        assertEquals(2,preferred.sources.size());
        assertEquals(b,preferred.sources.get(0).id);
        Catalog.Entry second=preferred.sources.get(1);
        ChannelGuide.played(app,second,830);
        assertEquals(a,channel().sources.get(0).id);
        assertEquals(b,preferred.sources.get(0).id);
        assertEquals(a,ChannelGuide.ranked(app,preferred).sources.get(0).id);
        ChannelGuide.failed(app,second);
        assertEquals(b,channel().sources.get(0).id);
        Lists.put(app,"cn",DATA.substring(0,DATA.lastIndexOf("#EXTINF")).getBytes(StandardCharsets.UTF_8));
        assertEquals(1,channel().sources.size());
        assertEquals(a,channel().sources.get(0).id);
    }
    @Test public void smallUnanimousWindowsBeatUnknownButNeverDefeatRealOutput() throws Exception{
        fetch(response().put("items",new JSONArray().put(row(b,44,"normal"))));
        assertEquals(b,channel().sources.get(0).id);
        Catalog.Entry first=channel().sources.get(1);
        ChannelGuide.played(app,first,750);
        assertEquals(a,channel().sources.get(0).id);
    }

    @Test public void expireAndDropScoresOnAreaOrPermissionChanges() throws Exception{
        fetch(response());assertEquals(b,channel().sources.get(0).id);
        shadowOf(Looper.getMainLooper()).idleFor(1801,TimeUnit.SECONDS);
        assertEquals(a,channel().sources.get(0).id);
        fetch(response());assertEquals(2,calls);
        assertTrue(Regional.select(app,new Regional.Area("41","telecom"),true,wifi,true));
        fetch(response());assertTrue(NearbyQuality.scores(app).isEmpty());
        int prior=calls;
        assertTrue(Regional.select(app,new Regional.Area("41","mobile"),false,wifi,true));
        fetch(response());assertEquals(prior,calls);
        assertTrue(Regional.select(app,new Regional.Area("41","mobile"),true,wifi,true));
        Node.prefs(app).edit().putBoolean(Terms.TEST,false).commit();
        fetch(response());assertEquals(prior,calls);
        Node.prefs(app).edit().putBoolean(Terms.TEST,true).putBoolean(Terms.GEO,false).commit();
        fetch(response());assertEquals(prior,calls);
    }
    @Test public void wrongNetworkInvalidBatchAndDiscardedWorkCannotSeedPreferences() throws Exception{
        for(JSONObject invalid:new JSONObject[]{response().put("region","32"),response().put("carrier","unicom"),
                response().put("ttl",1801),response().put("ttl",0),response().put("schema",2),
                response().put("items",new JSONArray().put(row(a,50,"normal")).put(row(a,78,"normal"))),
                response().put("items",new JSONArray().put(row(b,101,"normal"))),
                response().put("items",new JSONArray().put(row(a,55,"remove"))),
                response().put("items",new JSONArray().put(row("https://example.org",55,"normal")))}){
            assertThrows(IOException.class,()->NearbyQuality.parse(bytes(invalid),wifi,"41.mobile",0L));
        }
        NearbyQuality.refresh(app,wifi,()->false,url->{throw new AssertionError();});
        final boolean[] current={true};
        byte[] payload=bytes(response());
        NearbyQuality.refresh(app,wifi,()->current[0],url->{current[0]=false;return payload;});
        assertTrue(NearbyQuality.scores(app).isEmpty());
        assertEquals(a,channel().sources.get(0).id);
        assertEquals(0,Node.report(app,Node.load(app)).length());
    }
    @Test public void recoveryIsTemporaryDoesNotTouchPrivateLinksAndLocalHttpCanOverrideIt() throws Exception{
        JSONObject payload=response().put("items",new JSONArray().put(row(a,44,"recovering")));
        fetch(payload);
        Map<String,Integer> scores=NearbyQuality.scores(app);
        assertEquals(Integer.valueOf(NearbyQuality.RECOVERING),scores.get(a));
        assertEquals(0,NearbyQuality.bonus(scores,Catalog.parse(DATA).get(0)));
        assertEquals(b,channel().sources.get(0).id);
        JSONObject result=new JSONObject().put("time",System.currentTimeMillis()).put("ok",true)
                .put("status",206).put("responseMs",1000).put("passes",5).put("samples",6);
        Node.prefs(app).edit().putString(Node.resultKey(app,a),result.toString()).commit();
        assertEquals(a,channel().sources.get(0).id);
        Regional.invalidate();
        assertTrue(NearbyQuality.scores(app).isEmpty());
    }
}
