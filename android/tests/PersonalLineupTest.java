package app.kankantv.player;

import android.content.Context;
import app.kankantv.player.ChannelGuide.Channel;
import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.List;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.Robolectric;
import org.robolectric.annotation.Config;

import static org.junit.Assert.*;

/** Purely offline user lists. Keep provider catalogues and any bundled assets out of these tests. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk={23,27,35})
public class PersonalLineupTest {
    private Context c;
    private File feeds;

    @Before public void setup() {
        c=RuntimeEnvironment.getApplication();
        TestAccess.accept(c);
        Node.busy=Node.watching=false;
        CarrierDirectory.activate(null);
        Regional.invalidate();
        Lists.migrate(c);
        Node.prefs(c).edit().putString("profile","extra").putBoolean(Regional.AUTO,false).commit();
        c.getSharedPreferences(StationNumbers.PREFS,Context.MODE_PRIVATE).edit().clear().commit();
        feeds=new File(c.getNoBackupFilesDir(),"personal-feeds.bin");
    }

    @After public void close() {
        Regional.invalidate();
        CarrierDirectory.activate(null);
    }

    private static String row(String group,String title,int number,String path) {
        return "#EXTINF:-1 group-title=\""+group+"\" tvg-chno=\""+number+"\","+title+
                "\nhttps://example.org/"+path+".m3u8\n";
    }

    private static byte[] list(String body) {
        return ("#EXTM3U\n"+body).getBytes(StandardCharsets.UTF_8);
    }

    private PersonalFeeds.Item subscribe(String name,String body) throws Exception {
        return PersonalFeeds.save(c,null,name,"https://example.org/"+name+".m3u",true,list(body));
    }

    private List<Channel> channels() {
        return StationNumbers.assign(c,ChannelGuide.load(c));
    }

    @Test public void selectionIsOnlyAPreferenceAndTheChosenListOwnsDuplicateLinks() throws Exception {
        assertEquals("",PersonalLineup.primary(c));
        PersonalFeeds.Item direct=PersonalFeeds.save(c,null,"单条","https://example.org/direct",false,null);
        assertEquals("",PersonalLineup.primary(c));
        assertFalse(PersonalLineup.select(c,direct.id));
        assertFalse(PersonalLineup.select(c,PersonalLineup.IMPORTED));
        PersonalFeeds.Item a=subscribe("one",row("旧分组","旧名称",221,"shared")+row("甲","保留甲",222,"a"));
        PersonalFeeds.Item b=subscribe("two",row("新分组","新名称",321,"shared")+row("乙","保留乙",322,"b"));
        assertEquals(a.id,PersonalLineup.primary(c));
        byte[] disk=Files.readAllBytes(feeds.toPath());
        assertTrue(PersonalLineup.select(c,b.id));
        assertFalse(PersonalLineup.select(c,"no-such-subscription"));
        assertFalse(PersonalLineup.select(c,direct.id));
        assertEquals(b.id,PersonalLineup.primary(c));
        assertArrayEquals(disk,Files.readAllBytes(feeds.toPath()));
        assertTrue(feeds.setLastModified(feeds.lastModified()-5000));
        List<Catalog.Entry> playback=PersonalFeeds.playback(c);
        assertEquals(4,playback.size());
        assertEquals("单条",playback.get(0).name);
        assertEquals("新名称",playback.get(1).name);
        assertEquals("新分组",playback.get(1).group);
        assertEquals(321,Catalog.channelNumber(playback.get(1)));
        assertEquals("保留乙",playback.get(2).name);
        assertEquals("保留甲",playback.get(3).name);
        assertTrue(PersonalLineup.select(c,a.id));
        assertEquals("旧名称",PersonalFeeds.playback(c).get(1).name);
        assertEquals("新名称",playback.get(1).name);
        assertArrayEquals(disk,Files.readAllBytes(feeds.toPath()));
        PersonalFeeds.remove(c,a.id);
        assertEquals(b.id,PersonalLineup.primary(c));
        PersonalFeeds.remove(c,b.id);
        assertEquals("",PersonalLineup.primary(c));
        assertEquals("单条",PersonalFeeds.playback(c).get(0).name);
    }

    @Test public void explicitNumberSurvivesPriorityChangeAndFailedRefresh() throws Exception {
        PersonalFeeds.Item a=subscribe("one",row("城市","快讯",366,"city-a")+row("体育","快讯",589,"sports"));
        PersonalFeeds.Item b=subscribe("two",row("城市","快讯",688,"city-b"));
        assertEquals(a.id,PersonalLineup.primary(c));
        List<Channel> before=channels();
        assertEquals(2,before.size());
        Channel city=StationNumbers.find(before,366);
        Channel sport=StationNumbers.find(before,589);
        assertNotNull(city);
        assertNotNull(sport);
        assertEquals("城市",city.group);
        assertEquals("体育",sport.group);
        assertNotEquals(city.id,sport.id);
        assertEquals(2,city.sources.size());
        assertEquals(1,sport.sources.size());
        assertTrue(PersonalLineup.select(c,b.id));
        assertEquals(688,Catalog.channelNumber(PersonalFeeds.playback(c).get(0)));
        List<Channel> switched=channels();
        assertEquals(city.id,StationNumbers.find(switched,366).id);
        assertEquals(sport.id,StationNumbers.find(switched,589).id);
        assertNull(StationNumbers.find(switched,688));
        byte[] saved=Files.readAllBytes(feeds.toPath());
        assertThrows(PersonalFeeds.Error.class,()->PersonalFeeds.refresh(c,b,list("# no streams\n")));
        assertArrayEquals(saved,Files.readAllBytes(feeds.toPath()));
        assertTrue(feeds.setLastModified(feeds.lastModified()-5000));
        assertEquals(b.id,PersonalLineup.primary(c));
        assertEquals("https://example.org/city-b.m3u8",PersonalFeeds.playback(c).get(0).url);
        assertEquals(2,StationNumbers.find(channels(),366).sources.size());
        PersonalFeeds.remove(c,b.id);
        assertEquals(a.id,PersonalLineup.primary(c));
        assertEquals(1,StationNumbers.find(channels(),366).sources.size());
    }

    @Test public void activeLocalFileIsTheDefaultAndFallbackUntilRemoved() throws Exception {
        byte[] local=list(row("本地","本地新闻",115,"file"));
        Lists.saveExtra(c,local);
        assertEquals(PersonalLineup.IMPORTED,PersonalLineup.primary(c));
        PersonalFeeds.Item a=subscribe("one",row("甲","午间新闻",225,"noon"));
        PersonalFeeds.Item b=subscribe("two",row("乙","晚间新闻",226,"evening"));
        assertEquals(PersonalLineup.IMPORTED,PersonalLineup.primary(c));
        assertTrue(PersonalLineup.select(c,b.id));
        assertEquals(b.id,PersonalLineup.primary(c));
        assertTrue(PersonalLineup.select(c,PersonalLineup.IMPORTED));
        assertEquals(PersonalLineup.IMPORTED,PersonalLineup.primary(c));
        assertArrayEquals(local,Lists.bytes(c,"extra"));
        assertTrue(PersonalLineup.select(c,b.id));
        PersonalFeeds.remove(c,b.id);
        assertEquals(PersonalLineup.IMPORTED,PersonalLineup.primary(c));
        assertFalse(PersonalLineup.select(c,b.id));
        Lists.file(c,"extra").delete();
        assertEquals(a.id,PersonalLineup.primary(c));
        assertFalse(PersonalLineup.select(c,PersonalLineup.IMPORTED));
        assertEquals(a.id,PersonalLineup.primary(c));
    }

    @Test public void localAndRemoteAlternativesSwitchOrderWithoutDuplicatingTheStation() throws Exception {
        Lists.saveExtra(c,list(row("同城","民生",135,"local")));
        PersonalFeeds.Item remote=subscribe("online",row("同城","民生",456,"online")
                +row("同城","民生",135,"local"));
        List<Channel> first=channels();
        assertEquals(1,first.size());
        Channel local=StationNumbers.find(first,135);
        assertNotNull(local);
        assertEquals(2,local.sources.size());
        assertEquals("https://example.org/local.m3u8",local.sources.get(0).url);
        assertTrue(PersonalLineup.select(c,remote.id));
        List<Channel> second=channels();
        assertEquals(1,second.size());
        Channel preferred=StationNumbers.find(second,135);
        assertNotNull(preferred);
        assertEquals(local.id,preferred.id);
        assertEquals(2,preferred.sources.size());
        assertEquals("https://example.org/online.m3u8",preferred.sources.get(0).url);
        assertTrue(PersonalLineup.select(c,PersonalLineup.IMPORTED));
        assertEquals("https://example.org/local.m3u8",StationNumbers.find(channels(),135).sources.get(0).url);
    }

    @Test public void changingPrimaryPreservesPictureAndFailureUsesSameStationBeforeAnyOther() throws Exception {
        PersonalFeeds.Item first=subscribe("primary",row("城市","晚间新闻",31,"city-a"));
        PersonalFeeds.Item second=subscribe("fallback",row("城市","晚间新闻",71,"city-b")
                +row("体育","晚间新闻",32,"sport"));
        try(org.robolectric.android.controller.ActivityController<LiveActivityTest.Harness> controller=
                Robolectric.buildActivity(LiveActivityTest.Harness.class).setup()) {
            LiveActivityTest.Harness player=controller.get();
            Channel original=StationNumbers.find(player.shown,31);
            assertNotNull(original);
            assertEquals(first.id,PersonalLineup.primary(player));
            player.choose(original);
            assertEquals("https://example.org/city-a.m3u8",player.plays.get(0));
            LiveSession session=player.session;
            player.personal.primary(second.id);
            assertSame(session,player.session);
            assertEquals(0,player.releases);
            assertEquals(1,player.plays.size());
            assertEquals(31,player.stationNumber(player.channel));
            LiveEngine.Listener earlier=player.events;
            earlier.onFailure("unavailable");
            org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle();
            assertEquals(2,player.plays.size());
            assertEquals("https://example.org/city-b.m3u8",player.plays.get(1));
            assertEquals(original.id,player.channel.id);
            assertEquals("城市",player.channel.group);
            assertEquals(31,player.stationNumber(player.channel));
            earlier.onFailure("stale");
            org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle();
            assertEquals(2,player.plays.size());
            player.step(1);
            assertEquals(32,player.stationNumber(player.channel));
            assertEquals("体育",player.channel.group);
        }
    }
}
