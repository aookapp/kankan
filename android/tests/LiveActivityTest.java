package app.kankantv.player;

import android.content.*;
import android.os.Looper;
import android.view.*;
import java.util.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Paths;
import org.junit.*;
import org.junit.runner.RunWith;
import org.robolectric.*;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.Config;
import static org.junit.Assert.*;
import static org.robolectric.Shadows.shadowOf;

@RunWith(RobolectricTestRunner.class)
@Config(sdk={30,35})
public class LiveActivityTest {
    public static class Harness extends LiveActivity {
        List<String> plays=new ArrayList<>();
        int releases;
        LiveEngine.Listener events;
        @Override boolean autoOpen(){return false;}
        @Override boolean networkAvailable(){return true;}
        @Override LiveSession createEngine(LiveEngine.Listener e){
            events=e;
            return new LiveSession(){
                public void play(String url){plays.add(url);e.onPlaying();}
                public void pause(){}
                public void resume(){e.onPlaying();}
                public void release(){releases++;}
            };
        }
    }
    public static class AutoHarness extends Harness {
        @Override boolean autoOpen(){return true;}
    }

    @Test public void coldLaunchReturnsToLastStationInFullscreen() throws Exception {
        inputs();
        ActivityController<AutoHarness> controller=Robolectric.buildActivity(AutoHarness.class).setup();
        AutoHarness a=controller.get();
        assertTrue(a.fullscreen);assertEquals("One",a.channel.name);
        assertTrue(a.rendering);assertEquals(1,a.plays.size());
        a.quickMenu();
        android.app.Dialog sheet=org.robolectric.shadows.ShadowDialog.getLatestDialog();
        assertTrue(sheet.isShowing());
        a.step(1);assertEquals("Two",a.channel.name);
        controller.pause().stop();
        assertNull(a.session);assertFalse(Node.watching);
        assertFalse(sheet.isShowing());
        controller.restart().start().resume().visible();
        assertTrue(a.fullscreen);assertEquals("Two",a.channel.name);
        assertEquals(3,a.plays.size());
        a.onNewIntent(new Intent(Intent.ACTION_MAIN));
        assertEquals(3,a.plays.size());
        a.events.onFailure(LiveEngine.NETWORK_CHANGED);
        shadowOf(Looper.getMainLooper()).idle();
        assertNull(a.session);
        shadowOf(Looper.getMainLooper()).idleFor(3100,java.util.concurrent.TimeUnit.MILLISECONDS);
        assertEquals(4,a.plays.size());
        assertTrue(a.rendering);
        controller.pause().stop().destroy();
        ActivityController<AutoHarness> second=Robolectric.buildActivity(AutoHarness.class).setup();
        assertEquals("Two",second.get().channel.name);
        assertTrue(second.get().fullscreen);
        second.pause().stop().destroy();
    }

    @Test public void preferredModeAndScanYield() throws Exception {
        inputs();
        Context ctx=RuntimeEnvironment.getApplication();
        ChannelGuide.toggleFavorite(ctx,ChannelGuide.load(ctx).get(1).id);
        Node.prefs(ctx).edit().putBoolean("simple",true).commit();
        Node.busy=true;
        ActivityController<AutoHarness> controller=Robolectric.buildActivity(AutoHarness.class).setup();
        AutoHarness a=controller.get();
        assertTrue(Node.watching);assertTrue(a.rendering);assertEquals("Two",a.channel.name);
        assertEquals(1,a.shown.size());assertTrue(a.fullscreen);
        assertFalse(Node.prefs(ctx).getBoolean("communityAuto",false));
        controller.pause().stop().destroy();
    }

