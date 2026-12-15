package app.kankantv.player;

import android.content.Context;
import android.net.*;
import android.os.Looper;
import android.view.KeyEvent;
import android.view.View;
import java.util.concurrent.TimeUnit;
import java.io.*;
import java.net.InetAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.util.*;
import org.json.JSONObject;
import org.junit.*;
import org.junit.runner.RunWith;
import org.robolectric.*;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.*;
import static org.junit.Assert.*;
import static org.robolectric.Shadows.shadowOf;

@RunWith(RobolectricTestRunner.class)
@Config(sdk={30,35})
public class RegionalTest {
    Context app;
    Network wifi;
    ConnectivityManager cm;
    NetworkCapabilities caps;
    byte[] manifest;
    static byte[] playlist(String name, String url){
        return ("#EXTM3U\n#EXTINF:-1 group-title=\"频道\","+name+"\n"+url+"\n").getBytes(StandardCharsets.UTF_8);
    }
    static byte[] single(String station) {
        return playlist(station,"https://example.org/"+station+".m3u8");
    }
    @Before public void init() throws Exception {
        app=RuntimeEnvironment.getApplication();
        TestAccess.accept(app);
        Node.prefs(app).edit().putBoolean("quietChecks",false).commit();
        Node.busy=false;Node.watching=false;
        Regional.invalidate();CarrierDirectory.activate(null);
        cm=app.getSystemService(ConnectivityManager.class);
        shadowOf(cm).setActiveNetworkInfo(ShadowNetworkInfo.newInstance(NetworkInfo.DetailedState.CONNECTED,
                ConnectivityManager.TYPE_WIFI,0,true,NetworkInfo.State.CONNECTED));
        wifi=cm.getActiveNetwork();
        caps=ShadowNetworkCapabilities.newInstance();
        shadowOf(caps).addTransportType(NetworkCapabilities.TRANSPORT_WIFI);
        shadowOf(cm).setNetworkCapabilities(wifi,caps);
        assertEquals(wifi,Node.wifi(app));
        String path=System.getenv("KANKAN_REGION_INDEX");
        assertNotNull("Missing generated region fixture",path);
        manifest=Files.readAllBytes(Paths.get(path));
        Regional.saveDirectory(app,manifest);
        Lists.migrate(app);
        Lists.save(app,"cn",single("CCTV1"),false);
        Lists.save(app,"hn",single("Henan"),false);
    }
    @After public void finish(){
        Regional.invalidate();CarrierDirectory.activate(null);Node.watching=false;Node.busy=false;
    }
    private void manual(String code,String carrier){
        assertTrue(Regional.select(app,new Regional.Area(code,carrier),false,wifi,true));
    }
    @Test public void dualStackAgreementAndUnknownCarrierNeverAssumeMobile() throws Exception {
        Regional.Area mobile=new Regional.Area("41","mobile"),telecom=new Regional.Area("41","telecom");
        Regional.Area other=new Regional.Area("32","mobile");
        Regional.Area none=new Regional.Area("00","unknown");
        Regional.Area partial=new Regional.Area("41","unknown");
        assertSame(mobile,Broadband.decide(mobile,mobile,null));
        assertSame(mobile,Broadband.decide(mobile,none,null));
        assertSame(mobile,Broadband.decide(null,mobile,null));
        assertSame(telecom,Broadband.decide(partial,telecom,null));
        assertSame(telecom,Broadband.decide(telecom,partial,null));
        assertEquals("41.unknown",Broadband.decide(mobile,telecom,null).key());
        assertEquals("00.unknown",Broadband.decide(mobile,other,null).key());
        assertSame(other,Broadband.decide(mobile,other,"32.mobile"));
        assertEquals("00.unknown",Broadband.decide(mobile,other,"44.telecom").key());
        assertEquals("00.unknown",Broadband.parse("{}".getBytes(StandardCharsets.UTF_8)).key());
    }
    @Test public void boundHttpsClientsDoNotFollowRedirectsOrMixAddressFamilies() throws Exception{
        InetAddress v4=InetAddress.getByName("1.1.1.1");
        InetAddress v6=InetAddress.getByName("2606:4700:4700::1111");
        List<List<InetAddress>> sets=Broadband.families(new InetAddress[]{
            v6,v4,v4,InetAddress.getByName("192.168.0.1"),InetAddress.getByName("::1")});
        assertEquals(2,sets.size());
        assertEquals(Collections.singletonList(v4),sets.get(0));
        assertEquals(Collections.singletonList(v6),sets.get(1));
        javax.net.SocketFactory factory=wifi.getSocketFactory();
        okhttp3.OkHttpClient client=Broadband.client("node.example.org",factory,sets.get(1));
        assertSame(factory,client.socketFactory());
        assertEquals(sets.get(1),client.dns().lookup("node.example.org"));
        assertThrows(java.net.UnknownHostException.class,()->client.dns().lookup("example.org"));
        assertFalse(client.followRedirects());
        assertTrue(client.retryOnConnectionFailure());
        assertTrue(client.callTimeoutMillis()<=5000);
    }
    @Test public void onlyLocalPlaybackOnThisLinkCanBreakATie() throws Exception{
        manual("41","mobile");
        Broadband.playing(app,CarrierDirectory.parse("migu",single("Mobile")).get(0));
        assertNull(Broadband.recent(wifi));
        Broadband.playing(app,Node.parse(single("National")).get(0));
        assertNull(Broadband.recent(wifi));
        Broadband.playing(app,CarrierDirectory.parse("hnyd",single("Local")).get(0));
        assertEquals("41.mobile",Broadband.recent(wifi));
        assertNull(Broadband.recent(null));
        Regional.invalidate();
        assertNull(Broadband.recent(wifi));
    }
    @Test public void registryCanChangeWithoutAnAppRelease() throws Exception{
        JSONObject data=new JSONObject(new String(manifest,StandardCharsets.UTF_8));
        int count=CarrierDirectory.size();
        assertTrue(count>=30);
        assertEquals(data.getJSONArray("routes").length(),count);
        assertEquals(data.getString("userAgent"),CarrierDirectory.userAgent());
        JSONObject row=data.getJSONArray("routes").getJSONObject(0);
        row.put("id","newfeed").put("url","https://cdn.example.org/newfeed.m3u");
        Regional.saveDirectory(app,data.toString().getBytes(StandardCharsets.UTF_8));
        CarrierDirectory.activate(null);
        Regional.restoreDirectory(app);
        assertEquals("newfeed",CarrierDirectory.id(row.getString("region"),row.getString("carrier")));
        row.put("url","https://example.org/newfeed.m3u");
        assertThrows(IOException.class,()->Regional.saveDirectory(app,data.toString().getBytes(StandardCharsets.UTF_8)));
        assertThrows(IOException.class,()->Regional.saveDirectory(app,new byte[0]));
        assertThrows(IllegalArgumentException.class,()->CarrierDirectory.url("../unknown"));
        CarrierDirectory.activate(null);
        Regional.restoreDirectory(app);
        assertEquals("newfeed",CarrierDirectory.id(row.getString("region"),row.getString("carrier")));
    }
    @Test public void knownCollisionsAreMappedByTheDirectoryOnly(){
        assertEquals("hunyd",CarrierDirectory.id("43","mobile"));
        assertEquals("hnyd",CarrierDirectory.id("41","mobile"));
        assertEquals("hndx",CarrierDirectory.id("41","telecom"));
        assertEquals("shxyd",CarrierDirectory.id("14","mobile"));
        assertEquals("sxyd",CarrierDirectory.id("61","mobile"));
        assertEquals("hebyd",CarrierDirectory.id("13","mobile"));
        assertEquals("hbyd",CarrierDirectory.id("42","mobile"));
        assertNotEquals(CarrierDirectory.id("23","telecom"),CarrierDirectory.id("23","unicom"));
        assertNull(CarrierDirectory.id("00","unicom"));
        assertNull(CarrierDirectory.id("41","unknown"));
    }
    @Test public void rejectsUnexpectedDirectoryHostsAndUnsafeClientLabels() throws Exception {
        Set<String> hosts=Collections.singleton("cdn.example.org");
        assertTrue(CarrierDirectory.decode(hosts,manifest).routeCount()>=30);
        assertThrows(IOException.class,()->CarrierDirectory.decode(Collections.singleton("other.example.org"),manifest));
        JSONObject data=new JSONObject(new String(manifest,StandardCharsets.UTF_8));
        for(String invalid:new String[]{"","Bad\r\nLabel","非 ASCII",new String(new char[129]).replace('\0','X')}){
            data.put("userAgent",invalid);
            assertThrows(IOException.class,()->CarrierDirectory.decode(hosts,data.toString().getBytes(StandardCharsets.UTF_8)));
        }
    }
    @Test public void onlyMatchingCacheIsVisibleAndHomeFallbackNeverCrossesProviders() throws Exception {
        manual("41","mobile");
        Regional.install(app,"hnyd",single("LocalMobile"));
        Regional.install(app,"hndx",single("LocalTelecom"));
        assertEquals(3,Node.load(app).size());
        assertEquals("LocalMobile",Node.load(app).get(0).name);
        String old=Node.resultKey(app,"stream");
        manual("41","telecom");
        assertEquals(2,Node.load(app).size());
        assertNotEquals(old,Node.resultKey(app,"stream"));
        assertEquals("LocalTelecom",Node.load(app).get(0).name);
        assertEquals("CCTV1",Node.load(app).get(1).name);
        manual("23","unicom");
        assertEquals(1,Node.load(app).size());
        assertEquals("CCTV1",Node.load(app).get(0).name);
        Lists.save(app,Lists.localId(app),single("Personal"),false);
        assertEquals("Personal",Node.load(app).get(0).name);
        manual("41","unknown");
        assertEquals(1,Node.load(app).size());
    }
    @Test public void newImportsAreProviderSpecificAndOlderFilesSurvive() throws Exception {
        manual("41","telecom");
        Lists.save(app,Lists.localId(app),single("MyTelecom"),false);
        assertEquals("MyTelecom",Lists.local(app).get(0).name);
        manual("41","mobile");
        assertEquals("Henan",Lists.local(app).get(0).name);
        Lists.save(app,Lists.localId(app),single("MyMobile"),false);
        assertEquals("MyMobile",Lists.local(app).get(0).name);
        manual("41","telecom");
        assertEquals("MyTelecom",Lists.local(app).get(0).name);
        manual("44","unicom");
        Lists.put(app,"local-44",single("Previous"));
        assertEquals("Previous",Lists.local(app).get(0).name);
    }
    @Test public void sourceRefreshIsAtomicAndDoesNotFloodOtherRegions() throws Exception {
        manual("32","mobile");
        List<String> requests=new ArrayList<>();
        Regional.Fetch load=id->{requests.add(id);return single("JS");};
        Regional.refresh(app,wifi,false,load,()->true);
        Regional.refresh(app,wifi,false,load,()->true);
        assertEquals(Collections.singletonList("jsyd"),requests);
        String status=Regional.refresh(app,wifi,true,id->"<html>error</html>".getBytes(StandardCharsets.UTF_8),()->true);
        assertTrue(status.contains("缓存"));
        assertEquals("JS",Regional.cached(app,"jsyd").get(0).name);
        Regional.refresh(app,wifi,true,id->{manual("41","telecom");return single("Stale");},()->true);
        assertEquals("JS",Regional.cached(app,"jsyd").get(0).name);
        assertFalse(Regional.accepts(app,wifi,"jsyd"));
    }
    @Test public void miguOnlyWithExplicitMobileSelection() throws Exception{
        manual("41","mobile");
        Regional.install(app,"migu",single("Sports"));
        assertFalse(Regional.desired(app).contains("migu"));
        Node.prefs(app).edit().putBoolean(Regional.MIGU,true).commit();
        assertTrue(Regional.desired(app).contains("migu"));
        assertTrue(Regional.accepts(app,wifi,"migu"));
        assertEquals("移动咪咕",Lists.local(app).get(0).group);
        manual("41","telecom");
        assertFalse(Regional.desired(app).contains("migu"));
        assertFalse(Regional.accepts(app,wifi,"migu"));
    }
    @Test public void publicImportsAndUnreviewedOriginsRemainRestricted() throws Exception{
        for(String value:Arrays.asList("http://10.0.0.1/path.m3u8","rtsp://192.0.2.5/video",
                "http://127.0.0.1/private","http://169.254.1.1/test","http://192.168.0.1/")){
            byte[] data=playlist("Bad",value);
            assertThrows(IOException.class,()->CarrierDirectory.parse("hnyd",data));
            assertThrows(IOException.class,()->Node.parse(data));
        }
        Catalog.Entry item=CarrierDirectory.parse("hnyd",single("A")).get(0);
        manual("41","mobile");
        assertTrue(CarrierMedia.allowed(app,wifi,item,item.url));
        assertFalse(CarrierMedia.allowed(app,wifi,item,"http://10.0.0.1/"));
        assertFalse(CarrierMedia.addressAllowed(item,item.url,InetAddress.getByName("10.0.0.1")));
        manual("41","telecom");
        assertFalse(CarrierMedia.allowed(app,wifi,item,item.url));
        assertNull(Node.parse(single("Local")).get(0).operator);
    }
    @Test public void annotateOnlyDeclaredProvidersAndPreserveStreamVariants() throws Exception{
        String address="https://example.org/video.m3u8?live=1";
        assertEquals(address,CarrierDirectory.parse("hunyd",playlist("Hunan",address+"$line 4K UHD")).get(0).url);
        assertEquals(address+"$key",CarrierDirectory.parse("hnyd",playlist("Henan",address+"$key")).get(0).url);
        manual("41","telecom");
        Regional.install(app,"hndx",playlist("CCTV-1高清","https://example.org/local.m3u8"));
        List<ChannelGuide.Channel> channels=ChannelGuide.load(app);
        assertEquals(1,channels.size());
        assertEquals(2,channels.get(0).sources.size());
        assertEquals("CCTV1",channels.get(0).name);
        assertNull(ChannelGuide.commonName("CCTV16-4K"));
    }
    @Test public void privateAndRtspFixturesNeverEnterHttpChecksOrExports() throws Exception{
        String fixture=System.getenv("KANKAN_REGION_SAMPLES");
        assertNotNull("Missing generated carrier fixtures",fixture);
        for(String[] triplet:new String[][]{{"21","telecom","lndx"},{"15","unicom","nmglt"},{"42","unicom","hblt"}}){
            manual(triplet[0],triplet[1]);
            String id=triplet[2];
            Regional.install(app,id,Files.readAllBytes(Paths.get(fixture,"sample-"+id+".m3u")));
            List<Catalog.Entry> rows=Lists.localPlayback(app);
            assertFalse(rows.isEmpty());
            assertTrue(Lists.local(app).isEmpty());
            assertEquals(1,Node.load(app).size());
            assertEquals(1,Node.parse(Node.ranked(app).getBytes(StandardCharsets.UTF_8)).size());
            Catalog.Entry item=rows.get(0);
            assertTrue(CarrierMedia.allowed(app,wifi,item,item.url));
            assertFalse(CarrierMedia.allowed(app,wifi,item,"http://127.0.0.1/"));
            assertFalse(CarrierMedia.addressAllowed(item,item.url,InetAddress.getByName("192.168.0.1")));
            if(item.url.startsWith("rtsp:"))assertNotNull(RtspSockets.endpoint(item.url));
        }
    }
    public static class Player extends LiveActivityTest.Harness {
        final Queue<Runnable> tasks=new ArrayDeque<>();
        Regional.Area detected=new Regional.Area("41","mobile");
        List<String> requests=new ArrayList<>();
        int lookups, directories, builtinUpdates;
        @Override boolean autoOpen(){return true;}
        @Override void regionTask(Runnable task){tasks.add(task);}
        @Override void regionLookupTask(Runnable task){tasks.add(task);}
        @Override void fetchDirectory(Network n,boolean force){if(force)directories++;}
        @Override void fetchBuiltins(Network n,Regional.Current current){if(current.valid())builtinUpdates++;}
        @Override Regional.Area readArea(Network n){lookups++;return detected;}
        @Override byte[] readRegionalList(Network n,String id){requests.add(id);return single(id);}
        void next(){tasks.remove().run();shadowOf(Looper.getMainLooper()).idle();}
    }
    private String rememberRegionalStation() throws Exception {
        manual("41","mobile");
        Regional.install(app,"hnyd",single("hnyd"));
        String id=ChannelGuide.load(app).get(0).id;
        Node.prefs(app).edit().putBoolean(Regional.AUTO,true).putString("lastStation",id).commit();
        Regional.invalidate();
        return id;
    }
    public static class OpeningPlayer extends Player {
        @Override LiveSession createEngine(LiveEngine.Listener e){
            if(!plays.isEmpty())return super.createEngine(e);
            events=e;
            return new LiveSession(){
                public void play(String url){plays.add(url);}
                public void pause(){}
                public void resume(){}
                public void release(){releases++;}
            };
        }
    }
    private void advance(long ms){shadowOf(Looper.getMainLooper()).idleFor(ms,TimeUnit.MILLISECONDS);}

