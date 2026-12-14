package app.kankantv.player;

import android.content.Context;
import app.kankantv.player.ChannelGuide.Channel;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk={23,27,35})
public class GuideMetadataTest {
    private static final DateTimeFormatter STAMP=DateTimeFormatter.ofPattern("yyyyMMddHHmmss'Z'",Locale.ROOT)
            .withZone(ZoneOffset.UTC);
    private static final String ADDRESS="https://example.org/guide?private=value";
    private Context context;
    private GuideNow guide;

    private static String station(long now,String id,String name){
        String start=STAMP.format(Instant.ofEpochMilli(now-600000));
        String middle=STAMP.format(Instant.ofEpochMilli(now+600000));
        String end=STAMP.format(Instant.ofEpochMilli(now+1800000));
        return "<channel id='"+id+"'><display-name>"+name+"</display-name></channel>"
                +"<programme channel='"+id+"' start='"+start+"' stop='"+middle+"'><title>"+name+"正在播</title></programme>"
                +"<programme channel='"+id+"' start='"+middle+"' stop='"+end+"'><title>"+name+"下一场</title></programme>";
    }

    @Before public void setup()throws Exception{
        context=RuntimeEnvironment.getApplication();
        TestAccess.accept(context);
        Lists.migrate(context);
        Node.prefs(context).edit().putString("region","41").putString("carrier","mobile").commit();
        long now=System.currentTimeMillis();
        String xml="<tv>"+station(now,"east","新闻, 东区")+station(now,"77","湖南卫视")
                +station(now,"movies","电影频道")+station(now,"4","CCTV4")+station(now,"10","CCTV10")
                +station(now,ADDRESS,"不能归入的频道")+"</tv>";
        guide=GuideNow.parse(xml.getBytes(StandardCharsets.UTF_8),now);
    }

    private Channel channel(String title,String... attributes)throws Exception{
        StringBuilder data=new StringBuilder("#EXTM3U\n");
        for(int i=0;i<attributes.length;i++){
            data.append("#EXTINF:-1 group-title=\"本地\" ").append(attributes[i]).append(',').append(title)
                .append("\nhttps://example.org/live/").append(i).append('\n');
        }
        // Each call supplies a different synthetic station. Old Robolectric
        // APIs on Windows cannot rename over the previous fixture.
        Lists.file(context,Lists.localId(context)).delete();
        Node.save(context,data.toString().getBytes(StandardCharsets.UTF_8),true);
        List<Channel> channels=ChannelGuide.load(context);
        assertEquals(1,channels.size());
        assertEquals(attributes.length,channels.get(0).sources.size());
        return channels.get(0);
    }

    private void noMatch(Channel station){
        assertEquals(station.name,station.guideName(guide));
        assertTrue(guide.programmes(station.guideName(guide)).isEmpty());
    }

    @Test public void quotedCommaAndDisplayTitleRemainSeparate()throws Exception{
        String title="东部, 综合";
        Channel ch=channel(title,"tvg-logo=\"https://example.org/a,b.png\" TVG-NAME = \"新闻, 东区\"");
        assertEquals(title,ch.name);
        assertEquals("本地",ch.group);
        assertEquals(title,ch.guideName(null));
        String lookup=ch.guideName(guide);
        assertEquals("新闻, 东区",lookup);
        assertEquals("新闻, 东区正在播",guide.now(lookup));
        assertEquals("新闻, 东区下一场",guide.next(lookup));
        List<GuideNow.Slot> slots=guide.programmes(lookup);
        assertEquals(2,slots.size());
        assertEquals(guide.now(lookup),slots.get(0).title);
        assertEquals(guide.next(lookup),slots.get(1).title);
    }

    @Test public void exactIdSupportsAnUnidentifiedChannelOnly()throws Exception{
        Channel local=channel("本地综合","tvg-name=\"\" TVG-ID=\"77\"");
        assertEquals("湖南卫视正在播",guide.now(local.guideName(guide)));
        noMatch(channel("本地综合","tvg-id=\"7-7\""));
        noMatch(channel("本地综合","tvg-name=\"  \" tvg-id=\"\""));
        noMatch(channel("云南卫视","tvg-name=\"湖南卫视\" tvg-id=\"77\""));
        noMatch(channel("CCTV4K","tvg-name=\"CCTV4\" tvg-id=\"4\""));
        noMatch(channel("CCTV1","tvg-name=\"CCTV10\" tvg-id=\"10\""));
    }

    @Test public void directMatchAndConflictsNeverCrossStations()throws Exception{
        Channel exact=channel("电影频道","tvg-name=\"湖南卫视\" tvg-id=\"77\"");
        assertEquals("电影频道",exact.guideName(guide));
        noMatch(channel("自选","tvg-name=\"湖南卫视\" tvg-id=\"movies\""));
        noMatch(channel("自选","tvg-name=\"湖南卫视\" TVG-NAME=\"电影频道\""));
        noMatch(channel("自选","tvg-name=\"湖南卫视\"","tvg-name=\"电影频道\""));
        noMatch(channel("自选","tvg-id=\"movies\"","tvg-id=\"77\""));
    }

    @Test public void titleTextAndAddressesAreNeverGuideAttributes()throws Exception{
        noMatch(channel("精选, tvg-name=\"电影频道\"",""));
        noMatch(channel("精选","note=\"ignore tvg-id=movies\" tvg-logo=\"https://example.org/logo.png\""));
        for(String key:new String[]{"tvg-name","tvg-id"}){
            Channel ch=channel("精选",key+"=\""+ADDRESS+"\"");
            Map<String,?> prefs=new HashMap<>(Node.prefs(context).getAll());
            noMatch(ch);
            assertFalse(ch.guideName(guide).contains("private"));
            assertEquals(prefs,Node.prefs(context).getAll());
        }
    }

    @Test public void rerankingAndMetadataRefreshPreservePlaybackIdentity()throws Exception{
        Channel plain=channel("网播","", "");
        ChannelGuide.toggleFavorite(context,plain);
        Channel ch=channel("网播","","tvg-name=\"电影频道\" tvg-id=\"movies\"");
        assertEquals(plain.id,ch.id);
        assertTrue(ChannelGuide.favorite(context,ch));
        Catalog.Entry first=ch.sources.get(0),second=ch.sources.get(1);
        assertEquals(plain.sources.get(0).id,first.id);
        assertEquals(plain.sources.get(1).id,second.id);
        assertEquals("电影频道",ch.guideName(guide));
        assertSame(first,ch.sources.get(0));
        ChannelGuide.played(context,second,85);
        assertSame(ch,ChannelGuide.ranked(context,ch));
        assertSame(second,ch.sources.get(0));
        assertEquals("电影频道",ch.guideName(guide));
        ChannelGuide.failed(context,second);
        ChannelGuide.ranked(context,ch);
        assertSame(first,ch.sources.get(0));
        assertEquals("电影频道",ch.guideName(guide));
        assertEquals("网播",ch.name);
        assertTrue(ChannelGuide.favorite(context,ch));
    }
}
