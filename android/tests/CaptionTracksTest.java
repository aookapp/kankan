package app.kankantv.player;

import android.content.Context;
import androidx.media3.common.C;
import androidx.media3.common.Format;
import androidx.media3.common.MimeTypes;
import androidx.media3.common.TrackGroup;
import androidx.media3.common.TrackSelectionOverride;
import androidx.media3.common.TrackSelectionParameters;
import androidx.media3.common.Tracks;
import androidx.media3.exoplayer.ExoPlayer;
import java.lang.reflect.Proxy;
import java.util.Arrays;
import java.util.Collections;
import java.util.Map;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk={23,27,35},manifest=Config.NONE)
public class CaptionTracksTest {
    private Context app;
    private static final String SOURCE="source-a";
    private static final String OTHER="source-b";
    @Before public void setup(){app=RuntimeEnvironment.getApplication();}

    private static Format text(String id,String language){
        return new Format.Builder().setId(id).setLanguage(language).setSampleMimeType(MimeTypes.TEXT_VTT).build();
    }
    private static Tracks.Group group(String id,int selected,Format... formats){
        int[] status=new int[formats.length];Arrays.fill(status,C.FORMAT_HANDLED);
        boolean[] active=new boolean[formats.length];
        if(selected>=0)active[selected]=true;
        return new Tracks.Group(new TrackGroup(id,formats),false,status,active);
    }
    private static Tracks.Group language(String tag,int flags){
        return group(tag,-1,text(tag,tag).buildUpon().setSelectionFlags(flags).build());
    }
    private static Tracks tracks(Tracks.Group... groups){return new Tracks(Arrays.asList(groups));}
    private CaptionTracks read(Tracks tracks){return CaptionTracks.read(app,SOURCE,tracks);}

    // Exercise a synchronous onTracksChanged re-entry. Any API that could retune,
    // pause, replace the surface, or change another renderer fails this test.
    private static final class Engine {
        Tracks tracks=Tracks.EMPTY;
        TrackSelectionParameters params=TrackSelectionParameters.DEFAULT;
        int changes;
        CaptionTracks selection;
        final ExoPlayer player=(ExoPlayer)Proxy.newProxyInstance(ExoPlayer.class.getClassLoader(),
                new Class<?>[]{ExoPlayer.class},(proxy,method,args)->{
                    switch(method.getName()){
                        case "getCurrentTracks":return tracks;
                        case "getTrackSelectionParameters":return params;
                        case "setTrackSelectionParameters":
                            params=(TrackSelectionParameters)args[0];
                            if(++changes>10)throw new AssertionError("Recursive caption change");
                            selection.apply((ExoPlayer)proxy);
                            return null;
                        default:throw new AssertionError(method.getName());
                    }
                });
        void set(CaptionTracks snapshot){selection=snapshot;selection.apply(player);}
        void picked(Tracks.Group group,int index){
            TrackSelectionOverride selected=params.overrides.get(group.getMediaTrackGroup());
            assertNotNull(selected);
            assertEquals(Collections.singletonList(index),selected.trackIndices);
            assertFalse(params.disabledTrackTypes.contains(C.TRACK_TYPE_TEXT));
        }
    }

    @Test public void emptyAndUnsupportedTracksAreNotAdvertised(){
        assertEquals(CaptionTracks.EMPTY,read(null));
        Tracks.Group rejected=new Tracks.Group(new TrackGroup(text("bad","zh")),false,
                new int[]{C.FORMAT_EXCEEDS_CAPABILITIES},new boolean[]{true});
        Tracks.Group audio=group("audio",0,new Format.Builder().setSampleMimeType(MimeTypes.AUDIO_AAC).build());
        CaptionTracks none=read(tracks(audio,rejected));
        assertEquals(CaptionTracks.EMPTY,none);assertFalse(none.available());
        assertTrue(none.accepts(CaptionTracks.AUTO));assertTrue(none.accepts(CaptionTracks.OFF));
        assertFalse(none.accepts(null));assertFalse(none.accepts(""));
        assertEquals("",none.activeLabel);
    }

