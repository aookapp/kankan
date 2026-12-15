package app.kankantv.player;

import android.app.Activity;
import androidx.media3.common.text.Cue;
import android.app.AlertDialog;
import android.app.Dialog;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.res.Configuration;
import android.content.pm.ActivityInfo;
import android.os.*;
import android.net.Network;
import android.net.Uri;
import android.view.*;
import android.widget.*;
import java.io.IOException;
import java.util.*;
import app.kankantv.player.ChannelGuide.Channel;

/** A single playback surface survives panel changes and device rotation. */
public class LiveActivity extends Activity {
    static final int CHANNELS=0, MENU=1, LINES=2, GUIDE=3, SEARCH=4, PICTURE=5, PERSONAL=6, DIAL=7, SETTINGS=8;
    final Handler main=new Handler(Looper.getMainLooper());
    List<Channel> all=Collections.emptyList(), shown=Collections.emptyList();
    Channel channel;
    LiveSession session;
    boolean multiQuality;
    String videoFormat="";
    private VideoDecode decode;
    private LiveEngine.Deadline lineBudget;
    private String lastLineStation,lastLineId;
    private Boolean softwareDecoder;
    private boolean extensionDecoder,slowDecoder;
    private CaptionTracks captionTracks=CaptionTracks.EMPTY;
    private Catalog.Entry presented;
    GuideNow guide;
    PlayerStage player;
    Dialog chooser;
    QuietChecks quiet;
    final AreaLoader areas = new AreaLoader(this);
    final LiveRecovery recovery = new LiveRecovery(this);
    final InterruptionAdvance advance = new InterruptionAdvance(this);
    final AppUpdates updates = new AppUpdates(this);
    final PersonalChannels personal = new PersonalChannels(this);
    final PlaybackRefresh catalog = new PlaybackRefresh(this);
    private boolean viewing, picking, importing;
    private static final int PICK_PLAYLIST=73;
    private int importTicket;
    private Uri importUri;
    private AlertDialog confirmImport;
    boolean areaLoading, areaResolving, openingCatalog, firstCatalogSync;
    static final long FIRST_SYNC_MS=4000L, RESTORE_SYNC_MS=1600L;
    private boolean openingExpired;
    private final Runnable openingLimit=()->finishOpening(true);
    private final Runnable afterNumber=()->finishOpening(false);
    // A playlist download may still be reading when the user asks for a fresh region.
    private static final java.util.concurrent.ExecutorService REGION_LOOKUP=java.util.concurrent.Executors.newSingleThreadExecutor(
        r->{Thread worker=new Thread(r,"KankanAreaLookup");worker.setDaemon(true);return worker;});
    String areaStatus="";
    static final java.util.concurrent.ExecutorService AREA_IO=java.util.concurrent.Executors.newFixedThreadPool(
        2,r->{Thread worker=new Thread(r,"KankanRegion");worker.setDaemon(true);return worker;});
    TvPairing pairing;
    int generation, line, attempts;
    private final Set<String> attemptedLines=new HashSet<>();
    boolean tv, wide, simple, logos, fetching, foreground, paused, rendering, failed, buffering, waiting;
    boolean automatic, longConfirm, manualLandscape;
    private OrientationEventListener untilUpright;
    boolean favoritesOnly,upIncreases;
    private int numberKey=KeyEvent.KEYCODE_UNKNOWN;
    private String redTarget;
    private String undoId;
    private boolean restorePlaying;
    private int tuneIntent,undoIntent;
    private final Runnable expireHide=()->{clearUndo();if(chooser!=null)render();};
    int fallback;
    private final Set<String> openingLines=new HashSet<>();
    private boolean openingExhausted;
    private int openingIntent;
    String number="", message="正在打开直播";
    final Runnable tuneNumber=this::confirmNumber;
    final Runnable hideBadgeTask=()->hideBadge();
    // A temporary national fallback must not overwrite a missing local favourite.
    private boolean keepLastStation;
    private void hideBadge(){if(number.isEmpty())player.showNumber("");}
    private void announceStation(){
        if((!wide&&!player.clean)||channel==null||!number.isEmpty()||chooser!=null)return;
        int position=stationNumber(channel);
        if(position==0)return;
        player.announce(position,channel.name);
        main.removeCallbacks(hideBadgeTask);
        main.postDelayed(hideBadgeTask,simple?5000:2400);
    }
    final Runnable updateClock=new Runnable(){
        public void run(){
            if(canView()){
                if(Terms.online(LiveActivity.this)&&rendering&&!paused&&!buffering)
                    Broadband.playing(LiveActivity.this,presented);
                areas.review();
                if(AppConfig.onlineGuide(LiveActivity.this))LiveActivity.this.refreshGuide.run();
                render();main.postDelayed(this,60000);
            }
        }
    };
    final Runnable reconnect=()->{
        if(!canView()||!waiting||channel==null)return;
        if(!networkAvailable()){waitForNetwork();return;}
        Channel current=PlaybackRefresh.find(all,channel.id);
        if(current!=null)startChannel(current,automatic);
        else openLast();
    };

