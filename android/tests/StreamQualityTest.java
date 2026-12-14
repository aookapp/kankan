package app.kankantv.player;

import android.content.Context;
import androidx.media3.common.C;
import androidx.media3.common.Format;
import androidx.media3.common.TrackGroup;
import androidx.media3.common.TrackSelectionOverride;
import androidx.media3.common.TrackSelectionParameters;
import androidx.media3.common.Tracks;
import androidx.media3.exoplayer.ExoPlayer;
import java.lang.reflect.Proxy;
import java.util.Arrays;
import java.util.Collections;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk={23,27,35},manifest=Config.NONE)
public class StreamQualityTest {
    private static Format video(int width,int height,int bits){
        return new Format.Builder().setSampleMimeType("video/avc").setWidth(width)
                .setHeight(height).setAverageBitrate(bits).build();
    }
    private static Tracks.Group group(String id,boolean adaptive,Format... formats){
        int[] support=new int[formats.length];
        Arrays.fill(support,C.FORMAT_HANDLED);
        return new Tracks.Group(new TrackGroup(id,formats),adaptive,support,new boolean[formats.length]);
    }
    private static Tracks tracks(Tracks.Group... groups){return new Tracks(Arrays.asList(groups));}

    // Only three calls are permitted. In particular, quality changes must not
    // restart playback, clear a surface, or touch the audio/subtitle selectors.
    private static final class Engine {
        Tracks tracks=Tracks.EMPTY;
        TrackSelectionParameters params=TrackSelectionParameters.DEFAULT;
        int changes;
        StreamQuality callback;
        final ExoPlayer player=(ExoPlayer)Proxy.newProxyInstance(ExoPlayer.class.getClassLoader(),
                new Class<?>[]{ExoPlayer.class},(proxy,method,args)->{
                    switch(method.getName()){
                        case "getCurrentTracks":return tracks;
                        case "getTrackSelectionParameters":return params;
                        case "setTrackSelectionParameters":
                            params=(TrackSelectionParameters)args[0];
                            if(++changes>10)throw new AssertionError("selector callback loop");
                            if(callback!=null)callback.apply((ExoPlayer)proxy);
                            return null;
                        default: throw new AssertionError(method.getName());
                    }
                });
    }

    @Test public void defaultsAndPreferences(){
        Context app=RuntimeEnvironment.getApplication();
        assertEquals(StreamQuality.AUTO,StreamQuality.get(app));
        for(StreamQuality q:StreamQuality.values()){
            StreamQuality.set(app,q);
            assertEquals(q,StreamQuality.get(app));
        }
        Node.prefs(app).edit().putString("streamQuality","retired-setting").apply();
        assertEquals(StreamQuality.AUTO,StreamQuality.get(app));
    }

    @Test public void requiresDistinctDecodableVideoRenditions(){
        Format low=video(640,360,600_000), high=video(1920,1080,4_000_000);
        Tracks.Group partial=new Tracks.Group(new TrackGroup(low,high),true,
                new int[]{C.FORMAT_HANDLED,C.FORMAT_EXCEEDS_CAPABILITIES},new boolean[]{true,false});
        Tracks.Group trick=group("trick",false,high.buildUpon().setRoleFlags(C.ROLE_FLAG_TRICK_PLAY).build());
        Tracks.Group audio=group("a",false,new Format.Builder().setSampleMimeType("audio/mp4a-latm")
                .setAverageBitrate(128_000).build());
        assertFalse(StreamQuality.available(null));
        assertFalse(StreamQuality.available(Tracks.EMPTY));
        assertFalse(StreamQuality.available(tracks(partial,trick,audio)));
        assertFalse(StreamQuality.available(tracks(group("v",true,low,low.buildUpon().setId("same").build()))));
        assertFalse(StreamQuality.available(tracks(group("v",true,low,video(-1,-1,-1)))));
        assertTrue(StreamQuality.available(tracks(group("v",true,low,high))));
        assertTrue(StreamQuality.available(tracks(group("v",true,low,video(640,360,1_000_000)))));
        assertTrue(StreamQuality.available(tracks(group("v",false,low),group("other",false,high))));
    }

