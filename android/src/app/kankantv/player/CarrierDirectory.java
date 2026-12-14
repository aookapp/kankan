package app.kankantv.player;

import java.io.IOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.*;
import org.json.JSONArray;
import org.json.JSONObject;

/** Only publisher-approved HTTPS hosts can supply regional playlists. */
final class CarrierDirectory {
    private static volatile CarrierDirectory index;
    private final Map<String,String> routes=new LinkedHashMap<>();
    private final Map<String,String> links=new HashMap<>();
    private final Set<String> origins=new HashSet<>(), annotated=new HashSet<>();
    private final String agent;

    private CarrierDirectory(Set<String> hosts,JSONObject data) throws Exception {
        if(data.getInt("schema")!=1)throw new IOException("Unknown schema");
        agent=data.getString("userAgent");
        if(!agent.matches("[!-~][ -~]{0,127}"))
            throw new IOException("Unexpected subscription client");
        JSONArray rows=data.getJSONArray("routes");
        if(rows.length()<1||rows.length()>102)throw new IOException("Invalid region count");
        for(int i=0;i<rows.length();i++){
            JSONObject row=rows.getJSONObject(i);
            String region=row.getString("region"),carrier=row.getString("carrier");
            String id=row.getString("id"),url=row.getString("url");
            if(!region.matches("1[1-5]|2[1-3]|3[1-7]|4[1-6]|5[0-4]|6[1-5]|71|81|82")
                    ||!carrier.matches("mobile|unicom|telecom")||!id.matches("[a-z][a-z0-9_-]{1,31}")
                    ||id.matches("cn|hn|migu|extra|channels|local-.*")||!validLink(url,hosts,id))
                throw new IOException("Invalid subscription");
            if(routes.put(region+"."+carrier,id)!=null||links.put(id,url)!=null)
                throw new IOException("Ambiguous provider");
        }
        String migu=data.optString("migu","");
        if(!migu.isEmpty()){
            if(!validLink(migu,hosts,null))throw new IOException("Bad supplement");
            links.put("migu",migu);
        }
        JSONArray pins=data.getJSONArray("origins");
        if(pins.length()>512)throw new IOException("Too many origins");
        for(int i=0;i<pins.length();i++){
            String pin=pins.getString(i);
            if(!pin.matches("[a-f0-9]{64}"))throw new IOException("Bad origin");
            origins.add(pin);
        }
        JSONArray trim=data.optJSONArray("trimLabels");
        if(trim!=null)for(int i=0;i<trim.length();i++)annotated.add(trim.getString(i));
    }

    private static boolean validLink(String raw,Set<String> hosts,String id) {
        URI u=URI.create(raw);
        return "https".equals(u.getScheme())&&hosts.contains(u.getRawAuthority())&&u.getHost()!=null
            &&u.getRawUserInfo()==null&&u.getRawFragment()==null&&u.getRawQuery()==null&&u.normalize().equals(u)
            &&u.getRawPath().matches("/[A-Za-z0-9_./-]+[.]m3u")
            &&(id==null||u.getRawPath().endsWith("/"+id+".m3u"));
    }
    static CarrierDirectory decode(Set<String> hosts,byte[] bytes)throws IOException{
        if(bytes==null||bytes.length>131072)throw new IOException("Invalid directory size");
        try{return new CarrierDirectory(hosts,new JSONObject(new String(bytes,StandardCharsets.UTF_8)));}
        catch(Exception e){throw new IOException("Invalid directory",e);}
    }
    static void activate(CarrierDirectory value){index=value;}
    static boolean ready(){return index!=null;}
    int routeCount(){return routes.size();}
    static int size(){CarrierDirectory d=index;return d==null?0:d.routes.size();}
    static boolean has(String id){CarrierDirectory d=index;return d!=null&&d.links.containsKey(id);}
    static String id(String region,String carrier) {
        CarrierDirectory d=index;
        return d==null?null:d.routes.get(region+"."+carrier);
    }
    static String url(String id){
        CarrierDirectory d=index;
        if(d==null||!d.links.containsKey(id))throw new IllegalArgumentException("Unlisted subscription");
        return d.links.get(id);
    }
    static String userAgent(){
        if(index==null)throw new IllegalStateException("No directory");
        return index.agent;
    }

    static List<Catalog.Entry> parse(String id,byte[] bytes) throws java.io.IOException {
        url(id);
        if(bytes==null || bytes.length>1024*1024)throw new java.io.IOException("Invalid size");
        String doc=new String(bytes,StandardCharsets.UTF_8).replace("\uFEFF","").trim();
        if(!doc.startsWith("#EXTM3U"))throw new java.io.IOException("Not a playlist");
        // Some providers append a human-readable "$line quality" label to HLS rows.
        // Never strip dollar signs in a different playlist or a signed query.
        if(index.annotated.contains(id)){
            StringBuilder cleaned=new StringBuilder(doc.length());
            for(String raw:doc.split("\\r?\\n")){
                int marker=raw.lastIndexOf('$');
                if(raw.startsWith("http") && marker>0 && raw.indexOf(".m3u8")>0 &&
                        marker>raw.indexOf(".m3u8") &&
                        raw.substring(marker+1).matches("[a-zA-Z0-9 \u4e00-\u9fff]{1,80}"))
                    raw=raw.substring(0,marker);
                cleaned.append(raw).append('\n');
            }
            doc=cleaned.toString();
        }
        List<Catalog.Entry> items=Catalog.parse(doc,id,line->pinned(id,line));
        if(items.isEmpty()||items.size()>2000)throw new java.io.IOException("No supported channels");
        return items;
    }

    static String origin(String raw) {
        if(raw==null || raw.length()>8192)return null;
        try {
            URI u=URI.create(raw);
            if(u.getHost()==null || u.getRawUserInfo()!=null || u.getRawFragment()!=null ||
                    u.getRawAuthority().endsWith(":") || u.getPort()>65535 || u.getPort()==0)return null;
            String scheme=u.getScheme().toLowerCase(Locale.ROOT);
            int implicit;
            switch(scheme) {
                case "http": implicit=80; break;
                case "https": implicit=443; break;
                case "rtsp": implicit=554; break;
                default: return null;
            }
            return scheme+"://"+u.getHost().toLowerCase(Locale.ROOT)+":"+(u.getPort()<0?implicit:u.getPort());
        }catch(IllegalArgumentException|NullPointerException e){return null;}
    }
    static boolean pinned(String id,String raw) {
        String origin=origin(raw);
        if(id==null||origin==null)return false;
        try{
            byte[] hash=MessageDigest.getInstance("SHA-256").digest((id+"|"+origin).getBytes(StandardCharsets.UTF_8));
            StringBuilder digest=new StringBuilder(64);
            for(byte b:hash)digest.append(Character.forDigit((b>>4)&15,16)).append(Character.forDigit(b&15,16));
            CarrierDirectory d=index;
            return d!=null && d.origins.contains(digest.toString());
        }catch(NoSuchAlgorithmException impossible){throw new IllegalStateException(impossible);}
    }
}
