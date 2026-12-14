package app.kankantv.player;

import android.app.AlertDialog;
import android.content.DialogInterface;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.os.Looper;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.ImageView;
import android.widget.ScrollView;
import android.widget.TextView;
import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.net.InetAddress;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.TimeUnit;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.GraphicsMode;
import static org.robolectric.Shadows.shadowOf;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=27)
public class TvPairingTest {
    private static final String HOST = "192.168.8.20:42001";
    private static final String BASE = "Host: " + HOST + "\r\nOrigin: http://" + HOST + "\r\nX-Session: example\r\n";

    private static TvPairing.Request parse(String method, String headers) throws IOException {
        String data = method + " HTTP/1.1\r\n" + headers + "\r\n";
        return TvPairing.Request.parse(new ByteArrayInputStream(data.getBytes(StandardCharsets.US_ASCII)), HOST);
    }

    @Test public void eitherPairingCodeWorksOnceAndAccessExpires() {
        for (boolean scan : new boolean[]{true,false}) {
            TvPairing.Gate gate = new TvPairing.Gate(10);
            assertTrue(gate.pin.matches("[0-9]{6}"));
            assertFalse(gate.accepts(null, 11));
            String key = gate.exchange(scan ? gate.qr : gate.pin, 12);
            assertNotNull(key);
            assertNull(gate.exchange(scan ? gate.pin : gate.qr, 13));
            assertTrue(gate.accepts(key, gate.expires - 1));
            assertFalse(gate.accepts(key, gate.expires));
            assertFalse(gate.accepts(gate.qr, 13));
            assertFalse(gate.accepts(gate.pin, 13));
            assertFalse(new TvPairing.Gate(20).accepts(key, 21));
        }
    }

    @Test public void pairingStopsAfterFiveMistakesOrTimeout() {
        TvPairing.Gate gate = new TvPairing.Gate(0);
        for (int i=0;i<5;i++) assertNull(gate.exchange("wrong", i));
        assertTrue(gate.locked());
        assertNull(gate.exchange(gate.qr, 7));
        TvPairing.Gate later = new TvPairing.Gate(8);
        assertNull(later.exchange(later.pin, later.expires));
    }

    @Test public void privateSubnetOnly() throws Exception {
        InetAddress local = InetAddress.getByAddress(new byte[]{10, 12, 9, 1});
        InetAddress neighbor = InetAddress.getByAddress(new byte[]{10, 12, 9, 7});
        InetAddress remote = InetAddress.getByAddress(new byte[]{10, 12, 8, 1});
        InetAddress publicIp = InetAddress.getByAddress(new byte[]{8, 8, 8, 8});
        assertTrue(TvPairing.sameLan(local, 24, neighbor));
        assertTrue(TvPairing.sameLan(local, 23, remote));
        assertFalse(TvPairing.sameLan(local, 24, remote));
        assertFalse(TvPairing.sameLan(local, 0, neighbor));
        assertFalse(TvPairing.sameLan(publicIp, 24, publicIp));
        assertFalse(TvPairing.sameLan(local, 24, InetAddress.getByAddress(new byte[16])));
    }

    @Test public void acceptOnlyLocalPageAndNamedActions() throws Exception {
        assertEquals("/", parse("GET /", "Host: "+HOST+"\r\n").path);
        TvPairing.Request action = parse("POST /select", BASE+"X-Index: 32\r\n");
        assertEquals(32, action.index);
        assertEquals("example", action.ticket);
        assertThrows(IOException.class, () -> parse("GET /list", BASE));
        assertThrows(IOException.class, () -> parse("POST /select", BASE.replace("http://"+HOST, "http://example.org")));
        assertThrows(IOException.class, () -> parse("POST /other", BASE));
        assertThrows(IOException.class, () -> parse("POST /import", BASE+"Content-Length: 1048577\r\n"));
        assertEquals(1048576, parse("POST /import",BASE+"Content-Length: 1048576\r\n").size);
        assertThrows(IOException.class, () -> parse("POST /pair", BASE+"Transfer-Encoding: chunked\r\n"));
    }

    @Test public void labelsNeverEchoStreamUrls() {
        assertEquals("未命名", TvPairing.label("电视 https://example.invalid/channel"));
        assertEquals("综艺", TvPairing.label("综艺"));
        assertFalse(TvPairing.PAGE.contains("http://"));
        assertFalse(TvPairing.PAGE.contains("https://"));
        assertFalse(TvPairing.PAGE.contains("innerHTML"));
    }

