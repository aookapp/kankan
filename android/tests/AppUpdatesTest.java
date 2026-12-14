package app.kankantv.player;

import android.content.Context;
import android.content.Intent;
import android.os.Build;
import java.nio.charset.StandardCharsets;
import org.json.JSONObject;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.Config;
import org.robolectric.util.ReflectionHelpers;
import static org.junit.Assert.*;
import static org.robolectric.Shadows.shadowOf;

@RunWith(RobolectricTestRunner.class)
@Config(sdk={23,27,35})
public class AppUpdatesTest {
    private Context app;
    private AppConfig previous;
    private ActivityController<LiveActivityTest.Harness> control;
    private LiveActivityTest.Harness activity;

    private void configure(String origin)throws Exception {
        JSONObject values=new JSONObject().put("updateBase",origin);
        AppConfig config=ReflectionHelpers.callConstructor(AppConfig.class,
                ReflectionHelpers.ClassParameter.from(JSONObject.class,values));
        ReflectionHelpers.setStaticField(AppConfig.class,"loaded",config);
        TestAccess.accept(app);
    }
    @Before public void setup()throws Exception {
        app=RuntimeEnvironment.getApplication();
        previous=ReflectionHelpers.getStaticField(AppConfig.class,"loaded");
        configure("https://updates.example.org");
        control=Robolectric.buildActivity(LiveActivityTest.Harness.class).setup();
        activity=control.get();
        activity.updates.setAutomatic(false);
    }
    @After public void finish(){
        if(control!=null)control.close();
        ReflectionHelpers.setStaticField(AppConfig.class,"loaded",previous);
        Node.watching=Node.busy=false;
    }
    @SuppressWarnings("deprecation")
    private int version()throws Exception {
        return app.getPackageManager().getPackageInfo(app.getPackageName(),0).versionCode;
    }
    private UpdatePackage.Info info(int code, int minSdk)throws Exception {
        String name=app.getPackageName();
        String json=new JSONObject().put("schema",1).put("packageName",name)
                .put("versionName","2.0.0").put("versionCode",code).put("minSdk",minSdk)
                .put("apk",name+"-"+code+".apk").put("size",2000L)
                .put("sha256",new String(new char[64]).replace('\0','a'))
                .put("notes","改进播放 / 选台\n2026年12月14日").toString();
        return UpdatePackage.parse(json.getBytes(StandardCharsets.UTF_8),name);
    }

    @Test public void dailyCheckIsForegroundOnlyAndPreferenceCanBeDisabled() throws Exception {
        long last=1700000000000L;
        assertFalse(AppUpdates.due(last,last));
        assertFalse(AppUpdates.due(last+AppUpdates.DAY-1,last));
        assertTrue(AppUpdates.due(last+AppUpdates.DAY,last));
        assertTrue(AppUpdates.due(last-5,last));
        assertTrue(AppUpdates.due(last,0));
        activity.updates.enter();
        assertFalse(activity.updates.automatic());
        assertEquals(AppUpdates.State.IDLE,activity.updates.state);
        activity.updates.setAutomatic(true);
        assertTrue(new AppUpdates(activity).automatic());
        activity.updates.setAutomatic(false);
        assertFalse(new AppUpdates(activity).automatic());
        control.pause().stop();
        activity.updates.check(true);
        assertFalse(activity.updates.busy());
        assertNull(shadowOf(activity).getNextStartedActivity());
    }

    @Test public void noOriginCannotStartChecksOrReceiveAnUnrelatedOffer() throws Exception {
        configure("");
        AppUpdates client=new AppUpdates(activity);
        client.setAutomatic(true);
        client.enter();client.check(true);
        assertFalse(client.enabled());
        client.apply(info(version()+1,23));
        assertFalse(client.offered());
        assertNull(client.info);
        assertEquals(AppUpdates.State.IDLE,client.state);
        assertNull(shadowOf(activity).getNextStartedActivity());
    }

    @Test public void comparesAndroidBuildNumbersAndEnforcesPlatformMinimum() throws Exception {
        UpdatePackage.Info next=info(22,23);
        assertEquals(AppUpdates.State.CURRENT,AppUpdates.compare(next,22,23));
        assertEquals(AppUpdates.State.CURRENT,AppUpdates.compare(next,24,35));
        assertEquals(AppUpdates.State.UNSUPPORTED,AppUpdates.compare(info(22,28),21,27));
        assertEquals(AppUpdates.State.NEW,AppUpdates.compare(next,21,23));
        activity.updates.apply(info(version()+1,Build.VERSION.SDK_INT+1));
        assertFalse(activity.updates.offered());
        assertEquals(AppUpdates.State.UNSUPPORTED,activity.updates.state);
    }

    @Test public void onlyACompatibleNewReleaseCanBeRememberedAndAnOriginChangeDiscardsIt() throws Exception {
        AppUpdates client=activity.updates;
        client.enter();
        client.apply(info(version()+1,23));
        assertEquals(AppUpdates.State.NEW,client.state);
        assertTrue(client.offered());assertFalse(client.ready());
        client.install();
        assertNull(shadowOf(activity).getNextStartedActivity());
        AppUpdates other=new AppUpdates(activity);
        other.enter();
        assertTrue(other.offered());
        assertEquals(client.info.apk,other.info.apk);
        assertEquals(client.info.notes,other.info.notes);
        configure("https://new.example.org");
        AppUpdates replacement=new AppUpdates(activity);
        replacement.enter();
        assertFalse(replacement.offered());
        assertNull(replacement.info);
    }

    @Test public void aNewOfferNeverInterruptsPlaybackOrOpensTheInstaller() throws Exception {
        Lists.put(app,"cn",("#EXTM3U\n#EXTINF:-1,One\nhttps://example.org/one.m3u8\n").getBytes(StandardCharsets.UTF_8));
        Node.prefs(app).edit().putString("profile","cn").commit();
        activity.reload();
        activity.choose(activity.shown.get(0));
        LiveSession session=activity.session;
        assertTrue(activity.rendering);
        AppUpdates client=activity.updates;
        client.enter();
        client.apply(info(version()+1,23));
        assertSame(session,activity.session);
        assertTrue(activity.rendering);assertFalse(activity.paused);
        assertNull(shadowOf(activity).getNextStartedActivity());
        client.state=AppUpdates.State.DOWNLOADING;
        client.cancelDownload();
        assertFalse(client.busy());assertTrue(client.offered());
        client.state=AppUpdates.State.VERIFYING;
        client.leavePage();
        assertFalse(client.busy());
        assertNull(shadowOf(activity).getNextStartedActivity());
        assertSame(session,activity.session);
        client.apply(info(Math.max(1,version()),23));
        if(version()>0){assertEquals(AppUpdates.State.CURRENT,client.state);assertFalse(client.offered());}
    }
}
