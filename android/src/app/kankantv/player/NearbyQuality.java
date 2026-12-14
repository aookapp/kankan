package app.kankantv.player;

import android.content.Context;
import android.net.Network;
import android.os.SystemClock;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.HashMap;
import java.util.Map;
import org.json.JSONArray;
import org.json.JSONObject;

/** Ephemeral tie-breakers. Never authorizes a URL or changes a station's line list. */
final class NearbyQuality {
    private static final int LIMIT=384*1024;
    static final int COOLDOWN=-100, RECOVERING=-55;
    static final class Snapshot {
        final String area;
        final Network link;
        final long expires;
        final Map<String,Integer> scores;
        Snapshot(String area,Network link,long expires,Map<String,Integer> scores){
            this.area=area;this.link=link;this.expires=expires;
            this.scores=Collections.unmodifiableMap(scores);
        }
    }
    private static volatile Snapshot current;
    private NearbyQuality(){}

    static void forget(){current=null;}

    private static boolean allowed(Context c,Network n){
        if(n==null || !AppConfig.nearby(c) || !Terms.online(c) || !Terms.testing(c) ||
                !Regional.auto(c) || !Regional.active(c,n) || !n.equals(Node.wifi(c)))return false;
        Regional.Area area=Regional.area(c);
        return area.known() && ("mobile".equals(area.carrier) || "telecom".equals(area.carrier) ||
                "unicom".equals(area.carrier));
    }

    private static boolean matches(Snapshot s,Network n,String area,long now){
        return s!=null && now<s.expires && s.link.equals(n) && s.area.equals(area);
    }

    static Map<String,Integer> scores(Context c){
        Snapshot s=current;
        if(s!=null){
            Network n=Node.wifi(c);
            if(allowed(c,n) && matches(s,n,Regional.area(c).key(),SystemClock.elapsedRealtime()))return s.scores;
        }
        return Collections.emptyMap();
    }

    static int bonus(Map<String,Integer> scores,Catalog.Entry entry){
        if(scores.isEmpty() || (entry.operator==null && !"cn".equals(entry.feed) && !"hn".equals(entry.feed)))return 0;
        Integer value=scores.get(entry.id);
        if(value==null)return 0;
        // Three successes out of three score only 44 under Wilson. This is
        // already useful evidence against an entirely unknown alternate.
        return value==COOLDOWN||value==RECOVERING ? value : value+15;
    }

    static Snapshot parse(byte[] data,Network n,String area,long now) throws IOException {
        try{
            if(data==null || data.length>LIMIT)throw new IOException();
            JSONObject json=new JSONObject(new String(data,StandardCharsets.UTF_8));
            if(!Integer.valueOf(1).equals(json.opt("schema")) || json.length()!=5 ||
                    !(json.opt("region") instanceof String) || !(json.opt("carrier") instanceof String) ||
                    !(json.getString("region")+"."+json.getString("carrier")).equals(area) ||
                    !(json.opt("ttl") instanceof Integer))throw new IOException();
            int ttl=json.getInt("ttl");
            JSONArray rows=json.getJSONArray("items");
            if(ttl<1 || ttl>1800 || rows.length()>2000)throw new IOException();
            Map<String,Integer> scores=new HashMap<>();
            for(int i=0;i<rows.length();i++){
                JSONObject row=rows.getJSONObject(i);
                if(row.length()!=3 || !(row.opt("id") instanceof String) ||
                        !(row.opt("score") instanceof Integer))throw new IOException();
                String id=row.getString("id"),state=row.getString("state");
                int score=row.getInt("score");
                if(!id.matches("[0-9a-f]{64}") || scores.containsKey(id) || score<0 || score>100)
                    throw new IOException();
                // Neutral evidence is 50. Even a full swing cannot override local results.
                if("cooldown".equals(state))score=COOLDOWN;
                else if("recovering".equals(state))score=RECOVERING;
                else if("normal".equals(state))score-=50;
                else throw new IOException();
                scores.put(id,score);
            }
            return new Snapshot(area,n,now+ttl*1000L,scores);
        }catch(org.json.JSONException|RuntimeException bad){throw new IOException("Invalid regional quality");}
    }

    interface Fetch {byte[] read(String target) throws IOException;}
    static void refresh(Context c,Network n,Regional.Current valid,Fetch fetch){
        if(!allowed(c,n) || !valid.valid())return;
        String area=Regional.area(c).key();
        if(matches(current,n,area,SystemClock.elapsedRealtime()))return;
        try{
            byte[] data=fetch.read(AppConfig.service(c)+"/v1/nearby");
            Snapshot fresh=parse(data,n,area,SystemClock.elapsedRealtime());
            if(valid.valid() && allowed(c,n) && area.equals(Regional.area(c).key()))current=fresh;
        }catch(IOException|RuntimeException ignored){/* Optional. Keep using local results. */}
    }

    static void refresh(Context c,Network n,Regional.Current valid){
        refresh(c,n,valid,target->{
            HttpURLConnection h=(HttpURLConnection)n.openConnection(new URL(target));
            try{
                h.setInstanceFollowRedirects(false);
                h.setUseCaches(false);
                h.setConnectTimeout(1800);
                h.setReadTimeout(2200);
                h.setRequestProperty("Accept","application/json");
                h.setRequestProperty("User-Agent",Lists.clientName(c));
                if(h.getResponseCode()!=200 || h.getContentLength()>LIMIT)throw new IOException();
                try(InputStream in=h.getInputStream(); ByteArrayOutputStream out=new ByteArrayOutputStream()){
                    byte[] buf=new byte[8192];
                    for(int len;(len=in.read(buf))!=-1;){
                        if(out.size()+len>LIMIT || !valid.valid() || !allowed(c,n))throw new IOException();
                        out.write(buf,0,len);
                    }
                    return out.toByteArray();
                }
            }finally{h.disconnect();}
        });
    }
}
