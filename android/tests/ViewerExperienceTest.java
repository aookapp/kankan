package app.kankantv.player;

import android.app.AlertDialog;
import android.content.Context;
import android.content.DialogInterface;
import android.content.res.Configuration;
import android.net.*;
import android.os.Looper;
import android.os.SystemClock;
import android.view.*;
import android.widget.EditText;
import java.io.IOException;
import java.util.*;
import java.util.concurrent.TimeUnit;
import org.junit.*;
import org.junit.runner.RunWith;
import org.robolectric.*;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.*;
import static org.junit.Assert.*;
import static org.robolectric.Shadows.shadowOf;

@RunWith(RobolectricTestRunner.class)
@Config(sdk={23,27,35},qualifiers="zh-rCN-w360dp-h800dp-port-mdpi")
public class ViewerExperienceTest {
    public static class Screen extends LiveActivityTest.Harness {
        final ArrayDeque<Runnable> pending=new ArrayDeque<>();
        byte[] response;
        int fetches;
        int opened=-1;
        @Override android.app.Dialog createPanel(int page) {
            opened=page;
            return super.createPanel(page);
        }
        @Override void regionTask(Runnable r){pending.add(r);}
        @Override byte[] readSubscription(Network n,String url)throws IOException {
            fetches++;
            if(response==null)throw new IOException("deliberately unavailable");
            return response;
        }
        @Override void readGuide(boolean online,boolean silent){}
        void runOne(){pending.remove().run();shadowOf(Looper.getMainLooper()).idle();}
    }