    @Before public void reset(){Node.watching=false; Node.busy=false;}
    @After public void finish(){Node.watching=false;}
    static void inputs() throws Exception {
        Context context=RuntimeEnvironment.getApplication();
        String m="#EXTM3U\n#EXTINF:-1 group-title=\"Local\",One\nhttps://example.org/1.m3u8\n"+
            "#EXTINF:-1 group-title=\"Local\",One\nhttps://example.org/2.ts\n"+
            "#EXTINF:-1 group-title=\"Sport\",Two\nhttps://example.org/sport\n";
        Node.save(context,m.getBytes(StandardCharsets.UTF_8),true);
    }
    @Test public void offlineLaunchNeedsNoLocationAndOffersDetector(){
        ActivityController<LiveActivity> controller=Robolectric.buildActivity(LiveActivity.class).setup();
        LiveActivity a=controller.get();
        assertFalse(a.all.isEmpty());
        assertNull(a.session);
        assertTrue(a.fullscreen);
        assertFalse(Node.watching);
        assertFalse(Node.busy);
        a.openDetector();
        assertEquals(MainActivity.class.getName(),shadowOf(a).getNextStartedActivity().getComponent().getClassName());
        controller.pause().stop().destroy();
    }
    @Test public void selectionPauseFailoverAndStop() throws Exception{
        inputs();
        ActivityController<Harness> controller=Robolectric.buildActivity(Harness.class).setup();
        Harness a=controller.get();
        assertEquals(2,a.shown.size());
        a.list.performItemClick(null,0,0);
        assertTrue(Node.watching);
        assertEquals(1,a.plays.size());
        assertEquals("One",a.channel.name);
        a.togglePlay();assertTrue(a.paused);
        a.togglePlay();assertFalse(a.paused);
        LiveEngine.Listener first=a.events;
        first.onFailure("unavailable");shadowOf(Looper.getMainLooper()).idle();
        assertEquals(2,a.plays.size());assertEquals(1,a.line);
        first.onFailure("late");shadowOf(Looper.getMainLooper()).idle();
        assertEquals(2,a.plays.size());
        a.events.onFailure("failed");shadowOf(Looper.getMainLooper()).idle();
        assertTrue(a.failed);assertNull(a.session);
        assertEquals(2,a.releases);
        a.step(1);assertEquals("Two",a.channel.name);
        controller.pause().stop();assertFalse(Node.watching);assertNull(a.session);
        controller.destroy();
    }
    @Test @Config(qualifiers="w960dp-h540dp-land-television-mdpi")
    public void remoteChangesLineChannelAndExitsFullscreen() throws Exception{
        inputs();
        ActivityController<Harness> controller=Robolectric.buildActivity(Harness.class).setup();
        Harness a=controller.get();
        assertTrue(a.tv);
        a.choose(a.shown.get(0));a.setFull(true);
        assertTrue(a.fullscreen);
        a.setOverlay(false);
        a.dispatchKeyEvent(new KeyEvent(0,KeyEvent.KEYCODE_DPAD_RIGHT));
        assertEquals(1,a.line);
        a.setOverlay(false);
        a.dispatchKeyEvent(new KeyEvent(0,KeyEvent.KEYCODE_DPAD_DOWN));
        assertEquals("Two",a.channel.name);
        a.onBackPressed();assertFalse(a.fullscreen);
        a.favorite();a.saved.performClick();assertEquals(1,a.shown.size());
        controller.pause().stop().destroy();
    }
    @Test public void networkChangeDoesNotContactAlternates() throws Exception{
        inputs();
        ActivityController<Harness> controller=Robolectric.buildActivity(Harness.class).setup();
        Harness a=controller.get();
        a.choose(a.shown.get(0));a.events.onFailure(LiveEngine.NETWORK_CHANGED);
        shadowOf(Looper.getMainLooper()).idle();
        assertEquals(1,a.plays.size());assertFalse(Node.watching);
        controller.pause().stop().destroy();
    }
    @Test public void importPreservesUserListAndNeverRunsScripts() throws Exception{
        inputs();
        String raw="#EXTM3U\n#EXTINF:-1,one\njavascript://https://example.org/a\n"+
             "#EXTINF:-1,two\nwebview://https://example.org/b\n#EXTINF:-1,three\nhttps://example.org/c\n";
        assertEquals(1,PublicFeeds.parse(raw,true).size());
        List<Catalog.Entry> direct=PublicFeeds.parse(raw,false);
        assertEquals(1,direct.size());assertEquals("three",direct.get(0).name);
        Context c=RuntimeEnvironment.getApplication();
        Lists.saveExtra(c,PublicFeeds.subset(direct,Collections.singleton("")));
        assertEquals("extra",Node.profile(c));assertEquals(1,Node.load(c).size());
        assertEquals(3,Lists.local(c).size());
        String media="https://example.org/live?one=1&two=2";
        Intent i=LiveActivity.myTvIntent(false,media,"地方 + 台");
        assertEquals("com.github.mytv.android",i.getPackage());
        assertEquals(media,i.getData().getQueryParameter("url"));
        assertEquals("地方 + 台",i.getData().getQueryParameter("title"));
    }
    @Test public void optionalRealFeedSnapshots() throws Exception{
        String dir=System.getenv("KANKAN_MYTV_FIXTURES");
        org.junit.Assume.assumeTrue(dir!=null);
        for(String file:new String[]{"4.data","6.data","China-TV-Live-M3U8-iptv.m3u"}){
            List<Catalog.Entry> rows=PublicFeeds.parse(new String(Files.readAllBytes(Paths.get(dir,file)),
                    StandardCharsets.UTF_8),file.equals("6.data"));
            System.out.println(file+" usable URL format: "+rows.size());
            assertFalse(rows.isEmpty());
            for(Catalog.Entry e:rows)assertTrue(e.url.startsWith("http"));
        }
    }