    void toast(String title){ Toast.makeText(this,title,Toast.LENGTH_SHORT).show(); }
    SharedPreferences prefs(){return Node.prefs(this);}
    @Override public void onCreate(Bundle state){
        super.onCreate(state);
        PlaybackWindow.prepare(getWindow());
        LauncherIcon.reconcile(this);
        picking=state!=null&&state.getBoolean("picking");
        manualLandscape=state!=null&&state.getBoolean("manualLandscape");
        tv=Node.tv(this);
        simple=prefs().getBoolean("simple",false);
        // Until 1.8, "simple" meant a favourites filter. Preserve existing installations.
        favoritesOnly=prefs().getBoolean("favoritesOnly",simple);
        if(!prefs().contains("favoritesOnly"))prefs().edit().putBoolean("favoritesOnly",favoritesOnly).apply();
        upIncreases=prefs().getBoolean("upIncreases",true);
        logos=prefs().getBoolean("stationLogos",false);
        quiet=new QuietChecks(this);
        wide=isWide(getResources().getConfiguration());
        player=new PlayerStage(this);
        setContentView(player);
        if(!autoOpen())reload();
        if(GuideNow.cached(this)||AppConfig.bundledGuide(this))readGuide(false);
    }
    private boolean isWide(Configuration config){
        return tv || config.orientation==Configuration.ORIENTATION_LANDSCAPE;
    }
    void enterLandscape(){
        if(tv||wide||!canView())return;
        if(Build.VERSION.SDK_INT>=24&&isInMultiWindowMode()){toast("请先退出分屏模式");return;}
        try{
            stopOrientationWatch();
            manualLandscape=true;
            setRequestedOrientation(ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE);
        }catch(IllegalStateException unsupported){manualLandscape=false;toast("请旋转手机切换横屏");}
    }
    void exitLandscape(){
        if(tv||(!wide&&!manualLandscape)||!canView())return;
        if(Build.VERSION.SDK_INT>=24&&isInMultiWindowMode()){toast("请先退出分屏模式");return;}
        manualLandscape=false;
        player.landscape.clear();
        try {
            // A user holding the phone sideways must be able to leave fullscreen
            // without the display rotating straight back into it.
            setRequestedOrientation(ActivityInfo.SCREEN_ORIENTATION_PORTRAIT);
            watchForUpright();
        }catch(IllegalStateException unavailable){toast("请将手机竖起");}
        player.update();
    }
    private void watchForUpright(){
        if(tv||untilUpright!=null||getRequestedOrientation()!=ActivityInfo.SCREEN_ORIENTATION_PORTRAIT)return;
        OrientationEventListener watcher=new OrientationEventListener(this){
            @Override public void onOrientationChanged(int angle){
                if(untilUpright!=this || !foreground || angle<0 || (angle>25 && angle<335))return;
                stopOrientationWatch();
                if(!manualLandscape && canView() && getRequestedOrientation()==ActivityInfo.SCREEN_ORIENTATION_PORTRAIT){
                    try{setRequestedOrientation(ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED);}
                    catch(IllegalStateException ignored){/* Some system windows have a fixed orientation. */}
                }
            }
        };
        if(watcher.canDetectOrientation()){
            untilUpright=watcher;
            try{watcher.enable();}
            catch(RuntimeException unavailable){untilUpright=null;}
        }
    }
    private void stopOrientationWatch(){
        if(untilUpright!=null){untilUpright.disable();untilUpright=null;}
    }
    @Override public void onConfigurationChanged(Configuration config){
        super.onConfigurationChanged(config);
        player.applyReadability(config.screenWidthDp);
        boolean next=isWide(config);
        if(next!=wide){
            closePanels();
            wide=next;
            player.layoutMode(false);
        }else player.requestLayout();
        immersive();
    }
    @Override protected void onStart(){
        super.onStart();
        if(foreground)return;
        foreground=true;
        watchForUpright();
        if(autoOpen() && Terms.ready(this) && !Terms.reviewRegion(this))startViewing();
        else if(autoOpen())Terms.show(this);
    }
    boolean autoOpen(){return true;}
    boolean canView(){
        return foreground&&!isFinishing()&&!isDestroyed()&&Terms.ready(this)&&(viewing||!autoOpen());
    }
    void startViewing(){
        if(viewing||!foreground||isFinishing()||isDestroyed()||!Terms.ready(this))return;
        viewing=true;
        long openedAt=SystemClock.elapsedRealtime();
        areas.start();
        reload();
        main.postDelayed(updateClock,60000);
        beginOpening(openedAt);
        personal.refreshSaved();
        readImport();
        updates.enter();
    }
    private void beginOpening(long openedAt){
        String id=prefs().getString("lastStation","");
        // A known playable station, a personal list and offline playback never wait for IP.
        if(!areaResolving || !"all".equals(Node.profile(this)) ||
                PlaybackRefresh.find(shown,id)!=null || (id.isEmpty()&&!shown.isEmpty()&&shown.get(0).personal)){
            openLast();
            return;
        }
        openingCatalog=true;
        firstCatalogSync=id.isEmpty()&&!prefs().getBoolean("catalog.opened",false);
        long budget=firstCatalogSync?FIRST_SYNC_MS:RESTORE_SYNC_MS;
        main.postDelayed(openingLimit,Math.max(0,budget-(SystemClock.elapsedRealtime()-openedAt)));
        render();
    }
    void cancelOpening(){
        openingCatalog=firstCatalogSync=openingExpired=false;
        main.removeCallbacks(openingLimit);
        main.removeCallbacks(afterNumber);
    }
    // Only the initial, uncommitted selection may be delayed. A late catalogue
    // cannot preempt an already started decoder, even before its first frame.
    void finishOpening(boolean deadline){
        if(!openingCatalog||!canView())return;
        openingExpired|=deadline;
        if(!number.isEmpty())return;
        String id=prefs().getString("lastStation","");
        Channel ready=PlaybackRefresh.find(shown,id);
        // Fixed station numbers can put a national-only row before every local
        // row. Select the first actual match without changing any numbers.
        if(ready==null && id.isEmpty()){
            for(Channel item:shown){
                if(item.personal){ready=item;break;}
                for(Catalog.Entry e:item.sources){
                    if(e.operator!=null || "hn".equals(e.feed) || (e.feed!=null && e.feed.startsWith("local-"))){
                        ready=item;break;
                    }
                }
                if(ready!=null)break;
            }
        }
        if(!openingExpired&&ready==null)return;
        if(firstCatalogSync)prefs().edit().putBoolean("catalog.opened",true).apply();
        cancelOpening();
        if(ready==null)openLast(true);
        else {keepLastStation=false;startChannel(ready,true);}
    }
    void openLast(){openLast(false);}
    private void openLast(boolean temporary){
        if(!canView()||openingCatalog)return;
        keepLastStation=false;
        refreshChannels();
        if(shown.isEmpty()){
            boolean hidden=!HiddenChannels.items(this).isEmpty();
            boolean filter=OfficialBlocklist.enabled(this);
            channel=null;fail(hidden||filter?"暂无可见频道，请检查已屏蔽频道":"当前列表没有可用频道");
            if((hidden||filter||!AppConfig.subscriptions(this))&&!picking&&!importing&&importUri==null)showChannels();
            return;
        }
        String id=prefs().getString("lastStation","");
        Channel first=PlaybackRefresh.find(shown,id);
        if(first==null)first=shown.get(0);
        keepLastStation=!id.isEmpty()&&!first.matchesId(id)&&Regional.auto(this)&&"all".equals(Node.profile(this))
                && (temporary || !Regional.active(this,Node.wifi(this)));
        // A region timeout limits the wait, not the player's ability to recover.
        startChannel(first,!temporary || AppConfig.autoRegion(this));
    }
    @Override protected void onNewIntent(Intent intent){
        super.onNewIntent(intent);
        setIntent(intent);
        closePanels();
        if(!canView())return;
        if(openingCatalog)return;
        if(session==null||failed||paused)openLast();
        if(viewing){areas.reopen();personal.refreshSaved();}
    }
    @Override protected void onResume(){super.onResume();immersive();readImport();}
    @Override protected void onSaveInstanceState(Bundle state){
        state.putBoolean("picking",picking);
        state.putBoolean("manualLandscape",manualLandscape);
        super.onSaveInstanceState(state);
    }
    void immersive(){PlaybackWindow.hide(getWindow());}
    @Override public void onWindowFocusChanged(boolean focused){
        super.onWindowFocusChanged(focused);
        if(focused&&!isFinishing())immersive();
    }
    @Override protected void onStop(){
        foreground=viewing=false;
        cancelOpening();
        stopOrientationWatch();
        clearUndo();
        importTicket++;importing=false;
        if(confirmImport!=null)confirmImport.dismiss();
        catalog.reset();
        updates.stop();personal.stop();areas.stop();closePanels();
        main.removeCallbacks(updateClock);
        release();super.onStop();
    }
    @Override protected void onRestart(){super.onRestart();if(!autoOpen())reload();}
    @Override protected void onDestroy(){release();super.onDestroy();}

    void reload(){
        cancelOpening();
        catalog.reset();
        all=visibleCatalogue();
        channel=null;line=0;failed=false;message="正在打开直播";
        refreshChannels();
    }
    void regionTask(Runnable task){AREA_IO.execute(task);}
    private java.util.concurrent.Future<?> regionJob;
    void regionLookupTask(Runnable task){regionJob=REGION_LOOKUP.submit(task);}
    void cancelRegionLookup(){
        if(regionJob!=null)regionJob.cancel(true);
        regionJob=null;
    }
    byte[] readSubscription(Network n,String url) throws IOException {return SubscriptionReader.read(this,n,url);}
    void fetchBuiltins(Network n,Regional.Current current){Lists.refreshBuiltins(this,n,current);}
    void fetchDirectory(Network n,boolean force){Regional.updateDirectory(this,n,force);}
    void refreshArea(){areas.refresh(true);}
    Regional.Area readArea(Network network) throws Exception{return Regional.lookup(this,network);}
    byte[] readRegionalList(Network network,String id)throws IOException{return Regional.download(this,network,id);}
    boolean chooseArea(String code,String carrier){keepLastStation=false;return areas.choose(code,carrier,false);}
    void detectArea(){areas.choose("00","unknown",true);}
    void setMigu(boolean enabled){
        if(!canView()||!AppConfig.subscriptions(this)||!"mobile".equals(Node.carrier(this))||Node.busy)return;
        prefs().edit().putBoolean(Regional.MIGU,enabled).apply();
        applySelection();
        areas.refresh(false);
    }