    @Test public void originalOnlyOverridesVideoAndAutoRestoresAdaptiveSelection(){
        Engine e=new Engine();
        Format low=video(640,360,600_000), high=video(1920,1080,4_000_000);
        Tracks.Group v=group("v",true,low,high,video(1280,720,5_000_000),video(1920,1080,6_000_000));
        Tracks.Group unsupported=new Tracks.Group(new TrackGroup(video(3840,2160,10_000_000)),false,
                new int[]{C.FORMAT_EXCEEDS_CAPABILITIES},new boolean[1]);
        Tracks.Group audio=group("a",false,new Format.Builder().setSampleMimeType("audio/mp4a-latm").build());
        e.tracks=tracks(audio,v,unsupported);
        e.params=e.params.buildUpon().addOverride(new TrackSelectionOverride(audio.getMediaTrackGroup(),0))
                .setPreferredAudioLanguage("zh").setPreferredTextLanguage("en").setMaxAudioBitrate(128000).build();
        TrackSelectionParameters original=e.params;
        e.callback=StreamQuality.ORIGINAL;
        e.callback.apply(e.player);
        e.callback.apply(e.player);
        assertEquals(1,e.changes);
        assertEquals(Collections.singletonList(3),e.params.overrides.get(v.getMediaTrackGroup()).trackIndices);
        assertEquals(original,e.params.buildUpon().clearOverridesOfType(C.TRACK_TYPE_VIDEO).build());
        e.callback=StreamQuality.AUTO;
        e.callback.apply(e.player);
        assertEquals(2,e.changes);
        assertEquals(original,e.params);
    }

    @Test public void economyAllowsAdaptive720AndLowerAndNeverDisablesTheOnlyStream(){
        Engine e=new Engine();
        Tracks.Group v=group("v",true,video(1280,720,2_000_000),video(1920,1080,4_000_000),
                video(640,360,500_000),video(-1,-1,3_000_000));
        e.tracks=tracks(v);
        StreamQuality.ECONOMY.apply(e.player);
        assertEquals(Arrays.asList(0,2),e.params.overrides.get(v.getMediaTrackGroup()).trackIndices);
        assertTrue(e.params.disabledTrackTypes.isEmpty());
        e.tracks=tracks(group("only",false,video(1920,1080,4_000_000)));
        StreamQuality.ECONOMY.apply(e.player);
        assertEquals(TrackSelectionParameters.DEFAULT,e.params);
        e.tracks=tracks(group("above",true,video(1920,1080,4_000_000),video(3840,2160,10_000_000)));
        StreamQuality.ECONOMY.apply(e.player);
        assertEquals(2,e.changes);
        StreamQuality.ORIGINAL.apply(e.player);
        assertEquals(3,e.changes);
        e.tracks=Tracks.EMPTY;
        StreamQuality.ORIGINAL.apply(e.player);
        assertEquals(TrackSelectionParameters.DEFAULT,e.params);
    }

    @Test public void changesBetweenRenditionGroupsReplaceAnExistingOverride(){
        Engine e=new Engine();
        Tracks.Group first=group("first",true,video(640,360,400_000),video(1920,1080,5_000_000));
        Tracks.Group second=group("second",false,video(720,1280,2_000_000),video(480,854,900_000),
                video(1080,1920,5_000_000));
        e.tracks=tracks(first);
        StreamQuality.ORIGINAL.apply(e.player);
        e.tracks=tracks(second);
        StreamQuality.ECONOMY.apply(e.player);
        assertFalse(e.params.overrides.containsKey(first.getMediaTrackGroup()));
        assertEquals(Collections.singletonList(0),e.params.overrides.get(second.getMediaTrackGroup()).trackIndices);
        assertEquals(2,e.changes);
        e.tracks=tracks(group("low",true,video(640,360,600_000),video(1280,720,2_000_000)));
        StreamQuality.ECONOMY.apply(e.player);
        assertEquals(TrackSelectionParameters.DEFAULT,e.params);
    }

    @Test public void reportsOnlyAdvertisedVideoFields(){
        assertEquals("",StreamQuality.describe(null));
        assertEquals("",StreamQuality.describe(video(-1,-1,-1)));
        assertEquals("",StreamQuality.describe(new Format.Builder().setSampleMimeType("audio/aac")
                .setAverageBitrate(96_000).build()));
        assertEquals("1920×1080 · 29.97 fps · 标称 4.5 Mbps",StreamQuality.describe(
                video(1920,1080,4_500_000).buildUpon().setFrameRate(29.97f).setPeakBitrate(6_000_000).build()));
        assertEquals("25 fps · 峰值 700 kbps",StreamQuality.describe(
                video(-1,-1,-1).buildUpon().setFrameRate(25).setPeakBitrate(700_000).build()));
    }
}
