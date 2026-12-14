package app.kankantv.player;

import android.net.Uri;
import androidx.media3.common.C;
import androidx.media3.common.MediaItem;
import androidx.media3.common.PlaybackException;
import androidx.media3.common.Timeline;
import androidx.media3.datasource.DataSpec;
import androidx.media3.datasource.HttpDataSource;
import androidx.media3.exoplayer.source.ForwardingTimeline;
import androidx.media3.exoplayer.source.SinglePeriodTimeline;
import java.io.ByteArrayInputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.net.MalformedURLException;
import java.net.ProtocolException;
import java.net.SocketTimeoutException;
import java.util.Collections;
import javax.net.ssl.SSLHandshakeException;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk={23,27,35}, manifest=Config.NONE)
public class LiveEndTest {
    private static final long MINUTE=60_000_000L;

    private static Timeline window(long durationUs, boolean seekable, boolean dynamic, boolean live){
        return new SinglePeriodTimeline(durationUs,seekable,dynamic,live,null,
                MediaItem.fromUri("https://example.org/channel.m3u8"));
    }

    private static LiveEngine.LiveEnd live(){
        LiveEngine.LiveEnd state=new LiveEngine.LiveEnd();
        state.observe(window(MINUTE,true,true,true),0);
        return state;
    }

    private static PlaybackException error(int code,Throwable cause){
        return new PlaybackException("private provider detail",cause,code);
    }

    private static PlaybackException http(int status){
        DataSpec request=new DataSpec(Uri.parse("https://example.org/segment.ts"));
        Throwable cause=new HttpDataSource.InvalidResponseCodeException(status,null,null,
                Collections.emptyMap(),request,new byte[0]);
        return error(PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS,cause);
    }

    @Test public void endingSnapshotDoesNotForgetPriorLiveOrDynamicWindow(){
        for(boolean live:new boolean[]{true,false}){
            LiveEngine.LiveEnd state=new LiveEngine.LiveEnd();
            state.observe(window(MINUTE,true,!live,live),0);
            state.observe(window(MINUTE,true,false,false),0); // Final playlist with ENDLIST.
            assertEquals(LiveEngine.LIVE_INTERRUPTED,state.ended(true,false));
            assertEquals(LiveEngine.FINISHED,state.ended(false,false));
        }
        // No evidence can leak from one tune to the next.
        LiveEngine.LiveEnd fresh=new LiveEngine.LiveEnd();
        fresh.observe(window(MINUTE,true,false,false),0);
        assertEquals(LiveEngine.FINISHED,fresh.ended(true,false));
    }

    @Test public void placeholderEmptyAndFiniteVodNeverBecomeLiveByUrlOrMissingContentLength(){
        LiveEngine.LiveEnd state=new LiveEngine.LiveEnd();
        state.observe(Timeline.EMPTY,0);
        state.observe(new ForwardingTimeline(window(C.TIME_UNSET,false,true,true)){
            @Override public Timeline.Window getWindow(int index,Timeline.Window result,long offset){
                super.getWindow(index,result,offset);
                result.isPlaceholder=true;
                return result;
            }
        },0);
        assertEquals(LiveEngine.FINISHED,state.ended(true,true));
        state.observe(window(MINUTE,false,false,false),0);
        assertEquals(LiveEngine.FINISHED,state.ended(true,true));
        assertNotEquals(LiveEngine.LIVE_INTERRUPTED,state.error(http(503),true,true));
        assertEquals("持续缓冲超时",state.timeout("持续缓冲超时",true,true));
    }

    @Test public void progressiveOrRtspRequiresContinuousUnseekableMediaAndActualOutput(){
        LiveEngine.LiveEnd state=new LiveEngine.LiveEnd();
        state.observe(window(C.TIME_UNSET,false,false,false),0);
        assertEquals(LiveEngine.FINISHED,state.ended(false,true));
        assertEquals(LiveEngine.FINISHED,state.ended(true,false));
        assertEquals(LiveEngine.LIVE_INTERRUPTED,state.ended(true,true));
        assertEquals(LiveEngine.LIVE_INTERRUPTED,state.timeout("持续缓冲超时",true,true));
        assertEquals("开播超时",state.timeout("开播超时",false,true));
        state.observe(window(C.TIME_UNSET,true,false,false),0);
        assertEquals(LiveEngine.FINISHED,state.ended(true,true));
        state.observe(window(MINUTE,true,false,false),0);
        assertEquals(LiveEngine.FINISHED,state.ended(true,true));
    }