    public boolean setOfficialBlocklist(boolean enabled){
        if(!canView()||!OfficialBlocklist.setEnabled(this,enabled))return false;
        clearNumber();
        keepLastStation=false;
        if(pairing!=null)pairing.close();
        if(Node.busy&&!Node.syncing)Node.cancel();
        // Apply the selection immediately, even while the settings panel is open.
        // PlaybackRefresh keeps the actual decoding session until the next tune.
        catalog.apply(ChannelGuide.load(this),false,false);
        return true;
    }

    void switchCatalog(boolean networkChanged){
        if(!canView())return;
        if(networkChanged)cancelOpening();
        if(networkChanged)catalog.apply(ChannelGuide.load(this),true,false);
        else acceptCatalog(ChannelGuide.load(this));
    }
    void applySelection(){
        cancelOpening();
        keepLastStation=false;
        catalog.apply(ChannelGuide.load(this),false,true);
    }
    void areaSelectionChanged(){
        if(pairing!=null)pairing.close();
        clearNumber();
        // A change of region affects future tunes, not the current live decoder.
        catalog.apply(ChannelGuide.load(this),false,false);
    }
    void acceptCatalog(List<Channel> fresh){catalog.offer(fresh);}

    void refreshChannels(){
        List<Channel> saved=favoritesOnly?ChannelGuide.filter(this,all,"","",true):Collections.emptyList();
        shown=saved.isEmpty()?all:saved;
        render();
    }
    int stationNumber(Channel item){
        return StationNumbers.number(shown,item);
    }
    void setUpIncreases(boolean on){
        upIncreases=on;
        prefs().edit().putBoolean("upIncreases",on).apply();
        render();
    }
    void verticalTune(boolean up){step(up==upIncreases?1:-1);}
    void quickHide(){
        if(channel!=null)hideStation(channel);
    }
    boolean canUndoHide(){return undoId!=null&&HiddenChannels.contains(this,undoId);}
    private void clearUndo(){
        main.removeCallbacks(expireHide);
        undoId=null;restorePlaying=false;
        if(player!=null)player.clearUndo();
    }
    boolean undoHide(){
        if(!canView()||!canUndoHide())return false;
        String id=undoId;
        boolean back=restorePlaying&&undoIntent==tuneIntent;
        clearNumber();clearUndo();
        if(chooser!=null&&shown.isEmpty())dismissPanel();
        HiddenChannels.restore(this,id);
        catalog.reset();
        List<Channel> latest=visibleCatalogue();
        Channel target=PlaybackRefresh.find(latest,id);
        if(back&&target!=null){
            all=latest;refreshChannels();
            if(shown.contains(target)){choose(target);return true;}
        }
        catalog.apply(latest,false,false);
        return true;
    }
    List<Channel> visibleCatalogue(){
        return HiddenChannels.visible(this,StationNumbers.assign(this,ChannelGuide.load(this)));
    }
    void hideStation(Channel item){
        if(!canView()||item==null||HiddenChannels.contains(this,item.id))return;
        boolean current=channel!=null&&channel.id.equals(item.id);
        List<Channel> before=shown;
        int old=PlaybackRefresh.index(before,item.id);
        clearUndo();
        HiddenChannels.hide(this,item);
        undoId=item.id;restorePlaying=current;undoIntent=tuneIntent;
        if(item.matchesId(prefs().getString("lastStation","")))keepLastStation=false;
        // The visible rows, remote pairing and any in-flight number must change together.
        clearNumber();catalog.reset();
        if(pairing!=null)pairing.close();
        dismissPanel();
        if(current){
            release();channel=null;
            all=visibleCatalogue();refreshChannels();
            for(int i=1;old>=0&&i<before.size();i++){
                Channel next=PlaybackRefresh.find(shown,before.get((old+i)%before.size()).id);
                if(next!=null){startChannel(next,true);break;}
            }
            if(channel==null)openLast();
        }else catalog.apply(ChannelGuide.load(this),false,false);
        if(current)clearNumber();
        player.offerUndo(item.name,current&&channel!=null?channel.name:"");
        main.postDelayed(expireHide,simple?15000L:8000L);
        render();
    }
    void restoreStation(String id){
        if(!canView())return;
        if(id==null||id.equals(undoId))clearUndo();
        if(id==null)HiddenChannels.restoreAll(this);
        else HiddenChannels.restore(this,id);
        if(pairing!=null)pairing.close();
        catalog.apply(ChannelGuide.load(this),false,false);
        render();
    }
    void favorite(Channel item){
        if(item==null)return;
        ChannelGuide.toggleFavorite(this,item);
        refreshChannels();
    }
    void toggleSimple(){
        simple=!simple;
        prefs().edit().putBoolean("simple",simple).putBoolean("favoritesOnly",favoritesOnly).apply();
        player.applyReadability();
        render();
    }
    void toggleFavoritesOnly(){
        favoritesOnly=!favoritesOnly;
        prefs().edit().putBoolean("favoritesOnly",favoritesOnly).apply();
        clearNumber();
        if(pairing!=null)pairing.close();
        refreshChannels();
        if(favoritesOnly&&shown==all)toast("没有可用的收藏，暂时显示全部频道");
        if(favoritesOnly&&channel!=null&&!shown.isEmpty()&&stationNumber(channel)==0)choose(shown.get(0));
    }
    private String pictureId(){return channel==null?null:channel.id;}
    PictureMode pictureMode(){return PictureMode.get(this,wide,pictureId());}
    boolean channelPicture(){return PictureMode.overridden(this,wide,pictureId());}

