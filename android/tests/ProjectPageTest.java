package app.kankantv.player;

import android.app.AlertDialog;
import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.drawable.BitmapDrawable;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageView;
import android.widget.TextView;
import com.google.zxing.BinaryBitmap;
import com.google.zxing.DecodeHintType;
import com.google.zxing.RGBLuminanceSource;
import com.google.zxing.common.HybridBinarizer;
import com.google.zxing.qrcode.QRCodeReader;
import java.net.URI;
import java.util.Collections;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.ShadowAlertDialog;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=27)
public class ProjectPageTest {
    private static final String SAMPLE = "example/player";

    public static class LocalActivity extends LiveActivity {
        Intent started;
        boolean noBrowser;
        @Override boolean autoOpen() { return false; }
        @Override boolean networkAvailable() { return false; }
        @Override void regionTask(Runnable task) { throw new AssertionError("Unexpected network task"); }
        @Override public void startActivity(Intent intent) {
            if (noBrowser) throw new ActivityNotFoundException();
            started = intent;
        }
    }

    @Test public void onlyRepositorySlugsAreAccepted() {
        URI url = URI.create(ProjectPage.address(SAMPLE));
        assertEquals("https", url.getScheme());
        assertEquals("github.com", url.getHost());
        assertEquals("/" + SAMPLE, url.getPath());
        assertNull(url.getRawUserInfo());
        assertNull(url.getRawQuery());
        assertNull(url.getRawFragment());
        String owner = new String(new char[39]).replace('\0', 'a');
        String repo = new String(new char[100]).replace('\0', 'p');
        assertFalse(ProjectPage.address(owner + "/" + repo).isEmpty());
        assertTrue(ProjectPage.address("Example-Team/player_ui-v1.1").endsWith("/Example-Team/player_ui-v1.1"));
        for (String malformed : new String[]{null, "", "example", " example/player", "example/player\n",
                url.toString(), url.getHost() + "/" + SAMPLE, "example@host/player", "example:pass@host/player",
                "-example/player", "example-/player", "exam--ple/player", "exam_ple/player", "/player",
                "example/", "example//player", "example/player/fork", "example/player?next", "example/player#readme",
                "example/player.git", "example/..", "example/.", "example/%2e%2e", "example/player\\other",
                owner + "a/player", "example/" + repo + "p"}) {
            assertEquals("", ProjectPage.address(malformed));
        }
    }

    private static View named(View v, String label) {
        if (label.equals(v.getContentDescription()) ||
                (v instanceof TextView && label.contentEquals(((TextView)v).getText()))) return v;
        if (v instanceof ViewGroup) {
            ViewGroup group = (ViewGroup)v;
            for (int i=0; i<group.getChildCount(); i++) {
                View match = named(group.getChildAt(i), label);
                if (match != null) return match;
            }
        }
        return null;
    }

    private static String decode(View root) throws Exception {
        ImageView qr = (ImageView) named(root, "项目主页二维码");
        assertNotNull(qr);
        Bitmap bitmap = ((BitmapDrawable)qr.getDrawable()).getBitmap();
        int side = bitmap.getWidth();
        assertEquals(side, bitmap.getHeight());
        int[] pixels = new int[side * side];
        bitmap.getPixels(pixels, 0, side, 0, 0, side, side);
        RGBLuminanceSource src = new RGBLuminanceSource(side, side, pixels);
        return new QRCodeReader().decode(new BinaryBitmap(new HybridBinarizer(src)),
                Collections.singletonMap(DecodeHintType.PURE_BARCODE, Boolean.TRUE)).getText();
    }

    @Test @Config(sdk={23,27,35}, qualifiers="zh-rCN-w320dp-h568dp-port-mdpi")
    public void mobileOpensOnlyOnTapAndRetainsQrWhenNoBrowserExists() throws Exception {
        try (ActivityController<LocalActivity> controller=Robolectric.buildActivity(LocalActivity.class).setup()) {
            LocalActivity a = controller.get();
            String url = ProjectPage.address(SAMPLE);
            AlertDialog before = ShadowAlertDialog.getLatestAlertDialog();
            ProjectPage.show(a, url + "?invalid");
            assertSame(before, ShadowAlertDialog.getLatestAlertDialog());
            ProjectPage.show(a, url);
            AlertDialog dialog = ShadowAlertDialog.getLatestAlertDialog();
            assertTrue(dialog.isShowing());
            try {
                View root = dialog.getWindow().getDecorView();
                assertNotNull(named(root, "项目主页"));
                assertNotNull(named(root, url));
                assertEquals(url, decode(root));
                assertNull(a.started);
                a.noBrowser = true;
                assertTrue(named(root, "在浏览器中打开").performClick());
                assertTrue(dialog.isShowing());
                assertEquals(url, decode(root));
                assertNull(a.started);
                a.noBrowser = false;
                assertTrue(named(root, url).performClick());
                assertFalse(dialog.isShowing());
                assertEquals(Intent.ACTION_VIEW, a.started.getAction());
                assertTrue(a.started.hasCategory(Intent.CATEGORY_BROWSABLE));
                assertEquals(url, a.started.getDataString());
            } finally { ProjectPage.dismiss(a); }
        }
    }

    @Test @Config(qualifiers="zh-rCN-w960dp-h540dp-land-television-mdpi")
    public void televisionScansOfflineAndClosesWithRemote() throws Exception {
        try (ActivityController<LocalActivity> controller=Robolectric.buildActivity(LocalActivity.class).setup()) {
            LocalActivity a = controller.get();
            assertTrue(a.tv);
            String url = ProjectPage.address(SAMPLE);
            ProjectPage.show(a, url);
            AlertDialog dialog = ShadowAlertDialog.getLatestAlertDialog();
            try {
                View root = dialog.getWindow().getDecorView();
                assertEquals(url, decode(root));
                assertFalse(named(root, url).isClickable());
                assertNull(named(root, "在浏览器中打开"));
                View close = named(root, "关闭");
                assertTrue(close.requestFocusFromTouch());
                close.dispatchKeyEvent(new KeyEvent(KeyEvent.ACTION_DOWN,KeyEvent.KEYCODE_DPAD_CENTER));
                close.dispatchKeyEvent(new KeyEvent(KeyEvent.ACTION_UP,KeyEvent.KEYCODE_DPAD_CENTER));
                assertFalse(dialog.isShowing());
                assertNull(a.started);
            } finally { ProjectPage.dismiss(a); }
        }
    }
}
