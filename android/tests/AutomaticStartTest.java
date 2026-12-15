package app.kankantv.player;

import android.app.AlertDialog;
import android.content.SharedPreferences;
import android.os.Looper;
import android.view.View;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.concurrent.TimeUnit;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.ShadowAlertDialog;
import static org.junit.Assert.*;
import static org.robolectric.Shadows.shadowOf;

/** No production addresses or network requests. The engine emits frames only when the test asks. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk={27,35}, qualifiers="zh-rCN-w360dp-h720dp-port-mdpi")
public class AutomaticStartTest {
    private final RegionalTest fixture=new RegionalTest();
    private SharedPreferences prefs;
    @Before public void init()throws Exception{
        fixture.init();
        prefs=Node.prefs(fixture.app);
        assertTrue(AppConfig.autoRegion(fixture.app));
    }
    @After public void finish(){fixture.finish();}
    public static class Player extends RegionalTest.Player {
        @Override LiveSession createEngine(LiveEngine.Listener e){
            events=e;
            return new LiveSession(){
                public void play(String url){plays.add(url);}
                public void pause(){}
                public void resume(){}
                public void release(){releases++;}
            };
        }
        void failLine(){
            events.onFailure("开播超时");
            shadowOf(Looper.getMainLooper()).idle();
        }
    }
    static void deadline(){
        shadowOf(Looper.getMainLooper()).idleFor(LiveActivity.FIRST_SYNC_MS+1,TimeUnit.MILLISECONDS);
    }
    static void tap(String label){
        AlertDialog dialog=ShadowAlertDialog.getLatestAlertDialog();
        assertTrue(dialog.isShowing());
        ArrayList<View> choices=new ArrayList<>();
        dialog.getWindow().getDecorView().findViewsWithText(choices,label,View.FIND_VIEWS_WITH_TEXT);
        assertEquals(1,choices.size());
        assertTrue(choices.get(0).performClick());
        assertFalse(dialog.isShowing());
    }
    @Test public void uncheckedLegacyBoxGetsOneActionAndNoRetroactiveSharing(){
        prefs.edit().putBoolean(Terms.GEO,false).putBoolean(Terms.TEST,false).remove(Regional.AUTO)
            .putString("region","00").remove("carrier").remove("located").commit();
        try(ActivityController<Player> c=Robolectric.buildActivity(Player.class).setup()){
            Player a=c.get();
            assertTrue(Terms.reviewRegion(a));
            assertTrue(a.tasks.isEmpty());assertTrue(a.plays.isEmpty());
            assertFalse(Terms.testing(a));assertFalse(ReportSync.enabled(a));
            long agreed=System.currentTimeMillis();
            tap("同意并看电视");
            assertTrue(Terms.online(a));assertTrue(Regional.auto(a));
            assertTrue(Terms.testing(a));assertTrue(ReportSync.enabled(a));
            assertTrue(prefs.getLong("quality.since",0)>=agreed);
            assertEquals(0,AutoReports.pending(a));
            a.setCommunity(false);
            assertFalse(Terms.reviewRegion(a));assertTrue(a.openingCatalog);
            a.next();a.next();
            assertEquals(1,a.lookups);assertFalse(a.plays.isEmpty());
            a.events.onPlaying();
            c.pause().stop().restart().start().resume().visible();
            assertEquals(2,a.plays.size());
            assertFalse(Terms.reviewRegion(a));
            assertFalse(ReportSync.enabled(a));
        }
    }
    @Test public void previousManualChoiceAndStandalonePlaylistsArePreserved(){
        prefs.edit().putBoolean(Terms.GEO,false).commit();
        for(String profile:new String[]{"cn","extra","custom","hn"}){
            prefs.edit().putString("profile",profile).commit();
            assertFalse(Terms.reviewRegion(fixture.app));
        }
        prefs.edit().putString("profile","all").putBoolean(Regional.AUTO,false).commit();
        assertFalse(Terms.reviewRegion(fixture.app));
        assertTrue(Regional.select(fixture.app,new Regional.Area("41","telecom"),false,fixture.wifi,true));
        try(ActivityController<Player> c=Robolectric.buildActivity(Player.class).setup()){
            Player a=c.get();
            assertFalse(Regional.auto(a));assertFalse(Terms.online(a));
            assertEquals("telecom",Node.carrier(a));
            assertEquals(0,a.lookups);
            assertEquals(1,a.plays.size());
        }
    }
    @Test public void automaticFallbackHasAFiniteBudgetAndNeverRepeatsAChannel()throws Exception{
        Lists.save(fixture.app,"cn",PlaybackRefreshTest.list("ABCDE",1),false);
        try(ActivityController<Player> c=Robolectric.buildActivity(Player.class).setup()){
            Player a=c.get();deadline();
            a.failLine();a.failLine();a.failLine();
            assertTrue(a.failed);assertEquals(3,a.plays.size());
            assertEquals(3,new java.util.HashSet<>(a.plays).size());
            a.acceptCatalog(ChannelGuide.load(a));
            assertEquals(3,a.plays.size());
        }
    }
    @Test public void newLocalChannelRescuesFailedSingleNationalStationOnlyBeforeFirstFrame(){
        try(ActivityController<Player> c=Robolectric.buildActivity(Player.class).setup()){
            Player a=c.get();deadline();
            a.failLine();assertTrue(a.failed);
            assertEquals(1,a.plays.size());
            a.detected=new Regional.Area("32","mobile");a.next();a.next();
            assertEquals(2,a.plays.size());assertEquals("jsyd",a.channel.name);
            a.events.onPlaying();assertTrue(a.rendering);
            LiveSession session=a.session;
            a.acceptCatalog(ChannelGuide.load(a));
            assertSame(session,a.session);assertEquals(2,a.plays.size());
        }
    }
    @Test public void sameSizeRefreshRetriesOnlyUntriedLines()throws Exception{
        String common="#EXTM3U\n#EXTINF:-1,Only\nhttps://example.org/out.m3u8\n#EXTINF:-1,Only\nhttps://example.org/";
        Lists.save(fixture.app,"cn",(common+"out2.m3u8\n").getBytes(StandardCharsets.UTF_8),false);
        try(ActivityController<Player> c=Robolectric.buildActivity(Player.class).setup()){
            Player a=c.get();deadline();a.failLine();a.failLine();
            assertTrue(a.failed);assertEquals(2,a.plays.size());
            String last=a.plays.get(1);
            String changed="#EXTM3U\n#EXTINF:-1,Only\n"+last+"\n#EXTINF:-1,Only\nhttps://example.org/fresh.m3u8\n";
            Lists.save(a,"cn",changed.getBytes(StandardCharsets.UTF_8),false);
            a.acceptCatalog(ChannelGuide.load(a));
            assertEquals(3,a.plays.size());assertTrue(a.plays.get(2).endsWith("/fresh.m3u8"));
            a.failLine();a.acceptCatalog(ChannelGuide.load(a));
            assertTrue(a.failed);assertEquals(3,a.plays.size());
        }
    }
    @Test public void failureAfterViewerSelectionNeverChangesStation()throws Exception{
        Lists.save(fixture.app,"cn",PlaybackRefreshTest.list("ABC",1),false);
        try(ActivityController<Player> c=Robolectric.buildActivity(Player.class).setup()){
            Player a=c.get();
            a.choose(a.shown.get(1));
            a.failLine();
            assertEquals(1,a.plays.size());assertTrue(a.failed);
            a.next();a.next();deadline();
            assertEquals("B",a.channel.name);assertEquals(1,a.plays.size());
        }
    }
}