    ActivityController<Screen> owner;
    Screen a;
    @Before public void launch()throws Exception{
        Context app=RuntimeEnvironment.getApplication();
        TestAccess.accept(app);
        ConnectivityManager cm=app.getSystemService(ConnectivityManager.class);
        shadowOf(cm).setActiveNetworkInfo(ShadowNetworkInfo.newInstance(NetworkInfo.DetailedState.CONNECTED,
            ConnectivityManager.TYPE_WIFI,0,true,NetworkInfo.State.CONNECTED));
        NetworkCapabilities caps=ShadowNetworkCapabilities.newInstance();
        shadowOf(caps).addTransportType(NetworkCapabilities.TRANSPORT_WIFI);
        shadowOf(cm).setNetworkCapabilities(cm.getActiveNetwork(),caps);
        Node.prefs(app).edit().putString("profile","cn").putBoolean("quietChecks",false).commit();
        Lists.save(app,"cn",PlaybackRefreshTest.list("ABC",1),false);
        owner=Robolectric.buildActivity(Screen.class).setup();a=owner.get();
        a.openLast();
        assertEquals(1,a.plays.size());
    }
    @After public void finish(){if(owner!=null)owner.pause().stop().destroy();Node.watching=false;}
    void layout(int width,int height){
        a.player.measure(View.MeasureSpec.makeMeasureSpec(width,View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(height,View.MeasureSpec.EXACTLY));
        a.player.layout(0,0,width,height);
    }
    void key(int code){
        for(int action:new int[]{KeyEvent.ACTION_DOWN,KeyEvent.ACTION_UP})
            a.dispatchKeyEvent(new KeyEvent(action,code));
    }
    void assertVideo(int w,int h){
        View v=a.player.surface;
        assertEquals(w,v.getWidth());assertEquals(h,v.getHeight());
        assertTrue(Math.abs(v.getLeft()+v.getRight()-a.player.stage.getWidth())<=1);
        assertTrue(Math.abs(v.getTop()+v.getBottom()-a.player.stage.getHeight())<=1);
    }

    private android.graphics.Rect videoBounds(){
        View v=a.player.surface;
        return new android.graphics.Rect(a.player.stage.getLeft()+v.getLeft(),a.player.stage.getTop()+v.getTop(),
            a.player.stage.getLeft()+v.getRight(),a.player.stage.getTop()+v.getBottom());
    }
    private GuideNow schedule(boolean upcoming) throws IOException {
        long now=System.currentTimeMillis();
        java.text.SimpleDateFormat utc=new java.text.SimpleDateFormat("yyyyMMddHHmmss Z",Locale.ROOT);
        utc.setTimeZone(TimeZone.getTimeZone("UTC"));
        String begin=utc.format(new Date(now-900000)),end=utc.format(new Date(now+900000));
        String later=utc.format(new Date(now+2700000));
        String xml="<tv><channel id='A'><display-name>A</display-name></channel>"
            +"<programme channel='A' start='"+begin+"' stop='"+end+"'><title>传奇故事</title></programme>"
            +(upcoming?"<programme channel='A' start='"+end+"' stop='"+later+"'><title>金牌调解</title></programme>":"")
            +"</tv>";
        return GuideNow.parse(xml.getBytes(java.nio.charset.StandardCharsets.UTF_8),now);
    }

    private List<android.graphics.Rect> portraitBounds(int width,int height){
        PlayerStage p=a.player;
        a.render();layout(width,height);
        List<android.graphics.Rect> result=new ArrayList<>();
        for(View v:new View[]{p.surface,p.station,p.subtitle,p.timeline,p.toggle,p.guideButton,p.maximize}){
            android.graphics.Rect rect=new android.graphics.Rect(0,0,v.getWidth(),v.getHeight());
            p.offsetDescendantRectToMyCoords(v,rect);
            result.add(rect);
        }
        return result;
    }

    @Test public void guideArrivalRemovalAndChangingStationsKeepPortraitControlsStill() throws Exception {
        PlayerStage p=a.player;
        a.events.onSize(1920,1080);
        a.guide=schedule(true);
        List<android.graphics.Rect> expected=portraitBounds(360,800);
        assertEquals("传奇故事",p.subtitle.getText().toString());
        assertEquals("金牌调解",p.schedule.getText().toString());
        assertEquals(View.VISIBLE,p.timeline.getVisibility());
        assertEquals(500,p.played.getProgress(),2);
        a.guide=null;
        List<android.graphics.Rect> empty=portraitBounds(360,800);
        System.out.println("portrait guide API "+android.os.Build.VERSION.SDK_INT+" "+expected+" -> "+empty);
        assertEquals(expected,empty);
        assertFalse(p.timeline.isShown());
        assertEquals("",p.starts.getText().toString());assertEquals("",p.ends.getText().toString());
        assertEquals(0,p.played.getProgress());
        assertFalse(p.subtitle.isShown());
        a.guide=schedule(false);
        assertEquals(expected,portraitBounds(360,800));
        assertEquals(View.VISIBLE,p.timeline.getVisibility());
        assertFalse(p.next.isShown());
        a.guide=schedule(true);
        assertEquals(expected,portraitBounds(360,800));
        assertEquals(1,a.plays.size());
        a.step(1);
        assertEquals(expected,portraitBounds(360,800));
        assertFalse(p.timeline.isShown());assertFalse(p.subtitle.isShown());
        a.step(-1);
        assertEquals(expected,portraitBounds(360,800));
        assertTrue(p.timeline.isShown());assertTrue(p.next.isShown());
        assertEquals(3,a.plays.size());
    }

    @Test public void bottomControlsShareBoundsAndKeepIndependentActions() throws Exception {
        PlayerStage p=a.player;
        a.events.onSize(1920,1080);
        float previous=RuntimeEnvironment.getFontScale();
        try{
            for(boolean large:new boolean[]{false,true}){
                RuntimeEnvironment.setFontScale(large?1.5f:1f);
                a.simple=large;p.applyReadability(large?320:360);
                int width=large?320:360,height=large?568:800;
                a.guide=schedule(true);
                List<android.graphics.Rect> bounds=portraitBounds(width,height);
                android.graphics.Rect guide=bounds.get(5),full=bounds.get(6);
                System.out.println("portrait actions API "+android.os.Build.VERSION.SDK_INT+" "+guide+" / "+full);
                assertEquals(guide.top,full.top);assertEquals(guide.bottom,full.bottom);
                if(android.os.Build.VERSION.SDK_INT>=24){
                    float guideRadius=((android.graphics.drawable.GradientDrawable)p.guideButton.getBackground().getCurrent()).getCornerRadius();
                    float fullRadius=((android.graphics.drawable.GradientDrawable)p.maximize.getBackground().getCurrent()).getCornerRadius();
                    assertEquals(guide.height()/2f,guideRadius,0.51f);assertEquals(guideRadius,fullRadius,0f);
                }
                assertEquals(full.width(),full.height());assertTrue(full.height()>=48);
                assertTrue(guide.right<full.left && full.right<=width && full.bottom<=height);
                assertTrue(bounds.get(4).bottom<=guide.top);
                assertTrue(p.stage.getHeight()>=100);
                a.guide=schedule(false);
                assertEquals(bounds,portraitBounds(width,height));
                a.guide=null;
                assertEquals(bounds,portraitBounds(width,height));
            }
        }finally{RuntimeEnvironment.setFontScale(previous);}
        a.guide=schedule(true);a.simple=false;p.applyReadability(360);portraitBounds(360,800);
        assertTrue(p.guideButton.performClick());
        assertEquals(LiveActivity.GUIDE,a.opened);a.dismissPanel();
        assertTrue(p.maximize.performClick());assertTrue(a.manualLandscape);
        assertEquals(1,a.plays.size());
    }

    @Test @Config(sdk={30,35}) public void transientBarsDoNotMoveThePicture(){
        a.events.onSize(1920,1080);
        for(boolean clean:new boolean[]{false,true}){
            a.player.clean=clean;
            a.player.layoutMode(false);
            WindowInsets hidden=new WindowInsets.Builder()
                .setInsets(WindowInsets.Type.displayCutout(),android.graphics.Insets.of(0,18,0,0))
                .setInsets(WindowInsets.Type.systemBars(),android.graphics.Insets.NONE).build();
            WindowInsets shown=new WindowInsets.Builder(hidden)
                .setInsets(WindowInsets.Type.statusBars(),android.graphics.Insets.of(0,32,0,0))
                .setInsets(WindowInsets.Type.navigationBars(),android.graphics.Insets.of(0,0,0,48)).build();
            a.player.dispatchApplyWindowInsets(hidden);layout(360,800);
            android.graphics.Rect before=videoBounds();
            a.player.dispatchApplyWindowInsets(shown);layout(360,800);
            android.graphics.Rect during=videoBounds();
            System.out.println("bars API "+android.os.Build.VERSION.SDK_INT+" clean="+clean+" "+before+" -> "+during);
            assertEquals(before,during);
            assertEquals(18,a.player.getPaddingTop());
            assertEquals(0,a.player.getPaddingBottom());
            a.player.dispatchApplyWindowInsets(hidden);layout(360,800);
            assertEquals(before,videoBounds());
        }
        assertEquals(1,a.plays.size());assertEquals(0,a.releases);
    }
    @Test @Config(sdk={23,26,27}) public void legacyLayoutFlagsSurviveWindowFocusChanges(){
        int layout=View.SYSTEM_UI_FLAG_LAYOUT_STABLE|View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN|
            View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION;
        View decor=a.getWindow().getDecorView();
        System.out.println("layout flags API "+android.os.Build.VERSION.SDK_INT+" "+(decor.getSystemUiVisibility()&layout));
        assertEquals(layout,decor.getSystemUiVisibility()&layout);
        decor.setSystemUiVisibility(0);
        a.onWindowFocusChanged(true);
        assertEquals(layout,decor.getSystemUiVisibility()&layout);
        assertTrue((decor.getSystemUiVisibility()&View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY)!=0);
    }

    @Test @Config(qualifiers="zh-rCN-w800dp-h360dp-land-mdpi")
    public void landscapeOverlayAndMediaKeysKeepVideoGeometry(){
        a.events.onSize(1920,1080);
        Configuration landscape=new Configuration(a.getResources().getConfiguration());
        landscape.orientation=Configuration.ORIENTATION_LANDSCAPE;
        a.onConfigurationChanged(landscape);layout(800,360);
        android.graphics.Rect before=videoBounds();
        LiveSession same=a.session;
        a.player.stage.performClick();layout(800,360);
        assertTrue(a.player.landscape.visible());assertEquals(before,videoBounds());
        a.player.landscape.toggle.performClick();assertTrue(a.paused);
        key(KeyEvent.KEYCODE_MEDIA_PAUSE);assertTrue(a.paused);
        shadowOf(Looper.getMainLooper()).idleFor(4500,TimeUnit.MILLISECONDS);
        assertTrue(a.player.landscape.visible());
        key(KeyEvent.KEYCODE_MEDIA_PLAY);key(KeyEvent.KEYCODE_MEDIA_PLAY);assertFalse(a.paused);
        shadowOf(Looper.getMainLooper()).idleFor(4500,TimeUnit.MILLISECONDS);
        assertFalse(a.player.landscape.visible());
        assertEquals(before,videoBounds());assertSame(same,a.session);assertEquals(1,a.plays.size());
        a.showChannels();
        assertNotNull(a.chooser);
        a.onConfigurationChanged(landscape);
        assertNotNull("System bar visibility change must not close the panel",a.chooser);
        a.dismissPanel();layout(800,360);assertEquals(before,videoBounds());
        landscape.orientation=Configuration.ORIENTATION_PORTRAIT;a.onConfigurationChanged(landscape);
        assertFalse(a.player.landscape.visible());assertSame(same,a.session);
    }
    private android.widget.ImageButton control(View root, String label, int drawable) {
        ArrayList<View> matches=new ArrayList<>();
        root.findViewsWithText(matches,label,View.FIND_VIEWS_WITH_CONTENT_DESCRIPTION);
        assertEquals(label,1,matches.size());
        android.widget.ImageButton button=(android.widget.ImageButton)matches.get(0);
        assertEquals(label,drawable,shadowOf(button.getDrawable()).getCreatedFromResId());
        assertTrue(button.getWidth()>=48 && button.getHeight()>=48);
        return button;
    }
    @Test public void gearAndMenuHaveSeparateTargetsInBothOrientations(){
        LiveSession active=a.session;
        layout(360,800);
        control(a.player.heading,"设置",R.drawable.ic_settings).performClick();
        int settings=a.opened;assertNotEquals(LiveActivity.MENU,settings);a.dismissPanel();
        control(a.player.heading,"打开菜单",R.drawable.ic_menu).performClick();
        assertEquals(LiveActivity.MENU,a.opened);a.dismissPanel();
        Configuration cfg=new Configuration(a.getResources().getConfiguration());
        cfg.orientation=Configuration.ORIENTATION_LANDSCAPE;
        a.onConfigurationChanged(cfg);layout(800,360);
        a.player.landscape.reveal();layout(800,360);
        control(a.player.landscape,"设置",R.drawable.ic_settings).performClick();
        assertEquals(settings,a.opened);a.dismissPanel();
        a.player.landscape.reveal();layout(800,360);
        control(a.player.landscape,"打开菜单",R.drawable.ic_menu).performClick();
        assertEquals(LiveActivity.MENU,a.opened);a.dismissPanel();
        assertSame(active,a.session);assertEquals(1,a.plays.size());
    }
    @Test public void settingsKeyAndMenuKeyOpenDifferentPagesWithoutTuning(){
        LiveSession active=a.session;
        for(int key : new int[]{KeyEvent.KEYCODE_MENU,KeyEvent.KEYCODE_SETTINGS}){
            a.dispatchKeyEvent(new KeyEvent(KeyEvent.ACTION_DOWN,key));
            a.dispatchKeyEvent(KeyEvent.changeFlags(new KeyEvent(KeyEvent.ACTION_UP,key),KeyEvent.FLAG_CANCELED));
            assertNull(a.chooser);
        }
        key(KeyEvent.KEYCODE_MENU);assertEquals(LiveActivity.MENU,a.opened);a.dismissPanel();
        key(KeyEvent.KEYCODE_SETTINGS);assertNotNull(a.chooser);assertNotEquals(LiveActivity.MENU,a.opened);
        assertSame(active,a.session);assertEquals(1,a.plays.size());
    }

    private void assertPlainStationControl(View target,android.widget.TextView label){
        if(android.os.Build.VERSION.SDK_INT>=26)
            assertFalse("Android must not paint a full-width focus rectangle",target.getDefaultFocusHighlightEnabled());
        assertNull(target.getBackground());
        assertTrue(target.isClickable());
        assertTrue(target.getHeight()>=48);
        int normal=label.getTextColors().getDefaultColor();
        int focused=label.getTextColors().getColorForState(new int[]{android.R.attr.state_focused},normal);
        assertEquals(PlayerStyle.PEARL,normal);
        assertEquals(PlayerStyle.ACCENT,focused);
        if(target!=label)assertTrue(label.isDuplicateParentStateEnabled());
        assertTrue(target.performClick());
        assertEquals(LiveActivity.DIAL,a.opened);
        a.dismissPanel();
    }

    @Test public void stationNumberRetainsTouchAndKeyFocusWithoutAFlatBackground(){
        LiveSession session=a.session;
        layout(360,800);
        assertPlainStationControl(a.player.scope,a.player.scope);
        assertSame(session,a.session);
        Configuration config=new Configuration(a.getResources().getConfiguration());
        config.orientation=Configuration.ORIENTATION_LANDSCAPE;
        a.onConfigurationChanged(config);layout(800,360);
        a.player.landscape.reveal();layout(800,360);
        android.widget.TextView title=org.robolectric.util.ReflectionHelpers.getField(a.player.landscape,"title");
        assertPlainStationControl((View)title.getParent(),title);
        assertSame(session,a.session);assertEquals(1,a.plays.size());
    }

    @Test public void bottomRightExitsWithoutRetuningEvenWithAnExistingLastChannel() {
        a.step(1);
        assertTrue(a.hasLastChannel());
        String id=a.channel.id;
        LiveSession active=a.session;
        int count=a.plays.size(),line=a.line;
        a.enterLandscape();
        Configuration config=new Configuration(a.getResources().getConfiguration());
        config.orientation=Configuration.ORIENTATION_LANDSCAPE;
        a.onConfigurationChanged(config);layout(800,360);
        a.player.landscape.reveal();layout(800,360);
        assertEquals("退出全屏",a.player.landscape.exit.getText().toString());
        assertEquals(View.VISIBLE,a.player.landscape.exit.getVisibility());
        assertTrue(a.player.landscape.exit.performClick());
        assertFalse(a.manualLandscape);
        assertEquals(android.content.pm.ActivityInfo.SCREEN_ORIENTATION_PORTRAIT,a.getRequestedOrientation());
        assertSame(active,a.session);assertEquals(id,a.channel.id);
        assertEquals(count,a.plays.size());assertEquals(line,a.line);
        assertTrue(a.hasLastChannel());
        config.orientation=Configuration.ORIENTATION_PORTRAIT;
        a.onConfigurationChanged(config);layout(360,800);
        assertEquals(View.VISIBLE,a.player.heading.getVisibility());
        assertSame(active,a.session);
        assertEquals(id,a.channel.id);
    }

    @Test public void systemBackReturnsFromAutoLandscapeWithoutUnpausingOrFinishing(){
        Configuration config=new Configuration(a.getResources().getConfiguration());
        config.orientation=Configuration.ORIENTATION_LANDSCAPE;
        a.onConfigurationChanged(config);layout(800,360);
        assertFalse(a.manualLandscape);a.togglePlay();
        assertTrue(a.paused);
        a.onBackPressed();
        assertFalse(a.isFinishing());
        assertTrue(a.paused);
        assertEquals(android.content.pm.ActivityInfo.SCREEN_ORIENTATION_PORTRAIT,a.getRequestedOrientation());
        assertEquals("A",a.channel.name);
        assertEquals(1,a.plays.size());
    }

    @Test public void cancelledSubscriptionCannotCommitAfterDismissal(){
        a.response=PlaybackRefreshTest.list("DE",4);
        a.personal.fromPhone("测试","https://example.org/set.m3u",true);
        AlertDialog dialog=ShadowAlertDialog.getLatestAlertDialog();
        dialog.getButton(DialogInterface.BUTTON_POSITIVE).performClick();
        dialog.getButton(DialogInterface.BUTTON_NEGATIVE).performClick();
        shadowOf(Looper.getMainLooper()).idle();
        a.runOne();assertEquals(0,a.fetches);
        assertTrue(PersonalFeeds.items(a).isEmpty());assertEquals(1,a.plays.size());
    }

    @Test public void geometryAdjustsLiveWithoutReplacingTheSurfaceOrSession(){
        SurfaceView original=a.player.surface;LiveSession player=a.session;
        a.player.clean=true;a.player.layoutMode(false);
        a.events.onSize(1920,1080,1f);
        layout(360,800);assertVideo(360,203);
        key(KeyEvent.KEYCODE_TV_ZOOM_MODE);
        layout(360,800);assertVideo(1422,800);
        a.setPicture(PictureMode.STRETCH,false);
        layout(360,800);assertVideo(360,800);
        a.setPicture(PictureMode.ORIGINAL,false);
        a.events.onSize(720,576,16f/15);
        layout(360,800);assertVideo(768,576);
        a.setPicture(PictureMode.FIT,false);
        layout(360,800);assertVideo(360,270);
        a.events.onSize(720,576,64f/45);
        layout(360,800);assertVideo(360,203);
        a.rememberPicture(true);
        a.setPicture(PictureMode.CLASSIC,false);
        layout(360,800);assertVideo(360,270);
        a.player.layoutMode(true);layout(360,800);assertEquals(202,a.player.stage.getHeight());
        assertVideo(269,202);
        Configuration land=new Configuration(a.getResources().getConfiguration());
        land.orientation=Configuration.ORIENTATION_LANDSCAPE;
        a.onConfigurationChanged(land);
        layout(960,540);assertVideo(960,540);
        assertEquals(PictureMode.FIT,a.pictureMode());
        a.setPicture(PictureMode.WIDE,false);layout(960,720);assertVideo(960,540);
        land.orientation=Configuration.ORIENTATION_PORTRAIT;
        a.onConfigurationChanged(land);
        assertEquals(PictureMode.CLASSIC,a.pictureMode());
        a.rememberPicture(false);assertEquals(PictureMode.FIT,a.pictureMode());
        assertSame(original,a.player.surface);assertSame(player,a.session);
        assertEquals(1,a.plays.size());assertEquals(0,a.releases);
    }

    private void fingers(long at,int action,float distance){
        boolean single=action==MotionEvent.ACTION_DOWN||action==MotionEvent.ACTION_UP;
        int n=single?1:2;
        MotionEvent.PointerProperties[] props=new MotionEvent.PointerProperties[n];
        MotionEvent.PointerCoords[] points=new MotionEvent.PointerCoords[n];
        for(int i=0;i<n;i++){
            props[i]=new MotionEvent.PointerProperties();props[i].id=i;props[i].toolType=MotionEvent.TOOL_TYPE_FINGER;
            points[i]=new MotionEvent.PointerCoords();points[i].x=i==0?60:60+distance;
            points[i].y=90;points[i].pressure=1;
        }
        MotionEvent e=MotionEvent.obtain(at,at+action,action,n,props,points,0,0,1,1,0,0,InputDevice.SOURCE_TOUCHSCREEN,0);
        a.player.stage.dispatchTouchEvent(e);e.recycle();
    }
    private void pinch(int from,int to){
        long t=SystemClock.uptimeMillis();
        fingers(t,MotionEvent.ACTION_DOWN,0);
        fingers(t,MotionEvent.ACTION_POINTER_DOWN|(1<<MotionEvent.ACTION_POINTER_INDEX_SHIFT),from);
        fingers(t,MotionEvent.ACTION_POINTER_UP|(1<<MotionEvent.ACTION_POINTER_INDEX_SHIFT),to);
        fingers(t,MotionEvent.ACTION_UP,0);
        shadowOf(Looper.getMainLooper()).idleFor(750,TimeUnit.MILLISECONDS);
    }
    @Test public void pinchCannotAlsoTuneOrOpenThePanel(){
        layout(360,800);
        pinch(70,200);assertEquals(PictureMode.COVER,a.pictureMode());
        pinch(80,87);assertEquals(PictureMode.COVER,a.pictureMode());
        pinch(180,96);assertEquals(PictureMode.FIT,a.pictureMode());
        assertEquals(1,a.plays.size());assertNull(a.chooser);
    }

    @Test public void lastChannelTogglesSuccessesAndIgnoresLateCallbacks(){
        assertFalse(a.hasLastChannel());
        LiveEngine.Listener old=a.events;
        a.rememberPicture(true);a.setPicture(PictureMode.COVER,false);
        a.step(1);assertEquals("B",a.channel.name);assertEquals(PictureMode.FIT,a.pictureMode());
        old.onVideoFormat("stale");old.onQualityAvailable(true);old.onSize(160,120,1f);
        assertFalse(a.multiQuality);assertTrue(a.videoDescription().isEmpty());
        a.events.onVideoFormat("1920×1080");a.events.onQualityAvailable(true);
        a.selectQuality(StreamQuality.ORIGINAL);
        assertEquals("1920×1080",a.videoDescription());assertEquals(2,a.plays.size());
        assertEquals(StreamQuality.ORIGINAL,StreamQuality.get(a));
        assertTrue(a.hasLastChannel());
        key(KeyEvent.KEYCODE_LAST_CHANNEL);assertEquals("A",a.channel.name);
        assertEquals(PictureMode.COVER,a.pictureMode());
        key(KeyEvent.KEYCODE_LAST_CHANNEL);assertEquals("B",a.channel.name);assertEquals(4,a.plays.size());
    }

    private EditText address(View view){
        if(view instanceof EditText)return (EditText)view;
        if(view instanceof ViewGroup){
            ViewGroup group=(ViewGroup)view;
            for(int i=0;i<group.getChildCount();i++){EditText result=address(group.getChildAt(i));if(result!=null)return result;}
        }
        return null;
    }
    @Test public void pastePlaysOnceAndNeverAddsPersonalEntriesToReports() throws Exception {
        a.personal.edit(null,false);
        AlertDialog add=ShadowAlertDialog.getLatestAlertDialog();
        EditText url=address(add.getWindow().getDecorView());
        url.setText("https://example.org/manual.m3u8");
        add.getButton(DialogInterface.BUTTON_POSITIVE).performClick();a.runOne();
        assertFalse(add.isShowing());assertEquals(0,a.fetches);
        assertEquals(2,a.plays.size());assertEquals("https://example.org/manual.m3u8",a.plays.get(1));
        assertTrue(a.channel.personal);assertEquals("我的频道",a.channel.group);
        assertEquals(4,a.all.size());assertEquals(3,Node.load(a).size());
        String personal=a.channel.sources.get(0).id;
        for(Catalog.Entry row:Node.load(a))assertNotEquals(personal,row.id);
        assertFalse(Node.ranked(a).contains("manual.m3u8"));
        PersonalFeeds.Item saved=PersonalFeeds.items(a).get(0);
        a.personal.remove(saved);
        ShadowAlertDialog.getLatestAlertDialog().getButton(DialogInterface.BUTTON_POSITIVE).performClick();
        shadowOf(Looper.getMainLooper()).idle();
        assertTrue(PersonalFeeds.items(a).isEmpty());assertFalse(a.channel.personal);
    }
    @Test public void phoneProposalRequiresConfirmationAndCacheSurvivesRefreshFailure() throws Exception {
        String source="https://example.org/playlist.m3u";
        a.personal.fromPhone("本地测试",source,true);
        AlertDialog dialog=ShadowAlertDialog.getLatestAlertDialog();
        assertEquals(0,a.fetches);assertTrue(a.pending.isEmpty());assertTrue(PersonalFeeds.items(a).isEmpty());
        dialog.getButton(DialogInterface.BUTTON_NEGATIVE).performClick();
        shadowOf(Looper.getMainLooper()).idle();
        assertTrue(a.pending.isEmpty());assertTrue(PersonalFeeds.items(a).isEmpty());
        a.personal.fromPhone("本地测试",source,true);a.response=PlaybackRefreshTest.list("DA",2);
        ShadowAlertDialog.getLatestAlertDialog().getButton(DialogInterface.BUTTON_POSITIVE).performClick();a.runOne();
        assertFalse(ShadowAlertDialog.getLatestAlertDialog().getButton(DialogInterface.BUTTON_NEGATIVE).isEnabled());
        a.runOne();
        assertEquals(1,a.fetches);assertEquals(1,a.plays.size());assertEquals(5,a.shown.size());
        PersonalFeeds.Item saved=PersonalFeeds.items(a).get(0);
        a.personal.play(saved);assertTrue(a.channel.personal);assertEquals("D",a.channel.name);
        assertEquals(2,a.plays.size());
        a.response=null;a.personal.refresh(saved);a.runOne();
        assertEquals(2,PersonalFeeds.playback(a).size());assertEquals(2,a.plays.size());
        a.response=PlaybackRefreshTest.list("DE",3);a.personal.refreshSaved();a.runOne();
        assertEquals(2,a.plays.size());assertEquals("D",a.channel.name);
        a.step(1);assertEquals("E",a.channel.name);
        assertEquals("https://example.org/E3.m3u8",a.plays.get(2));
        a.response=PlaybackRefreshTest.list("XY",4);a.personal.refreshSaved();
        owner.pause().stop();a.runOne();assertEquals(3,a.fetches);
        assertEquals("D",PersonalFeeds.playback(a).get(0).name);
        owner.restart().start().resume().visible();
    }
}
