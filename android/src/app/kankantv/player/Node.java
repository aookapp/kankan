package app.kankantv.player;

import android.content.*;
import android.net.*;
import android.os.*;
import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReferenceArray;
import java.util.concurrent.*;
import org.json.*;

final class Node {
    static boolean tv(Context c) {
        return (c.getResources().getConfiguration().uiMode & android.content.res.Configuration.UI_MODE_TYPE_MASK)
                == android.content.res.Configuration.UI_MODE_TYPE_TELEVISION
                || c.getPackageManager().hasSystemFeature("android.software.leanback");
    }
    static String profile(Context c) { Lists.migrate(c); return prefs(c).getString("profile","all"); }
    static String region(Context c) { return prefs(c).getString("region","00"); }
    static String carrier(Context c) { return prefs(c).getString("carrier","unknown"); }
    // A new connection must not inherit a previous link's scores, cursor or quiet-check timer.
    private static String resultScope(Context c,Network network) {
        String mode=Regional.auto(c)?(Regional.active(c,network)?"auto":"pending"):"manual";
        return region(c)+"."+carrier(c)+"."+mode+"."+(network==null?"offline":network.getNetworkHandle());
    }
    static String resultKey(Context c,String id) {
        return "r.http."+resultScope(c,wifi(c))+"."+id;
    }
    static String offsetKey(Context c) {
        String list=profile(c);
        return "offset.http."+resultScope(c,wifi(c))+"."+list;
    }
    static List<Catalog.Entry> henan(Context c) { return Lists.one(c,"hn"); }
    static volatile int current,planned;
    static String resumeKey(Context c) { return "continue."+offsetKey(c); }

    static int listStamp(List<Catalog.Entry> entries) {
        int hash=1;
        for(Catalog.Entry e:entries) hash=31*hash+e.id.hashCode();
        return hash;
    }
    static int remaining(Context c,List<Catalog.Entry> entries) {
        String key=resumeKey(c);
        SharedPreferences p=prefs(c);
        int left=p.getInt(key,0);
        return left>0 && left<=entries.size() && p.getInt(key+".stamp",0)==listStamp(entries)?left:0;
    }
    static List<Catalog.Entry> plan(Context c,List<Catalog.Entry> entries) {
        int offset=prefs(c).getInt(offsetKey(c),0);
        int left=remaining(c,entries);
        return Catalog.select(entries,offset,left>0?left:entries.size());
    }
    static volatile boolean watching;
    static volatile boolean busy;
    static volatile String status = "";
    static volatile boolean manual;
    static volatile boolean syncing;
    private static volatile AtomicBoolean stop = new AtomicBoolean();
    static SharedPreferences prefs(Context c) { return c.getSharedPreferences("monitor", 0); }

    // Measurements, uploads and carrier-specific routes require a verified physical link.
    static Network wifi(Context c) { return activeNetwork(c, false); }

    // Never search for an underlying Wi-Fi network. Older Android versions may
    // expose only TRANSPORT_VPN on the default network, without its transports.
    static Network viewNetwork(Context c) { return activeNetwork(c, true); }