    @Test public void personalRoutesUseTheExistingPairedPostBoundary() throws Exception {
        for(String action:new String[]{"/link","/subscription"}){
            String post="POST "+action;
            TvPairing.Request ok=parse(post,BASE+"Content-Length: 8192\r\n");
            assertTrue(ok.isPersonal());assertEquals(action,ok.path);
            assertThrows(IOException.class,()->parse("GET "+action,BASE));
            assertThrows(IOException.class,()->parse(post,BASE));
            assertThrows(IOException.class,()->parse(post,BASE+"Content-Length: 8193\r\n"));
            assertThrows(IOException.class,()->parse(post,BASE.replace("X-Session: example\r\n","")+"Content-Length: 28\r\n"));
            assertThrows(IOException.class,()->parse(post,BASE.replace("http://"+HOST,"http://example.org")+"Content-Length: 28\r\n"));
            assertThrows(IOException.class,()->parse(post+"?name=News",BASE+"Content-Length: 28\r\n"));
        }
        assertFalse(parse("POST /import",BASE+"Content-Length: 32\r\n").isPersonal());
    }

    private static TvPairing.PersonalLink link(String body)throws IOException{
        byte[] bytes=body.getBytes(StandardCharsets.UTF_8);
        return TvPairing.PersonalLink.read(new ByteArrayInputStream(bytes),bytes.length);
    }

    @Test public void personalBodyPreservesUtf8AndQueryWithoutFetching() throws Exception {
        String url="https://example.org/list.m3u?item=1+2&v=%2F";
        TvPairing.PersonalLink item=link(" 我的频道 \n"+url);
        assertEquals("我的频道",item.name);
        assertEquals(url,item.url);
        String prefix="http://example.org/";
        String name=new String(new char[60]).replace('\0','台');
        String maximum=prefix+new String(new char[2048-prefix.length()]).replace('\0','x');
        assertEquals(maximum,link(name+"\n"+maximum).url);
        assertThrows(IOException.class,()->link(name+"台\n"+maximum));
        assertThrows(IOException.class,()->link(name+"\n"+maximum+"x"));
    }

    @Test public void personalLinksRejectMalformedNamesAndNonPublicUrls() {
        for(String body:new String[]{"","\nhttps://example.org","示例\n","频道\r\nhttps://example.org",
                "频道\nhttps://example.org\n第二条","https://example.org\nhttps://example.org",
                "A\u202eB\nhttps://example.org","A\nfile:///local","A\njavascript:empty",
                "A\nhttp://127.0.0.1/live","A\nhttp://192.168.1.1/live","A\nhttps://home.local/test",
                "A\nhttps://person@example.org/live","A\nrtsp://example.org/live"}){
            assertThrows(IOException.class,()->link(body));
        }
        byte[] bad={(byte)0xff,10,1};
        assertThrows(IOException.class,()->TvPairing.PersonalLink.read(new ByteArrayInputStream(bad),3));
        assertThrows(IOException.class,()->TvPairing.PersonalLink.read(new ByteArrayInputStream(bad),4));
        assertThrows(IOException.class,()->TvPairing.PersonalLink.read(new ByteArrayInputStream(bad),8193));
    }

    @Test public void emptyTelevisionListCanStillReceiveBothKindsOfLinks(){
        String page=TvPairing.page(org.robolectric.RuntimeEnvironment.getApplication());
        assertTrue(page.contains("发送直播链接"));
        assertTrue(page.contains("发送 M3U 订阅"));
        assertTrue(page.contains("电视确认"));
        assertTrue(page.contains("HTTP 明文"));
        assertTrue(page.contains("密钥"));
        assertTrue(page.contains("$('links').open=!data.length"));
        assertFalse(page.contains("localStorage"));
        assertFalse(page.contains("sessionStorage"));
    }

    @Test public void browserControllerUsesThePlayerNameAndLabels() {
        String page=TvPairing.page(org.robolectric.RuntimeEnvironment.getApplication());
        assertTrue(page.contains("<title>看看TV · 手机遥控</title>"));
        assertTrue(page.contains("<h1>看看TV · 手机遥控</h1>"));
        assertTrue(page.contains("结束遥控"));
        assertTrue(page.contains("仅看收藏"));
        assertTrue(page.contains("5 分钟"));
        assertTrue(page.contains("label for=\"pin\""));
        assertTrue(page.contains("aria-label=\"搜索频道或分组\""));
        assertTrue(page.contains("min-height:48px"));
    }

