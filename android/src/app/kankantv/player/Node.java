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
        return "r."+region(c)+"."+carrier(c)+"."+id;
    }
    static String offsetKey(Context c) {return "offset."+region(c)+"."+carrier(c)+"."+profile(c);}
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
                priority.put(e.id, 1 + rate * 20000 + Math.max(0,15000 - row.optInt("firstMs")));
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

    static boolean start(Context context, boolean user, Runnable callback) {
        return start(context, user, false, callback);
    }

    static synchronized boolean start(Context context, boolean user, boolean syncOnly, Runnable callback) {
        final Context c = context.getApplicationContext();
        if (busy) return false;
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
                    status = ReportSync.upload(c, n, signal);
                } else {
                    String message;
                    try { message = run(c, n, user, signal, Playback::play); }
                    catch (Exception e) { message = "检测中断，已保留完成的记录"; }
                    prefs(c).edit().putString("last", message).putLong("ended", System.currentTimeMillis()).apply();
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
        for (Catalog.Entry item : batch) {
            if (signal.get()) return "已停止 · 完成 " + (prior+count) + " 条";
            if (!n.equals(wifi(c)) || !atHome(c)) return "检测网络已断开";
            if (!user && !charging(c)) return "已停止充电";
            status = (prior + count + 1) + " / " + planned + "    " + item.name;
            Playback.Result r = player.play(c, n, item.url, signal);
            if (signal.get() || !n.equals(wifi(c)) || !atHome(c) || (!user && !charging(c)))
                return "已停止 · 完成 " + (prior+count) + " 条";
            String key = resultKey(c,item.id);
            JSONObject row = new JSONObject(p.getString(key, "{}"));
            row.put("samples", row.optInt("samples") + 1);
            row.put("passes", row.optInt("passes") + (r.ok ? 1 : 0));
            row.put("ok", r.ok).put("reason", r.reason).put("firstMs", r.firstMs);
            row.put("width", r.width).put("height", r.height).put("time", System.currentTimeMillis());
            count++;
            if (r.ok) passed++;
            SharedPreferences.Editor save=p.edit().putInt(cursor,(offset+count)%entries.size()).putString(key,row.toString());
            save.putInt(resume,batch.size()-count).putInt(resume+".stamp",stamp).putInt(resume+".ok",passed);
            save.apply();
            current=prior+count;
        }
        if (ReportSync.privateMode(c) && !signal.get()) {
            syncing = true;
            status = "正在同步检测结果";
            ReportSync.upload(c, n, signal);
        }
        return "完成 " + (prior+count) + " 条 · " + passed + " 条可播";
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