    @Test public void aTransientMissRetriesOnceAndStartsOnlyTheRememberedStation()throws Exception{
        String id=rememberRegionalStation();
        try(ActivityController<Player> c=Robolectric.buildActivity(Player.class).setup()){
            Player a=c.get();
            assertTrue(a.openingCatalog);
            assertFalse(a.firstCatalogSync);
            a.detected=null;a.next();
            assertEquals(1,a.lookups);
            assertTrue(a.plays.isEmpty());
            a.detected=new Regional.Area("41","mobile");
            advance(400);a.next();
            assertEquals(2,a.lookups);
            assertEquals(id,a.channel.id);
            a.next();
            assertTrue(a.rendering);
            assertEquals(1,a.plays.size());
            assertTrue(a.tasks.isEmpty());
        }
    }

    @Test public void failedRegionalStartupNeverAssumesTheOldNetworkOrLoops()throws Exception{
        String id=rememberRegionalStation();
        try(ActivityController<Player> c=Robolectric.buildActivity(Player.class).setup()){
            Player a=c.get();
            a.detected=null;a.next();
            advance(400);a.next();
            assertEquals(2,a.lookups);
            a.next();
            assertTrue(a.requests.isEmpty());
            assertFalse(Regional.active(app,wifi));
            assertEquals("CCTV1",a.channel.name);
            assertEquals(id,a.prefs().getString("lastStation",""));
            advance(5000);
            assertTrue(a.tasks.isEmpty());assertEquals(1,a.plays.size());
        }
    }

