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
        int releases, systemBacks;
        @Override void leaveTelevision(){systemBacks++;super.leaveTelevision();}
        LiveEngine.Listener events;
        @Override boolean autoOpen(){return false;}
        @Override boolean networkAvailable(){return true;}
        @Override void regionTask(Runnable task){throw new AssertionError("Unexpected regional request");}
        @Override android.app.Dialog createPanel(int page){
            android.app.Dialog dialog=new android.app.Dialog(this);
            dialog.show();
            return dialog;
        }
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
        assertNull(a.chooser);assertEquals("One",a.channel.name);
        assertTrue(a.rendering);assertEquals(1,a.plays.size());
        a.quickMenu();
        android.app.Dialog sheet=org.robolectric.shadows.ShadowDialog.getLatestDialog();
        assertTrue(sheet.isShowing());
        a.step(1);assertEquals("Two",a.channel.name);
        controller.pause().stop();
        assertNull(a.session);assertFalse(Node.watching);
        assertFalse(sheet.isShowing());
        controller.restart().start().resume().visible();
        assertNull(a.chooser);assertEquals("Two",a.channel.name);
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
        assertNull(second.get().chooser);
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
        assertEquals(1,a.shown.size());assertNull(a.chooser);
        assertFalse(Node.prefs(ctx).getBoolean("communityAuto",false));
        controller.pause().stop().destroy();
    }

    @Before public void reset(){
        Node.watching=false;Node.busy=false;
        TestAccess.accept(RuntimeEnvironment.getApplication());
    }
    @After public void finish(){Node.watching=false;Node.busy=false;}
    static void inputs() throws Exception {
        Context context=RuntimeEnvironment.getApplication();
        String m="#EXTM3U\n#EXTINF:-1 group-title=\"Local\",One\nhttps://example.org/1.m3u8\n"+
            "#EXTINF:-1 group-title=\"Local\",One\nhttps://example.org/2.ts\n"+
            "#EXTINF:-1 group-title=\"Sport\",Two\nhttps://example.org/sport\n";
        Node.save(context,m.getBytes(StandardCharsets.UTF_8),true);
    }
    @Test public void offlineLaunchNeedsNoLocationAndOffersDetector(){
        Context app=RuntimeEnvironment.getApplication();
        shadowOf(app.getSystemService(android.net.ConnectivityManager.class)).setActiveNetworkInfo(null);
        assertNull(Node.wifi(app));
        ActivityController<LiveActivity> controller=Robolectric.buildActivity(LiveActivity.class).setup();
        LiveActivity a=controller.get();
        assertFalse(a.all.isEmpty());
        assertNull(a.session);
        assertNull(a.chooser);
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
        a.choose(a.shown.get(0));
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
    public void remoteChangesLineChannelAndOpensSingleMenu() throws Exception{
        inputs();
        ActivityController<Harness> controller=Robolectric.buildActivity(Harness.class).setup();
        Harness a=controller.get();
        assertTrue(a.tv);
        a.choose(a.shown.get(0));
        assertNull(a.chooser);
        a.dispatchKeyEvent(new KeyEvent(0,KeyEvent.KEYCODE_DPAD_RIGHT));
        assertEquals(1,a.line);
        a.dispatchKeyEvent(new KeyEvent(0,KeyEvent.KEYCODE_DPAD_DOWN));
        assertEquals("Two",a.channel.name);
        pressKey(a,KeyEvent.KEYCODE_MENU);
        assertNotNull(a.chooser);assertTrue(a.chooser.isShowing());
        a.dismissPanel();assertEquals(0,a.systemBacks);
        a.favorite(a.channel);a.toggleSimple();assertEquals(2,a.shown.size());
        a.toggleFavoritesOnly();assertEquals(1,a.shown.size());
        a.favorite(a.channel);assertEquals(2,a.shown.size());
        controller.pause().stop().destroy();
    }
    static void pressKey(Harness a,int code){
        a.dispatchKeyEvent(new KeyEvent(KeyEvent.ACTION_DOWN,code));
        a.dispatchKeyEvent(new KeyEvent(KeyEvent.ACTION_UP,code));
    }

    @Test @Config(qualifiers="w960dp-h540dp-land-television-mdpi")
    public void backCancelsDialBeforeHandingTheRootToAndroid() throws Exception {
        inputs();
        ActivityController<AutoHarness> controller=Robolectric.buildActivity(AutoHarness.class).setup();
        AutoHarness a=controller.get();
        try{
            assertTrue(a.tv);
            String initial=a.channel.id;
            int starts=a.plays.size();
            pressKey(a,KeyEvent.KEYCODE_2);
            assertEquals("2",a.number);
            // System navigation can invoke the callback without a physical key event.
            a.onBackPressed();
            assertTrue(a.number.isEmpty());assertEquals(0,a.systemBacks);
            shadowOf(Looper.getMainLooper()).idleFor(4500,java.util.concurrent.TimeUnit.MILLISECONDS);
            assertEquals(initial,a.channel.id);assertEquals(starts,a.plays.size());
            assertNull(a.chooser);assertFalse(a.isFinishing());

            pressKey(a,KeyEvent.KEYCODE_BACK);
            assertEquals("the TV root must hand Back to Android exactly once",1,a.systemBacks);
            assertNull(a.chooser);
            assertEquals(starts,a.plays.size());
        }finally{controller.pause().stop().destroy();}
    }

    @Test @Config(qualifiers="w960dp-h540dp-land-television-mdpi")
    public void homeIsNotAnApplicationShortcutAndStopCancelsPendingWork() throws Exception {
        inputs();
        ActivityController<AutoHarness> controller=Robolectric.buildActivity(AutoHarness.class).setup();
        AutoHarness a=controller.get();
        try{
            assertTrue(a.tv);
            String initial=a.channel.id;
            int starts=a.plays.size();
            // HOME normally belongs to Android. Synthetic dispatch only checks that the
            // player does not remap it. The host lifecycle is provided separately below.
            pressKey(a,KeyEvent.KEYCODE_HOME);
            assertEquals(0,a.systemBacks);assertNull(a.chooser);assertFalse(a.isFinishing());
            assertEquals(initial,a.channel.id);
            pressKey(a,KeyEvent.KEYCODE_2);
            assertEquals("2",a.number);
            LiveEngine.Listener stale=a.events;
            controller.pause().stop();
            assertNull(a.session);assertFalse(Node.watching);
            assertTrue(a.number.isEmpty());
            stale.onFailure(LiveEngine.NETWORK_CHANGED);
            shadowOf(Looper.getMainLooper()).idleFor(6000,java.util.concurrent.TimeUnit.MILLISECONDS);
            assertEquals(starts,a.plays.size());assertNull(a.session);assertNull(a.chooser);
            controller.restart().start().resume().visible();
            assertEquals(initial,a.channel.id);assertEquals(starts+1,a.plays.size());
            assertEquals(0,a.systemBacks);
        }finally{
            if(a.foreground)controller.pause().stop();
            controller.destroy();
        }
    }

    @Test @Config(qualifiers="w800dp-h360dp-land-mdpi")
    public void phoneBackLeavesLandscapeWithoutExitingOrOpeningATelevisionMenu() throws Exception {
        inputs();
        ActivityController<AutoHarness> controller=Robolectric.buildActivity(AutoHarness.class).setup();
        AutoHarness a=controller.get();
        try{
            assertTrue(a.wide);assertFalse(a.tv);
            String initial=a.channel.id;
            LiveSession session=a.session;
            a.manualLandscape=true;
            a.togglePlay();assertTrue(a.paused);
            pressKey(a,KeyEvent.KEYCODE_BACK);
            assertFalse(a.isFinishing());assertNull(a.chooser);assertEquals(0,a.systemBacks);
            assertEquals(android.content.pm.ActivityInfo.SCREEN_ORIENTATION_PORTRAIT,a.getRequestedOrientation());
            assertFalse(a.manualLandscape);assertTrue(a.paused);
            assertSame(session,a.session);assertEquals(initial,a.channel.id);
        }finally{controller.pause().stop().destroy();}
    }
    @Test @Config(qualifiers="w960dp-h540dp-land-television-mdpi")
    public void hiddenAndFilteredRowsDoNotRenumberManualStations() throws Exception {
        inputs();
        ActivityController<AutoHarness> controller=Robolectric.buildActivity(AutoHarness.class).setup();
        AutoHarness a=controller.get();
        try{
            assertEquals(2,a.shown.size());
            ChannelGuide.Channel first=a.shown.get(0),second=a.shown.get(1);
            assertEquals(1,a.stationNumber(first));assertEquals(2,a.stationNumber(second));
            a.favorite(second);a.toggleFavoritesOnly();
            assertEquals(1,a.shown.size());assertEquals(second.id,a.channel.id);
            assertEquals(2,a.stationNumber(a.channel));
            assertEquals(0,a.stationNumber(first));
            int starts=a.plays.size();
            pressKey(a,KeyEvent.KEYCODE_1);pressKey(a,KeyEvent.KEYCODE_ENTER);
            assertEquals(second.id,a.channel.id);assertEquals(starts,a.plays.size());
            a.toggleFavoritesOnly();a.hideStation(first);
            assertTrue(HiddenChannels.contains(a,first.id));
            assertEquals(1,a.shown.size());assertEquals(2,a.stationNumber(a.channel));
            assertEquals(0,a.stationNumber(first));
            pressKey(a,KeyEvent.KEYCODE_1);pressKey(a,KeyEvent.KEYCODE_ENTER);
            assertEquals(second.id,a.channel.id);assertEquals(starts,a.plays.size());
            a.restoreStation(first.id);
            assertEquals(1,a.stationNumber(first));assertEquals(2,a.stationNumber(second));
            assertEquals(second.id,a.channel.id);
        }finally{controller.pause().stop().destroy();}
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
    @Test public void showOnlySustainedBufferingAndKeepLastFrame() throws Exception {
        inputs();
        ActivityController<AutoHarness> controller=Robolectric.buildActivity(AutoHarness.class).setup();
        AutoHarness a=controller.get();
        LiveEngine.Listener engine=a.events;
        engine.onBuffering();
        assertTrue(a.buffering);
        assertEquals(View.GONE,a.player.shade.getVisibility());
        shadowOf(Looper.getMainLooper()).idleFor(PlayerStage.BUFFER_HINT_MS-1,java.util.concurrent.TimeUnit.MILLISECONDS);
        assertEquals(View.GONE,a.player.state.getVisibility());
        engine.onPlaying();
        shadowOf(Looper.getMainLooper()).idleFor(1,java.util.concurrent.TimeUnit.SECONDS);
        assertEquals(View.GONE,a.player.state.getVisibility());
        engine.onBuffering();
        shadowOf(Looper.getMainLooper()).idleFor(PlayerStage.BUFFER_HINT_MS+5,java.util.concurrent.TimeUnit.MILLISECONDS);
        assertEquals(View.VISIBLE,a.player.spinner.getVisibility());
        assertEquals(View.VISIBLE,a.player.state.getVisibility());
        engine.onPlaying();
        assertEquals(View.GONE,a.player.state.getVisibility());
        a.step(1);
        engine.onBuffering();
        assertFalse(a.buffering);
        assertEquals("Two",a.channel.name);
        controller.pause().stop().destroy();
    }
    @Test public void panelCancelsPendingNumberAndInvalidLineSelections() throws Exception {
        inputs();
        ActivityController<AutoHarness> controller=Robolectric.buildActivity(AutoHarness.class).setup();
        AutoHarness a=controller.get();
        String first=a.channel.id,source=a.channel.sources.get(1).id;
        a.dispatchKeyEvent(new KeyEvent(KeyEvent.ACTION_DOWN,KeyEvent.KEYCODE_2));
        assertEquals("2",a.number);
        a.quickMenu();
        android.app.Dialog original=a.chooser;
        a.showChannels();
        assertSame(original,a.chooser);
        shadowOf(Looper.getMainLooper()).idleFor(4,java.util.concurrent.TimeUnit.SECONDS);
        assertEquals("One",a.channel.name);
        assertTrue(a.selectLine(first,source));assertEquals(1,a.line);
        a.step(1);
        assertFalse(a.selectLine(first,source));
        assertEquals(0,a.line);
        a.onNewIntent(new Intent(Intent.ACTION_MAIN));
        assertFalse(original.isShowing());
        assertNull(a.chooser);
        assertEquals(3,a.plays.size());
        controller.pause().stop().destroy();
    }
    @Test public void externalListRemainsAvailableAndIgnoresScripts() throws Exception {
        Context c=RuntimeEnvironment.getApplication();
        byte[] raw=("#EXTM3U\n#EXTINF:-1,one\njavascript://https://example.org/a\n"+
                "#EXTINF:-1,two\nwebview://https://example.org/b\n#EXTINF:-1,three\nhttps://example.org/c\n")
                .getBytes(StandardCharsets.UTF_8);
        Lists.saveExtra(c,raw);
        assertEquals("extra",Node.profile(c));
        assertEquals(1,Node.load(c).size());
        assertEquals("three",Node.load(c).get(0).name);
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
    @Test public void onlyUseConfiguredPlaylistDomain() throws Exception{
        Context app=RuntimeEnvironment.getApplication();
        List<String> requests=new ArrayList<>();
        byte[] good="#EXTM3U\n#EXTINF:-1,Test\nhttps://example.org/live\n".getBytes(StandardCharsets.UTF_8);
        for(String id:Arrays.asList("cn","hn")){
            assertSame(good,Lists.downloadFrom(app,id,url->{requests.add(url);return good;}));
        }
        assertEquals(Arrays.asList("https://cdn.example.org/cn.m3u","https://cdn.example.org/hn.m3u"),requests);
    }

    @Test public void rejectErrorPageAndNetworkFailureWithoutReplacingLists() throws Exception{
        Context app=RuntimeEnvironment.getApplication();
        List<String> requests=new ArrayList<>();
        byte[] cached="#EXTM3U\n#EXTINF:-1,Cached\nhttps://example.org/live\n".getBytes(StandardCharsets.UTF_8);
        Lists.save(app,"cn",cached,false);
        byte[] builtin=Lists.bytes(app,"hn");
        for(String id:Arrays.asList("cn","hn")){
            try{
                Lists.save(app,id,Lists.downloadFrom(app,id,url->{
                    requests.add(url);
                    if(id.equals("hn"))throw new java.io.IOException("567");
                    return "<title>AccessDeny</title>".getBytes(StandardCharsets.UTF_8);
                }),false);
                fail("Unexpected update");
            }catch(java.io.IOException expected){}
        }
        assertEquals(Arrays.asList("https://cdn.example.org/cn.m3u","https://cdn.example.org/hn.m3u"),requests);
        assertArrayEquals(cached,Lists.bytes(app,"cn"));
        assertArrayEquals(builtin,Lists.bytes(app,"hn"));
    }
}
