package app.kankantv.player;

import android.app.Activity;
import android.app.Application;
import android.app.KeyguardManager;
import android.content.ActivityNotFoundException;
import android.content.ComponentName;
import android.content.Context;
import android.content.ContextWrapper;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.os.Build;
import android.os.PowerManager;
import android.provider.Settings;
import java.util.ArrayList;
import java.util.List;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.Config;
import static org.junit.Assert.*;
import static org.robolectric.Shadows.shadowOf;

@RunWith(RobolectricTestRunner.class)
@Config(sdk={27,35},qualifiers="w960dp-h540dp-land-television-mdpi")
public class TvStartupTest {
    private Application app;
    private Context receiver;
    private ComponentName component;
    private KeyguardManager lock;
    private PowerManager power;
    private boolean refuse;
    private final List<Intent> attempts=new ArrayList<>();

    @Before public void setup(){
        app=RuntimeEnvironment.getApplication();
        receiver=new ContextWrapper(app){
            @Override public void startActivity(Intent intent){
                attempts.add(intent);
                if(refuse)throw new SecurityException("background start denied");
            }
        };
        Node.watching=false;
        TestAccess.accept(app);
        component=new ComponentName(app,TvStartup.class);
        power=app.getSystemService(PowerManager.class);
        lock=app.getSystemService(KeyguardManager.class);
        shadowOf(power).setIsInteractive(true);
        shadowOf(lock).setKeyguardLocked(false);
        shadowOf(lock).setIsDeviceLocked(false);
        if(Build.VERSION.SDK_INT>=24)Settings.Global.putInt(app.getContentResolver(),Settings.Global.BOOT_COUNT,17);
    }

    @After public void cleanup(){Node.watching=false;}
    private void deliver(String action){new TvStartup().onReceive(receiver,new Intent(action));}
    private void boot(){deliver(Intent.ACTION_BOOT_COMPLETED);}

    @Test public void offByDefaultAndBothOptInAndComponentAreRequired(){
        assertTrue(Node.tv(app));
        PackageManager pm=app.getPackageManager();
        assertFalse(TvStartup.enabled(app));
        boot();
        assertTrue(attempts.isEmpty());
        pm.setComponentEnabledSetting(component,PackageManager.COMPONENT_ENABLED_STATE_ENABLED,
                PackageManager.DONT_KILL_APP);
        assertFalse(TvStartup.enabled(app));
        boot();
        assertTrue(attempts.isEmpty());
        assertTrue(TvStartup.setEnabled(app,true));
        assertTrue(TvStartup.enabled(app));
        assertEquals(PackageManager.DONT_KILL_APP,shadowOf(pm).getComponentEnabledSettingFlags(component));
        pm.setComponentEnabledSetting(component,PackageManager.COMPONENT_ENABLED_STATE_DISABLED,
                PackageManager.DONT_KILL_APP);
        assertFalse(TvStartup.enabled(app));
        assertTrue(TvStartup.setEnabled(app,true));
        assertTrue(TvStartup.setEnabled(app,false));
        assertFalse(TvStartup.enabled(app));
        assertEquals(PackageManager.COMPONENT_ENABLED_STATE_DISABLED,pm.getComponentEnabledSetting(component));
        boot();
        assertTrue(attempts.isEmpty());
    }

    @Test @Config(qualifiers="w360dp-h800dp-port-mdpi")
    public void phoneCannotOptIn(){
        shadowOf(app.getPackageManager()).setSystemFeature(PackageManager.FEATURE_LEANBACK,false);
        assertFalse(Node.tv(app));
        assertFalse(TvStartup.setEnabled(app,true));
        boot();
        assertTrue(attempts.isEmpty());
    }

