package app.kankantv.player;

import android.content.Context;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.Locale;
import java.util.zip.GZIPOutputStream;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import static org.junit.Assert.*;
import static org.junit.Assume.assumeTrue;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = {30, 35})
public class GuideNowTest {
    @org.junit.Before public void authorize(){TestAccess.accept(RuntimeEnvironment.getApplication());}
    private static final long NOON = Instant.parse("2026-12-14T04:00:00Z").toEpochMilli();

    private static byte[] gzip(String xml) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try (GZIPOutputStream compressed = new GZIPOutputStream(out)) {
            compressed.write(xml.getBytes(StandardCharsets.UTF_8));
        }
        return out.toByteArray();
    }

    private static String show(String id, String start, String stop, String title) {
        return "<programme channel='" + id + "' start='" + start + "' stop='" + stop
                + "'><title>" + title + "</title></programme>";
    }

    @Test public void xmltvOffsetsAndBounds() {
        for (String value : new String[]{"20261214120000", "202612141200 +0800",
                "20261214040000Z", "20261214093000 +05:30", "20261213230000 -0500"}) {
            assertEquals(value, NOON, GuideNow.timestamp(value));
        }
        for (String value : new String[]{null, "", "20260230010000", "20260101000000 +1260",
                "20261214240000", "20261214070001 +080", "2026121412031Z"}) {
            assertEquals(-1L, GuideNow.timestamp(value));
        }
    }

    @Test public void aliasesNeverMergeBroadcastersOrMatchPrefixes() throws Exception {
        String xml = "<tv><channel id='sport'><display-name>CCTV-5＋高清</display-name>"
                + "<display-name>赛事</display-name></channel>"
                + "<channel id='another'><display-name>CCTV5+</display-name></channel>"
                + show("sport", "20261214123000 +0800", "20261214130000 +0800", "<![CDATA[回看 <精选>]]>")
                + show("sport", "20261213230000 -0500", "20261214043000 +0000", "直播 &amp; 赛事")
                + show("another", "20261214121000", "20261214122000", "其他版本") + "</tv>";
        GuideNow guide = GuideNow.parse(gzip(xml), NOON);
        for (String alias : new String[]{"CCTV5+", "CCTV5PLUS", "cctv 5＋", "sport", "赛事"}) {
            assertEquals("直播 & 赛事", guide.at(alias, NOON, false));
            assertEquals("回看 <精选>", guide.at(alias, NOON, true));
        }
        assertEquals("", guide.at("CCTV5", NOON, false));
        assertEquals("回看 <精选>", guide.at("赛事", NOON + 1800000L, false));
        assertEquals("", guide.at("赛事", NOON + 3600000L, false));
        assertEquals("", guide.at("赛事", NOON + 1800000L, true));
    }

    @Test public void plainKankanXmlAcceptsOnlyTheFixedDtd() throws Exception {
        String xml = "<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n<!DOCTYPE tv SYSTEM \"xmltv.dtd\">\n<tv>"
                + show("news", "20261214110000", "20261214130000", "News") + "</tv>";
        assertEquals("News", GuideNow.parse(xml.getBytes(StandardCharsets.UTF_8), NOON).at("news", NOON, false));
        assertThrows(IOException.class, () -> GuideNow.parse(
                xml.replace("xmltv.dtd", "other.dtd").getBytes(StandardCharsets.UTF_8), NOON));
    }

    @Test public void malformedOrExpiredFeedsCannotReplaceGoodCache() throws Exception {
        Context c = RuntimeEnvironment.getApplication();
        assertEquals("", GuideNow.load(c).now("news"));
        long now = System.currentTimeMillis();
        DateTimeFormatter fmt = DateTimeFormatter.ofPattern("yyyyMMddHHmmss'Z'", Locale.ROOT)
                .withZone(ZoneOffset.UTC);
        String live = show("news", fmt.format(Instant.ofEpochMilli(now - 3600000L)),
                fmt.format(Instant.ofEpochMilli(now + 3600000L)), "新闻");
        byte[] valid = gzip("<tv>" + live + "</tv>");
        GuideNow.install(c, valid, now);
        assertTrue(GuideNow.cached(c));
        int index = 0;
        for (byte[] bad : new byte[][]{
                gzip("<tv/>"), gzip("<tv>" + live), gzip("<html>" + live + "</html>"),
                gzip("<!DOCTYPE tv [<!ENTITY x 'unknown'>]><tv>" + live + "</tv>"),
                gzip("<tv>" + show("news", "20000101000000", "20000101010000", "旧数据") + "</tv>"),
                new byte[8 * 1024 * 1024 + 1], java.util.Arrays.copyOf(valid, valid.length - 6)}) {
            assertThrows("invalid feed " + index++, IOException.class, () -> GuideNow.install(c, bad, now));
        }
        GuideNow restored = GuideNow.load(c);
        assertEquals("新闻", restored.now("news"));
        assertEquals("", restored.next("news"));
    }

    @Test @Config(sdk = {23, 27, 35}) public void failedLocalParseBypassesFreshnessUntilReplacement() throws Exception {
        Context c = RuntimeEnvironment.getApplication();
        assertTrue(AppConfig.onlineGuide(c));
        java.io.File file = new java.io.File(c.getFilesDir(), "guide.xml.gz");
        long now = System.currentTimeMillis();
        DateTimeFormatter fmt = DateTimeFormatter.ofPattern("yyyyMMddHHmmss'Z'", Locale.ROOT)
                .withZone(ZoneOffset.UTC);
        byte[] current = gzip("<tv>" + show("news", fmt.format(Instant.ofEpochMilli(now - 60000)),
                fmt.format(Instant.ofEpochMilli(now + 3600000)), "新闻") + "</tv>");
        for (byte[] invalid : new byte[][]{
                gzip("<tv><broken>"),
                gzip("<tv>" + show("news","20000101000000","20000101010000","旧节目") + "</tv>")}) {
            Files.write(file.toPath(), invalid);
            assertTrue(GuideNow.cached(c));
            assertFalse(GuideNow.due(c));
            GuideNow.load(c);
            assertTrue(GuideNow.due(c));
            assertArrayEquals(invalid, Files.readAllBytes(file.toPath()));
            assertThrows(IOException.class, () -> GuideNow.install(c, invalid, now));
            assertTrue(GuideNow.due(c));
            assertEquals("新闻", GuideNow.install(c, current, now).now("news"));
            assertArrayEquals(current, Files.readAllBytes(file.toPath()));
            assertFalse(GuideNow.due(c));
            assertEquals("新闻", GuideNow.load(c).now("news"));
        }
    }

    @Test @Config(sdk = 35) public void currentXmlFixture() throws Exception {
        String file = System.getenv("KANKAN_DEPLOYED_EPG");
        assumeTrue(file != null && !file.isEmpty());
        Context c = RuntimeEnvironment.getApplication();
        GuideNow.install(c,Files.readAllBytes(Paths.get(file)),System.currentTimeMillis());
        assertFalse(GuideNow.load(c).programmes("CCTV10").isEmpty());
    }

    @Test @Config(sdk = 35) public void localFeedSnapshot() throws Exception {
        String file = System.getenv("KANKAN_TEST_EPG");
        assumeTrue(file != null && !file.isEmpty());
        GuideNow guide = GuideNow.parse(Files.readAllBytes(Paths.get(file)), NOON);
        assertEquals("新闻30分", guide.at("CCTV1", NOON, false));
        assertEquals("今日说法", guide.at("CCTV1", NOON, true));
        assertEquals("快乐生活", guide.at("河南卫视", NOON, false));
        assertEquals("午间天气预报", guide.at("河南卫视", NOON, true));
        assertTrue(guide.at("CCTV5+", NOON, false).contains("英超"));
    }
}
