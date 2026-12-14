package app.kankantv.player;

import android.content.Context;
import app.kankantv.player.Catalog.Entry;
import app.kankantv.player.Catalog.SourceClass;
import app.kankantv.player.ChannelGuide.Channel;
import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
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
import org.robolectric.util.ReflectionHelpers;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk={23,27,35})
public class OfficialBlocklistTest {
    private static final String DENIED="reject.example.org";
    private static final String BASE="https://cdn.example.org";
    private Context app;
    private AppConfig previous;

    private void configure(JSONObject settings){
        AppConfig config=ReflectionHelpers.callConstructor(AppConfig.class,
                ReflectionHelpers.ClassParameter.from(JSONObject.class,settings));
        ReflectionHelpers.setStaticField(AppConfig.class,"loaded",config);
        TestAccess.accept(app);
    }

    @Before public void init()throws Exception{
        app=RuntimeEnvironment.getApplication();
        previous=ReflectionHelpers.getStaticField(AppConfig.class,"loaded");
        configure(new JSONObject().put("subscriptionBase",BASE).put("regionalDirectory",true)
                .put("officialBlocklist",true).put("onlineGuide",false));
        Node.busy=Node.watching=false;
        Regional.invalidate();
        CarrierDirectory.activate(null);
        Node.prefs(app).edit().putString("profile","cn").putString("region","41").putString("carrier","mobile")
                .putBoolean(Regional.AUTO,false).putBoolean("quietChecks",false).commit();
        assertTrue(OfficialBlocklist.available(app));
        assertFalse(OfficialBlocklist.enabled(app));
    }

    @After public void reset(){
        Node.busy=Node.watching=false;
        Regional.invalidate();
        CarrierDirectory.activate(null);
        ReflectionHelpers.setStaticField(AppConfig.class,"loaded",previous);
        ReflectionHelpers.setStaticField(OfficialBlocklist.class,"loadedFile",null);
    }

    private static byte[] bytes(String value){return value.getBytes(StandardCharsets.UTF_8);}
    private static JSONObject rules(long revision)throws Exception{
        return new JSONObject().put("schema",1).put("revision",revision)
                .put("hosts",new JSONArray()).put("suffixes",new JSONArray())
                .put("prefixes",new JSONArray()).put("streams",new JSONArray());
    }
    private static byte[] deny(long revision,String host)throws Exception{
        return bytes(rules(revision).put("hosts",new JSONArray().put(OfficialBlocklist.hash(host))).toString());
    }
    private static String row(String title,String address){
        return "#EXTINF:-1 group-title=\"示例\","+title+"\nhttps://"+address+"\n";
    }
    private static byte[] lines(String rows){return bytes("#EXTM3U\n"+rows);}
    private long next(){
        return Math.max(System.currentTimeMillis(),OfficialBlocklist.active(app).revision()+1);
    }
    private void install()throws Exception{
        assertTrue(OfficialBlocklist.setEnabled(app,true));
        assertTrue(OfficialBlocklist.install(app,deny(next(),DENIED)));
        assertEquals(1,OfficialBlocklist.count(app));
    }
    private static Entry item(String url){
        return Catalog.parse("#EXTM3U\n#EXTINF:-1,Test\n"+url+"\n").get(0).fromList("cn",SourceClass.NATIONAL);
    }

