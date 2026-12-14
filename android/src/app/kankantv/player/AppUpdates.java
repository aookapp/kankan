package app.kankantv.player;

import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageInfo;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.Uri;
import android.os.Build;
import android.provider.Settings;
import androidx.core.content.FileProvider;
import java.io.File;
import java.io.FileNotFoundException;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import org.json.JSONException;
import org.json.JSONObject;

/** Foreground checks and user-initiated self-updates. No background service. */
final class AppUpdates {
    enum State { IDLE, CHECKING, CURRENT, NEW, UNSUPPORTED, MISSING, UNREACHABLE, DOWNLOADING, READY, VERIFYING, INVALID }
    static final long DAY=86400000L;
    private static final String AUTO="appUpdate.auto", LAST="appUpdate.last", OFFER="appUpdate.offer",
            PUBLISHER="appUpdate.publisher", SAVED="appUpdate.received";
    private static final ExecutorService IO=Executors.newSingleThreadExecutor(r->{
        Thread t=new Thread(r,"KankanUpdates");t.setDaemon(true);return t;
    });
    private final LiveActivity owner;
    private int epoch;
    private boolean automaticRequest;
    private AtomicBoolean cancel;
    private File verified;
    private boolean loaded;
    State state=State.IDLE;
    UpdatePackage.Info info;

    AppUpdates(LiveActivity owner){this.owner=owner;}

    boolean enabled(){return !AppConfig.updateBase(owner).isEmpty();}
    boolean automatic(){return enabled() && owner.prefs().getBoolean(AUTO,true);}
    boolean busy(){return state==State.CHECKING||state==State.DOWNLOADING||state==State.VERIFYING;}
    boolean offered(){return info!=null && info.minSdk<=Build.VERSION.SDK_INT && enabled();}
    boolean ready(){return verified!=null && verified.isFile() && offered();}
    private void render(){
        if(owner.canView() && owner.chooser!=null)owner.render();
    }
    String currentVersion(){
        try{return owner.getPackageManager().getPackageInfo(owner.getPackageName(),0).versionName;}
        catch(Exception unavailable){return "";}
    }
    @SuppressWarnings("deprecation")
    private long installed(){
        try{
            PackageInfo app=owner.getPackageManager().getPackageInfo(owner.getPackageName(),0);
            return Build.VERSION.SDK_INT>=28 ? app.getLongVersionCode() : app.versionCode;
        }catch(Exception unavailable){return Long.MAX_VALUE;}
    }
    static boolean due(long now,long last){return last<=0 || now<last || now-last>=DAY;}

    static State compare(UpdatePackage.Info release,long installed,int sdk){
        if(release.versionCode<=installed)return State.CURRENT;
        return release.minSdk>sdk?State.UNSUPPORTED:State.NEW;
    }

    static String encode(UpdatePackage.Info release) throws JSONException {
        return new JSONObject().put("schema",1).put("packageName",release.packageName)
            .put("versionCode",release.versionCode).put("versionName",release.versionName)
            .put("minSdk",release.minSdk).put("apk",release.apk).put("size",release.size)
            .put("sha256",release.sha256).put("notes",release.notes).toString();
    }

    private void load(){
        if(!enabled())return;
        if(loaded){
            if(info==null || busy())return;
            final long last=owner.prefs().getLong(SAVED,0);
            final long age=System.currentTimeMillis()-last;
            if(age>=0 && age<7*DAY)return;
            info=null;verified=null;state=State.IDLE;
        }
        loaded=true;
        SharedPreferences p=owner.prefs();
        if(!AppConfig.updateBase(owner).equals(p.getString(PUBLISHER,""))){
            p.edit().putString(PUBLISHER,AppConfig.updateBase(owner)).remove(OFFER).remove(LAST).remove(SAVED).apply();
            return;
        }
        String text=p.getString(OFFER,"");
        if(text.isEmpty())return;
        try{
            UpdatePackage.Info previous=UpdatePackage.parse(text.getBytes(StandardCharsets.UTF_8),owner.getPackageName());
            long time=p.getLong(SAVED,0),now=System.currentTimeMillis();
            if(time>now || now-time>=7*DAY || compare(previous,installed(),Build.VERSION.SDK_INT)!=State.NEW){
                p.edit().remove(OFFER).remove(SAVED).remove(LAST).apply();return;
            }
            info=previous;
            state=State.NEW;
        }catch(IOException|RuntimeException ignore){
            p.edit().remove(OFFER).remove(SAVED).remove(LAST).apply();
        }
    }

    void enter(){
        if(!enabled() || !owner.canView())return;
        load();
        // Give startup, local network identification and the decoder first use of the link.
        if(owner.channel!=null && !owner.rendering)return;
        if(!automatic() || !due(System.currentTimeMillis(),owner.prefs().getLong(LAST,0)))return;
        ConnectivityManager connectivity=owner.getSystemService(ConnectivityManager.class);
        try {
            if(connectivity==null || connectivity.isActiveNetworkMetered())return;
            check(false);
        } catch(RuntimeException unavailable){ /* An optional check must not block playback. */ }
    }

    void setAutomatic(boolean value){
        if(!enabled())return;
        owner.prefs().edit().putBoolean(AUTO,value).apply();
        if(!value && automaticRequest && state==State.CHECKING)stop();
        render();
    }

