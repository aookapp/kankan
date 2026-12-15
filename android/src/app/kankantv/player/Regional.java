package app.kankantv.player;

import android.content.Context;
import android.content.SharedPreferences;
import android.net.Network;
import android.os.SystemClock;

import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.*;

/**
 * One exact province and provider at a time. The selection persists. Automatic
 * results, however, are only trusted on the Network on which they were obtained.
 */
final class Regional {
    static final String AUTO="area.auto", MIGU="area.migu";
    static final long DAY=86400000L;
    static final class Area {
        final String code, carrier, id;
        Area(String code,String carrier){
            this.code=Lists.codes[Lists.index(Lists.codes,code)];
            this.carrier=Lists.carriers[Lists.index(Lists.carriers,carrier)];
            this.id=CarrierDirectory.id(this.code,this.carrier);
        }
        String key(){return code+"."+carrier;}
        boolean known(){return !"00".equals(code);}
        boolean isMobile(){return "mobile".equals(carrier);}
        String title(){
            if(!known())return "未识别地区";
            return Lists.names[Lists.index(Lists.codes,code)]+" · "+
                Lists.carrierNames[Lists.index(Lists.carriers,carrier)];
        }
    }
    private static final class Proof {
        final Network network;
        final Area area;
        final long at=SystemClock.elapsedRealtime();
        Proof(Network network,Area area){this.network=network;this.area=area;}
    }
    private static volatile Proof proof, lastConfirmed;
    private Regional(){}

    private static final Object DIRECTORY = new Object();
    private static volatile File directoryFile;
    static void restoreDirectory(Context c) {
        if(!AppConfig.directory(c))return;
        File file=new File(c.getFilesDir(),"regions.json");
        if(file.equals(directoryFile) && CarrierDirectory.ready())return;
        synchronized(DIRECTORY){
            if(file.equals(directoryFile) && CarrierDirectory.ready())return;
            if(!file.isFile())return;
            try{
                CarrierDirectory.activate(CarrierDirectory.decode(AppConfig.regionHosts(c),Node.read(new FileInputStream(file))));
                directoryFile=file;
            }catch(IOException ignored){}
        }
    }
    static void saveDirectory(Context c,byte[] bytes) throws IOException {
        CarrierDirectory fresh=CarrierDirectory.decode(AppConfig.regionHosts(c),bytes);
        synchronized(DIRECTORY){
            if(fresh.routeCount()<AppConfig.minRoutes(c)||fresh.routeCount()*100<CarrierDirectory.size()*80)
                throw new IOException("Incomplete region directory");
            File file=new File(c.getFilesDir(),"regions.json");
            Lists.replace(c,file,bytes);
            CarrierDirectory.activate(fresh);
            directoryFile=file;
        }
    }
    static boolean updateDirectory(Context c,Network n,boolean force){
        if(!Terms.ready(c)||!AppConfig.directory(c))return false;
        restoreDirectory(c);
        File file=directoryFile;
        long age=file==null?Long.MAX_VALUE:System.currentTimeMillis()-file.lastModified();
        if(!force && CarrierDirectory.ready() && age>=0 && age<DAY)return true;
        try{
            byte[] bytes=read(c,n,AppConfig.asset(c,"regions.json"),false);
            if(!n.equals(Node.wifi(c)))return false;
            saveDirectory(c,bytes);
        }catch(IOException|RuntimeException ignored){return CarrierDirectory.ready();}
        return true;
    }

    static Area area(Context c){return new Area(Node.region(c),Node.carrier(c));}
    static boolean supported(String code,String carrier){return CarrierDirectory.id(code,carrier)!=null;}

    static boolean auto(Context c){
        SharedPreferences p=Node.prefs(c);
        // Resolve pre-profile lists before choosing the default for a new installation.
        if(!p.contains("profile"))Lists.migrate(c);
        boolean unset=!p.contains("region") ||
                (AppConfig.autoRegion(c) && "00".equals(Node.region(c)) && "all".equals(Node.profile(c)));
        return Terms.online(c)&&p.getBoolean(AUTO,!p.getBoolean("located",false) && unset
                && !p.contains("source") && !p.contains("pinned.import"));
    }
    static boolean migu(Context c){return Node.prefs(c).getBoolean(MIGU,false);}
    static boolean active(Context c, Network network){
        if(!auto(c))return true;
        Proof current=proof;
        return network!=null&&current!=null&&network.equals(current.network)&&current.area.key().equals(area(c).key());
    }
    static boolean needsLookup(Context c, Network n){
        Proof current=proof;
        return auto(c)&&(!active(c,n)||current==null||SystemClock.elapsedRealtime()-current.at>6*3600000L);
    }
    static void invalidate(){proof=lastConfirmed=null;Broadband.forget();NearbyQuality.forget();}

