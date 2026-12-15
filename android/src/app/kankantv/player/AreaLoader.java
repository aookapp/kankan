package app.kankantv.player;

import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.NetworkRequest;
import android.os.Build;
import android.os.SystemClock;
import java.util.List;
import java.util.Objects;

/** Applies late region responses only to the active player and originating link. */
final class AreaLoader {
    private final LiveActivity a;
    private Network observed;
    private boolean observedVpn;
    private ConnectivityManager.NetworkCallback callback;
    private volatile int epoch;
    private long nextReview;
    private final Runnable check=this::networkChanged;
    private boolean retryForce, retryLookup;
    private final Runnable retry=()->refresh(retryForce,retryLookup);
    private Runnable secondLookup;
    private java.util.concurrent.FutureTask<Void> prefetch;
    AreaLoader(LiveActivity owner){a=owner;}

    void start(){
        if(!a.canView())return;
        observed=Node.viewNetwork(a);
        observedVpn=Node.vpn(a);
        if(observedVpn || (Regional.auto(a)&&!Regional.active(a,observed)))Regional.invalidate();
        callback=new ConnectivityManager.NetworkCallback(){
            @Override public void onAvailable(Network n){schedule();}
            @Override public void onLost(Network n){schedule();}
            @Override public void onCapabilitiesChanged(Network n,NetworkCapabilities caps){schedule();}
            private void schedule(){a.main.removeCallbacks(check);a.main.postDelayed(check,150);}
        };
        try{
            ConnectivityManager cm=a.getSystemService(ConnectivityManager.class);
            if(Build.VERSION.SDK_INT>=26)cm.registerDefaultNetworkCallback(callback,a.main);
            else if(Build.VERSION.SDK_INT>=24)cm.registerDefaultNetworkCallback(callback);
            else {
                NetworkRequest.Builder request=new NetworkRequest.Builder()
                    .removeCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
                    .addTransportType(NetworkCapabilities.TRANSPORT_VPN)
                    .addTransportType(NetworkCapabilities.TRANSPORT_WIFI);
                if(a.tv)request.addTransportType(NetworkCapabilities.TRANSPORT_ETHERNET);
                cm.registerNetworkCallback(request.build(),callback);
            }
        }
        catch(RuntimeException ignored){callback=null;}
        reopen();
    }
    void reopen(){refresh(true,false);}
    void cancel(){
        epoch++;
        a.cancelRegionLookup();
        a.migu.cancel();
        if(prefetch!=null){prefetch.cancel(true);prefetch=null;}
        a.areaLoading=a.areaResolving=false;
        a.main.removeCallbacks(retry);
        if(secondLookup!=null){a.main.removeCallbacks(secondLookup);secondLookup=null;}
    }
    void stop(){
        cancel();
        if(callback!=null){
            try{a.getSystemService(ConnectivityManager.class).unregisterNetworkCallback(callback);}
            catch(RuntimeException ignored){}
            callback=null;
        }
        a.main.removeCallbacks(check);
    }
    // The player already has a one-minute foreground clock. Do not register a
    // separate periodic background service just to refresh a programme source.
    void review(){
        if(!a.canView()||!a.autoOpen())return;
        if(!Objects.equals(observed,Node.viewNetwork(a))||observedVpn!=Node.vpn(a)){networkChanged();return;}
        if(observed!=null && !a.areaLoading && !a.paused && !a.buffering){
            if(SystemClock.elapsedRealtime()>=nextReview)refresh(false);
            else a.migu.review();
        }
    }
    void networkChanged(){
        if(!a.canView())return;
        Network current=Node.viewNetwork(a);
        boolean vpn=Node.vpn(a);
        if(Objects.equals(current,observed)&&observedVpn==vpn)return;
        observedVpn=vpn;
        cancel();
        observed=current;
        Regional.invalidate();
        a.switchCatalog(true);
        reopen();
        a.personal.refreshSaved();
    }
    boolean choose(String code,String carrier,boolean automatic){
        if(!a.canView()||!AppConfig.subscriptions(a))return false;
        if(automatic&&!Terms.online(a)){a.toast("请先允许按网络识别地区，或手动选择");return false;}
        if(Node.busy){a.toast("请先结束正在进行的检测");return false;}
        cancel();
        Network n=Node.wifi(a);
        if(automatic){
            if(!Regional.auto(a)||!"all".equals(Node.profile(a))){
                if(!Regional.enableAuto(a,n))return false;
            }
        }else if(!Regional.select(a,new Regional.Area(code,carrier),false,n,true))return false;
        refresh(true,automatic);
        a.areaSelectionChanged();
        return true;
    }
    void refresh(boolean force){refresh(force,force);}
    private void retry(boolean force,boolean lookup){
        retryForce=force;retryLookup=lookup;
        a.main.postDelayed(retry,1000);
    }
    private void refresh(boolean force,boolean lookup){
        cancel();
        if(!a.canView()||!AppConfig.subscriptions(a))return;
        nextReview=SystemClock.elapsedRealtime()+(Regional.migu(a)?3600000L:6*3600000L);
        String profile=Node.profile(a);
        if("extra".equals(profile) ||
                ("custom".equals(profile)&&Lists.file(a,Lists.importedId(a)).getBaseFile().exists())){
            status(false,"已使用本机导入的列表。");return;
        }
        if(Node.busy){retry(force,lookup);return;}
        Network n=Node.viewNetwork(a);
        if(n==null){
            status(false,a.tv?"请连接 Wi-Fi 或网线，连接后自动重试。":"请连接 Wi-Fi，连接后自动重试。");
            return;
        }
        int ticket=epoch;
        boolean areaProfile="all".equals(profile)||"custom".equals(profile);
        if(!n.equals(Node.wifi(a))||!areaProfile||!AppConfig.directory(a)){
            load(ticket,n,force,false);return;
        }
        if(Regional.auto(a)&&(lookup||Regional.needsLookup(a,n))){
            a.areaResolving=true;
            status(true,"正在识别地区…");
            resolve(ticket,n,force,lookup,true);
            if(!CarrierDirectory.ready()){
                prefetch=new java.util.concurrent.FutureTask<>(()->{
                    if(current(ticket,n)&&n.equals(Node.wifi(a)))a.fetchDirectory(n,force);
                },null);
                a.regionTask(prefetch);
            }
        }else load(ticket,n,force,true);
    }