    @Test public void rejectsAmbiguousMalformedOrOversizedDocuments()throws Exception{
        String sample=rules(123).toString();
        assertEquals(123,OfficialBlocklist.parse(bytes(sample)).revision());
        for(String bad:new String[]{sample+"{}",sample.replace("123","1.2"),sample.replace("123","\"1\""),
                sample.replace("123","9007199254740992"),sample.replace("123","0"),
                sample.replace("123","123,\"revision\":2"),rules(3).put("schema",2).toString(),
                rules(3).put("hosts",new JSONArray().put("plain.example.org")).toString(),
                rules(3).put("hosts",new JSONArray().put(OfficialBlocklist.hash(DENIED).toUpperCase(Locale.ROOT))).toString(),
                rules(3).put("suffixes","").toString(),rules(3).put("url",DENIED).toString(),
                rules(3).put("streams",new JSONArray().put(OfficialBlocklist.hash("a"))
                        .put(OfficialBlocklist.hash("a"))).toString()}){
            assertThrows(IOException.class,()->OfficialBlocklist.parse(bytes(bad)));
        }
        JSONObject full=rules(124);
        for(int i=0;i<512;i++)full.getJSONArray("hosts").put(OfficialBlocklist.hash("entry"+i));
        assertEquals(512,OfficialBlocklist.parse(bytes(full.toString())).size());
        full.getJSONArray("streams").put(OfficialBlocklist.hash("other"));
        assertThrows(IOException.class,()->OfficialBlocklist.parse(bytes(full.toString())));
        assertThrows(IOException.class,()->OfficialBlocklist.parse(new byte[]{(byte)0x80}));
        assertThrows(IOException.class,()->OfficialBlocklist.read(new ByteArrayInputStream(new byte[65537])));
        assertEquals(65536,OfficialBlocklist.read(new ByteArrayInputStream(new byte[65536])).length);
    }

    @Test public void exactHostsSuffixBoundariesPrefixLengthAndExactStreamIds()throws Exception{
        Entry stream=item("https://service.example.org/specific?a=1");
        JSONObject data=rules(1).put("hosts",new JSONArray().put(OfficialBlocklist.hash("exact.example.org")))
                .put("suffixes",new JSONArray().put(OfficialBlocklist.hash("family.example.org")))
                .put("prefixes",new JSONArray().put(OfficialBlocklist.hash("192.168."))
                        .put(OfficialBlocklist.hash("198.51.100.")))
                .put("streams",new JSONArray().put(stream.id));
        OfficialBlocklist.Rules policy=OfficialBlocklist.parse(bytes(data.toString()));
        List<Entry> retained=Arrays.asList(item("https://sub.exact.example.org/live"),
                item("https://notfamily.example.org/channel"),item("https://family.example.org.invalidsuffix.org/a"),
                item("https://service.example.org/specific?a=2"),item("https://example.org/family.example.org"));
        List<Entry> candidates=new ArrayList<>(retained);
        candidates.addAll(Arrays.asList(stream,item("https://EXACT.EXAMPLE.ORG:8080/live"),
                item("https://family.example.org/live"),item("https://a.b.family.example.org/other")));
        for(String ip:new String[]{"192.168.12.20","198.51.100.3","198.51.101.3"}){
            String url="http://"+ip+"/channel";
            Entry entry=Catalog.parse("#EXTINF:-1,Local\n"+url,"operator",url::equals).get(0);
            candidates.add(entry);
        }
        List<Entry> result=policy.filter(candidates);
        assertEquals(retained,result.subList(0,retained.size()));
        assertEquals(6,result.size());
        assertEquals("http://198.51.101.3/channel",result.get(5).url);
    }

