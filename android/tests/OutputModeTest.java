package app.kankantv.player;

import android.content.Context;
import android.os.Looper;
import android.view.SurfaceView;
import android.view.TextureView;
import android.view.View;
import androidx.media3.common.C;
import androidx.media3.common.ColorInfo;
import androidx.media3.common.Format;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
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

/** Exercise real output views and delayed player callbacks without a codec or network. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk={23,27,35},qualifiers="zh-rCN-w360dp-h800dp-port-mdpi")
public class OutputModeTest {
    public static class Screen extends LiveActivityTest.Harness {
        final List<Boolean> textures=new ArrayList<>();
        int resumes;
        @Override LiveSession createEngine(LiveEngine.Listener listener){
            assertEquals("Only one session may own the output",plays.size(),releases);
            events=listener;
            return new LiveSession(){
                public void play(String url){plays.add(url);textures.add(player.usingTexture());}
                public void pause(){}
                public void resume(){resumes++;}
                public void release(){releases++;}
            };
        }
    }

    private ActivityController<Screen> owner;
    private Screen a;

    @Before public void setup(){
        Context app=RuntimeEnvironment.getApplication();
        Node.busy=Node.watching=false;
        Regional.invalidate();
        TestAccess.accept(app);
        Node.prefs(app).edit().putString("profile","cn").putBoolean(Terms.GEO,false)
                .putBoolean("quietChecks",false).commit();
    }

    @After public void close(){
        if(owner!=null)owner.close();
        Node.busy=Node.watching=false;
        Regional.invalidate();
    }

    private void start(boolean alternate)throws Exception{start(alternate,false);}
    private void start(boolean alternate,boolean expectedTexture)throws Exception{
        String data="#EXTM3U\n#EXTINF:-1,One\nhttps://example.org/a.m3u8\n"+
                (alternate?"#EXTINF:-1,One\nhttps://example.org/b.m3u8\n":"")+
                "#EXTINF:-1,Two\nhttps://example.org/c.m3u8\n";
        Lists.save(RuntimeEnvironment.getApplication(),"cn",data.getBytes(StandardCharsets.UTF_8),false);
        owner=Robolectric.buildActivity(Screen.class).setup();
        a=owner.get();
        assertEquals(2,a.shown.size());
        a.choose(a.shown.get(0));
        assertEquals(alternate?2:1,a.channel.sources.size());
        frame();
        output(expectedTexture);
    }

    private void frame(){
        a.events.onSize(1920,1080);
        a.events.onPlaying(true);
        assertTrue(a.rendering);
        assertFalse(a.failed);
    }

    private void output(boolean texture){
        assertEquals(texture,a.player.usingTexture());
        View actual=a.player.videoOutput();
        assertNotNull(actual.getParent());
        assertEquals(View.VISIBLE,actual.getVisibility());
        if(texture)assertTrue(actual instanceof TextureView);
        else assertSame(a.player.surface,actual);
    }

    private void failure(String reason){
        a.events.onFailure(reason);
        shadowOf(Looper.getMainLooper()).idle();
    }

    @Test public void knownOverlayClassDoesNotDependOnPhoneModelOrStationName(){
        assertTrue(DisplayChoice.legacyOverlay(26,"QCOM"));
        assertTrue(DisplayChoice.legacyOverlay(27,"qcom"));
        assertFalse(DisplayChoice.legacyOverlay(25,"qcom"));
        assertFalse(DisplayChoice.legacyOverlay(28,"qcom"));
        assertFalse(DisplayChoice.legacyOverlay(27,"other"));
        assertFalse(DisplayChoice.legacyOverlay(27,null));
    }

    @Test @Config(sdk={26,27})
    public void qualifyingPhonesUseOneTextureFromFirstTuneAcrossHdUhdAndNewUrls()throws Exception{
        org.robolectric.shadows.ShadowBuild.setHardware("qcom");
        start(true,true);
        View first=a.player.videoOutput();
        assertEquals(1,a.plays.size());
        assertEquals(VideoDecode.Mode.AUTO,a.decodeMode());
        assertEquals(Boolean.TRUE,a.textures.get(0));
        String id=a.channel.sources.get(a.line).id;
        assertFalse(DisplayChoice.preferTexture(a,id,true));
        assertFalse(DisplayChoice.history(a).contains(id));
        a.changeLine(1);output(true);frame();
        assertEquals(2,a.plays.size());
        for(int i=0;i<10;i++){
            a.step(1);
            a.events.onLegacyUhd();
            a.events.onSize(i%2==0?1920:3840,i%2==0?1080:2160);
            a.events.onPlaying(true);
            shadowOf(Looper.getMainLooper()).idle();
            output(true);
            assertSame(first,a.player.videoOutput());
            assertEquals(i+3,a.plays.size());
            assertEquals(i+2,a.releases);
        }
        assertTrue(DisplayChoice.preferTexture(a,"unseen-source",false));
        assertEquals(VideoDecode.Mode.AUTO,a.decodeMode());
    }

    @Test @Config(sdk={26,27})
    public void automaticPhoneDefaultRespectsExplicitOffAndFailureCooldown()throws Exception{
        org.robolectric.shadows.ShadowBuild.setHardware("qcom");
        start(false,true);
        a.setCompatibleDisplay(false);output(false);frame();
        a.step(1);output(true);
        String next=a.channel.sources.get(0).id;
        int count=a.plays.size();
        failure("无法启动播放器");
        output(false);
        assertEquals(count+1,a.plays.size());
        assertFalse(DisplayChoice.preferTexture(a,next,false));
        assertFalse(DisplayChoice.canTry(a,next));
        a.events.onLegacyUhd();shadowOf(Looper.getMainLooper()).idle();output(false);
        frame();
        a.step(-1);output(false);frame();
        a.step(1);output(false);frame();
        DisplayChoice.remember(a,next,false,System.currentTimeMillis()-DisplayChoice.RETRY_MS-1);
        assertTrue(DisplayChoice.preferTexture(a,next,false));
        a.step(-1);output(false);frame();
        a.tv=true;a.step(1);output(false);
    }

    @Test @Config(sdk={23,30,35})
    public void newerAndOlderPhonesKeepStandardOutput()throws Exception{
        org.robolectric.shadows.ShadowBuild.setHardware("qcom");
        start(false);
        a.step(1);output(false);
    }

    @Test public void legacyHevcUhdWorksForBothFourKStations(){
        Format stream=new Format.Builder().setSampleMimeType("video/hevc").setWidth(3840).setHeight(2160)
            .setColorInfo(new ColorInfo.Builder().setColorSpace(C.COLOR_SPACE_BT2020)
                .setColorTransfer(C.COLOR_TRANSFER_HLG).build()).build();
        assertTrue(LiveEngine.legacyUhd(stream,26));assertTrue(LiveEngine.legacyUhd(stream,27));
        assertFalse(LiveEngine.legacyUhd(stream,23));assertFalse(LiveEngine.legacyUhd(stream,28));
        assertFalse(LiveEngine.legacyUhd(stream,35));
        Format sports=stream.buildUpon().setColorInfo(new ColorInfo.Builder()
            .setColorSpace(C.COLOR_SPACE_BT2020).setColorTransfer(C.COLOR_TRANSFER_SDR).build()).build();
        assertTrue("CCTV16-4K has SDR transfer, not HLG",LiveEngine.legacyUhd(sports,27));
        assertTrue(LiveEngine.legacyUhd(stream.buildUpon().setColorInfo(null).build(),27));
        assertTrue(LiveEngine.legacyUhd(stream.buildUpon().setColorInfo(new ColorInfo.Builder()
            .setColorTransfer(C.COLOR_TRANSFER_ST2084).build()).build(),27));
        assertTrue(LiveEngine.legacyUhd(sports.buildUpon().setWidth(2160).setHeight(3840).build(),26));
        assertTrue(LiveEngine.legacyUhd(sports.buildUpon().setWidth(4096).build(),27));
        assertFalse(LiveEngine.legacyUhd(sports.buildUpon().setHeight(2159).build(),27));
        assertFalse(LiveEngine.legacyUhd(sports.buildUpon().setWidth(3839).build(),27));
        assertFalse(LiveEngine.legacyUhd(sports,25));
        Format sizePending=sports.buildUpon().setWidth(-1).setHeight(-1).build();
        assertFalse(LiveEngine.legacyUhd(sizePending,27));
        assertTrue(LiveEngine.legacyUhd(sizePending,27,3840,2160));
        assertFalse(LiveEngine.legacyUhd(null,27,3840,2160));
        assertFalse(LiveEngine.legacyUhd(sports,27,1920,1080));
        assertFalse(LiveEngine.legacyUhd(stream.buildUpon().setWidth(1920).setHeight(1080).build(),27));
        assertFalse(LiveEngine.legacyUhd(stream.buildUpon().setSampleMimeType("video/avc").build(),27));
    }

    @Test public void legacySignalSwitchesOnceAndRespectsExplicitStandardOutput()throws Exception{
        start(false);
        LiveEngine.Listener original=a.events;
        original.onLegacyUhd();original.onLegacyUhd();
        shadowOf(Looper.getMainLooper()).idle();
        output(true);assertEquals(2,a.plays.size());assertEquals(a.plays.get(0),a.plays.get(1));
        frame();
        a.setCompatibleDisplay(false);
        output(false);assertEquals(3,a.plays.size());
        a.events.onLegacyUhd();shadowOf(Looper.getMainLooper()).idle();
        assertEquals(3,a.plays.size());output(false);
    }

    @Test public void tvPauseAndStaleCallbacksDoNotChangeOutputs()throws Exception{
        start(false);
        a.tv=true;
        a.events.onLegacyUhd();shadowOf(Looper.getMainLooper()).idle();
        output(false);assertEquals(1,a.plays.size());a.tv=false;
        a.events.onLegacyUhd();a.togglePlay();
        shadowOf(Looper.getMainLooper()).idle();assertTrue(a.paused);output(false);
        a.togglePlay();
        a.events.onLegacyUhd();a.step(1);
        shadowOf(Looper.getMainLooper()).idle();output(false);
        assertEquals(2,a.plays.size());assertFalse(a.compatibleDisplay());
    }

    @Test public void earlyOutputWaitsForTheUhdDecisionAndDoesNotRestartTwice()throws Exception{
        start(true);
        a.step(1);
        assertFalse(a.rendering);
        int starts=a.plays.size(),attempts=a.attempts;
        LiveEngine.Listener standard=a.events;
        standard.onLegacyUhd();standard.onSize(3840,2160);standard.onPlaying(true);standard.onLegacyUhd();
        assertFalse("Do not accept a frame from an output being retired",a.rendering);
        shadowOf(Looper.getMainLooper()).idle();
        assertEquals(starts+1,a.plays.size());assertEquals(attempts,a.attempts);output(true);
        standard.onPlaying(true);
        assertFalse(a.rendering);
        frame();
    }

    @Test public void refreshedSourceCanMoveBeforeThePendingSwitchAndBeforeFallback()throws Exception{
        start(true);
        final String url=a.plays.get(0);
        final String id=a.channel.sources.get(a.line).id;
        a.events.onLegacyUhd();
        Catalog.Entry first=a.channel.sources.get(a.line),alternate=a.channel.sources.get(1-a.line);
        int initial=a.line;
        ChannelGuide.played(a,alternate,70);
        ChannelGuide.failed(a,first);
        a.acceptCatalog(ChannelGuide.load(a));
        assertEquals(id,a.channel.sources.get(a.line).id);
        assertNotEquals(initial,a.line);
        shadowOf(Looper.getMainLooper()).idle();
        output(true);assertEquals(url,a.plays.get(1));
        ChannelGuide.played(a,first,70);
        ChannelGuide.failed(a,alternate);
        a.acceptCatalog(ChannelGuide.load(a));
        assertEquals(initial,a.line);
        failure("开播超时");
        output(false);assertEquals(url,a.plays.get(2));
        a.events.onLegacyUhd();
        shadowOf(Looper.getMainLooper()).idle();
        output(false);assertEquals(3,a.plays.size());
    }

    @Test public void changingAmongNewUhdStationsAndOrdinarySourcesDoesNotNeedManualSetup()throws Exception{
        start(true);
        String first=a.channel.sources.get(0).id;
        String standard=a.channel.sources.get(1).id;
        String station=a.channel.id;
        a.events.onLegacyUhd();
        shadowOf(Looper.getMainLooper()).idle();
        output(true);
        assertFalse("No speculative success",DisplayChoice.preferTexture(a,first,false));
        frame();
        assertTrue(DisplayChoice.preferTexture(a,first,false));
        assertFalse(DisplayChoice.preferTexture(a,first,true));
        a.step(1);
        output(false);
        a.events.onLegacyUhd();shadowOf(Looper.getMainLooper()).idle();
        output(true);frame();
        int starts=a.plays.size();
        a.step(-1);output(true);frame();
        assertEquals(starts+1,a.plays.size());
        assertTrue(a.selectLine(station,standard));output(false);frame();
        assertTrue(a.selectLine(station,first));output(true);frame();
        a.step(1);output(true);frame();
    }

    @Test public void automaticHistoryIsBoundedAndNeverEvictsAViewerChoice()throws Exception{
        start(false);
        long now=System.currentTimeMillis();
        DisplayChoice.choose(a,"manual",false);
        DisplayChoice.choose(a,"other",true);
        for(int i=0;i<DisplayChoice.LIMIT+5;i++)
            DisplayChoice.remember(a,"example"+i,true,now-1000+i);
        assertEquals(DisplayChoice.LIMIT,DisplayChoice.history(a).getAll().size());
        assertFalse(DisplayChoice.preferTexture(a,"example0",false));
        assertTrue(DisplayChoice.preferTexture(a,"example5",false));
        assertFalse(DisplayChoice.canTry(a,"manual"));
        assertTrue(DisplayChoice.preferTexture(a,"other",false));
        assertEquals(0,DisplayChoice.recent(now-DisplayChoice.GOOD_MS,now));
        assertEquals(0,DisplayChoice.recent(-(now-DisplayChoice.RETRY_MS),now));
        assertEquals(-1,DisplayChoice.recent(-(now-10),now));
        assertEquals(0,DisplayChoice.recent(now+1000,now));
        assertEquals(0,DisplayChoice.recent(Long.MIN_VALUE,now));
    }

    @Test public void failedAutomaticOutputDoesNotLoopOrDisableTheChannelForever()throws Exception{
        start(false);
        String id=a.channel.sources.get(0).id;
        a.events.onLegacyUhd();shadowOf(Looper.getMainLooper()).idle();output(true);
        failure("开播超时");output(false);
        assertFalse(DisplayChoice.canTry(a,id));
        assertFalse(Node.prefs(a).contains("compat.display."+id));
        a.events.onLegacyUhd();shadowOf(Looper.getMainLooper()).idle();output(false);
        assertEquals(3,a.plays.size());frame();
        a.setCompatibleDisplay(true);output(true);
    }

    @Test public void switchingOutputRebuildsOnlyTheCurrentSourceAndRestoresTheSurface()throws Exception{
        start(true);
        SurfaceView original=a.player.surface;
        LiveSession previous=a.session;
        LiveEngine.Listener retired=a.events;
        String station=a.channel.id,url=a.plays.get(0);
        a.setCompatibleDisplay(true);
        assertTrue(a.compatibleDisplay());output(true);
        assertNotSame(previous,a.session);
        assertEquals(2,a.plays.size());assertEquals(1,a.releases);
        assertEquals(url,a.plays.get(1));assertEquals(station,a.channel.id);
        assertTrue(a.textures.get(1));
        retired.onPlaying(true);retired.onFailure("开播超时");
        shadowOf(Looper.getMainLooper()).idle();
        assertFalse(a.rendering);assertEquals(2,a.plays.size());output(true);
        frame();
        a.setCompatibleDisplay(false);
        output(false);assertSame(original,a.player.videoOutput());
        assertFalse(a.compatibleDisplay());
        assertEquals(3,a.plays.size());assertEquals(url,a.plays.get(2));
        assertEquals(2,a.releases);assertFalse(a.textures.get(2));
    }

    @Test public void preferenceFollowsTheSourceNotLineNumberOrChannel()throws Exception{
        start(true);
        String station=a.channel.id,source=a.channel.sources.get(a.line).id;
        String other=a.channel.sources.get(1-a.line).id;
        a.setCompatibleDisplay(true);frame();
        assertTrue(a.selectLine(station,other));output(false);frame();
        assertFalse(a.compatibleDisplay());
        assertTrue(a.selectLine(station,source));output(true);frame();
        a.step(1);assertNotEquals(station,a.channel.id);output(false);frame();
        assertFalse(a.compatibleDisplay());
        a.step(-1);assertEquals(station,a.channel.id);
        assertTrue(a.selectLine(station,source));
        assertTrue(a.compatibleDisplay());output(true);
    }

    @Test public void changingWhilePausedDoesNotStartOrResumePlayback()throws Exception{
        start(false);
        a.togglePlay();assertTrue(a.paused);
        a.setCompatibleDisplay(true);
        assertTrue(a.paused);assertTrue(a.compatibleDisplay());
        assertEquals(1,a.plays.size());assertEquals(0,a.resumes);
        a.togglePlay();assertFalse(a.paused);output(true);frame();
        a.togglePlay();assertTrue(a.paused);
        int calls=a.plays.size()+a.resumes;
        a.setCompatibleDisplay(false);
        assertTrue(a.paused);assertFalse(a.compatibleDisplay());
        assertEquals(calls,a.plays.size()+a.resumes);
        a.togglePlay();assertFalse(a.paused);output(false);
    }

    private void expectOneFallback(String reason)throws Exception{
        start(false);
        String url=a.plays.get(0);
        a.setCompatibleDisplay(true);output(true);
        LiveEngine.Listener retired=a.events;
        retired.onSize(3840,2160); // Format and size events do not mean a frame was displayed.
        failure(reason);output(false);
        assertEquals(3,a.plays.size());assertEquals(url,a.plays.get(2));
        assertFalse(a.textures.get(2));assertFalse(a.rendering);
        retired.onFailure(reason);retired.onPlaying(true);
        shadowOf(Looper.getMainLooper()).idle();
        assertEquals(3,a.plays.size());assertFalse(a.rendering);
        failure(reason);
        assertEquals(3,a.plays.size());assertTrue(a.failed);
    }

    @Test public void codecFailureFallsBackOnce()throws Exception{
        expectOneFallback("设备解码失败，请切换线路");
    }
    @Test public void startupFailureFallsBackOnce()throws Exception{
        expectOneFallback("此设备暂时无法启动播放器");
    }
    @Test public void firstFrameTimeoutFallsBackOnce()throws Exception{
        expectOneFallback("开播超时");
    }

    @Test public void displayFailureDoesNotPenalizeOrSkipToAnotherSource()throws Exception{
        start(true);
        Catalog.Entry chosen=a.channel.sources.get(a.line),other=a.channel.sources.get(1-a.line);
        String scope=ChannelGuide.scope(a);
        ChannelGuide.played(a,other,350);
        a.setCompatibleDisplay(true);
        failure("开播超时");
        assertEquals(chosen.id,a.channel.sources.get(a.line).id);output(false);
        assertTrue(ChannelGuide.feedbackMs(ChannelGuide.feedback(a),scope,chosen,System.currentTimeMillis())>=0);
        assertEquals(350,ChannelGuide.feedbackMs(ChannelGuide.feedback(a),scope,other,System.currentTimeMillis()));
        frame();
    }

    @Test public void videoAlreadyPlayingDoesNotTreatAnErrorAsAnInitializationFailure()throws Exception{
        start(false);
        a.setCompatibleDisplay(true);frame();
        failure("设备解码失败，请切换线路");
        assertEquals(2,a.plays.size());assertTrue(a.failed);
    }

    private void noDisplayRetry(String reason)throws Exception{
        start(false);
        a.setCompatibleDisplay(true);
        failure(reason);
        assertEquals(2,a.plays.size());
        assertTrue(a.failed);
    }
    @Test public void networkChangesStayWithNetworkRecovery()throws Exception{
        noDisplayRetry(LiveEngine.NETWORK_CHANGED);
        assertTrue(a.waiting);
    }
    @Test public void accessDeniedDoesNotReopenTheDecoder()throws Exception{
        noDisplayRetry(LiveEngine.ACCESS_DENIED);
    }
    @Test public void normalEndDoesNotReplay()throws Exception{
        noDisplayRetry(LiveEngine.FINISHED);
    }

    @Test public void lineTimeoutSettingsAreValidatedAndDoNotRestartTheCurrentDecoder()throws Exception{
        start(true);
        int before=a.plays.size();
        assertEquals(5,a.lineTimeoutSeconds());
        for(int seconds:new int[]{10,15,20,5}){
            a.selectLineTimeout(seconds);
            assertEquals(seconds,a.lineTimeoutSeconds());
            assertEquals(seconds,LiveEngine.startupSeconds(RuntimeEnvironment.getApplication()));
            a.selectLineTimeout(99);
            assertEquals(seconds,a.lineTimeoutSeconds());
        }
        Node.prefs(a).edit().putString("lineTimeoutSeconds","wrong").commit();
        assertEquals(5,a.lineTimeoutSeconds());
        assertEquals(before,a.plays.size());
        assertTrue(a.rendering);
    }

    @Test public void changingLinesShowsOnlyTheNetworkClassAndOneBasedIndex()throws Exception{
        start(true);
        assertEquals("",a.lineLabel(-1));
        assertEquals("",a.lineLabel(2));
        a.changeLine(1);
        String expected=a.channel.sources.get(1).sourceClass.label+" · 2/2";
        assertEquals(1,a.line);assertEquals(expected,a.lineLabel());
        assertEquals(expected,a.player.numberBadge.getText().toString());
        assertEquals(View.VISIBLE,a.player.numberBadge.getVisibility());
        shadowOf(Looper.getMainLooper()).idleFor(2100,java.util.concurrent.TimeUnit.MILLISECONDS);
        assertEquals(View.GONE,a.player.numberBadge.getVisibility());
        a.changeLine(-1);
        assertEquals(a.lineLabel(0),a.player.numberBadge.getText().toString());
        a.step(1);assertEquals(View.GONE,a.player.numberBadge.getVisibility());
    }

    @Test public void exhaustedFirstFrameTimeMovesOnInsteadOfBuyingAnotherDisplayAttempt()throws Exception{
        start(true);
        a.setCompatibleDisplay(true);
        String selected=a.channel.sources.get(a.line).id;
        int before=a.plays.size();
        shadowOf(Looper.getMainLooper()).idleFor(5000,java.util.concurrent.TimeUnit.MILLISECONDS);
        failure("开播超时");
        assertEquals(before+1,a.plays.size());
        assertNotEquals(selected,a.channel.sources.get(a.line).id);
        assertTrue(DisplayChoice.preferTexture(a,selected,false));
    }
}