    private void resolve(int ticket,Network n,boolean force,boolean lookup,boolean first){
        a.regionLookupTask(()->{
            if(!current(ticket,n)||!n.equals(Node.wifi(a))||!Terms.online(a))return;
            Regional.Area result=null;
            try{result=a.readArea(n);}catch(InterruptedException cancelled){Thread.currentThread().interrupt();}
            catch(Exception ignored){}
            Regional.Area value=result;
            a.main.post(()->{
                if(!current(ticket,n)||!n.equals(Node.wifi(a))||!a.canView()||!Regional.auto(a)||!Terms.online(a))return;
                boolean known=value!=null&&value.known()&&!"unknown".equals(value.carrier);
                boolean confirmed=Regional.active(a,n);
                if(!known&&first&&!confirmed){
                    secondLookup=()->{
                        secondLookup=null;
                        if(current(ticket,n)&&a.canView()&&Regional.auto(a)&&Terms.online(a))
                            resolve(ticket,n,force,lookup,false);
                    };
                    a.main.postDelayed(secondLookup,350);
                    return;
                }
                if(!known){
                    if(!confirmed || value!=null){
                        if(!Regional.select(a,new Regional.Area("00","unknown"),true,n,false)){
                            status(false,"正在检测，稍后重试。");retry(force,lookup);return;
                        }
                        Regional.invalidate();
                    }
                    a.areaResolving=false;
                    nextReview=SystemClock.elapsedRealtime()+60000L;
                    a.switchCatalog(false);
                    a.finishOpening(true);
                    load(ticket,n,force,Regional.active(a,n));
                    return;
                }
                if(!Regional.select(a,value,true,n,false)){
                    status(false,"正在检测，稍后重试。");retry(force,lookup);return;
                }
                a.areaResolving=false;
                // Use a confirmed cache immediately. A fresh list can arrive independently.
                a.switchCatalog(false);
                load(ticket,n,force,true);
            });
        });
    }

