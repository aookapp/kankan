package app.kankantv.player;

import android.content.Context;
import android.os.Looper;
import android.os.SystemClock;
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
import static android.view.KeyEvent.*;
import static org.junit.Assert.*;
import static org.robolectric.Shadows.shadowOf;

/** Four distinct stations disambiguate increasing, decreasing and wraparound. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk={27,35},qualifiers="w960dp-h540dp-land-television-mdpi")
public class EasyViewingTest {
    private Context app;
    private ActivityController<Harness> controller;
    private Harness a;
    private Channel first,second,third,last;

    @Before public void setup() throws Exception {
        app=RuntimeEnvironment.getApplication();
        TestAccess.accept(app);
        Node.busy=Node.watching=false;
        Node.prefs(app).edit().putBoolean("quietChecks",false).commit();
        StringBuilder rows=new StringBuilder("#EXTM3U\n");
        for(String name:new String[]{"A","B","C","D"}){
            rows.append("#EXTINF:-1 group-title=\"示例\",").append(name)
                .append("\nhttps://example.org/").append(name).append(".m3u8\n");
        }
        rows.append("#EXTINF:-1 group-title=\"示例\",B\nhttps://example.org/alternate.m3u8\n");
        Node.save(app,rows.toString().getBytes(StandardCharsets.UTF_8),true);
        List<Channel> original=ChannelGuide.load(app);
        assertEquals(4,original.size());
        first=original.get(0);second=original.get(1);third=original.get(2);last=original.get(3);
    }

    private void launch(){
        if(controller!=null)controller.pause().stop().destroy();
        controller=Robolectric.buildActivity(Harness.class).setup();
        a=controller.get();
        assertTrue(a.tv);
    }

    @After public void finish(){
        if(controller!=null)controller.pause().stop().destroy();
        Node.busy=Node.watching=false;
    }

    private void press(int key){
        a.dispatchKeyEvent(new KeyEvent(ACTION_DOWN,key));
        a.dispatchKeyEvent(new KeyEvent(ACTION_UP,key));
    }
    private void tune(int key,Channel expected){
        int before=a.plays.size();
        press(key);
        assertEquals(before+1,a.plays.size());
        assertEquals(expected.id,a.channel.id);
    }
    private void waitMs(int ms){shadowOf(Looper.getMainLooper()).idleFor(ms,TimeUnit.MILLISECONDS);}

    @Test public void newEasyModeDoesNotFilterOrReplaceTheCurrentSessionEvenAfterReopening(){
        launch();
        a.choose(third);
        a.favorite(first);a.favorite(last);
        LiveSession active=a.session;
        a.toggleSimple();
        assertTrue(a.simple);assertFalse(a.favoritesOnly);
        assertEquals(4,a.shown.size());assertEquals(3,a.stationNumber(third));
        assertSame(active,a.session);assertEquals(1,a.plays.size());
        launch();
        assertTrue(a.simple);assertFalse(a.favoritesOnly);assertEquals(4,a.shown.size());
        a.openLast();
        assertEquals(third.id,a.channel.id);
        a.togglePlay();
        LiveSession paused=a.session;
        a.toggleSimple();
        assertFalse(a.simple);assertTrue(a.paused);
        assertSame(paused,a.session);assertEquals(1,a.plays.size());
    }

    @Test public void legacyEasyModePreservesTheOldFilterUntilItIsExplicitlyChanged(){
        ChannelGuide.toggleFavorite(app,second.id);
        Node.prefs(app).edit().putBoolean("simple",true).remove("favoritesOnly").commit();
        launch();
        assertTrue(a.simple);assertTrue(a.favoritesOnly);assertEquals(1,a.shown.size());
        assertEquals(2,a.stationNumber(second));assertEquals(0,a.stationNumber(first));
        a.toggleFavoritesOnly();
        assertTrue(a.simple);assertFalse(a.favoritesOnly);assertEquals(4,a.shown.size());
        launch();
        assertTrue(a.simple);assertFalse(a.favoritesOnly);assertEquals(4,a.shown.size());
        assertTrue(ChannelGuide.favorite(app,second.id));
    }

    @Test public void favoritesKeepOriginalNumbersAndFallBackWhenNoFavoritesAreVisible(){
        launch();
        a.choose(second);
        a.toggleFavoritesOnly();
        assertFalse(a.simple);assertEquals(4,a.shown.size());
        a.favorite(second);a.favorite(last);
        if(!a.favoritesOnly)a.toggleFavoritesOnly();
        assertTrue(a.favoritesOnly);assertFalse(a.simple);
        assertEquals(0,a.stationNumber(first));assertEquals(2,a.stationNumber(second));
        assertEquals(0,a.stationNumber(third));assertEquals(4,a.stationNumber(last));
        press(KEYCODE_1);press(KEYCODE_ENTER);
        assertEquals(second.id,a.channel.id);
        press(KEYCODE_4);press(KEYCODE_ENTER);
        assertEquals(last.id,a.channel.id);
        a.hideStation(second);
        assertEquals(0,a.stationNumber(second));assertEquals(4,a.stationNumber(last));
        a.favorite(last);
        assertEquals(3,a.shown.size());assertEquals(0,a.stationNumber(second));
        assertEquals(4,a.stationNumber(last));
        assertTrue(ChannelGuide.favorite(a,second.id));
    }

    @Test public void directionIsSharedAcrossDpadPageAndSwipeButNotDedicatedButtons(){
        launch();a.choose(second);
        assertTrue(a.upIncreases);
        tune(KEYCODE_DPAD_UP,third);tune(KEYCODE_PAGE_UP,last);
        a.verticalTune(true);assertEquals(first.id,a.channel.id);
        a.verticalTune(false);assertEquals(last.id,a.channel.id);
        tune(KEYCODE_DPAD_DOWN,third);tune(KEYCODE_PAGE_DOWN,second);
        a.setUpIncreases(false);
        launch();assertFalse(a.upIncreases);a.choose(second);
        tune(KEYCODE_DPAD_UP,first);tune(KEYCODE_PAGE_UP,last);
        a.verticalTune(true);assertEquals(third.id,a.channel.id);
        a.verticalTune(false);assertEquals(last.id,a.channel.id);
        tune(KEYCODE_DPAD_DOWN,first);tune(KEYCODE_PAGE_DOWN,second);
        tune(KEYCODE_CHANNEL_UP,third);tune(KEYCODE_MEDIA_NEXT,last);
        tune(KEYCODE_CHANNEL_DOWN,third);tune(KEYCODE_MEDIA_PREVIOUS,second);
        a.setUpIncreases(true);launch();assertTrue(a.upIncreases);
    }

    @Test public void holdingConfirmWithPendingDigitsTunesOnceAndNeverOpensMenu(){
        launch();a.choose(first);
        press(KEYCODE_3);
        long down=SystemClock.uptimeMillis();
        for(int repeat=0;repeat<3;repeat++){
            a.dispatchKeyEvent(new KeyEvent(down,down+repeat*500,ACTION_DOWN,KEYCODE_DPAD_CENTER,repeat));
            assertNull(a.chooser);
        }
        a.dispatchKeyEvent(new KeyEvent(down,down+1200,ACTION_UP,KEYCODE_DPAD_CENTER,0));
        waitMs(3100);
        assertNull(a.chooser);assertEquals("",a.number);
        assertEquals(third.id,a.channel.id);assertEquals(2,a.plays.size());
    }

    @Test public void changingTheLineCancelsPendingDigitsAndTheirDelayedTune(){
        launch();a.choose(second);
        assertEquals(2,a.channel.sources.size());
        press(KEYCODE_NUMPAD_3);assertEquals("3",a.number);
        press(KEYCODE_DPAD_RIGHT);
        assertEquals("",a.number);assertEquals(1,a.line);
        waitMs(3100);
        assertEquals(second.id,a.channel.id);assertEquals(2,a.plays.size());
    }

    @Test public void originalDigitDeadlineCannotTurnALongConfirmIntoASecondAction(){
        launch();a.choose(first);press(KEYCODE_NUMPAD_4);
        long down=SystemClock.uptimeMillis();
        a.dispatchKeyEvent(new KeyEvent(down,down,ACTION_DOWN,KEYCODE_NUMPAD_ENTER,0));
        waitMs(500);
        a.dispatchKeyEvent(new KeyEvent(down,SystemClock.uptimeMillis(),ACTION_DOWN,KEYCODE_NUMPAD_ENTER,1));
        waitMs(3000);
        a.dispatchKeyEvent(new KeyEvent(down,SystemClock.uptimeMillis(),ACTION_UP,KEYCODE_NUMPAD_ENTER,0));
        assertNull(a.chooser);assertTrue(a.number.isEmpty());
        assertEquals(last.id,a.channel.id);assertEquals(2,a.plays.size());
    }

    @Test public void redKeyActsOnlyOnReleaseAndUndoRestoresOnlyTheLatestHiddenStation(){
        launch();a.choose(second);a.favorite(second);
        assertFalse(a.undoHide());
        a.hideStation(last);
        long down=SystemClock.uptimeMillis();
        for(int repeat=0;repeat<5;repeat++){
            a.dispatchKeyEvent(new KeyEvent(down,down+repeat*200,ACTION_DOWN,KEYCODE_PROG_RED,repeat));
            assertFalse(HiddenChannels.contains(a,second.id));
            assertEquals(second.id,a.channel.id);assertEquals(1,a.plays.size());
        }
        a.dispatchKeyEvent(new KeyEvent(down,down+900,ACTION_UP,KEYCODE_PROG_RED,0));
        assertEquals(2,HiddenChannels.items(a).size());assertEquals(2,a.plays.size());
        assertTrue(HiddenChannels.contains(a,second.id));assertEquals(third.id,a.channel.id);
        assertTrue(a.undoHide());assertFalse(a.undoHide());
        assertEquals(second.id,a.channel.id);assertEquals(3,a.plays.size());
        assertTrue(ChannelGuide.favorite(a,second.id));assertTrue(HiddenChannels.contains(a,last.id));
        assertEquals(1,HiddenChannels.items(a).size());
    }

    @Test public void undoAfterViewerSwitchesBackToTheSuccessorDoesNotStealPlayback(){
        launch();a.choose(second);a.quickHide();
        assertEquals(third.id,a.channel.id);
        a.choose(first);a.choose(third);
        LiveSession active=a.session;
        assertTrue(a.undoHide());assertFalse(HiddenChannels.contains(a,second.id));
        assertSame(active,a.session);assertEquals(4,a.plays.size());
        assertEquals(third.id,a.channel.id);
    }

    @Test public void ordinaryHideHasAnUndoDeadlineAndEasyModeAllowsMoreTime(){
        launch();a.choose(first);a.hideStation(second);
        assertTrue(a.undoHide());assertEquals(1,a.plays.size());
        a.hideStation(second);waitMs(8100);
        assertFalse(a.undoHide());assertTrue(HiddenChannels.contains(a,second.id));
        a.toggleSimple();assertTrue(a.simple);
        a.hideStation(first);waitMs(8100);
        assertTrue(a.undoHide());assertEquals(first.id,a.channel.id);
        assertTrue(HiddenChannels.contains(a,second.id));
    }
    @Test public void onlyVisibleStationDoesNotRestartWhenTuningItsNumberOrCycling(){
        launch();a.choose(first);
        a.hideStation(second);a.hideStation(third);a.hideStation(last);
        assertEquals(1,a.shown.size());
        LiveSession playing=a.session;
        press(KEYCODE_DPAD_UP);press(KEYCODE_DPAD_DOWN);
        press(KEYCODE_CHANNEL_UP);press(KEYCODE_CHANNEL_DOWN);
        press(KEYCODE_1);press(KEYCODE_ENTER);
        assertSame(playing,a.session);assertEquals(1,a.plays.size());
        assertEquals(0,a.releases);
        a.togglePlay();press(KEYCODE_1);press(KEYCODE_ENTER);
        assertFalse(a.paused);assertTrue(a.rendering);
    }

    @Test public void undoDoesNotCancelAPauseOrResetManuallyChosenLine(){
        launch();a.choose(first);a.quickHide();
        assertEquals(second.id,a.channel.id);
        a.togglePlay();
        int count=a.plays.size();
        assertTrue(a.undoHide());assertFalse(HiddenChannels.contains(a,first.id));
        assertTrue(a.paused);assertEquals(second.id,a.channel.id);assertEquals(count,a.plays.size());
        a.togglePlay();a.choose(first);a.quickHide();
        a.changeLine(1);LiveSession selected=a.session;
        String source=a.channel.sources.get(a.line).id;
        assertTrue(a.undoHide());assertSame(selected,a.session);assertEquals(second.id,a.channel.id);
        assertEquals(source,a.channel.sources.get(a.line).id);
    }

    @Test public void aCancelledOrStaleRedKeyNeverBlocksTheNewStation(){
        launch();a.choose(first);
        a.dispatchKeyEvent(new KeyEvent(ACTION_DOWN,KEYCODE_PROG_RED));
        a.choose(third);
        a.dispatchKeyEvent(new KeyEvent(ACTION_UP,KEYCODE_PROG_RED));
        assertTrue(HiddenChannels.items(a).isEmpty());
        a.dispatchKeyEvent(new KeyEvent(ACTION_DOWN,KEYCODE_PROG_RED));
        a.dispatchKeyEvent(new KeyEvent(0,1,ACTION_UP,KEYCODE_PROG_RED,0,0,0,0,KeyEvent.FLAG_CANCELED));
        assertTrue(HiddenChannels.items(a).isEmpty());
    }
}