    void rememberPicture(boolean local){
        if(!canView()||channel==null)return;
        if(local)PictureMode.set(this,wide,pictureId(),pictureMode(),true);
        else PictureMode.reset(this,wide,pictureId());
        player.refreshPicture();
        render();
    }
    void setPicture(PictureMode mode,boolean announce){
        if(!canView()||mode==null)return;
        PictureMode.set(this,wide,pictureId(),mode,channelPicture());
        player.refreshPicture();
        if(announce){
            clearNumber();
            player.showNumber(mode.label);
            main.postDelayed(hideBadgeTask,1400);
        }
        render();
    }
    private Catalog.Entry currentSource(){
        return channel==null||line<0||line>=channel.sources.size()?null:channel.sources.get(line);
    }
    public int lineTimeoutSeconds(){return LiveEngine.startupSeconds(this);}
    public void selectLineTimeout(int seconds){
        if(!canView() || !LiveEngine.validTimeout(seconds) || seconds==lineTimeoutSeconds())return;
        prefs().edit().putInt("lineTimeoutSeconds",seconds).apply();
        render();
    }
    public String lineLabel(){return lineLabel(line);}
    public String lineLabel(int index){
        if(channel==null || index<0 || index>=channel.sources.size())return "";
        return channel.sources.get(index).sourceClass.label+" · "+(index+1)+"/"+channel.sources.size();
    }
    private void announceLine(Catalog.Entry source){
        boolean switched=lastLineStation!=null && channel.matchesId(lastLineStation) && !source.id.equals(lastLineId);
        lastLineStation=channel.id;lastLineId=source.id;
        if(!switched || channel.sources.size()<2 || !number.isEmpty() || chooser!=null || player.landscape.visible())return;
        player.announceLine(lineLabel());
        main.removeCallbacks(hideBadgeTask);
        main.postDelayed(hideBadgeTask,simple?3600:2000);
    }
    public CaptionTracks captions(){return captionTracks;}
    public void selectCaption(String id){
        Catalog.Entry source=currentSource();
        if(!canView() || source==null || !captionTracks.available() || !captionTracks.accepts(id)
                || captionTracks.selected.equals(id))return;
        CaptionTracks.choose(this,source.id,id);
        captionTracks=captionTracks.withSelection(id);
        player.clearCaptions();
        if(session!=null && !paused)session.caption(id);
        render();
    }
    public VideoDecode.Mode decodeMode(){
        Catalog.Entry source=currentSource();
        return VideoDecode.get(this,source==null?null:source.id);
    }
    public String decoderStatus(){
        if(paused)return "已暂停";
        if(softwareDecoder==null)return rendering&&!buffering?"未检测到视频解码器":"等待画面";
        if(!softwareDecoder)return "正在硬解";
        if(slowDecoder)return "软解偏慢，可换线路";
        return extensionDecoder?"正在软解 · FFmpeg":"正在软解";
    }
    public void selectDecoder(VideoDecode.Mode mode){
        Catalog.Entry source=currentSource();
        if(!canView() || source==null || mode==null || mode==decodeMode())return;
        VideoDecode.set(this,source.id,mode);
        restartVideo();
    }
    public boolean compatibleDisplay(){
        Catalog.Entry source=currentSource();
        return source!=null && (session!=null?player.usingTexture():DisplayChoice.preferTexture(this,source.id,tv));
    }
    public void setCompatibleDisplay(boolean value){
        Catalog.Entry source=currentSource();
        if(!canView()||source==null||value==compatibleDisplay())return;
        DisplayChoice.choose(this,source.id,value);
        restartVideo();
    }
    private void restartVideo(){
        advance.manual();
        tuneIntent++;automatic=false;attempts=0;
        player.discardPicture();
        if(paused){
            release();paused=true;message="已暂停";render();return;
        }
        playLine(line);
    }
    private boolean matchesPlayingSource(String station,Catalog.Entry source){
        Catalog.Entry current=currentSource();
        return current!=null && source.id.equals(current.id)
                && (channel.matchesId(station) || PlaybackRefresh.sameStream(source,current));
    }
    private boolean fallbackDisplay(String station,Catalog.Entry source,String reason,boolean recovering){
        if(!player.usingTexture() || !matchesPlayingSource(station,source)
                || (lineBudget!=null && lineBudget.expiredBeforeStart(SystemClock.elapsedRealtime())))return false;
        if(!"开播超时".equals(reason) && !"无法启动播放器".equals(reason)
                && !"此设备暂时无法启动播放器".equals(reason) && !reason.startsWith("设备解码失败"))return false;
        DisplayChoice.failed(this,source.id);
        toast("兼容显示不可用，已恢复标准显示");
        openLine(line,recovering,false);
        return true;
    }

    void selectQuality(StreamQuality quality){
        if(!canView()||session==null||!multiQuality||quality==null)return;
        StreamQuality.set(this,quality);
        session.quality(quality);
        render();
    }
    String videoDescription(){
        return !videoFormat.isEmpty()?videoFormat:player.resolution();
    }
    void toggleLogos(){
        logos=!logos;
        prefs().edit().putBoolean("stationLogos",logos).apply();
        render();
    }
    void setCommunity(boolean allowed){
        ReportSync.setEnabled(this,allowed);
        if(allowed && rendering && !paused && !buffering){
            quiet.stop();
            quiet.stable();
        }
        render();
    }
    boolean changeSource(String id){
        if(!canView())return false;
        if(Node.busy){toast("请等待当前检测完成");return false;}
        if(id.equals("custom") && Lists.localPlayback(this).isEmpty()){
            toast("暂无本省列表，请先在链接检测中选择省份或导入");return false;
        }
        if(id.equals("extra") && Lists.one(this,"extra").isEmpty()){
            toast("尚未导入扩展列表");return false;
        }
        if(!id.equals(Node.profile(this))){
            areas.cancel();
            keepLastStation=false;
            if(pairing!=null)pairing.close();
            release();
            prefs().edit().putString("profile",id).remove("ended.http").remove("last.http")
                .remove(ReportSync.TIME).apply();
            reload();openLast();areas.refresh(false);
        }
        return true;
    }

