package app.kankantv.player;

import android.content.Context;
import app.kankantv.player.Catalog.Entry;
import app.kankantv.player.Catalog.SourceClass;
import app.kankantv.player.ChannelGuide.Channel;
import java.net.InetAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import org.json.JSONObject;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import static org.junit.Assert.*;
import static app.kankantv.player.Catalog.SourceClass.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk={27,35})
public class SourceClassTest {
    private Context app;

    @Before public void init(){
        app=RuntimeEnvironment.getApplication();
        TestAccess.accept(app);
        Node.busy=Node.watching=false;
        CarrierDirectory.activate(null);
        Regional.invalidate();
        Lists.migrate(app);
        Node.prefs(app).edit().putString("profile","all").putString("region","41")
                .putString("carrier","mobile").putBoolean(Regional.AUTO,false).commit();
    }

    @After public void close(){Regional.invalidate();CarrierDirectory.activate(null);}

    private void directory() throws Exception{
        byte[] bytes=Files.readAllBytes(Paths.get(System.getenv("KANKAN_REGION_INDEX")));
        JSONObject directory=new JSONObject(new String(bytes,StandardCharsets.UTF_8));
        byte[] pin=MessageDigest.getInstance("SHA-256").digest(
                "hnyd|https://local.example.org:443".getBytes(StandardCharsets.UTF_8));
        StringBuilder hex=new StringBuilder();
        for(byte value:pin)hex.append(String.format(Locale.ROOT,"%02x",value&255));
        directory.getJSONArray("origins").put(hex.toString());
        Regional.saveDirectory(app,directory.toString().getBytes(StandardCharsets.UTF_8));
    }

    private static String line(String group,String name,String path){
        return "#EXTINF:-1 group-title=\""+group+"\","+name+"\nhttps://"+path+"\n";
    }

    private static byte[] bytes(String rows){
        return ("#EXTM3U\n"+rows).getBytes(StandardCharsets.UTF_8);
    }

    private static List<SourceClass> classes(Channel channel){
        List<SourceClass> result=new ArrayList<>();
        for(Entry source:channel.sources)result.add(source.sourceClass);
        return result;
    }

    @Test public void labelsFollowVerifiedListProvenanceAndNeverGrantOperatorAccess() throws Exception{
        String rows=line("咪咕","示例","local.example.org/local")+line("本地","示例","local.example.org:8443/other");
        Lists.put(app,"hn",bytes(rows));
        Lists.put(app,Lists.localId(app),bytes(rows));
        assertEquals(OTHER,Lists.one(app,"hn").get(1).sourceClass);
        assertEquals(OTHER,Lists.one(app,Lists.localId(app)).get(0).sourceClass);
        directory();
        for(String file:Arrays.asList("hn",Lists.localId(app))){
            List<Entry> classified=Lists.one(app,file);
            assertEquals(LOCAL,classified.get(0).sourceClass);
            assertEquals(OTHER,classified.get(1).sourceClass);
            assertNull(classified.get(0).operator);
            assertFalse(CarrierMedia.addressAllowed(classified.get(0),classified.get(0).url,
                    InetAddress.getByAddress(new byte[]{10,0,0,2})));
        }
        Lists.put(app,"cn",bytes(rows));
        Lists.put(app,"extra",bytes(rows));
        assertEquals(LOCAL,Lists.one(app,"cn").get(0).sourceClass);
        assertEquals(NATIONAL,Lists.one(app,"cn").get(1).sourceClass);
        assertEquals(OTHER,Lists.one(app,"extra").get(0).sourceClass);
        assertEquals(OTHER,Catalog.parse(rows).get(0).sourceClass);
    }

    @Test public void missingDirectoryDoesNotBoostUnverifiedRowsOrReplaceRegisteredOnes() throws Exception{
        String shared=line("央视","CCTV1","local.example.org/repeated");
        Lists.put(app,"hn",bytes(shared+line("央视","CCTV1","example.org/unverified")));
        Lists.put(app,"cn",bytes(shared+line("央视","CCTV1","example.org/national")));
        Channel initial=ChannelGuide.load(app).get(0);
        assertEquals(Arrays.asList(NATIONAL,NATIONAL,OTHER),classes(initial));
        directory();
        Channel refreshed=ChannelGuide.load(app).get(0);
        assertEquals(Arrays.asList(LOCAL,NATIONAL,OTHER),classes(refreshed));
        assertEquals(initial.id,refreshed.id);
        assertEquals(initial.sources.get(0).id,refreshed.sources.get(0).id);
        assertNull(refreshed.sources.get(0).operator);
    }

