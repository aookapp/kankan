package app.kankantv.player;

import android.os.SystemClock;
import app.kankantv.player.ChannelGuide.Channel;

/** One main-thread countdown for confirmed live outages. Transient buffering alone never changes station. */
final class InterruptionAdvance {
    static final long WAIT_MS=30000L, NOTICE_MS=5000L;
    private static final String PREF="advanceOnInterruption";
    private final LiveActivity a;
    private final Runnable tick=this::check;
    private long bufferedAt=-1, healthyAt=-1, due;
    private String station, destination;
    private boolean suppressed, advanced;

    InterruptionAdvance(LiveActivity a){this.a=a;}
    public boolean enabled(){return a.prefs().getBoolean(PREF,true);}
    public void setEnabled(boolean value){
        a.prefs().edit().putBoolean(PREF,value).apply();
        if(!value)clear();
        a.render();
    }

    boolean counting(){return destination!=null;}
    boolean pending(){return station!=null;}

    private void hide(){
        a.main.removeCallbacks(tick);
        destination=null;
        if(a.player!=null)a.player.hideAdvance();
    }
    void clear(){
        hide();
        station=null;
        bufferedAt=-1;
    }
    void manual(){
        clear();
        suppressed=advanced=false;
        healthyAt=-1;
    }
    void playing(){
        clear();
        suppressed=false;
        if(healthyAt<0)healthyAt=SystemClock.uptimeMillis();
    }
    void buffering(){
        long now=SystemClock.uptimeMillis();
        if(healthyAt>=0 && now-healthyAt>=LiveRecovery.STABLE_MS)advanced=false;
        healthyAt=-1;
        if(bufferedAt<0)bufferedAt=now;
    }

    private Channel next(){
        if(a.channel==null || a.shown.size()<2 || a.stationNumber(a.channel)==0 ||
                HiddenChannels.contains(a,a.channel.id))return null;
        Channel candidate=a.catalog.adjacent(1);
        return candidate==null || a.channel.matchesId(candidate.id) ||
                HiddenChannels.contains(a,candidate.id)?null:candidate;
    }
    void interrupted(){
        buffering();
        if(suppressed||advanced||pending()||!enabled()||next()==null)return;
        station=a.channel.id;
        if(a.chooser==null)a.main.postAtTime(tick,bufferedAt+WAIT_MS);
    }
    void panelOpened(){hide();}
    void panelClosed(){
        if(!pending()||!a.canView())return;
        hide();
        bufferedAt=SystemClock.uptimeMillis();
        a.main.postDelayed(tick,WAIT_MS);
    }
    boolean cancel(){
        if(!counting())return false;
        suppressed=true;
        clear();
        if(a.failed)a.player.discardPicture();
        a.render();
        return true;
    }
    private void check(){
        if(!pending())return;
        if(!a.canView()||a.paused||a.waiting||!enabled()||a.channel==null||
                !station.equals(a.channel.id)||(!a.buffering&&!a.failed)){
            clear();
            return;
        }
        if(a.chooser!=null){panelOpened();return;}
        if(!a.networkAvailable()){
            a.fail(LiveEngine.NETWORK_CHANGED);
            a.waitForNetwork();
            return;
        }
        Channel candidate=next();
        if(!a.number.isEmpty()||candidate==null||(counting()&&!destination.equals(candidate.id))){
            clear();
            a.render();
            return;
        }
        long now=SystemClock.uptimeMillis();
        if(!counting()){
            destination=candidate.id;
            due=now+NOTICE_MS;
        }
        if(now<due){
            a.player.showAdvance(candidate.name,(int)((due-now+999)/1000));
            a.main.postDelayed(tick,Math.min(1000,due-now));
            return;
        }
        clear();
        // This is an explicit single step, never an invitation to start a multi-station startup fallback.
        a.choose(candidate);
        advanced=true;
    }
}
