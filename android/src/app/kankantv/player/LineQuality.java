package app.kankantv.player;

import android.content.Context;
import android.content.SharedPreferences;
import android.net.Network;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.json.JSONException;
import org.json.JSONObject;

/** Read-only line details. Response timing is for HTTP headers, not a media-quality test. */
public final class LineQuality {
    private static final long WEEK=7L*86400000;
    private static final int MIN_SAMPLES=5;
    private static final Display UNKNOWN=new Display("待测","未测",-1,-1,false,false);
    private LineQuality(){}

    public static final class Display {
        public final String detail,simple;
        public final int score,latencyMs;
        public final boolean startup,nearby;
        private Display(String detail,String simple,int score,int latencyMs,boolean startup,boolean nearby){
            this.detail=detail;
            this.simple=simple;
            this.score=score;
            this.latencyMs=latencyMs;
            this.startup=startup;
            this.nearby=nearby;
        }
    }

    public static Display describe(Context c,Catalog.Entry item){
        return describeAll(c,Collections.singletonList(item)).get(0);
    }

    public static List<Display> describeAll(Context c,List<Catalog.Entry> items){
        if(items.isEmpty())return Collections.emptyList();
        if(!Terms.testing(c))return Collections.nCopies(items.size(),UNKNOWN);
        Network link=Node.wifi(c);
        if(link==null||!Regional.active(c,link))return Collections.nCopies(items.size(),UNKNOWN);
        Snapshot state=new Snapshot(c);
        List<Display> result=new ArrayList<>(items.size());
        for(Catalog.Entry item:items)result.add(state.describe(item));
        if(!link.equals(Node.wifi(c))||!Terms.testing(c)||!state.prefix.equals(Node.resultKey(c,"")))
            return Collections.nCopies(items.size(),UNKNOWN);
        return Collections.unmodifiableList(result);
    }

    // 95% Wilson lower bound, with a bounded penalty for slow responses. An
    // occasional fast response cannot disguise a weak or tiny sample set.
    private static int quality(int passes,int samples,int ms){
        return samples < MIN_SAMPLES ? -1 : confidence(passes,samples,ms);
    }

    static int confidence(int passes,int samples,int ms){
        if(samples<1||passes<0||passes>samples||ms<0)return 0;
        double z=1.96, z2=z*z, n=samples, p=passes/n;
        double lower=(p+z2/(2*n)-z*Math.sqrt((p*(1-p)+z2/(4*n))/n))/(1+z2/n);
        double factor=1.0-0.20*Math.min(ms,Playback.TIMEOUT_MS)/Playback.TIMEOUT_MS;
        return Math.max(0,Math.min(100,(int)Math.round(100*lower*factor)));
    }

    private static String timing(int ms){
        return ms<1000?ms+" 毫秒":String.format(Locale.ROOT,"%.1f 秒",ms/1000d);
    }

    private static final class Snapshot {
        final SharedPreferences http,feedback;
        final Map<String,Integer> nearby;
        final String network,prefix;
        final long now=System.currentTimeMillis();
        final boolean scopedLegacy;

        Snapshot(Context c){
            http=Node.prefs(c);
            feedback=ChannelGuide.feedback(c);
            network=ChannelGuide.scope(c);
            prefix=Node.resultKey(c,"");
            nearby=NearbyQuality.scores(c);
            // Only the automatic key included a verified network handle before
            // explicit per-measurement scopes were introduced.
            scopedLegacy=Regional.auto(c);
        }

        Display describe(Catalog.Entry item){
            if(item==null)return UNKNOWN;
            int frame=ChannelGuide.feedbackMs(feedback,network,item,now);
            if(frame==-1)return new Display("本机播放失败 · 暂缓","暂缓",-1,-1,false,false);
            Display probe=item.feed==null&&item.operator==null?UNKNOWN:measurement(item);
            if(frame>=0){
                String score=probe.score<0?"":" · 线路 "+probe.score+" 分";
                return new Display("开播 "+timing(frame)+score,"播过",probe.score,frame,true,false);
            }
            if(probe!=UNKNOWN)return probe;
            if(!ChannelGuide.sourceScope(item).isEmpty())return UNKNOWN;
            Integer reference=nearby.get(item.id);
            if(reference==null)return UNKNOWN;
            if(reference==NearbyQuality.COOLDOWN)
                return new Display("同网暂缓","暂缓",-1,-1,false,true);
            if(reference==NearbyQuality.RECOVERING)
                return new Display("同网恢复中","恢复中",-1,-1,false,true);
            if(reference< -50||reference>50)return UNKNOWN;
            int score=reference+50;
            return new Display("同网参考 "+score+" 分","同网参考",score,-1,false,true);
        }

        Display measurement(Catalog.Entry item){
            try{
                String value=http.getString(prefix+item.id,null);
                if(value==null)return UNKNOWN;
                JSONObject row=new JSONObject(value);
                if(row.has("networkScope")){
                    if(!ChannelGuide.sameMeasurement(row,network,item))return UNKNOWN;
                }else if(!scopedLegacy || !ChannelGuide.sourceScope(item).isEmpty() || row.has("sourceScope")){
                    return UNKNOWN;
                }
                Object time=row.opt("time");
                if(!(time instanceof Long || time instanceof Integer))return UNKNOWN;
                long stamp=((Number)time).longValue();
                if(stamp>now||stamp<=now-WEEK)return UNKNOWN;
                int status=integer(row,"status",-1);
                if(status!=0&&(status<100||status>599))return UNKNOWN;
                boolean ok=status==200||status==206;
                if(!Boolean.valueOf(ok).equals(row.opt("ok")))return UNKNOWN;
                int passes=integer(row,"passes",ok?1:0),samples=integer(row,"samples",1);
                if(samples<1||passes<(ok?1:0)||passes>samples-(ok?0:1))return UNKNOWN;
                if(!ok){
                    String detail=status!=0?"本机 HTTP "+status:
                            "响应超时".equals(row.opt("reason"))?"本机超时":"本机未连通";
                    return new Display(detail,"暂缓",-1,-1,false,false);
                }
                int ms=integer(row,"responseMs",-1);
                if(ms<0||ms>60000)return UNKNOWN;
                int score=quality(passes,samples,ms);
                String note=score<0?"样本少":"线路 "+score+" 分";
                return new Display("响应 "+timing(ms)+" · "+note,"有响应",score,ms,false,false);
            }catch(JSONException|ClassCastException invalid){return UNKNOWN;}
        }

        private static int integer(JSONObject row,String name,int absent){
            if(!row.has(name))return absent;
            Object v=row.opt(name);
            if(!(v instanceof Integer||v instanceof Long))return -1;
            long n=((Number)v).longValue();
            return n<0||n>Integer.MAX_VALUE?-1:(int)n;
        }
    }
}
