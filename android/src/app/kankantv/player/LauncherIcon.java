package app.kankantv.player;

import android.content.ComponentName;
import android.content.Context;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.os.Build;
import java.util.ArrayList;
import java.util.List;

/** One launcher alias for both the phone and TV launchers. LiveActivity stays enabled. */
public enum LauncherIcon {
    SUN("晴黄双眼", R.mipmap.ic_launcher, R.drawable.kk_brand_mark, 0xffFFD305, "LaunchSun"),
    WINK("橙色眨眼", R.mipmap.ic_launcher_wink, R.drawable.kk_brand_mark_wink, 0xffFC6007, "LaunchWink"),
    RETRO("复古旋钮", R.mipmap.ic_launcher_retro, R.drawable.kk_brand_mark_retro, 0xffFFF0B5, "LaunchRetro"),
    NIGHT("蓝紫夜间", R.mipmap.ic_launcher_night, R.drawable.kk_brand_mark_night, 0xff060A23, "LaunchNight"),
    MINT("薄荷微笑", R.mipmap.ic_launcher_mint, R.drawable.kk_brand_mark_mint, 0xff00F3CF, "LaunchMint");

    public final String label;
    public final int icon;
    // In-app surfaces use unmasked vector artwork. Only the launcher uses a platform mask.
    public final int artwork, paper;
    private final String alias;
    private static final LauncherIcon[] ICONS=values();
    private static final String KEY="launcher.icon";
    private static final int ON=PackageManager.COMPONENT_ENABLED_STATE_ENABLED;
    private static final int OFF=PackageManager.COMPONENT_ENABLED_STATE_DISABLED;
    private static final int FLAGS=PackageManager.DONT_KILL_APP;

    LauncherIcon(String label,int icon,int artwork,int paper,String alias){
        this.label=label;
        this.icon=icon;
        this.artwork=artwork;
        this.paper=paper;
        this.alias="app.kankantv.player."+alias;
    }

    private static LauncherIcon saved(SharedPreferences prefs){
        try{
            String name=prefs.getString(KEY,null);
            return name==null?null:valueOf(name);
        }catch(IllegalArgumentException|ClassCastException obsolete){return null;}
    }

    /** Both the phone and leanback launchers use the build's application artwork. */
    public static LauncherIcon defaultFor(Context c){
        return c.getApplicationInfo().icon==R.mipmap.ic_launcher_wink?WINK:SUN;
    }

    public static String appName(Context c){
        return String.valueOf(c.getApplicationInfo().nonLocalizedLabel);
    }

    // Artwork <-> component is a two-way swap. Existing per-component user
    // overrides stay attached to stable slots until the saved artwork is restored.
    private LauncherIcon mapped(LauncherIcon primary){
        if(primary!=WINK)return this;
        return this==SUN?WINK:this==WINK?SUN:this;
    }

    /** Rendering must not make binder calls to the package manager. */
    public static LauncherIcon current(Context c){
        try{
            LauncherIcon icon=saved(Node.prefs(c));
            return icon==null?defaultFor(c):icon;
        }catch(RuntimeException unavailable){return defaultFor(c);}
    }

    public static synchronized boolean select(Context c,LauncherIcon next){
        return next!=null && change(c,next);
    }

    /** Reapply a saved choice after upgrades, or adopt a single existing alias. */
    public static synchronized boolean reconcile(Context c){
        return change(c,null);
    }

    private static boolean active(int index,int state){
        return state==ON || (state==PackageManager.COMPONENT_ENABLED_STATE_DEFAULT && index==SUN.ordinal());
    }

