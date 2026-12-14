package app.kankantv.player;

import android.app.Application;
import android.content.ComponentName;
import android.content.Context;
import android.content.ContextWrapper;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import java.lang.reflect.Proxy;
import java.util.HashSet;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import static org.junit.Assert.*;
import static org.robolectric.Shadows.shadowOf;

@RunWith(RobolectricTestRunner.class)
@Config(sdk={23,27,35})
public class LauncherIconTest {
    private Application app;
    private PackageManager pm;
    private static final String[] NAMES={"LaunchSun","LaunchWink","LaunchRetro","LaunchNight","LaunchMint"};
    private static final int ON=PackageManager.COMPONENT_ENABLED_STATE_ENABLED;
    private static final int OFF=PackageManager.COMPONENT_ENABLED_STATE_DISABLED;

    @Before public void setup(){
        app=RuntimeEnvironment.getApplication();
        pm=app.getPackageManager();
    }

    private ComponentName alias(LauncherIcon icon){
        return new ComponentName(app.getPackageName(),"app.kankantv.player."+NAMES[icon.ordinal()]);
    }

    private void expectOnly(LauncherIcon expected){
        assertEquals(expected,LauncherIcon.current(app));
        for(LauncherIcon icon:LauncherIcon.values()){
            int state=pm.getComponentEnabledSetting(alias(icon));
            boolean enabled=state==ON || (state==PackageManager.COMPONENT_ENABLED_STATE_DEFAULT &&
                    icon==LauncherIcon.SUN);
            assertEquals(icon.name(),icon==expected,enabled);
        }
    }

    @Test public void defaultAndEverySelectionLeaveExactlyOneEntry(){
        expectOnly(LauncherIcon.SUN);
        assertTrue(LauncherIcon.reconcile(app));
        ComponentName activity=new ComponentName(app,LiveActivity.class);
        ComponentName startup=new ComponentName(app,TvStartup.class);
        int activityState=pm.getComponentEnabledSetting(activity);
        int startupState=pm.getComponentEnabledSetting(startup);
        Set<Integer> resources=new HashSet<>();
        for(LauncherIcon icon:LauncherIcon.values()){
            assertTrue(resources.add(icon.icon));
            assertTrue(LauncherIcon.select(app,icon));
            expectOnly(icon);
            assertTrue(LauncherIcon.select(app,icon));
            assertTrue(LauncherIcon.reconcile(app));
            expectOnly(icon);
            assertEquals(activityState,pm.getComponentEnabledSetting(activity));
            assertEquals(startupState,pm.getComponentEnabledSetting(startup));
        }
        assertEquals(5,resources.size());
        assertTrue(LauncherIcon.select(app,LauncherIcon.SUN));
        expectOnly(LauncherIcon.SUN);
        assertEquals(PackageManager.DONT_KILL_APP,shadowOf(pm).getComponentEnabledSettingFlags(alias(LauncherIcon.SUN)));
    }

    @Test public void startupRepairsInterruptedSwitchUpgradeAndMissingEntries(){
        assertTrue(LauncherIcon.select(app,LauncherIcon.NIGHT));
        pm.setComponentEnabledSetting(alias(LauncherIcon.WINK),ON,PackageManager.DONT_KILL_APP);
        assertTrue(LauncherIcon.reconcile(app));
        expectOnly(LauncherIcon.NIGHT);
        for(LauncherIcon icon:LauncherIcon.values())
            pm.setComponentEnabledSetting(alias(icon),PackageManager.COMPONENT_ENABLED_STATE_DEFAULT,
                    PackageManager.DONT_KILL_APP);
        assertTrue(LauncherIcon.reconcile(app));
        expectOnly(LauncherIcon.NIGHT);
        pm.setComponentEnabledSetting(alias(LauncherIcon.NIGHT),OFF,PackageManager.DONT_KILL_APP);
        assertTrue(LauncherIcon.reconcile(app));
        expectOnly(LauncherIcon.NIGHT);
    }

    @Test public void stalePreferenceCanAdoptAnExistingLauncher(){
        assertTrue(LauncherIcon.select(app,LauncherIcon.RETRO));
        Node.prefs(app).edit().putString("launcher.icon","RETIRED").commit();
        assertEquals(LauncherIcon.SUN,LauncherIcon.current(app));
        assertTrue(LauncherIcon.reconcile(app));
        expectOnly(LauncherIcon.RETRO);
    }

    @Test public void unavailablePackageManagerDoesNotBreakReadingOrChangeTheLastChoice(){
        assertTrue(LauncherIcon.select(app,LauncherIcon.WINK));
        Context unavailable=new ContextWrapper(app){
            @Override public PackageManager getPackageManager(){throw new SecurityException();}
        };
        assertEquals(LauncherIcon.WINK,LauncherIcon.current(unavailable));
        assertFalse(LauncherIcon.select(unavailable,LauncherIcon.NIGHT));
        assertFalse(LauncherIcon.reconcile(unavailable));
        assertFalse(LauncherIcon.select(app,null));
        expectOnly(LauncherIcon.WINK);
    }

    @Test public void failedDiskCommitRestoresBothThePriorEntryAndTheInMemoryPreference(){
        assertTrue(LauncherIcon.select(app,LauncherIcon.RETRO));
        AtomicInteger commits=new AtomicInteger();
        Context noDisk=new ContextWrapper(app){
            @Override public SharedPreferences getSharedPreferences(String name,int mode){
                SharedPreferences real=app.getSharedPreferences(name,mode);
                ClassLoader loader=LauncherIconTest.class.getClassLoader();
                return (SharedPreferences)Proxy.newProxyInstance(loader,new Class<?>[]{SharedPreferences.class},
                        (proxy,method,args)->{
                            if(!method.getName().equals("edit"))return method.invoke(real,args);
                            SharedPreferences.Editor editor=real.edit();
                            return Proxy.newProxyInstance(loader,new Class<?>[]{SharedPreferences.Editor.class},
                                    (wrapper,op,values)->{
                                        Object result=op.invoke(editor,values);
                                        if(op.getName().equals("commit")&&commits.incrementAndGet()==1)return false;
                                        return result==editor?wrapper:result;
                                    });
                        });
            }
        };
        assertFalse(LauncherIcon.select(noDisk,LauncherIcon.MINT));
        assertEquals(2,commits.get());
        expectOnly(LauncherIcon.RETRO);
        assertTrue(LauncherIcon.select(app,LauncherIcon.MINT));
        expectOnly(LauncherIcon.MINT);
    }
}