    private long nextGuideCheck;
    private final Runnable refreshGuide=()->{
        if(!autoOpen()||!canView()||!rendering||paused||buffering||fetching||!GuideNow.due(this))return;
        if(SystemClock.elapsedRealtime()<nextGuideCheck||Node.viewNetwork(this)==null)return;
        nextGuideCheck=SystemClock.elapsedRealtime()+15*60*1000L;
        readGuide(true,true);
    };
    void readGuide(boolean online){readGuide(online,false);}
    void readGuide(boolean online,boolean silent){
        if(online && (!canView()||!AppConfig.onlineGuide(this)||fetching))return;
        if(online){fetching=true;render();}
        android.content.Context app=getApplicationContext();
        new Thread(()->{
            try {
                GuideNow next=online?GuideNow.refresh(app):GuideNow.load(app);
                runOnUiThread(()->{
                    if(online)fetching=false;
                    if(isDestroyed()||isFinishing()||(!online&&guide!=null))return;
                    guide=next;render();
                    if(online && foreground && !silent)toast("节目单已更新");
                });
            }catch(IOException e){
                if(online)runOnUiThread(()->{
                    fetching=false;
                    if(foreground){render();if(!silent)toast("无法更新，已保留原有节目单");}
                });
            }
        },"KankanGuide").start();
    }
    void openDetector(){
        if(!canView())return;
        areas.cancel();closePanels();release();startActivity(new Intent(this,MainActivity.class));
    }
    void importPlaylist(){
        if(!canView()||picking||importing||confirmImport!=null)return;
        if(Node.busy){toast("请先结束正在进行的检测");return;}
        closePanels();
        Intent pick=new Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
            .setType("*/*").addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        picking=true;
        try{startActivityForResult(pick,PICK_PLAYLIST);}
        catch(android.content.ActivityNotFoundException|SecurityException unavailable){
            picking=false;toast("没有可用的文件选择器");offerImport();
        }
    }
    @Override protected void onActivityResult(int request,int result,Intent data){
        super.onActivityResult(request,result,data);
        if(request!=PICK_PLAYLIST)return;
        picking=false;
        Uri uri=result==RESULT_OK&&data!=null?data.getData():null;
        if(uri==null||!"content".equals(uri.getScheme())){offerImport();return;}
        // A picker may deliver its callback before this activity is started again.
        importUri=uri;
        readImport();
    }
    private void offerImport(){
        if(canView()&&shown.isEmpty()&&!importing&&!picking)showChannels();
    }
    private void readImport(){
        if(importUri==null||importing||!canView())return;
        Uri uri=importUri;importUri=null;
        int ticket=++importTicket;importing=true;
        regionTask(()->{
            try{
                byte[] bytes=Node.read(getContentResolver().openInputStream(uri));
                int count=Node.parse(bytes).size();
                main.post(()->{
                    if(ticket!=importTicket||!canView())return;
                    importing=false;
                    dismissPanel();
                    AlertDialog dialog=new AlertDialog.Builder(this).setTitle("导入本地 M3U？")
                        .setMessage("共 "+count+" 条有效线路，将替换原有导入列表。请仅导入有权观看的内容。")
                        .setNegativeButton("取消",null)
                        .setPositiveButton("确认导入",(d,w)->{
                            if(ticket!=importTicket||!canView())return;
                            areas.cancel();
                            try{Lists.saveExtra(this,bytes);imported();}
                            catch(IOException|RuntimeException e){toast("导入失败，已保留原列表");}
                        }).create();
                    confirmImport=dialog;
                    dialog.setOnDismissListener(d->{
                        if(confirmImport==dialog){confirmImport=null;offerImport();}
                    });
                    PlaybackWindow.show(dialog);
                });
            }catch(IOException|RuntimeException e){
                main.post(()->{
                    if(ticket!=importTicket||!canView())return;
                    importing=false;toast("无法读取有效的 M3U，已保留原列表");offerImport();
                });
            }
        });
    }
    private void imported(){
        areas.cancel();catalog.reset();closePanels();keepLastStation=false;
        if(session!=null){
            acceptCatalog(ChannelGuide.load(this));
            toast("已导入，换台时使用新列表");
        }else{reload();openLast();}
    }
    void pairPhone(){
        if(!tv||!canView())return;
        if(pairing!=null&&pairing.isOpen()){pairing.close();render();return;}
        dismissPanel();
        pairing=new TvPairing(this,shown,new TvPairing.Listener(){
            public Channel resolve(Channel item){
                if(!canView())return null;
                catalog.flush();
                return PlaybackRefresh.matchVisible(shown,item);
            }
            public void onSelect(Channel item){
                if(canView()){
                    dismissPanel();
                    if(stillPlaying(item))announceStation();else choose(item);
                }
            }
            public void onFavoritesChanged(){if(canView())refreshChannels();}
            public void onStateChanged(){if(foreground)render();}
            public void onImported(){if(canView())imported();}
            @Override public void onPersonalLink(String name,String url,boolean subscription){
                if(canView())personal.fromPhone(name,url,subscription);
            }
        });
        pairing.show();
    }
    void clearNumber(){
        if(openingCatalog&&!number.isEmpty())main.post(afterNumber);
        main.removeCallbacks(tuneNumber);main.removeCallbacks(hideBadgeTask);
        catalog.endNumber();
        number="";
        player.showNumber(number);
    }
    void confirmNumber(){
        if(number.isEmpty()||!canView())return;
        Channel selected=catalog.numbered(Integer.parseInt(number));
        clearNumber();
        if(selected==null){toast("当前没有这个台");return;}
        if(stillPlaying(selected)){announceStation();return;}
        choose(selected);
    }
    void choose(Channel item){
        if(!canView()||item==null||HiddenChannels.contains(this,item.id))return;
        tuneIntent++;
        keepLastStation=false;
        catalog.flush();
        Channel current=PlaybackRefresh.find(all,item.id);
        if(current==null){toast("该频道已移除，请重新选择");return;}
        startChannel(current,false);
    }
    void selectPersonal(Channel item,String source){
        if(!canView()||!item.personal||HiddenChannels.contains(this,item.id))return;
        int index=PlaybackRefresh.source(ChannelGuide.ranked(this,item),source);
        if(index<0)return;
        cancelOpening();
        tuneIntent++;
        keepLastStation=false;
        advance.manual();
        catalog.tuned();
        clearNumber();
        automatic=false;fallback=0;attempts=0;
        channel=item;
        playLine(index);announceStation();
    }
    void startChannel(Channel item,boolean auto){
        if(!canView()||HiddenChannels.contains(this,item.id))return;
        cancelOpening();
        advance.manual();
        catalog.tuned();
        clearNumber();
        automatic=auto;fallback=0;
        openingExhausted=false;openingLines.clear();openingIntent=tuneIntent;
        channel=ChannelGuide.ranked(this,item);attempts=0;
        playLine(0);announceStation();
    }
    private boolean automaticStart(){
        return automatic && openingIntent==tuneIntent && !paused && !waiting && number.isEmpty()
                && AppConfig.autoRegion(this) && channel!=null && !channel.personal;
    }
    // A failed local station can have only local neighbours. Prefer a separate
    // national source before trying another provider-specific station.
    private boolean nextOpeningStation(){
        if(!automaticStart() || fallback>=2 || shown.isEmpty())return false;
        int at=PlaybackRefresh.index(shown,channel.id);
        Channel other=null;
        for(int i=1;i<=shown.size();i++){
            Channel next=shown.get((at+i)%shown.size());
            if(next.personal || next.matchesId(channel.id))continue;
            for(Catalog.Entry e:next.sources){
                if(openingLines.contains(e.id))continue;
                if(other==null)other=next;
                if(e.sourceClass==Catalog.SourceClass.NATIONAL)return tryOpeningStation(next,true);
            }
        }
        return other!=null && tryOpeningStation(other,false);
    }
    private boolean tryOpeningStation(Channel item,boolean national){
        Channel ranked=ChannelGuide.ranked(this,item);
        for(int i=0;i<ranked.sources.size();i++){
            Catalog.Entry e=ranked.sources.get(i);
            if(openingLines.contains(e.id) || (national && e.sourceClass!=Catalog.SourceClass.NATIONAL))continue;
            channel=ranked;fallback++;attempts=0;playLine(i);
            return true;
        }
        return false;
    }
    // Only after a failed cold tune, accept one late rescue from the new list.
    // Neither a same-size replacement nor a new local channel requires a key press.
    boolean recoverOpening(){
        if(!openingExhausted || !automaticStart())return false;
        // Consume the refresh even if there is nothing new. Never reopen dead
        // lines simply because a catalogue changed length or order.
        if(!failed || session!=null || chooser!=null || !networkAvailable() || shown.isEmpty())return true;
        Channel next=PlaybackRefresh.find(shown,channel.id);
        int index=next==null?-1:ChannelGuide.bestRemaining(this,next,openingLines);
        if(index<0){
            for(Channel candidate:shown){
                if(candidate.personal)continue;
                boolean local=false;
                for(Catalog.Entry e:candidate.sources){
                    if((e.operator!=null || "hn".equals(e.feed))&&!openingLines.contains(e.id)){
                        local=true;break;
                    }
                }
                if(!local)continue;
                next=candidate;
                index=ChannelGuide.bestRemaining(this,next,openingLines);
                if(index>=0)break;
            }
        }
        if(index<0 || next==null)return true;
        openingExhausted=false;automatic=false;
        attemptedLines.clear();attemptedLines.addAll(openingLines);
        channel=next;attempts=1;
        playLine(index);
        return true;
    }
    boolean stillPlaying(Channel item){
        if(channel==null||!item.id.equals(channel.id)||session==null||!rendering||
                failed||paused||waiting||buffering||recovery.waiting())return false;
        // A healthy stream can outlive an ordinary link refresh. Repeating its
        // station number must still respect a newly enabled blocklist.
        Catalog.Entry source=currentSource();
        return source!=null && (item==channel || PlaybackRefresh.source(item,source.id)>=0
            || !OfficialBlocklist.active(this).filter(Collections.singletonList(source)).isEmpty());
    }
    void step(int delta){
        if(!canView())return;
        clearNumber();
        keepLastStation=false;
        catalog.flush();
        Channel next=catalog.adjacent(delta);
        if(next==null){showChannels();return;}
        if(stillPlaying(next)){announceStation();return;}
        choose(next);
    }
    private void rememberStation(){
        String last=prefs().getString("lastStation","");
        if(channel==null||channel.id.equals(last))return;
        SharedPreferences.Editor edit=prefs().edit().putString("lastStation",channel.id);
        if(!last.isEmpty()&&!channel.matchesId(last))edit.putString("previousStation",last);
        edit.apply();
    }
    private Channel lastChoice(){
        String id=prefs().getString("previousStation","");
        return id.isEmpty()||channel!=null&&channel.matchesId(id)?null:PlaybackRefresh.find(shown,id);
    }
    boolean hasLastChannel(){return lastChoice()!=null;}
    void lastChannel(){
        if(!canView())return;
        Channel previous=lastChoice();
        if(previous==null){toast("暂无上次观看的频道");return;}
        choose(previous);
    }
    void retryCurrent(){
        if(!canView()||channel==null||(!failed&&!advance.counting()))return;
        String station=channel.id;
        String source=channel.sources.get(line).id;
        advance.manual();
        if(!selectLine(station,source) && channel!=null && channel.id.equals(station)){
            Channel current=PlaybackRefresh.find(shown,station);
            if(current!=null)choose(current);
        }
    }
    void togglePlay(){
        if(!canView())return;
        keepLastStation=false;
        if(channel==null){showChannels();return;}
        tuneIntent++;
        if(recovery.waiting()){
            release();paused=true;message="已暂停";render();return;
        }
        if(paused||session==null){
            catalog.flush();
            Channel latest=PlaybackRefresh.find(all,channel.id);
            if(latest==null){toast("该频道已移除，请重新选择");showChannels();return;}
            if(latest!=channel){startChannel(latest,false);return;}
            if(session==null){attempts=0;automatic=false;playLine(line);return;}
        }
        advance.clear();
        paused=!paused;
        buffering=!paused;
        quiet.stop();
        if(paused){player.clearCaptions();softwareDecoder=null;recovery.buffering();message="已暂停";session.pause();}
        else{rendering=false;player.holdPicture();message="正在缓冲";session.resume();}
        render();
    }
    void changeLine(int delta){
        if(!canView())return;
        clearNumber();
        keepLastStation=false;
        if(channel==null)return;
        catalog.flush();
        Channel latest=PlaybackRefresh.find(all,channel.id);
        if(latest==null){toast("该频道已移除，请重新选择");return;}
        if(latest!=channel){tuneIntent++;startChannel(latest,false);return;}
        if(channel.sources.size()<=1)return;
        tuneIntent++;
        advance.manual();
        automatic=false;attempts=0;playLine((line+delta+channel.sources.size())%channel.sources.size());
    }
    boolean selectLine(String station,String source){
        if(!canView())return false;
        keepLastStation=false;
        catalog.flush();
        if(channel!=null&&channel.id.equals(station)){
            Channel latest=PlaybackRefresh.find(all,station);
            int i=PlaybackRefresh.source(latest,source);
            if(i>=0){
                if(latest!=channel||i!=line||failed||paused){
                    advance.manual();
                    tuneIntent++;channel=latest;automatic=false;attempts=0;playLine(i);
                }
                return true;
            }
        }
        toast("频道已切换，请重新选择线路");render();return false;
    }
    void waitForNetwork(){
        waiting=true;render();
        main.removeCallbacks(reconnect);main.postDelayed(reconnect,3000);
    }
    void render(){
        player.update();
        if(chooser instanceof PanelObserver)((PanelObserver)chooser).refresh();
    }
    interface PanelObserver {
        void refresh();
        default boolean showingRegion(){return false;}
    }
    Dialog createPanel(int screen) throws ReflectiveOperationException {
        // The offline Java-only test harness has no Compose classes.
        return (Dialog)Class.forName("app.kankantv.player.VsPanel")
            .getMethod("show",LiveActivity.class,int.class).invoke(null,this,screen);
    }
    void showChannels(){openPanel(CHANNELS);}
    void openDial(){openPanel(DIAL);}
    void quickMenu(){openPanel(MENU);}
    void openPanel(int screen){
        if(!canView()||chooser!=null)return;
        clearNumber();redTarget=null;
        advance.panelOpened();
        player.layoutMode(true);
        try{
            chooser=createPanel(screen);
            chooser.setOnDismissListener(d->{
                if(d!=chooser)return;
                chooser=null;
                player.layoutMode(false);
                catalog.flush();
                advance.panelClosed();
                if(foreground)immersive();
            });
        }catch(ReflectiveOperationException|LinkageError ex){
            player.layoutMode(false);
            advance.panelClosed();
            android.util.Log.e("Kankan","Player controls failed to open",ex);
            toast("无法打开播放菜单");
        }
    }
    void dismissPanel(){
        Dialog old=chooser;
        if(old==null)return;
        chooser=null;
        old.dismiss();
        player.layoutMode(false);
        catalog.flush();
        advance.panelClosed();
        if(foreground)immersive();
    }
    private void closePanels(){
        ProjectPage.dismiss(this);
        clearNumber();
        longConfirm=false;redTarget=null;numberKey=KeyEvent.KEYCODE_UNKNOWN;
        if(pairing!=null)pairing.close();
        dismissPanel();
    }
    @Override public void onBackPressed(){
        if(!canView()){finish();return;}
        if(chooser!=null){chooser.onBackPressed();return;}
        if(!number.isEmpty()){clearNumber();return;}
        if(advance.cancel())return;
        if(tv&&undoHide())return;
        if(!tv && (wide||manualLandscape) && !(Build.VERSION.SDK_INT>=24 && isInMultiWindowMode())){exitLandscape();return;}
        if(player.landscape.visible()&&!paused){player.landscape.hide();return;}
        if(player.clean){player.clean=false;player.layoutMode(false);return;}
        if(tv){leaveTelevision();return;}
        finish();
    }
    /** At the TV root, let Android decide whether to exit or move the task to the background. */
    @SuppressWarnings("deprecation")
    void leaveTelevision(){super.onBackPressed();}