    @Test public void leavingTheForegroundCancelsTheSecondLookupAndOpeningDeadline()throws Exception{
        rememberRegionalStation();
        try(ActivityController<Player> c=Robolectric.buildActivity(Player.class).setup()){
            Player a=c.get();
            a.detected=null;a.next();c.pause().stop();
            advance(5000);
            assertTrue(a.tasks.isEmpty());assertEquals(1,a.lookups);
            assertTrue(a.plays.isEmpty());assertFalse(a.openingCatalog);
        }
    }

    @Test public void aLocalStationIsRestoredWithoutAnyNationalLineAttempts() throws Exception {
        String id=rememberRegionalStation();
        try(ActivityController<OpeningPlayer> c=Robolectric.buildActivity(OpeningPlayer.class).setup()){
            OpeningPlayer a=c.get();
            advance(500);
            assertTrue(a.plays.isEmpty());assertNull(a.events);
            a.next();a.next();
            assertEquals(id,a.channel.id);
            assertEquals(1,a.plays.size());
            a.events.onPlaying();
            assertTrue(a.rendering);
            advance(5000);
            assertEquals(1,a.plays.size());
        }
    }
    @Test public void lateLocalMatchDoesNotInterruptOutputAndRestoresOnNextOpen() throws Exception {
        String id=rememberRegionalStation();
        try(ActivityController<Player> c=Robolectric.buildActivity(Player.class).setup()){
            Player a=c.get();
            advance(LiveActivity.RESTORE_SYNC_MS+30);
            assertEquals("CCTV1",a.channel.name);
            assertEquals(id,a.prefs().getString("lastStation",""));
            a.next();a.next();
            assertEquals("CCTV1",a.channel.name);
            assertEquals(1,a.plays.size());
            assertEquals(Collections.singletonList("hnyd"),a.requests);
            assertEquals(id,a.prefs().getString("lastStation",""));
            c.pause().stop().restart().start().resume().visible();
            assertEquals("hnyd",a.channel.name);
            assertEquals(2,a.plays.size());
            a.next();
            assertEquals(1,a.lookups);
            assertEquals(2,a.directories);
            assertEquals(2,a.builtinUpdates);
            assertEquals(Arrays.asList("hnyd","hnyd"),a.requests);
            assertEquals(2,a.plays.size());
        }
    }
    @Test public void timeoutDoesNotRetuneWhileTheFirstFrameIsStillPending() throws Exception {
        String id=rememberRegionalStation();
        try(ActivityController<OpeningPlayer> c=Robolectric.buildActivity(OpeningPlayer.class).setup()){
            OpeningPlayer a=c.get();
            advance(LiveActivity.RESTORE_SYNC_MS+30);
            LiveSession original=a.session;
            assertNotNull(original);
            a.next();a.next();
            assertSame(original,a.session);
            assertFalse(a.rendering);
            a.events.onPlaying();
            assertEquals("CCTV1",a.channel.name);assertEquals(1,a.plays.size());
            assertEquals(id,a.prefs().getString("lastStation",""));
        }
    }

