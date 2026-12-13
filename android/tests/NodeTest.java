package app.kankantv.player;

import android.app.job.JobInfo;
import android.app.job.JobScheduler;
import android.net.*;
import android.net.wifi.*;
import android.content.Context;
import org.junit.*;
import org.junit.runner.RunWith;
import org.robolectric.*;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.*;
import static org.junit.Assert.*;
import static org.robolectric.Shadows.shadowOf;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = {30,35})
public class NodeTest {
    @Test public void initialScreenAndPermissions() {
        MainActivity main=Robolectric.buildActivity(MainActivity.class).setup().get();
        assertFalse(Node.busy);
        assertFalse(MonitorJob.scheduled(main));
        assertTrue(main.entries.size()>0);
        assertEquals("先绑定家里的 Wi-Fi", main.headline.getText().toString());
        assertEquals("0", main.tried.getText().toString());
        assertFalse(Node.start(main,true,()->{}));
    }

    @Test public void requireSelectedNetworkAndRejectCellular() {
        Context ctx=RuntimeEnvironment.getApplication();
        ConnectivityManager cm=ctx.getSystemService(ConnectivityManager.class);
        NetworkInfo info=ShadowNetworkInfo.newInstance(NetworkInfo.DetailedState.CONNECTED,
            ConnectivityManager.TYPE_WIFI,0,true,NetworkInfo.State.CONNECTED);
        shadowOf(cm).setActiveNetworkInfo(info);
        Network wifi=cm.getActiveNetwork();
        assertNotNull(wifi);
        NetworkCapabilities caps=ShadowNetworkCapabilities.newInstance();
        shadowOf(caps).addTransportType(NetworkCapabilities.TRANSPORT_WIFI);
        shadowOf(cm).setNetworkCapabilities(wifi,caps);
        WifiInfo current=ShadowWifiInfo.newInstance();
        shadowOf(current).setSSID("Home");
        shadowOf(ctx.getSystemService(WifiManager.class)).setConnectionInfo(current);
        Node.prefs(ctx).edit().putString("home","Other").commit();
        assertFalse(Node.atHome(ctx));
        Node.prefs(ctx).edit().putString("home","Home").commit();
        assertTrue(Node.atHome(ctx));
        shadowOf(caps).addTransportType(NetworkCapabilities.TRANSPORT_CELLULAR);
        assertNull(Node.wifi(ctx));
        assertFalse(Node.start(ctx,true,()->{}));
    }

    @Test public void backgroundScheduleIsPersistentAndCancellable() {
        Context ctx=RuntimeEnvironment.getApplication();
        assertTrue(MonitorJob.schedule(ctx,true));
        JobInfo job=ctx.getSystemService(JobScheduler.class).getAllPendingJobs().get(0);
        assertTrue(job.isRequireCharging());
        assertTrue(job.isPeriodic());
        assertTrue(job.isPersisted());
        assertEquals(7200000L,job.getIntervalMillis());
        assertTrue(MonitorJob.schedule(ctx,false));
        assertFalse(MonitorJob.scheduled(ctx));
    }

    @Test public void badImportPreservesLastListAndExportOmitsUrls() throws Exception {
        Context ctx=RuntimeEnvironment.getApplication();
        String content="#EXTM3U\n#EXTINF:-1,News\nhttps://example.org/a\n#EXTINF:-1,News\nhttps://example.org/b\n";
        Node.save(ctx,content.getBytes("UTF-8"),true);
        assertThrows(java.io.IOException.class,()->Node.save(ctx,new byte[0],true));
        java.util.List<Catalog.Entry> entries=Node.load(ctx);
        assertEquals(2,entries.size());
        Node.prefs(ctx).edit().putString("r."+entries.get(1).id, "{\"ok\":true,\"time\":"+System.currentTimeMillis()+"}").commit();
        assertFalse(Node.report(ctx,entries).toString().contains("example.org"));
        assertEquals(entries.get(1).id,Catalog.parse(Node.ranked(ctx)).get(0).id);
    }
}
