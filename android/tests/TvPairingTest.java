package app.kankantv.player;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.net.InetAddress;
import java.nio.charset.StandardCharsets;
import org.junit.Test;
import static org.junit.Assert.*;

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
}
