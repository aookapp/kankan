package com.dayucg.kankan;

import android.content.Context;
import android.content.SharedPreferences;
import android.net.Network;
import android.util.AtomicFile;
import org.json.JSONObject;
import java.io.*;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.*;

final class Lists {
    static final String[] codes = "00 11 12 13 14 15 21 22 23 31 32 33 34 35 36 37 41 42 43 44 45 46 50 51 52 53 54 61 62 63 64 65 71 81 82".split(" ");
    static final String[] names = "未识别 北京 天津 河北 山西 内蒙古 辽宁 吉林 黑龙江 上海 江苏 浙江 安徽 福建 江西 山东 河南 湖北 湖南 广东 广西 海南 重庆 四川 贵州 云南 西藏 陕西 甘肃 青海 宁夏 新疆 台湾 香港 澳门".split(" ");
    static final String[] carriers = {"unknown","mobile","telecom","unicom","other"};
    static final String[] carrierNames = {"未知运营商","移动","电信","联通","其他运营商"};

    static int index(String[] values,String value) {
        return Math.max(0,Arrays.asList(values).indexOf(value));
    }

    static String location(Context c) {
        return names[index(codes,Node.region(c))] + " · " + carrierNames[index(carriers,Node.carrier(c))];
    }

    static String[] detect(Context c) throws Exception {
        byte[] data = get(c, ReportSync.DEFAULT_ORIGIN + "/v1/region");
        JSONObject response = new JSONObject(new String(data, StandardCharsets.UTF_8));
        return new String[]{codes[index(codes,response.optString("region"))],
                carriers[index(carriers,response.optString("carrier"))]};
    }

    static byte[] get(Context c, String url) throws IOException {
        Network n = Node.wifi(c);
        if (n == null || !Node.atHome(c)) throw new IOException();
        HttpURLConnection h = (HttpURLConnection)n.openConnection(new URL(url));
        try {
            h.setConnectTimeout(8000);
            h.setReadTimeout(10000);
            h.setInstanceFollowRedirects(false);
            h.setUseCaches(false);
            if (h.getResponseCode() != 200) throw new IOException();
            byte[] bytes = Node.read(h.getInputStream());
            if (!n.equals(Node.wifi(c)) || !Node.atHome(c)) throw new IOException();
            return bytes;
        } finally { h.disconnect(); }
    }

    static String localId(Context c) { return "local-" + Node.region(c); }

    static AtomicFile file(Context c,String id) {
        return new AtomicFile(new File(c.getFilesDir(),id + ".m3u"));
    }

    static synchronized void migrate(Context c) {
        SharedPreferences p=Node.prefs(c);
        if (p.contains("profile")) return;
        boolean previous=p.contains(ReportSync.HOST);
        String region=previous?"41":"00";
        SharedPreferences.Editor edit=p.edit();
        if (previous || p.contains("home") || p.contains("source")) {
            String carrier=previous?"mobile":"unknown";
            edit.putString("region",region).putString("carrier",carrier);
            for(Map.Entry<String,?> e:p.getAll().entrySet()) {
                if(e.getKey().matches("r\\.[a-f0-9]{64}"))
                    edit.putString("r."+region+"."+carrier+"."+e.getKey().substring(2), (String)e.getValue()).remove(e.getKey());
            }
        }
        AtomicFile old=file(c,"channels");
        boolean imported=!p.getBoolean("subscription",false);
        if (old.getBaseFile().isFile()) {
            try {
                byte[] bytes=old.readFully();
                Node.parse(bytes);
                put(c,imported?"local-"+region:"hn",bytes);
                if (!imported) edit.putBoolean("online.hn",true);
            }catch(IOException ignored){edit.putBoolean("stale.hn",true);}
        }
        edit.putString("profile",p.contains("source") && imported?"custom":"all").apply();
    }

    static synchronized byte[] bytes(Context c,String id) throws IOException {
        try { return file(c,id).readFully(); }
        catch(IOException ex) {
            if (!id.equals("cn")&&!id.equals("hn")) throw ex;
            return Node.read(c.getAssets().open(id + ".m3u"));
        }
    }

