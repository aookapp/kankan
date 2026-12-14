package app.kankantv.player;

import android.os.SystemClock;
import java.util.HashSet;
import java.util.Set;
import app.kankantv.player.ChannelGuide.Channel;

/** A short interruption must not abandon the viewer's station or replay a finite programme. */
final class LiveRecovery {
    static final long[] DELAYS={700L,2000L,4500L};
    static final long STABLE_MS=45000L;
    private final LiveActivity a;
    private Runnable pending;
    private int retries;
    private final Set<String> interruptedLines=new HashSet<>();
    private long playingSince=-1;

    LiveRecovery(LiveActivity activity){a=activity;}
    boolean waiting(){return pending!=null;}
    void cancel(){
        if(pending!=null)a.main.removeCallbacks(pending);
        pending=null;
    }
    void reset(){cancel();retries=0;interruptedLines.clear();playingSince=-1;}
    void playing(){if(playingSince<0)playingSince=SystemClock.elapsedRealtime();}
    void buffering(){
        if(playingSince>=0&&SystemClock.elapsedRealtime()-playingSince>=STABLE_MS){
            retries=0;
            interruptedLines.clear();
        }
        playingSince=-1;
    }
    boolean interrupted(String reason,Catalog.Entry active,boolean measured){
        boolean followUp=retries>0&&!measured&&(LiveEngine.FINISHED.equals(reason)||
            "开播超时".equals(reason)||"加载超时，请切换线路".equals(reason)||
            "线路无法连接，请稍后重试".equals(reason));
        if(!LiveEngine.LIVE_INTERRUPTED.equals(reason)&&!followUp)return false;
        if(pending!=null)return true;
        if(!a.canView()||a.channel==null||a.paused)return true;
        buffering();
        a.advance.interrupted();
        // A first frame followed by repeated stalls must not outrank a healthy
        // alternative on the next tune. Keep this retry sequence in its original order.
        if(retries>0 && a.networkAvailable() && Terms.testing(a))ChannelGuide.failed(a,active);
        if(retries>=DELAYS.length){
            a.liveInterrupted();
            return true;
        }
        // Invalidate callbacks from the retired decoder while retaining the current video overlay.
        final int generation=++a.generation;
        final String station=a.channel.id;
        interruptedLines.add(active.id);
        final int attempt=retries++;
        a.automatic=false;
        a.buffering=true;
        a.quiet.stop();
        a.message="正在恢复直播";
        pending=()->{
            pending=null;
            if(!a.canView()||a.paused||generation!=a.generation||a.channel==null||
                    !station.equals(a.channel.id))return;
            a.catalog.flush();
            if(generation!=a.generation||!a.canView())return;
            Channel latest=PlaybackRefresh.find(a.all,station);
            if(latest==null||HiddenChannels.contains(a,station)){
                a.fail("该频道已移除，请重新选台");
                return;
            }
            // Retry the original once. Then prefer working alternatives anywhere in
            // the same channel, even those added ahead of the old playing position.
            int previous=PlaybackRefresh.source(latest,active.id);
            int index=attempt==0?previous:-1;
            if(index<0)index=ChannelGuide.bestRemaining(a,latest,interruptedLines);
            // Exhaustion never buys more retries. Rotate only if every line was tried.
            if(index<0)index=(previous+1)%latest.sources.size();
            a.channel=latest;
            a.attempts=0;
            a.playLine(index,true);
        };
        a.main.postDelayed(pending,DELAYS[attempt]);
        a.render();
        return true;
    }
}