    // Manual choices are never evidence. A switch back can reuse a recent
    // confirmed answer only on the same live link, without renewing its age.
    static synchronized boolean enableAuto(Context c,Network n){
        if(!Terms.online(c)||Node.busy)return false;
        Proof last=lastConfirmed;
        if(last!=null && n!=null && n.equals(Node.wifi(c)) && n.equals(last.network) &&
                SystemClock.elapsedRealtime()-last.at<5*60000L){
            if(!select(c,last.area,true,n,true))return false;
            proof=lastConfirmed=last;
            return true;
        }
        invalidate();
        Node.prefs(c).edit().putBoolean(AUTO,true).putString("profile","all")
            .putBoolean("located",false).putString("region","00").putString("carrier","unknown")
            .remove("last.http").remove("ended.http").remove(ReportSync.TIME).remove(ReportSync.STATUS).apply();
        return true;
    }
    static boolean accepts(Context c,Network n,String id){
        if(n==null||!n.equals(Node.wifi(c))||!AppConfig.directory(c)||id==null||!active(c,n))return false;
        String profile=Node.profile(c);
        if(!"all".equals(profile)&&!"custom".equals(profile))return false;
        Area selected=area(c);
        return id.equals(selected.id)||("migu".equals(id)&&selected.isMobile()&&migu(c));
    }

    static synchronized boolean select(Context c, Area selected, boolean automatic, Network n, boolean resetProfile){
        if(Node.busy)return false;
        if(automatic&&(!Terms.online(c)||n==null||!n.equals(Node.wifi(c))))return false;
        SharedPreferences p=Node.prefs(c);
        String oldProfile=Node.profile(c);
        boolean changed=!area(c).key().equals(selected.key()) || automatic!=auto(c);
        SharedPreferences.Editor edit=p.edit().putBoolean(AUTO,automatic)
            .putString("region",selected.code).putString("carrier",selected.carrier)
            .putBoolean("located",selected.known());
        if(resetProfile)edit.putString("profile","all");
        if(changed || (resetProfile&&!"all".equals(oldProfile)))
            edit.remove("last.http").remove("ended.http").remove(ReportSync.TIME).remove(ReportSync.STATUS);
        if(changed)NearbyQuality.forget();
        proof=automatic && selected.known() && !"unknown".equals(selected.carrier)?new Proof(n,selected):null;
        if(automatic)lastConfirmed=proof;
        edit.apply();
        return true;
    }

    static String description(Context c){
        Area value=area(c);
        if(auto(c)&&!active(c,Node.wifi(c)))return "待识别 · 全国频道";
        String s=value.title();
        int count=value.id==null?0:Node.prefs(c).getInt("count."+value.id,0);
        if(count>0&&age(c,value.id)<=7*DAY)s+=" · "+count+" 条本地线路";
        return s;
    }

    static Area lookup(Context c,Network n) throws Exception {
        if(!Terms.online(c))throw new IOException("Automatic region is off");
        return Broadband.lookup(c,n);
    }

    static byte[] download(Context c,Network n,String id) throws IOException {
        if(!Terms.ready(c)||!AppConfig.directory(c))throw new IOException("Not configured");
        return read(c,n,CarrierDirectory.url(id),!"migu".equals(id));
    }
    // Do not follow redirects or reuse third-party headers on any other host.
    private static byte[] read(Context c, Network n, String url, boolean provider) throws IOException {
        if(n==null||!n.equals(Node.wifi(c)))throw new IOException("Network changed");
        HttpURLConnection h=(HttpURLConnection)n.openConnection(new URL(url));
        try{
            h.setInstanceFollowRedirects(false);h.setUseCaches(false);
            h.setConnectTimeout(5000);h.setReadTimeout(8000);
            h.setRequestProperty("User-Agent",provider?CarrierDirectory.userAgent():Lists.clientName(c));
            if(h.getResponseCode()!=200||h.getContentLength()>1048576)throw new IOException("No subscription");
            byte[] data=Node.read(h.getInputStream());
            if(!n.equals(Node.wifi(c)))throw new IOException("Network changed");
            return data;
        }finally{h.disconnect();}
    }