    private boolean current(int ticket,Network network){
        return ticket==epoch&&Terms.ready(a)&&AppConfig.subscriptions(a)&&network.equals(Node.viewNetwork(a));
    }

    private void load(int ticket,Network n,boolean force,boolean local){
        String scope=Regional.area(a).key();
        String profile=Node.profile(a);
        boolean vpn=Node.vpn(a);
        Regional.Current valid=()->current(ticket,n)&&vpn==Node.vpn(a)&&profile.equals(Node.profile(a))&&Regional.area(a).key().equals(scope);
        boolean awaiting=a.openingCatalog;
        java.util.concurrent.FutureTask<Void> directory=prefetch;
        status(true,"正在更新频道…");
        a.regionTask(()->{
            if(!valid.valid())return;
            if(!vpn&&AppConfig.directory(a)&&(local||"all".equals(profile))){
                if(directory==null)a.fetchDirectory(n,force);
                else {
                    // The first install started the independent directory request alongside IP lookup.
                    try{directory.get();}
                    catch(InterruptedException stopped){Thread.currentThread().interrupt();return;}
                    catch(java.util.concurrent.CancellationException stopped){return;}
                    catch(java.util.concurrent.ExecutionException unavailable){/* Keep the last good directory. */}
                }
            }
            if(!valid.valid())return;
            // Do not hold local or national startup behind an optional network request.
            if(local && !vpn && Regional.migu(a))a.main.post(()->{
                if(valid.valid() && a.canView())a.migu.refresh(force);
            });
            String result=vpn?"VPN 已连接，使用全国频道。":local?Regional.refresh(a,n,force,id->a.readRegionalList(n,id),valid,false):
                (AppConfig.directory(a)&&"all".equals(profile)?"未能确定地区，请手动选择省份与运营商。":"");
            // Do not hold the first tune behind national lists, guide data or quality scores.
            if(awaiting && local && valid.valid()){
                a.main.post(()->{
                    if(!a.openingCatalog||!valid.valid()||!a.canView())return;
                    a.switchCatalog(false);
                    a.finishOpening(true);
                });
            }
            if(force&&valid.valid())a.fetchBuiltins(n,valid);
            if((!force||"custom".equals(profile))&&valid.valid())OfficialBlocklist.refresh(a,n,valid);
            if(!valid.valid())return;
            long policy=OfficialBlocklist.version();
            int supplement=a.migu.version();
            List<PersonalFeeds.Item> personal=PersonalFeeds.items(a);
            String primary=PersonalLineup.primary(a,personal);
            List<ChannelGuide.Channel> fresh=ChannelGuide.load(a);
            a.main.post(()->{
                if(!valid.valid()||!a.canView())return;
                // A subscription edit can commit between loading the region and the UI handoff.
                a.acceptCatalog(personal==PersonalFeeds.items(a) && primary.equals(PersonalLineup.primary(a,personal))
                        && policy==OfficialBlocklist.version() && supplement==a.migu.version()?fresh:ChannelGuide.load(a));
                if(result.contains("未取得")||result.contains("暂不可用")||result.contains("失败"))
                    nextReview=SystemClock.elapsedRealtime()+900000L;
                status(false,result);
            });
            if(!vpn&&valid.valid())NearbyQuality.refresh(a,n,valid);
        });
    }
    private void status(boolean loading,String text){
        a.areaLoading=loading;a.areaStatus=text;
        if(!loading){
            a.areaResolving=false;
            a.finishOpening(true);
        }
        a.render();
    }
}
