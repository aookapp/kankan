package app.kankantv.player;

import android.content.Context;
import android.net.ConnectivityManager;
import android.net.NetworkCapabilities;
import android.net.NetworkInfo;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import org.json.JSONArray;
import org.json.JSONObject;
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
@Config(sdk={27,35})
public class NationalCacheTest {
    private Context app;
    private List<Catalog.Entry> builtIn;

    @Before public void setup() throws Exception {
        app=RuntimeEnvironment.getApplication();
        Node.busy=false;
        TestAccess.accept(app);
        Node.prefs(app).edit().putBoolean(Terms.GEO,false).putString("profile","cn").commit();
        builtIn=Node.parse(Node.read(app.getAssets().open("cn.m3u")));
    }

    @Test public void unreadableRowsUseBundledNationalChannelsForPlaybackOnly() throws Exception {
        for(String sample:new String[]{"","<html>error</html>","#EXTM3U\n","#EXTM3U\n#EXTINF:-1,Truncated\nhttps://"}){
            byte[] bad=sample.getBytes(StandardCharsets.UTF_8);
            Lists.put(app,"cn",bad);
            Map<String,?> before=Node.prefs(app).getAll();
            List<Catalog.Entry> rows=Lists.forPlayback(app);
            assertEquals(builtIn.size(),rows.size());
            for(int i=0;i<rows.size();i++){
                Catalog.Entry row=rows.get(i);
                assertEquals(builtIn.get(i).id,row.id);
                assertEquals("cn",row.feed);
                assertEquals(Catalog.SourceClass.NATIONAL,row.sourceClass);
                assertNull(row.operator);
            }
            assertTrue(Node.load(app).isEmpty());
            assertArrayEquals(bad,Lists.bytes(app,"cn"));
            assertEquals(before,Node.prefs(app).getAll());
        }
        assertFalse(Terms.online(app));
        assertFalse(ChannelGuide.load(app).isEmpty());
    }

    @Test public void aSingleValidChannelWinsAndAnUpdateCanRepairTheCache() throws Exception {
        Lists.put(app,"cn",new byte[0]);
        Lists.refreshBuiltins(app,()->true,url->{throw new IOException("Unavailable");});
        assertEquals(builtIn.size(),Lists.forPlayback(app).size());
        byte[] valid=PlaybackRefreshTest.list("Z",1);
        Lists.refreshBuiltins(app,()->true,url->valid);
        assertArrayEquals(valid,Lists.bytes(app,"cn"));
        assertEquals(1,Lists.forPlayback(app).size());
        assertEquals("Z",Lists.forPlayback(app).get(0).name);
    }

    @Test public void fallbackIsFilteredButAFilteredCacheNeverTriggersFallback() throws Exception {
        AppConfig original=ReflectionHelpers.getStaticField(AppConfig.class,"loaded");
        try{
            JSONObject settings=new JSONObject().put("subscriptionBase","https://cdn.example.org")
                .put("officialBlocklist",true);
            ReflectionHelpers.setStaticField(AppConfig.class,"loaded",ReflectionHelpers.callConstructor(
                AppConfig.class,ReflectionHelpers.ClassParameter.from(JSONObject.class,settings)));
            TestAccess.accept(app);
            OfficialBlocklist.setEnabled(app,true);
            byte[] single=PlaybackRefreshTest.list("B",1);
            JSONArray denied=new JSONArray().put(builtIn.get(0).id).put(Node.parse(single).get(0).id);
            JSONObject rules=new JSONObject().put("schema",1).put("revision",System.currentTimeMillis())
                .put("hosts",new JSONArray()).put("prefixes",new JSONArray())
                .put("suffixes",new JSONArray()).put("streams",denied);
            assertTrue(OfficialBlocklist.install(app,rules.toString().getBytes(StandardCharsets.UTF_8)));
            Lists.put(app,"cn",new byte[0]);
            assertEquals(builtIn.size()-1,Lists.forPlayback(app).size());
            Lists.put(app,"cn",single);
            assertTrue(Lists.forPlayback(app).isEmpty());
        }finally{
            ReflectionHelpers.setStaticField(AppConfig.class,"loaded",original);
            ReflectionHelpers.setStaticField(OfficialBlocklist.class,"loadedFile",null);
        }
    }

    @Test public void vpnAndManualImportsRetainTheirOriginalBoundaries() throws Exception {
        Lists.put(app,"cn",new byte[0]);
        Node.prefs(app).edit().putString("region","41").putString("carrier","mobile")
            .putBoolean(Regional.AUTO,false).putString("profile","all").commit();
        ConnectivityManager cm=app.getSystemService(ConnectivityManager.class);
        shadowOf(cm).setActiveNetworkInfo(ShadowNetworkInfo.newInstance(NetworkInfo.DetailedState.CONNECTED,
                ConnectivityManager.TYPE_WIFI,0,true,NetworkInfo.State.CONNECTED));
        NetworkCapabilities caps=ShadowNetworkCapabilities.newInstance();
        shadowOf(caps).addTransportType(NetworkCapabilities.TRANSPORT_VPN);
        shadowOf(cm).setNetworkCapabilities(cm.getActiveNetwork(),caps);
        assertTrue(Node.vpn(app));
        assertEquals(builtIn.size(),Lists.forPlayback(app).size());
        for(Catalog.Entry row:Lists.forPlayback(app))assertEquals("cn",row.feed);
        Node.prefs(app).edit().putString("profile","custom").commit();
        Lists.put(app,Lists.localId(app),PlaybackRefreshTest.list("Q",1));
        assertEquals(1,Lists.forPlayback(app).size());
        assertEquals("Q",Lists.forPlayback(app).get(0).name);
        Lists.saveExtra(app,PlaybackRefreshTest.list("X",1));
        assertEquals(1,Lists.forPlayback(app).size());
        assertEquals("X",Lists.forPlayback(app).get(0).name);
    }
}
