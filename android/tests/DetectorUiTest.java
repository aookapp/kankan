package app.kankantv.player;

import android.app.AlertDialog;
import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Rect;
import android.net.ConnectivityManager;
import android.net.NetworkCapabilities;
import android.net.NetworkInfo;
import android.os.Build;
import android.os.Looper;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.Switch;
import android.widget.EditText;
import android.widget.ScrollView;
import android.widget.TextView;
import java.io.File;
import java.io.FileOutputStream;
import java.util.concurrent.TimeUnit;
import org.json.JSONObject;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.GraphicsMode;
import org.robolectric.shadows.ShadowAlertDialog;
import org.robolectric.shadows.ShadowNetworkCapabilities;
import org.robolectric.shadows.ShadowNetworkInfo;
import org.robolectric.util.ReflectionHelpers;
import static org.junit.Assert.*;
import static org.robolectric.Shadows.shadowOf;

/** Exercise the actual detector activity. No network requests or device permissions. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk={30,35})
@GraphicsMode(GraphicsMode.Mode.NATIVE)
public class DetectorUiTest {
    private Context app;
    private AppConfig previous;
    private static final String TEST_LOCATION="示例接收地";

    private void configure(boolean service)throws Exception{
        JSONObject config=new JSONObject().put("subscriptionBase","https://feed.example.org");
        if(service)config.put("serviceBase","https://quality.example.org").put("serviceLocation",TEST_LOCATION);
        ReflectionHelpers.setStaticField(AppConfig.class,"loaded",ReflectionHelpers.callConstructor(
                AppConfig.class,ReflectionHelpers.ClassParameter.from(JSONObject.class,config)));
        TestAccess.accept(app);
    }

    @SuppressWarnings("deprecation")
    @Before public void authorize()throws Exception{
        app=RuntimeEnvironment.getApplication();
        previous=ReflectionHelpers.getStaticField(AppConfig.class,"loaded");
        configure(true);
        // A simulated cellular-only transport prevents any test from sending measurements.
        ConnectivityManager cm=app.getSystemService(ConnectivityManager.class);
        shadowOf(cm).setActiveNetworkInfo(ShadowNetworkInfo.newInstance(NetworkInfo.DetailedState.CONNECTED,
                ConnectivityManager.TYPE_MOBILE,0,true,NetworkInfo.State.CONNECTED));
        NetworkCapabilities caps=ShadowNetworkCapabilities.newInstance();
        shadowOf(caps).addTransportType(NetworkCapabilities.TRANSPORT_CELLULAR);
        shadowOf(cm).setNetworkCapabilities(cm.getActiveNetwork(),caps);
        assertNull(Node.wifi(app));
    }

    @After public void restore(){
        ReflectionHelpers.setStaticField(AppConfig.class,"loaded",previous);
    }

    @Test @Config(qualifiers="zh-rCN-w360dp-h800dp-port-mdpi")
    public void firstLaunchShowsOneQualitySwitchWithoutSetupOrManualUpload() throws Exception {
        try(ActivityController<MainActivity> controller=Robolectric.buildActivity(MainActivity.class).setup()){
            MainActivity a=controller.get();
            capture(a,360,800,"phone");
            assertFalse(a.tv);
            assertTrue(a.findRegion.getWidth()<a.pickProfile.getWidth());
            assertEquals(View.VISIBLE,a.auto.getVisibility());
            assertSyncCard(a);
            assertOff(a);
            reveal(a.syncToggle);
            capture(a,360,800,"phone-sync");
        }
    }

    @Test @Config(qualifiers="zh-rCN-w360dp-h800dp-port-mdpi")
    public void toggleIsImmediatePersistsAndNeverOpensAnotherDialog()throws Exception{
        try(ActivityController<MainActivity> controller=Robolectric.buildActivity(MainActivity.class).setup()){
            MainActivity a=controller.get();
            capture(a,360,800,"sync-off");
            assertEquals(0,Node.report(a,a.entries).length());
            reveal(a.syncToggle);
            assertOff(a);
            a.syncToggle.setChecked(true);
            assertFalse(ReportSync.enabled(a));
            shadowOf(Looper.getMainLooper()).idleFor(3200,TimeUnit.MILLISECONDS);
            assertOff(a);
            assertTrue(a.syncToggle.performClick());
            settle();
            assertOn(a);
            capture(a,360,800,"sync-on");
        }
        try(ActivityController<MainActivity> controller=Robolectric.buildActivity(MainActivity.class).setup()){
            MainActivity a=controller.get();
            settle();
            assertOn(a);
            assertTrue(a.syncToggle.performClick());
            settle();
            assertOff(a);
            assertEquals(0,AutoReports.pending(a));
        }
    }

    @Test @Config(qualifiers="zh-rCN-w360dp-h800dp-port-mdpi")
    public void playbackOnlyDoesNotGrantSharing() throws Exception {
        Terms.choose(app,false,false);
        try(ActivityController<MainActivity> controller=Robolectric.buildActivity(MainActivity.class).setup()){
            MainActivity a=controller.get();
            capture(a,360,800,"play-only");
            assertFalse(Terms.testing(a));
            assertTrue(a.syncToggle.isShown());
            if(a.syncToggle.isEnabled())assertTrue(a.syncToggle.performClick());
            settle();
            assertOff(a);
            assertFalse(Terms.testing(a));
            assertTrue(a.syncStatus.getText().toString().contains("本机测速"));
        }
    }

    @Test @Config(qualifiers="zh-rCN-w360dp-h800dp-port-mdpi")
    public void noReceiverLeavesOnlyLocalControls()throws Exception{
        configure(false);
        assertTrue(AppConfig.service(app).isEmpty());
        try(ActivityController<MainActivity> controller=Robolectric.buildActivity(MainActivity.class).setup()){
            MainActivity a=controller.get();
            capture(a,360,800,"local-only");
            assertTrue(a.full.isShown());
            assertEquals(View.GONE,a.syncToggle.getVisibility());
            assertEquals(View.GONE,a.syncStatus.getVisibility());
            assertOff(a);
        }
    }

    @Test @Config(qualifiers="zh-rCN-w360dp-h800dp-port-mdpi")
    public void savedLegacyDestinationDoesNotReopenPrivateFormOrEnableSharing()throws Exception{
        Node.prefs(app).edit().putString("sync.host","https://legacy.example.org")
            .putString("region","41").putString("carrier","mobile").putString("profile","all").commit();
        try(ActivityController<MainActivity> controller=Robolectric.buildActivity(MainActivity.class).setup()){
            MainActivity a=controller.get();
            capture(a,360,800,"upgrade");
            assertSyncCard(a);
            assertOff(a);
        }
    }

    @Test @Config(qualifiers="zh-rCN-w320dp-h568dp-port-mdpi")
    public void largeTextStacksActionsAndKeepsStatusReachable() throws Exception {
        float scale=RuntimeEnvironment.getFontScale();
        RuntimeEnvironment.setFontScale(1.6f);
        try(ActivityController<MainActivity> controller=Robolectric.buildActivity(MainActivity.class).setup()){
            MainActivity a=controller.get();
            ScrollView scroll=capture(a,320,568,"small");
            assertTrue(scroll.canScrollVertically(1));
            assertEquals(a.pickProfile.getWidth(),a.findRegion.getWidth());
            assertSyncCard(a);
            assertTrue(a.syncToggle.requestFocusFromTouch());
            reveal(a.syncToggle);
            capture(a,320,568,"small-sync");
            assertTrue(a.syncToggle.performClick());
            settle();
            assertOn(a);
            capture(a,320,568,"small-sync-on");
            assertTrue(a.syncToggle.performClick());
            settle();
            assertOff(a);
        }finally{
            RuntimeEnvironment.setFontScale(scale);
        }
    }

    @Test @Config(qualifiers="zh-rCN-w960dp-h540dp-land-television-mdpi")
    public void tvFocusAndReadableReport() throws Exception {
        Context app=RuntimeEnvironment.getApplication();
        SharedPreferences prefs=Node.prefs(app);
        prefs.edit().putString("region","41").putString("carrier","mobile").putString("profile","all").commit();
        Catalog.Entry first=Node.load(app).get(0);
        JSONObject result=new JSONObject().put("time",System.currentTimeMillis()).put("ok",true)
            .put("status",206).put("reason","HTTP 206").put("responseMs",128).put("samples",2).put("passes",1);
        prefs.edit().putString(Node.resultKey(app,first.id),result.toString()).commit();
        try(ActivityController<MainActivity> controller=Robolectric.buildActivity(MainActivity.class).setup()){
            MainActivity a=controller.get();
            capture(a,960,540,"tv");
            assertTrue(a.tv);
            assertEquals(View.GONE,a.auto.getVisibility());
            assertSyncCard(a);
            assertEquals("1",a.good.getText().toString());
            assertEquals(a.full.getId(),a.pickProfile.getNextFocusLeftId());
            assertTrue(a.pickProfile.requestFocusFromTouch());
            assertEquals(PlayerStyle.INK,a.pickProfile.getCurrentTextColor());
            assertTrue(a.syncToggle.requestFocusFromTouch());
            reveal(a.syncToggle);
            capture(a,960,540,"tv-sync");
            assertOff(a);
            pressCenter(a.syncToggle);
            assertOn(a);
            capture(a,960,540,"tv-sync-on");
            pressCenter(a.syncToggle);
            assertOff(a);
            a.report();
            AlertDialog report=ShadowAlertDialog.getLatestAlertDialog();
            assertTrue(report.isShowing());
            ViewGroup row=(ViewGroup)report.getListView().getAdapter().getView(0,null,report.getListView());
            assertTrue(((TextView)row.getChildAt(0)).getText().toString().contains("HTTP 206"));
            assertTrue(((TextView)row.getChildAt(1)).getText().toString().contains("128 ms"));
            report.dismiss();
        }
    }

    @Test public void canExportWithoutPriorDetection() throws Exception {
        try(ActivityController<MainActivity> controller=Robolectric.buildActivity(MainActivity.class).setup()){
            MainActivity a=controller.get();
            assertEquals(0,Node.report(a,a.entries).length());
            java.util.ArrayList<View> views=new java.util.ArrayList<>();
            a.getWindow().getDecorView().findViewsWithText(views,"导出播放列表",View.FIND_VIEWS_WITH_TEXT);
            assertEquals(1,views.size());
            assertTrue(views.get(0).performClick());
            AlertDialog confirm=ShadowAlertDialog.getLatestAlertDialog();
            assertTrue(confirm.isShowing());
            confirm.dismiss();
        }
    }

    private static void settle(){
        shadowOf(Looper.getMainLooper()).idleFor(100,TimeUnit.MILLISECONDS);
    }

    private static void reveal(View control){
        control.requestRectangleOnScreen(new Rect(0,0,control.getWidth(),control.getHeight()),true);
        settle();
        Rect visible=new Rect();
        assertTrue(control.getGlobalVisibleRect(visible));
        assertEquals(control.getHeight(),visible.height());
    }

    private static void pressCenter(View control){
        for(int action:new int[]{KeyEvent.ACTION_DOWN,KeyEvent.ACTION_UP})
            control.dispatchKeyEvent(new KeyEvent(action,KeyEvent.KEYCODE_DPAD_CENTER));
        settle();
    }

    private static void assertSyncCard(MainActivity a){
        java.util.ArrayList<View> controls=new java.util.ArrayList<>();
        a.getWindow().getDecorView().findViewsWithText(controls,"自动共享线路质量",View.FIND_VIEWS_WITH_TEXT);
        assertEquals(1,controls.size());
        assertSame(a.syncToggle,controls.get(0));
        assertTrue(a.syncToggle.isShown());
        assertEquals("自动共享线路质量",a.syncToggle.getText().toString());
        assertTrue(a.syncStatus.isShown());
        assertFalse(a.syncStatus.getText().toString().trim().isEmpty());
        assertTrue(a.syncToggle.isFocusable());
        assertTrue(a.syncToggle.isClickable());
        assertTrue(a.syncToggle.getHeight()>=a.dp(48)&&a.syncToggle.getWidth()>=a.dp(48));
    }

    private static void assertNoDialogOrSend(){
        AlertDialog dialog=ShadowAlertDialog.getLatestAlertDialog();
        assertFalse(dialog!=null&&dialog.isShowing());
        assertFalse(Node.busy||Node.syncing);
    }

    private static void assertOn(MainActivity a){
        assertTrue(a.syncToggle.isChecked());
        assertTrue(ReportSync.enabled(a));
        assertNoDialogOrSend();
    }

    private static void assertOff(MainActivity a){
        assertFalse(ReportSync.enabled(a));
        if(a.syncToggle!=null)assertFalse(a.syncToggle.isChecked());
        assertNoDialogOrSend();
    }

    private static void assertNoSetupForms(View v){
        if(v.getVisibility()!=View.VISIBLE)return;
        assertFalse(v instanceof EditText);
        if(v instanceof TextView){
            String text=((TextView)v).getText().toString();
            for(String term:new String[]{"家庭设置","家庭模式","家庭专用","写入令牌","自定义接收服务","绑定家庭",
                    "社区投稿","切换到社区","同步设置","同步说明","legacy.example.org","quality.example.org",TEST_LOCATION})
                assertFalse("Unexpected setting: "+term,text.contains(term));
            if(v.isClickable())assertFalse("Unexpected manual upload",text.contains("上传"));
        }
        if(v instanceof ViewGroup){
            ViewGroup group=(ViewGroup)v;
            for(int i=0;i<group.getChildCount();i++)assertNoSetupForms(group.getChildAt(i));
        }
    }

    private ScrollView capture(MainActivity a,int width,int height,String name) throws Exception {
        ViewGroup content=a.findViewById(android.R.id.content);
        ScrollView scroll=(ScrollView)content.getChildAt(0);
        shadowOf(Looper.getMainLooper()).idleFor(80,TimeUnit.MILLISECONDS);
        scroll.measure(View.MeasureSpec.makeMeasureSpec(width,View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(height,View.MeasureSpec.EXACTLY));
        scroll.layout(0,0,width,height);
        assertNoSetupForms(scroll);
        save(scroll,name);
        assertControls(scroll,a.dp(48));
        return scroll;
    }

    private static void save(View view,String name)throws Exception{
        String suffix=Build.VERSION.SDK_INT==30?"":"-api"+Build.VERSION.SDK_INT;
        File file=new File(System.getProperty("java.io.tmpdir"),"detector-"+name+suffix+".png");
        Bitmap b=Bitmap.createBitmap(view.getWidth(),view.getHeight(),Bitmap.Config.ARGB_8888);
        try(FileOutputStream out=new FileOutputStream(file)){
            Canvas canvas=new Canvas(b);
            canvas.translate(-view.getScrollX(),-view.getScrollY());
            view.draw(canvas);
            assertTrue(b.compress(Bitmap.CompressFormat.PNG,100,out));
        }finally{
            b.recycle();
        }
    }

    private void assertControls(View v,int minimum){
        if(v.getVisibility()!=View.VISIBLE)return;
        if(v instanceof Button){
            TextView t=(TextView)v;
            String message=t.getText().toString();
            assertTrue(message,t.getHeight()>=minimum&&t.getWidth()>=minimum);
            assertTrue(message,t.isFocusable());
            assertTrue("Lost action: "+message,t.hasOnClickListeners() || t instanceof Switch);
            assertTrue(message,t.getLineCount()>0);
            assertEquals(message,0,t.getLayout().getEllipsisCount(t.getLineCount()-1));
            assertTrue(message,t.getLayout().getHeight()<=t.getHeight()-t.getPaddingTop()-t.getPaddingBottom());
        }
        if(v instanceof ViewGroup){
            ViewGroup group=(ViewGroup)v;
            for(int i=0;i<group.getChildCount();i++)assertControls(group.getChildAt(i),minimum);
        }
    }
}