    @Test public void qualityWinsAcrossFourSourcesWithoutChangingTheStation() throws Exception{
        directory();
        Lists.put(app,"hn",bytes(line("央视","CCTV1","example.org/unknown")));
        Lists.put(app,"cn",bytes(line("全国","CCTV-1高清","example.org/national")));
        Regional.install(app,"hnyd",bytes(line("运营商","CCTV1综合","example.org/registered")));
        Regional.install(app,"migu",bytes(line("体育","CCTV1HD","example.org/migu")));
        Node.prefs(app).edit().putBoolean(Regional.MIGU,true).commit();
        List<Channel> all=ChannelGuide.load(app);
        assertEquals(1,all.size());
        Channel station=all.get(0);
        assertEquals("央视",station.group);
        assertEquals("CCTV1",station.name);
        assertEquals(Arrays.asList(LOCAL,NATIONAL,MIGU,OTHER),classes(station));
        assertEquals("hnyd",station.sources.get(0).operator);
        assertNull(station.sources.get(1).operator);
        assertEquals("migu",station.sources.get(2).operator);
        Entry other=station.sources.get(3),migu=station.sources.get(2),national=station.sources.get(1);
        JSONObject result=new JSONObject().put("time",System.currentTimeMillis()).put("ok",true)
                .put("status",206).put("responseMs",40).put("passes",12).put("samples",12);
        Node.prefs(app).edit().putString(Node.resultKey(app,other.id),result.toString()).commit();
        assertEquals(OTHER,ChannelGuide.ranked(app,station).sources.get(0).sourceClass);
        ChannelGuide.played(app,migu,300);
        assertEquals(MIGU,ChannelGuide.ranked(app,station).sources.get(0).sourceClass);
        ChannelGuide.failed(app,migu);
        assertEquals(Arrays.asList(OTHER,LOCAL,NATIONAL,MIGU),classes(ChannelGuide.ranked(app,station)));
        ChannelGuide.played(app,national,400);
        assertEquals(NATIONAL,ChannelGuide.ranked(app,station).sources.get(0).sourceClass);
        String id=station.id;
        Node.prefs(app).edit().putBoolean(Regional.MIGU,false).commit();
        Channel reduced=ChannelGuide.load(app).get(0);
        assertEquals(id,reduced.id);
        assertFalse(classes(reduced).contains(MIGU));
        Node.prefs(app).edit().putBoolean(Regional.MIGU,true).putString("carrier","telecom").commit();
        assertEquals(Arrays.asList(NATIONAL),classes(ChannelGuide.load(app).get(0)));
    }

    @Test public void sharedPublisherExactLabelsAndCommonAddressesKeepTheirIdentifiers() throws Exception{
        directory();
        String first=line("动画","金鹰卡通","example.org/first");
        String next=line("动画","优漫卡通","example.org/next");
        Lists.put(app,"hn",bytes(first+next));
        Lists.put(app,"cn",bytes(line("动画","金鹰卡通","example.org/second")+next));
        Node.prefs(app).edit().putString("profile","hn").commit();
        List<Channel> original=ChannelGuide.load(app);
        Node.prefs(app).edit().putString("profile","all").commit();
        List<Channel> merged=ChannelGuide.load(app);
        assertEquals(2,merged.size());
        assertEquals(original.get(0).id,merged.get(0).id);
        assertEquals(original.get(1).id,merged.get(1).id);
        assertEquals(Arrays.asList(NATIONAL,OTHER),classes(merged.get(0)));
        assertEquals(Arrays.asList(NATIONAL),classes(merged.get(1)));
        assertEquals(original.get(1).sources.get(0).id,merged.get(1).sources.get(0).id);
    }