    @Test public void recoverableIoAfterRealOutputUsesTheLiveSignalOnly(){
        LiveEngine.LiveEnd live=live();
        for(PlaybackException e:new PlaybackException[]{
                error(PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED,null),
                error(PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT,null),
                error(PlaybackException.ERROR_CODE_IO_UNSPECIFIED,new IOException(new SocketTimeoutException())),
                error(PlaybackException.ERROR_CODE_IO_UNSPECIFIED,new EOFException()),
                error(PlaybackException.ERROR_CODE_BEHIND_LIVE_WINDOW,null),
                http(408),http(500),http(502),http(503),http(504)}){
            assertEquals(LiveEngine.LIVE_INTERRUPTED,live.error(e,true,false));
            assertNotEquals(LiveEngine.LIVE_INTERRUPTED,live.error(e,false,false));
        }
    }

    @Test public void deniedInvalidAndThrottledRequestsHaveTerminalReasonsEvenOnReconnect(){
        LiveEngine.LiveEnd live=live();
        for(boolean played:new boolean[]{true,false}){
            for(int status:new int[]{401,403,407,451})
                assertEquals(LiveEngine.ACCESS_DENIED,live.error(http(status),played,false));
            for(int status:new int[]{400,404,405,410,416})
                assertEquals(LiveEngine.INVALID_SOURCE,live.error(http(status),played,false));
            for(PlaybackException e:new PlaybackException[]{
                    error(PlaybackException.ERROR_CODE_IO_NO_PERMISSION,null),
                    error(PlaybackException.ERROR_CODE_AUTHENTICATION_EXPIRED,null),
                    error(PlaybackException.ERROR_CODE_IO_UNSPECIFIED,new SecurityException()),
                    error(PlaybackException.ERROR_CODE_IO_UNSPECIFIED,new MalformedURLException()),
                    error(PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED,new SSLHandshakeException("private")),
                    http(429)}){
                String reason=live.error(e,played,false);
                assertNotEquals("线路无法连接，请稍后重试",reason);
                assertNotEquals(LiveEngine.LIVE_INTERRUPTED,reason);
                assertFalse(reason.contains("private"));
            }
        }
    }

    @Test public void nestedTimeoutNeverReclassifiesDrmDecoderAudioOrParserErrors(){
        LiveEngine.LiveEnd live=live();
        for(int code:new int[]{PlaybackException.ERROR_CODE_DRM_LICENSE_ACQUISITION_FAILED,
                PlaybackException.ERROR_CODE_DECODING_FAILED, PlaybackException.ERROR_CODE_AUDIO_TRACK_WRITE_FAILED,
                PlaybackException.ERROR_CODE_PARSING_MANIFEST_MALFORMED}){
            PlaybackException failure=error(code,new SocketTimeoutException());
            assertEquals(VsTvPlayback.error(failure),live.error(failure,true,true));
        }
    }

    @Test public void prematureHttpEndDiffersFromNaturalEndOfUnknownLength()throws Exception{
        byte[] target=new byte[8];
        InputStream empty=new ByteArrayInputStream(new byte[0]);
        assertEquals(C.RESULT_END_OF_INPUT,LiveEngine.readMedia(empty,target,0,8,C.LENGTH_UNSET));
        assertThrows(EOFException.class,()->LiveEngine.readMedia(empty,target,0,8,3));
        InputStream broken=new InputStream(){
            @Override public int read()throws IOException{throw new ProtocolException("chunk ended early");}
        };
        EOFException shortRead=assertThrows(EOFException.class,
                ()->LiveEngine.readMedia(broken,target,0,8,C.LENGTH_UNSET));
        assertEquals(LiveEngine.LIVE_INTERRUPTED,live().error(
                error(PlaybackException.ERROR_CODE_IO_UNSPECIFIED,shortRead),true,false));
    }
}