    @Test public void manualTuneBeatsLateLastStationRestore() throws Exception {
        rememberRegionalStation();
        try(ActivityController<Player> c=Robolectric.buildActivity(Player.class).setup()){
            Player a=c.get();
            a.choose(a.shown.get(0));
            a.next();a.next();advance(5000);
            assertEquals("CCTV1",a.channel.name);
            assertEquals(1,a.plays.size());
            assertEquals(a.channel.id,a.prefs().getString("lastStation",""));
            assertFalse(a.openingCatalog);
        }
    }

    @Test public void firstInstallIndicatorsShowRealPhasesWhileWaitingForFirstLocalList(){
        try(ActivityController<Player> c=Robolectric.buildActivity(Player.class).setup()){
            Player a=c.get();
            assertTrue(a.firstCatalogSync);assertTrue(a.areaResolving);
            assertTrue(a.player.syncBar.isIndeterminate());
            assertEquals(View.VISIBLE,a.player.syncBar.getVisibility());
            assertEquals("首次安装，正在同步频道",a.player.statusChannel.getText().toString());
            assertEquals("正在识别地区",a.player.status.getText().toString());
            a.detected=new Regional.Area("32","mobile");a.next();
            assertFalse(a.areaResolving);assertTrue(a.openingCatalog);
            assertEquals("正在加载本地频道",a.player.status.getText().toString());
            assertTrue(a.plays.isEmpty());
            a.next();
            assertEquals("jsyd",a.channel.name);assertEquals(1,a.plays.size());
            assertFalse(a.openingCatalog);assertEquals(View.GONE,a.player.syncBar.getVisibility());
            advance(5000);assertEquals(1,a.plays.size());
        }
    }
    @Test public void failedFirstNationalStationAdvancesBeforeLateLocalListWithoutStealingPlayback()throws Exception{
        Lists.save(app,"cn",PlaybackRefreshTest.list("ABC",1),false);
        try(ActivityController<OpeningPlayer> c=Robolectric.buildActivity(OpeningPlayer.class).setup()){
            OpeningPlayer a=c.get();
            assertNull(a.channel);
            a.acceptCatalog(ChannelGuide.load(a));
            assertFalse(a.rendering);assertTrue(a.plays.isEmpty());
            advance(LiveActivity.FIRST_SYNC_MS+20);
            assertEquals("A",a.channel.name);
            a.events.onFailure("连接超时");advance(5);
            assertEquals(2,a.plays.size());assertTrue(a.rendering);
            assertEquals("B",a.channel.name);
            LiveSession playing=a.session;
            a.next();a.next();
            assertEquals(2,a.plays.size());assertSame(playing,a.session);
            assertEquals("B",a.channel.name);
            a.step(-1);assertEquals(3,a.plays.size());
            assertNotEquals("B",a.channel.name);
        }
    }
    @Test public void switchingBackToAutomaticKeepsPlaybackAndUsesConfirmedNetworkWithoutRestart()throws Exception{
        try(ActivityController<Player> c=Robolectric.buildActivity(Player.class).setup()){
            Player a=c.get();a.next();a.next();
            assertTrue(Regional.active(a,wifi));
            assertTrue(a.chooseArea("41","telecom"));
            assertFalse(Regional.auto(a));assertTrue(a.areaLoading);
            LiveSession initial=a.session;
            a.detectArea();
            assertTrue(Regional.auto(a));assertTrue(Regional.active(a,wifi));
            assertEquals("mobile",Node.carrier(a));assertTrue(a.areaResolving);
            a.next();assertTrue(a.areaResolving);
            a.next();assertFalse(a.areaResolving);a.next();
            assertEquals(2,a.lookups);assertSame(initial,a.session);assertEquals(1,a.plays.size());
        }
    }
    @Test public void oldManualChoiceIsNotNetworkProofAndLateWorkCannotReplaceTheNewChoice()throws Exception{
        manual("41","telecom");
        try(ActivityController<Player> c=Robolectric.buildActivity(Player.class).setup()){
            Player a=c.get();
            LiveSession active=a.session;
            a.detectArea();assertFalse(Regional.active(a,wifi));
            assertTrue(a.chooseArea("33","unicom"));
            a.detectArea();
            assertFalse(Regional.active(a,wifi));
            a.next();a.next();a.next();a.next();a.next();
            assertEquals(1,a.lookups);
            assertEquals("41",Node.region(a));assertEquals("mobile",Node.carrier(a));
            assertSame(active,a.session);
            assertEquals(Collections.singletonList("hnyd"),a.requests);
        }
    }
    @Test public void availableLastNationalStationStartsStraightAway()throws Exception{
        String id=ChannelGuide.load(app).get(0).id;
        Node.prefs(app).edit().putString("lastStation",id).commit();
        try(ActivityController<Player> c=Robolectric.buildActivity(Player.class).setup()){
            Player a=c.get();
            assertFalse(a.openingCatalog);assertTrue(a.rendering);
            assertEquals(id,a.channel.id);
            a.next();a.next();
            assertEquals(1,a.plays.size());assertEquals(id,a.channel.id);
        }
    }
    @Test public void truncatedCatalogueDoesNotReplaceFullIndex()throws Exception{
        JSONObject data=new JSONObject(new String(manifest,StandardCharsets.UTF_8));
        int before=CarrierDirectory.size();
        data.put("routes",new org.json.JSONArray().put(data.getJSONArray("routes").get(0)));
        assertThrows(IOException.class,()->Regional.saveDirectory(app,data.toString().getBytes(StandardCharsets.UTF_8)));
        assertEquals(before,CarrierDirectory.size());
    }
    @Test public void autoMatchDoesNotRequireSsidOrRestartPlayback() throws Exception{
        assertTrue(Regional.auto(app));assertFalse(Node.prefs(app).contains("home"));
        try(ActivityController<Player> c=Robolectric.buildActivity(Player.class).setup()){
            Player a=c.get();
            assertTrue(a.plays.isEmpty());assertTrue(a.openingCatalog);
            assertTrue(a.areaLoading);a.next();a.next();
            assertFalse(a.areaLoading);assertEquals(1,a.plays.size());
            assertEquals(Collections.singletonList("hnyd"),a.requests);
            assertEquals(3,a.all.size());
            assertTrue(Node.prefs(a).getString("home","").isEmpty());
            Node.prefs(a).edit().putString(ReportSync.HOST,AppConfig.service(a)).commit();
            assertFalse(ReportSync.enabled(a));
        }
    }
    @Test public void manualChoiceWinsOverOldLookupAndOldCarrierReply() throws Exception{
        try(ActivityController<Player> c=Robolectric.buildActivity(Player.class).setup()){
            Player a=c.get();
            assertTrue(a.chooseArea("41","telecom"));
            a.next();
            a.next();
            assertEquals(Arrays.asList("hndx"),a.requests);
            assertEquals(2,a.all.size());
            assertEquals("telecom",Node.carrier(a));
            assertFalse(Regional.auto(a));assertEquals(1,a.plays.size());
            assertTrue(a.chooseArea("32","mobile"));
            assertTrue(a.chooseArea("33","mobile"));
            a.next();a.next();
            assertEquals(Arrays.asList("hndx","zjyd"),a.requests);
            assertEquals("33",Node.region(a));
        }
    }
    @Test public void failedOrUnknownLookupKeepsNationalAndDoesNotGuessProvider() throws Exception {
        try(ActivityController<Player> c=Robolectric.buildActivity(Player.class).setup()){
            Player a=c.get();
            a.detected=new Regional.Area("41","unknown");a.next();advance(400);a.next();a.next();
            assertTrue(a.requests.isEmpty());assertEquals(1,a.all.size());
            a.detectArea();a.detected=null;a.next();advance(400);a.next();a.next();
            assertEquals(1,a.all.size());assertEquals(1,a.plays.size());
            assertFalse(a.areaLoading);
        }
    }
    @Test public void networkChangeCancelsOldWorkAndCellularLoadsNothing(){
        try(ActivityController<Player> c=Robolectric.buildActivity(Player.class).setup()){
            Player a=c.get();
            a.next();
            shadowOf(caps).addTransportType(NetworkCapabilities.TRANSPORT_CELLULAR);
            a.areas.networkChanged();a.next();
            assertFalse(a.areaLoading);assertTrue(a.requests.isEmpty());assertEquals(1,a.shown.size());
            shadowOf(caps).removeTransportType(NetworkCapabilities.TRANSPORT_CELLULAR);
            a.areas.networkChanged();a.detected=new Regional.Area("32","mobile");
            a.next();a.next();
            assertEquals("32",Node.region(a));
            assertEquals(Collections.singletonList("jsyd"),a.requests);
        }
    }
    public static class VpnPlayer extends Player {
        @Override boolean networkAvailable(){return Node.viewNetwork(this)!=null;}
    }

