package app.kankantv.player;

import android.app.AlertDialog;
import android.content.DialogInterface;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.os.Build;
import android.os.Looper;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.EditText;
import android.widget.TextView;
import java.io.File;
import java.io.FileOutputStream;
import java.util.ArrayList;
import java.util.concurrent.TimeUnit;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.GraphicsMode;
import org.robolectric.shadows.ShadowAlertDialog;
import static org.junit.Assert.*;
import static org.robolectric.Shadows.shadowOf;

/** Exercise the native windows that sit outside the Compose player panel. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk={30,35})
@GraphicsMode(GraphicsMode.Mode.NATIVE)
public class DialogStyleTest {
    private static void inspect(View v,ArrayList<EditText> inputs){
        if(v.getVisibility()!=View.VISIBLE)return;
        if(v instanceof EditText){
            inputs.add((EditText)v);
            assertFalse(v.isSaveEnabled());
            assertTrue(v.getHeight()>=PlayerStyle.TARGET);
        }
        if(v instanceof Button){
            TextView button=(TextView)v;
            assertTrue(button.isFocusable());
            assertTrue(button.getHeight()>=PlayerStyle.TARGET);
            assertTrue(button.getWidth()>=PlayerStyle.TARGET);
            assertTrue(button.hasOnClickListeners());
            assertTrue(button.getLineCount()>=1);
            assertEquals(0,button.getLayout().getEllipsisCount(button.getLineCount()-1));
        }
        if(v instanceof ViewGroup){
            ViewGroup group=(ViewGroup)v;
            for(int i=0;i<group.getChildCount();i++)inspect(group.getChildAt(i),inputs);
        }
    }
    private static AlertDialog capture(String name,int w,int h,int fields)throws Exception{
        shadowOf(Looper.getMainLooper()).idleFor(100,TimeUnit.MILLISECONDS);
        AlertDialog dialog=ShadowAlertDialog.getLatestAlertDialog();
        assertNotNull(name,dialog);assertTrue(dialog.isShowing());
        View root=dialog.getWindow().getDecorView();
        root.measure(View.MeasureSpec.makeMeasureSpec(w,View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(h,View.MeasureSpec.AT_MOST));
        root.layout(0,0,w,root.getMeasuredHeight());
        ArrayList<EditText> inputs=new ArrayList<>();
        inspect(root,inputs);assertEquals(fields,inputs.size());
        Bitmap b=Bitmap.createBitmap(w,root.getHeight(),Bitmap.Config.ARGB_8888);
        String suffix=Build.VERSION.SDK_INT>=35?"-api35":"";
        File file=new File(System.getProperty("java.io.tmpdir"),name+suffix+".png");
        try(FileOutputStream out=new FileOutputStream(file)){
            root.draw(new Canvas(b));
            assertTrue(b.compress(Bitmap.CompressFormat.PNG,100,out));
        }finally{b.recycle();}
        return dialog;
    }
    private void windows(String prefix,int width,int height,boolean easy)throws Exception{
        TestAccess.accept(RuntimeEnvironment.getApplication());
        try(ActivityController<ProjectPageTest.LocalActivity> controller=Robolectric.buildActivity(ProjectPageTest.LocalActivity.class).setup()){
            ProjectPageTest.LocalActivity a=controller.get();
            a.simple=easy;
            for(boolean subscription:new boolean[]{false,true}){
                a.personal.edit(null,subscription);
                AlertDialog editor=capture(prefix+(subscription?"-subscription":"-add-link"),width,height,2);
                assertTrue(editor.getButton(DialogInterface.BUTTON_NEGATIVE).performClick());
                shadowOf(Looper.getMainLooper()).idle();
                assertFalse(editor.isShowing());
            }
            ProjectPage.show(a,ProjectPage.address("example/player"));
            AlertDialog project=capture(prefix+"-project",width,height,0);
            project.dismiss();assertNull(a.started);
        }
    }
    @Test @Config(qualifiers="zh-rCN-w360dp-h800dp-port-mdpi")
    public void portraitEditorAndProject()throws Exception{windows("phone",336,776,false);}
    @Test @Config(qualifiers="zh-rCN-w960dp-h540dp-land-television-mdpi")
    public void largeTvEditorAndProject()throws Exception{windows("tv",632,510,true);}
}