    @SuppressWarnings("deprecation")
    private static boolean change(Context c,LauncherIcon requested){
        try{
            PackageManager pm=c.getPackageManager();
            SharedPreferences prefs=Node.prefs(c);
            LauncherIcon previous=saved(prefs);
            LauncherIcon primary=defaultFor(c);
            ComponentName[] names=new ComponentName[ICONS.length];
            int[] before=new int[ICONS.length];
            LauncherIcon first=null;
            int count=0;
            for(LauncherIcon icon:ICONS){
                int i=icon.ordinal();
                names[i]=new ComponentName(c.getPackageName(),icon.alias);
                before[i]=pm.getComponentEnabledSetting(names[i]);
                if(active(i,before[i])){
                    if(first==null)first=icon;
                    count++;
                }
            }
            LauncherIcon next=requested!=null?requested:previous;
            if(next==null)next=count==1?first.mapped(primary):primary;
            LauncherIcon slot=next.mapped(primary);
            int target=slot.ordinal();
            boolean changeAliases=count!=1 || first!=slot;
            boolean persist=previous!=next && (requested!=null || previous!=null || next!=primary);
            if(!changeAliases && !persist)return true;
            if(changeAliases && pm.getActivityInfo(names[target],PackageManager.GET_DISABLED_COMPONENTS)==null)
                return false;

            try{
                if(changeAliases){
                    install(pm,names,before,target);
                    for(int i=0;i<names.length;i++){
                        if(active(i,pm.getComponentEnabledSetting(names[i]))!=(i==target))
                            throw new IllegalStateException("Launcher change not applied");
                    }
                }
                if(!persist || prefs.edit().putString(KEY,next.name()).commit())return true;
            }catch(RuntimeException|LinkageError ignored){}

            // Restore an entry first, even if the original state had none.
            if(changeAliases)restore(pm,names,before,first==null?SUN.ordinal():first.ordinal());
            if(persist){
                // A failed commit may have updated the in-memory value.
                SharedPreferences.Editor edit=prefs.edit();
                if(previous==null)edit.remove(KEY);else edit.putString(KEY,previous.name());
                edit.commit();
            }
        }catch(PackageManager.NameNotFoundException|RuntimeException|LinkageError unavailable){}
        return false;
    }

    private static void install(PackageManager pm,ComponentName[] names,int[] before,int target){
        if(Build.VERSION.SDK_INT>=33){
            try{
                Api33.install(pm,names,before,target);
                return;
            }catch(UnsupportedOperationException|LinkageError unsupported){
                // Some TV firmware lacks the batch implementation.
            }
        }
        if(!active(target,before[target]))pm.setComponentEnabledSetting(names[target],ON,FLAGS);
        if(!active(target,pm.getComponentEnabledSetting(names[target])))return;
        for(int i=0;i<names.length;i++){
            if(i!=target && active(i,before[i]))pm.setComponentEnabledSetting(names[i],OFF,FLAGS);
        }
    }

    private static void restore(PackageManager pm,ComponentName[] names,int[] before,int safe){
        try{
            int state=active(safe,before[safe])?before[safe]:ON;
            if(pm.getComponentEnabledSetting(names[safe])!=state)
                pm.setComponentEnabledSetting(names[safe],state,FLAGS);
            if(!active(safe,pm.getComponentEnabledSetting(names[safe])))return;
        }catch(RuntimeException|LinkageError unavailable){return;}
        for(int i=0;i<names.length;i++){
            if(i==safe)continue;
            try{
                if(pm.getComponentEnabledSetting(names[i])!=before[i])
                    pm.setComponentEnabledSetting(names[i],before[i],FLAGS);
            }catch(RuntimeException|LinkageError ignored){}
        }
    }

    @android.annotation.TargetApi(33)
    private static final class Api33 {
        static void install(PackageManager pm,ComponentName[] names,int[] before,int target){
            List<PackageManager.ComponentEnabledSetting> changes=new ArrayList<>();
            for(int i=0;i<names.length;i++){
                if(active(i,before[i])!=(i==target))
                    changes.add(new PackageManager.ComponentEnabledSetting(names[i],i==target?ON:OFF,FLAGS));
            }
            pm.setComponentEnabledSettings(changes);
        }
    }
}
