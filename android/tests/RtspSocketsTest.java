package app.kankantv.player;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetAddress;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.Test;
import static org.junit.Assert.*;

/** Offline only. All addresses are documentation literals. No network is provided. */
public class RtspSocketsTest {
    private static final String HOST = "192.0.2.7";
    private static final String FEED = "rtsp://" + HOST + "/live";
    private static final InetAddress PEER = RtspSockets.endpoint(FEED);

    @Test public void onlyCanonicalNumericEndpointsOnTheRtspPort() {
        assertNotNull(PEER);
        assertEquals(PEER, RtspSockets.endpoint("rtsp://" + HOST + ":554/live?channel=1"));
        for (String value : new String[]{null, "", "/live", "rtsp://example.org/live",
                "http://" + HOST + "/live", "rtsp://[2001:db8::7]/live",
                "rtsp://192.0.2.007/live", "rtsp://192.0.2.263/live",
                "rtsp://viewer@" + HOST + "/live", "rtsp://@" + HOST + "/live",
                "rtsp://" + HOST + ":8554/live", "rtsp://" + HOST + ":0/live",
                "rtsp://" + HOST + ":0554/live", FEED + "#other"}) {
            assertNull(RtspSockets.endpoint(value));
        }
    }

    @Test public void rejectsAlternatePeersAndInactiveSessionsBeforeOpeningASocket() {
        RtspSockets inactive = new RtspSockets(null, PEER, () -> false);
        assertThrows(IOException.class, () -> inactive.createSocket(HOST, 554));
        RtspSockets sockets = new RtspSockets(null, PEER, () -> {
            throw new AssertionError("Unexpected connection attempt");
        });
        assertThrows(IOException.class, () -> sockets.createSocket("192.0.2.8", 554));
        assertThrows(IOException.class, () -> sockets.createSocket(HOST, 8554));
        assertThrows(IOException.class, () -> sockets.createSocket(PEER, 554));
        assertThrows(IOException.class, () -> sockets.createSocket(HOST, 554, PEER, 0));
        assertThrows(IOException.class, () -> sockets.createSocket(PEER, 554, PEER, 0));
        assertThrows(IOException.class, sockets::createSocket);
        sockets.close();
        sockets.close();
    }

    private static byte[] control(String method, String url) {
        return (method + " " + url + " RTSP/1.0\r\nCSeq: 1\r\n\r\n").getBytes(StandardCharsets.UTF_8);
    }

    @Test public void allowsSameOriginTrackAndStopsWritingWhenTheNetworkChanges() throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        AtomicBoolean current = new AtomicBoolean(true);
        OutputStream controls = RtspSockets.controls(out, PEER, current::get);
        byte[] describe = control("DESCRIBE", FEED);
        byte[] setup = control("SETUP", "rtsp://" + HOST + ":554/live/trackID=1");
        controls.write(describe);
        controls.write(setup, 0, setup.length);
        int expected = describe.length + setup.length;
        assertEquals(expected, out.size());
        current.set(false);
        assertThrows(IOException.class, () -> controls.write(control("PLAY", FEED)));
        assertEquals(expected, out.size());
    }

    @Test public void rejectsCrossOriginRedirectsAndSdpControlsOnAnExistingConnection() {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        OutputStream controls = RtspSockets.controls(out, PEER, () -> true);
        for (String url : new String[]{"rtsp://192.0.2.8/live", "rtsp://example.org/live",
                "rtsp://" + HOST + ":8554/track", "rtsp://viewer@" + HOST + "/live",
                "https://" + HOST + "/track", "/relative"}) {
            assertThrows(IOException.class, () -> controls.write(control("DESCRIBE", url)));
            assertThrows(IOException.class, () -> controls.write(control("SETUP", url)));
        }
        byte[] auth = ("OPTIONS " + FEED + " RTSP/1.0\r\nAuthorization: disabled\r\n\r\n")
                .getBytes(StandardCharsets.UTF_8);
        assertThrows(IOException.class, () -> controls.write(auth));
        assertThrows(IOException.class, () -> controls.write(0));
        assertThrows(IOException.class, () -> controls.write(control("OPTIONS", FEED), 0, 5));
        assertEquals(0, out.size());
    }
}