    @Test public void miguOnlyChannelsRemainAndFoldedPreferencesFollowAnUnambiguousStation() throws Exception{
        directory();
        Lists.put(app,"hn",bytes(line("央视","CCTV1","example.org/a")));
        Lists.put(app,"cn",bytes(line("卫视","河南卫视","example.org/b")));
        Regional.install(app,"migu",bytes(line("体育","河南卫视高清","example.org/c")
                +line("体育","独立频道","example.org/d")));
        Node.prefs(app).edit().putBoolean(Regional.MIGU,true).commit();
        String legacy=UUID.nameUUIDFromBytes("4:移动咪咕河南卫视高清".getBytes(StandardCharsets.UTF_8)).toString();
        ChannelGuide.toggleFavorite(app,legacy);
        Node.prefs(app).edit().putString("lastStation",legacy).commit();
        List<Channel> all=ChannelGuide.load(app);
        assertEquals(3,all.size());
        assertEquals("移动咪咕",all.get(0).group);
        assertEquals("独立频道",all.get(0).name);
        Channel merged=all.get(2);
        assertEquals("河南卫视",merged.name);
        assertEquals(Arrays.asList(NATIONAL,MIGU),classes(merged));
        assertTrue(ChannelGuide.favorite(app,merged));
        assertTrue(ChannelGuide.favorite(app,legacy));
        assertFalse(ChannelGuide.favorite(app,merged.id));
        assertEquals(legacy,Node.prefs(app).getString("lastStation",""));
        assertSame(merged,PlaybackRefresh.find(all,legacy));
        assertEquals(Arrays.asList(merged),ChannelGuide.filter(app,all,"","",true));
        ChannelGuide.toggleFavorite(app,merged);
        assertFalse(ChannelGuide.favorite(app,legacy));
        assertFalse(ChannelGuide.favorite(app,merged));
        ChannelGuide.toggleFavorite(app,merged);
        assertTrue(ChannelGuide.favorite(app,merged.id));
        assertTrue(ChannelGuide.favorite(app,legacy));
        HiddenChannels.hide(app,merged);
        Node.prefs(app).edit().putBoolean(Regional.MIGU,false).commit();
        assertEquals(1,HiddenChannels.visible(app,ChannelGuide.load(app)).size());
    }

    private Channel prepareSingleMiguStation() throws Exception{
        directory();
        Lists.put(app,"hn",bytes(line("央视","CCTV1","example.org/first")));
        Lists.put(app,"cn",bytes(line("卫视","河南卫视","example.org/national")));
        Regional.install(app,"migu",bytes(line("地方","河南卫视高清","example.org/mobile")));
        Node.prefs(app).edit().putBoolean(Regional.MIGU,true).putString("profile","custom").commit();
        Channel mobile=ChannelGuide.load(app).get(0);
        assertEquals(Arrays.asList(MIGU),classes(mobile));
        return mobile;
    }

    @Test public void discardedSnapshotCannotMutateAnExistingCatalogueOrPreferences() throws Exception{
        Channel mobile=prepareSingleMiguStation();
        ChannelGuide.toggleFavorite(app,mobile);
        Node.prefs(app).edit().putString("profile","cn").putString("lastStation",mobile.id)
                .putString("previousStation","previous").commit();
        List<Channel> active=ChannelGuide.load(app);
        Channel national=active.get(0);
        assertFalse(ChannelGuide.favorite(app,national));
        Node.prefs(app).edit().putString("profile","all").commit();
        // A background load finishes, but its area ticket is stale and it is never applied.
        List<Channel> discarded=ChannelGuide.load(app);
        Channel folded=PlaybackRefresh.find(discarded,mobile.id);
        assertNotNull(folded);
        assertSame(folded,PlaybackRefresh.find(discarded,national.id));
        assertTrue(ChannelGuide.favorite(app,folded));
        assertFalse(ChannelGuide.favorite(app,national));
        assertFalse(ChannelGuide.favorite(app,national.id));
        assertTrue(ChannelGuide.favorite(app,mobile.id));
        assertNull(PlaybackRefresh.find(active,mobile.id));
        assertEquals(mobile.id,Node.prefs(app).getString("lastStation",""));
        assertEquals("previous",Node.prefs(app).getString("previousStation",""));
        assertTrue(HiddenChannels.items(app).isEmpty());
        Node.prefs(app).edit().putString("profile","custom").commit();
        assertTrue(ChannelGuide.favorite(app,ChannelGuide.load(app).get(0)));
    }