    /** CH+/CH- and media next/previous keep their labels. Only directional input flips. */
    boolean handleTuneKey(KeyEvent event,boolean allowDigits){
        return handleTuneKey(event,allowDigits,false);
    }
    boolean handleTuneKey(KeyEvent event,boolean allowDigits,boolean browsing){
        if(!canView())return false;
        final int key=event.getKeyCode();
        if(key==KeyEvent.KEYCODE_MEDIA_PLAY||key==KeyEvent.KEYCODE_MEDIA_PAUSE||key==KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE){
            if(event.getAction()==KeyEvent.ACTION_UP&&!event.isCanceled()){
                boolean playing=session!=null&&!paused;
                if(key==KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE||playing==(key==KeyEvent.KEYCODE_MEDIA_PAUSE)){
                    togglePlay();
                    if(chooser==null&&wide&&!tv)player.landscape.reveal();
                }
            }
            return true;
        }
        if(key==KeyEvent.KEYCODE_LAST_CHANNEL){
            if(event.getAction()==KeyEvent.ACTION_DOWN&&event.getRepeatCount()==0&&!event.isCanceled()){
                if(!browsing)dismissPanel();
                lastChannel();
            }
            return true;
        }
        if(key==KeyEvent.KEYCODE_TV_ZOOM_MODE||key==KeyEvent.KEYCODE_ZOOM_IN||key==KeyEvent.KEYCODE_ZOOM_OUT){
            if(event.getAction()==KeyEvent.ACTION_DOWN&&event.getRepeatCount()==0&&!event.isCanceled()){
                dismissPanel();
                PictureMode[] modes=PictureMode.values();
                PictureMode mode=key==KeyEvent.KEYCODE_ZOOM_IN?PictureMode.COVER:
                    key==KeyEvent.KEYCODE_ZOOM_OUT?PictureMode.FIT:
                    modes[(pictureMode().ordinal()+1)%modes.length];
                setPicture(mode,true);
            }
            return true;
        }
        int delta;
        switch(key){
            case KeyEvent.KEYCODE_CHANNEL_UP:
            case KeyEvent.KEYCODE_MEDIA_NEXT: delta=1; break;
            case KeyEvent.KEYCODE_CHANNEL_DOWN:
            case KeyEvent.KEYCODE_MEDIA_PREVIOUS: delta=-1; break;
            case KeyEvent.KEYCODE_PAGE_UP: delta=upIncreases?1:-1; break;
            case KeyEvent.KEYCODE_PAGE_DOWN: delta=upIncreases?-1:1; break;
            default: delta=0;
        }
        int digit=key>=KeyEvent.KEYCODE_0&&key<=KeyEvent.KEYCODE_9?key-KeyEvent.KEYCODE_0:
            key>=KeyEvent.KEYCODE_NUMPAD_0&&key<=KeyEvent.KEYCODE_NUMPAD_9?key-KeyEvent.KEYCODE_NUMPAD_0:-1;
        if(delta==0 && (!allowDigits||digit<0))return false;
        if(event.getAction()==KeyEvent.ACTION_DOWN&&event.getRepeatCount()==0&&!event.isCanceled()){
            // Dismissing the panel may publish a downloaded list. The number
            // belongs to the rows shown at the first keypress, not the new order.
            List<Channel> visible=shown;
            if(!browsing||delta==0)dismissPanel();
            if(delta!=0){clearNumber();step(delta);}
            else if(number.length()<4){
                main.removeCallbacks(tuneNumber);
                if(number.isEmpty())catalog.beginNumber(visible);
                number+=Integer.toString(digit);
                Channel preview=catalog.numbered(Integer.parseInt(number));
                player.previewNumber(number,preview==null?"":preview.name);
                long delay=VsTvPlayback.confirmDelay(number.length());
                main.postDelayed(tuneNumber,simple&&delay>0?Math.max(4000,delay):delay);
            }
        }
        return true;
    }
    @Override public boolean dispatchKeyEvent(KeyEvent event){
        if(!canView())return super.dispatchKeyEvent(event);
        int key=event.getKeyCode();
        boolean down=event.getAction()==KeyEvent.ACTION_DOWN;
        boolean up=event.getAction()==KeyEvent.ACTION_UP;
        boolean select=key==KeyEvent.KEYCODE_DPAD_CENTER||key==KeyEvent.KEYCODE_ENTER||key==KeyEvent.KEYCODE_NUMPAD_ENTER;
        if(key==KeyEvent.KEYCODE_PROG_RED){
            if(down&&event.getRepeatCount()==0)
                redTarget=channel==null||event.isCanceled()?null:channel.id;
            if(up){
                String held=redTarget;redTarget=null;
                if(!event.isCanceled()&&channel!=null&&channel.id.equals(held))quickHide();
            }
            return true;
        }
        if((select||key==KeyEvent.KEYCODE_BACK)&&(numberKey==key||!number.isEmpty())){
            if(down&&event.getRepeatCount()==0){main.removeCallbacks(tuneNumber);numberKey=key;}
            if(up){
                numberKey=KeyEvent.KEYCODE_UNKNOWN;
                if(select&&!event.isCanceled())confirmNumber();else clearNumber();
            }
            return true;
        }
        if(key==KeyEvent.KEYCODE_DEL&&!number.isEmpty()){
            if(down&&event.getRepeatCount()==0){
                main.removeCallbacks(tuneNumber);
                number=number.substring(0,number.length()-1);
                if(number.isEmpty())clearNumber();
                else{
                    Channel preview=catalog.numbered(Integer.parseInt(number));
                    player.previewNumber(number,preview==null?"":preview.name);
                    main.postDelayed(tuneNumber,simple?4000:3000);
                }
            }
            return true;
        }
        if(select&&down&&event.getRepeatCount()==0)longConfirm=false;
        if(select&&down&&event.getRepeatCount()==1){
            longConfirm=true;quickMenu();return true;
        }
        if(select && longConfirm){if(up)longConfirm=false;return true;}
        if(key==KeyEvent.KEYCODE_MENU||key==KeyEvent.KEYCODE_SETTINGS){
            if(up&&!event.isCanceled())openPanel(key==KeyEvent.KEYCODE_SETTINGS?SETTINGS:MENU);
            return true;
        }
        if(handleTuneKey(event,true))return true;
        if(select){
            if(up&&!event.isCanceled()){
                if(failed&&channel!=null)retryCurrent();
                else showChannels();
            }
            return true;
        }
        if(key==KeyEvent.KEYCODE_DPAD_LEFT||key==KeyEvent.KEYCODE_DPAD_RIGHT){
            if(down&&event.getRepeatCount()==0)changeLine(key==KeyEvent.KEYCODE_DPAD_LEFT?-1:1);
            return true;
        }
        if(key==KeyEvent.KEYCODE_DPAD_UP||key==KeyEvent.KEYCODE_DPAD_DOWN){
            if(down&&event.getRepeatCount()==0&&!event.isCanceled())verticalTune(key==KeyEvent.KEYCODE_DPAD_UP);
            return true;
        }
        return super.dispatchKeyEvent(event);
    }
    LiveSession createEngine(LiveEngine.Listener events){return new LiveEngine(this,player.videoOutput(),events,decode,lineBudget);}
    boolean networkAvailable(){return Node.viewNetwork(this)!=null;}