    @Test public void newerCacheSurvivesDisableRestartAndFailedOrStaleResponses()throws Exception{
        int initial=OfficialBlocklist.count(app);
        assertFalse(OfficialBlocklist.refresh(app,()->true,url->{throw new AssertionError("disabled");}));
        assertTrue(OfficialBlocklist.setEnabled(app,true));
        assertFalse(OfficialBlocklist.refresh(app,()->true,url->{throw new IOException("not deployed");}));
        assertEquals(initial,OfficialBlocklist.count(app));
        long revision=next();
        byte[] replacement=deny(revision,DENIED);
        assertTrue(OfficialBlocklist.refresh(app,()->true,url->{
            assertEquals(BASE+"/blocklist.json",url);
            return replacement;
        }));
        File cache=ReflectionHelpers.getStaticField(OfficialBlocklist.class,"loadedFile");
        assertArrayEquals(replacement,Files.readAllBytes(cache.toPath()));
        assertFalse(OfficialBlocklist.install(app,deny(revision,"other.example.org")));
        assertFalse(OfficialBlocklist.install(app,deny(revision-1,"old.example.org")));
        assertFalse(OfficialBlocklist.refresh(app,()->true,url->bytes("<html>Access denied</html>")));
        boolean[] valid={true};
        byte[] newer=deny(revision+1,"later.example.org");
        assertFalse(OfficialBlocklist.refresh(app,()->valid[0],url->{valid[0]=false;return newer;}));
        assertArrayEquals(replacement,Files.readAllBytes(cache.toPath()));
        assertTrue(OfficialBlocklist.setEnabled(app,false));
        assertFalse(OfficialBlocklist.enabled(app));
        assertEquals(0,OfficialBlocklist.active(app).size());
        ReflectionHelpers.setStaticField(OfficialBlocklist.class,"loadedFile",null);
        assertTrue(OfficialBlocklist.setEnabled(app,true));
        assertEquals(revision,OfficialBlocklist.active(app).revision());
        Files.write(cache.toPath(),bytes("broken"));
        ReflectionHelpers.setStaticField(OfficialBlocklist.class,"loadedFile",null);
        assertEquals(initial,OfficialBlocklist.count(app));
        assertFalse(OfficialBlocklist.install(app,deny(revision-1,"old.example.org")));
        assertTrue(OfficialBlocklist.install(app,replacement));
        assertEquals(revision,OfficialBlocklist.active(app).revision());
    }

    @Test public void subscriptionRefreshUsesSameOriginAndComparesUnfilteredCounts()throws Exception{
        install();
        byte[] original=lines(row("A",DENIED+"/a")+row("B",DENIED+"/b")+row("C","safe.example.org/c"));
        Lists.put(app,"cn",original);
        assertEquals(1,Node.load(app).size());
        byte[] nextRules=deny(next(),"safe.example.org");
        List<String> requests=new ArrayList<>();
        Lists.refreshBuiltins(app,()->true,url->{
            requests.add(url);
            if(url.endsWith("/blocklist.json"))return nextRules;
            return lines(row("X","tiny.example.org/x"));
        });
        assertEquals(Arrays.asList(BASE+"/cn.m3u",BASE+"/blocklist.json"),requests);
        assertArrayEquals(original,Lists.bytes(app,"cn"));
        assertEquals(2,Node.load(app).size());
        assertTrue(OfficialBlocklist.setEnabled(app,false));
        requests.clear();
        Lists.refreshBuiltins(app,()->true,url->{requests.add(url);return original;});
        assertEquals(Arrays.asList(BASE+"/cn.m3u"),requests);
        assertEquals(3,Node.load(app).size());
    }

    @Test public void publicBuildIgnoresPriorChoiceAndNeverContactsThePublisher()throws Exception{
        install();
        configure(new JSONObject().put("subscriptionBase",BASE));
        assertFalse(OfficialBlocklist.available(app));
        assertFalse(OfficialBlocklist.enabled(app));
        assertEquals(0,OfficialBlocklist.count(app));
        assertFalse(OfficialBlocklist.setEnabled(app,true));
        assertThrows(IOException.class,()->AppConfig.asset(app,"blocklist.json"));
        assertFalse(OfficialBlocklist.refresh(app,()->true,url->{throw new AssertionError("no feature");}));
        configure(new JSONObject().put("subscriptionBase",BASE).put("officialBlocklist",true));
        assertTrue(OfficialBlocklist.enabled(app));
    }

