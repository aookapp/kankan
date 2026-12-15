package app.kankantv.player;

import android.app.AlertDialog;
import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.content.pm.ApplicationInfo;
import android.graphics.Bitmap;
import android.graphics.drawable.BitmapDrawable;
import android.os.Bundle;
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
import static org.robolectric.Shadows.shadowOf;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=27)
public class ProjectPageTest {
    private static final String SAMPLE = "example/player";
    private static final String META = "app.kankantv.player.PUBLIC_FAMILY_PAGE";
    private static final String WEBSITE = "https://example.org/";
    private static final String FAMILY = WEBSITE + "family/";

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

    @Test public void familyAddressOnlyAcceptsThePublicPageAtItsCanonicalPath() {
        assertEquals(FAMILY,ProjectPage.familyAddress(FAMILY));
        String subdomain="https://watch-2.example.org/family/";
        assertEquals(subdomain,ProjectPage.familyAddress(subdomain));
        String label=new String(new char[63]).replace('\0','a');
        String longest=label+"."+label+"."+label+"."+label.substring(2);
        String limit="https://"+longest+"/family/";
        assertEquals(limit,ProjectPage.familyAddress(limit));
        for(String host:new String[]{"localhost","127.0.0.1","192.168.0.1","[::1]","[2001:db8::1]",
                "1.2.3.4","example.1","example.c","EXAMPLE.org","example.org.","example..org",
                "example.org:443","example.org:","guest@example.org","@example.org","example.org@other.org",
                "guest:pass@example.org","-bad.example.org","bad-.org","bad_host.org","例子.org",
                "example%2eorg",label+"x.org",longest+"x"}) {
            assertEquals("",ProjectPage.familyAddress("https://"+host+"/family/"));
        }
        for(String suffix:new String[]{"local","localhost","internal","lan","home","home.arpa","arpa","invalid",
                "test","onion","example","corp","intranet","private","localdomain"}) {
            assertEquals("",ProjectPage.familyAddress("https://device."+suffix+"/family/"));
        }
        for(String value:new String[]{null,"",WEBSITE,"http://example.org/family/","HTTPS://example.org/family/",
                " "+FAMILY,FAMILY+" ",FAMILY+"\n",FAMILY+"?",FAMILY+"?v=1",FAMILY+"#",FAMILY+"#page",
                WEBSITE+"family",WEBSITE+"Family/",WEBSITE+"other/../family/",WEBSITE+"%66amily/",
                WEBSITE+"/family/",WEBSITE+"family//",WEBSITE+"family/download.apk",WEBSITE+"x\\family/"}) {
            assertEquals("",ProjectPage.familyAddress(value));
        }
    }

    private static ApplicationInfo application(LocalActivity a) {
        return shadowOf(a.getPackageManager()).getInternalMutablePackageInfo(a.getPackageName()).applicationInfo;
    }

    private static void enablePages(LocalActivity a) {
        ApplicationInfo info=application(a);
        info.metaData=new Bundle();
        info.metaData.putString(META,FAMILY);
        assertEquals(FAMILY,ProjectPage.familyUrl(a));
        assertEquals(WEBSITE,ProjectPage.websiteUrl(a));
    }

    @Test public void missingOrInvalidMetadataShowsNothingAndCannotBypassRepositoryValidation() {
        try (ActivityController<LocalActivity> controller=Robolectric.buildActivity(LocalActivity.class).setup()) {
            LocalActivity a=controller.get();
            AlertDialog before=ShadowAlertDialog.getLatestAlertDialog();
            ApplicationInfo info=application(a);
            info.metaData=null;
            assertEquals("",ProjectPage.familyUrl(a));
            assertEquals("",ProjectPage.websiteUrl(a));
            ProjectPage.showFamily(a);
            info.metaData=new Bundle();
            info.metaData.putString(META,FAMILY+"?next");
            assertEquals("",ProjectPage.familyUrl(a));
            assertEquals("",ProjectPage.websiteUrl(a));
            ProjectPage.showWebsite(a);
            enablePages(a);
            ProjectPage.show(a,FAMILY);
            ProjectPage.show(a,WEBSITE);
            assertSame(before,ShadowAlertDialog.getLatestAlertDialog());
            assertNull(a.started);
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
        return decode(root,"项目主页");
    }

    private static String decode(View root, String title) throws Exception {
        ImageView qr = (ImageView) named(root, title+"二维码");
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
    public void publicPagesNeedAnExplicitBrowserTapOnMobile() throws Exception {
        try (ActivityController<LocalActivity> controller=Robolectric.buildActivity(LocalActivity.class).setup()) {
            LocalActivity a=controller.get();
            enablePages(a);
            for(boolean family:new boolean[]{true,false}){
                a.started=null;
                String title=family?"看看电视公益版":"看看TV 官网";
                String url=family?FAMILY:WEBSITE;
                if(family)ProjectPage.showFamily(a);else ProjectPage.showWebsite(a);
                AlertDialog dialog=ShadowAlertDialog.getLatestAlertDialog();
                try {
                    View root=dialog.getWindow().getDecorView();
                    assertNotNull(named(root,title));
                    assertEquals(url,decode(root,title));
                    assertNull(a.started);
                    a.noBrowser=true;
                    assertTrue(named(root,"在浏览器中打开").performClick());
                    assertTrue(dialog.isShowing());
                    assertNull(a.started);
                    a.noBrowser=false;
                    assertTrue(named(root,"在浏览器中打开").performClick());
                    assertFalse(dialog.isShowing());
                    assertEquals(Intent.ACTION_VIEW,a.started.getAction());
                    assertTrue(a.started.hasCategory(Intent.CATEGORY_BROWSABLE));
                    assertEquals(url,a.started.getDataString());
                } finally {ProjectPage.dismiss(a);}
            }
        }
    }

    @Test @Config(qualifiers="zh-rCN-w960dp-h540dp-land-television-mdpi")
    public void televisionShowsOnlyTheOfflinePublicPageCodeAndCloseAction() throws Exception {
        try (ActivityController<LocalActivity> controller=Robolectric.buildActivity(LocalActivity.class).setup()) {
            LocalActivity a=controller.get();
            assertTrue(a.tv);
            enablePages(a);
            for(boolean family:new boolean[]{true,false}){
                String title=family?"看看电视公益版":"看看TV 官网";
                String url=family?FAMILY:WEBSITE;
                if(family)ProjectPage.showFamily(a);else ProjectPage.showWebsite(a);
                AlertDialog dialog=ShadowAlertDialog.getLatestAlertDialog();
                try {
                    View root=dialog.getWindow().getDecorView();
                    assertEquals(url,decode(root,title));
                    assertFalse(named(root,url).isClickable());
                    assertNull(named(root,"在浏览器中打开"));
                    View close=named(root,"关闭");
                    assertTrue(close.requestFocusFromTouch());
                    close.dispatchKeyEvent(new KeyEvent(KeyEvent.ACTION_DOWN,KeyEvent.KEYCODE_DPAD_CENTER));
                    close.dispatchKeyEvent(new KeyEvent(KeyEvent.ACTION_UP,KeyEvent.KEYCODE_DPAD_CENTER));
                    assertFalse(dialog.isShowing());
                    assertNull(a.started);
                } finally {ProjectPage.dismiss(a);}
            }
        }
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
