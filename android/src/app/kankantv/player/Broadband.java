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
import okhttp3.Call;
import okhttp3.ConnectionPool;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;
import org.json.JSONObject;

/** The same HTTPS service sees each egress. No GPS, SSID, SIM, IP echo or external geocoder. */
final class Broadband {
    static final long TOTAL_MS=3500L;
    private static final long GRACE_NS=TimeUnit.MILLISECONDS.toNanos(300);
    // Pre-29 Network.getAllByName can outlive a cancelled Future. Direct handoff
    // leaves room for a new lookup without growing a backlog on an old phone.
    private static final ExecutorService DNS=workers("KankanRegionDns");
    private static final ExecutorService LOOKUPS=workers("KankanEgress");
    private static ExecutorService workers(String name){
        return new ThreadPoolExecutor(0,4,15,TimeUnit.SECONDS,new SynchronousQueue<>(),task->{
            Thread thread=new Thread(task,name);thread.setDaemon(true);return thread;
        });
    }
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

    private static boolean allowed(Context c,Network n) throws IOException {
        if(Thread.currentThread().isInterrupted()||n==null||!n.equals(Node.wifi(c))||!Terms.online(c))
            throw new IOException("Network changed or region disabled");
        LinkProperties props=c.getSystemService(ConnectivityManager.class).getLinkProperties(n);
        return props==null||props.getHttpProxy()==null;
    }

    // Future.cancel interrupts the waiting thread but does not reliably abort
    // synchronous OkHttp socket reads. Track calls within one lookup only.
    private static final class Calls {
        private final List<Call> active=new ArrayList<>(2);
        private boolean stopped;
        synchronized void track(Call call)throws IOException{
            if(stopped)throw new IOException("Lookup cancelled");
            active.add(call);
        }
        synchronized void stop(){
            stopped=true;
            for(Call call:active)call.cancel();
        }
    }
    static Regional.Area lookup(Context c,Network n) throws IOException,InterruptedException {
        long end=System.nanoTime()+TimeUnit.MILLISECONDS.toNanos(TOTAL_MS);
        if(!allowed(c,n))return new Regional.Area("00","unknown");
        String host=URI.create(AppConfig.service(c)).getHost();
        if(host==null)throw new IOException("Region service disabled");
        Calls calls=new Calls();
        try{
            Regional.Area answer=resolve(n,()->n.getAllByName(host),
                addresses->request(c,n,addresses,calls,end),end);
            return allowed(c,n)?answer:new Regional.Area("00","unknown");
        }finally{calls.stop();}
    }
    interface FamilyRequest {Regional.Area read(List<InetAddress> addresses)throws Exception;}

    static long remaining(long nanoseconds,Regional.Area first){
        return Math.max(0,specific(first)?Math.min(nanoseconds,GRACE_NS):nanoseconds);
    }

    static Regional.Area resolve(Network n,Callable<InetAddress[]> dns,FamilyRequest request,long end)
            throws IOException,InterruptedException {
        Future<InetAddress[]> names=null;
        List<Future<Regional.Area>> requests=new ArrayList<>(2);
        try{
            if(Thread.interrupted())throw new InterruptedException();
            if(end-System.nanoTime()<=0)throw new SocketTimeoutException("Region deadline");
            names=DNS.submit(dns);
            List<List<InetAddress>> groups=families(names.get(remaining(end-System.nanoTime(),null),TimeUnit.NANOSECONDS));
            if(groups.isEmpty())throw new UnknownHostException("No public region service address");
            if(end-System.nanoTime()<=0)throw new SocketTimeoutException("Region DNS timeout");
            CompletionService<Regional.Area> answers=new ExecutorCompletionService<>(LOOKUPS);
            for(List<InetAddress> addresses:groups){
                if(Thread.interrupted())throw new InterruptedException();
                requests.add(answers.submit(()->request.read(addresses)));
            }
            Regional.Area first=null;
            for(int i=0;i<requests.size();i++){
                Future<Regional.Area> future=answers.poll(remaining(end-System.nanoTime(),first),TimeUnit.NANOSECONDS);
                if(future==null)break;
                try{
                    Regional.Area result=future.get();
                    if(first==null)first=result;
                    else return decide(first,result,recent(n));
                }catch(ExecutionException ignored){/* The other family may still have an answer. */}
            }
            if(first==null)throw new IOException("No usable reply");
            return first;
        }catch(TimeoutException timeout){
            throw new SocketTimeoutException("Region DNS timeout");
        }catch(ExecutionException failed){
            if(failed.getCause() instanceof IOException)throw (IOException)failed.getCause();
            throw new IOException("Region DNS failed",failed.getCause());
        }catch(RejectedExecutionException busy){
            throw new IOException("Region lookup busy",busy);
        }finally{
            if(names!=null&&!names.isDone())names.cancel(true);
            for(Future<?> f:requests)if(!f.isDone())f.cancel(true);
        }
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
            .callTimeout(TOTAL_MS,TimeUnit.MILLISECONDS).build();
    }
    private static Regional.Area request(Context c,Network n,List<InetAddress> addresses,Calls calls,long end) throws Exception{
        if(!allowed(c,n))return new Regional.Area("00","unknown");
        Request request=new Request.Builder().url(AppConfig.service(c)+"/v1/region")
            .header("User-Agent",Lists.clientName(c)).header("Cache-Control","no-store").build();
        Call call=client(request.url().host(),n.getSocketFactory(),addresses).newCall(request);
        call.timeout().deadlineNanoTime(end);
        calls.track(call);
        if(end-System.nanoTime()<=0||!allowed(c,n))throw new IOException("Region lookup expired");
        try(Response response=call.execute()){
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
