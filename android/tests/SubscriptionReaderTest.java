package app.kankantv.player;

import android.content.Context;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.InetAddress;
import java.net.ProxySelector;
import java.net.Socket;
import java.net.UnknownHostException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.zip.GZIPOutputStream;
import javax.net.SocketFactory;
import okhttp3.OkHttpClient;
import okhttp3.Protocol;
import okhttp3.Request;
import okhttp3.Response;
import okhttp3.ResponseBody;
import okio.Buffer;
import okio.ForwardingSource;
import okio.Okio;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.ShadowNetwork;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk={23,27,35},manifest=Config.NONE)
public class SubscriptionReaderTest {
    private static final String URL="https://example.org/a/list.m3u?token=private";
    private static final String UA="KankanLive/fixture";
    private static final byte[] LIST=("\uFEFF#EXTM3U\r\n#EXTINF:-1,示例\r\n"+
            "https://example.org/stream.m3u8\r\n").getBytes(StandardCharsets.UTF_8);
    private static final SocketFactory OFFLINE=new SocketFactory(){
        @Override public Socket createSocket(){throw new AssertionError("Network forbidden");}
        @Override public Socket createSocket(String h,int p){return createSocket();}
        @Override public Socket createSocket(String h,int p,InetAddress a,int n){return createSocket();}
        @Override public Socket createSocket(InetAddress h,int p){return createSocket();}
        @Override public Socket createSocket(InetAddress h,int p,InetAddress a,int n){return createSocket();}
    };

    private static final class Fixture {
        boolean active=true;
        int closed;
        final List<Request> sent=new ArrayList<>();
        String[] locations={};
        byte[] data=LIST;
        int status=200;
        boolean compressed,disconnect;
        byte[] run(String url) throws IOException {
            OkHttpClient client=SubscriptionReader.client(OFFLINE,
                    host->{throw new AssertionError("No DNS");},()->active).newBuilder()
                    .addInterceptor(chain->{
                        Request request=chain.request();
                        int position=sent.size();
                        sent.add(request);
                        Response.Builder response=new Response.Builder().request(request).message("fixture")
                                .protocol(Protocol.HTTP_1_1).code(status);
                        if(position<locations.length)response.code(302).header("Location",locations[position]);
                        if(compressed)response.header("Content-Encoding","gzip");
                        if(disconnect)active=false;
                        Buffer buffer=new Buffer().write(data);
                        ForwardingSource source=new ForwardingSource(buffer){
                            @Override public void close()throws IOException{closed++;super.close();}
                        };
                        return response.body(ResponseBody.create(Okio.buffer(source),null,-1)).build();
                    }).build();
            return SubscriptionReader.download(client,url,UA,()->active);
        }
    }

    @Test public void noConsentOrNoNetworkCannotReadOrDiscloseTheUrl(){
        Context app=RuntimeEnvironment.getApplication();
        Node.prefs(app).edit().remove(Terms.REVIEW).commit();
        IOException denied=assertThrows(IOException.class,()->SubscriptionReader.read(app,ShadowNetwork.newInstance(12),URL));
        assertNull(denied.getCause());
        assertFalse(denied.getMessage().contains("private"));
        assertThrows(IOException.class,()->SubscriptionReader.read(app,null,URL));
    }

    @Test public void resolverRequiresAllAddressesOnTheOriginalNetwork() throws Exception{
        InetAddress publicIp=InetAddress.getByAddress(new byte[]{1,2,3,4});
        InetAddress local=InetAddress.getByAddress(new byte[]{10,0,0,2});
        boolean[] active={true};
        OkHttpClient client=SubscriptionReader.client(OFFLINE,host->{
            if("mixed".equals(host))return new InetAddress[]{publicIp,local};
            if("empty".equals(host))return new InetAddress[0];
            if("changed".equals(host))active[0]=false;
            return new InetAddress[]{publicIp};
        },()->active[0]);
        assertSame(OFFLINE,client.socketFactory());
        assertNull(client.proxy());
        assertSame(ProxySelector.getDefault(),client.proxySelector());
        assertFalse(client.followRedirects());
        assertFalse(client.followSslRedirects());
        assertFalse(client.retryOnConnectionFailure());
        assertEquals(Arrays.asList(publicIp),client.dns().lookup("public"));
        for(String host:new String[]{"mixed","empty","changed","public"})
            assertThrows(UnknownHostException.class,()->client.dns().lookup(host));
    }

