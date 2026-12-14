package app.kankantv.player;

import android.graphics.drawable.ColorDrawable;
import android.net.Uri;
import android.view.View;
import android.widget.ImageView;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;

import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = {30, 35})
public class StationLogosTest {
    @org.junit.Before public void authorize(){TestAccess.accept(RuntimeEnvironment.getApplication());}
    @Test public void canonicalPublicFilenamesAndEscaping() {
        assertEquals("CCTV1.png", StationLogos.filename("CCTV-1 HD"));
        assertEquals("CCTV10.png", StationLogos.filename("cctv 10"));
        assertEquals("CCTV5.png", StationLogos.filename("CCTV5"));
        assertEquals("CCTV5%2B.png", Uri.encode(StationLogos.filename("CCTV5+")));
        assertEquals("CCTV5+.png", StationLogos.filename("CCTV-5 PLUS"));
        assertEquals("CCTV4K.png", StationLogos.filename("CCTV4K"));
        assertEquals("河南卫视.png", StationLogos.filename("河南卫视高清"));
        assertEquals("河南卫视4K.png", StationLogos.filename("河南卫视4K"));
        assertEquals("CHC家庭影院.png", StationLogos.filename("chc家庭影院"));
    }

    @Test public void noNetworkPathForPrivateOrUnrecognisedNames() {
        for (String s : new String[] {null, "", "家庭摄像头", "CCTV1-家里", "私人河南卫视",
                "CCTV1234", "/CCTV1", "../CCTV1", "CCTV1?name=private", "https://example.org",
                "CCTV1.png", "CCTV1#fragment", "CCTV1/../../secret"}) {
            assertNull(s, StationLogos.filename(s));
        }
    }

    @Test public void rebindingClearsStaleArtAndDropsThePreviousRequest() {
        ImageView view = new ImageView(RuntimeEnvironment.getApplication());
        StationLogos.bind(view, "CCTV1", true);
        Object old = view.getTag();
        assertNotNull(old);
        assertNull(view.getDrawable());
        view.setImageDrawable(new ColorDrawable(0xff336699));
        StationLogos.bind(view, "CCTV2", true);
        assertNotSame(old, view.getTag());
        assertNull(view.getDrawable());
        StationLogos.bind(view, "自定义频道", true);
        assertNull(view.getTag());
        assertEquals(View.GONE, view.getVisibility());
        StationLogos.bind(view, "河南卫视", false);
        assertNull(view.getTag());
        assertNull(view.getDrawable());
        assertEquals(View.GONE, view.getVisibility());
    }

    @Test public void rejectsUnexpectedOrOversizedFiles() {
        assertNull(StationLogos.decode(null));
        assertNull(StationLogos.decode(new byte[0]));
        assertNull(StationLogos.decode(new byte[512 * 1024 + 1]));
    }
}
