package app.kankantv.player;

import android.content.Context;
import android.content.SharedPreferences;
import android.net.Network;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Executor;
import java.util.concurrent.atomic.AtomicBoolean;

/** Runs one playlist check at a time during stable, unmetered viewing. No channel or player input. */
final class QuietChecks {
    private final Context app;
    private final Node.Player probe;
    private final AutoReports.Sender sender;
    private final Executor worker;
    private final Handler ui=new Handler(Looper.getMainLooper());
    private AtomicBoolean interrupted=new AtomicBoolean(true);
    private List<Catalog.Entry> cycle;
    static final long SYNC_INTERVAL=5*60000L;
    private String cycleKey="",attemptScope="";
    private long attemptStamp,attemptElapsed;
    private boolean running;
    private final Runnable tick=this::tick;

    QuietChecks(Context context){
        this(context,Playback::play,ReportSync::send,task->new Thread(task,"KankanIdle").start());
    }
    QuietChecks(Context context,Node.Player probe,AutoReports.Sender sender,Executor worker){
        app=context.getApplicationContext();
        this.probe=probe;
        this.sender=sender;
        this.worker=worker;
    }
    private boolean enabled(){
        return Terms.testing(app) && Node.prefs(app).getBoolean("quietChecks",true);
    }

    void stop(){
        interrupted.set(true);
        ui.removeCallbacks(tick);
        cycle=null;
    }

    void stable(){
        if(!enabled()){stop();return;}
        if(!interrupted.get())return;
        interrupted=new AtomicBoolean();
        ui.postDelayed(tick,30000);
    }

    private boolean allowed(Network network) {
        return enabled() && Node.unmetered(app,network) && Regional.active(app,network)
                && !Node.busy && Node.watching;
    }

    static boolean due(long now,long last,boolean completed){
        return completed || last<=0 || now<last || now-last>=SYNC_INTERVAL;
    }

    private boolean active(Network net,AtomicBoolean signal,String scope){
        return !signal.get() && allowed(net) && scope.equals(Node.offsetKey(app));
    }

    private void sync(Network net,AtomicBoolean signal,String scope,boolean newRows,boolean completed){
        if(!ReportSync.enabled(app)||!active(net,signal,scope))return;
        SharedPreferences p=Node.prefs(app);
        long last=scope.equals(p.getString(ReportSync.LAST_SCOPE,""))?p.getLong(ReportSync.TIME,0L):0L;
        // Use elapsed time during a viewing session. The persisted wall time handles app restarts.
        boolean sameAttempt=last>0 && last==attemptStamp && scope.equals(attemptScope);
        if(sameAttempt ? !completed && SystemClock.elapsedRealtime()-attemptElapsed<SYNC_INTERVAL
                : !due(System.currentTimeMillis(),last,completed))return;
        if(newRows)AutoReports.enqueue(app);
        if(AutoReports.pending(app)==0 || !active(net,signal,scope))return;
        AutoReports.flush(app,net,signal,sender);
        attemptScope=scope;
        attemptStamp=p.getLong(ReportSync.TIME,0L);
        attemptElapsed=SystemClock.elapsedRealtime();
    }

    private void tick(){
        if(interrupted.get())return;
        if(!enabled()){stop();return;}
        Network net=Node.wifi(app);
        if(running||!allowed(net)){ui.postDelayed(tick,30000);return;}
        running=true;
        AtomicBoolean signal=interrupted;
        String scope=Node.offsetKey(app),key="quiet."+scope;
        List<Catalog.Entry> saved=key.equals(cycleKey)?cycle:null;
        worker.execute(()->{
            List<Catalog.Entry> items=saved;
            int delay=5000;
            try {
                if(!active(net,signal,scope))return;
                SharedPreferences p=Node.prefs(app);
                long now=System.currentTimeMillis(),finished=p.getLong(key+".finished",0);
                if(finished>0 && now>=finished && now-finished<86400000L){
                    // Retry pending rows without probing again or rebuilding a finished queue.
                    sync(net,signal,scope,false,false);
                    delay=(int)SYNC_INTERVAL;return;
                }
                if(items==null){
                    items=new ArrayList<>();
                    for(Catalog.Entry entry:Node.load(app))
                        if(ReportSync.shareable(entry))items.add(entry);
                }
                if(items.isEmpty()){delay=(int)SYNC_INTERVAL;return;}
                if(!active(net,signal,scope))return;
                int index=Math.max(0,p.getInt(key,0))%items.size();
                Catalog.Entry item=items.get(index);
                Playback.Result result=probe.play(app,net,item.url,signal);
                int next=(index+1)%items.size();
                synchronized(Regional.class){
                    if(!active(net,signal,scope))return;
                    SharedPreferences.Editor save=p.edit();
                    Node.record(app,p,save,item,result);
                    save.putInt(key,next);
                    if(next==0)save.putLong(key+".finished",System.currentTimeMillis());
                    save.apply();
                }
                // Submit the first eligible result, then batch the rest. A viewer may
                // change channels well before a large playlist finishes.
                sync(net,signal,scope,true,next==0);
                if(next==0)delay=(int)SYNC_INTERVAL;
            }catch(Exception ignored){delay=60000;}
            finally{
                List<Catalog.Entry> done=items;
                int wait=delay;
                ui.post(()->{
                    running=false;
                    if(!signal.get()){cycle=done;cycleKey=key;ui.postDelayed(tick,wait);}
                });
            }
        });
    }
}