    @Test public void checksTargetDnsBeforeAnyProxyRequestAndOnEachRedirect() throws Exception {
        List<String> requests=new ArrayList<>();
        OkHttpClient guarded=SubscriptionReader.guardTarget(SubscriptionReader.client(OFFLINE,host->
            new InetAddress[]{InetAddress.getByAddress(host.equals("example.org")?
                new byte[]{1,2,3,4}:new byte[]{10,0,0,1})},()->true)).newBuilder()
            .addInterceptor(chain->{
                requests.add(chain.request().url().host());
                return new Response.Builder().protocol(Protocol.HTTP_1_1).request(chain.request()).message("test")
                    .code(302).header("Location","https://other.example.org/next")
                    .body(ResponseBody.create(new Buffer(),null,0)).build();
            }).build();
        assertThrows(UnknownHostException.class,()->SubscriptionReader.download(guarded,URL,UA,()->true));
        assertEquals(Arrays.asList("example.org"),requests);
    }

    @Test public void permitsThreeSafeRedirectsAndClosesEveryResponse() throws Exception{
        Fixture f=new Fixture();
        f.locations=new String[]{"../other","https://cdn.example.org/next","/final.m3u"};
        assertArrayEquals(LIST,f.run(URL));
        assertEquals(4,f.sent.size());
        assertEquals(4,f.closed);
        for(Request r:f.sent){
            assertEquals(UA,r.header("User-Agent"));
            assertNull(r.header("Authorization"));
            assertNull(r.header("Cookie"));
            assertNull(r.header("Referer"));
        }
        assertEquals("https://cdn.example.org/final.m3u",f.sent.get(3).url().toString());
        Fixture loop=new Fixture();
        loop.locations=new String[]{"/one","/two","/three","/four"};
        assertThrows(IOException.class,()->loop.run(URL));
        assertEquals(4,loop.sent.size());
        assertEquals(4,loop.closed);
    }

    @Test public void rejectsUnsafeInitialAndRedirectTargetsBeforeTheNextRequest(){
        for(String bad:new String[]{"https://user:pass@example.org/list","https://@example.org/list",
                "https://127.0.0.1/a","https://10.0.0.1/a","https://[::1]/a","https://host.lan/a",
                "https://example.org/a#private","file:///tmp/list.m3u"}){
            Fixture f=new Fixture();
            assertThrows(IOException.class,()->f.run(bad));
            assertEquals(0,f.sent.size());
            f.locations=new String[]{bad};
            assertThrows(IOException.class,()->f.run(URL));
            assertEquals(1,f.sent.size());
            assertEquals(1,f.closed);
        }
        Fixture downgrade=new Fixture();
        downgrade.locations=new String[]{"http://example.org/list"};
        assertThrows(IOException.class,()->downgrade.run(URL));
        assertEquals(1,downgrade.sent.size());
    }

    @Test public void refusesPartialResponsesNetworkSwitchesHlsAndHtml(){
        for(int code:new int[]{204,206,301,304,401,404,500}){
            Fixture f=new Fixture();f.status=code;
            assertThrows(IOException.class,()->f.run(URL));
            assertEquals(1,f.closed);
        }
        Fixture f=new Fixture();f.disconnect=true;
        assertThrows(IOException.class,()->f.run(URL));
        assertEquals(1,f.closed);
        for(String text:new String[]{"","#EXTM3U\n","<html>error</html>",
                "#EXTM3U\n#EXT-X-STREAM-INF:BANDWIDTH=123456\nsub.m3u8",
                "#EXTM3U\n #ext-x-targetduration:10\n#EXTINF:10,Frame\nhttps://example.org/1.ts"}){
            Fixture bad=new Fixture();bad.data=text.getBytes(StandardCharsets.UTF_8);
            SubscriptionReader.Error error=assertThrows(SubscriptionReader.Error.class,()->bad.run(URL));
            assertFalse(error.getMessage().contains("private"));
            assertNull(error.getCause());
            if(text.contains("EXT-X-") || text.contains("ext-x-"))assertTrue(error.getMessage().contains("单条直播"));
            assertEquals(1,bad.closed);
        }
    }

    private static byte[] gzip(byte[] data)throws IOException{
        ByteArrayOutputStream out=new ByteArrayOutputStream();
        try(GZIPOutputStream gzip=new GZIPOutputStream(out)){gzip.write(data);}
        return out.toByteArray();
    }
    @Test public void sizeLimitCountsDecodedBytesWithOrWithoutContentLength()throws Exception{
        byte[] exact=Arrays.copyOf(LIST,1024*1024);
        Arrays.fill(exact,LIST.length,exact.length,(byte)' ');
        for(boolean compressed:new boolean[]{false,true}){
            Fixture f=new Fixture();f.compressed=compressed;
            f.data=compressed?gzip(exact):exact;
            assertArrayEquals(exact,f.run(URL));
            byte[] large=Arrays.copyOf(exact,exact.length+1);
            f.data=compressed?gzip(large):large;
            SubscriptionReader.Error error=assertThrows(SubscriptionReader.Error.class,()->f.run(URL));
            assertTrue(error.getMessage().contains("1 MB"));
            assertEquals(2,f.closed);
        }
    }
}
