package app.kankantv.player;

import android.content.Context;
import android.content.SharedPreferences;
import android.net.ConnectivityManager;
import android.net.Network;
import android.os.Handler;
import android.os.Looper;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;

/** Runs one playlist check at a time during stable, unmetered viewing. No channel or player input. */
final class QuietChecks {
    private final Context app;
    private final Handler ui=new Handler(Looper.getMainLooper());
    private AtomicBoolean interrupted=new AtomicBoolean(true);
    private List<Catalog.Entry> cycle;
    private long lastAttempt;
    private boolean running;
    private final Runnable tick=this::tick;

    QuietChecks(Context context){app=context.getApplicationContext();}

    void stop(){
        interrupted.set(true);
        ui.removeCallbacks(tick);
        cycle=null;
    }

    void stable(){
        if(!interrupted.get())return;
        interrupted=new AtomicBoolean();
        ui.postDelayed(tick,30000);
    }

    private boolean allowed(Network network) {
        if(network==null||!network.equals(Node.wifi(app))||Node.busy||!Node.watching)return false;
        if(app.getSystemService(ConnectivityManager.class).isActiveNetworkMetered())return false;
        return Node.prefs(app).getString("home","").isEmpty()||Node.atHome(app);
    }

    private void tick(){
        if(interrupted.get())return;
        Network net=Node.wifi(app);
        if(running||!allowed(net)){ui.postDelayed(tick,30000);return;}
        running=true;
        AtomicBoolean signal=interrupted;
        List<Catalog.Entry> saved=cycle;
        new Thread(()->{
            List<Catalog.Entry> items=saved;
            int delay=5000;
            try {
                SharedPreferences p=Node.prefs(app);
                boolean reports=ReportSync.privateMode(app)||p.getBoolean("communityAuto",false);
                long now=System.currentTimeMillis();
                if(reports && now-lastAttempt>15*60000L && AutoReports.pending(app)>0 && !signal.get()){
                    lastAttempt=now;AutoReports.flush(app,net,signal);
                }
                String key="quiet."+Node.offsetKey(app);
                if(!p.getBoolean("quietChecks",true)||now-p.getLong(key+".finished",0)<86400000L){
                    delay=900000;return;
                }
                if(items==null)items=Node.load(app);
                if(items.isEmpty()||signal.get())return;
                int index=Math.floorMod(p.getInt(key,0),items.size());
                Catalog.Entry item=items.get(index);
                Playback.Result result=Playback.play(app,net,item.url,signal);
                if(signal.get() || !allowed(net))return;
                SharedPreferences.Editor save=p.edit();
                Node.record(app,p,save,item,result);
                int next=(index+1)%items.size();
                save.putInt(key,next);
                if(next==0)save.putLong(key+".finished",System.currentTimeMillis());
                save.apply();
                if(next==0 && reports && !signal.get()){
                    AutoReports.enqueue(app);
                    if(!signal.get())AutoReports.flush(app,net,signal);
                }
            }catch(Exception ignored){delay=60000;}
            finally{
                List<Catalog.Entry> done=items;
                int wait=delay;
                ui.post(()->{
                    running=false;
                    if(!signal.get()){cycle=done;ui.postDelayed(tick,wait);}
                });
            }
        },"KankanIdle").start();
    }
}