    @Test public void vpnChangesRestoreTheNationalFallbackAndRecheckRegionalEvidence() throws Exception {
        try(ActivityController<VpnPlayer> controller=Robolectric.buildActivity(VpnPlayer.class).setup()){
            VpnPlayer a=controller.get();
            a.next();a.next();
            assertEquals(1,a.lookups);
            assertTrue(Regional.active(a,wifi));
            Catalog.Entry operator=Regional.cached(a,"hnyd").get(0);
            assertTrue(CarrierMedia.allowed(a,wifi,operator,operator.url));
            int requests=a.requests.size(), directories=a.directories;
            shadowOf(caps).addTransportType(NetworkCapabilities.TRANSPORT_VPN);
            a.areas.networkChanged();a.next();
            assertEquals(1,a.lookups);
            assertEquals(requests,a.requests.size());
            assertEquals(directories,a.directories);
            assertFalse(Regional.active(a,wifi));
            assertFalse(Regional.accepts(a,wifi,"hnyd"));
            assertFalse(CarrierMedia.allowed(a,wifi,operator,operator.url));
            assertTrue(a.networkAvailable());
            assertEquals(1,a.shown.size());
            assertEquals("CCTV1",a.channel.name);
            assertFalse(a.waiting);
            assertTrue(a.plays.get(a.plays.size()-1).contains("CCTV1"));
            shadowOf(caps).removeTransportType(NetworkCapabilities.TRANSPORT_VPN);
            a.areas.networkChanged();a.next();a.next();
            assertEquals(2,a.lookups);
            assertTrue(Regional.active(a,wifi));
            assertTrue(CarrierMedia.allowed(a,wifi,operator,operator.url));
            assertTrue(a.shown.size()>1);
        }
    }

