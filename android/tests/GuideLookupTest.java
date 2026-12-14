package app.kankantv.player;

import android.content.Context;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Locale;
import java.util.zip.GZIPOutputStream;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import static org.junit.Assert.*;

/** The publisher may return a smaller guide than the one shipped with the application. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk={23,27,35})
public class GuideLookupTest {
    private static final long MIN=60000L;
    private static final long NOON=GuideNow.timestamp("20261214120000 +0800");
    private static final DateTimeFormatter STAMP=DateTimeFormatter.ofPattern("yyyyMMddHHmmss'Z'",Locale.ROOT)
            .withZone(ZoneOffset.UTC);
    private static String station(String id,String name){
        return "<channel id='"+id+"'><display-name>"+name+"</display-name></channel>";
    }
    private static String show(String id,long start,long stop,String title){
        return "<programme channel='"+id+"' start='"+STAMP.format(Instant.ofEpochMilli(start))
                +"' stop='"+STAMP.format(Instant.ofEpochMilli(stop))+"'><title>"+title+"</title></programme>";
    }
    private static byte[] xml(String rows){return ("<tv>"+rows+"</tv>").getBytes(StandardCharsets.UTF_8);}
    private static byte[] gzip(byte[] input)throws IOException{
        ByteArrayOutputStream out=new ByteArrayOutputStream();
        try(GZIPOutputStream zip=new GZIPOutputStream(out)){zip.write(input);}
        return out.toByteArray();
    }
    private static GuideNow guide(String rows)throws Exception{return GuideNow.parse(xml(rows),NOON);}
    private static void titles(GuideNow data,String name,long when,String... expected){
        List<GuideNow.Slot> rows=data.programmes(name,when);
        assertEquals(name,expected.length,rows.size());
        for(int i=0;i<rows.size();i++){
            assertEquals(name,expected[i],rows.get(i).title);
            if(i>0)assertTrue(rows.get(i-1).end<=rows.get(i).start);
        }
    }

    @Test public void sparseOnlineCacheCannotEraseBundledSatellitesAtInstallOrRelaunch()throws Exception{
        Context c=RuntimeEnvironment.getApplication();
        long now=System.currentTimeMillis();
        byte[] online=xml(station("main","央视综合")+show("main",now-10*MIN,now+20*MIN,"在线新闻"));
        byte[] supplied=gzip(xml(station("main","央视综合")+station("nx","宁夏卫视高清")+
                station("hb","湖北卫视")+show("main",now-10*MIN,now+20*MIN,"旧新闻")+
                show("nx",now-10*MIN,now+15*MIN,"宁夏直播")+show("nx",now+15*MIN,now+35*MIN,"宁夏晚间")+
                show("hb",now-10*MIN,now+20*MIN,"湖北直播")));
        GuideNow.BundleSource asset=()->new ByteArrayInputStream(supplied);
        GuideNow initial=GuideNow.install(c,online,now,asset);
        File cache=new File(c.getFilesDir(),"guide.xml.gz");
        assertArrayEquals(online,Files.readAllBytes(cache.toPath()));
        for(GuideNow g:new GuideNow[]{initial,GuideNow.load(c,asset)}){
            assertEquals("在线新闻",g.now("央视综合"));
            assertEquals("宁夏直播",g.now("宁夏卫视"));
            assertEquals("宁夏晚间",g.next("宁夏卫视-4K"));
            assertEquals("湖北直播",g.now("湖北卫视"));
            assertEquals(2,g.programmes("宁夏卫视").size());
        }
        assertThrows(IOException.class,()->GuideNow.install(c,xml(""),now,asset));
        assertArrayEquals(online,Files.readAllBytes(cache.toPath()));
        assertEquals("在线新闻",GuideNow.load(c,()->new ByteArrayInputStream(xml(""))).now("央视综合"));
        assertEquals("在线新闻",GuideNow.load(c,()->{throw new IOException("missing asset");}).now("央视综合"));
        Files.write(cache.toPath(),xml(""));
        assertEquals("湖北直播",GuideNow.load(c,asset).now("湖北卫视"));
        assertArrayEquals(xml(""),Files.readAllBytes(cache.toPath()));
    }

    @Test public void matchingIdAndDisplayCanFillGapsButTheOnlineSlotAlwaysWins()throws Exception{
        GuideNow online=guide(station("hb","湖北卫视")+
                show("hb",NOON-10*MIN,NOON+20*MIN,"网络")+
                show("hb",NOON+50*MIN,NOON+60*MIN,"下一小时"));
        GuideNow asset=guide(station("hb","湖北卫视（高清）")+
                show("hb",NOON-10*MIN,NOON+20*MIN,"包内重复")+
                show("hb",NOON+5*MIN,NOON+25*MIN,"重叠")+
                show("hb",NOON+20*MIN,NOON+50*MIN,"补档"));
        GuideNow g=GuideNow.supplement(online,asset,NOON);
        titles(g,"湖北卫视",NOON,"网络","补档","下一小时");
        assertEquals("网络",g.at("hb",NOON,false));
        assertEquals("补档",g.at("湖北卫视",NOON,true));
        assertEquals("补档",g.at("湖北卫视",NOON+20*MIN,false));
    }

    @Test public void namesakesDoNotBorrowEachOthersNextShowOrConflictingNumericIds()throws Exception{
        GuideNow g=GuideNow.supplement(
                guide(station("a","电影频道")+station("10","河南卫视")+
                        show("a",NOON-MIN,NOON+10*MIN,"频道甲")+show("10",NOON-MIN,NOON+10*MIN,"河南")),
                guide(station("b","电影频道")+station("10","河北卫视")+
                        show("b",NOON+10*MIN,NOON+30*MIN,"频道乙")+show("10",NOON+10*MIN,NOON+30*MIN,"河北")),
                NOON);
        titles(g,"电影频道",NOON,"频道甲");
        assertEquals("",g.at("电影频道",NOON,true));
        assertEquals("频道乙",g.at("电影频道",NOON+11*MIN,false));
        titles(g,"河南卫视",NOON,"河南");
        titles(g,"河北卫视",NOON,"河北");
    }

    @Test public void stationNameAsIdWorksWithoutChannelTagsButNumbersAloneCannotJoinTables()throws Exception{
        GuideNow g=GuideNow.supplement(
                guide(show("CCTV1",NOON-MIN,NOON+10*MIN,"综合")+
                        show("9",NOON-MIN,NOON+10*MIN,"地方")),
                guide(station("CCTV1","CCTV-1 综合高清")+
                        show("CCTV1",NOON+10*MIN,NOON+20*MIN,"新闻")+
                        show("9",NOON+10*MIN,NOON+20*MIN,"另一台")),NOON);
        titles(g,"CCTV1",NOON,"综合","新闻");
        titles(g,"9",NOON,"地方");
        assertEquals("新闻",g.at("CCTV1",NOON,true));
        assertEquals("",g.at("9",NOON,true));
        titles(g,"CCTV1",NOON+30*MIN,"综合","新闻");
        assertEquals("",g.at("CCTV1",NOON+30*MIN,false));
        titles(g,"CCTV1",NOON+1440*MIN);
    }

    @Test public void emptyCandidatesCannotHideLiveOrFutureSlots()throws Exception{
        GuideNow g=guide(station("empty","综合")+station("last","综合")+station("first","综合")+
                show("last",NOON+40*MIN,NOON+60*MIN,"较晚")+show("first",NOON+10*MIN,NOON+20*MIN,"较早"));
        assertEquals("",g.at("综合",NOON,false));
        assertEquals("较早",g.at("综合",NOON,true));
        titles(g,"综合",NOON,"较早");
        titles(g,"综合",NOON+12*MIN,"较早");
        titles(g,"综合",NOON+27*MIN,"较晚");
    }

    @Test public void dedicatedUhdWinsButAPlainSatelliteCanCoverItsMissingLiveWindow()throws Exception{
        GuideNow g=guide(station("bj","北京卫视")+station("bj4","北京卫视-4K")+
                show("bj",NOON-MIN,NOON+60*MIN,"普通版")+
                show("bj4",NOON+10*MIN,NOON+20*MIN,"超高清版")+
                show("bj4",NOON+20*MIN,NOON+25*MIN,"超高清下档"));
        for(String alias:new String[]{"北京卫视-4K","北京卫视（４Ｋ）","北京衛視_4K超高清","北京卫视 4k HD"}){
            assertTrue(g.usesStandardSchedule(alias,NOON));
            assertFalse(g.usesStandardSchedule(alias,NOON+10*MIN));
            assertEquals("普通版",g.at(alias,NOON,false));
            assertEquals("",g.at(alias,NOON,true));
            titles(g,alias,NOON,"普通版");
            assertEquals("超高清版",g.at(alias,NOON+10*MIN,false));
            assertEquals("超高清下档",g.at(alias,NOON+10*MIN,true));
            titles(g,alias,NOON+10*MIN,"超高清版","超高清下档");
        }
        assertEquals("普通版",g.at("北京卫视",NOON+10*MIN,false));
    }

    @Test public void onlyQualityMarkersOnKnownSatellitesCanFallBack()throws Exception{
        StringBuilder rows=new StringBuilder();
        for(String name:new String[]{"北京卫视","东方卫视","CCTV4","CCTV16","CCTV1","本地卫视","北京新闻"})
            rows.append(station(name,name)).append(show(name,NOON-MIN,NOON+MIN,name));
        GuideNow g=guide(rows.toString());
        for(String suffix:new String[]{"高清","標清","(HD)","【高清】","-FHD","超清","1080i","4K","2160P","UHD"})
            assertEquals(suffix,"北京卫视",g.at("北京卫视"+suffix,NOON,false));
        assertEquals("东方卫视",g.at("东方卫视-4K",NOON,false));
        for(String name:new String[]{"CCTV4K","CCTV16-4K","CCTV10","本地卫视-4K","北京卫视国际",
                "北京卫视（地方版）","北京新闻4K","北京卫视新闻4K","上海卫视","北京卫视+1"})
            assertEquals(name,"",g.at(name,NOON,false));
    }

    @Test public void explicitChannelLabelsWinOverUnrelatedNumericIds()throws Exception{
        long now=System.currentTimeMillis();
        GuideNow g=GuideNow.parse(xml(station("12","北京卫视")+station("77","湖南卫视")+
                station("81","云南卫视")+show("12",now-MIN,now+10*MIN,"北京")+
                show("77",now-MIN,now+10*MIN,"湖南")+show("81",now+15*MIN,now+30*MIN,"云南")),now);
        assertEquals("湖南",g.now(g.lookupName("湖南卫视","北京卫视","12")));
        assertEquals("湖南",g.now(g.lookupName("地方高清频道","湖南卫视HD","77")));
        assertEquals("湖南",g.now(g.lookupName("地方高清频道","湖南卫视HD",null)));
        assertEquals("",g.now(g.lookupName("地方高清频道","湖南卫视HD","12")));
        assertEquals("",g.now(g.lookupName("云南卫视","湖南卫视","12")));
        assertEquals("云南",g.next(g.lookupName("云南卫视","湖南卫视","12")));
        assertEquals("云南",g.next(g.lookupName("云南卫视",null,"12")));
        assertEquals("北京",g.now(g.lookupName("未标频道",null,"12")));
        assertEquals("",g.now(g.lookupName("未标频道","湖北卫视","12")));
        assertEquals("",g.now(g.lookupName("湖北卫视","湖南卫视","77")));
        assertEquals("未标频道",g.lookupName("未标频道",null,"1-2"));
        assertEquals("未标频道",g.lookupName("未标频道",null,null));
    }

    @Test public void metadataNeverDowngradesNationalOrRegionalEditions()throws Exception{
        long now=System.currentTimeMillis();
        StringBuilder rows=new StringBuilder();
        for(String name:new String[]{"CCTV4","CCTV8","CCTV16","CCTV10","CCTV5","北京卫视"})
            rows.append(station(name,name)).append(show(name,now-MIN,now+10*MIN,name));
        GuideNow g=GuideNow.parse(xml(rows.toString()),now);
        for(String[] pair:new String[][]{{"CCTV4K","CCTV4"},{"CCTV-8K","CCTV8"},
                {"CCTV16-4K","CCTV16"},{"CCTV1","CCTV10"},{"CCTV5+","CCTV5"},
                {"北京卫视国际","北京卫视"},{"北京卫视（地方版）","北京卫视"}}){
            assertEquals(pair[0],g.lookupName(pair[0],pair[1],pair[1]));
            assertEquals("",g.now(g.lookupName(pair[0],null,pair[1])));
        }
        assertEquals("CCTV10",g.now(g.lookupName("CCTV-10 科教","CCTV4","CCTV4")));
        assertEquals("北京卫视",g.now(g.lookupName("北京卫视4K",null,"CCTV4")));
    }

    @Test public void twoBeijingCalendarDaysIncludeYesterdaysStillPlayingShow()throws Exception{
        long today=GuideNow.timestamp("20261214000000 +0800"),now=today+10*MIN,day=1440*MIN;
        GuideNow g=GuideNow.parse(xml(show("a",today-60*MIN,today-20*MIN,"已结束")+
                show("a",today-20*MIN,today+15*MIN,"跨夜")+
                show("a",today+15*MIN,today+30*MIN,"今天")+
                show("a",today+day,today+day+MIN,"明天")+
                show("a",today+day*2,today+day*2+MIN,"后天")),now);
        titles(g,"a",now,"跨夜","今天","明天");
        titles(g,"a",today+25*MIN,"今天","明天");
        assertEquals("跨夜",g.at("a",now,false));
        assertEquals("今天",g.at("a",now,true));
        assertEquals("",g.at("a",today+day*2,false));
        assertThrows(IOException.class,()->GuideNow.parse(xml(show("a",today,today+MIN,"过期")),now));
    }
}