    void stop(){
        epoch++;
        if(cancel!=null)cancel.set(true);
        cancel=null;
        if(busy())state=ready()?State.READY:offered()?State.NEW:State.IDLE;
        automaticRequest=false;
    }
    void leavePage(){
        if(state==State.VERIFYING){epoch++;state=ready()?State.READY:State.IDLE;}
    }
    void cancelDownload(){if(state==State.DOWNLOADING){stop();render();}}

    private boolean active(int ticket){
        return ticket==epoch && owner.canView() && enabled();
    }

    void check(boolean manual){
        if(!enabled() || busy() || !owner.canView() || (!manual && !automatic()))return;
        load();
        Network n=Node.viewNetwork(owner);
        if(n==null){if(manual){state=State.UNREACHABLE;render();}return;}
        final int ticket=++epoch;
        state=State.CHECKING;
        automaticRequest=!manual;
        owner.prefs().edit().putLong(LAST,System.currentTimeMillis()).apply();
        render();
        IO.execute(()->{
            try{
                UpdatePackage.Info release=UpdatePackage.check(owner,n);
                owner.main.post(()->{
                    if(!active(ticket))return;
                    if(!n.equals(Node.viewNetwork(owner))){state=State.UNREACHABLE;render();return;}
                    apply(release);
                });
            }catch(IOException|RuntimeException error){
                boolean missing=error instanceof FileNotFoundException;
                owner.main.post(()->{
                    if(!active(ticket))return;
                    if(missing){
                        // A withdrawn release may have been removed deliberately.
                        info=null;verified=null;
                        owner.prefs().edit().remove(OFFER).remove(SAVED).apply();
                    }
                    state=missing?State.MISSING:State.UNREACHABLE;
                    automaticRequest=false;
                    render();
                });
            }
        });
    }

    void apply(UpdatePackage.Info release){
        if(!enabled() || !owner.getPackageName().equals(release.packageName))return;
        automaticRequest=false;
        if(info==null || info.versionCode!=release.versionCode || !info.sha256.equals(release.sha256))verified=null;
        State result=compare(release,installed(),Build.VERSION.SDK_INT);
        info=result==State.NEW?release:null;
        state=ready()?State.READY:result;
        SharedPreferences.Editor save=owner.prefs().edit().putString(PUBLISHER,AppConfig.updateBase(owner))
                .remove(OFFER).remove(SAVED);
        if(info!=null){
            try{save.putString(OFFER,encode(info)).putLong(SAVED,System.currentTimeMillis());}
            catch(JSONException ignore){/* Skip caching malformed metadata. */}
        }
        save.apply();
        render();
    }

    void download(){
        if(busy() || !offered() || !owner.canView())return;
        final Network n=Node.viewNetwork(owner);
        if(n==null){state=State.UNREACHABLE;render();return;}
        final UpdatePackage.Info release=info;
        final AtomicBoolean cancelled=new AtomicBoolean();
        cancel=cancelled;
        final int ticket=++epoch;
        state=State.DOWNLOADING;
        render();
        IO.execute(()->{
            try{
                File file=UpdatePackage.download(owner,n,release,cancelled);
                owner.main.post(()->{
                    if(!active(ticket)||cancelled.get()||release!=info)return;
                    verified=file;
                    state=State.READY;
                    cancel=null;
                    render();
                });
            }catch(IOException|RuntimeException problem){invalid(ticket);}
        });
    }

    private void invalid(int ticket){
        owner.main.post(()->{
            if(!active(ticket))return;
            verified=null;cancel=null;
            state=State.INVALID;render();
        });
    }

    static Intent installIntent(Context c,File file){
        Uri uri=FileProvider.getUriForFile(c,c.getPackageName()+".updates",file);
        return new Intent(Intent.ACTION_VIEW).setDataAndType(uri,"application/vnd.android.package-archive")
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
    }

    boolean permitted(){
        if(Build.VERSION.SDK_INT<26)return true;
        try{return owner.getPackageManager().canRequestPackageInstalls();}
        catch(RuntimeException unsupported){return false;}
    }

    // Only a separate explicit action opens Settings or the Android confirmation.
    // Returning from Settings never triggers an automatic installation.
    void install(){
        if(busy() || !ready() || !owner.canView())return;
        if(!permitted()){
            try{
                owner.startActivity(new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                        Uri.parse("package:"+owner.getPackageName())));
            }catch(RuntimeException unsupported){owner.toast("设备未提供此安装设置，请在系统中检查");}
            return;
        }
        final File file=verified;
        final int ticket=++epoch;
        final UpdatePackage.Info release=info;
        state=State.VERIFYING;
        render();
        IO.execute(()->{
            try{
                UpdatePackage.verify(owner,file,release);
                owner.main.post(()->{
                    if(!active(ticket))return;
                    state=State.READY;
                    render();
                    if(file!=verified || release!=info || owner.chooser==null ||
                            !owner.chooser.isShowing() || !permitted())return;
                    try{owner.startActivity(installIntent(owner,file));}
                    catch(RuntimeException unavailable){owner.toast("此设备暂时无法打开安装程序");}
                });
            }catch(IOException|RuntimeException error){invalid(ticket);}
        });
    }
}