    static List<Catalog.Entry> one(Context c,String id) {
        try { return Node.parse(bytes(c,id)); }
        catch(IOException e){ return Collections.emptyList(); }
    }

    static List<Catalog.Entry> local(Context c) {
        List<Catalog.Entry> imported=one(c,localId(c));
        if(!imported.isEmpty()) return imported;
        return Node.region(c).equals("41")?one(c,"hn"):Collections.emptyList();
    }

    static List<Catalog.Entry> active(Context c) {
        switch(Node.profile(c)) {
            case "extra": return one(c,"extra");
            case "cn": return one(c,"cn");
            case "hn": return one(c,"hn");
            case "custom": return local(c);
            default:
                Map<String,Catalog.Entry> merged=new LinkedHashMap<>();
                for(Catalog.Entry e:local(c)) merged.put(e.id,e);
                for(Catalog.Entry e:one(c,"cn")) merged.putIfAbsent(e.id,e);
                return new ArrayList<>(merged.values());
        }
    }

    static String header(Context c) throws IOException {
        String selected=Node.profile(c);
        String local=file(c,localId(c)).getBaseFile().exists()?localId(c):"hn";
        String id=selected.equals("custom")?local:selected.equals("all")?"cn":selected;
        return new String(bytes(c,id),StandardCharsets.UTF_8).replace("\uFEFF","").trim().split("[\\r\\n]",2)[0];
    }

    private static synchronized void put(Context c,String id,byte[] bytes) throws IOException {
        // Commit a fully synced replacement. Android AtomicFile.finishWrite can
        // return without throwing when the target cannot be replaced.
        File target=file(c,id).getBaseFile();
        File next=File.createTempFile("playlist-", ".tmp", target.getParentFile());
        try {
            try(FileOutputStream out=new FileOutputStream(next)){
                out.write(bytes);
                out.getFD().sync();
            }
            java.nio.file.Files.move(next.toPath(),target.toPath(),
                java.nio.file.StandardCopyOption.ATOMIC_MOVE,java.nio.file.StandardCopyOption.REPLACE_EXISTING);
        } finally {
            if(next.exists()) next.delete();
        }
    }

    static synchronized void save(Context c,String id,byte[] bytes,boolean automatic) throws IOException {
        if (!automatic && Node.busy) throw new IOException();
        int size=Node.parse(bytes).size();
        if (automatic && size*2<one(c,id).size()) throw new IOException();
        put(c,id,bytes);
        SharedPreferences.Editor edit=Node.prefs(c).edit().putLong("updated",System.currentTimeMillis());
        if(id.equals(localId(c))) edit.putString("profile","all");
        else edit.putBoolean("online."+id,true).putLong("stamp."+id,System.currentTimeMillis())
                .putBoolean("stale."+id,false);
        edit.apply();
    }

    static synchronized void saveExtra(Context c,byte[] bytes) throws IOException {
        if(Node.busy)throw new IOException();
        Node.parse(bytes);
        put(c,"extra",bytes);
        Node.prefs(c).edit().putLong("updated",System.currentTimeMillis())
                .putString("profile","extra").remove("ended.http").remove(ReportSync.TIME).apply();
    }

    static byte[] download(Context c,String id) throws IOException {
        if(!id.equals("cn")&&!id.equals("hn"))throw new IOException();
        return get(c,"https://raw.githubusercontent.com/aookapp/kankan/main/"+id+".m3u");
    }

    static void autoRefresh(Context c) {
        SharedPreferences p=Node.prefs(c);
        String profile=Node.profile(c);
        for(String id:new String[]{"hn","cn"}){
            if(!p.getBoolean("online."+id,false))continue;
            if(!profile.equals(id) && !profile.equals("all") && !profile.equals("custom"))continue;
            if(id.equals("hn")&&!Node.region(c).equals("41"))continue;
            if(id.equals("cn")&&profile.equals("custom"))continue;
            if(System.currentTimeMillis()-p.getLong("stamp."+id,0)<86400000L)continue;
            try { save(c,id,download(c,id),true); }
            catch(IOException e){p.edit().putBoolean("stale."+id,true).apply();}
        }
    }
}