    @Test public void hiddenSupplementNeverHidesAnIndependentlyWatchedNationalStation() throws Exception{
        Channel mobile=prepareSingleMiguStation();
        HiddenChannels.hide(app,mobile);
        Node.prefs(app).edit().putString("profile","cn").commit();
        Channel national=ChannelGuide.load(app).get(0);
        ChannelGuide.toggleFavorite(app,national);
        Node.prefs(app).edit().putString("lastStation",national.id).putString("profile","all").commit();
        List<Channel> current=HiddenChannels.visible(app,ChannelGuide.load(app));
        Channel kept=PlaybackRefresh.find(current,national.id);
        assertNotNull(kept);
        assertEquals(Arrays.asList(NATIONAL),classes(kept));
        assertNull(PlaybackRefresh.find(current,mobile.id));
        assertTrue(ChannelGuide.favorite(app,kept));
        assertEquals(national.id,Node.prefs(app).getString("lastStation",""));
        assertTrue(HiddenChannels.contains(app,mobile.id));
        assertFalse(HiddenChannels.contains(app,national.id));
        assertEquals(1,HiddenChannels.items(app).size());
        Node.prefs(app).edit().putString("profile","custom").commit();
        List<Channel> single=ChannelGuide.load(app);
        assertNotNull(PlaybackRefresh.find(single,mobile.id));
        assertNull(PlaybackRefresh.find(HiddenChannels.visible(app,single),mobile.id));
        HiddenChannels.restore(app,mobile.id);
        Node.prefs(app).edit().putString("profile","all").commit();
        Channel restored=PlaybackRefresh.find(ChannelGuide.load(app),national.id);
        assertEquals(Arrays.asList(NATIONAL,MIGU),classes(restored));
        assertTrue(restored.matchesId(mobile.id));
        assertTrue(ChannelGuide.favorite(app,national.id));
    }

    @Test public void unrelatedImportsPersonalLinksAndLocalStationsRemainSeparate() throws Exception{
        directory();
        Lists.put(app,Lists.localId(app),bytes(line("央视","CCTV1","example.org/custom")));
        Lists.put(app,"cn",bytes(line("央视","CCTV1","example.org/cn")+line("地方","综合","example.org/generic")));
        Regional.install(app,"hnyd",bytes(line("地方","综合","example.org/local")));
        PersonalFeeds.save(app,null,"CCTV1","https://example.org/mine",false,null);
        List<Channel> all=ChannelGuide.load(app);
        assertEquals(5,all.size());
        assertTrue(all.get(4).personal);
        assertEquals(OTHER,all.get(4).sources.get(0).sourceClass);
        for(int i=0;i<all.size();i++){
            assertEquals(1,all.get(i).sources.size());
            for(int k=0;k<i;k++)assertNotEquals(all.get(i).id,all.get(k).id);
        }
        assertEquals(4,Node.load(app).size());
    }

    @Test public void ambiguousGroupsDoNotInheritHiddenOrFavouriteState() throws Exception{
        directory();
        Lists.put(app,"hn",bytes(line("第一组","CCTV5","example.org/a")+line("第二组","CCTV5","example.org/b")));
        Lists.put(app,"cn",bytes(line("体育","CCTV-5高清","example.org/c")));
        List<Channel> before=ChannelGuide.load(app);
        assertEquals(3,before.size());
        HiddenChannels.hide(app,before.get(2));
        ChannelGuide.toggleFavorite(app,before.get(2).id);
        List<Channel> after=ChannelGuide.load(app);
        assertEquals(2,HiddenChannels.visible(app,after).size());
        assertTrue(HiddenChannels.contains(app,before.get(2).id));
        assertFalse(ChannelGuide.favorite(app,before.get(0).id));
        assertNull(ChannelGuide.commonName("测试卫视"));
        assertNotEquals(ChannelGuide.commonName("CCTV5"),ChannelGuide.commonName("CCTV5＋"));
        assertNotEquals(ChannelGuide.commonName("CCTV4"),ChannelGuide.commonName("CCTV4K"));
        assertNotEquals(ChannelGuide.commonName("CCTV8"),ChannelGuide.commonName("CCTV8K"));
        assertNull(ChannelGuide.commonName("CCTV16-4K"));
    }
}
