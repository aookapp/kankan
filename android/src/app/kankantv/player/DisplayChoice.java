package app.kankantv.player;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Build;
import java.util.Map;

/** Local decisions for the display path. No device or playback data goes into network reports. */
final class DisplayChoice {
    static final int LIMIT=128;
    static final long GOOD_MS=14L*86400000L, RETRY_MS=3600000L;
    private static final String MANUAL="compat.display.";
    private DisplayChoice(){}

    static SharedPreferences history(Context c){
        return c.getSharedPreferences("video-output-"+Build.VERSION.SDK_INT,Context.MODE_PRIVATE);
    }
    static void choose(Context c,String id,boolean texture){
        // Preserve explicit choices from earlier releases, including an explicit OFF.
        Node.prefs(c).edit().putBoolean(MANUAL+id,texture).apply();
        history(c).edit().remove(id).apply();
    }
    // On Oreo Qualcomm phones the overlay can show green/purple frames
    // even for HD playback with valid decoder output. Pick the surface before
    // the first tune, without reopening each new URL to learn its resolution.
    static boolean legacyOverlay(int sdk,String hardware){
        return (sdk==26||sdk==27) && "qcom".equalsIgnoreCase(hardware);
    }
    static boolean preferTexture(Context c,String id,boolean tv){
        SharedPreferences p=Node.prefs(c);
        if(p.contains(MANUAL+id))return p.getBoolean(MANUAL+id,false);
        if(tv)return false;
        int outcome=recent(history(c).getLong(id,0),System.currentTimeMillis());
        return outcome>0 || (outcome==0 && legacyOverlay(Build.VERSION.SDK_INT,Build.HARDWARE));
    }
    static boolean canTry(Context c,String id){
        return !Node.prefs(c).contains(MANUAL+id)
                && recent(history(c).getLong(id,0),System.currentTimeMillis())>=0;
    }
    static void succeeded(Context c,String id){
        if(legacyOverlay(Build.VERSION.SDK_INT,Build.HARDWARE))return;
        if(!Node.prefs(c).contains(MANUAL+id))remember(c,id,true,System.currentTimeMillis());
    }
    static void failed(Context c,String id){
        if(Node.prefs(c).contains(MANUAL+id))choose(c,id,false);
        else remember(c,id,false,System.currentTimeMillis());
    }
    static int recent(long stamp,long now){
        if(stamp==0 || stamp==Long.MIN_VALUE)return 0;
        long time=Math.abs(stamp);
        if(now<time || now-time>=(stamp>0?GOOD_MS:RETRY_MS))return 0;
        return stamp>0?1:-1;
    }
    // A refreshing URL can produce many different IDs. Bound only the automatic cache.
    static void remember(Context c,String id,boolean success,long now){
        SharedPreferences p=history(c);
        SharedPreferences.Editor edit=p.edit();
        String oldest=null;
        long earliest=Long.MAX_VALUE;
        int others=0;
        for(Map.Entry<String,?> e:p.getAll().entrySet()){
            if(e.getKey().equals(id))continue;
            long v=e.getValue() instanceof Long?(Long)e.getValue():0L;
            if(recent(v,now)==0){edit.remove(e.getKey());continue;}
            others++;
            if(Math.abs(v)<earliest){oldest=e.getKey();earliest=Math.abs(v);}
        }
        if(others>=LIMIT && oldest!=null)edit.remove(oldest);
        edit.putLong(id,success?now:-now).apply();
    }
}
