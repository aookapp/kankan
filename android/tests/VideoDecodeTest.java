package app.kankantv.player;

import android.content.Context;
import android.os.Looper;
import androidx.media3.common.C;
import androidx.media3.common.DrmInitData;
import androidx.media3.common.Format;
import androidx.media3.common.MimeTypes;
import androidx.media3.common.PlaybackException;
import androidx.media3.exoplayer.DecoderCounters;
import androidx.media3.exoplayer.ExoPlaybackException;
import androidx.media3.exoplayer.mediacodec.MediaCodecInfo;
import java.io.IOException;
import java.util.Arrays;
import java.util.Collections;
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
import static app.kankantv.player.VideoDecode.Mode.*;
import static org.junit.Assert.*;
import static org.robolectric.Shadows.shadowOf;

/** Real Media3 format checks and a controlled player. No network or system decoder is opened. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk={23,27,35},qualifiers="zh-rCN-w360dp-h800dp-port-mdpi")
public class VideoDecodeTest {
    private Context app;
    private Format hevc;
    private MediaCodecInfo hw,sw;
    private ActivityController<OutputModeTest.Screen> owner;
    private OutputModeTest.Screen a;

    // The base stream advertises only its MIME. A codec with no capabilities must
    // not be assumed to support a subsequently announced Main10 profile or UHD size.
    private static MediaCodecInfo codec(String name,boolean hardware,boolean software){
        return MediaCodecInfo.newInstance(name,MimeTypes.VIDEO_H265,MimeTypes.VIDEO_H265,
                null,hardware,software,false,false,false);
    }

    @Before public void setup(){
        app=RuntimeEnvironment.getApplication();
        hevc=new Format.Builder().setSampleMimeType(MimeTypes.VIDEO_H265).build();
        hw=codec("OMX.vendor.hevc",true,false);
        sw=codec("OMX.google.hevc.decoder",false,true);
        Node.watching=Node.busy=false;
        Regional.invalidate();
        TestAccess.accept(app);
        Node.prefs(app).edit().putString("profile","cn").putBoolean(Terms.GEO,false)
                .putBoolean("quietChecks",false).commit();
    }

    @After public void close(){
        if(owner!=null)owner.close();
        Node.watching=Node.busy=false;
        Regional.invalidate();
    }

    private void start()throws Exception{
        Lists.save(app,"cn",PlaybackRefreshTest.list("AB",1),false);
        owner=Robolectric.buildActivity(OutputModeTest.Screen.class).setup();
        a=owner.get();
        a.choose(a.shown.get(0));
        assertEquals(1,a.plays.size());
    }

    private VideoDecode.Candidates choose(Format f,List<MediaCodecInfo> list,VideoDecode.Mode mode){
        return VideoDecode.select(app,f,list,mode,false,false);
    }

    private static ExoPlaybackException renderer(Format format,int code){
        return ExoPlaybackException.createForRenderer(new IllegalStateException("fixture"),"test",
                0,format,C.FORMAT_HANDLED,false,code);
    }

    @Test public void preferencesAreStableAndNeverModifyThePlatformList(){
        MediaCodecInfo hw2=codec("vendor.other.hevc",true,false);
        MediaCodecInfo sw2=codec("decoder.other.software",false,true);
        List<MediaCodecInfo> original=Collections.unmodifiableList(Arrays.asList(hw,sw,hw2,sw2));
        assertEquals(original,choose(hevc,original,AUTO).choices);
        assertEquals(Arrays.asList(hw,hw2,sw,sw2),choose(hevc,original,HARDWARE).choices);
        assertEquals(Arrays.asList(sw,sw2,hw,hw2),choose(hevc,original,SOFTWARE).choices);
        assertEquals(Arrays.asList(hw,sw,hw2,sw2),original);
    }

    @Test public void unsupportedProfileAndSizeDoNotPromoteSoftware(){
        List<MediaCodecInfo> original=Arrays.asList(hw,sw);
        for(Format f:new Format[]{hevc.buildUpon().setCodecs("hvc1.2.4.L153.B0").build(),
                hevc.buildUpon().setWidth(3840).setHeight(2160).setFrameRate(50f).build()}){
            VideoDecode.Candidates result=choose(f,original,SOFTWARE);
            assertEquals(original,result.choices);
            assertFalse(result.software);
        }
    }

    @Test public void absentSoftwareAndUnknownDecoderDoNotTriggerARestart(){
        VideoDecode decode=new VideoDecode(SOFTWARE);
        VideoDecode.Picker picker=decode.picker();
        assertNull(picker.actual(hw.name));
        MediaCodecInfo unknown=codec("unclassified",false,false);
        List<MediaCodecInfo> original=Arrays.asList(hw,unknown);
        picker.candidates=choose(hevc,original,SOFTWARE);
        assertEquals(original,picker.candidates.choices);
        assertFalse(picker.candidates.software);
        assertNull(picker.actual(unknown.name));
        assertFalse(decode.tryAlternate(picker,hw.name,hevc));
        assertFalse(decode.tryAlternate(picker,null,hevc));
        assertFalse(decode.retried());
        assertTrue(choose(hevc,Collections.emptyList(),SOFTWARE).choices.isEmpty());
    }

    @Test public void protectedTracksAndSecureRequestsKeepTheSystemSelection(){
        List<MediaCodecInfo> original=Arrays.asList(hw,sw);
        for(Format f:new Format[]{hevc.buildUpon().setCryptoType(C.CRYPTO_TYPE_FRAMEWORK).build(),
                hevc.buildUpon().setDrmInitData(new DrmInitData()).build()}){
            assertFalse(VideoDecode.clearVideo(f));
            assertEquals(original,choose(f,original,SOFTWARE).choices);
            assertNull(VideoDecode.videoFailure(renderer(f,PlaybackException.ERROR_CODE_DECODING_FAILED)));
        }
        VideoDecode.Candidates secure=VideoDecode.select(app,hevc,original,SOFTWARE,false,true);
        assertEquals(original,secure.choices);assertFalse(secure.software);assertFalse(secure.hardware);
    }

    @Test public void onlyTerminalVideoDecoderErrorsQualify(){
        for(int code:new int[]{PlaybackException.ERROR_CODE_DECODER_INIT_FAILED,
                PlaybackException.ERROR_CODE_DECODING_FAILED,
                PlaybackException.ERROR_CODE_DECODING_FORMAT_EXCEEDS_CAPABILITIES,
                PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED}){
            assertEquals(hevc,VideoDecode.videoFailure(renderer(hevc,code)));
            Format audio=new Format.Builder().setSampleMimeType(MimeTypes.AUDIO_AAC).build();
            assertNull(VideoDecode.videoFailure(renderer(audio,code)));
        }
        assertNull(VideoDecode.videoFailure(renderer(hevc,PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT)));
        assertNull(VideoDecode.videoFailure(ExoPlaybackException.createForSource(
                new IOException("offline"),PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED)));
        assertNull(VideoDecode.videoFailure(ExoPlaybackException.createForUnexpected(new RuntimeException())));
        assertFalse(VideoDecode.clearVideo(null));
    }

    @Test public void firstFrameTimerRequiresContinuousPlaybackAndActualVideoInput(){
        VideoDecode.FirstFrame timer=new VideoDecode.FirstFrame();
        DecoderCounters counters=new DecoderCounters();
        long wait=VideoDecode.FirstFrame.WAIT_MS;
        assertFalse(timer.missing(0,true,false,null));
        assertFalse(timer.missing(wait,true,false,counters));
        counters.queuedInputBufferCount=1;
        assertFalse(timer.missing(2*wait,true,false,counters));
        assertFalse(timer.missing(3*wait-1,true,false,counters));
        assertFalse(timer.missing(3*wait,false,false,counters));
        assertFalse(timer.missing(4*wait,true,false,counters));
        assertTrue(timer.missing(5*wait,true,false,counters));
        assertFalse(timer.missing(6*wait,true,true,counters));
        assertFalse(timer.missing(7*wait,true,false,counters));
        counters.renderedOutputBufferCount=1;
        assertFalse(timer.missing(8*wait,true,false,counters));
        counters.renderedOutputBufferCount=0;
        assertFalse(timer.missing(9*wait,true,false,counters));
        timer.reset();
        assertFalse(timer.missing(10*wait,true,false,counters));
    }

    @Test public void alternateUsesTheActualDecoderOnlyOnceWithoutRepeatingTheFailedOne(){
        for(boolean actualSoftware:new boolean[]{true,false}){
            VideoDecode decode=new VideoDecode(AUTO);
            VideoDecode.Picker first=decode.picker();
            List<MediaCodecInfo> original=Arrays.asList(hw,sw);
            first.candidates=choose(hevc,original,AUTO);
            MediaCodecInfo used=actualSoftware?sw:hw,other=actualSoftware?hw:sw;
            assertEquals(Boolean.valueOf(actualSoftware),first.actual(used.name));
            assertTrue(decode.tryAlternate(first,used.name,hevc));
            assertTrue(decode.retried());
            assertEquals(actualSoftware?HARDWARE:SOFTWARE,decode.mode());
            VideoDecode.Picker second=decode.picker();
            assertNotSame(first,second);assertNull(second.actual(used.name));
            second.candidates=VideoDecode.select(app,hevc,original,second.mode,second.retry,false);
            assertEquals(Collections.singletonList(other),second.candidates.choices);
            assertFalse(decode.tryAlternate(second,other.name,hevc));
            assertFalse(decode.tryAlternate(first,used.name,hevc));
        }
    }

    @Test public void staleFormatOrUnknownNameCannotConsumeTheOnlyRetry(){
        VideoDecode decode=new VideoDecode(HARDWARE);
        VideoDecode.Picker picker=decode.picker();
        picker.candidates=choose(hevc,Arrays.asList(hw,sw),HARDWARE);
        assertFalse(decode.tryAlternate(picker,"unknown",hevc));
        assertFalse(decode.tryAlternate(picker,hw.name,hevc.buildUpon().setWidth(1920).setHeight(1080).build()));
        assertFalse(decode.tryAlternate(picker,hw.name,hevc.buildUpon().setCodecs("hvc1.2.4.L153.B0").build()));
        assertFalse(decode.tryAlternate(picker,hw.name,hevc.buildUpon().setSampleMimeType(MimeTypes.VIDEO_H264).build()));
        assertFalse(decode.retried());
        assertTrue(decode.tryAlternate(picker,hw.name,hevc));
    }

    @Test public void bundledSoftwareReportsItsOwnOutputAndCannotRetryItself(){
        VideoDecode decode=new VideoDecode(SOFTWARE);
        VideoDecode.Picker picker=decode.picker();
        String decoder="ffmpeg-hevc";
        assertEquals(Boolean.TRUE,picker.actual(decoder));
        assertFalse(decode.tryAlternate(picker,decoder,new Format.Builder()
                .setSampleMimeType(MimeTypes.AUDIO_AAC).build()));
        assertFalse(decode.tryAlternate(picker,decoder,hevc.buildUpon()
                .setCryptoType(C.CRYPTO_TYPE_FRAMEWORK).build()));
        assertTrue(decode.tryAlternate(picker,decoder,hevc));
        assertEquals(HARDWARE,decode.mode());
        assertFalse(decode.tryAlternate(decode.picker(),decoder,hevc));
    }

    @Test public void statusReportsTheDecoderActuallyStartedEvenWhenPreferenceDiffers()throws Exception{
        start();
        a.selectDecoder(SOFTWARE);
        assertEquals(SOFTWARE,a.decodeMode());
        assertEquals("等待画面",a.decoderStatus());
        a.events.onVideoDecoder(false);a.events.onPlaying(true);
        assertEquals("正在硬解",a.decoderStatus());
        a.events.onDecoderReset();assertEquals("未检测到视频解码器",a.decoderStatus());
        a.events.onVideoDecoder(true);assertEquals("正在软解",a.decoderStatus());
        a.selectDecoder(SOFTWARE);
        assertEquals(2,a.plays.size());
    }

    @Test public void pausedSelectionWaitsForExplicitResumeAndRejectsRetiredEvents()throws Exception{
        start();
        LiveEngine.Listener retired=a.events;
        retired.onVideoDecoder(false);retired.onPlaying(true);
        a.togglePlay();a.selectDecoder(SOFTWARE);
        assertTrue(a.paused);assertEquals("已暂停",a.decoderStatus());
        assertEquals(1,a.plays.size());assertEquals(0,a.resumes);
        retired.onVideoDecoder(true);retired.onPlaying(true);retired.onFailure("设备解码失败，请切换线路");
        shadowOf(Looper.getMainLooper()).idle();
        assertTrue(a.paused);assertEquals(1,a.plays.size());
        a.togglePlay();
        assertEquals(2,a.plays.size());assertEquals(SOFTWARE,a.decodeMode());
        a.events.onVideoDecoder(true);a.events.onPlaying();
        retired.onDecoderReset();assertEquals("正在软解",a.decoderStatus());
    }

    @Test public void stationChangeRejectsLateFrameAndDecoderCallbacks()throws Exception{
        start();
        LiveEngine.Listener retired=a.events;
        retired.onPlaying();a.step(1);
        a.events.onVideoDecoder(false);
        retired.onVideoDecoder(true);retired.onDecoderReset();retired.onPlaying();
        retired.onFailure("设备解码失败，请切换线路");
        shadowOf(Looper.getMainLooper()).idle();
        assertFalse(a.rendering);assertEquals("正在硬解",a.decoderStatus());
        assertEquals(2,a.plays.size());assertFalse(a.failed);
    }

    @Test public void decoderChoiceFollowsTheSourceAndCanReturnToAuto()throws Exception{
        start();
        String id=a.channel.sources.get(a.line).id;
        a.selectDecoder(SOFTWARE);a.events.onPlaying();
        assertEquals(SOFTWARE,VideoDecode.get(app,id));
        a.step(1);assertEquals(AUTO,a.decodeMode());
        a.selectDecoder(HARDWARE);a.events.onPlaying();
        String other=a.channel.sources.get(a.line).id;
        a.step(-1);assertEquals(SOFTWARE,a.decodeMode());
        a.selectDecoder(AUTO);
        assertEquals(AUTO,VideoDecode.get(app,id));assertEquals(HARDWARE,VideoDecode.get(app,other));
        assertFalse(a.compatibleDisplay());
    }

    @Test public void deviceDecoderFailureNeverMarksTheRouteAsUnreachable()throws Exception{
        start();
        Catalog.Entry item=a.channel.sources.get(a.line);
        ChannelGuide.played(app,item,213);
        a.events.onFailure("设备解码失败，请切换线路");
        shadowOf(Looper.getMainLooper()).idle();
        assertTrue(a.failed);assertEquals(1,a.plays.size());
        assertEquals(213,ChannelGuide.feedbackMs(ChannelGuide.feedback(app),ChannelGuide.scope(app),
                item,System.currentTimeMillis()));
    }

    @Test public void onlySustainedDropsDuringSoftwarePlaybackCountAsSlow(){
        VideoDecode.Pace pace=new VideoDecode.Pace();
        DecoderCounters c=new DecoderCounters();
        Format input=hevc.buildUpon().setFrameRate(50f).build();
        long span=VideoDecode.Pace.WINDOW_MS;
        assertFalse(pace.slow(0,true,input,c));
        c.renderedOutputBufferCount=38;
        assertFalse(pace.slow(span,true,input,c)); // sparse video without drops
        c.renderedOutputBufferCount+=42;c.droppedBufferCount+=70;
        assertFalse(pace.slow(span*2,true,input,c));
        assertFalse(pace.slow(span*3,false,input,c)); // paused / fetching data
        assertFalse(pace.slow(span*4,true,input,c));
        c.renderedOutputBufferCount+=46;c.droppedBufferCount+=90;
        assertFalse(pace.slow(span*5,true,input,c));
        c.renderedOutputBufferCount+=45;c.droppedBufferCount+=75;
        assertTrue(pace.slow(span*6,true,input,c));
        c.renderedOutputBufferCount+=101;c.droppedBufferCount+=85;
        assertFalse(pace.slow(span*7,true,input,c)); // stable 25 fps, advertised 50 fps
        assertFalse(pace.slow(span*8,true,input,new DecoderCounters()));
        assertFalse(pace.slow(span*9,true,null,c));
    }

    @Test public void replacementDetachesOnlyTheCpuWrittenVideoLayer()throws Exception{
        start();
        for(boolean texture:new boolean[]{false,true,false}){
            a.player.useTexture(texture);
            android.view.View before=a.player.videoOutput();
            int count=a.player.stage.getChildCount();
            android.view.View output=a.events.replaceDecoderOutput(before);
            assertNotSame(before,output);assertNull(before.getParent());
            assertSame(output,a.player.videoOutput());
            assertEquals(texture,a.player.usingTexture());
            assertEquals(count,a.player.stage.getChildCount());
            assertEquals(0,a.player.stage.indexOfChild(output));
            a.events.replaceDecoderOutput(before);
            assertSame(output,a.player.videoOutput());
        }
    }

    @Test public void slowSoftwareRespectsManualChoiceAndRetiredSession()throws Exception{
        start();
        a.selectDecoder(SOFTWARE);
        LiveEngine.Listener first=a.events;
        first.onVideoDecoder(true,true);
        first.onPlaying();
        assertTrue(a.decoderStatus().contains("FFmpeg"));
        first.onSlowDecode(false);
        shadowOf(Looper.getMainLooper()).idle();
        assertTrue(a.decoderStatus().contains("偏慢"));assertEquals(2,a.plays.size());
        a.step(1);a.events.onVideoDecoder(false);
        first.onSlowDecode(true);shadowOf(Looper.getMainLooper()).idle();
        assertEquals(3,a.plays.size());assertEquals("正在硬解",a.decoderStatus());
    }

    @Test public void initFailureCanPrecedeTheFirstDecoderName(){
        VideoDecode d=new VideoDecode(SOFTWARE);
        ExoPlaybackException err=ExoPlaybackException.createForRenderer(new IllegalStateException("fixture"),
                "FfmpegVideoRenderer",0,hevc,C.FORMAT_HANDLED,false,PlaybackException.ERROR_CODE_DECODER_INIT_FAILED);
        assertFalse(d.tryInitAlternative(renderer(hevc,PlaybackException.ERROR_CODE_DECODING_FAILED)));
        assertTrue(d.tryInitAlternative(err));
        assertEquals(HARDWARE,d.mode());
        assertFalse(d.tryInitAlternative(err));
        assertFalse(d.tryAlternate(d.picker(),hw.name,hevc));
    }

    @Test public void automaticSlowSoftwareOnlyTriesUnplayedLinesWithinThisStation()throws Exception{
        Lists.save(app,"cn",("#EXTM3U\n#EXTINF:-1,One\nhttps://example.org/a.m3u8\n"
                +"#EXTINF:-1,One\nhttps://example.org/b.m3u8\n#EXTINF:-1,Two\nhttps://example.org/c.m3u8\n")
                .getBytes(java.nio.charset.StandardCharsets.UTF_8),false);
        owner=Robolectric.buildActivity(OutputModeTest.Screen.class).setup();
        a=owner.get();
        a.choose(a.shown.get(0));
        String station=a.channel.id;
        assertTrue(a.channel.sources.size()>1);
        String first=a.channel.sources.get(a.line).id;
        a.events.onVideoDecoder(true);a.events.onPlaying(true);
        a.events.onSlowDecode(true);
        shadowOf(Looper.getMainLooper()).idle();
        assertEquals(station,a.channel.id);assertNotEquals(first,a.channel.sources.get(a.line).id);
        assertEquals(2,a.plays.size());
        a.events.onVideoDecoder(true);a.events.onPlaying(true);a.events.onSlowDecode(true);
        shadowOf(Looper.getMainLooper()).idle();
        assertTrue(a.rendering);assertEquals(2,a.plays.size());
        assertTrue(a.decoderStatus().contains("偏慢"));
    }
}
