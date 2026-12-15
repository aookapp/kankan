package app.kankantv.player;

import android.app.Dialog;
import android.graphics.*;
import android.os.Looper;
import android.os.SystemClock;
import android.view.*;
import android.widget.*;
import androidx.media3.common.C;
import androidx.media3.common.Format;
import androidx.media3.common.TrackGroup;
import androidx.media3.common.Tracks;
import java.io.*;
import java.util.*;
import java.util.concurrent.TimeUnit;
import java.time.*;
import java.time.format.DateTimeFormatter;
import org.junit.*;
import org.junit.runner.RunWith;
import org.robolectric.*;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.GraphicsMode;
import static org.junit.Assert.*;
import static org.robolectric.Shadows.shadowOf;

/** Draw the actual release resources with a local station fixture. No live traffic. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk={30,35},qualifiers="zh-rCN-w960dp-h540dp-land-television-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
public class VsPanelTest {
    public static class OfflineActivity extends LiveActivity {
        boolean online=true;
        LiveEngine.Listener callback;
        final List<String> captionChanges=new ArrayList<>();
        int tunes,systemBacks;
        @Override void leaveTelevision(){systemBacks++;super.leaveTelevision();}
        @Override void fetchBuiltins(android.net.Network n,Regional.Current current){}
        @Override void fetchDirectory(android.net.Network n, boolean force){}
        final Queue<Runnable> lookups=new ArrayDeque<>();
        Regional.Area areaAnswer=new Regional.Area("41","mobile");
        Runnable beforeAreaReply;
        @Override void regionLookupTask(Runnable task){lookups.add(task);}
        @Override Regional.Area readArea(android.net.Network n){
            Regional.Area result=areaAnswer;
            Runnable action=beforeAreaReply;
            beforeAreaReply=null;
            if(action!=null)action.run();
            return result;
        }
        Queue<Runnable> supplementJobs;
        byte[] supplementReply;
        @Override byte[] readRegionalList(android.net.Network n,String id){
            if("migu".equals(id)&&supplementReply!=null)return supplementReply;
            throw new AssertionError("No live downloads");
        }
        @Override void regionTask(Runnable task){if(supplementJobs!=null)supplementJobs.add(task);}
        @Override boolean autoOpen(){return false;}
        @Override boolean networkAvailable(){return online;}
        @Override LiveSession createEngine(LiveEngine.Listener events){
            callback=events;
            return new LiveSession() {
                public void play(String url){tunes++;events.onSize(1920,1080);events.onPlaying();}
                @Override public void caption(String id){captionChanges.add(id);}
                public void pause(){}
                public void resume(){events.onPlaying();}
                public void release(){}
            };
        }
    }

    ActivityController<OfflineActivity> controller;
    OfflineActivity a;
    ImageView signal;
    int w,h;
    static final DateTimeFormatter STAMP=DateTimeFormatter.ofPattern("yyyyMMddHHmmss xx").withZone(ZoneOffset.ofHours(8));
    @org.junit.After public void restorePackagedConfig(){
        // Robolectric can reuse the same sandbox for another display test.
        org.robolectric.util.ReflectionHelpers.setStaticField(AppConfig.class,"loaded",null);
    }
    void setup(String config) throws Exception { setup(config,false); }
    void setup(String config,boolean reuseFixture) throws Exception { setup(config,reuseFixture,false); }
    private void setup(String config,boolean reuseFixture,boolean autoRegion) throws Exception {
        RuntimeEnvironment.setQualifiers("zh-rCN-"+config+"-mdpi");
        org.robolectric.shadows.ShadowChoreographer.setPaused(true);
        org.robolectric.shadows.ShadowChoreographer.setFrameDelay(Duration.ofMillis(16));
        android.content.Context app=RuntimeEnvironment.getApplication();
        // Each display fixture represents a fresh device. One scenario deliberately
        // switches to a managed catalogue, reserving the mixed-list number range.
        if(!reuseFixture)app.getSharedPreferences(StationNumbers.PREFS,0).edit().clear().commit();
        // Render every optional menu with fake services, without depending on any publisher.
        org.json.JSONObject offline=new org.json.JSONObject()
            .put("subscriptionBase","https://cdn.example.org").put("regionalDirectory",true).put("autoRegion",autoRegion)
            .put("serviceBase","https://node.example.org").put("serviceLocation","测试地区")
            .put("updateBase","https://updates.example.org")
            .put("officialBlocklist",true).put("projectRepository","example/player");
        java.lang.reflect.Constructor<AppConfig> constructor=AppConfig.class.getDeclaredConstructor(org.json.JSONObject.class);
        constructor.setAccessible(true);
        org.robolectric.util.ReflectionHelpers.setStaticField(AppConfig.class,"loaded",constructor.newInstance(offline));
        Terms.choose(app,true,true);
        String index=System.getenv("KANKAN_REGION_INDEX");
        if(reuseFixture)Regional.restoreDirectory(app);
        else Regional.saveDirectory(app,java.nio.file.Files.readAllBytes(java.nio.file.Paths.get(index)));
        Node.prefs(app).edit().putString("region","41").putString("carrier","mobile").putBoolean("located",true).commit();
        StringBuilder data=new StringBuilder("#EXTM3U\n");
        String[] groups={"央视","卫视","新闻","电影","少儿","地方","体育","纪实"};
        String[] programmes={"新闻联播","经济信息联播","山河四季","中国新闻","天下足球","今日影评","国防军事","剧场","纪录片","探索发现","戏曲","法治在线"};
        long now=System.currentTimeMillis();
        StringBuilder xml=new StringBuilder("<tv>");
        for(int i=0;i<19;i++){
            String channel=i<12?"CCTV-"+(i+1):groups[i-11]+"频道";
            xml.append("<channel id=\""+i+"\"><display-name>"+channel+"</display-name></channel>");
            for(int n=0;n<(i==2?12:1);n++){
                Instant start=Instant.ofEpochMilli(now+(n*35L-14)*60000L);
                xml.append("<programme channel=\""+i+"\" start=\""+STAMP.format(start)+"\" stop=\""+
                    STAMP.format(start.plusSeconds(2100))+"\"><title>"+programmes[(i+n)%12]+"</title></programme>");
            }
            for(int k=0;k<(i==2?3:1);k++){
                data.append("#EXTINF:-1 group-title=\""+groups[Math.max(0,i-11)]+"\","+channel+"\nhttps://example.org/"+i+"/"+k+"\n");
            }
        }
        byte[] playlist=data.toString().getBytes("UTF-8");
        if(reuseFixture){
            // Old Android uses File.renameTo, which cannot overwrite on a
            // Windows host. Verify a warm launch with the original disk data.
            assertArrayEquals(playlist,Lists.bytes(app,"cn"));
            assertArrayEquals(playlist,Lists.bytes(app,Lists.localId(app)));
        }else{
            Lists.save(app,"cn",playlist,false);
            Node.save(app,playlist,true);
        }
        androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().setInTouchMode(!Node.tv(app));
        signal=null;
        controller=Robolectric.buildActivity(OfflineActivity.class).setup();
        a=controller.get();
        w=a.getResources().getDisplayMetrics().widthPixels;
        h=a.getResources().getDisplayMetrics().heightPixels;
        assertEquals(19,a.shown.size());
        a.guide=GuideNow.parse(xml.append("</tv>").toString().getBytes("UTF-8"),now);
        layout(a.player);
        a.choose(a.shown.get(2));
        assertTrue(a.rendering);
        assertTrue(Lists.clientName(a).matches("KankanLive/[0-9]+[.][0-9]+[.][0-9]+"));
        String fixture=System.getenv("KANKAN_UI_FRAME");
        if(fixture!=null&&!fixture.isEmpty()){
            byte[] bytes=java.nio.file.Files.readAllBytes(java.nio.file.Paths.get(fixture));
            Bitmap bitmap=BitmapFactory.decodeByteArray(bytes,0,bytes.length);
            assertNotNull(bitmap);
            if(!a.wide) a.player.backdrop.apply(Bitmap.createScaledBitmap(bitmap,3,3,true));
            // The offline source reports 1920x1080. Crop the test frame to the same
            // ratio once, then use the real surface bounds (including negative offsets).
            int fw=Math.min(bitmap.getWidth(),bitmap.getHeight()*16/9);
            int fh=Math.min(bitmap.getHeight(),fw*9/16);
            signal=new ImageView(a);
            signal.setScaleType(ImageView.ScaleType.FIT_XY);
            signal.setImageBitmap(Bitmap.createBitmap(bitmap,(bitmap.getWidth()-fw)/2,
                (bitmap.getHeight()-fh)/2,fw,fh));
            a.player.stage.addView(signal,1,new FrameLayout.LayoutParams(1,1,Gravity.CENTER));
        }
        settle();
    }
    void teardown(){
        if(controller!=null)controller.pause().stop().destroy();
        controller=null;waitMs(100);
        Node.watching=false;
    }
    static void waitMs(int ms){shadowOf(Looper.getMainLooper()).idleFor(ms,TimeUnit.MILLISECONDS);}
    void layout(View v){
        v.measure(View.MeasureSpec.makeMeasureSpec(w,View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(h,View.MeasureSpec.EXACTLY));
        v.layout(0,0,w,h);
        if(v==a.player && signal!=null){
            SurfaceView surface=a.player.surface;
            signal.measure(View.MeasureSpec.makeMeasureSpec(surface.getWidth(),View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(surface.getHeight(),View.MeasureSpec.EXACTLY));
            signal.layout(surface.getLeft(),surface.getTop(),surface.getRight(),surface.getBottom());
        }
    }
    View panel(){
        return a.chooser!=null&&a.chooser.isShowing()?a.chooser.findViewById(android.R.id.content):null;
    }
    void settle(){
        for(int i=0;i<5;i++){
            for(int f=0;f<6;f++)waitMs(16);
            layout(a.player);
            if(panel()!=null){
                View view=panel();
                layout(view);
                // A real input sequence draws between key presses; Compose's
                // subcompositions commit focus and text layout during these frames.
                Bitmap frame=Bitmap.createBitmap(w,h,Bitmap.Config.ARGB_8888);
                view.draw(new Canvas(frame));
                frame.recycle();
            }

        }
    }
    Route current(){
        return ((VsPanel.Sheet)a.chooser).getState().getCurrent();
    }
    void screen(Page expected){
        assertNotNull(panel());
        assertEquals(expected,current().getPage());
    }
    void press(int key){
        for(int action:new int[]{KeyEvent.ACTION_DOWN,KeyEvent.ACTION_UP}){
            KeyEvent event=new KeyEvent(action,key);
            if(a.chooser==null)a.dispatchKeyEvent(event);else a.chooser.dispatchKeyEvent(event);
        }
        settle();
    }
    void cancelKey(int key){
        Dialog host=a.chooser;
        KeyEvent down=new KeyEvent(KeyEvent.ACTION_DOWN,key);
        KeyEvent up=KeyEvent.changeFlags(new KeyEvent(KeyEvent.ACTION_UP,key),KeyEvent.FLAG_CANCELED);
        if(host==null){a.dispatchKeyEvent(down);a.dispatchKeyEvent(up);}
        else{host.dispatchKeyEvent(down);host.dispatchKeyEvent(up);}
        settle();
        assertSame(host,a.chooser);
    }
    void tap(int x,int y){
        long start=SystemClock.uptimeMillis();
        View v=panel()==null?a.player:panel();
        for(int action:new int[]{MotionEvent.ACTION_DOWN,MotionEvent.ACTION_UP}){
            MotionEvent e=MotionEvent.obtain(start,start+action*70,action,x,y,0);
            v.dispatchTouchEvent(e);e.recycle();
        }
        settle();
    }
    // In the four-source fixture the check mark sits in the right-hand gutter.
    // TV uses dark ink on the focused row, touch uses the blue selection tint.
    private void assertSecondLineMarked(){
        screen(Page.LINES);
        Bitmap layer=Bitmap.createBitmap(w,h,Bitmap.Config.ARGB_8888);
        try {
            panel().draw(new Canvas(layer));
            int centerX=a.tv?289:321,centerY=a.tv?170:366;
            int mark=0;
            for(int y=centerY-8;y<=centerY+8;y++)for(int x=centerX-8;x<=centerX+8;x++){
                int pixel=layer.getPixel(x,y);
                if(a.tv ? Color.red(pixel)<96 : Color.blue(pixel)>160&&Color.blue(pixel)-Color.red(pixel)>38)
                    mark++;
            }
            assertTrue("Missing selected-line mark, ink pixels="+mark,mark>=6&&mark<100);
        }finally{layer.recycle();}
    }
    void capture(String name) throws Exception {
        settle();
        Bitmap b=Bitmap.createBitmap(w,h,Bitmap.Config.ARGB_8888);
        Canvas canvas=new Canvas(b);
        System.out.println(" capture "+name+" size "+w+"/"+h+" menu="+(panel()!=null));
        a.player.draw(canvas);
        if(panel()!=null){
            Bitmap layer=Bitmap.createBitmap(w,h,Bitmap.Config.ARGB_8888);
            panel().draw(new Canvas(layer));
            int labels=0;
            for(int y=h>w?a.player.previewHeight():0;y<h;y+=2)
                for(int x=0;x<Math.min(w,310);x+=2) {
                    int pixel=layer.getPixel(x,y);
                    if(Color.alpha(pixel)>200 && Color.red(pixel)>170)labels++;
                }
            assertTrue(name+" panel is not visible, bright pixels="+labels,labels>120);
            canvas.drawBitmap(layer,0,0,null);layer.recycle();
        }
        File png=new File(System.getProperty("java.io.tmpdir"),name+(android.os.Build.VERSION.SDK_INT>=35?"-api35":"")+".png");
        try(FileOutputStream out=new FileOutputStream(png)){assertTrue(b.compress(Bitmap.CompressFormat.PNG,100,out));}
        int bright=0;
        for(int y=0;y<h;y+=2)for(int x=0;x<w;x+=2)if(Color.red(b.getPixel(x,y))>185)bright++;
        assertTrue(name+" failed to draw",bright>65);
        b.recycle();
    }
    // Keep a continuous frame clock across the display changes, just like a single
    // running process. Recreate only the activity and its window for each device.
    void reviewTerms(String name) throws Exception {
        Terms.show(a);
        waitMs(128); // allow the dialog window to attach before measuring or sending input
        Dialog dialog=org.robolectric.shadows.ShadowDialog.getLatestDialog();
        assertTrue(dialog.isShowing());
        View decor=dialog.getWindow().getDecorView();
        final int width=Math.min(532,w-24), height=h-24;
        decor.measure(View.MeasureSpec.makeMeasureSpec(width,View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(height,View.MeasureSpec.AT_MOST));
        int measured=decor.getMeasuredHeight();
        assertTrue(measured>250&&measured<=height);
        decor.layout(0,0,width,measured);
        Bitmap frame=Bitmap.createBitmap(width,measured,Bitmap.Config.ARGB_8888);
        decor.draw(new Canvas(frame));
        File png=new File(System.getProperty("java.io.tmpdir"),name+(android.os.Build.VERSION.SDK_INT>=35?"-api35":"")+".png");
        try(FileOutputStream out=new FileOutputStream(png)){
            assertTrue(frame.compress(Bitmap.CompressFormat.PNG,100,out));
        }
        frame.recycle();
        ArrayList<View> labels=new ArrayList<>();
        decor.findViewsWithText(labels,"同意",View.FIND_VIEWS_WITH_TEXT);
        assertTrue(labels.size()>=2);
        decor.findViewsWithText(labels,"取消",View.FIND_VIEWS_WITH_TEXT);
        assertTrue(labels.size()>=3);
        for(View button:labels){
            int[] xy=new int[2];
            button.getLocationInWindow(xy);
            assertTrue("Action clipped at "+xy[1]+" of "+measured,xy[1]>=0&&xy[1]+button.getHeight()<=measured);
        }
        String terms=Terms.text(a);
        assertFalse(terms.contains("://"));
        assertTrue(terms.contains("永久免费"));
        assertTrue(terms.contains("无需购买") && terms.contains("激活"));
        assertTrue(terms.contains("有权观看"));
        ArrayList<View> notice=new ArrayList<>();
        decor.findViewsWithText(notice,"永久免费",View.FIND_VIEWS_WITH_TEXT);
        assertFalse("The usage notice must actually be displayed",notice.isEmpty());
        if(a.tv){
            // Native Android handles unconsumed direction keys in ViewRootImpl after
            // Dialog.dispatchKeyEvent. Send keys through the root, as a TV remote does.
            Object root=org.robolectric.util.ReflectionHelpers.callInstanceMethod(decor,"getViewRootImpl");
            assertNotNull("Dialog must attach to a window before remote input",root);
            org.robolectric.shadows.ShadowViewRootImpl window=org.robolectric.shadow.api.Shadow.extract(root);
            window.callWindowFocusChanged(true);
            org.robolectric.util.ReflectionHelpers.callInstanceMethod(root,"ensureTouchMode",
                org.robolectric.util.ReflectionHelpers.ClassParameter.from(boolean.class,false));
            waitMs(32);
            assertTrue("First action must accept remote focus",labels.get(0).requestFocusFromTouch());
            for(int i=1;i<=2;i++){
                for(int action:new int[]{KeyEvent.ACTION_DOWN,KeyEvent.ACTION_UP}){
                    KeyEvent event=new KeyEvent(action,KeyEvent.KEYCODE_DPAD_RIGHT);
                    event.setSource(InputDevice.SOURCE_DPAD);
                    org.robolectric.util.ReflectionHelpers.callInstanceMethod(root,"dispatchInputEvent",
                        org.robolectric.util.ReflectionHelpers.ClassParameter.from(InputEvent.class,event));
                    waitMs(32);
                }
                assertTrue("Missing D-pad focus at action "+i,labels.get(i).hasFocus());
            }
        }
        dialog.dismiss();
    }
    @Test public void firstChoiceEnablesOnlyNewCommunityMeasurements() throws Exception {
        for(String display:new String[]{"w360dp-h800dp-port","w960dp-h540dp-land-television","w320dp-h568dp-port"}){
            try{
                if(display.startsWith("w320"))RuntimeEnvironment.setFontScale(1.5f);
                setup(display);
                a.updates.setAutomatic(false);
                a.prefs().edit().remove(Terms.REVIEW).remove("communityAuto").commit();
                assertFalse(ReportSync.enabled(a));
                Terms.show(a);waitMs(128);
                Dialog dialog=org.robolectric.shadows.ShadowDialog.getLatestDialog();
                View root=dialog.getWindow().getDecorView();
                int width=Math.min(532,w-24);
                root.measure(View.MeasureSpec.makeMeasureSpec(width,View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(h-24,View.MeasureSpec.AT_MOST));
                root.layout(0,0,width,root.getMeasuredHeight());
                ArrayList<View> buttons=new ArrayList<>();
                for(String name:new String[]{"同意并自动共享","仅本机测速","同意，仅播放","退出"})
                    root.findViewsWithText(buttons,name,View.FIND_VIEWS_WITH_TEXT);
                assertEquals(4,buttons.size());
                if(a.tv)assertTrue("Initial focus must not quit the app",buttons.get(0).hasFocus());
                for(View button:buttons){
                    int[] pos=new int[2];button.getLocationInWindow(pos);
                    assertTrue(button.getHeight()>=48 && pos[1]+button.getHeight()<=root.getHeight());
                    android.widget.TextView labelView=(android.widget.TextView)button;
                    assertEquals(1,labelView.getLineCount());
                    assertEquals(0,labelView.getLayout().getEllipsisCount(0));
                    assertTrue(pos[0]>=0 && pos[0]+button.getWidth()<=width);
                }
                String label=(a.tv?"tv":w==320?"small":"phone")+"-first-choice";
                Bitmap frame=Bitmap.createBitmap(width,root.getHeight(),Bitmap.Config.ARGB_8888);
                root.draw(new Canvas(frame));
                File file=new File(System.getProperty("java.io.tmpdir"),label+(android.os.Build.VERSION.SDK_INT>=35?"-api35":"")+".png");
                try(FileOutputStream out=new FileOutputStream(file)){assertTrue(frame.compress(Bitmap.CompressFormat.PNG,100,out));}
                frame.recycle();
                assertFalse(ReportSync.enabled(a));
                assertTrue(buttons.get(0).performClick());
                assertFalse(dialog.isShowing());assertTrue(Terms.testing(a));assertTrue(ReportSync.enabled(a));
                assertFalse(Terms.online(a));
                assertTrue(a.prefs().getBoolean("quietChecks",false));
                assertEquals(0,AutoReports.pending(a));
                a.setCommunity(false);assertFalse(ReportSync.enabled(a));
            }finally{if(controller!=null)teardown();RuntimeEnvironment.setFontScale(1f);}
        }
    }

    private static void firstActions(View root,List<Button> controls){
        if(root.getVisibility()!=View.VISIBLE)return;
        if(root instanceof Button)controls.add((Button)root);
        if(root instanceof ViewGroup){
            ViewGroup group=(ViewGroup)root;
            for(int i=0;i<group.getChildCount();i++)firstActions(group.getChildAt(i),controls);
        }
    }

    @Test public void oneButtonStartsLocalSelectionAndNewQualitySharing() throws Exception {
        for(String display:new String[]{"w360dp-h800dp-port","w800dp-h360dp-land",
                "w320dp-h568dp-port","w960dp-h540dp-land-television"}){
            try{
                if(display.startsWith("w320"))RuntimeEnvironment.setFontScale(1.5f);
                setup(display,false,true);
                assertTrue(AppConfig.autoRegion(a));
                a.updates.setAutomatic(false);
                android.content.SharedPreferences.Editor fresh=a.prefs().edit()
                    .remove(Terms.REVIEW).remove(Terms.SCOPE).remove(Terms.GEO).remove(Terms.TEST)
                    .remove(Regional.AUTO).remove("region").remove("carrier").remove("located")
                    .remove("source").remove("pinned.import").remove("lastStation")
                    .remove("quietChecks").putString("profile","all");
                ReportSync.revoke(fresh);
                fresh.commit();
                Regional.invalidate();
                attachRegionWifi();
                Terms.show(a);waitMs(128);
                Dialog dialog=org.robolectric.shadows.ShadowDialog.getLatestDialog();
                assertNotNull(dialog);assertTrue(dialog.isShowing());
                View root=dialog.getWindow().getDecorView();
                int width=Math.min(532,w-24);
                root.measure(View.MeasureSpec.makeMeasureSpec(width,View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(h-24,View.MeasureSpec.AT_MOST));
                root.layout(0,0,width,root.getMeasuredHeight());
                List<Button> controls=new ArrayList<>();
                firstActions(root,controls);
                assertEquals("Only the exit and primary actions",2,controls.size());
                Button accept=null;
                for(Button b:controls){
                    assertFalse(b instanceof Switch);
                    if("同意并看电视".contentEquals(b.getText()))accept=b;
                    else assertEquals("退出",b.getText().toString());
                    int[] xy=new int[2];b.getLocationInWindow(xy);
                    assertTrue(b.getHeight()>=48&&xy[1]>=0&&xy[1]+b.getHeight()<=root.getHeight());
                    assertTrue(xy[0]>=0&&xy[0]+b.getWidth()<=width);
                    assertEquals(1,b.getLineCount());
                    assertEquals(0,b.getLayout().getEllipsisCount(0));
                }
                assertNotNull(accept);
                if(a.tv)assertTrue("Confirm should start viewing, not exit",accept.hasFocus());
                for(String notice:new String[]{"网络 IP","质量评估"}){
                    ArrayList<View> hits=new ArrayList<>();
                    root.findViewsWithText(hits,notice,View.FIND_VIEWS_WITH_TEXT);
                    assertFalse(notice,hits.isEmpty());
                }
                String layout=a.tv?"tv":w==320?"small":w>h?"land":"phone";
                Bitmap frame=Bitmap.createBitmap(width,root.getHeight(),Bitmap.Config.ARGB_8888);
                root.draw(new Canvas(frame));
                File file=new File(System.getProperty("java.io.tmpdir"),
                    layout+"-auto-first-choice"+(android.os.Build.VERSION.SDK_INT>=35?"-api35":"")+".png");
                try(FileOutputStream out=new FileOutputStream(file)){assertTrue(frame.compress(Bitmap.CompressFormat.PNG,100,out));}
                finally{frame.recycle();}
                assertFalse(Terms.ready(a));
                assertFalse(Terms.online(a));
                assertFalse(ReportSync.enabled(a));
                assertTrue(a.lookups.isEmpty());
                assertTrue(accept.performClick());
                assertFalse(dialog.isShowing());
                assertTrue(Terms.ready(a));assertTrue(Terms.testing(a));
                assertTrue(Terms.online(a));assertTrue(Regional.auto(a));
                assertTrue(ReportSync.enabled(a));assertTrue(a.prefs().getBoolean("quietChecks",false));
                assertEquals(0,AutoReports.pending(a));
                assertEquals(1,a.lookups.size());
                a.setCommunity(false);
                assertFalse(ReportSync.enabled(a));
            }finally{
                if(controller!=null)teardown();
                Regional.invalidate();RuntimeEnvironment.setFontScale(1f);
            }
        }
    }

    @Test public void outageNoticeAndRetryUseTheCurrentStation() throws Exception {
        for (String config:new String[]{"w360dp-h800dp-port","w800dp-h360dp-land","w960dp-h540dp-land-television"}){
            try{
                setup(config);
                String id=a.channel.id;
                String prefix=a.tv?"tv":a.wide?"land":"phone";
                int before=a.tunes;
                a.advance.interrupted();a.liveInterrupted();
                assertTrue(a.failed);assertTrue(a.player.retry.isShown());
                capture(prefix+"-retry");
                waitMs(30200);
                assertTrue(a.advance.counting());capture(prefix+"-advance");
                if(a.tv)press(KeyEvent.KEYCODE_DPAD_CENTER);
                else{
                    int[] xy=new int[2];a.player.retry.getLocationInWindow(xy);
                    tap(xy[0]+a.player.retry.getWidth()/2,xy[1]+a.player.retry.getHeight()/2);
                }
                assertTrue(a.rendering);assertFalse(a.failed);assertFalse(a.advance.counting());
                assertEquals(before+1,a.tunes);
                assertNull(panel());waitMs(6000);assertEquals(id,a.channel.id);
            }finally{if(controller!=null)teardown();}
        }
    }
    @Test public void remoteCanCompareLines() throws Exception {
        try{setup("w960dp-h540dp-land-television");sourceClasses();}
        finally{if(controller!=null)teardown();}
    }
    @Test public void phoneCanCompareLines() throws Exception {
        try{setup("w360dp-h800dp-port");sourceClasses();}
        finally{if(controller!=null)teardown();}
    }
    @Test public void phoneChangesLineTimeoutWithoutRestartingPlayback() throws Exception {
        try{
            setup("w360dp-h800dp-port");
            int before=a.tunes;
            LiveSession active=a.session;
            boolean autoAdvance=a.advance.enabled();
            assertEquals(5,a.lineTimeoutSeconds());
            a.openPanel(LiveActivity.PICTURE);settle();
            Dialog sheet=a.chooser;
            tapLabel("换线超时");screen(Page.LINE_TIMEOUT);
            Route picker=current();
            for(int seconds:new int[]{10,15,20,5}){
                tapLabel(seconds+" 秒");
                assertEquals(seconds,a.lineTimeoutSeconds());
                assertSame(sheet,a.chooser);assertSame(picker,current());
            }
            press(KeyEvent.KEYCODE_BACK);screen(Page.PICTURE);
            assertEquals("换线超时",current().getFocus());
            assertEquals(autoAdvance,a.advance.enabled());
            assertSame(active,a.session);assertEquals(before,a.tunes);
        }finally{if(controller!=null)teardown();}
    }
    @Test public void easyRemoteLineTimeoutRestoresSelectedDuration() throws Exception {
        try{
            setup("w960dp-h540dp-land-television");
            a.toggleSimple();
            int before=a.tunes;
            LiveSession active=a.session;
            a.openPanel(LiveActivity.PICTURE);settle();
            focusRow("换线超时");press(KeyEvent.KEYCODE_DPAD_RIGHT);
            screen(Page.LINE_TIMEOUT);assertEquals("5 秒",current().getFocus());
            focusRow("15 秒");assertEquals(5,a.lineTimeoutSeconds());
            press(KeyEvent.KEYCODE_DPAD_CENTER);press(KeyEvent.KEYCODE_DPAD_CENTER);
            assertEquals(15,a.lineTimeoutSeconds());screen(Page.LINE_TIMEOUT);
            press(KeyEvent.KEYCODE_DPAD_LEFT);screen(Page.PICTURE);
            assertEquals("换线超时",current().getFocus());
            press(KeyEvent.KEYCODE_DPAD_CENTER);screen(Page.LINE_TIMEOUT);
            assertEquals("15 秒",current().getFocus());
            press(KeyEvent.KEYCODE_BACK);press(KeyEvent.KEYCODE_DPAD_DOWN);
            assertEquals("中断自动换台",current().getFocus());
            assertSame(active,a.session);assertEquals(before,a.tunes);
        }finally{if(controller!=null)teardown();}
    }
    @Test public void phoneDecoderChoiceKeepsPanelAndTracksRealDecoder() throws Exception {
        try{
            setup("w360dp-h800dp-port");
            LiveEngine.Listener previous=a.callback;
            previous.onVideoDecoder(false);
            assertTrue(a.decoderStatus().contains("硬解"));
            assertEquals(VideoDecode.Mode.AUTO,a.decodeMode());
            boolean display=a.compatibleDisplay();
            int before=a.tunes;
            tap(265,32);screen(Page.SETTINGS);
            tap(133,408);screen(Page.PICTURE);
            Dialog sheet=a.chooser;
            tap(120,458);screen(Page.DECODER);
            Route route=current();
            assertEquals(a.channel.sources.get(a.line).id,route.getReference());
            tap(120,448);
            assertSame(sheet,a.chooser);assertSame(route,current());
            assertEquals(VideoDecode.Mode.SOFTWARE,a.decodeMode());
            assertEquals(before+1,a.tunes);assertEquals(display,a.compatibleDisplay());
            a.callback.onVideoDecoder(true);
            previous.onVideoDecoder(false);
            settle();
            assertTrue(a.decoderStatus().contains("软解"));
            tap(120,448);
            assertEquals(before+1,a.tunes);assertSame(route,current());
            // Preferred software can still fall back to a hardware decoder.
            a.callback.onVideoDecoder(false);settle();
            assertEquals(VideoDecode.Mode.SOFTWARE,a.decodeMode());
            assertTrue(a.decoderStatus().contains("硬解"));
            tap(120,345);
            assertEquals(VideoDecode.Mode.AUTO,a.decodeMode());assertSame(route,current());
            press(KeyEvent.KEYCODE_BACK);screen(Page.PICTURE);
            assertEquals("视频解码",current().getFocus());
        }finally{if(controller!=null)teardown();}
    }
    @Test public void easyRemoteDecoderRespectsPauseAndLineChanges() throws Exception {
        try{
            setup("w960dp-h540dp-land-television");
            a.toggleSimple();assertTrue(a.simple);
            a.openPanel(LiveActivity.PICTURE);settle();screen(Page.PICTURE);
            focusRow("视频解码");press(KeyEvent.KEYCODE_DPAD_RIGHT);
            screen(Page.DECODER);assertEquals("自动",current().getFocus());
            int before=a.tunes;
            press(KeyEvent.KEYCODE_MEDIA_PAUSE);assertTrue(a.paused);
            focusRow("优先硬解");press(KeyEvent.KEYCODE_DPAD_CENTER);
            assertEquals(VideoDecode.Mode.HARDWARE,a.decodeMode());
            press(KeyEvent.KEYCODE_DPAD_CENTER);
            assertTrue(a.paused);assertEquals(before,a.tunes);
            press(KeyEvent.KEYCODE_MEDIA_PLAY);
            assertFalse(a.paused);assertEquals(before+1,a.tunes);
            screen(Page.DECODER);assertEquals("优先硬解",current().getFocus());
            press(KeyEvent.KEYCODE_DPAD_LEFT);screen(Page.PICTURE);
            assertEquals("视频解码",current().getFocus());
            press(KeyEvent.KEYCODE_DPAD_CENTER);screen(Page.DECODER);
            assertEquals("优先硬解",current().getFocus());
            // A replacement source must never receive the previous line's selection.
            int line=a.line;
            a.changeLine(1);settle();
            assertNotEquals(line,a.line);assertEquals(VideoDecode.Mode.AUTO,a.decodeMode());
            screen(Page.DECODER);assertEquals("返回",current().getFocus());
            press(KeyEvent.KEYCODE_DPAD_CENTER);screen(Page.PICTURE);
            assertEquals("视频解码",current().getFocus());assertEquals(before+2,a.tunes);
            assertEquals(VideoDecode.Mode.AUTO,a.decodeMode());
            a.changeLine(-1);settle();
            assertEquals(line,a.line);assertEquals(VideoDecode.Mode.HARDWARE,a.decodeMode());
        }finally{if(controller!=null)teardown();}
    }
    private CaptionTracks showCaptions(int active,String... languages){
        List<Tracks.Group> groups=new ArrayList<>();
        for(int i=0;i<languages.length;i++){
            String tag=languages[i];
            Format format=new Format.Builder().setId(tag).setSampleMimeType("text/vtt").setLanguage(tag).build();
            groups.add(new Tracks.Group(new TrackGroup(tag,format),false,
                    new int[]{C.FORMAT_HANDLED},new boolean[]{i==active}));
        }
        String source=a.channel.sources.get(a.line).id;
        CaptionTracks snapshot=CaptionTracks.read(a,source,new Tracks(groups));
        a.callback.onCaptions(snapshot);settle();
        return snapshot;
    }
    @Test public void actualSubtitleLayerDrawsWithinPictureAndClearsBetweenStations()throws Exception{
        try{
            setup("w360dp-h800dp-port");
            showCaptions(0,"zh-Hans","en");
            LiveEngine.Listener previous=a.callback;
            androidx.media3.common.text.Cue text=new androidx.media3.common.text.Cue.Builder()
                    .setText("字幕测试 123").build();
            previous.onCues(Collections.singletonList(text));settle();
            androidx.media3.ui.SubtitleView layer=null;
            for(int i=0;i<a.player.stage.getChildCount();i++){
                View child=a.player.stage.getChildAt(i);
                if(child instanceof androidx.media3.ui.SubtitleView)layer=(androidx.media3.ui.SubtitleView)child;
            }
            assertNotNull(layer);assertEquals(View.VISIBLE,layer.getVisibility());
            assertFalse(layer.isFocusable());assertFalse(layer.isClickable());
            assertTrue(layer.getWidth()>0 && layer.getHeight()>0);
            assertTrue(layer.getWidth()<=a.player.stage.getWidth());
            assertTrue(layer.getHeight()<=a.player.stage.getHeight());
            Bitmap result=Bitmap.createBitmap(layer.getWidth(),layer.getHeight(),Bitmap.Config.ARGB_8888);
            layer.draw(new Canvas(result));
            int painted=0;
            for(int y=0;y<result.getHeight();y++)for(int x=0;x<result.getWidth();x++)
                if(Color.alpha(result.getPixel(x,y))>0)painted++;
            assertTrue("no caption pixels rendered",painted>30);
            result.recycle();
            a.selectCaption(CaptionTracks.OFF);
            assertEquals(View.GONE,layer.getVisibility());
            previous.onCues(Collections.singletonList(text));
            assertEquals(View.GONE,layer.getVisibility());
            a.selectCaption(CaptionTracks.AUTO);
            previous.onCues(Collections.singletonList(text));settle();
            assertEquals(View.VISIBLE,layer.getVisibility());
            a.step(1);settle();
            previous.onCues(Collections.singletonList(text));
            assertEquals(View.GONE,layer.getVisibility());assertFalse(a.captions().available());
        }finally{if(controller!=null)teardown();}
    }
    @Test public void phoneCaptionSwitchAndTrackMenuDoNotRetune() throws Exception {
        try{
            setup("w360dp-h800dp-port");
            int before=a.tunes;
            LiveSession active=a.session;
            showCaptions(0,"zh-Hans");
            a.openPanel(LiveActivity.PICTURE);settle();
            Dialog sheet=a.chooser;
            tapLabel("字幕");screen(Page.PICTURE);
            assertEquals(CaptionTracks.OFF,a.captions().selected);
            tapLabel("字幕");screen(Page.PICTURE);
            assertEquals(CaptionTracks.AUTO,a.captions().selected);
            CaptionTracks choices=showCaptions(0,"zh-Hans","en");
            assertEquals("简体中文",a.captions().activeLabel);
            tapLabel("字幕");screen(Page.CAPTIONS);
            Route picker=current();
            String second=choices.options.get(1).id;
            tap(120,493);assertEquals(second,a.captions().selected);
            tap(120,493);assertSame(picker,current());
            assertEquals(Arrays.asList(CaptionTracks.OFF,CaptionTracks.AUTO,second),a.captionChanges);
            showCaptions(0,"en","zh-Hans");
            assertEquals(second,a.captions().selected);
            assertEquals(a.captions().options.get(0).label,a.captions().activeLabel);
            press(KeyEvent.KEYCODE_BACK);screen(Page.PICTURE);
            assertSame(sheet,a.chooser);assertSame(active,a.session);assertEquals(before,a.tunes);
        }finally{if(controller!=null)teardown();}
    }
    @Test public void easyRemoteCaptionsFollowTrackAvailabilityAndRejectStaleLine() throws Exception {
        try{
            setup("w960dp-h540dp-land-television");
            a.toggleSimple();
            a.openPanel(LiveActivity.PICTURE);settle();
            focusRow("兼容显示");press(KeyEvent.KEYCODE_DPAD_DOWN);
            assertEquals("音量均衡",current().getFocus());
            int before=a.tunes;
            CaptionTracks initial=showCaptions(1,"en","zh-Hans");
            focusRow("字幕",KeyEvent.KEYCODE_DPAD_UP);
            press(KeyEvent.KEYCODE_DPAD_RIGHT);screen(Page.CAPTIONS);
            assertEquals(CaptionTracks.AUTO,current().getFocus());
            press(KeyEvent.KEYCODE_DPAD_DOWN);press(KeyEvent.KEYCODE_DPAD_CENTER);
            assertEquals(CaptionTracks.OFF,a.captions().selected);
            showCaptions(-1);assertEquals("返回",current().getFocus());
            showCaptions(-1,"zh-Hans");assertEquals("字幕",current().getFocus());
            showCaptions(-1,"en","zh-Hans");assertEquals(CaptionTracks.OFF,current().getFocus());
            focusRow(initial.options.get(0).id);press(KeyEvent.KEYCODE_DPAD_CENTER);
            assertEquals(initial.options.get(0).id,a.captions().selected);
            press(KeyEvent.KEYCODE_DPAD_LEFT);screen(Page.PICTURE);
            assertEquals("字幕",current().getFocus());
            press(KeyEvent.KEYCODE_DPAD_CENTER);screen(Page.CAPTIONS);
            assertEquals(before,a.tunes);
            LiveEngine.Listener old=a.callback;
            a.changeLine(1);old.onCaptions(initial);settle();
            assertFalse(a.captions().available());
            showCaptions(1,"en","zh-Hans");
            assertEquals("返回",current().getFocus());
            press(KeyEvent.KEYCODE_DPAD_CENTER);screen(Page.PICTURE);
            assertEquals("字幕",current().getFocus());
            assertEquals(CaptionTracks.AUTO,a.captions().selected);
            assertEquals(2,a.captionChanges.size());assertEquals(before+1,a.tunes);
        }finally{if(controller!=null)teardown();}
    }
    @Test public void settingsAndMenuKeysKeepTheirOwnDestinations() throws Exception {
        try{
            setup("w960dp-h540dp-land-television");
            LiveSession active=a.session;
            cancelKey(KeyEvent.KEYCODE_SETTINGS);cancelKey(KeyEvent.KEYCODE_MENU);
            press(KeyEvent.KEYCODE_SETTINGS);screen(Page.SETTINGS);
            Route settings=current();assertEquals(0,settings.getDepth());
            press(KeyEvent.KEYCODE_SETTINGS);assertSame(settings,current());
            cancelKey(KeyEvent.KEYCODE_MENU);assertSame(settings,current());
            press(KeyEvent.KEYCODE_BACK);assertNull(panel());
            press(KeyEvent.KEYCODE_MENU);screen(Page.MENU);
            Route menu=current();
            cancelKey(KeyEvent.KEYCODE_SETTINGS);assertSame(menu,current());
            press(KeyEvent.KEYCODE_SETTINGS);screen(Page.SETTINGS);
            press(KeyEvent.KEYCODE_BACK);assertSame(menu,current());
            press(KeyEvent.KEYCODE_MENU);assertNull(panel());
            assertSame(active,a.session);assertEquals(1,a.tunes);
        }finally{if(controller!=null)teardown();}
    }
    @Test public void phoneSearchRetainsTheQueryAndResults() throws Exception {
        try{
            setup("w360dp-h800dp-port");
            tap(180,250);screen(Page.CHANNELS);
            Dialog sheet=a.chooser;
            tap(224,241);screen(Page.SEARCH);
            Route results=current();
            results.setSearch("cctv");settle();
            int before=a.tunes;
            for (int i=0;i<3;i++){
                tap(120,370+62*i);screen(Page.SEARCH);
                assertSame(sheet,a.chooser);assertSame(results,current());
                assertEquals("cctv",current().getSearch());
                assertEquals("CCTV-"+(i+2),a.channel.name);
                assertEquals(a.channel.id,current().getStation());
                assertEquals(before+1+i,a.tunes);
            }
            capture("phone-search-changed");
            tap(40,241);screen(Page.CHANNELS);
            tap(320,241);assertNull(panel());
            assertEquals("CCTV-4",a.channel.name);
        }finally{if(controller!=null)teardown();}
    }
    @Test public void tryTwelveStationsFromOneList() throws Exception {
        try{
            setup("w960dp-h540dp-land-television");
            press(KeyEvent.KEYCODE_DPAD_CENTER);screen(Page.CHANNELS);
            Dialog sheet=a.chooser;
            Route route=current();
            int before=a.tunes;
            press(KeyEvent.KEYCODE_DPAD_UP);press(KeyEvent.KEYCODE_DPAD_UP);
            assertEquals(before,a.tunes);
            for(int n=1;n<=12;n++){
                if(n>1)press(KeyEvent.KEYCODE_DPAD_DOWN);
                assertEquals(before+n-1,a.tunes);
                press(KeyEvent.KEYCODE_DPAD_CENTER);
                assertSame(sheet,a.chooser);assertSame(route,current());
                assertEquals("CCTV-"+n,a.channel.name);
                assertEquals(a.channel.id,current().getStation());
                assertEquals(before+n,a.tunes);
            }
            press(KeyEvent.KEYCODE_DPAD_CENTER);assertEquals(before+12,a.tunes);
            waitMs(61000);assertSame(sheet,a.chooser);
            capture("tv-browse-twelve");
            press(KeyEvent.KEYCODE_CHANNEL_DOWN);screen(Page.CHANNELS);
            assertEquals("CCTV-11",a.channel.name);assertEquals(a.channel.id,current().getStation());
            press(KeyEvent.KEYCODE_CHANNEL_UP);screen(Page.CHANNELS);
            assertSame(sheet,a.chooser);assertSame(route,current());
            assertEquals(a.channel.id,current().getStation());
            assertEquals(before+14,a.tunes);
            press(KeyEvent.KEYCODE_BACK);assertNull(panel());
            assertEquals("CCTV-12",a.channel.name);
        }finally{if(controller!=null)teardown();}
    }
    // Read the actual Compose tree. The menu footer is outside the scrolling rows
    // and must remain visible without stealing a D-pad target.
    private static androidx.compose.ui.semantics.SemanticsNode panelRoot(View view){
        if(view instanceof androidx.compose.ui.node.RootForTest){
            return ((androidx.compose.ui.node.RootForTest)view).getSemanticsOwner().getUnmergedRootSemanticsNode();
        }
        if(view instanceof ViewGroup){
            ViewGroup group=(ViewGroup)view;
            for(int i=0;i<group.getChildCount();i++){
                androidx.compose.ui.semantics.SemanticsNode root=panelRoot(group.getChildAt(i));
                if(root!=null)return root;
            }
        }
        return null;
    }
    private static androidx.compose.ui.semantics.SemanticsNode textNode(
            androidx.compose.ui.semantics.SemanticsNode node,String label){
        androidx.compose.ui.semantics.SemanticsConfiguration config=node.getConfig();
        androidx.compose.ui.semantics.SemanticsProperties properties=androidx.compose.ui.semantics.SemanticsProperties.INSTANCE;
        if(config.contains(properties.getText())){
            for(Object part:config.get(properties.getText()))if(label.equals(part.toString()))return node;
        }
        for(androidx.compose.ui.semantics.SemanticsNode child:node.getChildren()){
            androidx.compose.ui.semantics.SemanticsNode hit=textNode(child,label);
            if(hit!=null)return hit;
        }
        return null;
    }
    private androidx.compose.ui.semantics.SemanticsNode panelText(String label){
        androidx.compose.ui.semantics.SemanticsNode root=panelRoot(panel());
        assertNotNull("Compose panel is not attached",root);
        return textNode(root,label);
    }
    private void freePlayerNotice(){
        androidx.compose.ui.semantics.SemanticsNode text=panelText("永久免费 · 无需购买或激活");
        assertNotNull("Free player notice",text);
        assertTrue("Free notice clipped",text.getBoundsInRoot().getHeight()>0);
        assertFalse(text.getConfig().contains(androidx.compose.ui.semantics.SemanticsActions.INSTANCE.getOnClick()));
    }
    private void tapLabel(String label){
        androidx.compose.ui.semantics.SemanticsNode node=panelText(label);
        assertNotNull(label,node);
        androidx.compose.ui.geometry.Rect bounds=node.getBoundsInWindow();
        assertTrue(label+" not visible",bounds.getWidth()>0&&bounds.getHeight()>0);
        tap(Math.round((bounds.getLeft()+bounds.getRight())/2),Math.round((bounds.getTop()+bounds.getBottom())/2));
    }
    private void checkLinkDialog(String title,String expected){
        Dialog dialog=org.robolectric.shadows.ShadowDialog.getLatestDialog();
        assertNotNull(dialog);assertNotSame(a.chooser,dialog);assertTrue(dialog.isShowing());
        View decor=dialog.getWindow().getDecorView();
        ArrayList<View> qr=new ArrayList<>(),address=new ArrayList<>();
        decor.findViewsWithText(qr,title+"二维码",View.FIND_VIEWS_WITH_CONTENT_DESCRIPTION);
        decor.findViewsWithText(address,expected,View.FIND_VIEWS_WITH_TEXT);
        assertEquals(1,qr.size());assertEquals(1,address.size());
        assertEquals(expected,((TextView)address.get(0)).getText().toString());
        assertNull("A menu entry must not start a browser automatically",shadowOf(a).getNextStartedActivity());
        dialog.dismiss();settle();
    }
    private static final String PAGE_META="app.kankantv.player.PUBLIC_FAMILY_PAGE";
    private static final String EXAMPLE_SITE="https://portal.example.org/";
    private static final String FAMILY_LABEL="看看电视公益版";
    private void aboutPage(){
        a.openPanel(LiveActivity.SETTINGS);settle();
        ((VsPanel.Sheet)a.chooser).getState().push(Page.ABOUT,"");
        settle();screen(Page.ABOUT);freePlayerNotice();
    }
    private void publicPageLinks(String display,String prefix) throws Exception {
        setup(display);
        android.content.pm.ApplicationInfo info=shadowOf(a.getPackageManager())
                .getInternalMutablePackageInfo(a.getPackageName()).applicationInfo;
        android.os.Bundle saved=info.metaData;
        try{
            info.metaData=new android.os.Bundle();
            aboutPage();assertNull(panelText("访问官网"));assertNull(panelText(FAMILY_LABEL));
            assertNotNull(panelText("开源代码"));
            a.dismissPanel();settle();
            info.metaData.putString(PAGE_META,EXAMPLE_SITE+"family/");
            assertEquals(EXAMPLE_SITE,ProjectPage.websiteUrl(a));
            boolean community="app.kankantv.player.community".equals(a.getPackageName());
            System.out.println("PAGE_LINKS display="+display+" package="+a.getPackageName()+" family="+community);
            LiveSession playing=a.session;
            a.quickMenu();settle();screen(Page.MENU);freePlayerNotice();
            if(a.tv)assertEquals("直播频道",current().getFocus());
            capture(prefix+"-free-menu");
            a.dismissPanel();settle();
            aboutPage();
            if(a.tv)assertEquals("检查更新",current().getFocus());
            assertNotNull(panelText("访问官网"));assertEquals(community,panelText(FAMILY_LABEL)!=null);
            capture(prefix+"-web-about");
            if(a.tv){focusRow("访问官网");press(KeyEvent.KEYCODE_DPAD_CENTER);}
            else tapLabel("访问官网");
            if ("看看电视".equals(LauncherIcon.appName(a))) {
                assertFalse(community);
                checkLinkDialog(FAMILY_LABEL,EXAMPLE_SITE+"family/");
            } else checkLinkDialog("看看TV 官网",EXAMPLE_SITE);
            if(community){
                if(a.tv){focusRow(FAMILY_LABEL);press(KeyEvent.KEYCODE_DPAD_CENTER);}
                else tapLabel(FAMILY_LABEL);
                checkLinkDialog(FAMILY_LABEL,EXAMPLE_SITE+"family/");
            }
            assertSame(playing,a.session);
            a.dismissPanel();settle();
            // Simulate a fresh empty catalogue, never fetch an external playlist.
            ChannelGuide.Channel original=a.channel;
            a.release();a.channel=null;a.shown=a.all=Collections.emptyList();
            a.showChannels();settle();screen(Page.CHANNELS);
            assertNotNull(panelText("添加直播链接"));assertEquals(community,panelText(FAMILY_LABEL)!=null);
            capture(prefix+"-empty-links");
            if(community){
                if(a.tv){
                    for(int i=0;i<4;i++)press(KeyEvent.KEYCODE_DPAD_DOWN);
                    assertEquals(FAMILY_LABEL,current().getFocus());press(KeyEvent.KEYCODE_DPAD_CENTER);
                }else tapLabel(FAMILY_LABEL);
                checkLinkDialog(FAMILY_LABEL,EXAMPLE_SITE+"family/");
                screen(Page.CHANNELS);
                a.dismissPanel();settle();
                HiddenChannels.hide(a,original);
                try{
                    a.showChannels();settle();
                    assertNull(panelText(FAMILY_LABEL));assertNotNull(panelText("恢复已屏蔽频道"));
                }finally{a.dismissPanel();HiddenChannels.restore(a,original.id);}
                File corrupt=new File(a.getNoBackupFilesDir(),"personal-feeds.bin");
                assertTrue("Needs a fresh test directory",corrupt.createNewFile());
                try{
                    try(FileOutputStream out=new FileOutputStream(corrupt)){out.write(1);}
                    assertTrue(PersonalFeeds.damaged(a));
                    a.showChannels();settle();
                    assertNotNull(panelText("修复个人列表"));assertNull(panelText(FAMILY_LABEL));
                }finally{a.dismissPanel();assertTrue(corrupt.delete());}
            }
            a.dismissPanel();settle();
            info.metaData.putString(PAGE_META,EXAMPLE_SITE+"not-a-family-page/");
            a.showChannels();settle();assertNull(panelText(FAMILY_LABEL));
        }finally{
            info.metaData=saved;
        }
    }
    @Test public void aboutAndEmptyListsOfferOnlyConfiguredPublicPages() throws Exception {
        try{
            publicPageLinks("w960dp-h540dp-land-television","tv");teardown();
            publicPageLinks("w360dp-h800dp-port","phone");
        }finally{if(controller!=null)teardown();}
    }
    @Test public void lastHiddenChannelCanBeRecoveredByEitherBackPath() throws Exception {
        try{
            setup("w960dp-h540dp-land-television");
            String station=a.channel.id;
            for(ChannelGuide.Channel row:a.shown){
                if(!row.id.equals(station))HiddenChannels.hide(a,row);
            }
            a.reload();assertEquals(1,a.shown.size());a.choose(a.shown.get(0));
            assertEquals(station,a.channel.id);
            for(boolean systemCallback:new boolean[]{false,true}){
                a.quickHide();settle();
                assertTrue(a.shown.isEmpty());assertTrue(a.canUndoHide());screen(Page.CHANNELS);
                assertNull(panelText(FAMILY_LABEL));assertNotNull(panelText("撤销刚才的屏蔽"));
                assertTrue(HiddenChannels.contains(a,station));
                if(systemCallback){
                    // ComponentDialog's dispatcher exercises the Compose BackHandler
                    // without injecting a second hardware Back for this same action.
                    a.chooser.onBackPressed();settle();
                }else{
                    cancelKey(KeyEvent.KEYCODE_BACK);
                    assertTrue(a.canUndoHide());screen(Page.CHANNELS);
                    press(KeyEvent.KEYCODE_BACK);
                }
                assertNull(panel());assertFalse(a.canUndoHide());
                assertFalse(HiddenChannels.contains(a,station));
                assertEquals(1,a.shown.size());assertEquals(station,a.channel.id);
                assertTrue(a.rendering);assertEquals(0,a.systemBacks);
            }
        }finally{if(controller!=null)teardown();}
    }
    @Test public void sparseStationNumbersUseTheSameTargetsOnDialPadAndRemote() throws Exception {
        try{
            setup("w960dp-h540dp-land-television");
            ChannelGuide.Channel second=a.shown.get(1);
            ChannelGuide.Channel twelfth=a.shown.get(11);
            assertEquals("CCTV-2",second.name);assertEquals("CCTV-12",twelfth.name);
            a.favorite(second);a.favorite(twelfth);
            a.toggleFavoritesOnly();settle();
            assertEquals(2,a.shown.size());
            assertEquals(second.id,a.channel.id);
            assertEquals(2,a.stationNumber(second));assertEquals(12,a.stationNumber(twelfth));
            a.openDial();settle();screen(Page.DIAL);
            press(KeyEvent.KEYCODE_1);press(KeyEvent.KEYCODE_NUMPAD_2);
            assertEquals("12",current().getDigits());
            capture("tv-sparse-number");
            press(KeyEvent.KEYCODE_DPAD_CENTER);
            assertNull(panel());assertEquals(twelfth.id,a.channel.id);
            int before=a.tunes;
            press(KeyEvent.KEYCODE_1);press(KeyEvent.KEYCODE_ENTER);
            assertEquals(twelfth.id,a.channel.id);assertEquals(before,a.tunes);
            press(KeyEvent.KEYCODE_2);press(KeyEvent.KEYCODE_ENTER);
            assertEquals(second.id,a.channel.id);
            press(KeyEvent.KEYCODE_CHANNEL_UP);
            assertEquals(twelfth.id,a.channel.id);
            assertEquals(12,a.stationNumber(a.channel));
        }finally{if(controller!=null)teardown();}
    }
    @Test public void familyPreferencesNeedReviewAndNeverReplaceThePlayingStation() throws Exception {
        try{
            setup("w960dp-h540dp-land-television");
            LiveSession active=a.session;
            String station=a.channel.id;
            int starts=a.tunes;
            boolean original=a.simple;
            FamilySettings.Values baseline=FamilySettings.load(a).current;
            assertNull(FamilySettings.load(a).saved);

            press(KeyEvent.KEYCODE_MENU);focusRow("设置");press(KeyEvent.KEYCODE_DPAD_CENTER);
            screen(Page.SETTINGS);focusRow("帮爸妈设置");press(KeyEvent.KEYCODE_DPAD_CENTER);
            screen(Page.FAMILY);assertEquals("回到看电视",current().getFocus());
            capture("tv-family");
            focusRow("长辈模式");press(KeyEvent.KEYCODE_DPAD_CENTER);
            assertEquals(!original,a.simple);
            FamilySettings.Values chosen=FamilySettings.load(a).current;
            assertEquals(baseline.withSimple(!original),chosen);
            focusRow("记住现在的设置");press(KeyEvent.KEYCODE_DPAD_CENTER);
            screen(Page.FAMILY_REVIEW);assertEquals("先不改",current().getFocus());
            press(KeyEvent.KEYCODE_DPAD_CENTER);screen(Page.FAMILY);
            assertEquals(!original,a.simple);assertNull(FamilySettings.load(a).saved);

            focusRow("记住现在的设置");press(KeyEvent.KEYCODE_DPAD_CENTER);
            screen(Page.FAMILY_REVIEW);assertEquals("先不改",current().getFocus());
            focusRow("确认记住");press(KeyEvent.KEYCODE_DPAD_CENTER);
            screen(Page.FAMILY);assertEquals("回到看电视",current().getFocus());
            assertEquals(chosen,FamilySettings.load(a).saved);
            focusRow("长辈模式");press(KeyEvent.KEYCODE_DPAD_CENTER);assertEquals(original,a.simple);
            focusRow("恢复家里设置");press(KeyEvent.KEYCODE_DPAD_CENTER);
            screen(Page.FAMILY_REVIEW);assertEquals("先不改",current().getFocus());
            capture("tv-family-review");
            press(KeyEvent.KEYCODE_BACK);screen(Page.FAMILY);assertEquals(original,a.simple);
            focusRow("恢复家里设置");press(KeyEvent.KEYCODE_DPAD_CENTER);
            screen(Page.FAMILY_REVIEW);focusRow("确认恢复");press(KeyEvent.KEYCODE_DPAD_CENTER);
            screen(Page.FAMILY);assertEquals("回到看电视",current().getFocus());
            assertEquals(!original,a.simple);
            assertEquals(chosen,FamilySettings.load(a).current);assertTrue(FamilySettings.load(a).canUndo);
            focusRow("撤销上一步");press(KeyEvent.KEYCODE_DPAD_CENTER);
            assertEquals(original,a.simple);assertEquals(baseline,FamilySettings.load(a).current);
            assertEquals(chosen,FamilySettings.load(a).saved);assertFalse(FamilySettings.load(a).canUndo);

            // Verify the clean-default option can be canceled without triggering network refresh.
            focusRow("恢复默认并刷新");press(KeyEvent.KEYCODE_DPAD_CENTER);
            screen(Page.FAMILY_REVIEW);assertEquals("先不改",current().getFocus());
            press(KeyEvent.KEYCODE_BACK);screen(Page.FAMILY);
            assertEquals(baseline,FamilySettings.load(a).current);assertEquals(chosen,FamilySettings.load(a).saved);

            // An explicit offline reset must keep the channel, the saved profile and the
            // active player. It can then be undone without fetching any subscription.
            focusRow("上键换台",KeyEvent.KEYCODE_DPAD_UP);press(KeyEvent.KEYCODE_DPAD_CENTER);
            FamilySettings.Values beforeReset=FamilySettings.load(a).current;
            assertEquals(!baseline.up,beforeReset.up);
            int channelNo=a.stationNumber(a.channel);
            boolean sharing=ReportSync.enabled(a);
            a.online=false;
            focusRow("恢复默认并刷新");press(KeyEvent.KEYCODE_DPAD_CENTER);
            screen(Page.FAMILY_REVIEW);assertEquals("先不改",current().getFocus());
            focusRow("确认恢复并刷新");press(KeyEvent.KEYCODE_DPAD_CENTER);
            screen(Page.FAMILY);assertEquals("回到看电视",current().getFocus());
            assertEquals(FamilySettings.DEFAULTS,FamilySettings.load(a).current);
            assertEquals(chosen,FamilySettings.load(a).saved);
            assertEquals(sharing,ReportSync.enabled(a));assertEquals(channelNo,a.stationNumber(a.channel));
            assertSame(active,a.session);assertEquals(starts,a.tunes);
            focusRow("撤销上一步");press(KeyEvent.KEYCODE_DPAD_CENTER);
            assertEquals(beforeReset,FamilySettings.load(a).current);assertEquals(beforeReset.up,a.upIncreases);
            a.online=true;
            focusRow("回到看电视",KeyEvent.KEYCODE_DPAD_UP);press(KeyEvent.KEYCODE_DPAD_CENTER);
            assertNull(panel());assertEquals(0,a.systemBacks);assertFalse(a.isFinishing());
            assertSame(active,a.session);assertEquals(station,a.channel.id);assertEquals(starts,a.tunes);
            press(KeyEvent.KEYCODE_MENU);focusRow("回到看电视");press(KeyEvent.KEYCODE_DPAD_CENTER);
            assertNull(panel());assertEquals(0,a.systemBacks);assertSame(active,a.session);
            assertEquals(beforeReset,FamilySettings.load(a).current);assertEquals(chosen,FamilySettings.load(a).saved);
        }finally{if(controller!=null)teardown();}
    }
    @Test public void aFamilyCanChooseThePrimarySubscriptionWithoutLeavingLiveTv() throws Exception {
        try {
            setup("w960dp-h540dp-land-television");
            a.online=false;
            byte[] one=("#EXTM3U\n#EXTINF:-1 group-title=\"城市\" tvg-chno=\"37\",地方新闻\n"
                +"https://example.org/a.m3u8\n").getBytes("UTF-8");
            byte[] two=("#EXTM3U\n#EXTINF:-1 group-title=\"城市\" tvg-chno=\"98\",地方新闻\n"
                +"https://example.org/b.m3u8\n").getBytes("UTF-8");
            PersonalFeeds.Item first=PersonalFeeds.save(a,null,"家中清单","https://example.org/a.m3u",true,one);
            PersonalFeeds.Item second=PersonalFeeds.save(a,null,"备用清单","https://example.org/b.m3u",true,two);
            a.acceptCatalog(ChannelGuide.load(a));settle();
            assertEquals(first.id,PersonalLineup.primary(a));
            LiveSession active=a.session;
            int tunes=a.tunes;
            a.openPanel(LiveActivity.PERSONAL);settle();
            screen(Page.PERSONAL);
            focusRow(second.id);press(KeyEvent.KEYCODE_DPAD_CENTER);
            screen(Page.FEED);
            focusRow("设为主列表");press(KeyEvent.KEYCODE_DPAD_CENTER);
            screen(Page.PERSONAL);
            assertEquals(second.id,PersonalLineup.primary(a));
            assertSame(active,a.session);assertEquals(tunes,a.tunes);
            capture("tv-priority");
            press(KeyEvent.KEYCODE_BACK);
            assertNull(panel());assertSame(active,a.session);assertEquals(tunes,a.tunes);
            ChannelGuide.Channel station=StationNumbers.find(a.shown,37);
            assertNotNull(station);assertEquals("地方新闻",station.name);
            assertEquals(2,station.sources.size());
            assertEquals("https://example.org/b.m3u8",station.sources.get(0).url);
            assertNull(StationNumbers.find(a.shown,98));
        } finally { if(controller!=null)teardown(); }
    }
    @Test public void playbackNavigationAcrossDisplays() throws Exception {
        // Read the actual APK before setup installs synthetic subscription services.
        restorePackagedConfig();
        android.content.Context app=RuntimeEnvironment.getApplication();
        boolean bundled=AppConfig.hasList(app,"cn")||AppConfig.hasList(app,"hn");
        if ("Community".equals(System.getenv("KANKAN_BUILD_EDITION"))) assertFalse(bundled);
        try{
            setup("w960dp-h540dp-land-television");tvPanelRendersAndMenuDismissesIt();reviewTerms("tv-terms");teardown();
            setup("w360dp-h800dp-port");phonePanelRendersAndDismisses();reviewTerms("phone-terms");teardown();
            setup("w800dp-h360dp-land");phoneLandscape();teardown();
            setup("w320dp-h568dp-port");smallPhonePanelRendersAndDismisses();reviewTerms("small-terms");teardown();
            RuntimeEnvironment.setFontScale(1.5f);
            setup("w320dp-h568dp-port");largeTextAndEmptyGuide();reviewTerms("font-terms");teardown();
            RuntimeEnvironment.setFontScale(1f);
            setup("w960dp-h540dp-land-television");mixedInput();teardown();
            setup("w960dp-h540dp-land-television");hideAndRestoreByRemote();teardown();
            setup("w360dp-h800dp-port");automaticRegion();teardown();
            setup("w360dp-h800dp-port");quickHideAndDial();teardown();
            setup("w960dp-h540dp-land-television");easyRemoteAndDirection();teardown();
            setup("w960dp-h540dp-land-television");mixedNumberPadAndIcons(bundled);teardown();
            setup("w360dp-h800dp-port");currentStateIsAccurate();teardown();
            setup("w360dp-h800dp-port");updateSheet();teardown();
            setup("w960dp-h540dp-land-television");updateSheet();teardown();
            RuntimeEnvironment.setFontScale(1.5f);
            setup("w320dp-h568dp-port");easySmallScreen();teardown();
        }finally{if(controller!=null)teardown();RuntimeEnvironment.setFontScale(1f);}
    }
    private void focusRow(String text){focusRow(text,KeyEvent.KEYCODE_DPAD_DOWN);}
    private void focusRow(String text,int direction){
        for(int i=0;!text.equals(current().getFocus())&&i<20;i++){
            String before=current().getFocus();
            press(direction);
            if(before.equals(current().getFocus()))break;
        }
        assertEquals(text,current().getFocus());
    }
    private void sourceClasses() throws Exception {
        String row="#EXTM3U\n#EXTINF:-1 group-title=\"央视\",CCTV-3\nhttps://example.org/";
        // Replace the fixture, never connect to an operator.
        a.release();
        a.getSharedPreferences("channel_feedback",android.content.Context.MODE_PRIVATE).edit().clear().commit();
        for(String key:Node.prefs(a).getAll().keySet())if(key.startsWith("r.http."))Node.prefs(a).edit().remove(key).commit();
        Lists.put(a,"cn",(row+"nation.m3u8\n").getBytes("UTF-8"));
        Lists.put(a,"hn",(row+"mixed.m3u8\n").getBytes("UTF-8"));
        assertTrue(Lists.file(a,Lists.localId(a)).getBaseFile().delete());
        Regional.install(a,"hnyd",(row+"regional.m3u8\n").getBytes("UTF-8"));
        Regional.install(a,"migu",(row+"mobile.m3u8\n").getBytes("UTF-8"));
        Node.prefs(a).edit().putBoolean(Regional.MIGU,true).putBoolean(Regional.AUTO,false)
            .putString("profile","all").commit();
        android.net.ConnectivityManager cm=a.getSystemService(android.net.ConnectivityManager.class);
        shadowOf(cm).setActiveNetworkInfo(org.robolectric.shadows.ShadowNetworkInfo.newInstance(
                android.net.NetworkInfo.DetailedState.CONNECTED,android.net.ConnectivityManager.TYPE_WIFI,
                0,true,android.net.NetworkInfo.State.CONNECTED));
        android.net.NetworkCapabilities caps=org.robolectric.shadows.ShadowNetworkCapabilities.newInstance();
        shadowOf(caps).addTransportType(android.net.NetworkCapabilities.TRANSPORT_WIFI);
        shadowOf(cm).setNetworkCapabilities(cm.getActiveNetwork(),caps);
        assertNotNull(Node.wifi(a));
        a.reload();assertEquals(1,a.shown.size());a.choose(a.shown.get(0));settle();
        assertEquals(4,a.channel.sources.size());
        assertEquals(0,a.line);String original=a.channel.id;
        for(int i=0;i<4;i++)assertEquals(Catalog.SourceClass.values()[i],a.channel.sources.get(i).sourceClass);
        int before=a.tunes;
        // Offline HTTP history is synthetic, not evidence of real-world availability.
        for(int i=0;i<4;i++){
            int status=i==3?0:206;
            for(int n=0;n<(i==2?1:8);n++){
                android.content.SharedPreferences.Editor ed=Node.prefs(a).edit();
                Node.record(a,Node.prefs(a),ed,a.channel.sources.get(i),
                        new Playback.Result(status,new int[]{77,54,141,4000}[i],i==3?"响应超时":"HTTP 206"));
                ed.commit();
            }
        }
        ChannelGuide.played(a,a.channel.sources.get(0),1200);
        java.util.List<LineQuality.Display> labels=LineQuality.describeAll(a,a.channel.sources);
        assertTrue(labels.get(0).startup);
        assertTrue(labels.get(0).score>=0);
        assertEquals(54,labels.get(1).latencyMs);
        assertEquals(-1,labels.get(2).score);
        assertTrue(labels.get(3).detail.contains("超时"));
        if(!a.tv){
            a.quickMenu();settle();screen(Page.MENU);
            PanelSession navigator=((VsPanel.Sheet)a.chooser).getState();
            navigator.push(Page.LINES,"");settle();screen(Page.LINES);
            capture("phone-source-classes");
            Dialog sheet=a.chooser;
            Route route=current();
            tap(125,367);assertSame(sheet,a.chooser);assertSame(route,current());
            assertEquals(1,a.line);assertEquals(before+1,a.tunes);capture("phone-line-changed");
            assertSecondLineMarked();
            tap(125,367);assertEquals(before+1,a.tunes);
            tap(125,423);assertSame(sheet,a.chooser);assertEquals(2,a.line);
            tap(125,307);assertSame(sheet,a.chooser);assertEquals(0,a.line);
            assertEquals(original,a.channel.id);assertEquals(before+3,a.tunes);before=a.tunes;
            a.toggleSimple();capture("phone-lines-simple");a.toggleSimple();
            navigator.back();navigator.push(Page.HIDDEN,"");settle();screen(Page.HIDDEN);
            capture("phone-blocklist");
            assertEquals(before,a.tunes);
            a.dismissPanel();
            Node.prefs(a).edit().putBoolean(Regional.MIGU,false).commit();
            return;
        }
        press(KeyEvent.KEYCODE_MENU);focusRow("画面与声音");press(KeyEvent.KEYCODE_DPAD_CENTER);
        screen(Page.PICTURE);focusRow("切换线路");press(KeyEvent.KEYCODE_DPAD_CENTER);
        screen(Page.LINES);assertEquals("本地 · 1/4",current().getFocus());
        capture("tv-source-classes");
        press(KeyEvent.KEYCODE_DPAD_DOWN);assertEquals("全国 · 2/4",current().getFocus());
        press(KeyEvent.KEYCODE_DPAD_DOWN);assertEquals("咪咕 · 3/4",current().getFocus());
        press(KeyEvent.KEYCODE_DPAD_DOWN);assertEquals("其他 · 4/4",current().getFocus());
        assertEquals(before,a.tunes);
        press(KeyEvent.KEYCODE_DPAD_UP);press(KeyEvent.KEYCODE_DPAD_UP);press(KeyEvent.KEYCODE_DPAD_CENTER);
        screen(Page.LINES);assertEquals(1,a.line);assertEquals(before+1,a.tunes);assertEquals(original,a.channel.id);
        assertEquals("全国 · 2/4",current().getFocus());assertEquals(current().getFocus(),a.lineLabel());capture("tv-line-changed");
        assertSecondLineMarked();
        press(KeyEvent.KEYCODE_DPAD_CENTER);assertEquals(before+1,a.tunes);
        press(KeyEvent.KEYCODE_DPAD_DOWN);press(KeyEvent.KEYCODE_DPAD_CENTER);
        screen(Page.LINES);assertEquals(2,a.line);assertEquals("咪咕 · 3/4",current().getFocus());
        assertEquals(before+2,a.tunes);assertEquals(original,a.channel.id);
        press(KeyEvent.KEYCODE_BACK);screen(Page.PICTURE);
        press(KeyEvent.KEYCODE_BACK);screen(Page.MENU);
        press(KeyEvent.KEYCODE_BACK);assertNull(panel());
        Node.prefs(a).edit().putBoolean(Regional.MIGU,false).commit();
    }
    @SuppressWarnings("deprecation")
    private void updateSheet() throws Exception{
        int before=a.tunes;
        a.quickMenu();settle();
        PanelSession nav=((VsPanel.Sheet)a.chooser).getState();
        nav.push(Page.UPDATE,"");settle();
        screen(Page.UPDATE);
        assertTrue(a.updates.enabled());
        int next=a.getPackageManager().getPackageInfo(a.getPackageName(),0).versionCode+1;
        String currentVersion=a.updates.currentVersion();
        int patch=currentVersion.lastIndexOf('.')+1;
        String nextName=currentVersion.substring(0,patch)+(Integer.parseInt(currentVersion.substring(patch))+1);
        org.json.JSONObject manifest=new org.json.JSONObject().put("schema",1).put("packageName",a.getPackageName())
            .put("versionCode",next).put("versionName",nextName).put("minSdk",23)
            .put("apk",a.getPackageName()+"-"+next+".apk").put("size",9417230L)
            .put("sha256",new String(new char[64]).replace('\0','b'))
            .put("notes","演示更新说明，改善换台和竖屏搜索体验。");
        a.updates.apply(UpdatePackage.parse(manifest.toString().getBytes("UTF-8"),a.getPackageName()));
        settle();
        assertTrue(a.updates.offered());
        capture(a.tv?"tv-update-example":"phone-update-example");
        if(a.tv){
            focusRow("自动检查");
            boolean auto=a.updates.automatic();
            press(KeyEvent.KEYCODE_DPAD_CENTER);assertEquals(!auto,a.updates.automatic());
            press(KeyEvent.KEYCODE_DPAD_CENTER);assertEquals(auto,a.updates.automatic());
        }
        manifest.put("versionCode",next-1).put("apk",a.getPackageName()+"-"+(next-1)+".apk");
        if(next>1){
            a.updates.apply(UpdatePackage.parse(manifest.toString().getBytes("UTF-8"),a.getPackageName()));
            assertEquals(AppUpdates.State.CURRENT,a.updates.state);
            assertFalse(a.updates.offered());
        }
        assertEquals(before,a.tunes);
        a.dismissPanel();
    }

    private void currentStateIsAccurate() throws Exception {
        a.showChannels();settle();
        PanelSession navigator=((VsPanel.Sheet)a.chooser).getState();
        ChannelGuide.Channel current=a.channel;
        int before=a.tunes;
        assertEquals("正在播放",navigator.stationState(current).getLabel());
        assertEquals("",navigator.stationState(a.shown.get(0)).getLabel());
        navigator.tune(current);assertEquals(before,a.tunes);
        a.callback.onBuffering();
        assertEquals("缓冲中",navigator.stationState(current).getLabel());
        assertEquals(R.drawable.ic_hourglass,navigator.stationState(current).getIcon());
        capture("phone-channels-buffering");
        navigator.tune(current);assertEquals(before,a.tunes);
        a.callback.onPlaying();a.togglePlay();
        assertEquals("已暂停",navigator.stationState(current).getLabel());
        a.togglePlay();
        a.fail("直播暂时中断");
        assertEquals("播放失败",navigator.stationState(current).getLabel());
        assertEquals(R.drawable.ic_circle_alert,navigator.stationState(current).getIcon());
        capture("phone-stopped");
        navigator.tune(current);settle();
        assertEquals(before+1,a.tunes);
        assertEquals("正在播放",navigator.stationState(current).getLabel());
        a.fail(LiveEngine.FINISHED);
        assertEquals("播放已结束",navigator.stationState(current).getLabel());
        a.waitForNetwork();
        assertEquals("等待网络",navigator.stationState(current).getLabel());
        a.dismissPanel();
    }

    private void quickHideAndDial() throws Exception {
        String id=a.channel.id;
        a.player.block.performClick();settle();
        assertTrue(a.canUndoHide());assertTrue(HiddenChannels.contains(a,id));
        assertEquals("CCTV-4",a.channel.name);capture("phone-hide-undo");
        a.player.undo.performClick();settle();
        assertEquals(id,a.channel.id);assertFalse(HiddenChannels.contains(a,id));
        tap(91,33);screen(Page.DIAL);
        tap(67,395);tap(180,395);
        assertEquals("12",current().getDigits());capture("phone-dial");
        tap(293,683);assertNull(panel());assertEquals("CCTV-12",a.channel.name);
        a.toggleSimple();a.showChannels();capture("phone-easy-channels");
        tap(180,70);assertNull(panel());capture("phone-easy-player");a.toggleSimple();
    }
    private void easyRemoteAndDirection() throws Exception {
        assertTrue(a.tv);
        int before=a.tunes;
        press(KeyEvent.KEYCODE_MENU);
        focusRow("设置");press(KeyEvent.KEYCODE_DPAD_CENTER);
        focusRow("换台方向");press(KeyEvent.KEYCODE_DPAD_CENTER);
        screen(Page.DIRECTION);capture("tv-direction");
        press(KeyEvent.KEYCODE_DPAD_DOWN);press(KeyEvent.KEYCODE_DPAD_CENTER);
        assertFalse(a.upIncreases);assertEquals(before,a.tunes);
        screen(Page.DIRECTION);press(KeyEvent.KEYCODE_BACK);
        screen(Page.SETTINGS);focusRow("开机自动播放");press(KeyEvent.KEYCODE_DPAD_CENTER);
        screen(Page.BOOT);capture("tv-boot");assertFalse(TvStartup.enabled(a));
        press(KeyEvent.KEYCODE_MENU);press(KeyEvent.KEYCODE_MENU);assertNull(panel());
        press(KeyEvent.KEYCODE_DPAD_UP);assertEquals("CCTV-2",a.channel.name);
        a.setUpIncreases(true);press(KeyEvent.KEYCODE_DPAD_UP);assertEquals("CCTV-3",a.channel.name);
        int plays=a.tunes;
        a.quickMenu();settle();focusRow("设置");press(KeyEvent.KEYCODE_DPAD_CENTER);
        focusRow("长辈模式");press(KeyEvent.KEYCODE_DPAD_CENTER);
        assertTrue(a.simple);assertEquals(plays,a.tunes);capture("tv-easy-settings");
        a.dismissPanel();a.showChannels();capture("tv-easy-channels");
        press(KeyEvent.KEYCODE_BACK);press(KeyEvent.KEYCODE_MENU);
        focusRow("数字选台");press(KeyEvent.KEYCODE_DPAD_CENTER);screen(Page.DIAL);
        press(KeyEvent.KEYCODE_DPAD_CENTER);
        press(KeyEvent.KEYCODE_DPAD_RIGHT);press(KeyEvent.KEYCODE_DPAD_CENTER);
        assertEquals("12",current().getDigits());assertEquals(plays,a.tunes);
        capture("tv-easy-dial");
        press(KeyEvent.KEYCODE_DPAD_RIGHT);
        for(int i=0;i<3;i++)press(KeyEvent.KEYCODE_DPAD_DOWN);
        assertEquals("播放",current().getFocus());
        press(KeyEvent.KEYCODE_DPAD_CENTER);assertNull(panel());assertEquals("CCTV-12",a.channel.name);
        capture("tv-easy-tune");
        press(KeyEvent.KEYCODE_PROG_RED);assertTrue(a.canUndoHide());capture("tv-hide-undo");
        press(KeyEvent.KEYCODE_BACK);assertFalse(a.canUndoHide());assertEquals("CCTV-12",a.channel.name);
        a.toggleSimple();
    }
    private void mixedNumberPadAndIcons(boolean bundled) throws Exception {
        a.openDial();settle();screen(Page.DIAL);
        int before=a.tunes;
        press(KeyEvent.KEYCODE_1);press(KeyEvent.KEYCODE_NUMPAD_2);
        assertEquals("12",current().getDigits());
        press(KeyEvent.KEYCODE_DPAD_CENTER);
        assertEquals("CCTV-12",a.channel.name);assertNull(panel());
        assertEquals(before+1,a.tunes);
        a.openDial();settle();
        press(KeyEvent.KEYCODE_1);press(KeyEvent.KEYCODE_DPAD_RIGHT);press(KeyEvent.KEYCODE_DPAD_CENTER);
        assertEquals("12",current().getDigits());assertEquals(before+1,a.tunes);
        press(KeyEvent.KEYCODE_BACK);assertNull(panel());
        press(KeyEvent.KEYCODE_MENU);
        press(KeyEvent.KEYCODE_PAGE_DOWN);screen(Page.MENU);
        assertEquals(before+1,a.tunes);
        focusRow("设置");press(KeyEvent.KEYCODE_DPAD_CENTER);
        focusRow("应用图标");press(KeyEvent.KEYCODE_DPAD_CENTER);
        screen(Page.ICONS);capture("tv-icons");
        LauncherIcon initial=bundled?LauncherIcon.WINK:LauncherIcon.SUN;
        LauncherIcon alternate=bundled?LauncherIcon.SUN:LauncherIcon.WINK;
        assertEquals(initial,LauncherIcon.defaultFor(a));
        assertEquals(initial,LauncherIcon.current(a));
        assertEquals(initial.label,current().getFocus());
        LiveSession active=a.session;
        press(bundled?KeyEvent.KEYCODE_DPAD_LEFT:KeyEvent.KEYCODE_DPAD_RIGHT);
        assertEquals(alternate.label,current().getFocus());
        assertEquals(initial,LauncherIcon.current(a));
        press(KeyEvent.KEYCODE_DPAD_CENTER);
        assertEquals(alternate,LauncherIcon.current(a));capture("tv-icons-selected");
        focusRow("恢复默认图标");
        assertEquals(alternate,LauncherIcon.current(a));
        press(KeyEvent.KEYCODE_DPAD_CENTER);
        screen(Page.ICONS);
        assertEquals(initial,LauncherIcon.current(a));
        assertTrue(LauncherIcon.reconcile(a));
        assertEquals(initial,LauncherIcon.current(a));
        assertSame(active,a.session);
        assertEquals(before+1,a.tunes);
        press(KeyEvent.KEYCODE_BACK);screen(Page.SETTINGS);
        focusRow("关于"+(bundled?"看看电视":"看看TV"));press(KeyEvent.KEYCODE_DPAD_CENTER);
        screen(Page.ABOUT);capture("tv-about");assertEquals("检查更新",current().getFocus());
        focusRow("开源代码");press(KeyEvent.KEYCODE_DPAD_CENTER);
        Dialog project=org.robolectric.shadows.ShadowDialog.getLatestDialog();
        assertTrue(project!=a.chooser&&project.isShowing());
        project.dismiss();
    }
    private void easySmallScreen() throws Exception {
        a.toggleSimple();
        capture("small-easy-player");
        a.showChannels();capture("small-easy-channels");
        a.dismissPanel();a.openDial();capture("small-easy-dial");
        tap(158,365);assertEquals("2",current().getDigits());
        tap(258,528);assertNull(panel());assertEquals("CCTV-2",a.channel.name);
        a.toggleSimple();
    }
    public void tvPanelRendersAndMenuDismissesIt() throws Exception {
        assertTrue(a.tv);assertEquals(960,w);
        press(KeyEvent.KEYCODE_DPAD_CENTER);
        assertNotNull(panel());
        View window=a.chooser.getWindow().getDecorView();
        window.dispatchWindowFocusChanged(true);
        assertEquals(a.channel.id,current().getStation());
        capture("vs-panel");
        press(KeyEvent.KEYCODE_DPAD_RIGHT);screen(Page.GUIDE);capture("tv-guide");
        press(KeyEvent.KEYCODE_DPAD_LEFT);screen(Page.CHANNELS);
        assertEquals(a.channel.id,current().getStation());
        press(KeyEvent.KEYCODE_DPAD_LEFT);
        press(KeyEvent.KEYCODE_DPAD_DOWN);
        press(KeyEvent.KEYCODE_DPAD_UP);
        press(KeyEvent.KEYCODE_DPAD_UP);
        capture("tv-group");
        assertEquals("Return to favorites in the group column", "",current().getGroup());
        Dialog dialog=a.chooser;
        press(KeyEvent.KEYCODE_MENU);capture("tv-menu");
        assertSame(dialog,a.chooser);
        screen(Page.MENU);
        assertEquals("直播频道",current().getFocus());

        press(KeyEvent.KEYCODE_DPAD_DOWN);
        assertEquals("搜索频道",current().getFocus());
        capture("tv-focus");
        press(KeyEvent.KEYCODE_DPAD_CENTER);
        screen(Page.SEARCH);
        capture("tv-search");
        press(KeyEvent.KEYCODE_BACK);
        screen(Page.MENU);
        assertEquals("搜索频道",current().getFocus());
        press(KeyEvent.KEYCODE_DPAD_DOWN);
        assertEquals("节目单",current().getFocus());
        press(KeyEvent.KEYCODE_DPAD_DOWN);
        assertEquals("设置",current().getFocus());press(KeyEvent.KEYCODE_DPAD_CENTER);
        screen(Page.SETTINGS);capture("tv-settings");
        focusRow("画面与声音");
        focusRow("更多设置");
        press(KeyEvent.KEYCODE_DPAD_CENTER);screen(Page.MORE);capture("tv-more");
        press(KeyEvent.KEYCODE_DPAD_CENTER);screen(Page.LINES);capture("tv-lines");
        press(KeyEvent.KEYCODE_BACK);screen(Page.MORE);
        press(KeyEvent.KEYCODE_BACK);screen(Page.SETTINGS);
        focusRow("地区",KeyEvent.KEYCODE_DPAD_UP);
        press(KeyEvent.KEYCODE_DPAD_CENTER);screen(Page.REGION);capture("tv-region");
        press(KeyEvent.KEYCODE_DPAD_DOWN);
        press(KeyEvent.KEYCODE_DPAD_CENTER);screen(Page.PROVINCE);capture("tv-province");
        press(KeyEvent.KEYCODE_DPAD_CENTER);screen(Page.CARRIER);capture("tv-carrier");
        press(KeyEvent.KEYCODE_BACK);screen(Page.PROVINCE);
        press(KeyEvent.KEYCODE_DPAD_CENTER);screen(Page.CARRIER);
        press(KeyEvent.KEYCODE_DPAD_DOWN);press(KeyEvent.KEYCODE_DPAD_CENTER);
        screen(Page.REGION);assertEquals("41",Node.region(a));assertEquals("telecom",Node.carrier(a));
        assertFalse(Regional.auto(a));assertEquals("all",Node.profile(a));
        press(KeyEvent.KEYCODE_BACK);screen(Page.SETTINGS);
        press(KeyEvent.KEYCODE_BACK);
        screen(Page.MENU);
        assertEquals("设置",current().getFocus());
        a.callback.onQualityAvailable(true);
        a.callback.onVideoFormat("1920×1080 · 25 fps · 标称 4.5 Mbps");
        focusRow("画面与声音");
        press(KeyEvent.KEYCODE_DPAD_CENTER);screen(Page.PICTURE);capture("tv-picture");
        assertEquals("画面比例",current().getFocus());
        press(KeyEvent.KEYCODE_DPAD_DOWN);press(KeyEvent.KEYCODE_DPAD_CENTER);
        screen(Page.QUALITY);capture("tv-quality");
        press(KeyEvent.KEYCODE_DPAD_DOWN);press(KeyEvent.KEYCODE_DPAD_CENTER);
        screen(Page.QUALITY);assertEquals(StreamQuality.ORIGINAL,StreamQuality.get(a));
        press(KeyEvent.KEYCODE_BACK);screen(Page.PICTURE);assertEquals("清晰度",current().getFocus());
        focusRow("音量均衡");assertTrue(ChannelLeveler.enabled(a));
        press(KeyEvent.KEYCODE_DPAD_CENTER);assertFalse(ChannelLeveler.enabled(a));
        press(KeyEvent.KEYCODE_DPAD_CENTER);assertTrue(ChannelLeveler.enabled(a));
        focusRow("画面比例",KeyEvent.KEYCODE_DPAD_UP);
        press(KeyEvent.KEYCODE_DPAD_CENTER);screen(Page.ASPECT);capture("tv-aspect");
        press(KeyEvent.KEYCODE_DPAD_DOWN);press(KeyEvent.KEYCODE_DPAD_CENTER);
        screen(Page.ASPECT);assertEquals(PictureMode.COVER,a.pictureMode());
        press(KeyEvent.KEYCODE_BACK);screen(Page.PICTURE);assertEquals("画面比例",current().getFocus());
        press(KeyEvent.KEYCODE_BACK);screen(Page.MENU);
        press(KeyEvent.KEYCODE_MENU);assertNull(panel());
        press(KeyEvent.KEYCODE_ZOOM_OUT);assertEquals(PictureMode.FIT,a.pictureMode());
        assertEquals(1,a.tunes);
        press(KeyEvent.KEYCODE_MENU);screen(Page.MENU);
        Dialog menu=a.chooser;
        press(KeyEvent.KEYCODE_CHANNEL_UP);screen(Page.MENU);
        assertEquals("CCTV-4",a.channel.name);assertSame(menu,a.chooser);
        assertEquals(View.GONE,a.player.numberBadge.getVisibility());
        press(KeyEvent.KEYCODE_CHANNEL_DOWN);screen(Page.MENU);
        assertEquals("CCTV-3",a.channel.name);assertSame(menu,a.chooser);
        press(KeyEvent.KEYCODE_BACK);assertNull(panel());
        press(KeyEvent.KEYCODE_CHANNEL_UP);
        assertNull(panel());
        assertEquals("CCTV-4",a.channel.name);
        assertEquals(View.VISIBLE,a.player.numberBadge.getVisibility());
        assertTrue(a.player.numberBadge.getText().toString().contains("CCTV-4"));
        capture("tv-tune");
        press(KeyEvent.KEYCODE_CHANNEL_DOWN);
        assertEquals("CCTV-3",a.channel.name);
        a.showChannels();settle();press(KeyEvent.KEYCODE_NUMPAD_5);press(KeyEvent.KEYCODE_NUMPAD_ENTER);
        assertNull(panel());assertEquals("CCTV-5",a.channel.name);
    }
    public void phonePanelRendersAndDismisses() throws Exception {
        assertFalse(a.tv);assertEquals(360,w);
        capture("phone-live");
        GuideNow saved=a.guide;
        int[] play=new int[2],guide=new int[2],full=new int[2];
        a.player.toggle.getLocationInWindow(play);
        a.player.guideButton.getLocationInWindow(guide);
        a.player.maximize.getLocationInWindow(full);
        assertTrue(a.player.played.isShown());
        assertEquals(guide[1],full[1]);assertEquals(a.player.guideButton.getHeight(),a.player.maximize.getHeight());
        a.guide=null;a.render();capture("phone-no-guide");
        int[] after=new int[2];
        a.player.toggle.getLocationInWindow(after);assertArrayEquals(play,after);
        a.player.guideButton.getLocationInWindow(after);assertArrayEquals(guide,after);
        a.player.maximize.getLocationInWindow(after);assertArrayEquals(full,after);
        assertFalse(a.player.played.isShown());assertEquals("",a.player.starts.getText().toString());
        a.guide=saved;a.render();settle();
        assertTrue(a.player.played.isShown());
        assertEquals(360,a.player.surface.getWidth());assertEquals(203,a.player.surface.getHeight());
        LiveSession active=a.session;
        tap(265,32);screen(Page.SETTINGS);assertEquals(0,current().getDepth());capture("phone-gear");
        tap(133,408);screen(Page.PICTURE);capture("phone-picture");
        tap(133,339);screen(Page.ASPECT);capture("phone-aspect");
        tap(130,366);screen(Page.ASPECT);assertEquals(PictureMode.COVER,a.pictureMode());
        tap(40,243);screen(Page.PICTURE);
        press(KeyEvent.KEYCODE_BACK);screen(Page.SETTINGS);
        tap(320,243);assertNull(panel());assertSame(active,a.session);
        assertEquals(1,a.tunes);capture("phone-cover");
        assertTrue(a.player.surface.getWidth()>a.player.stage.getWidth());
        assertEquals(a.player.stage.getHeight(),a.player.surface.getHeight());
        a.setPicture(PictureMode.FIT,false);settle();
        a.callback.onBuffering();
        capture("phone-buffer");
        a.callback.onPlaying();
        tap(180,250);
        assertNotNull(panel());
        capture("vs-phone");
        tap(176,241);screen(Page.PERSONAL);capture("phone-personal");
        press(KeyEvent.KEYCODE_BACK);screen(Page.CHANNELS);
        assertEquals(w*9/16,a.player.stage.getHeight());
        tap(272,241);screen(Page.GUIDE);capture("phone-guide");
        press(KeyEvent.KEYCODE_BACK);screen(Page.CHANNELS);
        tap(224,440);
        assertEquals("CCTV-4",a.channel.name);
        assertEquals(2,a.tunes);screen(Page.CHANNELS);
        String selected=a.channel.id;
        // Select a different channel group, then return without tuning.
        tap(54,401);
        assertEquals("卫视",current().getGroup());
        assertEquals(selected,a.channel.id);
        capture("phone-group");
        tap(54,352);assertEquals("央视",current().getGroup());
        tap(180,90);
        assertNull(panel());
        assertEquals(2,a.tunes);
        tap(322,32);screen(Page.MENU);capture("menu");
        tap(312,302);assertTrue(ChannelGuide.favorite(a,a.channel.id));capture("phone-favorite");
        tap(312,302);assertFalse(ChannelGuide.favorite(a,a.channel.id));
        tap(130,537);screen(Page.SETTINGS);capture("settings");
        tap(145,305);screen(Page.REGION);capture("phone-region");
        press(KeyEvent.KEYCODE_BACK);screen(Page.SETTINGS);
        tap(140,458);screen(Page.MORE);capture("phone-more");
        tapLabel("网络检测");screen(Page.CHECKS);capture("checks");
        assertFalse(ReportSync.enabled(a));
        tap(151,394);screen(Page.CHECKS);
        assertTrue(ReportSync.enabled(a));capture("checks-on");
        tap(151,394);screen(Page.CHECKS);
        assertFalse(ReportSync.enabled(a));
        press(KeyEvent.KEYCODE_BACK);screen(Page.MORE);
        press(KeyEvent.KEYCODE_BACK);screen(Page.SETTINGS);
        press(KeyEvent.KEYCODE_BACK);screen(Page.MENU);
        tap(180,90);assertNull(panel());
        a.showChannels();settle();
        controller.pause().stop();
        assertNull(a.chooser);
        controller.restart().start().resume().visible();a.openLast();settle();
        assertNull(a.chooser);
        assertEquals("CCTV-4",a.channel.name);
        a.online=false;
        a.step(1);
        capture("offline");
        assertTrue(a.waiting);
    }
    public void smallPhonePanelRendersAndDismisses() throws Exception {
        capture("small-live");
        a.showChannels();
        capture("vs-small");
        tap(160,52);
        assertNull(panel());
        a.quickMenu();
        capture("small-menu");
        tap(140,421); screen(Page.SETTINGS);
        press(KeyEvent.KEYCODE_BACK);screen(Page.MENU);
    }
    public void hideAndRestoreByRemote() throws Exception {
        String station=a.channel.id;
        a.showChannels();settle();screen(Page.CHANNELS);
        Dialog panel=a.chooser;
        panel.getWindow().getDecorView().dispatchWindowFocusChanged(true);
        panel.dispatchKeyEvent(new KeyEvent(KeyEvent.ACTION_DOWN,KeyEvent.KEYCODE_DPAD_CENTER));
        panel.dispatchKeyEvent(new KeyEvent(0,0,KeyEvent.ACTION_DOWN,KeyEvent.KEYCODE_DPAD_CENTER,1));
        panel.dispatchKeyEvent(new KeyEvent(KeyEvent.ACTION_UP,KeyEvent.KEYCODE_DPAD_CENTER));
        settle();screen(Page.STATION);capture("tv-actions");
        press(KeyEvent.KEYCODE_DPAD_DOWN);assertEquals("屏蔽此频道",current().getFocus());
        press(KeyEvent.KEYCODE_DPAD_CENTER);
        assertTrue(HiddenChannels.contains(a,station));assertEquals(18,a.shown.size());
        assertNotEquals(station,a.channel.id);
        int plays=a.tunes;
        press(KeyEvent.KEYCODE_MENU);
        focusRow("设置");press(KeyEvent.KEYCODE_DPAD_CENTER);screen(Page.SETTINGS);
        focusRow("已屏蔽频道");press(KeyEvent.KEYCODE_DPAD_CENTER);
        screen(Page.HIDDEN);capture("tv-hidden");
        assertFalse(OfficialBlocklist.enabled(a));
        press(KeyEvent.KEYCODE_DPAD_UP);press(KeyEvent.KEYCODE_DPAD_CENTER);
        assertTrue(OfficialBlocklist.enabled(a));assertTrue(HiddenChannels.contains(a,station));
        capture("tv-blocklist");
        press(KeyEvent.KEYCODE_DPAD_DOWN);press(KeyEvent.KEYCODE_DPAD_CENTER);
        assertTrue(OfficialBlocklist.enabled(a));
        assertFalse(HiddenChannels.contains(a,station));assertEquals(19,a.shown.size());
        screen(Page.SETTINGS);press(KeyEvent.KEYCODE_DPAD_CENTER);screen(Page.HIDDEN);
        press(KeyEvent.KEYCODE_DPAD_CENTER);assertFalse(OfficialBlocklist.enabled(a));
        assertEquals(plays,a.tunes);
    }
    public void phoneLandscape() throws Exception {
        assertFalse(a.tv);
        int tunes=a.tunes;
        int height=a.player.surface.getHeight();
        tap(400,180);assertTrue(a.player.landscape.visible());capture("land-controls");
        tap(400,180);assertTrue(a.paused);capture("land-paused");
        waitMs(4500);assertTrue(a.player.landscape.visible());
        tap(400,180);assertFalse(a.paused);waitMs(4500);assertFalse(a.player.landscape.visible());
        assertEquals(tunes,a.tunes);assertEquals(height,a.player.surface.getHeight());
        tap(400,180);tap(64,324);screen(Page.CHANNELS);
        tap(700,160);assertNull(panel());
        tap(400,180);tap(704,32);screen(Page.SETTINGS);assertEquals(0,current().getDepth());
        capture("land-gear");tap(306,47);assertNull(panel());
        tap(400,180);tap(760,32);screen(Page.MENU);capture("land-menu");
        tap(146,246);screen(Page.SETTINGS);
        press(KeyEvent.KEYCODE_BACK);screen(Page.MENU);
        tap(700,180);assertNull(panel());
        a.showChannels();capture("land-list");
        Dialog sheet=a.chooser;
        Route route=current();
        tap(252,118);assertEquals("CCTV-2",a.channel.name);
        tap(252,239);assertEquals("CCTV-4",a.channel.name);
        assertEquals(tunes+2,a.tunes);assertSame(sheet,a.chooser);assertSame(route,current());
        capture("land-channel-changed");
        tap(252,178);assertEquals("CCTV-3",a.channel.name);
        assertEquals(tunes+3,a.tunes);tunes=a.tunes;
        tap(700,180);assertNull(panel());
        String id=a.channel.id;
        LiveSession session=a.session;
        tap(400,180);assertTrue(a.player.landscape.visible());
        assertEquals("退出全屏",a.player.landscape.exit.getText().toString());
        tap(746,324);
        assertEquals(android.content.pm.ActivityInfo.SCREEN_ORIENTATION_PORTRAIT,a.getRequestedOrientation());
        assertEquals(tunes,a.tunes);assertEquals(id,a.channel.id);assertSame(session,a.session);
    }
    public void largeTextAndEmptyGuide() throws Exception {
        a.guide=null;
        a.render();capture("font-live");
        assertEquals(View.GONE,a.player.timeline.getVisibility());
        assertTrue(a.player.toggle.getHeight()>=48);
        assertTrue(a.player.stage.getHeight()>=100);
        a.openPanel(LiveActivity.GUIDE);
        capture("guide-empty");
        press(KeyEvent.KEYCODE_BACK);assertNull(panel());
        a.showChannels();capture("font-list");
        int tunes=a.tunes;
        android.content.res.Configuration landscape=new android.content.res.Configuration(a.getResources().getConfiguration());
        landscape.orientation=android.content.res.Configuration.ORIENTATION_LANDSCAPE;
        a.onConfigurationChanged(landscape);settle();
        assertNull(panel());assertTrue(a.wide);
        assertEquals(tunes,a.tunes);
    }
    private void firstSync(String display,String prefix) throws Exception {
        try {
            setup(display);
            a.release();
            a.clearNumber();
            a.channel=null;
            if(signal!=null)signal.setVisibility(View.GONE);
            a.openingCatalog=true;
            a.firstCatalogSync=true;
            a.areaResolving=true;
            a.render();
            capture(prefix+"-first-sync");
            assertTrue(a.player.syncBar.isShown());
            assertTrue(a.player.syncBar.isIndeterminate());
            assertTrue(a.player.syncBar.getWidth()>0);
            assertTrue(a.player.statusChannel.isShown());
            assertEquals("首次安装，正在同步频道",a.player.statusChannel.getText().toString());
            assertEquals("正在识别地区",a.player.status.getText().toString());

            a.areaResolving=false;
            a.render();settle();
            assertTrue(a.player.syncBar.isShown());
            assertEquals("正在加载本地频道",a.player.status.getText().toString());
            a.cancelOpening();
            if(signal!=null)signal.setVisibility(View.VISIBLE);
            a.choose(a.shown.get(2));settle();
            assertTrue(a.rendering);
            assertEquals(View.GONE,a.player.syncBar.getVisibility());
            assertFalse(a.player.statusChannel.isShown());
        } finally {
            teardown();
        }
    }

    @Test public void firstSyncOnlyAppearsWhileWaitingForTheFirstChannel() throws Exception {
        firstSync("w960dp-h540dp-land-television","tv");
        firstSync("w360dp-h800dp-port","phone");
    }

    private android.net.Network attachRegionWifi(){
        android.net.ConnectivityManager cm=a.getSystemService(android.net.ConnectivityManager.class);
        shadowOf(cm).setActiveNetworkInfo(org.robolectric.shadows.ShadowNetworkInfo.newInstance(
            android.net.NetworkInfo.DetailedState.CONNECTED,android.net.ConnectivityManager.TYPE_WIFI,0,true,
            android.net.NetworkInfo.State.CONNECTED));
        android.net.Network n=cm.getActiveNetwork();
        android.net.NetworkCapabilities caps=org.robolectric.shadows.ShadowNetworkCapabilities.newInstance();
        shadowOf(caps).addTransportType(android.net.NetworkCapabilities.TRANSPORT_WIFI);
        shadowOf(cm).setNetworkCapabilities(n,caps);
        assertEquals(n,Node.wifi(a));
        return n;
    }

    private void regionChoice(String label){
        if(!a.tv){tapLabel(label);return;}
        focusRow(label,"自动识别".equals(label)?KeyEvent.KEYCODE_DPAD_UP:KeyEvent.KEYCODE_DPAD_DOWN);
        press(KeyEvent.KEYCODE_DPAD_CENTER);
    }

    @Test public void mobileSupplementRetriesInTheOpenMenuWithoutRetuning() throws Exception {
        for(String display:new String[]{"w360dp-h800dp-port","w960dp-h540dp-land-television"}){
            try{
                setup(display);
                attachRegionWifi();
                assertTrue(Regional.select(a,new Regional.Area("41","mobile"),false,Node.wifi(a),true));
                // Both screen sizes share a sandbox in one test. Simulate a fresh
                // device instead of reusing the first screen's successful retry.
                a.prefs().edit().remove("stamp.area.migu").remove("count.migu")
                    .putBoolean(Regional.MIGU,false).commit();
                assertFalse(Regional.fresh(a,"migu"));
                a.supplementJobs=new ArrayDeque<>();
                a.supplementReply="not a playlist".getBytes("UTF-8");
                int tunes=a.tunes;
                LiveSession playing=a.session;
                a.openPanel(LiveActivity.SETTINGS);settle();
                Dialog sheet=a.chooser;
                regionChoice("更多设置");screen(Page.MORE);
                regionChoice("移动咪咕");screen(Page.MORE);
                assertTrue(Regional.migu(a));assertNotNull(panelText("正在加载咪咕频道"));
                assertEquals(1,a.supplementJobs.size());
                a.supplementJobs.remove().run();settle();
                assertEquals(display,"未能加载，请重试",a.migu.note());
                assertTrue(display,a.migu.canRetry());
                assertNotNull(display,panelText("未能加载，请重试"));
                assertNotNull(display,panelText("重试咪咕"));
                a.supplementReply=("#EXTM3U\n#EXTINF:-1,体育演示\nhttps://example.org/sport.m3u8\n").getBytes("UTF-8");
                regionChoice("重试咪咕");screen(Page.MORE);
                assertEquals(1,a.supplementJobs.size());
                a.supplementJobs.remove().run();settle();
                assertNotNull(panelText("已加入频道和备用线路"));assertNull(panelText("重试咪咕"));
                assertSame(playing,a.session);assertEquals(tunes,a.tunes);
                assertSame(sheet,a.chooser);
                boolean found=false;
                for(ChannelGuide.Channel channel:a.shown)
                    if("体育演示".equals(channel.name))found=true;
                assertTrue("Show the new channel before the panel closes",found);
                a.dismissPanel();settle();
                assertSame(playing,a.session);assertEquals(tunes,a.tunes);
            }finally{
                if(controller!=null)teardown();
                Regional.invalidate();
            }
        }
    }

    private void changeRegionWhileUpdating(String display) throws Exception {
        try {
            setup(display,false,true);
            Regional.invalidate();
            android.net.Network network=attachRegionWifi();
            assertTrue(Terms.online(a));
            a.openPanel(LiveActivity.SETTINGS);settle();
            Dialog sheet=a.chooser;
            regionChoice("地区");screen(Page.REGION);
            regionChoice("运营商");screen(Page.CARRIER);
            regionChoice("电信");screen(Page.REGION);
            assertFalse(Regional.auto(a));
            assertEquals("telecom",Node.carrier(a));
            assertTrue("Keep the manual list request in flight",a.areaLoading);
            assertFalse(a.areaResolving);
            assertNotNull(panelText("电信"));
            assertNull(panelText("识别中"));
            LiveSession playing=a.session;
            int tunes=a.tunes;

            // The list worker is deliberately stalled. Switching must still start a lookup.
            regionChoice("自动识别");screen(Page.REGION);
            assertTrue(Regional.auto(a));
            assertTrue(a.areaResolving);
            assertNotNull(panelText("识别中"));
            assertEquals(1,a.lookups.size());

            // Let a real lookup reach readArea, then toggle off and back on before it returns.
            a.areaAnswer=new Regional.Area("32","unicom");
            a.beforeAreaReply=()->{
                regionChoice("自动识别");
                assertFalse(Regional.auto(a));
                assertFalse(a.areaResolving);
                regionChoice("自动识别");
                assertTrue(Regional.auto(a));
                assertTrue(a.areaResolving);
            };
            a.lookups.remove().run();settle();
            assertNull(a.beforeAreaReply);
            assertEquals("A new lookup is required after switching back on",1,a.lookups.size());
            assertNotEquals("32",Node.region(a));
            assertTrue("The obsolete callback must not clear the new lookup",a.areaResolving);

            a.areaAnswer=new Regional.Area("41","mobile");
            a.lookups.remove().run();settle();
            assertTrue(Regional.active(a,network));
            assertTrue(Regional.auto(a));
            assertFalse(a.areaResolving);
            assertNotNull(panelText("河南"));
            assertNotNull(panelText("移动"));
            assertNull(panelText("识别中"));
            assertTrue("The local list is still updating",a.areaLoading);
            assertTrue(a.lookups.isEmpty());

            // Re-enable on the same network. Its confirmed result stays visible during verification.
            regionChoice("自动识别");assertFalse(Regional.auto(a));
            regionChoice("自动识别");assertTrue(Regional.auto(a));
            assertTrue(Regional.active(a,network));
            assertNotNull(panelText("移动"));
            assertEquals(1,a.lookups.size());
            a.lookups.remove().run();settle();
            assertFalse(a.areaResolving);
            assertSame(sheet,a.chooser);
            screen(Page.REGION);
            if(a.tv)assertEquals("自动识别",current().getFocus());

            // An unsuccessful lookup must not be mistaken for a list that is still loading.
            Regional.invalidate();
            a.areaAnswer=null;
            a.refreshArea();
            a.lookups.remove().run();
            shadowOf(Looper.getMainLooper()).idle();
            assertTrue(a.areaResolving);
            assertTrue(a.lookups.isEmpty());
            waitMs(400);
            assertEquals(1,a.lookups.size());
            a.lookups.remove().run();settle();
            assertFalse(a.areaResolving);
            assertNull(panelText("识别中"));
            assertNotNull(panelText("未能识别，可手动选择省份和运营商"));
            assertSame(playing,a.session);
            assertEquals(tunes,a.tunes);

            // A returning viewer may have declined IP detection in a previous release.
            a.areas.cancel();
            Terms.choose(a,false,false);
            assertTrue(a.chooseArea("41","telecom"));
            a.render();settle();
            assertFalse(Terms.online(a));
            assertFalse(Regional.auto(a));
            assertFalse(Terms.testing(a));
            assertFalse(ReportSync.enabled(a));
            regionChoice("自动识别");
            screen(Page.REGION);
            assertSame(sheet,a.chooser);
            assertTrue(Terms.online(a));
            assertTrue(Regional.auto(a));
            assertTrue(a.areaResolving);
            assertEquals(1,a.lookups.size());
            a.areaAnswer=new Regional.Area("41","mobile");
            a.lookups.remove().run();settle();
            assertEquals("mobile",Node.carrier(a));
            assertFalse(Terms.testing(a));
            assertFalse(ReportSync.enabled(a));
            assertEquals(0,AutoReports.pending(a));
        } finally {
            teardown();
            Regional.invalidate();
        }
    }

    @Test public void phoneRegionToggleInterruptsPendingWork() throws Exception {
        changeRegionWhileUpdating("w360dp-h800dp-port");
    }
    @Test public void televisionRegionToggleInterruptsPendingWork() throws Exception {
        changeRegionWhileUpdating("w960dp-h540dp-land-television");
    }

    public void automaticRegion() throws Exception {
        android.net.Network n=attachRegionWifi();
        assertTrue(Regional.select(a,new Regional.Area("41","mobile"),true,n,true));
        a.quickMenu();settle();
        tap(130,537);screen(Page.SETTINGS);capture("auto-settings");
        tap(145,305);screen(Page.REGION);capture("auto-region");
        assertTrue(Regional.auto(a));
        assertTrue(Regional.active(a,n));
        assertFalse(a.prefs().contains("home"));
        assertEquals(1,a.tunes);
        Regional.invalidate();

        // Other builds retain the original separate IP authorization dialog.
        assertFalse(AppConfig.autoRegion(a));
        a.areas.cancel();
        Terms.choose(a,true,false);
        a.render();settle();
        Dialog sheet=a.chooser;
        regionChoice("自动识别");
        Dialog terms=org.robolectric.shadows.ShadowDialog.getLatestDialog();
        assertNotNull(terms);assertNotSame(sheet,terms);
        try {
            assertTrue(terms.isShowing());
            assertFalse(Terms.online(a));
            assertFalse(Regional.auto(a));
            assertTrue(a.lookups.isEmpty());
        } finally { terms.dismiss(); }
    }
    public void mixedInput() throws Exception {
        androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().setInTouchMode(true);
        a.dispatchKeyEvent(new KeyEvent(0,KeyEvent.KEYCODE_DPAD_CENTER));
        a.dispatchKeyEvent(new KeyEvent(0,0,KeyEvent.ACTION_DOWN,KeyEvent.KEYCODE_DPAD_CENTER,1));
        settle();screen(Page.MENU);
        a.chooser.dispatchKeyEvent(new KeyEvent(KeyEvent.ACTION_UP,KeyEvent.KEYCODE_DPAD_CENTER));
        settle();screen(Page.MENU);
        capture("tv-mixed");
        assertEquals("直播频道",current().getFocus());
        press(KeyEvent.KEYCODE_BACK);assertNull(panel());assertEquals(0,a.systemBacks);
        assertFalse(a.isFinishing());
    }
}
