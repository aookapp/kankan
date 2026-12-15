package app.kankantv.player;

import android.content.Context;
import android.os.Looper;
import android.view.KeyEvent;
import app.kankantv.player.ChannelGuide.Channel;
import app.kankantv.player.LiveActivityTest.Harness;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.TimeUnit;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.Config;
import static org.junit.Assert.*;
import static org.robolectric.Shadows.shadowOf;

/** Exercise the activity, player callbacks and TV key dispatcher with no real media requests. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk={27,35},qualifiers="w960dp-h540dp-land-television-mdpi")
public class HidePlaybackTest {
    private ActivityController<Harness> controller;
    private Harness a;
    private Channel first,second,third,last;

    private static byte[] list(String order,int version){
        StringBuilder rows=new StringBuilder("#EXTM3U\n");
        for(char id:order.toCharArray()){
            rows.append("#EXTINF:-1 group-title=\"测试\",频道").append(id)
                .append("\nhttps://example.org/").append(id).append(version).append(".m3u8\n");
            if(id=='B')rows.append("#EXTINF:-1 group-title=\"测试\",频道B\nhttps://example.org/alternate.m3u8\n");
        }
        return rows.toString().getBytes(StandardCharsets.UTF_8);
    }

    @Before public void setup() throws Exception {
        Context app=RuntimeEnvironment.getApplication();
        TestAccess.accept(app);
        Node.watching=Node.busy=false;
        Node.prefs(app).edit().putBoolean("quietChecks",false).commit();
        Node.save(app,list("ABCD",1),true);
        controller=Robolectric.buildActivity(Harness.class).setup();
        a=controller.get();
        assertTrue(a.tv);
        assertEquals(4,a.shown.size());
        first=a.shown.get(0);second=a.shown.get(1);third=a.shown.get(2);last=a.shown.get(3);
        assertEquals(2,second.sources.size());
    }

    @After public void finish(){
        if(controller!=null)controller.pause().stop().destroy();
        Node.watching=Node.busy=false;
    }

    private void key(int code){
        a.dispatchKeyEvent(new KeyEvent(KeyEvent.ACTION_DOWN,code));
        a.dispatchKeyEvent(new KeyEvent(KeyEvent.ACTION_UP,code));
    }

    private void absent(Channel ch){
        assertEquals(-1,PlaybackRefresh.index(a.all,ch.id));
        assertEquals(-1,PlaybackRefresh.index(a.shown,ch.id));
        assertTrue(ChannelGuide.filter(a,a.shown,"",ch.name,false).isEmpty());
    }

    @Test public void hidePlayingStationAdvancesOnceAndStaleCallbacksCannotPlayItsOtherLine(){
        a.choose(second);
        LiveEngine.Listener old=a.events;
        a.hideStation(second);
        absent(second);
        assertEquals(third.id,a.channel.id);
        assertEquals(1,a.releases);assertEquals(2,a.plays.size());
        assertFalse(a.hasLastChannel());
        key(KeyEvent.KEYCODE_LAST_CHANNEL);
        a.choose(second);a.hideStation(second);
        old.onFailure("late");old.onPlaying();
        shadowOf(Looper.getMainLooper()).idle();
        assertEquals(2,a.plays.size());assertEquals(third.id,a.channel.id);
        a.choose(last);a.hideStation(last);
        assertEquals(first.id,a.channel.id);
        assertEquals(4,a.plays.size());
    }

    @Test public void hidingAnotherStationDoesNotRetuneOrLetBackgroundSnapshotsResurrectIt(){
        a.choose(first);
        LiveSession active=a.session;
        List<Channel> old=ChannelGuide.load(a);
        a.showChannels();a.acceptCatalog(old);
        a.hideStation(second);
        assertNull(a.chooser);absent(second);
        a.acceptCatalog(old);absent(second);
        a.showChannels();a.acceptCatalog(old);a.dismissPanel();absent(second);
        assertEquals(4,old.size());
        assertSame(active,a.session);assertEquals(0,a.releases);assertEquals(1,a.plays.size());
        a.prefs().edit().putString("lastStation",second.id).commit();
        controller.pause().stop().restart().start().resume().visible();
        a.openLast();
        absent(second);
        assertEquals(first.id,a.channel.id);
        assertEquals(2,a.plays.size());
    }

    @Test public void favoritesAndSearchExcludeHiddenStationsWithoutDeletingFavorites(){
        a.choose(third);
        a.favorite(second);a.favorite(third);
        a.toggleFavoritesOnly();
        assertEquals(2,a.shown.size());
        a.hideStation(second);absent(second);
        assertTrue(ChannelGuide.favorite(a,second.id));
        assertEquals(1,a.shown.size());
        assertTrue(ChannelGuide.filter(a,a.shown,"","频道B",true).isEmpty());
        a.restoreStation(second.id);
        assertEquals(second.id,ChannelGuide.filter(a,a.shown,"","频道B",true).get(0).id);
        assertEquals(2,a.shown.size());
        assertEquals(1,a.plays.size());assertEquals(third.id,a.channel.id);
        a.hideStation(second);a.hideStation(third);
        assertEquals(2,a.shown.size());
        absent(second);absent(third);
        assertTrue(ChannelGuide.favorite(a,third.id));
    }

    @Test public void hiddenStationsCannotBeSelectedByPendingDigitsOrRemoteNavigation(){
        a.choose(first);
        key(KeyEvent.KEYCODE_2);
        assertEquals("2",a.number);
        a.hideStation(second);
        assertTrue(a.number.isEmpty());
        shadowOf(Looper.getMainLooper()).idleFor(3100,TimeUnit.MILLISECONDS);
        assertEquals(1,a.plays.size());
        key(KeyEvent.KEYCODE_2);key(KeyEvent.KEYCODE_ENTER);
        assertEquals(first.id,a.channel.id);assertEquals(1,a.plays.size());
        key(KeyEvent.KEYCODE_3);key(KeyEvent.KEYCODE_ENTER);
        assertEquals(third.id,a.channel.id);
        key(KeyEvent.KEYCODE_CHANNEL_UP);assertEquals(last.id,a.channel.id);
        key(KeyEvent.KEYCODE_CHANNEL_DOWN);assertEquals(third.id,a.channel.id);
        key(KeyEvent.KEYCODE_DPAD_DOWN);assertEquals(first.id,a.channel.id);
        assertEquals(5,a.plays.size());
        for(Catalog.Entry source:second.sources)assertFalse(a.plays.contains(source.url));
    }

    @Test public void currentStationRemovalFollowsVisibleOrderButOpensTheNewAddress() throws Exception {
        a.choose(second);a.showChannels();
        Lists.saveExtra(a,list("DACB",2));
        a.acceptCatalog(ChannelGuide.load(a));
        assertEquals(second.id,a.shown.get(1).id);
        a.hideStation(second);
        absent(second);
        assertEquals(third.id,a.channel.id);
        assertEquals(2,a.plays.size());assertTrue(a.plays.get(1).endsWith("/C2.m3u8"));
    }

    @Test public void allHiddenStopsPlaybackAndRestoringOneThenAllStartsOnlyOnce(){
        a.choose(first);
        a.hideStation(last);a.hideStation(third);a.hideStation(second);
        assertEquals(1,a.plays.size());
        a.hideStation(first);
        assertTrue(a.all.isEmpty());assertTrue(a.shown.isEmpty());
        assertNull(a.channel);assertNull(a.session);assertFalse(Node.watching);
        assertTrue(a.chooser!=null&&a.chooser.isShowing());
        a.acceptCatalog(ChannelGuide.load(a));a.step(1);
        assertEquals(1,a.plays.size());
        a.restoreStation(second.id);
        assertEquals(1,a.shown.size());assertEquals(second.id,a.channel.id);
        assertEquals(2,a.plays.size());assertTrue(a.rendering);
        LiveSession active=a.session;
        a.restoreStation(null);
        assertEquals(4,a.shown.size());assertTrue(HiddenChannels.items(a).isEmpty());
        assertSame(active,a.session);assertEquals(2,a.plays.size());
    }
}