    @Test public void lossOfConsentOrUnavailablePackageManagerFailsClosed(){
        Context blocked=new ContextWrapper(app){
            @Override public PackageManager getPackageManager(){throw new SecurityException();}
        };
        assertFalse(TvStartup.setEnabled(blocked,true));
        assertFalse(TvStartup.enabled(app));
        assertTrue(TvStartup.setEnabled(app,true));
        Node.prefs(app).edit().remove(Terms.REVIEW).commit();
        assertFalse(TvStartup.enabled(app));
        assertFalse(TvStartup.setEnabled(app,true));
        boot();
        assertTrue(attempts.isEmpty());
        assertTrue(TvStartup.setEnabled(app,false));
    }

    @Test public void wakeUpdateLocksDarkScreenAndActivePlaybackDoNotLaunch(){
        assertTrue(TvStartup.setEnabled(app,true));
        new TvStartup().onReceive(receiver,null);
        deliver(Intent.ACTION_SCREEN_ON);
        deliver(Intent.ACTION_USER_PRESENT);
        deliver(Intent.ACTION_MY_PACKAGE_REPLACED);
        deliver(Intent.ACTION_LOCKED_BOOT_COMPLETED);
        shadowOf(lock).setKeyguardLocked(true);
        boot();
        shadowOf(lock).setKeyguardLocked(false);
        shadowOf(lock).setIsDeviceLocked(true);
        boot();
        shadowOf(lock).setIsDeviceLocked(false);
        shadowOf(power).setIsInteractive(false);
        boot();
        shadowOf(power).setIsInteractive(true);
        Node.watching=true;
        boot();
        assertTrue(attempts.isEmpty());
    }

    @Test @Config(sdk={23,27,35})
    public void onlyOneStandardActivityAttemptPerColdBoot(){
        assertTrue(TvStartup.setEnabled(app,true));
        boot();
        boot();
        assertEquals(1,attempts.size());
        Intent request=attempts.get(0);
        assertEquals(new ComponentName(app,LiveActivity.class),request.getComponent());
        assertEquals(Intent.ACTION_MAIN,request.getAction());
        assertTrue(request.hasCategory(Intent.CATEGORY_LEANBACK_LAUNCHER));
        assertEquals(Intent.FLAG_ACTIVITY_NEW_TASK|Intent.FLAG_ACTIVITY_SINGLE_TOP,request.getFlags());
        assertNull(request.getData());
        assertNull(request.getExtras());
        if(Build.VERSION.SDK_INT>=24){
            Settings.Global.putInt(app.getContentResolver(),Settings.Global.BOOT_COUNT,18);
            boot();
            assertEquals(2,attempts.size());
        }
    }

    @Test public void deniedActivityIsNotRetriedEvenAfterReenabling(){
        assertTrue(TvStartup.setEnabled(app,true));
        refuse=true;
        boot();
        assertEquals(1,attempts.size());
        refuse=false;
        assertTrue(TvStartup.setEnabled(app,false));
        assertTrue(TvStartup.setEnabled(app,true));
        boot();
        assertEquals(1,attempts.size());
    }

    public static class SettingsHost extends Activity {
        final List<Intent> requests=new ArrayList<>();
        boolean noDetails,noSettings;
        @Override public void startActivity(Intent intent){
            requests.add(intent);
            if(Settings.ACTION_APPLICATION_DETAILS_SETTINGS.equals(intent.getAction())?noDetails:noSettings)
                throw new ActivityNotFoundException();
        }
    }

    @Test public void settingsOpenOnlyApplicationDetailsOrSystemSettings(){
        try(ActivityController<SettingsHost> controller=Robolectric.buildActivity(SettingsHost.class).create()){
            SettingsHost host=controller.get();
            assertTrue(TvStartup.openSettings(host));
            assertEquals(1,host.requests.size());
            assertEquals(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,host.requests.get(0).getAction());
            assertEquals("package:"+host.getPackageName(),host.requests.get(0).getDataString());
            host.noDetails=true;
            assertTrue(TvStartup.openSettings(host));
            assertEquals(3,host.requests.size());
            assertEquals(Settings.ACTION_SETTINGS,host.requests.get(2).getAction());
            host.noSettings=true;
            assertFalse(TvStartup.openSettings(host));
            assertEquals(5,host.requests.size());
        }
    }
}
