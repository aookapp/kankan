package app.kankantv.player;

import android.content.Context;
import app.kankantv.player.Catalog.SourceClass;
import android.content.SharedPreferences;
import android.net.Network;
import android.util.AtomicFile;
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
        Regional.Area value=Regional.lookup(c,Node.wifi(c));
        return new String[]{value.code,value.carrier};
    }

    static String clientName(Context c){
        try{
            String version=c.getPackageManager().getPackageInfo(c.getPackageName(),0).versionName;
            return "KankanLive/"+(version==null?"Android":version);
        }catch(android.content.pm.PackageManager.NameNotFoundException ignored){
            return "KankanLive/Android";
        }
    }

    static byte[] get(Context c, String url) throws IOException {
        Network n = Node.viewNetwork(c);
        if (n == null) throw new IOException();
        return getOn(c,n,url);
    }

    static byte[] getOn(Context c, Network n,String url)throws IOException {
        if(!Terms.ready(c)||!AppConfig.isSubscription(c,url)||n==null||!n.equals(Node.viewNetwork(c)))
            throw new IOException("No active subscription");
        boolean rules=url.endsWith("/blocklist.json");
        if(rules&&(!OfficialBlocklist.enabled(c)||!AppConfig.asset(c,"blocklist.json").equals(url)))throw new IOException();
        HttpURLConnection h = (HttpURLConnection)n.openConnection(new URL(url));
        try {
            h.setRequestProperty("User-Agent",clientName(c));
            h.setConnectTimeout(rules?3500:8000);
            h.setReadTimeout(rules?5000:10000);
            h.setInstanceFollowRedirects(false);
            h.setUseCaches(false);
            if (h.getResponseCode() != 200) throw new IOException();
            byte[] bytes = rules?OfficialBlocklist.read(h.getInputStream()):Node.read(h.getInputStream());
            if (!n.equals(Node.viewNetwork(c))) throw new IOException();
            return bytes;
        } finally { h.disconnect(); }
    }

    static String localId(Context c) {
        String legacy="local-"+Node.region(c);
        // Existing imports were province-only. Keep their files; new imports
        // bind to the selected provider so switching ISPs does not mix feeds.
        String isp=Lists.carriers[index(carriers,Node.carrier(c))];
        return legacy+"-"+isp;
    }
    static String importedId(Context c) {
        String exact=localId(c);
        if(file(c,exact).getBaseFile().isFile())return exact;
        String legacy="local-"+Node.region(c);
        if(file(c,legacy).getBaseFile().isFile())return legacy;
        // A manually pinned standalone file remains selected until the user
        // switches area or profile. It is never merged under another provider.
        if("custom".equals(Node.profile(c))){
            String pinned=Node.prefs(c).getString("pinned.import","");
            if(pinned.startsWith(legacy+"-")&&pinned.matches("local-[0-9]{2}-(mobile|unicom|telecom|unknown|other)"))
                return pinned;
        }
        return exact;
    }

    static AtomicFile file(Context c,String id) {
        return new AtomicFile(new File(c.getFilesDir(),id + ".m3u"));
    }

    static synchronized void migrate(Context c) {
        Regional.restoreDirectory(c);
        SharedPreferences p=Node.prefs(c);
        if (p.contains("profile")) return;
        // A pre-profile installation may have been the original Henan node.
        // Read its legacy marker only to migrate lists. No saved host authorizes a report.
        boolean previous=p.contains(ReportSync.HOST);
        String region=p.getString("region",previous?"41":"00");
        SharedPreferences.Editor edit=p.edit();
        if (previous || p.contains("home") || p.contains("source")) {
            String carrier=p.getString("carrier",previous&&"41".equals(region)?"mobile":"unknown");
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
        edit.putString("profile",p.contains("source") && imported?"custom":AppConfig.initialPlaylist(c)).apply();
    }

    static synchronized byte[] bytes(Context c,String id) throws IOException {
        try { return file(c,id).readFully(); }
        catch(IOException ex) {
            if (!id.equals("cn")&&!id.equals("hn")) throw ex;
            return Node.read(c.getAssets().open(id + ".m3u"));
        }
    }

    static List<Catalog.Entry> one(Context c,String id) {
        return OfficialBlocklist.active(c).filter(unfiltered(c,id));
    }

    private static List<Catalog.Entry> unfiltered(Context c,String id) {
        return unfiltered(c,id,false);
    }

    private static List<Catalog.Entry> unfiltered(Context c,String id,boolean playback) {
        try {
            byte[] data=bytes(c,id);
            List<Catalog.Entry> entries;
            try { entries=Node.parse(data); }
            catch(IOException invalid) {
                // A readable national cache can be empty or malformed. Keep the
                // file for normal refresh and apply all existing filters below.
                if(!playback||!"cn".equals(id))throw invalid;
                entries=Node.parse(Node.read(c.getAssets().open("cn.m3u")));
            }
            String provider=null;
            if("hn".equals(id)){
                provider=CarrierDirectory.id("41","mobile");
            }else if("cn".equals(id)){
                provider=CarrierDirectory.id(Node.region(c),Node.carrier(c));
            }else if(id.startsWith("local-") &&
                    (id.equals(localId(c)) || id.equals("local-"+Node.region(c)))){
                provider=CarrierDirectory.id(Node.region(c),Node.carrier(c));
            }
            // Pinned public imports remain public imports. Never attach an operator ID.
            Map<String,Boolean> pins=new HashMap<>();
            for(int i=0;i<entries.size();i++){
                Catalog.Entry e=entries.get(i);
                SourceClass source="cn".equals(id)?SourceClass.NATIONAL:SourceClass.OTHER;
                if(provider!=null){
                    String origin=CarrierDirectory.origin(e.url);
                    Boolean confirmed=pins.get(origin);
                    if(confirmed==null){
                        confirmed=origin!=null && CarrierDirectory.pinned(provider,e.url);
                        pins.put(origin,confirmed);
                    }
                    if(confirmed)source=SourceClass.LOCAL;
                }
                entries.set(i,e.fromList(id,source));
            }
            return entries;
        } catch(IOException e){ return Collections.emptyList(); }
    }

    // Only the player may receive dedicated carrier and RTSP addresses.
    // HTTP link tests, exports, and reports keep the original public-only boundary.
    private static List<Catalog.Entry> local(Context c,boolean playback) {
        Map<String,Catalog.Entry> merged=new LinkedHashMap<>();
        if(!Regional.active(c,Node.wifi(c)))return Collections.emptyList();
        List<Catalog.Entry> imported=unfiltered(c,importedId(c));
        for(Catalog.Entry e:imported)merged.put(e.id,e);
        if(!imported.isEmpty()&&"custom".equals(Node.profile(c)))return imported;
        for(String id:Regional.desired(c)){
            for(Catalog.Entry e:Regional.cached(c,id)){
                if((playback||Catalog.isPublicUrl(e.url))&&!merged.containsKey(e.id))merged.put(e.id,e);
            }
        }
        if("41".equals(Node.region(c)) && "mobile".equals(Node.carrier(c)) && imported.isEmpty()){
            for(Catalog.Entry e:unfiltered(c,"hn"))if(!merged.containsKey(e.id))merged.put(e.id,e);
        }
        return new ArrayList<>(merged.values());
    }

    static List<Catalog.Entry> local(Context c) {return OfficialBlocklist.active(c).filter(local(c,false));}
    static List<Catalog.Entry> active(Context c) {return OfficialBlocklist.active(c).filter(active(c,false));}
    static List<Catalog.Entry> forPlayback(Context c) {return OfficialBlocklist.active(c).filter(active(c,true));}
    static List<Catalog.Entry> localPlayback(Context c) {return OfficialBlocklist.active(c).filter(local(c,true));}
    private static List<Catalog.Entry> active(Context c,boolean playback) {
        String selected=Node.profile(c);
        // A VPN exit is not evidence for a carrier. Keep explicit standalone
        // imports separate, and never fold carrier endpoints into public lines.
        if(playback && Node.vpn(c) && !"extra".equals(selected)){
            if("custom".equals(selected)){
                List<Catalog.Entry> imported=unfiltered(c,importedId(c));
                if(!imported.isEmpty())return imported;
            }
            List<Catalog.Entry> national=new ArrayList<>(unfiltered(c,"cn",playback));
            for(Iterator<Catalog.Entry> it=national.iterator();it.hasNext();)
                if(it.next().sourceClass==SourceClass.LOCAL)it.remove();
            return national;
        }
        switch(selected) {
            case "extra": return unfiltered(c,"extra");
            case "cn": return unfiltered(c,"cn",playback);
            case "hn": return unfiltered(c,"hn");
            case "custom": return local(c,playback);
            default:
                Map<String,Catalog.Entry> merged=new LinkedHashMap<>();
                for(Catalog.Entry e:local(c,playback))merged.put(e.id,e);
                for(Catalog.Entry e:unfiltered(c,"cn",playback)){
                    Catalog.Entry previous=merged.get(e.id);
                    if(previous==null)merged.put(e.id,e);
                    else if("hn".equals(previous.feed) && previous.operator==null &&
                            previous.sourceClass==SourceClass.OTHER)
                        merged.put(e.id,previous.fromList("hn",e.sourceClass));
                }
                return new ArrayList<>(merged.values());
        }
    }

    static String header(Context c) throws IOException {
        String selected=Node.profile(c);
        String imported=importedId(c);
        String local=file(c,imported).getBaseFile().exists()?imported:"cn";
        String id=selected.equals("custom")?local:selected.equals("all")?"cn":selected;
        return new String(bytes(c,id),StandardCharsets.UTF_8).replace("\uFEFF","").trim().split("[\\r\\n]",2)[0];
    }

    static void put(Context c,String id,byte[] bytes) throws IOException {
        replace(c,file(c,id).getBaseFile(),bytes);
    }
    static void replace(Context c,File target,byte[] bytes) throws IOException {
        // Commit a fully synced replacement. Android AtomicFile.finishWrite can
        // return without throwing when the target cannot be replaced.
        File next=File.createTempFile("playlist-", ".tmp", target.getParentFile());
        try {
            try(FileOutputStream out=new FileOutputStream(next)){
                out.write(bytes);
                out.getFD().sync();
            }
            if(android.os.Build.VERSION.SDK_INT>=26)FileApi26.replace(next,target);
            else if(!next.renameTo(target))throw new IOException("Cannot commit playlist");
        } finally {
            if(next.exists()) next.delete();
        }
    }

    @android.annotation.TargetApi(26)
    private static final class FileApi26 {
        static void replace(File next,File target)throws IOException{
            java.nio.file.Files.move(next.toPath(),target.toPath(),
                java.nio.file.StandardCopyOption.ATOMIC_MOVE,java.nio.file.StandardCopyOption.REPLACE_EXISTING);
        }
    }

    static synchronized void save(Context c,String id,byte[] bytes,boolean automatic) throws IOException {
        if (!automatic && Node.busy) throw new IOException();
        int size=Node.parse(bytes).size();
        if (automatic && size*2<unfiltered(c,id).size()) throw new IOException();
        put(c,id,bytes);
        SharedPreferences.Editor edit=Node.prefs(c).edit().putLong("updated",System.currentTimeMillis());
        if(id.equals(localId(c))) edit.putString("profile","all").putString("pinned.import",id).putBoolean(Regional.AUTO,false);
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
        return downloadFrom(c,id,url->get(c,url));
    }

    interface Fetch { byte[] read(String url) throws IOException; }

    static byte[] downloadFrom(Context c,String id,Fetch fetch) throws IOException {
        if(!AppConfig.hasList(c,id))throw new IOException();
        byte[] data=fetch.read(AppConfig.asset(c,id+".m3u"));
        Node.parse(data);
        return data;
    }

    static void refreshBuiltins(Context c,Network network,Regional.Current current) {
        if(!Terms.ready(c)||network==null||!AppConfig.subscriptions(c))return;
        refreshBuiltins(c,current,url->getOn(c,network,url));
    }

    static void refreshBuiltins(Context c,Regional.Current current,Fetch fetch){
        String profile=Node.profile(c);
        boolean vpn=Node.vpn(c);
        if("extra".equals(profile)||("custom".equals(profile)&&(!vpn||file(c,importedId(c)).getBaseFile().isFile())))return;
        boolean national=vpn||!"hn".equals(profile);
        boolean local=!vpn && ("hn".equals(profile)||("all".equals(profile)&&"41".equals(Node.region(c))
            &&"mobile".equals(Node.carrier(c))));
        for(String id:new String[]{"cn","hn"}){
            if(!AppConfig.hasList(c,id)||("cn".equals(id)?!national:!local))continue;
            if(!current.valid())return;
            try{
                byte[] next=downloadFrom(c,id,fetch);
                if(!current.valid()||!profile.equals(Node.profile(c)))return;
                save(c,id,next,true);
            }catch(IOException|RuntimeException bad){
                if(current.valid())Node.prefs(c).edit().putBoolean("stale."+id,true).apply();
            }
        }
        OfficialBlocklist.refresh(c,current,fetch);
    }

    static void autoRefresh(Context c,Network network,Regional.Current current) {
        if(!Terms.ready(c)||!AppConfig.subscriptions(c)||!current.valid())return;
        SharedPreferences p=Node.prefs(c);
        String profile=Node.profile(c);
        if(!"extra".equals(profile)&&!("custom".equals(profile)&&file(c,importedId(c)).getBaseFile().isFile()))
            OfficialBlocklist.refresh(c,network,current);
        if(current.valid()&&Regional.active(c,network)&&("all".equals(profile)||"custom".equals(profile))){
            Regional.updateDirectory(c,network,false);
            Regional.refresh(c,network,false,id->Regional.download(c,network,id),current);
        }
        for(String id:new String[]{"hn","cn"}){
            if(!p.getBoolean("online."+id,false))continue;
            if(!profile.equals(id) && !profile.equals("all") && !profile.equals("custom"))continue;
            if(id.equals("hn")&&!"hn".equals(profile)&&(!Node.region(c).equals("41")||!"mobile".equals(Node.carrier(c))))continue;
            if(id.equals("cn")&&profile.equals("custom"))continue;
            if(System.currentTimeMillis()-p.getLong("stamp."+id,0)<86400000L)continue;
            if(!current.valid())return;
            try {
                byte[] next=downloadFrom(c,id,url->getOn(c,network,url));
                if(!current.valid())return;
                save(c,id,next,true);
            }catch(IOException e){if(current.valid())p.edit().putBoolean("stale."+id,true).apply();}
        }
    }
}