    @Test public void supportedTextAndBitmapTracksRetainTheirRealGroupIndex(){
        Tracks.Group mixed=new Tracks.Group(new TrackGroup("mixed",text("bad","en"),text("good","en")),
                false,new int[]{C.FORMAT_UNSUPPORTED_SUBTYPE,C.FORMAT_HANDLED},new boolean[]{false,true});
        Tracks.Group pgs=group("picture",-1,text("pic","zh-Hant").buildUpon()
                .setSampleMimeType(MimeTypes.APPLICATION_PGS).build());
        Tracks.Group dvb=group("bitmap",-1,text("dvb","ja").buildUpon()
                .setSampleMimeType(MimeTypes.APPLICATION_DVBSUBS).build());
        Engine e=new Engine();e.tracks=tracks(mixed,pgs,dvb);
        CaptionTracks choices=read(e.tracks);
        assertTrue(choices.available());assertEquals(3,choices.options.size());
        assertEquals(choices.options.get(0).label,choices.activeLabel);
        assertEquals("繁体中文",choices.options.get(1).label);
        e.set(choices.withSelection(choices.options.get(0).id));e.picked(mixed,1);
        e.set(choices.withSelection(choices.options.get(2).id));e.picked(dvb,0);
        e.set(choices.withSelection(CaptionTracks.AUTO));e.picked(pgs,0);
    }

    @Test public void autoPrefersSimplifiedThenChineseThenTraditionalThenFlaggedThenFirst(){
        Tracks.Group first=language("ja",0),other=language("fr",0);
        Tracks.Group standard=language("en",C.SELECTION_FLAG_DEFAULT);
        Tracks.Group forced=language("de",C.SELECTION_FLAG_FORCED);
        Tracks.Group traditional=language("zh-TW",0),generic=language("zh",0),simple=language("zh-CN",0);
        Engine e=new Engine();
        for(Tracks.Group expected:new Tracks.Group[]{simple,generic,traditional,standard,forced,first}){
            if(expected==simple)e.tracks=tracks(first,standard,traditional,generic,simple);
            if(expected==generic)e.tracks=tracks(first,standard,traditional,generic);
            if(expected==traditional)e.tracks=tracks(first,standard,traditional);
            if(expected==standard)e.tracks=tracks(first,standard);
            if(expected==forced)e.tracks=tracks(first,forced);
            if(expected==first)e.tracks=tracks(first,other);
            CaptionTracks snapshot=read(e.tracks);
            assertEquals(CaptionTracks.AUTO,snapshot.selected);assertEquals("",snapshot.activeLabel);
            e.set(snapshot);e.picked(expected,0);
        }
        assertEquals(6,e.changes);
    }

    @Test public void chineseScriptAndNeutralLanguageLabelsAreLocalized(){
        for(String tag:new String[]{"zh-Hans","zh-Hans-TW","zh-SG","zh-CN"})
            assertEquals(tag,"简体中文",read(tracks(language(tag,0))).options.get(0).label);
        for(String tag:new String[]{"zh-Hant","zh-Hant-CN","zh-HK","zh-MO","zh-TW"})
            assertEquals(tag,"繁体中文",read(tracks(language(tag,0))).options.get(0).label);
        Format unknown=text("s","und").buildUpon().setLabel("简体中文").build();
        assertEquals("简体中文",read(tracks(group("g",0,unknown))).activeLabel);
        assertEquals("中文",read(tracks(language("zh",0))).options.get(0).label);
    }

    @Test public void movingAnIdenticallyNamedTrackDoesNotChangeTheSavedChoice(){
        Format first=text("first","en"),second=text("second","en");
        Tracks.Group group=group("sub",-1,first,second);
        Tracks.Group chinese=language("zh-Hans",0);
        CaptionTracks initial=read(tracks(group,chinese));
        String id=initial.options.get(1).id;
        assertNotEquals(initial.options.get(0).id,id);
        assertNotEquals(initial.options.get(0).label,initial.options.get(1).label);
        CaptionTracks.choose(app,SOURCE,id);
        Tracks.Group moved=group("sub",0,second,first);
        Engine e=new Engine();e.tracks=tracks(chinese,moved);
        CaptionTracks current=read(e.tracks);
        assertEquals(id,current.selected);assertEquals(id,current.options.get(1).id);
        assertEquals(current.options.get(1).label,current.activeLabel);
        e.set(initial.withSelection(id));e.picked(moved,0);
        e.set(current);assertEquals(1,e.changes);
    }

    @Test public void temporaryAbsenceDoesNotOverwriteChoiceOrAffectAnotherSource(){
        Tracks.Group english=language("en",0),chinese=language("zh",0);
        String englishId=read(tracks(english)).options.get(0).id;
        CaptionTracks.choose(app,SOURCE,englishId);
        assertEquals(CaptionTracks.AUTO,CaptionTracks.read(app,OTHER,tracks(english)).selected);
        Engine e=new Engine();e.tracks=tracks(english,chinese);
        e.set(read(e.tracks));e.picked(english,0);
        e.tracks=tracks(chinese);
        assertEquals(CaptionTracks.AUTO,read(e.tracks).selected);
        e.set(read(e.tracks));e.picked(chinese,0);
        e.tracks=Tracks.EMPTY;e.set(read(e.tracks));assertTrue(e.params.overrides.isEmpty());
        e.tracks=tracks(chinese,english);
        assertEquals(englishId,read(e.tracks).selected);
        e.set(read(e.tracks));e.picked(english,0);
        CaptionTracks.choose(app,SOURCE,CaptionTracks.AUTO);
        assertEquals(CaptionTracks.AUTO,read(e.tracks).selected);
        e.set(read(e.tracks));e.picked(chinese,0);
    }

