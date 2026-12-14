package app.kankantv.player;

import android.app.Dialog;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.os.Looper;
import android.view.KeyEvent;
import android.view.View;
import java.io.File;
import java.io.FileOutputStream;
import java.util.HashSet;
import java.util.concurrent.TimeUnit;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.GraphicsMode;
import static org.junit.Assert.*;
import static org.robolectric.Shadows.shadowOf;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=30, qualifiers="zh-rCN-w960dp-h540dp-land-television-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
public class VsPanelTest {
    public static class OfflineActivity extends LiveActivity {
        @Override boolean autoOpen() { return false; }
        @Override boolean networkAvailable() { return false; }
        @Override LiveSession createEngine(LiveEngine.Listener events) {
            throw new AssertionError("UI tests may not start playback");
        }
    }

    @Test public void tvPanelRendersAndMenuDismissesIt() throws Exception {
        render(960,540,"vs-panel.png");
    }

    @Test @Config(qualifiers="zh-rCN-w360dp-h800dp-port-mdpi")
    public void phonePanelRendersAndDismisses() throws Exception {
        render(360,800,"vs-phone.png");
    }

    private void render(int w,int h,String filename) throws Exception {
        StringBuilder list = new StringBuilder("#EXTM3U\n");
        String[] names = {"央视", "卫视", "新闻", "电影", "少儿", "地方"};
        for (int i=0;i<18;i++) {
            String title = i<12 ? "CCTV-" + (i+1) : "地方频道 " + (i+1);
            list.append("#EXTINF:-1 group-title=\"").append(names[Math.max(0,i-12)])
                .append("\",").append(title).append("\nhttps://example.org/").append(i).append("\n");
        }
        android.content.Context app = RuntimeEnvironment.getApplication();
        Node.prefs(app).edit().putString("region","41").putString("carrier","mobile")
              .putBoolean("stationLogos",false).putBoolean("located",true).commit();
        Node.save(app,list.toString().getBytes("UTF-8"),true);
        OfflineActivity a=Robolectric.buildActivity(OfflineActivity.class).setup().get();
        assertEquals(18,a.shown.size());
        assertFalse(a.logos);
        a.channel=a.shown.get(2);
        a.setFull(true);
        a.setOverlay(false);
        a.dispatchKeyEvent(new KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_CENTER));
        a.dispatchKeyEvent(new KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_DPAD_CENTER));
        Dialog dialog=org.robolectric.shadows.ShadowDialog.getLatestDialog();
        assertNotNull("The actual remote must open the VsTV panel",dialog);
        try {
            assertTrue(dialog.isShowing());
            View v=dialog.findViewById(android.R.id.content);

            Bitmap b=Bitmap.createBitmap(w,h,Bitmap.Config.ARGB_8888);
            Canvas canvas=new Canvas(b);
            for (int pass=0;pass<5;pass++) {
                shadowOf(Looper.getMainLooper()).idleFor(100,TimeUnit.MILLISECONDS);
                v.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY),
                          View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY));
                v.layout(0,0,w,h);
                b.eraseColor(0xff112329);
                v.draw(canvas);
            }
            File png = new File(System.getProperty("java.io.tmpdir"),filename);
            try (FileOutputStream out=new FileOutputStream(png)) {
                assertTrue(b.compress(Bitmap.CompressFormat.PNG,100,out));
            }
            HashSet<Integer> colors=new HashSet<>();
            int bright=0;
            for(int x=0;x<w;x++) for(int y=0;y<h;y++){
                int pixel=b.getPixel(x,y);
                colors.add(pixel);
                if ((pixel&255)>180 && ((pixel>>8)&255)>180) bright++;
            }
            assertTrue("Panel did not draw readable labels, colors="+colors.size()+", bright="+bright,
                    colors.size()>50 && bright>400);
            dialog.dispatchKeyEvent(new KeyEvent(KeyEvent.ACTION_DOWN,KeyEvent.KEYCODE_MENU));
            dialog.dispatchKeyEvent(new KeyEvent(KeyEvent.ACTION_UP,KeyEvent.KEYCODE_MENU));
            assertFalse(dialog.isShowing());
        } finally { dialog.dismiss(); }
    }
}