    @Test public void filtersOfficialLinesBeforePlaybackCheckingAndExportButNeverPersonalImports()throws Exception{
        install();
        JSONObject directory=new JSONObject().put("schema",1).put("userAgent","Example/1.0")
                .put("routes",new JSONArray().put(new JSONObject().put("region","41").put("carrier","mobile")
                        .put("id","fixture").put("url",BASE+"/fixture.m3u")))
                .put("origins",new JSONArray()).put("migu",BASE+"/mobile.m3u");
        Regional.saveDirectory(app,bytes(directory.toString()));
        Node.prefs(app).edit().putString("profile","all").putBoolean(Regional.MIGU,true).commit();
        for(String feed:Arrays.asList("cn","hn","fixture","migu")){
            byte[] data=lines(row(feed,DENIED+"/"+feed)+row(feed,"safe.example.org/"+feed));
            if(feed.equals("cn")||feed.equals("hn"))Lists.put(app,feed,data);
            else Regional.install(app,feed,data);
        }
        assertEquals(4,Lists.forPlayback(app).size());
        assertEquals(4,Node.load(app).size());
        assertEquals(4,Catalog.parse(Node.ranked(app)).size());
        assertFalse(Node.ranked(app).contains(DENIED));
        assertEquals(3,Lists.local(app).size());
        assertEquals(1,Lists.one(app,"cn").size());
        assertEquals(1,Node.henan(app).size());
        assertEquals(2,Node.parse(Lists.bytes(app,"hn")).size());
        assertEquals(2,Regional.cached(app,"migu").size());
        PersonalFeeds.save(app,null,"mine","https://"+DENIED+"/direct",false,null);
        List<Channel> all=ChannelGuide.load(app);
        assertTrue(all.get(all.size()-1).personal);
        assertEquals(4,Node.load(app).size());
        byte[] imported=lines(row("local",DENIED+"/imported"));
        Lists.put(app,Lists.localId(app),imported);
        Node.prefs(app).edit().putString("profile","custom").commit();
        assertEquals(1,Node.load(app).size());
        assertTrue(Node.ranked(app).contains(DENIED));
        Lists.saveExtra(app,imported);
        assertEquals(1,Lists.forPlayback(app).size());
    }

    @Test public void activePictureIsUninterruptedAndNextTuneUsesOnlyTheRetainedBackup()throws Exception{
        install();
        OfficialBlocklist.setEnabled(app,false);
        Lists.put(app,"cn",lines(row("A",DENIED+"/current")+row("A","safe.example.org/backup")));
        try(ActivityController<LiveActivityTest.Harness> controller=Robolectric.buildActivity(LiveActivityTest.Harness.class).setup()){
            LiveActivityTest.Harness a=controller.get();
            a.choose(a.shown.get(0));
            assertEquals("https://"+DENIED+"/current",a.plays.get(0));
            a.quickMenu();
            LiveSession first=a.session;
            assertTrue(a.setOfficialBlocklist(true));
            assertSame(first,a.session);
            assertEquals(0,a.releases);
            assertEquals(1,a.shown.get(0).sources.size());
            assertEquals("https://safe.example.org/backup",a.shown.get(0).sources.get(0).url);
            a.step(1);
            assertEquals(2,a.plays.size());
            assertEquals("https://safe.example.org/backup",a.plays.get(1));
            a.restoreStation(null);
            assertTrue(OfficialBlocklist.enabled(a));
            assertTrue(a.setOfficialBlocklist(false));
            assertEquals(2,a.shown.get(0).sources.size());
            assertEquals(2,a.plays.size());
        }
    }

    @Test public void emptySelectionCanTurnFilteringOffWithoutErasingPersonalHiddenState()throws Exception{
        install();
        Lists.put(app,"cn",lines(row("A",DENIED+"/only")));
        try(ActivityController<LiveActivityTest.Harness> controller=Robolectric.buildActivity(LiveActivityTest.Harness.class).setup()){
            LiveActivityTest.Harness a=controller.get();
            a.openLast();
            assertTrue(a.shown.isEmpty());
            assertNotNull(a.chooser);
            assertTrue(a.setOfficialBlocklist(false));
            assertEquals(1,a.shown.size());
            HiddenChannels.hide(a,a.shown.get(0));
            assertTrue(a.setOfficialBlocklist(true));
            assertTrue(a.setOfficialBlocklist(false));
            assertTrue(a.shown.isEmpty());
            assertEquals(1,HiddenChannels.items(a).size());
            assertFalse(OfficialBlocklist.enabled(a));
        }
    }
}