    @Test public void offClearsOnlyTextAndReenablesImmediatelyWithoutCallbackLoops(){
        Tracks.Group en=language("en",0),zh=language("zh-Hans",0);
        Tracks.Group audio=group("audio",0,new Format.Builder().setSampleMimeType(MimeTypes.AUDIO_AAC).build());
        Tracks.Group video=group("video",0,new Format.Builder().setSampleMimeType(MimeTypes.VIDEO_H264).build());
        Engine e=new Engine();e.tracks=tracks(audio,video,en,zh);
        TrackSelectionParameters original=e.params.buildUpon()
            .addOverride(new TrackSelectionOverride(video.getMediaTrackGroup(),0))
            .addOverride(new TrackSelectionOverride(audio.getMediaTrackGroup(),0))
            .setTrackTypeDisabled(C.TRACK_TYPE_METADATA,true)
            .setPreferredAudioLanguage("ja").setPreferredTextLanguage("en").setMaxAudioBitrate(96000).build();
        e.params=original.buildUpon().addOverride(new TrackSelectionOverride(en.getMediaTrackGroup(),0))
                .addOverride(new TrackSelectionOverride(zh.getMediaTrackGroup(),0)).build();
        CaptionTracks current=read(e.tracks);
        CaptionTracks off=current.withSelection(CaptionTracks.OFF);
        e.set(off);e.set(off);
        assertEquals(1,e.changes);
        assertEquals(original.buildUpon().setTrackTypeDisabled(C.TRACK_TYPE_TEXT,true).build(),e.params);
        e.set(off.withSelection(CaptionTracks.AUTO));e.set(current);
        assertEquals(2,e.changes);e.picked(zh,0);
        assertEquals(original,e.params.buildUpon().clearOverridesOfType(C.TRACK_TYPE_TEXT).build());
    }

    @Test public void selectionSnapshotIsImmutableAndReflectsOnlyRealActiveTracks(){
        Tracks.Group selected=group("x",0,text("x","zh")),idle=group("x",-1,text("x","zh"));
        CaptionTracks visible=read(tracks(selected)),again=read(tracks(selected));
        assertEquals(visible,again);assertEquals(visible.hashCode(),again.hashCode());
        assertNotEquals(visible,read(tracks(idle)));
        assertThrows(UnsupportedOperationException.class,()->visible.options.clear());
        assertSame(visible,visible.withSelection("not-a-track"));
        assertSame(visible,visible.withSelection(null));
        CaptionTracks off=visible.withSelection(CaptionTracks.OFF);
        assertEquals("",off.activeLabel);assertEquals(visible.options,off.options);
        assertEquals("中文",visible.activeLabel);
        String id=visible.options.get(0).id;
        assertTrue(off.accepts(id));assertEquals(id,off.withSelection(id).selected);
        assertEquals("",off.withSelection(id).activeLabel);
        CaptionTracks.choose(app,SOURCE,CaptionTracks.OFF);
        assertEquals(CaptionTracks.OFF,read(Tracks.EMPTY).selected);
        assertEquals("",read(tracks(selected)).activeLabel);
    }

    @Test public void noManifestStringsOrSourceUrlsAreWrittenOrDisplayed(){
        String privateText="https://example.org/secret-token?credential=hidden";
        Tracks tracks=tracks(group(privateText,0,text(privateText,"und").buildUpon().setLabel(privateText).build()));
        Map<String,?> before=Node.prefs(app).getAll();
        CaptionTracks current=CaptionTracks.read(app,privateText,tracks);
        CaptionTracks.Option option=current.options.get(0);
        assertTrue(option.id.matches("[0-9a-f]{64}"));assertEquals("字幕",option.label);
        assertEquals("字幕",current.activeLabel);
        CaptionTracks.choose(app,privateText,option.id);
        String entries=Node.prefs(app).getAll().toString();
        assertFalse(entries.contains("example.org"));assertFalse(entries.contains("secret-token"));
        assertEquals(option.id,CaptionTracks.read(app,privateText,tracks).selected);
        CaptionTracks.choose(app,privateText,privateText);
        assertEquals(option.id,CaptionTracks.read(app,privateText,tracks).selected);
        CaptionTracks.choose(app,privateText,CaptionTracks.AUTO);
        assertEquals(before,Node.prefs(app).getAll());
    }
}
