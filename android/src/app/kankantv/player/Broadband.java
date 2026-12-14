package app.kankantv.player;

import android.content.Context;
import android.net.ConnectivityManager;
import android.net.LinkProperties;
import android.net.Network;
import android.os.SystemClock;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.*;
import okhttp3.ConnectionPool;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;
import org.json.JSONObject;

/** The same HTTPS service sees each egress. No GPS, SSID, SIM, IP echo or external geocoder. */
final class Broadband {
    private static final ExecutorService LOOKUPS=Executors.newFixedThreadPool(2,r->{
        Thread t=new Thread(r,"KankanEgress");t.setDaemon(true);return t;
    });
    private static final class Evidence {
        final Network link;
        final String key;
        final long at=SystemClock.elapsedRealtime();
        Evidence(Network n,Regional.Area area){link=n;key=area.key();}
    }
    private static volatile Evidence last;
    private Broadband(){}

    static void playing(Context c,Catalog.Entry source){
        if(source==null || source.operator==null || "migu".equals(source.operator))return;
        Regional.Area area=Regional.area(c);
        Network link=Node.wifi(c);
        if(link!=null && source.operator.equals(area.id) && Regional.active(c,link))
            last=new Evidence(link,area);
    }
    static void forget(){last=null;}
    static String recent(Network n){
        Evidence e=last;
        if(e==null || !e.link.equals(n) || SystemClock.elapsedRealtime()-e.at>1800000L)return null;
        return e.key;
    }
    private static boolean specific(Regional.Area value){
        return value!=null && value.known() && ("telecom".equals(value.carrier)
                || "mobile".equals(value.carrier) || "unicom".equals(value.carrier));
    }
    static Regional.Area decide(Regional.Area first,Regional.Area second,String proven){
        if(first==null||!first.known())return second==null?first:second;
        if(second==null||!second.known())return first;
        if(first.key().equals(second.key()))return first;
        boolean same=first.code.equals(second.code);
        if(same){
            if(specific(first)&&"unknown".equals(second.carrier))return first;
            if(specific(second)&&"unknown".equals(first.carrier))return second;
        }
        // A previous *successful playback* on this very same link may break
        // a tie only when one of the current answers independently agrees.
        if(first.key().equals(proven)&&specific(first))return first;
        if(second.key().equals(proven)&&specific(second))return second;
        return new Regional.Area(same?first.code:"00","unknown");
    }

    static List<List<InetAddress>> families(InetAddress[] all){
        List<InetAddress> v4=new ArrayList<>(),v6=new ArrayList<>();
        for(InetAddress ip:all){
            if(!Catalog.isPublicAddress(ip))continue;
            List<InetAddress> bucket=ip instanceof Inet6Address?v6:v4;
            if(!bucket.contains(ip))bucket.add(ip);
        }
        List<List<InetAddress>> sets=new ArrayList<>(2);
        if(!v4.isEmpty())sets.add(v4);
        if(!v6.isEmpty())sets.add(v6);
        return sets;
    }

    static Regional.Area lookup(Context c,Network n) throws IOException,InterruptedException {
        if(n==null||!n.equals(Node.wifi(c)))throw new IOException("Network changed");
        LinkProperties props=c.getSystemService(ConnectivityManager.class).getLinkProperties(n);
        if(props!=null&&props.getHttpProxy()!=null)return new Regional.Area("00","unknown");
        String host=URI.create(AppConfig.service(c)).getHost();
        if(host==null||!Terms.online(c))throw new IOException("Region service disabled");
        List<List<InetAddress>> families=families(n.getAllByName(host));
        if(families.isEmpty())throw new UnknownHostException(host);
        CompletionService<Regional.Area> answers=new ExecutorCompletionService<>(LOOKUPS);
        List<Future<Regional.Area>> requests=new ArrayList<>();
        try{
            for(List<InetAddress> addresses:families)
                requests.add(answers.submit(()->request(c,n,addresses)));
            long deadline=SystemClock.elapsedRealtime()+5000L;
            Regional.Area first=null;
            for(int i=0;i<requests.size();i++){
                long left=deadline-SystemClock.elapsedRealtime();
                if(specific(first))left=Math.min(left,1600L);
                Future<Regional.Area> future=answers.poll(Math.max(1,left),TimeUnit.MILLISECONDS);
                if(future==null)break;
                if(!n.equals(Node.wifi(c)))throw new IOException("Network changed");
                try{
                    Regional.Area result=future.get();
                    if(first==null)first=result;
                    else return decide(first,result,recent(n));
                }catch(ExecutionException ignored){}
            }
            if(first==null)throw new IOException("No usable reply");
            return first;
        }finally{for(Future<?> f:requests)if(!f.isDone())f.cancel(true);}
    }
    static OkHttpClient client(String expectedHost,javax.net.SocketFactory sockets,List<InetAddress> addresses){
        // Do not share sockets between address families or different Android networks.
        // Keep the real server name for TLS, certificate checks and SNI.
        return new OkHttpClient.Builder().socketFactory(sockets)
            .dns(host->{if(!expectedHost.equals(host))throw new UnknownHostException();return addresses;})
            .connectionPool(new ConnectionPool(0,1,TimeUnit.SECONDS))
            // Retry another address of this same family inside the call timeout.
            // The destination, TLS hostname and read-only request never change.
            .followRedirects(false).followSslRedirects(false).retryOnConnectionFailure(true)
            .connectTimeout(3000,TimeUnit.MILLISECONDS).readTimeout(3000,TimeUnit.MILLISECONDS)
            .callTimeout(4500,TimeUnit.MILLISECONDS).build();
    }
    private static Regional.Area request(Context c,Network n,List<InetAddress> addresses) throws Exception{
        if(!n.equals(Node.wifi(c)))throw new IOException("Network changed");
        Request request=new Request.Builder().url(AppConfig.service(c)+"/v1/region")
            .header("User-Agent",Lists.clientName(c)).header("Cache-Control","no-store").build();
        try(Response response=client(request.url().host(),n.getSocketFactory(),addresses).newCall(request).execute()){
            if(response.code()!=200||response.body()==null)throw new IOException("No region");
            try(InputStream in=response.body().byteStream(); ByteArrayOutputStream body=new ByteArrayOutputStream()){
                byte[] block=new byte[256];
                for(int read;(read=in.read(block))!=-1;){
                    if(body.size()+read>2048)throw new IOException("Invalid region");
                    body.write(block,0,read);
                }
                return parse(body.toByteArray());
            }
        }
    }
    static Regional.Area parse(byte[] bytes) throws Exception{
        JSONObject value=new JSONObject(new String(bytes,StandardCharsets.UTF_8));
        return new Regional.Area(value.optString("region"),value.optString("carrier"));
    }
}
