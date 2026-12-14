package app.kankantv.player;

import android.content.Context;
import android.os.Looper;
import android.os.SystemClock;
import android.view.View;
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

/** Real activity, virtual time and delayed first frames. No decoder or network requests. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk={27,35})
public class InterruptionAdvanceTest {
    public static class Player extends LiveRecoveryTest.Player {
        boolean online=true;
        @Override boolean networkAvailable(){return online;}
    }

    private Context app;
    private ActivityController<Player> controller;
    private Player a;

    @Before public void prepare(){
        app=RuntimeEnvironment.getApplication();
        Node.busy=Node.watching=false;
        Regional.invalidate();
        TestAccess.accept(app);
        Node.prefs(app).edit().putString("profile","cn").putBoolean("quietChecks",false).commit();
    }

    @After public void finish(){
        if(controller!=null)controller.close();
        Node.busy=Node.watching=false;
        Regional.invalidate();
    }

    private void start(String stations)throws Exception{
        Lists.save(app,"cn",PlaybackRefreshTest.list(stations,1),false);
        controller=Robolectric.buildActivity(Player.class).setup();
        a=controller.get();
        a.choose(a.shown.get(0));
        assertTrue(a.rendering);
        assertEquals("A",a.channel.name);
        assertTrue(a.advance.enabled());
        a.deferFrames=true;
    }

    private static void tick(long ms){
        shadowOf(Looper.getMainLooper()).idleFor(ms,TimeUnit.MILLISECONDS);
    }

    private static void until(long target){
        long remaining=target-SystemClock.uptimeMillis();
        assertTrue("Passed virtual deadline by "+(-remaining)+" ms",remaining>=0);
        tick(remaining);
    }

    private void failure(String reason){
        a.events.onFailure(reason);
        shadowOf(Looper.getMainLooper()).idle();
    }

    /** The first retry gets a live session but has yet to deliver a frame. */
    private long interrupted(){
        long start=SystemClock.uptimeMillis();
        failure(LiveEngine.LIVE_INTERRUPTED);
        assertTrue(a.recovery.waiting());
        tick(800);
        assertFalse(a.recovery.waiting());
        assertFalse(a.rendering);
        return start;
    }

    private void countdown()throws Exception{
        start("ABC");
        long start=interrupted();
        until(start+30500);
        assertTrue(a.advance.counting());
        assertEquals(View.VISIBLE,a.player.advanceNotice.getVisibility());
    }

    private void stillOn(String name){
        assertEquals(name,a.channel.name);
        assertFalse(a.advance.counting());
        assertNotEquals(View.VISIBLE,a.player.advanceNotice.getVisibility());
    }

    @Test public void countdownIncludesInitialBufferButNotHealthyViewing()throws Exception{
        start("ABC");
        tick(9000);
        long start=SystemClock.uptimeMillis();
        a.events.onBuffering();
        tick(12000);
        interrupted();
        until(start+29500);
        stillOn("A");
        until(start+30500);
        assertTrue(a.advance.counting());
        until(start+34500);
        assertEquals("A",a.channel.name);
        until(start+35500);
        stillOn("B");
        assertEquals(3,a.plays.size());
        assertTrue(a.plays.get(2).endsWith("/B1.m3u8"));
    }

    @Test public void exhaustedRetriesStillAllowOneTimedAdvance()throws Exception{
        start("ABC");
        long start=interrupted();
        failure("开播超时");tick(2100);
        failure("开播超时");tick(4600);
        failure("开播超时");
        assertEquals(4,a.plays.size());
        until(start+29500);
        stillOn("A");
        until(start+30500);
        assertTrue(a.advance.counting());
        until(start+35500);
        stillOn("B");
        assertEquals(5,a.plays.size());
        tick(70000);
        stillOn("B");
    }

    @Test public void returnedFirstFrameWithdrawsCountdownAndPreservesSession()throws Exception{
        countdown();
        LiveSession recovered=a.session;
        a.events.onPlaying();
        stillOn("A");
        tick(41000);
        stillOn("A");
        assertSame(recovered,a.session);
        assertTrue(a.rendering);
        assertEquals(2,a.plays.size());
    }

    @Test public void backCancelsWithoutClosingPlayerOrChangingSetting()throws Exception{
        countdown();
        a.onBackPressed();
        stillOn("A");
        assertTrue(a.advance.enabled());
        assertFalse(a.isFinishing());
        assertNull(a.chooser);
        tick(70000);
        stillOn("A");
    }

    @Test public void disablingSwitchDuringCountdownCancelsScheduledTune()throws Exception{
        countdown();
        a.advance.setEnabled(false);
        assertFalse(a.advance.enabled());
        stillOn("A");
        tick(65000);
        stillOn("A");
    }

    @Test public void pauseCannotAdvanceEvenIfRetiredEngineCallsBack()throws Exception{
        countdown();
        LiveEngine.Listener retired=a.events;
        a.togglePlay();
        assertTrue(a.paused);
        retired.onFailure(LiveEngine.LIVE_INTERRUPTED);
        tick(65000);
        stillOn("A");
        assertTrue(a.paused);
    }

    @Test public void explicitSelectionAndLateFrameBeatTheTimer()throws Exception{
        countdown();
        LiveEngine.Listener retired=a.events;
        a.choose(a.shown.get(2));
        LiveSession chosen=a.session;
        retired.onPlaying();
        retired.onFailure(LiveEngine.LIVE_INTERRUPTED);
        tick(8000);
        stillOn("C");
        assertSame(chosen,a.session);
        assertFalse(a.rendering);
        a.events.onPlaying();
        assertTrue(a.rendering);
    }

    @Test public void openListHoldsUntilFullGracePeriodAfterDismiss()throws Exception{
        countdown();
        a.showChannels();
        assertNotNull(a.chooser);
        tick(65000);
        stillOn("A");
        assertNotNull(a.chooser);
        long closed=SystemClock.uptimeMillis();
        a.dismissPanel();
        until(closed+29500);
        stillOn("A");
        until(closed+30500);
        assertTrue(a.advance.counting());
        until(closed+35500);
        stillOn("B");
    }

    @Test public void networkLossAtLastSecondPreventsAdvance()throws Exception{
        countdown();
        tick(3400);
        a.online=false;
        tick(40000);
        stillOn("A");
    }

    @Test public void stoppingDuringCountdownDoesNotStartBackgroundPlayback()throws Exception{
        countdown();
        int count=a.plays.size();
        controller.pause().stop();
        tick(65000);
        assertEquals(count,a.plays.size());
        assertFalse(a.advance.counting());
        assertNull(a.session);
        assertFalse(Node.watching);
    }

    @Test public void noAdvanceForOrdinaryEndOrLostAudioFocus()throws Exception{
        start("ABC");
        for(String reason:new String[]{LiveEngine.FINISHED,LiveEngine.AUDIO_INTERRUPTED}){
            a.events.onBuffering();
            tick(11000);
            failure(reason);
            tick(60000);
            stillOn("A");
            assertTrue(a.failed);
            if(reason.equals(LiveEngine.FINISHED)){
                a.togglePlay();
                a.events.onPlaying();
            }
        }
    }

    @Test public void singleVisibleStationNeverLoopsBackToItself()throws Exception{
        start("A");
        interrupted();
        tick(65000);
        stillOn("A");
        assertEquals(2,a.plays.size());
    }

    @Test public void advanceUsesVisibleListSkippingHiddenStations()throws Exception{
        start("ABC");
        HiddenChannels.hide(a,a.shown.get(1));
        a.acceptCatalog(ChannelGuide.load(app));
        assertEquals(2,a.shown.size());
        long start=interrupted();
        until(start+35500);
        stillOn("C");
    }

    @Test public void changingPromisedTargetCannotTuneAReplacementByPosition()throws Exception{
        countdown();
        Lists.save(app,"cn",PlaybackRefreshTest.list("AC",2),false);
        a.acceptCatalog(ChannelGuide.load(app));
        tick(6000);
        stillOn("A");
        assertEquals(2,a.plays.size());
    }

    @Test public void nextStationCannotCauseAnotherJumpAfterOneBriefFrame()throws Exception{
        countdown();
        tick(5000);
        stillOn("B");
        a.events.onPlaying();
        tick(900);
        interrupted();
        tick(41000);
        stillOn("B");
    }

    @Test public void bufferingAloneDoesNotDeclareALiveOutage()throws Exception{
        start("ABC");
        a.events.onBuffering();
        tick(65000);
        stillOn("A");
        assertEquals(1,a.plays.size());
        a.events.onPlaying();
        tick(1000);
        long fresh=interrupted();
        until(fresh+29500);
        stillOn("A");
    }

    @Test public void explicitlyChoosingAStationRestoresAdvanceBudget()throws Exception{
        countdown();
        tick(5000);
        stillOn("B");
        a.choose(a.shown.get(2));
        a.events.onPlaying();
        tick(900);
        long fresh=interrupted();
        until(fresh+35500);
        stillOn("A");
    }

    @Test public void hidingAdvertisedDestinationEvenBeforeReloadCancelsAdvance()throws Exception{
        countdown();
        HiddenChannels.hide(a,a.shown.get(1));
        tick(6000);
        stillOn("A");
        assertEquals(2,a.plays.size());
    }

    @Test public void sustainedPlaybackRestoresOneAdvanceBudget()throws Exception{
        countdown();
        tick(5000);
        stillOn("B");
        a.events.onPlaying();
        tick(46000);
        long next=interrupted();
        until(next+35500);
        stillOn("C");
    }
}
