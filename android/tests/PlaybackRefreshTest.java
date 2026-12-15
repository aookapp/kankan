package app.kankantv.player;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.Intent;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.NetworkInfo;
import android.net.Uri;
import android.os.Looper;
import android.view.KeyEvent;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import org.junit.*;
import org.junit.runner.RunWith;
import org.robolectric.*;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.*;
import static org.junit.Assert.*;
import static org.robolectric.Shadows.shadowOf;

/** Every request and media engine is simulated. Never contact a playlist or stream. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk={30,35})
public class PlaybackRefreshTest {
    private Context app;
    static byte[] list(String order, int version) {
        StringBuilder m = new StringBuilder("#EXTM3U\n");
        for(char label:order.toCharArray())m.append("#EXTINF:-1 group-title=\"G\",").append(label)
            .append("\nhttps://example.org/").append(label).append(version).append(".m3u8\n");
        return m.toString().getBytes(StandardCharsets.UTF_8);
    }

    public static class Player extends RegionalTest.Player {
        byte[] incoming;
        @Override void fetchBuiltins(Network n, Regional.Current current) {
            super.fetchBuiltins(n,current);
            if(incoming!=null&&current.valid()){
                try{Lists.save(this,"cn",incoming,false);}
                catch(IOException impossible){throw new AssertionError(impossible);}
            }
        }
    }

    @Before public void init() throws Exception {
        app=RuntimeEnvironment.getApplication();
        TestAccess.accept(app);
        Node.busy=Node.watching=false;
        Regional.invalidate();
        ConnectivityManager cm=app.getSystemService(ConnectivityManager.class);
        shadowOf(cm).setActiveNetworkInfo(ShadowNetworkInfo.newInstance(NetworkInfo.DetailedState.CONNECTED,
                ConnectivityManager.TYPE_WIFI,0,true,NetworkInfo.State.CONNECTED));
        NetworkCapabilities caps=ShadowNetworkCapabilities.newInstance();
        shadowOf(caps).addTransportType(NetworkCapabilities.TRANSPORT_WIFI);
        shadowOf(cm).setNetworkCapabilities(cm.getActiveNetwork(),caps);
        Node.prefs(app).edit().putString("profile","cn").putBoolean("quietChecks",false).commit();
        Lists.save(app,"cn",list("ABC",1),false);
    }

    @After public void finish(){
        Node.busy=Node.watching=false;
        Regional.invalidate();
    }

    @Test public void changingProfilesKeepsOnlyAnExactlyMatchingLiveStream() throws Exception {
        try(ActivityController<Player> c=Robolectric.buildActivity(Player.class).setup()){
            Player a=c.get();
            ChannelGuide.Channel old=a.channel;
            LiveSession session=a.session;
            ChannelGuide.toggleFavorite(a,old);
            assertEquals("A",old.name);
            Lists.saveExtra(a,list("CAB",1));
            a.applySelection();
            assertNotEquals(old.id,a.channel.id);
            assertEquals("A",a.channel.name);
            assertFalse(ChannelGuide.favorite(a,a.channel));
            assertSame(session,a.session);
            assertEquals(1,a.plays.size());
            assertTrue(PlaybackRefresh.sameStream(old.sources.get(0),a.channel.sources.get(a.line)));
            Lists.save(a,"cn",list("ABC",2),false);
            Node.prefs(a).edit().putString("profile","cn").commit();
            a.applySelection();
            assertNotSame(session,a.session);
            assertEquals(2,a.plays.size());
            assertTrue(a.plays.get(1).endsWith("/A2.m3u8"));
            assertTrue(ChannelGuide.favorite(a,a.channel));
            assertFalse(PlaybackRefresh.sameStream(old.sources.get(0),a.channel.sources.get(a.line)));
        }
    }

    @Test public void consentPrecedesPlaybackAndBasicModeDoesNotRunIpOrTesting() {
        Node.prefs(app).edit().remove(Terms.REVIEW).putString("profile","all").commit();
        try(ActivityController<Player> c=Robolectric.buildActivity(Player.class).setup()){
            Player a=c.get();
            assertFalse(Terms.ready(a));
            assertNull(a.session);assertTrue(a.tasks.isEmpty());
            a.onNewIntent(new Intent(Intent.ACTION_MAIN));
            a.startViewing();a.togglePlay();a.refreshArea();a.step(1);
            assertTrue(a.plays.isEmpty());assertTrue(a.tasks.isEmpty());
            AlertDialog agreement=ShadowAlertDialog.getLatestAlertDialog();
            assertTrue(agreement.isShowing());
            Terms.choose(a,false,false);agreement.dismiss();
            a.startViewing();a.startViewing();a.next();
            assertEquals(1,a.plays.size());assertEquals(0,a.lookups);
            assertTrue(a.tasks.isEmpty());assertTrue(a.rendering);
            assertFalse(Terms.testing(a));assertFalse(Terms.online(a));
            assertFalse(Node.start(a,true,()->{}));
            assertTrue(a.getSharedPreferences("channel_feedback",Context.MODE_PRIVATE).getAll().isEmpty());
        }
    }

    @Test public void builtinsRefreshOnlyTheSelectedSourceAndIgnoreCancelledOrIncompleteReplies() throws Exception {
        java.util.List<String> requests=new java.util.ArrayList<>();
        byte[] before=Lists.bytes(app,"cn");
        Lists.refreshBuiltins(app,()->true,url->{requests.add(url);return list("X",2);});
        assertEquals(java.util.Collections.singletonList("https://cdn.example.org/cn.m3u"),requests);
        assertArrayEquals(before,Lists.bytes(app,"cn"));
        boolean[] active={true};
        Lists.refreshBuiltins(app,()->active[0],url->{active[0]=false;return list("ABC",3);});
        assertArrayEquals(before,Lists.bytes(app,"cn"));
        Lists.refreshBuiltins(app,()->true,url->list("ABC",4));
        assertArrayEquals(list("ABC",4),Lists.bytes(app,"cn"));
        assertEquals("cn",Node.profile(app));
        Lists.saveExtra(app,list("XY",2));
        Lists.refreshBuiltins(app,()->true,url->{throw new AssertionError("No update for imported lists");});
        assertEquals("extra",Node.profile(app));
        assertEquals("X",Node.load(app).get(0).name);
    }

    @Test public void launchPlaysCacheFirstAndFreshUrlsAreUsedWhenTuning() {
        try(ActivityController<Player> c=Robolectric.buildActivity(Player.class).setup()){
            Player a=c.get();
            assertEquals(0,a.builtinUpdates);
            assertEquals(1,a.plays.size());
            assertTrue(a.plays.get(0).endsWith("/A1.m3u8"));
            ChannelGuide.Channel b=a.shown.get(1);
            LiveSession original=a.session;
            a.incoming=list("CAB",2);a.next();
            assertSame(original,a.session);assertEquals(0,a.releases);
            assertEquals("A",a.channel.name);assertEquals("A",a.shown.get(0).name);
            assertEquals(101,a.stationNumber(a.channel));
            assertEquals(102,a.stationNumber(b));
            a.choose(b);
            assertEquals(2,a.plays.size());assertTrue(a.plays.get(1).endsWith("/B2.m3u8"));
            a.onNewIntent(new Intent(Intent.ACTION_MAIN));a.next();
            assertEquals(2,a.builtinUpdates);assertEquals(2,a.plays.size());
            c.pause().stop().restart().start().resume().visible();
            assertEquals(3,a.plays.size());assertTrue(a.plays.get(2).endsWith("/B2.m3u8"));
            a.next();assertEquals(3,a.builtinUpdates);assertEquals(3,a.plays.size());
            assertEquals(0,a.lookups);
        }
    }

    private static void digits(Player player, int number) {
        for (char c: Integer.toString(number).toCharArray()) {
            int key = KeyEvent.KEYCODE_0 + c - '0';
            assertTrue(player.dispatchKeyEvent(new KeyEvent(KeyEvent.ACTION_DOWN,key)));
            player.dispatchKeyEvent(new KeyEvent(KeyEvent.ACTION_UP,key));
        }
    }

    @Test public void numberEntryIsBoundToTheOriginalStationNotTheUpdatedRow() {
        try(ActivityController<Player> c=Robolectric.buildActivity(Player.class).setup()){
            Player a=c.get();
            digits(a,102);
            a.incoming=list("BCA",2);a.next();
            a.dispatchKeyEvent(new KeyEvent(KeyEvent.ACTION_UP,KeyEvent.KEYCODE_ENTER));
            assertEquals("B",a.channel.name);assertTrue(a.plays.get(1).endsWith("/B2.m3u8"));
            LiveSession playing=a.session;
            digits(a,102);
            a.acceptCatalog(channels("BAD",3));
            assertSame(playing,a.session);assertEquals(2,a.plays.size());
            a.dispatchKeyEvent(new KeyEvent(KeyEvent.ACTION_UP,KeyEvent.KEYCODE_ENTER));
            assertSame(playing,a.session);assertEquals(2,a.plays.size());
            digits(a,104);
            a.acceptCatalog(channels("BAC",4));
            assertNull(StationNumbers.find(a.shown,104));
            a.dispatchKeyEvent(new KeyEvent(KeyEvent.ACTION_UP,KeyEvent.KEYCODE_ENTER));
            assertEquals("B",a.channel.name);assertEquals(2,a.plays.size());
        }
    }
    @Test public void removedNumberDoesNotSelectItsReplacementDuringRefresh() {
        try(ActivityController<Player> c=Robolectric.buildActivity(Player.class).setup()){
            Player a=c.get();
            ChannelGuide.Channel oldA=StationNumbers.find(a.shown,101);
            ChannelGuide.Channel oldB=StationNumbers.find(a.shown,102);
            digits(a,102);
            a.incoming=list("ADC",2);a.next();
            assertNull(PlaybackRefresh.matchVisible(a.shown,oldB));
            assertSame(StationNumbers.find(a.shown,101),PlaybackRefresh.matchVisible(a.shown,oldA));
            int before=a.plays.size();
            a.dispatchKeyEvent(new KeyEvent(KeyEvent.ACTION_UP,KeyEvent.KEYCODE_ENTER));
            assertEquals("A",a.channel.name);
            assertEquals(before,a.plays.size());
            assertNull(StationNumbers.find(a.shown,102));
            assertEquals("D",StationNumbers.find(a.shown,104).name);
            assertEquals(3,a.shown.size());
            digits(a,104);
            a.dispatchKeyEvent(new KeyEvent(KeyEvent.ACTION_UP,KeyEvent.KEYCODE_ENTER));
            assertEquals("D",a.channel.name);
            assertTrue(a.plays.get(before).endsWith("/D2.m3u8"));
        }
    }

    private java.util.List<ChannelGuide.Channel> channels(String order,int version){
        try{Lists.save(app,"cn",list(order,version),false);}
        catch(IOException impossible){throw new AssertionError(impossible);}
        return ChannelGuide.load(app);
    }

    @Test public void removedStationContinuesAndStepUsesTheSurvivingNeighbour() {
        try(ActivityController<Player> c=Robolectric.buildActivity(Player.class).setup()){
            Player a=c.get();
            a.step(1);
            ChannelGuide.Channel before=a.channel;
            a.incoming=list("CAD",2);a.next();
            assertSame(before,a.channel);
            assertEquals(2,a.plays.size());
            a.choose(before);assertEquals(2,a.plays.size());
            a.step(1);
            assertEquals("C",a.channel.name);assertTrue(a.plays.get(2).endsWith("/C2.m3u8"));
        }
    }

    @Test public void visibleMenuKeepsItsRowsAndExplicitPickResolvesLatestUrl() {
        try(ActivityController<Player> c=Robolectric.buildActivity(Player.class).setup()){
            Player a=c.get();
            a.showChannels();
            ChannelGuide.Channel item=a.shown.get(2);
            a.incoming=list("CBA",2);a.next();
            assertSame(item,a.shown.get(2));assertEquals(1,a.plays.size());
            a.dismissPanel();a.choose(item);
            assertEquals("C",a.channel.name);assertTrue(a.plays.get(1).endsWith("/C2.m3u8"));
        }
    }

    @Test public void numberPressedInsideMenuUsesTheRowsTheViewerSaw(){
        try(ActivityController<Player> c=Robolectric.buildActivity(Player.class).setup()){
            Player a=c.get();
            a.showChannels();
            a.incoming=list("BCA",2);a.next();
            assertEquals("B",a.shown.get(1).name);
            assertTrue(a.handleTuneKey(new KeyEvent(KeyEvent.ACTION_DOWN,KeyEvent.KEYCODE_1),true));
            assertTrue(a.handleTuneKey(new KeyEvent(KeyEvent.ACTION_DOWN,KeyEvent.KEYCODE_0),true));
            assertTrue(a.handleTuneKey(new KeyEvent(KeyEvent.ACTION_DOWN,KeyEvent.KEYCODE_2),true));
            assertNull(a.chooser);
            a.dispatchKeyEvent(new KeyEvent(KeyEvent.ACTION_UP,KeyEvent.KEYCODE_ENTER));
            assertEquals("B",a.channel.name);assertTrue(a.plays.get(1).endsWith("/B2.m3u8"));
        }
    }

    @Test public void pausedTuneAndGenuineFailureResumeOnUpdatedAddressOnly() {
        try(ActivityController<Player> c=Robolectric.buildActivity(Player.class).setup()){
            Player a=c.get();
            LiveEngine.Listener retired=a.events;
            a.togglePlay();a.incoming=list("BAC",2);a.next();
            assertTrue(a.paused);assertEquals(1,a.plays.size());
            a.togglePlay();
            assertTrue(a.plays.get(1).endsWith("/A2.m3u8"));
            a.acceptCatalog(channels("BAC",3));
            retired.onFailure("late");
            shadowOf(Looper.getMainLooper()).idle();
            assertEquals(2,a.plays.size());
            a.events.onFailure("disconnected");
            shadowOf(Looper.getMainLooper()).idle();
            assertTrue(a.plays.get(2).endsWith("/A3.m3u8"));
            assertEquals(3,a.plays.size());
        }
    }

    @Test public void leavingForegroundDropsTheOldNetworkResponse() {
        try(ActivityController<Player> c=Robolectric.buildActivity(Player.class).setup()){
            Player a=c.get();
            a.startViewing();assertEquals(1,a.plays.size());
            a.incoming=list("D",2);
            c.pause().stop();a.next();
            assertNull(a.session);assertEquals(0,a.builtinUpdates);
            assertEquals("A",ChannelGuide.load(a).get(0).name);
        }
    }

    @Test public void documentRequiresConfirmationAndKeepsCurrentVideoUntilSwitch() {
        try(ActivityController<Player> c=Robolectric.buildActivity(Player.class).setup()){
            Player a=c.get();a.next();
            Uri uri=Uri.parse("content://example.provider/selected.m3u");
            for(int action:new int[]{AlertDialog.BUTTON_NEGATIVE,AlertDialog.BUTTON_POSITIVE}){
                a.importPlaylist();
                ShadowActivity.IntentForResult request=shadowOf(a).getNextStartedActivityForResult();
                assertEquals(Intent.ACTION_OPEN_DOCUMENT,request.intent.getAction());
                assertEquals(0,request.intent.getFlags()&Intent.FLAG_GRANT_WRITE_URI_PERMISSION);
                shadowOf(a.getContentResolver()).registerInputStream(uri,new ByteArrayInputStream(list("XY",3)));
                a.onActivityResult(request.requestCode,Activity.RESULT_OK,new Intent().setData(uri));
                a.next();
                assertEquals("cn",Node.profile(a));
                AlertDialog dialog=ShadowAlertDialog.getLatestAlertDialog();
                assertTrue(dialog.isShowing());dialog.getButton(action).performClick();
                shadowOf(Looper.getMainLooper()).idle();
                assertEquals(1,a.plays.size());
                if(action==AlertDialog.BUTTON_NEGATIVE)assertEquals("cn",Node.profile(a));
            }
            assertEquals("extra",Node.profile(a));
            assertEquals("A",a.channel.name);
            a.step(1);assertEquals("X",a.channel.name);
            assertTrue(a.plays.get(1).endsWith("/X3.m3u8"));
        }
    }
}
