package com.dayucg.kankan;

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
    static final String FEED = "https://raw.githubusercontent.com/aookapp/kankan/main/hn.m3u";
    static final int LIMIT = 20;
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
        return caps != null && caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)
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
        String saved = prefs(c).getString("home", "");
        return !saved.isEmpty() && saved.equals(ssid(c));
    }

    static boolean charging(Context c) { return c.getSystemService(BatteryManager.class).isCharging(); }

    static AtomicFile file(Context c) { return new AtomicFile(new File(c.getFilesDir(), "channels.m3u")); }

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
        byte[] bytes;
        try { bytes = file(c).readFully(); }
        catch (IOException e) { bytes = read(c.getAssets().open("hn.m3u")); }
        List<Catalog.Entry> entries = parse(bytes);
        String header = new String(bytes, StandardCharsets.UTF_8).replace("\uFEFF", "").trim().split("[\\r\\n]", 2)[0];
        Map<String, Integer> priority = new HashMap<>();
        SharedPreferences p = prefs(c);
        for (Catalog.Entry e : entries) {
            JSONObject row = new JSONObject(p.getString("r." + e.id, "{}"));
            long age = System.currentTimeMillis() - row.optLong("time");
            if (age >= 0 && age < 7L * 86400000 && row.optBoolean("ok")) {
                int rate = (row.optInt("passes") + 1) * 100 / (row.optInt("samples") + 2);
                priority.put(e.id, 1 + rate * 20000 + Math.max(0,15000 - row.optInt("firstMs")));
            }
        }
        return Catalog.ranked(header, entries, priority);
    }

    static synchronized List<Catalog.Entry> load(Context c) {
        try { return parse(file(c).readFully()); }
        catch (Exception e) {
            try { return parse(read(c.getAssets().open("hn.m3u"))); }
            catch (Exception ignored) { return Collections.emptyList(); }
        }
    }

    static byte[] download(Context c) throws IOException {
        Network n = wifi(c);
        if (n == null || !atHome(c)) throw new IOException();
        HttpURLConnection h = (HttpURLConnection)n.openConnection(new URL(FEED));
        try {
            h.setConnectTimeout(10000);
            h.setReadTimeout(10000);
            h.setInstanceFollowRedirects(false);
            if (h.getResponseCode() != 200) throw new IOException();
            return read(h.getInputStream());
        } finally { h.disconnect(); }
    }

    static synchronized void save(Context c, byte[] bytes, boolean imported) throws IOException {
        if (busy) throw new IOException();
        store(c, bytes, imported, 0);
    }

    private static synchronized void store(Context c, byte[] bytes, boolean imported, int offset) throws IOException {
        List<Catalog.Entry> next = parse(bytes);
        AtomicFile f = file(c);
        FileOutputStream out = f.startWrite();
        try { out.write(bytes); f.finishWrite(out); }
        catch (IOException e) { f.failWrite(out); throw e; }
        SharedPreferences p = prefs(c);
        SharedPreferences.Editor edit = p.edit();
        Set<String> keep = new HashSet<>();
        for (Catalog.Entry entry : next) keep.add("r." + entry.id);
        for (String key : p.getAll().keySet()) {
            if (key.startsWith("r.") && !keep.contains(key)) edit.remove(key);
        }
        edit.putString("source", imported ? "本地导入" : "河南订阅").putBoolean("subscription", !imported)
            .putLong("updated", System.currentTimeMillis()).putInt("offset", offset % next.size())
            .putBoolean("stale", false).apply();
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
        if (syncOnly && !prefs(c).contains(ReportSync.HOST)) return false;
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
                    try { message = run(c, n, user, signal); }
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

    private static String run(Context c, Network n, boolean user, AtomicBoolean signal) throws Exception {
        SharedPreferences p = prefs(c);
        if (!user && p.getBoolean("subscription", false)
                && System.currentTimeMillis() - p.getLong("updated", 0) >= 86400000L) {
            status = "刷新河南订阅";
            try {
                byte[] bytes = download(c);
                if (signal.get() || !n.equals(wifi(c)) || !atHome(c) || !charging(c)) return "已停止";
                if (parse(bytes).size() * 2 < load(c).size()) throw new IOException();
                store(c, bytes, false, p.getInt("offset", 0));
            } catch (IOException e) {
                p.edit().putBoolean("stale", true).apply();
            }
        }
        List<Catalog.Entry> entries = load(c);
        if (entries.isEmpty()) return "没有可用地址，请更新列表";
        int offset = p.getInt("offset", 0);
        List<Catalog.Entry> batch = Catalog.select(entries, offset, LIMIT);
        int count = 0, passed = 0;
        for (Catalog.Entry item : batch) {
            if (signal.get()) return "已停止 · 完成 " + count + " 条";
            if (!n.equals(wifi(c)) || !atHome(c)) return "家庭 Wi-Fi 已断开";
            if (!user && !charging(c)) return "已停止充电";
            status = (count + 1) + " / " + batch.size() + "    " + item.name;
            Playback.Result r = Playback.play(c, n, item.url, signal);
            if (signal.get() || !n.equals(wifi(c)) || !atHome(c) || (!user && !charging(c)))
                return "已停止 · 完成 " + count + " 条";
            String key = "r." + item.id;
            JSONObject row = new JSONObject(p.getString(key, "{}"));
            row.put("samples", row.optInt("samples") + 1);
            row.put("passes", row.optInt("passes") + (r.ok ? 1 : 0));
            row.put("ok", r.ok).put("reason", r.reason).put("firstMs", r.firstMs);
            row.put("width", r.width).put("height", r.height).put("time", System.currentTimeMillis());
            count++;
            if (r.ok) passed++;
            p.edit().putInt("offset", (offset + count) % entries.size()).putString(key, row.toString()).apply();
        }
        if (p.contains(ReportSync.HOST) && !signal.get()) {
            syncing = true;
            status = "正在同步检测结果";
            ReportSync.upload(c, n, signal);
        }
        return "完成 " + count + " 条 · " + passed + " 条可播";
    }

    static JSONArray report(Context c, List<Catalog.Entry> entries) {
        JSONArray results = new JSONArray();
        SharedPreferences p = prefs(c);
        for (Catalog.Entry entry : entries) {
            String stored = p.getString("r." + entry.id, null);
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
