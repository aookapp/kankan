package app.kankantv.player;
import android.os.Looper;
import android.net.Network;
import android.view.KeyEvent;
import android.view.View;
import java.io.File;
import java.util.*;
import java.util.concurrent.TimeUnit;
import android.content.Intent;
import org.junit.*;
import org.junit.runner.RunWith;
import org.robolectric.*;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.Config;
import static org.robolectric.Shadows.shadowOf;
import static org.junit.Assert.*;

/** Android 8.1, simulated network and real resources. Never contact an external service. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk=27, qualifiers="zh-rCN-w360dp-h720dp-port-mdpi")
public class FirstSyncTest {
    private final RegionalTest fixture=new RegionalTest();
    @Before public void setup() throws Exception {fixture.init();}
    @After public void done(){fixture.finish();}
    static void advance(long ms){shadowOf(Looper.getMainLooper()).idleFor(ms, TimeUnit.MILLISECONDS);}

    public static class ColdPlayer extends RegionalTest.Player {
        final Queue<Runnable> lookupsPending=new ArrayDeque<>();
        byte[] directory;
        boolean playingBeforeBuiltins;
        @Override void regionLookupTask(Runnable job){lookupsPending.add(job);}
        @Override void fetchDirectory(Network n,boolean force){
            super.fetchDirectory(n,force);
            if(directory!=null){
                try{Regional.saveDirectory(this,directory);}
                catch(java.io.IOException e){throw new AssertionError(e);}
            }
        }
        void answer(){
            lookupsPending.remove().run();
            shadowOf(Looper.getMainLooper()).idle();
        }
        @Override void fetchBuiltins(Network n,Regional.Current current){
            shadowOf(Looper.getMainLooper()).idle();
            playingBeforeBuiltins=rendering;
            super.fetchBuiltins(n,current);
        }
    }

    @Test public void firstInstallDoesNotWaitForTheSecondSubscriptionToFinish() throws Exception {
        assertTrue(new File(fixture.app.getFilesDir(),"regions.json").delete());
        CarrierDirectory.activate(null);
        try(ActivityController<ColdPlayer> host=Robolectric.buildActivity(ColdPlayer.class).setup()){
            ColdPlayer a=host.get();
            assertEquals(1,a.tasks.size());
            assertEquals(1,a.lookupsPending.size());
            assertTrue(a.openingCatalog);
            assertEquals(View.VISIBLE,a.player.syncBar.getVisibility());
            a.onNewIntent(new Intent(Intent.ACTION_MAIN));
            assertEquals(1,a.lookupsPending.size());
            a.detected=new Regional.Area("32","mobile");
            a.answer();
            assertFalse(a.areaResolving);
            assertEquals("正在加载本地频道",a.player.status.getText().toString());
            assertTrue(a.plays.isEmpty());
            a.directory=fixture.manifest;
            a.next();
            assertTrue(a.plays.isEmpty());
            a.next();
            assertEquals(1,a.directories);
            assertEquals(1,a.lookups);
            assertTrue(a.playingBeforeBuiltins);
            assertEquals("jsyd",a.channel.name);
            assertEquals(1,a.plays.size());
            assertEquals(View.GONE,a.player.syncBar.getVisibility());
        }
    }

    @Test public void enteringDigitsDuringSyncKeepsTheOriginalTuneIntent() throws Exception {
        try(ActivityController<ColdPlayer> host=Robolectric.buildActivity(ColdPlayer.class).setup()){
            ColdPlayer a=host.get();
            String id=a.shown.get(0).id;
            int n=a.stationNumber(a.shown.get(0));
            assertTrue(n>0 && n<10);
            a.handleTuneKey(new KeyEvent(KeyEvent.ACTION_DOWN,KeyEvent.KEYCODE_0+n),true);
            a.answer();a.next();
            assertTrue(a.plays.isEmpty());
            assertFalse(a.number.isEmpty());
            a.confirmNumber();
            advance(5000);
            assertEquals(1,a.plays.size());assertTrue(a.channel.matchesId(id));
            assertFalse(a.openingCatalog);
        }
    }

    @Test public void noWaitOrIpRequestIfGeolocationWasNotGranted(){
        Terms.choose(fixture.app,false,false);
        try(ActivityController<ColdPlayer> host=Robolectric.buildActivity(ColdPlayer.class).setup()){
            ColdPlayer a=host.get();assertTrue(a.lookupsPending.isEmpty());
            assertFalse(a.openingCatalog);assertEquals(1,a.plays.size());
            assertEquals(View.GONE,a.player.syncBar.getVisibility());
        }
    }

    @Test public void anOldManualDownloadCannotBlockAnAutomaticLookup() throws Exception {
        assertTrue(Regional.select(fixture.app,new Regional.Area("41","telecom"),false,fixture.wifi,true));
        try(ActivityController<ColdPlayer> host=Robolectric.buildActivity(ColdPlayer.class).setup()){
            ColdPlayer a=host.get();LiveSession current=a.session;
            assertEquals(1,a.tasks.size());
            a.detectArea();
            assertEquals(1,a.lookupsPending.size());
            a.answer();
            assertEquals("mobile",Node.carrier(a));
            assertSame(current,a.session);assertTrue(a.areaLoading);
            assertFalse(a.areaResolving);
            a.next();a.next();
            assertEquals(Collections.singletonList("hnyd"),a.requests);
            assertSame(current,a.session);assertEquals(1,a.plays.size());
        }
    }
}