    // The app stores only the selected catalogues in private internal storage.
    private static final class Cache {
        final List<Catalog.Entry> entries;
        final long stamp;
        final File path;
        Cache(File path,long stamp,List<Catalog.Entry> entries){
            this.path=path;this.stamp=stamp;
            this.entries=Collections.unmodifiableList(entries);
        }
    }
    private static final LinkedHashMap<String,Cache> memory=new LinkedHashMap<String,Cache>(4,.75f,true){
        @Override protected boolean removeEldestEntry(Map.Entry<String,Cache> oldest){return size()>3;}
    };
    static String fileId(String id){
        CarrierDirectory.url(id);
        return "regional-"+id;
    }
    static long age(Context c,String id){
        long now=System.currentTimeMillis();
        long stamp=Node.prefs(c).getLong("stamp.area."+id,0);
        return stamp>0&&stamp<=now?now-stamp:Long.MAX_VALUE;
    }
    static boolean fresh(Context c,String id){
        return age(c,id)<("migu".equals(id)?3600000L:DAY)&&!cached(c,id).isEmpty();
    }
    static synchronized List<Catalog.Entry> cached(Context c,String id){
        if(id==null||!CarrierDirectory.has(id)||age(c,id)>("migu".equals(id)?DAY:7*DAY))return Collections.emptyList();
        File path=Lists.file(c,fileId(id)).getBaseFile();
        long stamp=Node.prefs(c).getLong("stamp.area."+id,0);
        if(!path.isFile())return Collections.emptyList();
        Cache last=memory.get(id);
        if(last!=null&&last.path.equals(path)&&last.stamp==stamp)return last.entries;
        try{
            Cache next=new Cache(path,stamp,CarrierDirectory.parse(id,Lists.bytes(c,fileId(id))));
            memory.put(id,next);
            return next.entries;
        }catch(IOException|RuntimeException e){return Collections.emptyList();}
    }
    static synchronized void install(Context c,String id,byte[] data) throws IOException {
        List<Catalog.Entry> entries=CarrierDirectory.parse(id,data);
        if(entries.size()*2<cached(c,id).size())throw new IOException("Incomplete playlist");
        String key=fileId(id);
        Lists.put(c,key,data);
        long stamp=System.currentTimeMillis();
        memory.put(id,new Cache(Lists.file(c,key).getBaseFile(),stamp,entries));
        Node.prefs(c).edit().putLong("stamp.area."+id,stamp).putInt("count."+id,entries.size()).apply();
    }

    static List<String> desired(Context c){
        List<String> feeds=new ArrayList<>(2);
        Area a=area(c);
        if(!AppConfig.directory(c))return feeds;
        if(a.id!=null)feeds.add(a.id);
        if(a.isMobile()&&migu(c)&&CarrierDirectory.has("migu"))feeds.add("migu");
        return feeds;
    }
    interface Fetch {byte[] read(String id) throws IOException;}
    interface Current {boolean valid();}
    static String refresh(Context c,Network n,boolean force,Fetch fetch,Current current){
        return refresh(c,n,force,fetch,current,true);
    }
    static String refresh(Context c,Network n,boolean force,Fetch fetch,Current current,boolean includeMigu){
        List<String> feeds=desired(c);
        if(!includeMigu && feeds.remove("migu") && feeds.isEmpty())return "";
        if(!CarrierDirectory.ready())return "地区目录暂不可用，保留全国频道和本地导入。";
        if(feeds.isEmpty()){
            return "没有匹配的运营商清单，保留全国频道和本地导入。";
        }
        List<String> notes=new ArrayList<>();
        for(String id:feeds){
            if(!current.valid()||!accepts(c,n,id))return "";
            String label=id.equals("migu")?"移动咪咕":"本地";
            try{
                if(force||!fresh(c,id)){
                    byte[] data=fetch.read(id);
                    if(!current.valid()||!accepts(c,n,id))return "";
                    install(c,id,data);
                }
                notes.add(label+" "+cached(c,id).size()+" 条");
            }catch(IOException|RuntimeException ex){
                notes.add(label+(cached(c,id).isEmpty()?"清单未取得":"更新失败，沿用缓存"));
            }
        }
        if(notes.size()==1&&notes.get(0).matches("本地 [0-9]+ 条"))return "";
        return android.text.TextUtils.join(" · ",notes);
    }
}