    private static Network activeNetwork(Context c, boolean viewing) {
        ConnectivityManager cm = c.getSystemService(ConnectivityManager.class);
        Network n = cm==null?null:cm.getActiveNetwork();
        if(n==null)return null;
        NetworkCapabilities caps = cm.getNetworkCapabilities(n);
        if(caps==null || caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR))return null;
        if(caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN))return viewing ? n : null;
        return caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ||
                (tv(c) && caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)) ? n : null;
    }

    static boolean vpn(Context c) {
        ConnectivityManager cm=c.getSystemService(ConnectivityManager.class);
        Network n=cm==null?null:cm.getActiveNetwork();
        NetworkCapabilities caps=n==null?null:cm.getNetworkCapabilities(n);
        return caps!=null && caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN);
    }

    static boolean unmetered(Context c, Network network) {
        return network!=null && network.equals(wifi(c))
                && !c.getSystemService(ConnectivityManager.class).isActiveNetworkMetered()
                && network.equals(wifi(c));
    }

    static boolean charging(Context c) { return c.getSystemService(BatteryManager.class).isCharging(); }

    private static boolean eligible(Context c,Network network,boolean user) {
        if(network==null || watching || !Terms.testing(c))return false;
        return user ? network.equals(wifi(c)) : !tv(c) && charging(c) && unmetered(c,network);
    }

    static byte[] read(InputStream in) throws IOException {
        if (in == null) throw new IOException();
        try (InputStream stream = in; ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            byte[] b = new byte[8192];
            for (int n; (n = stream.read(b)) != -1;) {
                if (out.size() + n > 1024 * 1024) throw new IOException();
                out.write(b, 0, n);
            }
            return out.toByteArray();
        }
    }

    static List<Catalog.Entry> parse(byte[] raw) throws IOException {
        String text = new String(raw, StandardCharsets.UTF_8);
        if (!text.replace("\uFEFF", "").trim().startsWith("#EXTM3U")) throw new IOException();
        List<Catalog.Entry> entries = Catalog.parse(text);
        if (entries.isEmpty() || entries.size() > 2000) throw new IOException();
        return entries;
    }

    static synchronized String ranked(Context c) throws Exception {
        List<Catalog.Entry> entries = load(c);
        String header = Lists.header(c);
        Map<String, Integer> priority = new HashMap<>();
        SharedPreferences p = prefs(c);
        Network link=wifi(c);
        String network=ChannelGuide.scope(c,link), prefix="r.http."+resultScope(c,link)+".";
        for (Catalog.Entry e : entries) {
            JSONObject row = new JSONObject(p.getString(prefix+e.id, "{}"));
            if(row.has("networkScope")&&!ChannelGuide.sameMeasurement(row,network,e))continue;
            long age = System.currentTimeMillis() - row.optLong("time");
            if (age >= 0 && age < 7L * 86400000 && row.optBoolean("ok")) {
                int ms = row.optInt("responseMs");
                int rate = LineQuality.confidence(row.optInt("passes",1),row.optInt("samples",1),ms);
                priority.put(e.id, ChannelGuide.httpScore(rate,ms,row.optInt("redirects")));
            }
        }
        return Catalog.ranked(header, entries, priority);
    }

    static synchronized List<Catalog.Entry> load(Context c) {
        return Lists.active(c);
    }

    static synchronized void save(Context c,byte[] bytes,boolean imported) throws IOException {
        Lists.migrate(c);
        Lists.save(c,imported ? Lists.localId(c) : "hn",bytes,false);
        if (imported) prefs(c).edit().putString("profile","custom").apply();
    }

    static void cancel() { stop.set(true); }

    static synchronized void takePlayback() {
        watching=true;
        if(busy)cancel();
    }

    static void record(Context c,SharedPreferences p,SharedPreferences.Editor save,
                       Catalog.Entry item,Playback.Result r) throws JSONException {
        Network link=wifi(c);
        record(p,save,item,r,"r.http."+resultScope(c,link)+".",ChannelGuide.scope(c,link));
    }

    private static void record(SharedPreferences p,SharedPreferences.Editor save,
                               Catalog.Entry item,Playback.Result r,String prefix,String network) throws JSONException {
        if(item.operator!=null&&(!Catalog.isPublicUrl(item.url)||"非公网地址".equals(r.reason)))return;
        String key=prefix+item.id;
        JSONObject row;
        try{row=new JSONObject(p.getString(key,"{}"));}
        catch(JSONException|ClassCastException invalid){row=new JSONObject();}
        long now=System.currentTimeMillis();
        long age=now-row.optLong("time",0);
        if(!ChannelGuide.sameMeasurement(row,network,item)||age<0||age>=7L*86400000)
            row=new JSONObject();
        row.put("networkScope",network);
        String source=ChannelGuide.sourceScope(item);
        if(!source.isEmpty())row.put("sourceScope",source);
        row.put("samples",row.optInt("samples")+1);
        row.put("passes",row.optInt("passes")+(r.ok?1:0));
        row.put("ok",r.ok).put("reason",r.reason).put("status",r.status).put("redirects",r.redirects);
        row.put("responseMs",r.responseMs).put("time",now);
        save.putString(key,row.toString());
    }

    static synchronized boolean start(Context context, boolean user, Runnable callback) {
        final Context c = context.getApplicationContext();
        Network n = wifi(c);
        if (busy || !eligible(c,n,user) || (!user && !MonitorJob.scheduled(c))) return false;
        current=planned=0;
        manual = user;
        syncing = false;
        AtomicBoolean signal = new AtomicBoolean();
        stop = signal;
        status = "准备播放列表";
        busy = true;
        new Thread(() -> {
            try {
                String message;
                try { message = run(c, n, user, signal, Playback::play); }
                catch (Exception e) { message = "检测中断，已保留完成的记录"; }
                if(n.equals(wifi(c)))prefs(c).edit().putString("last.http", message)
                        .putLong("ended.http", System.currentTimeMillis()).putString("last.http.scope",offsetKey(c)).apply();
                status = message;
            } finally {
                syncing = false;
                busy = false;
                new Handler(Looper.getMainLooper()).post(callback);
            }
        }, "KankanBatch").start();
        return true;
    }

    static final int PARALLEL = 6;
    interface Player {
        Playback.Result play(Context c, Network n, String url, AtomicBoolean signal);
    }
    static String run(Context c, Network n, boolean user, AtomicBoolean signal, Player player) throws Exception {
        SharedPreferences p = prefs(c);
        String source=profile(c),scope=resultScope(c,n);
        String cursor="offset.http."+scope+"."+source, resume="continue."+cursor;
        String prefix="r.http."+scope+".",network=ChannelGuide.scope(c,n);
        Regional.Current active=()->!signal.get() && eligible(c,n,user) &&
                scope.equals(resultScope(c,n)) && source.equals(p.getString("profile","all"));
        if(!active.valid())return "检测已停止";
        if (!user && p.getInt(resume,0)==0) Lists.autoRefresh(c,n,active);
        if(!active.valid())return "检测已停止";
        List<Catalog.Entry> entries = load(c);
        if (entries.isEmpty()) return "没有可用地址，请更新列表";
        int offset = p.getInt(cursor, 0);
        List<Catalog.Entry> batch = plan(c,entries);
        if(!active.valid())return "检测已停止";
        int stamp=listStamp(entries);
        int prior=entries.size()-batch.size();
        current=prior;
        planned=entries.size();
        int count = 0, passed = prior==0 ? 0 : p.getInt(resume+".ok",0);
        // Keep network work parallel, but commit only a contiguous prefix for resume.
        ExecutorService workers=Executors.newFixedThreadPool(PARALLEL);
        CompletionService<Integer> completed=new ExecutorCompletionService<>(workers);
        AtomicReferenceArray<Playback.Result> results=new AtomicReferenceArray<>(batch.size());
        int launched=0, finished=0;
        try {
            while (count<batch.size()) {
                if (signal.get()) return "已停止 · 完成 " + current + " 条";
                if (!active.valid()) return "已停止 · 完成 "+current+" 条";
                while (launched<batch.size() && launched-finished<PARALLEL && launched-count<2*PARALLEL && !signal.get()) {
                    final int index=launched++;
                    completed.submit(()->{
                        if (active.valid()) results.set(index,player.play(c,n,batch.get(index).url,signal));
                        else signal.set(true);
                        return index;
                    });
                }
                if(signal.get()) return "已停止 · 完成 "+current+" 条";
                Future<Integer> next=completed.poll(150,TimeUnit.MILLISECONDS);
                if (next==null) continue;
                int index=next.get();
                finished++;
                if (!active.valid()) return "已停止 · 完成 " + current + " 条";
                status=(prior+finished)+" / "+planned+"    "+batch.get(index).name+" · "+results.get(index).reason;
                if (results.get(count)==null) continue;
                SharedPreferences.Editor save=p.edit();
                while (count<batch.size() && results.get(count)!=null) {
                    Catalog.Entry item=batch.get(count);
                    Playback.Result r=results.get(count);
                    record(p,save,item,r,prefix,network);
                    count++;
                    if(r.ok) passed++;
                }
                if(!active.valid())return "已停止 · 完成 "+current+" 条";
                save.putInt(cursor,(offset+count)%entries.size()).putInt(resume,batch.size()-count)
                    .putInt(resume+".stamp",stamp).putInt(resume+".ok",passed).apply();
                current=prior+count;
            }
        } finally {
            if(count<batch.size()) signal.set(true);
            workers.shutdownNow();
        }
        if (ReportSync.enabled(c) && active.valid()) {
            AutoReports.enqueue(c);
            if(active.valid() && unmetered(c,n)) {
                syncing = true;
                status = "正在同步线路质量";
                try { AutoReports.flush(c,n,signal); }
                finally { syncing=false; }
            }
        }
        return "完成 " + (prior+count) + " 条 · " + passed + " 条可达";
    }

    static JSONArray report(Context c, List<Catalog.Entry> entries) {
        JSONArray results = new JSONArray();
        SharedPreferences p = prefs(c);
        Network link=wifi(c);
        String network=ChannelGuide.scope(c,link),prefix="r.http."+resultScope(c,link)+".";
        for (Catalog.Entry entry : entries) {
            String stored = p.getString(prefix+entry.id, null);
            if (stored == null) continue;
            try {
                JSONObject row = new JSONObject(stored);
                if(row.has("networkScope")&&!ChannelGuide.sameMeasurement(row,network,entry))continue;
                row.remove("networkScope");
                row.remove("sourceScope");
                row.put("id", entry.id).put("channel", entry.name);
                results.put(row);
            } catch (JSONException ignored) {}
        }
        return results;
    }
}