    @Test public void manualRegionDoesNotGrantVpnCarrierAccessOrLeakTheImportedPlaylist() throws Exception {
        manual("41","mobile");
        Regional.install(app,"hnyd",single("Local"));
        Catalog.Entry operator=Regional.cached(app,"hnyd").get(0);
        Lists.save(app,Lists.localId(app),single("Imported"),false);
        shadowOf(caps).addTransportType(NetworkCapabilities.TRANSPORT_VPN);
        assertFalse(Regional.accepts(app,wifi,"hnyd"));
        assertFalse(CarrierMedia.allowed(app,wifi,operator,operator.url));
        assertEquals(1,Lists.forPlayback(app).size());
        assertEquals("CCTV1",Lists.forPlayback(app).get(0).name);
        List<String> requests=new ArrayList<>();
        Lists.refreshBuiltins(app,()->true,url->{requests.add(url);return single("CCTV1");});
        assertTrue(requests.contains(AppConfig.asset(app,"cn.m3u")));
        assertFalse(requests.contains(AppConfig.asset(app,"hn.m3u")));
        Node.prefs(app).edit().putString("profile","custom").commit();
        assertEquals("Imported",Lists.forPlayback(app).get(0).name);
        assertEquals(1,Lists.forPlayback(app).size());
    }