    private static View find(View v,String name){
        if(name.equals(v.getContentDescription())
                || v instanceof TextView && name.contentEquals(((TextView)v).getText()))return v;
        if(v instanceof ViewGroup){
            ViewGroup group=(ViewGroup)v;
            for(int i=0;i<group.getChildCount();i++){
                View match=find(group.getChildAt(i),name);
                if(match!=null)return match;
            }
        }
        return null;
    }

    private static void pairingPreview(boolean easy)throws Exception{
        // Only render a sample card. No network service or live pairing is started.
        try(ActivityController<LiveActivityTest.Harness> controller=
                Robolectric.buildActivity(LiveActivityTest.Harness.class).setup()){
            LiveActivityTest.Harness a=controller.get();
            a.simple=easy;
            assertTrue(a.tv);
            String address="192.0.2.1:42001";
            int[] actions={0,0};
            AlertDialog dialog=TvPairing.showPairing(a,TvPairing.qrCode("Kankan TV offline display fixture"),
                    address,"012345",(d,w)->actions[0]++,d->actions[1]++);
            try{
                shadowOf(Looper.getMainLooper()).idleFor(100,TimeUnit.MILLISECONDS);
                View root=dialog.getWindow().getDecorView();
                int width=Math.min(672,a.getResources().getConfiguration().screenWidthDp);
                int height=a.getResources().getConfiguration().screenHeightDp;
                root.measure(View.MeasureSpec.makeMeasureSpec(width,View.MeasureSpec.EXACTLY),
                        View.MeasureSpec.makeMeasureSpec(height,View.MeasureSpec.AT_MOST));
                root.layout(0,0,width,root.getMeasuredHeight());
                assertNotNull(find(root,"手机遥控"));
                assertNotNull(find(root,"http://"+address));
                TextView code=(TextView)find(root,"012345");
                assertNotNull(code);
                assertEquals(1,code.getLineCount());
                assertTrue(code.getTextSize()>=(easy?34:30));
                ImageView qr=(ImageView)find(root,"手机遥控配对二维码");
                assertNotNull(qr);
                assertEquals(qr.getWidth(),qr.getHeight());
                assertTrue(qr.getWidth()>=144);
                assertTrue(qr.getPaddingLeft()>0);
                assertNotNull(qr.getBackground());
                View ancestor=qr;
                while(ancestor!=null && !(ancestor instanceof ScrollView))
                    ancestor=ancestor.getParent() instanceof View?(View)ancestor.getParent():null;
                assertNotNull(ancestor);
                Button end=dialog.getButton(DialogInterface.BUTTON_NEGATIVE);
                assertEquals("结束遥控",end.getText().toString());
                assertTrue(end.requestFocusFromTouch());
                int[] xy=new int[2];
                end.getLocationInWindow(xy);
                assertTrue(xy[1]>=0 && xy[1]+end.getHeight()<=height);
                Bitmap frame=Bitmap.createBitmap(width,root.getHeight(),Bitmap.Config.ARGB_8888);
                File png=new File(System.getProperty("java.io.tmpdir"),easy?"tv-pairing-large.png":"tv-pairing.png");
                try(FileOutputStream out=new FileOutputStream(png)){
                    root.draw(new Canvas(frame));
                    assertTrue(frame.compress(Bitmap.CompressFormat.PNG,100,out));
                }finally{frame.recycle();}
                if(easy)dialog.cancel();
                else for(int action:new int[]{KeyEvent.ACTION_DOWN,KeyEvent.ACTION_UP})
                    end.dispatchKeyEvent(new KeyEvent(action,KeyEvent.KEYCODE_DPAD_CENTER));
                shadowOf(Looper.getMainLooper()).idleFor(100,TimeUnit.MILLISECONDS);
                assertArrayEquals(easy?new int[]{0,1}:new int[]{1,0},actions);
                assertFalse(dialog.isShowing());
            }finally{dialog.dismiss();}
        }
    }

    @Test @Config(sdk=30,qualifiers="zh-rCN-w960dp-h540dp-land-television-mdpi")
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    public void remoteCanDismissTheOfflinePairingCard()throws Exception{
        pairingPreview(false);
    }

    @Test @Config(sdk=35,qualifiers="zh-rCN-w640dp-h360dp-land-television-mdpi")
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    public void shorterTelevisionKeepsTheLargeCodeAndCancelVisible()throws Exception{
        pairingPreview(true);
    }
}
