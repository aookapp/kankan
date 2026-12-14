package app.kankantv.player;

import android.content.*;
import android.net.*;
import android.net.wifi.*;
import android.os.*;
import android.util.AtomicFile;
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
    static String resultKey(Context c,String id) {
        return "r.http."+region(c)+"."+carrier(c)+"."+id;
    }
    static String offsetKey(Context c) {return "offset.http."+region(c)+"."+carrier(c)+"."+profile(c);}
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

    static Network wifi(Context c) {
        ConnectivityManager cm = c.getSystemService(ConnectivityManager.class);
        Network n = cm.getActiveNetwork();
        NetworkCapabilities caps = cm.getNetworkCapabilities(n);
        return caps != null && (caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) || (tv(c) && caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)))
            && !caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR)
            && !caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN) ? n : null;
    }

    @SuppressWarnings("deprecation")
    static String ssid(Context c) {
        if (wifi(c) == null) return "";
        try {
            WifiInfo info = c.getApplicationContext().getSystemService(WifiManager.class).getConnectionInfo();
            String s = info == null ? null : info.getSSID();
            if (s == null || s.equals(WifiManager.UNKNOWN_SSID)) return "";
            return s.startsWith("\"") && s.endsWith("\"") && s.length() >= 2
                ? s.substring(1, s.length()-1) : s;
        } catch (SecurityException e) { return ""; }
    }

    static boolean atHome(Context c) {
        if (tv(c)) return wifi(c)!=null;
        String saved = prefs(c).getString("home", "");
        return !saved.isEmpty() && saved.equals(ssid(c));
    }

    static boolean charging(Context c) { return c.getSystemService(BatteryManager.class).isCharging(); }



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
        for (Catalog.Entry e : entries) {
            JSONObject row = new JSONObject(p.getString(resultKey(c,e.id), "{}"));
            long age = System.currentTimeMillis() - row.optLong("time");
            if (age >= 0 && age < 7L * 86400000 && row.optBoolean("ok")) {
                int rate = (row.optInt("passes") + 1) * 100 / (row.optInt("samples") + 2);
                priority.put(e.id, 1 + rate * 60001 + Math.max(0,60000 - row.optInt("responseMs")));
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
        String key=resultKey(c,item.id);
        JSONObject row=new JSONObject(p.getString(key,"{}"));
        row.put("samples",row.optInt("samples")+1);
        row.put("passes",row.optInt("passes")+(r.ok?1:0));
        row.put("ok",r.ok).put("reason",r.reason).put("status",r.status);
        row.put("responseMs",r.responseMs).put("time",System.currentTimeMillis());
        save.putString(key,row.toString());
    }

    static boolean start(Context context, boolean user, Runnable callback) {
        return start(context, user, false, callback);
    }

    static synchronized boolean start(Context context, boolean user, boolean syncOnly, Runnable callback) {
        final Context c = context.getApplicationContext();
        if (busy || watching) return false;
        Network n = wifi(c);
        if (n == null || !atHome(c) || (!user && !charging(c))) return false;
        if (!user && tv(c)) return false;
        current=planned=0;
        manual = user;
        syncing = syncOnly;
        AtomicBoolean signal = new AtomicBoolean();
        stop = signal;
        status = syncOnly ? "正在同步检测结果" : "准备播放列表";
        busy = true;
        new Thread(() -> {
            try {
                if (syncOnly) {
                    if(ReportSync.privateMode(c)||prefs(c).getBoolean("communityAuto",false)){
                        AutoReports.enqueue(c);status=AutoReports.flush(c,n,signal);
                    }else status = ReportSync.upload(c, n, signal);
                } else {
                    String message;
                    try { message = run(c, n, user, signal, Playback::play); }
                    catch (Exception e) { message = "检测中断，已保留完成的记录"; }
                    prefs(c).edit().putString("last.http", message).putLong("ended.http", System.currentTimeMillis()).apply();
                    status = message;
                }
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
        if (!user && p.getInt(resumeKey(c),0)==0) Lists.autoRefresh(c);
        List<Catalog.Entry> entries = load(c);
        if (entries.isEmpty()) return "没有可用地址，请更新列表";
        String cursor=offsetKey(c);
        int offset = p.getInt(cursor, 0);
        List<Catalog.Entry> batch = plan(c,entries);
        String resume=resumeKey(c);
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
                if (!n.equals(wifi(c)) || !atHome(c)) { signal.set(true); return "检测网络已断开"; }
                if (!user && !charging(c)) {signal.set(true); return "已停止充电";}
                while (launched<batch.size() && launched-finished<PARALLEL && launched-count<2*PARALLEL && !signal.get()) {
                    final int index=launched++;
                    completed.submit(()->{
                        if (!signal.get()) results.set(index,player.play(c,n,batch.get(index).url,signal));
                        return index;
                    });
                }
                if(signal.get()) return "已停止 · 完成 "+current+" 条";
                Future<Integer> next=completed.poll(150,TimeUnit.MILLISECONDS);
                if (next==null) continue;
                int index=next.get();
                finished++;
                if (signal.get() || !n.equals(wifi(c)) || !atHome(c) || (!user && !charging(c)))
                    return "已停止 · 完成 " + current + " 条";
                status=(prior+finished)+" / "+planned+"    "+batch.get(index).name+" · "+results.get(index).reason;
                if (results.get(count)==null) continue;
                SharedPreferences.Editor save=p.edit();
                while (count<batch.size() && results.get(count)!=null) {
                    Catalog.Entry item=batch.get(count);
                    Playback.Result r=results.get(count);
                    record(c,p,save,item,r);
                    count++;
                    if(r.ok) passed++;
                }
                save.putInt(cursor,(offset+count)%entries.size()).putInt(resume,batch.size()-count)
                    .putInt(resume+".stamp",stamp).putInt(resume+".ok",passed).apply();
                current=prior+count;
            }
        } finally {
            if(count<batch.size()) signal.set(true);
            workers.shutdownNow();
        }
        if ((ReportSync.privateMode(c) || p.getBoolean("communityAuto",false)) && !signal.get()) {
            syncing = true;
            status = "正在同步检测结果";
            AutoReports.enqueue(c);
            AutoReports.flush(c,n,signal);
        }
        return "完成 " + (prior+count) + " 条 · " + passed + " 条可达";
    }

    static JSONArray report(Context c, List<Catalog.Entry> entries) {
        JSONArray results = new JSONArray();
        SharedPreferences p = prefs(c);
        for (Catalog.Entry entry : entries) {
            String stored = p.getString(resultKey(c,entry.id), null);
            if (stored == null) continue;
            try {
                JSONObject row = new JSONObject(stored);
                row.put("id", entry.id).put("channel", entry.name);
                results.put(row);
            } catch (JSONException ignored) {}
        }
        return results;
    }
}
