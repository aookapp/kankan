package app.kankantv.player;

import android.content.Context;
import android.os.Looper;
import android.os.SystemClock;
import android.view.View;
import java.util.Arrays;
import java.nio.charset.StandardCharsets;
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

/** Drive the real activity callbacks and virtual main clock. No stream or network access. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk={27,35})
public class LiveRecoveryTest {
    public static class Player extends LiveActivityTest.Harness {
        boolean deferFrames;
        long failureAt, scheduledAt, afterIdle, engineAt, playAt, firstFrameAt;
        int scheduledGeneration=-1, firstFrameGeneration=-1;
        @Override void render(){
            // LiveRecovery calls render immediately after postDelayed. A UI frame may
            // itself advance the Robolectric clock before idle() returns.
            if(recovery!=null && recovery.waiting() && scheduledGeneration!=generation){
                scheduledGeneration=generation;
                scheduledAt=SystemClock.uptimeMillis();
            }
            if(rendering && !buffering && !paused && firstFrameGeneration!=generation){
                firstFrameGeneration=generation;
                firstFrameAt=SystemClock.uptimeMillis();
            }
            super.render();
        }
        @Override void playLine(int index,boolean recovering){
            playAt=SystemClock.uptimeMillis();
            super.playLine(index,recovering);
        }
        @Override LiveSession createEngine(LiveEngine.Listener e) {
            engineAt=SystemClock.uptimeMillis();
            if (!deferFrames) return super.createEngine(e);
            events=e;
            return new LiveSession() {
                public void play(String url) { plays.add(url); }
                public void pause() {}
                public void resume() {}
                public void release() { releases++; }
            };
        }
    }

    private Context app;
    private ActivityController<Player> controller;
    private Player a;

    @Before public void prepare() {
        app=RuntimeEnvironment.getApplication();
        Node.watching=Node.busy=false;
        Regional.invalidate();
        TestAccess.accept(app);
        Node.prefs(app).edit().putString("profile","cn").putBoolean("quietChecks",false).commit();
    }

    @After public void finish() {
        if (controller!=null) controller.close();
        Node.watching=Node.busy=false;
        Regional.invalidate();
    }

    private void start(boolean alternate) throws Exception {
        if (alternate) LiveActivityTest.inputs();
        else Lists.save(app,"cn",PlaybackRefreshTest.list("AB",1),false);
        controller=Robolectric.buildActivity(Player.class).setup();
        a=controller.get();
        assertEquals(2,a.shown.size());
        a.startChannel(a.shown.get(0),true);
        assertTrue(a.rendering);
        assertEquals(1,a.plays.size());
        assertEquals(alternate?2:1,a.channel.sources.size());
    }

    private static void tick(long ms) {
        shadowOf(Looper.getMainLooper()).idleFor(ms,TimeUnit.MILLISECONDS);
    }

    private void failWith(String reason) {
        a.failureAt=SystemClock.uptimeMillis();
        a.events.onFailure(reason);
        shadowOf(Looper.getMainLooper()).idle();
        a.afterIdle=SystemClock.uptimeMillis();
    }

    private void interrupt() {
        failWith(LiveEngine.LIVE_INTERRUPTED);
        assertTrue(a.recovery.waiting());
        assertTrue(a.buffering);
        assertFalse(a.failed);
    }

    private void retryAt(int delay,String url) {
        String id=a.channel.id;
        int before=a.plays.size();
        assertTrue(a.recovery.waiting());
        long enter=SystemClock.uptimeMillis();
        long due=a.scheduledAt+delay;
        String timing="failure="+a.failureAt+" scheduled="+a.scheduledAt+" idle="+a.afterIdle+
                " retryAt="+enter+" due="+due;
        assertTrue(timing,enter<due);
        tick(due-enter-1);
        assertEquals(timing,due-1,SystemClock.uptimeMillis());
        assertEquals("Retried too early: "+timing,before,a.plays.size());
        assertEquals("Unexpected dispatch time: "+timing,due,
                shadowOf(Looper.getMainLooper()).getNextScheduledTaskTime().toMillis());
        tick(1);
        timing+=" playLine="+a.playAt+" createEngine="+a.engineAt;
        assertEquals("Missing or duplicate retry: "+timing,before+1,a.plays.size());
        // Applying a queued playlist can render again between dispatch and playLine.
        assertTrue(timing,a.playAt>=due && a.engineAt>=a.playAt);
        assertEquals(url,a.plays.get(before));
        assertEquals(id,a.channel.id);
        assertFalse(a.recovery.waiting());
    }

    private void startNineLines() throws Exception {
        StringBuilder list=new StringBuilder("#EXTM3U\n");
        for(int line=1;line<=9;line++)list.append("#EXTINF:-1,CCTV4\nhttps://example.org/line-")
                .append(line).append(".m3u8\n");
        Lists.save(app,"cn",list.toString().getBytes(StandardCharsets.UTF_8),false);
        controller=Robolectric.buildActivity(Player.class).setup();
        a=controller.get();
        a.startChannel(a.shown.get(0),true);
        assertEquals(9,a.channel.sources.size());
        assertEquals(0,a.line);
        ChannelGuide.played(app,a.channel.sources.get(0),600);
    }

    @Test public void switchesHoldLastPictureUntilTheRequestedDecoderReallyPlays() throws Exception {
        start(true);
        a.events.onSize(1920,1080);
        android.view.SurfaceView surface=a.player.surface;
        a.deferFrames=true;
        LiveEngine.Listener original=a.events;
        a.changeLine(1);tick(420);
        assertSame(surface,a.player.surface);
        assertFalse(a.rendering);assertTrue(a.buffering);
        assertEquals(View.GONE,a.player.shade.getVisibility());
        assertEquals(View.VISIBLE,a.player.spinner.getVisibility());
        assertEquals("1920 × 1080",a.player.resolution());
        LiveEngine.Listener slow=a.events;
        slow.onSize(720,576);
        assertEquals("1920 × 1080",a.player.resolution());
        a.step(1);
        original.onPlaying();slow.onPlaying();slow.onSize(960,540);
        tick(3600);
        assertFalse(a.rendering);assertTrue(a.buffering);
        assertEquals(View.GONE,a.player.shade.getVisibility());
        assertEquals("1920 × 1080",a.player.resolution());
        a.events.onSize(1280,720);a.events.onPlaying(true);
        assertEquals("1280 × 720",a.player.resolution());
        assertSame(surface,a.player.surface);
        assertTrue(a.rendering);
        assertEquals(View.GONE,a.player.state.getVisibility());
    }

    @Test public void noStalePictureOnAudioOnlyStopSurfaceLossOrRegularEnd() throws Exception {
        start(false);
        a.events.onSize(1280,720);
        a.events.onPlaying(false);
        assertEquals(View.VISIBLE,a.player.shade.getVisibility());
        assertEquals("",a.player.resolution());
        assertEquals("正在播放音频",a.player.status.getText().toString());
        a.events.onSize(1280,720);a.events.onPlaying(true);
        assertEquals(View.GONE,a.player.shade.getVisibility());
        a.player.discardPicture();a.render();
        assertEquals(View.VISIBLE,a.player.shade.getVisibility());
        a.events.onPlaying(true);
        failWith(LiveEngine.FINISHED);
        assertEquals(View.VISIBLE,a.player.shade.getVisibility());
        a.togglePlay();a.deferFrames=true;a.step(1);
        assertEquals(View.GONE,a.player.shade.getVisibility());
        controller.pause().stop();
        assertEquals(View.VISIBLE,a.player.shade.getVisibility());
        assertEquals("",a.player.resolution());
    }

    @Test public void retriesAndFirstFailedBackupDoNotCoverAnExistingPicture() throws Exception {
        start(true);
        a.events.onSize(1920,1080);
        String first=a.plays.get(0),second=a.channel.sources.get(1).url;
        a.deferFrames=true;
        interrupt();retryAt(700,first);
        assertEquals(View.GONE,a.player.shade.getVisibility());
        failWith("开播超时");retryAt(2000,second);
        assertFalse(a.rendering);
        assertEquals("1920 × 1080",a.player.resolution());
        assertEquals(View.GONE,a.player.shade.getVisibility());
        a.events.onSize(720,576);a.events.onPlaying();
        assertEquals("720 × 576",a.player.resolution());
    }

    @Test public void retryButtonAndRemoteRestartOneSessionOnTheSameStation() throws Exception {
        start(true);
        a.changeLine(1);
        String selected=a.channel.id;
        String url=a.plays.get(1);
        a.deferFrames=true;
        for(int n=0;n<2;n++){
            a.advance.interrupted();a.liveInterrupted();tick(30500);
            assertTrue(a.advance.counting());assertTrue(a.failed);
            assertEquals(View.VISIBLE,a.player.warningActions.getVisibility());
            int before=a.plays.size();
            if(n==0)assertTrue(a.player.retry.performClick());
            else for(int action:new int[]{0,1})
                a.dispatchKeyEvent(new android.view.KeyEvent(action,android.view.KeyEvent.KEYCODE_DPAD_CENTER));
            assertFalse(a.advance.counting());
            assertEquals(before+1,a.plays.size());
            assertEquals(url,a.plays.get(before));
            assertEquals(selected,a.channel.id);
            assertEquals(1,a.line);assertNull(a.chooser);
            assertFalse(a.failed);
            tick(6000);assertEquals(before+1,a.plays.size());
            a.events.onPlaying();
        }
    }

    @Test public void interruptedLineSixFindsWorkingLineOneWithoutReorderingTheMenu() throws Exception {
        startNineLines();
        String best=a.channel.sources.get(0).url;
        String second=a.channel.sources.get(1).url;
        a.changeLine(5);
        String broken=a.channel.sources.get(5).url;
        a.deferFrames=true;
        interrupt();retryAt(700,broken);
        failWith("开播超时");retryAt(2000,best);
        assertEquals(0,a.line);
        assertEquals(broken,a.channel.sources.get(5).url);
        failWith("开播超时");retryAt(4500,second);
        assertEquals(Arrays.asList(best,broken,broken,best,second),a.plays);
    }

    @Test public void initialFailureCanReturnToTheBestSourceBeforeCurrentIndex() throws Exception{
        startNineLines();
        a.deferFrames=true;
        a.changeLine(5);
        assertEquals(5,a.line);
        failWith("开播超时");
        assertEquals(0,a.line);
        for(int n=0;n<7;n++)failWith("开播超时");
        assertEquals(10,a.plays.size());
        assertEquals(9,new java.util.HashSet<>(a.plays.subList(1,a.plays.size())).size());
        failWith("开播超时");
        assertTrue(a.failed);
        assertEquals(10,a.plays.size());
    }

    @Test public void oneLineIsBoundedAndManualPlayGetsFreshBudget() throws Exception {
        start(false);
        a.advance.setEnabled(false);
        String first=a.plays.get(0);
        for (int delay:new int[]{700,2000,4500}) {
            interrupt();
            retryAt(delay,first);
            assertTrue(a.rendering);
        }
        failWith(LiveEngine.LIVE_INTERRUPTED);
        assertTrue(a.failed);
        assertNull(a.session);
        assertFalse(a.recovery.waiting());
        tick(60000);
        assertEquals(Arrays.asList(first,first,first,first),a.plays);
        assertEquals("A",a.channel.name);
        a.togglePlay();
        assertTrue(a.rendering);
        assertEquals(5,a.plays.size());
        interrupt();
        retryAt(700,first);
    }

    @Test public void retriesSelectedLineBeforeRotatingWithinTheStation() throws Exception {
        start(true);
        String first=a.plays.get(0);
        a.changeLine(1);
        String second=a.plays.get(1);
        assertNotEquals(first,second);
        interrupt(); retryAt(700,second);
        interrupt(); retryAt(2000,first);
        interrupt(); retryAt(4500,second);
        failWith(LiveEngine.LIVE_INTERRUPTED);
        tick(15000);
        assertTrue(a.failed);
        assertEquals("One",a.channel.name);
        assertEquals(Arrays.asList(first,second,second,first,second),a.plays);
    }

    @Test public void repeatedInterruptionLowersTheNextTuneOnly() throws Exception {
        start(true);
        String original=a.plays.get(0),alternate=a.channel.sources.get(1).url;
        interrupt();retryAt(700,original);
        assertEquals(original,ChannelGuide.load(app).get(0).sources.get(0).url);
        interrupt();
        assertEquals(original,a.channel.sources.get(0).url);
        assertEquals(alternate,ChannelGuide.load(app).get(0).sources.get(0).url);
        assertEquals(0,Node.report(app,Node.load(app)).length());
        retryAt(2000,alternate);
        a.choose(a.channel);
        assertEquals(alternate,a.plays.get(a.plays.size()-1));
    }

    @Test public void repeatedInterruptionRespectsDisabledMeasurements() throws Exception {
        Node.prefs(app).edit().putBoolean(Terms.TEST,false).commit();
        start(true);
        String first=a.plays.get(0);
        interrupt();retryAt(700,first);interrupt();
        assertTrue(app.getSharedPreferences("channel_feedback",Context.MODE_PRIVATE).getAll().isEmpty());
        assertEquals(first,ChannelGuide.load(app).get(0).sources.get(0).url);
    }

    @Test public void unrenderedFollowUpsShareTheOriginalBudget() throws Exception {
        start(true);
        String first=a.plays.get(0), second=a.channel.sources.get(1).url;
        a.deferFrames=true;
        interrupt(); retryAt(700,first);
        failWith("线路无法连接，请稍后重试"); retryAt(2000,second);
        failWith(LiveEngine.FINISHED); retryAt(4500,first);
        failWith("开播超时");
        tick(20000);
        assertTrue(a.failed);
        assertFalse(a.recovery.waiting());
        assertEquals(Arrays.asList(first,first,second,first),a.plays);
        assertEquals("One",a.channel.name);
    }

    @Test public void onlyFortyFiveSecondsOfStableVideoResetRetries() throws Exception {
        start(false);
        String first=a.plays.get(0);
        interrupt(); retryAt(700,first);
        tick(a.firstFrameAt+44999-SystemClock.uptimeMillis());
        interrupt(); retryAt(2000,first);
        tick(a.firstFrameAt+45000-SystemClock.uptimeMillis());
        interrupt(); retryAt(700,first);
        a.events.onBuffering();
        tick(46000);
        a.events.onPlaying();
        interrupt(); retryAt(2000,first);
    }

    @Test public void pausedTimeDoesNotCountAsStableViewing() throws Exception {
        start(false);
        String first=a.plays.get(0);
        interrupt(); retryAt(700,first);
        a.togglePlay();
        assertTrue(a.paused);
        tick(46000);
        a.togglePlay();
        assertTrue(a.rendering);
        interrupt(); retryAt(2000,first);
    }

    @Test public void changingStationCancelsRetryAndRetiresStaleDecoder() throws Exception {
        start(false);
        LiveEngine.Listener retired=a.events;
        interrupt();
        retired.onPlaying();
        retired.onFailure(LiveEngine.LIVE_INTERRUPTED);
        shadowOf(Looper.getMainLooper()).idle();
        assertTrue(a.buffering);
        assertEquals(1,a.plays.size());
        a.step(1);
        assertFalse(a.recovery.waiting());
        retired.onBuffering();
        retired.onFailure(LiveEngine.FINISHED);
        tick(15000);
        assertEquals("B",a.channel.name);
        assertEquals(2,a.plays.size());
        assertTrue(a.rendering);
        assertFalse(a.buffering);
        interrupt(); retryAt(700,a.plays.get(1));
    }

    @Test public void pauseDuringDelayWaitsForExplicitResume() throws Exception {
        start(false);
        interrupt();
        a.togglePlay();
        assertTrue(a.paused);
        assertFalse(a.recovery.waiting());
        tick(15000);
        assertEquals(1,a.plays.size());
        assertTrue(a.paused);
        a.togglePlay();
        assertEquals(2,a.plays.size());
        assertEquals(a.plays.get(0),a.plays.get(1));
        assertTrue(a.rendering);
    }

    @Test public void leavingAppNeverStartsAnotherDecoderInBackground() throws Exception {
        start(false);
        LiveEngine.Listener retired=a.events;
        interrupt();
        controller.pause().stop();
        retired.onPlaying();
        retired.onFailure(LiveEngine.LIVE_INTERRUPTED);
        tick(15000);
        assertFalse(a.recovery.waiting());
        assertNull(a.session);
        assertEquals(1,a.plays.size());
        assertFalse(Node.watching);
    }

    @Test public void immediateHideSupersedesRecovery() throws Exception {
        start(false);
        String hidden=a.channel.id;
        interrupt();
        a.quickHide();
        assertTrue(HiddenChannels.contains(a,hidden));
        assertEquals("B",a.channel.name);
        tick(15000);
        assertFalse(a.recovery.waiting());
        assertEquals(2,a.plays.size());
        assertEquals("B",a.channel.name);
    }

    @Test public void delayedCallbackChecksHiddenStateEvenBeforeListReload() throws Exception {
        start(false);
        interrupt();
        HiddenChannels.hide(app,a.channel);
        tick(10000);
        assertTrue(a.failed);
        assertFalse(a.recovery.waiting());
        assertEquals(1,a.plays.size());
    }

    @Test public void deferredPlaylistChangeResolvesByStationNotRowOrOldAddress() throws Exception {
        start(false);
        a.showChannels();
        interrupt();
        Lists.save(app,"cn",PlaybackRefreshTest.list("BA",2),false);
        a.acceptCatalog(ChannelGuide.load(app));
        assertEquals("A",a.all.get(0).name);
        retryAt(700,"https://example.org/A2.m3u8");
        assertEquals("A",a.channel.name);
        a.dismissPanel();
        assertEquals(2,a.plays.size());
    }

    @Test public void removedStationDoesNotTuneItsNeighbour() throws Exception {
        start(false);
        interrupt();
        Lists.save(app,"cn",PlaybackRefreshTest.list("B",2),false);
        a.acceptCatalog(ChannelGuide.load(app));
        tick(10000);
        assertTrue(a.failed);
        assertFalse(a.recovery.waiting());
        assertNull(a.session);
        assertEquals(1,a.plays.size());
    }

    @Test public void terminalReconnectErrorsStopEvenWhenAnotherLineExists() throws Exception {
        start(true);
        for (String reason:new String[]{LiveEngine.ACCESS_DENIED,LiveEngine.INVALID_SOURCE,
                "设备解码失败，请切换线路","设备音频输出异常"}) {
            if (a.failed) {
                a.deferFrames=false;
                a.togglePlay();
            }
            assertTrue(a.rendering);
            int before=a.plays.size();
            String current=a.plays.get(before-1);
            a.deferFrames=true;
            interrupt();
            retryAt(700,current);
            assertFalse(a.rendering);
            failWith(reason);
            tick(15000);
            assertEquals(reason,before+1,a.plays.size());
            assertFalse(reason,a.recovery.waiting());
            assertTrue(reason,a.failed);
            assertNull(reason,a.session);
            assertEquals("One",a.channel.name);
        }
    }

    @Test public void pauseBeforeQueuedFailureKeepsPauseAndRecreatesDecoderOnPlay() throws Exception {
        start(false);
        LiveEngine.Listener retired=a.events;
        // The actual engine has disposed its player before posting the failure.
        // Do not drain the handler until the user's pause has been dispatched.
        retired.onFailure(LiveEngine.LIVE_INTERRUPTED);
        a.togglePlay();
        assertTrue(a.paused);
        tick(15000);
        assertTrue(a.paused);
        assertFalse(a.recovery.waiting());
        assertEquals(1,a.plays.size());
        assertNull(a.session);
        a.togglePlay();
        assertEquals(2,a.plays.size());
        assertEquals(a.plays.get(0),a.plays.get(1));
        assertNotSame(retired,a.events);
        assertTrue(a.rendering);
        assertFalse(a.paused);
        retired.onFailure(LiveEngine.LIVE_INTERRUPTED);
        tick(15000);
        assertEquals(2,a.plays.size());
        assertTrue(a.rendering);
    }

    @Test public void finiteVideoAndAudioFocusLossNeverRetryOrChangeLine() throws Exception {
        start(true);
        failWith(LiveEngine.FINISHED);
        assertEquals(LiveEngine.FINISHED,a.message);
        tick(10000);
        assertEquals(1,a.plays.size());
        a.togglePlay();
        interrupt();retryAt(700,a.plays.get(0));
        failWith(LiveEngine.FINISHED);
        tick(10000);
        assertEquals(3,a.plays.size());
        a.togglePlay();
        a.deferFrames=true;
        interrupt();retryAt(700,a.plays.get(0));
        failWith(LiveEngine.AUDIO_INTERRUPTED);
        tick(10000);
        assertEquals(5,a.plays.size());
        assertEquals("One",a.channel.name);
        assertTrue(a.failed);
        assertFalse(a.recovery.waiting());
    }
}