    void playLine(int index){playLine(index,false);}
    void playLine(int index,boolean recovering){openLine(index,recovering,null);}

    // An output change stays on the same source. It must not reset recovery, record
    // another attempted line, or replace a viewer's pending tune.
    private void openLine(int index,boolean recovering,Boolean switchOutput){
        if(!canView()||channel==null||index<0||index>=channel.sources.size())return;
        if(!recovering && switchOutput==null){recovery.reset();advance.clear();}
        release(true); line=index;
        if(!networkAvailable()){fail(tv?"等待 Wi-Fi 或网线连接":"等待 Wi-Fi 连接");waitForNetwork();return;}
        Node.takePlayback();
        final int run=generation;
        final long started=SystemClock.elapsedRealtime();
        final Catalog.Entry activeSource=channel.sources.get(index);
        final String activeStation=channel.id;
        if(switchOutput==null || decode==null)decode=new VideoDecode(decodeMode());
        if(switchOutput==null || lineBudget==null || lineBudget.started())
            lineBudget=new LiveEngine.Deadline(started,lineTimeoutSeconds());
        if(switchOutput==null){
            if(attempts==0)attemptedLines.clear();
            attemptedLines.add(activeSource.id);
            if(automatic)openingLines.add(activeSource.id);
            attempts++;
            announceLine(activeSource);
        }
        message=recovering?"正在恢复直播":attempts==1?"正在连接":"正在重试";failed=false;buffering=true;render();
        try{
            player.useTexture(switchOutput!=null?switchOutput:DisplayChoice.preferTexture(this,activeSource.id,tv));
            session=createEngine(new LiveEngine.Listener(){
                boolean measured, switching;
                public void onPlaying(){onPlaying(true);}
                @Override public void onPlaying(boolean video){
                    if(run!=generation||!canView()||paused||switching)return;
                    if(!measured && video && player.usingTexture())
                        DisplayChoice.succeeded(LiveActivity.this,activeSource.id);
                    player.output(video);
                    advance.playing();
                    if(!measured){
                        measured=true;
                        presented=activeSource;
                        if(Terms.online(LiveActivity.this))Broadband.playing(LiveActivity.this,activeSource);
                        if(Terms.testing(LiveActivity.this))
                            ChannelGuide.played(LiveActivity.this,activeSource,(int)(SystemClock.elapsedRealtime()-started));
                        if(!keepLastStation)rememberStation();
                        if(autoOpen() && updates.enabled())main.post(()->{
                            if(canView() && generation==run && rendering && !buffering && !paused)updates.enter();
                        });
                    }
                    recovery.playing();
                    automatic=false;rendering=true;buffering=false;message="正在播放";render();

                    quiet.stable();
                    main.removeCallbacks(refreshGuide);
                    if(AppConfig.onlineGuide(LiveActivity.this))main.postDelayed(refreshGuide,6000);
                }
                public void onBuffering(){
                    if(run!=generation||!canView()||paused)return;
                    recovery.buffering();
                    quiet.stop();buffering=true;
                    if(rendering){advance.buffering();message="正在缓冲";}
                    render();
                }
                public void onSize(int w,int h){ onSize(w,h,1f); }
                @Override public void onSize(int w,int h,float par){
                    if(run!=generation||!canView()||w<=0||h<=0)return;
                    player.sizeVideo(w,h,par);
                    if(chooser!=null)render();
                }
                private boolean canSwitchOutput(){
                    return run==generation && canView() && !tv && !paused && switchOutput==null &&
                        !player.usingTexture() && matchesPlayingSource(activeStation,activeSource) &&
                        DisplayChoice.canTry(LiveActivity.this,activeSource.id);
                }
                @Override public void onLegacyUhd(){
                    if(switching || !canSwitchOutput())return;
                    switching=true;
                    main.post(()->{
                        switching=false;
                        if(canSwitchOutput())openLine(line,recovering,true);
                    });
                }
                @Override public void onCaptions(CaptionTracks available){
                    if(run!=generation || !canView() || paused || switching ||
                            !matchesPlayingSource(activeStation,activeSource) || available.equals(captionTracks))return;
                    if(!available.available() || CaptionTracks.OFF.equals(available.selected)
                            || !available.activeLabel.equals(captionTracks.activeLabel))player.clearCaptions();
                    captionTracks=available;
                    if(chooser!=null)render();
                }
                @Override public void onCues(List<Cue> cues){
                    if(run!=generation || !canView() || paused || switching ||
                            !matchesPlayingSource(activeStation,activeSource))return;
                    if(!captionTracks.available() || CaptionTracks.OFF.equals(captionTracks.selected))
                        player.clearCaptions();
                    else player.cues(cues);
                }
                @Override public View replaceDecoderOutput(View previous){
                    return player.videoOutput()==previous?player.replaceDecoderOutput():previous;
                }
                @Override public void onVideoDecoder(boolean software){onVideoDecoder(software,false);}
                @Override public void onVideoDecoder(boolean software,boolean extension){
                    if(run!=generation || !canView() || paused || switching ||
                            !matchesPlayingSource(activeStation,activeSource))return;
                    softwareDecoder=software;extensionDecoder=extension;slowDecoder=false;
                    if(chooser!=null)render();
                }
                @Override public void onSlowDecode(boolean automaticMode){
                    main.post(()->{
                        if(run!=generation || !canView() || paused || switching || !Boolean.TRUE.equals(softwareDecoder)
                                || !matchesPlayingSource(activeStation,activeSource))return;
                        slowDecoder=true;
                        // Manual trials and open menus stay on the selected line. A device
                        // limitation never changes network scores or chooses another station.
                        if(automaticMode && chooser==null && networkAvailable() && decodeMode()==VideoDecode.Mode.AUTO){
                            int other=ChannelGuide.bestRemaining(LiveActivity.this,channel,attemptedLines);
                            if(other>=0){playLine(other);return;}
                        }
                        if(chooser!=null)render();
                    });
                }
                @Override public void onDecoderReset(){
                    if(run!=generation || !canView() || paused)return;
                    softwareDecoder=null;
                    if(chooser!=null)render();
                }
                @Override public void onVideoFormat(String label){
                    if(run!=generation||!canView()||label.equals(videoFormat))return;
                    videoFormat=label;
                    if(chooser!=null)render();
                }
                @Override public void onQualityAvailable(boolean available){
                    if(run!=generation||!canView()||multiQuality==available)return;
                    multiQuality=available;
                    if(chooser!=null)render();
                }
                public void onFailure(String reason){
                    main.post(()->{
                        if(run!=generation||!canView())return;
                        if(paused){
                            // A decoder can retire just before a queued pause. Resume must
                            // create a fresh session, not send play to the retired decoder.
                            release();paused=true;message="已暂停";render();return;
                        }
                        if(LiveEngine.NETWORK_CHANGED.equals(reason)){
                            fail(reason);waitForNetwork();return;
                        }
                        boolean decoderFailed=reason.startsWith("设备解码失败");
                        if(!measured && !(decoderFailed && decode.retried())
                                && fallbackDisplay(activeStation,activeSource,reason,recovering))return;
                        if(recovery.interrupted(reason,activeSource,measured))return;
                        if((recovering&&!measured)||LiveEngine.AUDIO_INTERRUPTED.equals(reason)
                                ||(LiveEngine.FINISHED.equals(reason)&&(measured||!automaticStart()))){
                            fail(reason);return;
                        }
                        if(!decoderFailed && Terms.testing(LiveActivity.this))ChannelGuide.failed(LiveActivity.this,activeSource);
                        catalog.flush();
                        if(run!=generation)return;
                        Channel latest=PlaybackRefresh.find(all,channel.id);
                        if(latest==null&&!automaticStart()){fail("该频道已移除，请另选频道");return;}
                        int nextLine=latest==null?-1:ChannelGuide.bestRemaining(LiveActivity.this,latest,
                                automaticStart()?openingLines:attemptedLines);
                        if(nextLine>=0){
                            channel=latest;
                            playLine(nextLine);
                        }else if(automaticStart()){
                            if(!nextOpeningStation()){
                                openingExhausted=true;
                                fail(reason);
                            }
                        }else if(automatic && number.isEmpty() && fallback<Math.min(2,shown.size()-1)){
                            fallback++;
                            int next=(PlaybackRefresh.index(shown,channel.id)+1)%shown.size();
                            channel=ChannelGuide.ranked(LiveActivity.this,shown.get(next));
                            attempts=0;playLine(0);
                        }else fail(reason);
                    });
                }
            });
            session.play(activeSource);
            player.setKeepScreenOn(session!=null&&!paused);
        } catch(RuntimeException e){
            if(!fallbackDisplay(activeStation,activeSource,"此设备暂时无法启动播放器",recovering))
                fail("此设备暂时无法启动播放器");
        }
    }

    void release(){release(false);}
    private void release(boolean keepPicture){
        if(!keepPicture)advance.clear();
        recovery.cancel();
        captionTracks=CaptionTracks.EMPTY;
        generation++;presented=null;multiQuality=false;videoFormat="";softwareDecoder=null;main.removeCallbacks(reconnect);main.removeCallbacks(refreshGuide);
        quiet.stop();
        if(session!=null){session.release();session=null;}
        Node.watching=false;rendering=false;paused=false;buffering=false;waiting=false;
        player.stop(keepPicture);
    }
    void liveInterrupted(){
        release(advance.pending());
        failed=true;
        message="直播暂时中断";
        render();
    }
    void fail(String reason){
        release();failed=true;message=reason;render();
    }
}