    @Test public void numberKeysAndPlayerLibrary() throws Exception {
        inputs();
        ActivityController<Harness> controller=Robolectric.buildActivity(Harness.class).setup();
        Harness a=controller.get();
        a.dispatchKeyEvent(new KeyEvent(KeyEvent.ACTION_DOWN,KeyEvent.KEYCODE_2));
        assertEquals("2",a.number);
        a.dispatchKeyEvent(new KeyEvent(KeyEvent.ACTION_UP,KeyEvent.KEYCODE_ENTER));
        assertEquals("Two",a.channel.name);
        assertEquals(3000,VsTvPlayback.confirmDelay(1));
        assertEquals(0,VsTvPlayback.confirmDelay(4));
        a.release();
        Context app=RuntimeEnvironment.getApplication();
        androidx.media3.exoplayer.ExoPlayer p=VsTvPlayback.builder(app).build();
        try {
            String manifest="#EXTM3U\n#EXT-X-TARGETDURATION:4\n#EXTINF:4,\na.ts\n#EXT-X-ENDLIST\n";
            byte[] data=manifest.getBytes(StandardCharsets.UTF_8);
            androidx.media3.exoplayer.hls.playlist.HlsPlaylist parsed=
                new androidx.media3.exoplayer.hls.playlist.HlsPlaylistParser().parse(
                  android.net.Uri.parse("https://example.org/test.m3u8"),new java.io.ByteArrayInputStream(data));
            assertTrue(parsed instanceof androidx.media3.exoplayer.hls.playlist.HlsMediaPlaylist);
            p.setMediaSource(new androidx.media3.exoplayer.hls.HlsMediaSource.Factory(
                ()->new androidx.media3.datasource.ByteArrayDataSource(data))
                .createMediaSource(androidx.media3.common.MediaItem.fromUri("https://example.org/test.m3u8")));
            assertNotNull(p.getCurrentMediaItem());
            assertNotNull(app.getString(androidx.media3.exoplayer.R.string.exo_download_completed));
            assertTrue(new String(Node.read(app.getAssets().open("LICENSE-VSTV.txt")),
                    StandardCharsets.UTF_8).contains("vesaaa"));
            assertTrue(new String(Node.read(app.getAssets().open("LICENSE-2.0.txt")),
                    StandardCharsets.UTF_8).contains("Apache License"));
        } finally {
            p.release();controller.pause().stop().destroy();
        }
    }
}