    @Test public void physicalKeysWrapWithoutDoubleStepping(){
        try(ActivityController<LiveActivityTest.Harness> c=Robolectric.buildActivity(LiveActivityTest.Harness.class).setup()){
            LiveActivityTest.Harness a=c.get();
            manual("41","mobile");a.reload();a.choose(a.shown.get(0));
            for(int key:new int[]{KeyEvent.KEYCODE_CHANNEL_UP,KeyEvent.KEYCODE_CHANNEL_DOWN,KeyEvent.KEYCODE_MEDIA_NEXT,KeyEvent.KEYCODE_MEDIA_PREVIOUS,KeyEvent.KEYCODE_PAGE_DOWN,KeyEvent.KEYCODE_PAGE_UP}){
                int before=a.plays.size();
                a.dispatchKeyEvent(new KeyEvent(KeyEvent.ACTION_DOWN,key));
                a.dispatchKeyEvent(new KeyEvent(0,0,KeyEvent.ACTION_DOWN,key,1));
                a.dispatchKeyEvent(new KeyEvent(KeyEvent.ACTION_UP,key));
                assertEquals(before+1,a.plays.size());
                assertSame(a.shown.get((before&1)),a.channel);
            }
            assertEquals(101,a.stationNumber(a.shown.get(1)));
            for(int digit:new int[]{1,0,1})
                a.dispatchKeyEvent(new KeyEvent(KeyEvent.ACTION_DOWN,KeyEvent.KEYCODE_NUMPAD_0+digit));
            a.dispatchKeyEvent(new KeyEvent(KeyEvent.ACTION_UP,KeyEvent.KEYCODE_NUMPAD_ENTER));
            assertSame(a.shown.get(1),a.channel);
            assertFalse(a.handleTuneKey(new KeyEvent(KeyEvent.ACTION_DOWN,KeyEvent.KEYCODE_VOLUME_UP),true));
        }
    }
}
