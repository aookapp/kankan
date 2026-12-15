package app.kankantv.player;

import android.content.Context;
import java.io.IOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import org.json.JSONObject;
import org.json.JSONArray;
import java.util.Collections;
import java.util.HashSet;
import java.util.Set;

/** Public distribution has no default network services. Endpoints are not secrets. */
final class AppConfig {
    private static volatile AppConfig loaded;
    private final String subscriptionBase,updateBase,serviceBase,serviceLocation,initialPlaylist,consentScope,project;
    private final Set<String> hosts=new HashSet<>();
    private final int minimum;
    private final boolean directory,autoRegion,bundledGuide,onlineGuide,national,local,officialBlocklist,regionalQuality;

    private AppConfig(JSONObject settings){
        project=ProjectPage.address(settings.optString("projectRepository",""));
        subscriptionBase=origin(settings.optString("subscriptionBase",""));
        updateBase=origin(settings.optString("updateBase",""));
        serviceLocation=settings.optString("serviceLocation","").trim();
        serviceBase=serviceLocation.isEmpty()?"":origin(settings.optString("serviceBase",""));
        // A new recipient or location needs a new choice even on an in-place update.
        // This is derived solely from build configuration, never from a device or viewer.
        String destinations=subscriptionBase+"\n"+serviceBase+"\n"+serviceLocation;
        consentScope=java.util.UUID.nameUUIDFromBytes(destinations.getBytes(StandardCharsets.UTF_8)).toString();
        JSONArray playlists=settings.optJSONArray("playlists");
        boolean cn=playlists==null&&!subscriptionBase.isEmpty(),hn=cn;
        if(playlists!=null)for(int i=0;i<playlists.length();i++){
            cn|="cn".equals(playlists.optString(i));
            hn|="hn".equals(playlists.optString(i));
        }
        national=cn;local=hn;
        initialPlaylist=!cn&&hn?"hn":"all";
        bundledGuide=settings.optBoolean("bundledGuide",false);
        onlineGuide=!subscriptionBase.isEmpty()&&settings.optBoolean("onlineGuide",true);
        officialBlocklist=Boolean.TRUE.equals(settings.opt("officialBlocklist"));
        regionalQuality=!serviceBase.isEmpty() && Boolean.TRUE.equals(settings.opt("regionalQuality"));
        directory=settings.optBoolean("regionalDirectory",false);
        autoRegion=directory && national && !subscriptionBase.isEmpty() && !serviceBase.isEmpty()
                && Boolean.TRUE.equals(settings.opt("autoRegion"));
        minimum=Math.max(1,Math.min(102,settings.optInt("minRoutes",1)));
        if(!subscriptionBase.isEmpty())hosts.add(URI.create(subscriptionBase).getRawAuthority());
        JSONArray extra=settings.optJSONArray("regionHosts");
        if(extra!=null)for(int n=0;n<Math.min(32,extra.length());n++){
            String host=extra.optString(n,"");
            if(host.matches("[a-z0-9.-]+")&&Catalog.isPublicUrl("https://"+host+"/"))hosts.add(host);
        }
    }
    private static String origin(String value){
        if(value.isEmpty())return "";
        try{
            URI uri=URI.create(value);
            if(!Catalog.isPublicUrl(value)||!"https".equalsIgnoreCase(uri.getScheme())
                    ||uri.getRawQuery()!=null||uri.getRawFragment()!=null
                    ||(!uri.getRawPath().isEmpty()&&!uri.getRawPath().equals("/")))return "";
            return "https://"+uri.getRawAuthority();
        }catch(IllegalArgumentException e){return "";}
    }
    private static AppConfig get(Context c){
        AppConfig value=loaded;
        if(value!=null)return value;
        synchronized(AppConfig.class){
            if(loaded==null){
                try{
                    byte[] bytes=Node.read(c.getAssets().open("android.json"));
                    loaded=new AppConfig(new JSONObject(new String(bytes,StandardCharsets.UTF_8)));
                }catch(Exception missing){loaded=new AppConfig(new JSONObject());}
            }
            return loaded;
        }
    }
    static String updateBase(Context c){return get(c).updateBase;}
    static String project(Context c){return get(c).project;}
    static String consentScope(Context c){return get(c).consentScope;}
    static boolean nearby(Context c){return get(c).regionalQuality;}
    static String service(Context c){return get(c).serviceBase;}
    static String location(Context c){return get(c).serviceLocation;}
    static String initialPlaylist(Context c){return get(c).initialPlaylist;}
    static Set<String> regionHosts(Context c){return Collections.unmodifiableSet(get(c).hosts);}
    static int minRoutes(Context c){return get(c).minimum;}
    static boolean subscriptions(Context c){return !get(c).subscriptionBase.isEmpty();}
    static boolean bundledGuide(Context c){return get(c).bundledGuide;}
    static boolean onlineGuide(Context c){return get(c).onlineGuide;}
    static boolean officialBlocklist(Context c){return get(c).officialBlocklist;}
    static boolean hasList(Context c,String id){return "cn".equals(id)?get(c).national:"hn".equals(id)&&get(c).local;}
    static boolean autoRegion(Context c){return get(c).autoRegion;}
    static boolean directory(Context c){return subscriptions(c)&&get(c).directory;}
    static String asset(Context c,String name)throws IOException{
        if(!subscriptions(c)||!(name.equals("cn.m3u")||name.equals("hn.m3u")||
                name.equals("epg.xml")||name.equals("regions.json")||
                (name.equals("blocklist.json")&&officialBlocklist(c))))throw new IOException("No configured asset");
        return get(c).subscriptionBase+"/"+name;
    }
    static boolean isSubscription(Context c,String url){
        return subscriptions(c)&&url.startsWith(get(c).subscriptionBase+"/");
    }
}
