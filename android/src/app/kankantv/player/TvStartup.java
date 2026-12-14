package app.kankantv.player;

import android.app.Activity;
import android.app.KeyguardManager;
import android.content.BroadcastReceiver;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Build;
import android.os.PowerManager;
import android.provider.Settings;

/** One optional, ordinary launcher request after a TV cold boot. */
public final class TvStartup extends BroadcastReceiver {
    private static final String OPT_IN="tv.startup", LAST_BOOT="tv.lastBoot";
    private static boolean attemptedWithoutCount;

    static boolean enabled(Context c){
        try{
            return Node.tv(c) && Terms.ready(c) && Node.prefs(c).getBoolean(OPT_IN,false)
                    && c.getPackageManager().getComponentEnabledSetting(new ComponentName(c,TvStartup.class))
                    ==PackageManager.COMPONENT_ENABLED_STATE_ENABLED;
        }catch(RuntimeException unavailable){return false;}
    }

    /** Return success for either direction. Never claim an unverified change. */
    static synchronized boolean setEnabled(Context c,boolean value){
        try{
            if(value && (!Node.tv(c)||!Terms.ready(c)))return false;
            PackageManager pm=c.getPackageManager();
            ComponentName receiver=new ComponentName(c,TvStartup.class);
            SharedPreferences prefs=Node.prefs(c);
            boolean previous=prefs.getBoolean(OPT_IN,false);
            int before=pm.getComponentEnabledSetting(receiver);
            int wanted=value?PackageManager.COMPONENT_ENABLED_STATE_ENABLED:
                    PackageManager.COMPONENT_ENABLED_STATE_DISABLED;
            try{
                pm.setComponentEnabledSetting(receiver,wanted,PackageManager.DONT_KILL_APP);
                if(pm.getComponentEnabledSetting(receiver)==wanted &&
                        prefs.edit().putBoolean(OPT_IN,value).commit())return true;
            }catch(RuntimeException ignored){}
            // A failed commit can still change the in-memory preference.
            try{prefs.edit().putBoolean(OPT_IN,previous).commit();}catch(RuntimeException ignored){}
            try{pm.setComponentEnabledSetting(receiver,before,PackageManager.DONT_KILL_APP);}
            catch(RuntimeException ignored){}
        }catch(RuntimeException ignored){}
        return false;
    }

    static boolean openSettings(Activity activity){
        if(activity==null||activity.isFinishing()||activity.isDestroyed())return false;
        try{
            activity.startActivity(new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                    Uri.fromParts("package",activity.getPackageName(),null)));
            return true;
        }catch(RuntimeException noDetails){
            try{
                activity.startActivity(new Intent(Settings.ACTION_SETTINGS));
                return true;
            }catch(RuntimeException noSettings){return false;}
        }
    }

    private static synchronized boolean claimBoot(Context c){
        int count=-1;
        if(Build.VERSION.SDK_INT>=24){
            try{count=Settings.Global.getInt(c.getContentResolver(),Settings.Global.BOOT_COUNT,-1);}
            catch(RuntimeException unavailable){}
        }
        if(count<0){
            // API 23 and TVs without an exposed boot counter: a real reboot
            // also discards this process. Do not infer reboots from wall time.
            if(attemptedWithoutCount)return false;
            attemptedWithoutCount=true;
            return true;
        }
        SharedPreferences prefs=Node.prefs(c);
        return prefs.getInt(LAST_BOOT,-1)!=count && prefs.edit().putInt(LAST_BOOT,count).commit();
    }

    @Override public void onReceive(Context c,Intent intent){
        if(intent==null||!Intent.ACTION_BOOT_COMPLETED.equals(intent.getAction()))return;
        try{
            if(Node.watching||!enabled(c))return;
            PowerManager power=c.getSystemService(PowerManager.class);
            KeyguardManager lock=c.getSystemService(KeyguardManager.class);
            if(power==null||!power.isInteractive()||lock==null||lock.isKeyguardLocked()||
                    lock.isDeviceLocked()||!claimBoot(c))return;
            // Consume the attempt before dispatch. A system denial, including
            // a silent background-start restriction, must not cause retries.
            c.startActivity(new Intent(c,LiveActivity.class).setAction(Intent.ACTION_MAIN)
                    .addCategory(Intent.CATEGORY_LEANBACK_LAUNCHER)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK|Intent.FLAG_ACTIVITY_SINGLE_TOP));
        }catch(RuntimeException ignored){}
    }
}
