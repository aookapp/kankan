package app.kankantv.player;

import android.net.Network;
import android.os.SystemClock;
import java.io.IOException;

/** The optional list never owns the current player or the main region request. */
final class MiguLoader {
    private final LiveActivity a;
    private volatile int ticket;
    private boolean loading, queued, failed;
    private final Runnable afterScan=()->{ queued=false; refresh(true); };
    private volatile int version;
    private long nextReview=Long.MAX_VALUE;
    private boolean hasCachedList;

    MiguLoader(LiveActivity owner){a=owner;}
    int version(){return version;}

    private boolean scope(){
        String profile=Node.profile(a);
        return "all".equals(profile) || ("custom".equals(profile)
                && !Lists.file(a,Lists.importedId(a)).getBaseFile().exists());
    }
    String unavailable(){
        if(!AppConfig.directory(a)||!CarrierDirectory.has("migu"))return "暂未提供咪咕清单";
        if(!scope())return "请在频道范围选择“本省与全国”";
        if(Node.vpn(a))return "VPN 连接期间暂停使用";
        if(Node.wifi(a)==null)return a.tv?"请连接移动宽带":"请连接移动宽带 Wi-Fi";
        if(!"mobile".equals(Node.carrier(a)))return "仅移动宽带可用";
        return "";
    }
    String note(){
        String message=unavailable();
        if(!message.isEmpty()||!Regional.migu(a))return message;
        if(a.areaResolving||!Regional.active(a,Node.wifi(a)))return "正在确认移动网络";
        if(queued)return "检测结束后自动加载";
        if(loading)return "正在加载咪咕频道";
        if(failed)return cached()?"更新失败，保留上次清单":"未能加载，请重试";
        return cached()?"已加入频道和备用线路":"等待加载";
    }
    // Never trust an old count alone when an on-disk file could be damaged.
    private boolean cached(){
        return hasCachedList && Regional.age(a,"migu")<=Regional.DAY;
    }
    // The player's existing foreground clock also covers an explicit enable
    // that occurs after the main six-hour review was already scheduled.
    void review(){
        if(SystemClock.elapsedRealtime()>=nextReview)refresh(failed);
    }
    private String address(){
        try{return CarrierDirectory.url("migu");}
        catch(IllegalArgumentException removed){return "";}
    }
    boolean canRetry(){return failed && Regional.migu(a) && unavailable().isEmpty()
            && Regional.active(a,Node.wifi(a)) && !a.areaResolving;}
    void cancel(){
        ticket++;
        loading=queued=failed=hasCachedList=false;
        nextReview=Long.MAX_VALUE;
        a.main.removeCallbacks(afterScan);
    }
    void set(boolean enabled){
        if(!a.canView())return;
        if(enabled){
            String reason=unavailable();
            if(!reason.isEmpty()){a.toast(reason);a.render();return;}
        }
        cancel();
        a.prefs().edit().putBoolean(Regional.MIGU,enabled).apply();
        version++;
        // Drop pending rows from the old selection without restarting a healthy decoder.
        a.catalog.apply(ChannelGuide.load(a),false,false);
        if(!enabled||a.areaResolving)return;
        if(!Regional.active(a,Node.wifi(a))){
            if(!a.areaLoading)a.areas.refresh(false);
            return;
        }
        refresh(false);
    }

    void refresh(boolean force){
        if(!a.canView() || loading || queued || !Regional.migu(a) || !unavailable().isEmpty())return;
        Network link=Node.wifi(a);
        if(!Regional.accepts(a,link,"migu")||a.areaResolving)return;
        failed=false;
        if(Node.busy){
            queued=true;
            a.main.postDelayed(afterScan,1000);
            a.render();
            return;
        }
        String scope=Regional.area(a).key(), address=address();
        if(address.isEmpty()){a.render();return;}
        int attempt=++ticket;
        loading=true;
        a.render();
        a.regionTask(()->{
            boolean success=false;
            try{
                if(current(attempt,link,scope,address)){
                    if(force || !Regional.fresh(a,"migu")){
                        byte[] data=a.readRegionalList(link,"migu");
                        if(current(attempt,link,scope,address))Regional.install(a,"migu",data);
                    }
                    success=current(attempt,link,scope,address);
                }
            }catch(IOException|RuntimeException ignored){ /* Keep a still-valid previous list. */ }
            boolean ok=success;
            boolean usable=ok || (attempt==ticket && !Regional.cached(a,"migu").isEmpty());
            a.main.post(()->{
                if(attempt!=ticket||!a.canView())return;
                loading=false;
                if(!current(attempt,link,scope,address)){
                    failed=true;nextReview=SystemClock.elapsedRealtime()+60000L;
                    a.render();return;
                }
                failed=!ok;hasCachedList=usable;
                nextReview=SystemClock.elapsedRealtime()+(ok?Math.max(0,3600000L-Regional.age(a,"migu")):900000L);
                if(ok){
                    version++;
                    a.acceptCatalog(ChannelGuide.load(a));
                }
                a.render();
            });
        });
    }
    private boolean current(int attempt,Network link,String region,String address){
        return attempt==ticket && Terms.ready(a) && scope() && region.equals(Regional.area(a).key())
                && Regional.accepts(a,link,"migu") && CarrierDirectory.has("migu")
                && address.equals(address());
    }
}
