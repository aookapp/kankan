package app.kankantv.player;

import android.net.Network;
import android.net.NetworkCapabilities;
import android.os.Looper;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.concurrent.TimeUnit;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.Config;

import static org.junit.Assert.*;
import static org.robolectric.Shadows.shadowOf;

/** No external traffic. Drive a delayed local provider and an optional supplement separately. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk={27,35})
public class MiguLoaderTest {
    final RegionalTest fixture=new RegionalTest();
    @Before public void prepare()throws Exception{
        fixture.init();
        assertTrue(Regional.select(fixture.app,new Regional.Area("41","mobile"),false,fixture.wifi,true));
        assertTrue(CarrierDirectory.has("migu"));
    }
    @After public void cleanup(){fixture.finish();}

    public static class Player extends RegionalTest.Player {
        boolean invalid, disableWhileFetching;
        int downloads;
        @Override byte[] readRegionalList(Network network,String id){
            if(!"migu".equals(id))return super.readRegionalList(network,id);
            downloads++;
            if(disableWhileFetching)setMigu(false);
            if(invalid)return "<html>unavailable</html>".getBytes(StandardCharsets.UTF_8);
            return RegionalTest.single("Sports");
        }
    }
    private static void waitForIdle(){
        shadowOf(Looper.getMainLooper()).idleFor(1100,TimeUnit.MILLISECONDS);
    }
    private static boolean hasSupplement(Player a){
        for(ChannelGuide.Channel ch:a.all)for(Catalog.Entry e:ch.sources)
            if("migu".equals(e.operator))return true;
        return false;
    }

    @Test public void aBusyScanQueuesTheChoiceAndPreservesTheDecoder(){
        try(ActivityController<Player> host=Robolectric.buildActivity(Player.class).setup()){
            Player a=host.get();a.next();
            LiveSession playing=a.session;
            assertTrue(a.rendering);
            Node.busy=true;
            a.setMigu(true);
            assertTrue(Regional.migu(a));assertTrue(a.migu.note().contains("检测"));
            waitForIdle();
            assertTrue(a.tasks.isEmpty());assertEquals(0,a.downloads);
            Node.busy=false;waitForIdle();
            assertEquals(1,a.tasks.size());a.next();
            assertTrue(hasSupplement(a));assertEquals(1,a.downloads);
            a.setMigu(false);
            assertFalse(hasSupplement(a));assertFalse(Regional.migu(a));
            assertSame(playing,a.session);assertEquals(1,a.plays.size());
            assertFalse(Regional.auto(a));
        }
    }

    @Test public void aLateDisableCancelsTheDownloadAndNeverReopensTheStation(){
        try(ActivityController<Player> host=Robolectric.buildActivity(Player.class).setup()){
            Player a=host.get();a.next();LiveSession playing=a.session;
            a.setMigu(true);a.setMigu(false);a.next();
            assertEquals(0,a.downloads);
            a.disableWhileFetching=true;a.setMigu(true);a.next();
            assertFalse(Regional.migu(a));assertFalse(hasSupplement(a));
            assertTrue(Regional.cached(a,"migu").isEmpty());
            assertSame(playing,a.session);assertEquals(1,a.plays.size());
        }
    }

    @Test public void anActiveRegionRefreshIsNotCancelledByTheSwitch(){
        try(ActivityController<Player> host=Robolectric.buildActivity(Player.class).setup()){
            Player a=host.get();LiveSession playing=a.session;
            assertTrue(a.areaLoading);
            a.setMigu(true);
            assertEquals(2,a.tasks.size());a.next();a.next();
            assertEquals(Collections.singletonList("hnyd"),a.requests);
            assertEquals(1,a.downloads);assertTrue(hasSupplement(a));
            assertFalse(a.areaLoading);assertSame(playing,a.session);
            assertEquals(1,a.plays.size());
        }
    }

    @Test public void retryRecoversAndFailedRefreshKeepsTheLastGoodList(){
        try(ActivityController<Player> host=Robolectric.buildActivity(Player.class).setup()){
            Player a=host.get();a.next();LiveSession playing=a.session;
            a.invalid=true;a.setMigu(true);a.next();
            assertTrue(Regional.migu(a));assertFalse(hasSupplement(a));
            assertTrue(a.migu.canRetry());assertTrue(a.migu.note().contains("重试"));
            a.invalid=false;a.migu.refresh(true);a.migu.refresh(true);
            assertEquals(1,a.tasks.size());a.next();
            assertTrue(hasSupplement(a));assertFalse(a.migu.canRetry());
            a.invalid=true;a.migu.refresh(true);a.next();
            assertTrue(a.migu.canRetry());assertTrue(a.migu.note().contains("保留"));
            assertTrue(hasSupplement(a));assertSame(playing,a.session);
            assertEquals(3,a.downloads);assertEquals(1,a.plays.size());
        }
    }

    @Test public void standaloneAndNationalSelectionsAreNeverReplaced()throws Exception{
        try(ActivityController<Player> host=Robolectric.buildActivity(Player.class).setup()){
            Player a=host.get();a.next();
            Lists.put(a,Lists.importedId(a),RegionalTest.single("Local"));
            for(String profile:new String[]{"cn","hn","extra","custom"}){
                a.prefs().edit().putString("profile",profile).commit();
                a.setMigu(true);
                assertFalse(Regional.migu(a));assertTrue(a.migu.unavailable().contains("频道范围"));
                assertEquals(profile,Node.profile(a));
                assertTrue(a.tasks.isEmpty());
            }
            assertEquals(0,a.downloads);
        }
    }

    @Test public void unconfirmedAndNonMobileNetworksCannotReceiveTheSupplement(){
        try(ActivityController<Player> host=Robolectric.buildActivity(Player.class).setup()){
            Player a=host.get();a.next();
            assertTrue(Regional.select(a,new Regional.Area("41","telecom"),false,fixture.wifi,true));
            a.setMigu(true);assertFalse(Regional.migu(a));
            assertTrue(Regional.select(a,new Regional.Area("41","mobile"),false,fixture.wifi,true));
            shadowOf(fixture.caps).addTransportType(NetworkCapabilities.TRANSPORT_VPN);
            shadowOf(fixture.cm).setNetworkCapabilities(fixture.wifi,fixture.caps);
            assertNull(Node.wifi(a));a.setMigu(true);assertFalse(Regional.migu(a));
            assertTrue(a.migu.unavailable().contains("VPN"));
            assertEquals(0,a.downloads);
        }
    }

    @Test public void stoppingTheActivityCancelsQueuedScans(){
        try(ActivityController<Player> host=Robolectric.buildActivity(Player.class).setup()){
            Player a=host.get();a.next();
            Node.busy=true;a.setMigu(true);host.pause().stop();
            Node.busy=false;waitForIdle();
            assertTrue(a.tasks.isEmpty());assertEquals(0,a.downloads);
            assertTrue(Regional.migu(a));
        }
    }
}
