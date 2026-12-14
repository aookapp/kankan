package app.kankantv.player;

import android.content.Context;
import android.net.Network;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.InetAddress;
import java.net.URI;
import java.net.UnknownHostException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;
import java.util.zip.GZIPInputStream;
import javax.net.SocketFactory;
import okhttp3.Call;
import okhttp3.ConnectionPool;
import okhttp3.HttpUrl;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;
import okhttp3.ResponseBody;

/** Downloads only the playlist the viewer requested. Never follow links inside it. */
final class SubscriptionReader {
    private static final int LIMIT=1024*1024, REDIRECTS=3;
    private static final Pattern HLS=Pattern.compile("(?im)^[ \\t]*#EXT-X-");
    private static final Pattern ENTRY=Pattern.compile("(?im)^[ \\t]*#EXTINF:");
    private SubscriptionReader(){}

    /** Only messages created here may be displayed verbatim by the editor. */
    static final class Error extends IOException {
        private Error(String message){super(message);}
    }

    interface Current { boolean valid(); }
    interface Lookup { InetAddress[] resolve(String host) throws UnknownHostException; }

    static byte[] read(Context c,Network n,String url) throws IOException {
        try{
            Current current=()->n!=null && !Thread.currentThread().isInterrupted() &&
                    Terms.ready(c) && n.equals(Node.viewNetwork(c));
            if(!current.valid() || !Catalog.isPublicUrl(url))throw new IOException();
            OkHttpClient client=publicClient(n,current);
            return download(client,url,Lists.clientName(c),current);
        }catch(Error reason){
            throw new Error(reason.getMessage());
        }catch(IOException|RuntimeException ignored){
            // OS and HTTP exceptions may contain the private subscription address.
            throw new IOException("无法读取订阅，请检查网络和 M3U 地址");
        }
    }

    static OkHttpClient publicClient(Network network,Current current){
        return guardTarget(client(network.getSocketFactory(),network::getAllByName,current));
    }

    // With an HTTP proxy, OkHttp may resolve only the proxy. Validate the original
    // destination before each request, including each manually followed redirect.
    static OkHttpClient guardTarget(OkHttpClient client){
        return client.newBuilder().addInterceptor(chain->{
            Request request=chain.request();
            if(!Catalog.isPublicUrl(request.url().toString()))throw new IOException("Unsupported URL");
            client.dns().lookup(request.url().host());
            return chain.proceed(request);
        }).build();
    }

    static OkHttpClient client(SocketFactory sockets,Lookup lookup,Current current){
        return new OkHttpClient.Builder().socketFactory(sockets)
                .dns(host->{
                    if(!current.valid())throw new UnknownHostException();
                    InetAddress[] addresses=lookup.resolve(host);
                    if(addresses==null || addresses.length==0 || !current.valid())throw new UnknownHostException();
                    for(InetAddress address:addresses){
                        if(!Catalog.isPublicAddress(address))throw new UnknownHostException();
                    }
                    return Arrays.asList(addresses);
                })
                .connectionPool(new ConnectionPool(0,1,TimeUnit.SECONDS))
                .followRedirects(false).followSslRedirects(false).retryOnConnectionFailure(false)
                .connectTimeout(4,TimeUnit.SECONDS).readTimeout(5,TimeUnit.SECONDS)
                .callTimeout(8,TimeUnit.SECONDS).build();
    }

    static byte[] download(OkHttpClient client,String url,String agent,Current current) throws IOException {
        if(!Catalog.isPublicUrl(url))throw new IOException();
        HttpUrl target=HttpUrl.get(url);
        long end=System.nanoTime()+TimeUnit.SECONDS.toNanos(12);
        for(int hops=0;;hops++){
            if(!current.valid() || !Catalog.isPublicUrl(target.toString()) || System.nanoTime()-end>=0)
                throw new IOException();
            Request request=new Request.Builder().url(target).header("User-Agent",agent)
                    .header("Accept-Encoding","gzip").header("Cache-Control","no-store").build();
            Call call=client.newCall(request);
            call.timeout().deadlineNanoTime(end);
            try(Response response=call.execute()){
                if(!current.valid())throw new IOException();
                switch(response.code()){
                    case 301:case 302:case 303:case 307:case 308:
                        if(hops>=REDIRECTS)throw new IOException();
                        target=redirect(target,response.header("Location"));
                        break;
                    case 200:
                        return playlist(response,current);
                    default:
                        throw new IOException();
                }
            }
        }
    }

    private static HttpUrl redirect(HttpUrl from,String location) throws IOException {
        if(location==null || location.isEmpty() || location.length()>8192)throw new IOException();
        try{
            // Reject even empty user-info before HttpUrl canonicalizes it away.
            URI uri=URI.create(location);
            if(uri.getRawUserInfo()!=null || uri.getRawFragment()!=null)throw new IOException();
            HttpUrl next=from.resolve(location);
            if(next==null || (from.isHttps() && !next.isHttps()) || !Catalog.isPublicUrl(next.toString()))
                throw new IOException();
            return next;
        }catch(IllegalArgumentException ignored){throw new IOException();}
    }

    private static byte[] playlist(Response response,Current current) throws IOException {
        ResponseBody body=response.body();
        String encoding=response.header("Content-Encoding","identity");
        boolean gzip="gzip".equalsIgnoreCase(encoding);
        if(body==null || (!gzip && !"identity".equalsIgnoreCase(encoding)))throw new IOException();
        if(!gzip && body.contentLength()>LIMIT)throw new Error("订阅过大，请使用不超过 1 MB 的 M3U 文件");
        ByteArrayOutputStream bytes=new ByteArrayOutputStream();
        try(InputStream in=gzip?new GZIPInputStream(body.byteStream()):body.byteStream()){
            byte[] block=new byte[8192];
            for(int count;(count=in.read(block))!=-1;){
                if(bytes.size()+count>LIMIT)throw new Error("订阅过大，请使用不超过 1 MB 的 M3U 文件");
                if(!current.valid())throw new IOException();
                bytes.write(block,0,count);
            }
        }
        byte[] data=bytes.toByteArray();
        String text=StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(data)).toString().trim();
        if(text.startsWith("\uFEFF"))text=text.substring(1).trim();
        if(!current.valid())throw new IOException();
        if(HLS.matcher(text).find())throw new Error("这是 HLS 播放地址，请选择单条直播");
        if(text.length()<8 || !text.regionMatches(true,0,"#EXTM3U",0,7) ||
                !Character.isWhitespace(text.charAt(7)) || !ENTRY.matcher(text).find())
            throw new Error("未找到有效的 M3U 订阅");
        return data;
    }
}
