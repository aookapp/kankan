package app.kankantv.player;

import android.content.Context;
import android.content.SharedPreferences;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;
import org.json.JSONObject;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import org.robolectric.util.ReflectionHelpers;

import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = {30, 35})
public class ChannelGuideTest {
    private Context context;

    @Before public void setup() {
        context = RuntimeEnvironment.getApplication();
        TestAccess.accept(context);
        Lists.migrate(context);
        Node.prefs(context).edit().putString("region", "41").putString("carrier", "mobile").commit();
    }

    private String line(String group, String title, String key) {
        return "#EXTINF:-1 group-title=\"" + group + "\"," + title + "\nhttps://example.org/" + key + "\n";
    }

    private void save(String contents) throws Exception {
        Node.save(context, ("#EXTM3U\n" + contents).getBytes(StandardCharsets.UTF_8), true);
    }

    @Test @Config(sdk = 27) public void stationPatternAvoidsUnsupportedAndroid81Alias() {
        // Robolectric uses the host JDK for Pattern. Its matcher accepts IsHan,
        // but Android 8.1 fails while initializing ChannelGuide, before matching.
        Pattern common = ReflectionHelpers.getStaticField(ChannelGuide.class, "COMMON");
        assertFalse("ICU 58 rejects IsHan at class initialization",
                common.pattern().toLowerCase(Locale.ROOT).contains("\\p{ishan}"));
    }

    @Test public void stationAliasesPreserveCctvAndProvinceNames() {
        assertEquals("cctv5+",ChannelGuide.commonName("CCTV-5 PLUS 高清"));
        assertEquals("河南卫视",ChannelGuide.commonName("河南卫视高清"));
        assertEquals("黑龙江卫视",ChannelGuide.commonName("黑龙江卫视"));
        assertNull(ChannelGuide.commonName("A省卫视"));
        assertNull(ChannelGuide.commonName("卫视"));
        assertNull(ChannelGuide.commonName("CCTV18"));
    }

    @Test public void groupSearchAndLocalFavoritesSurviveReplacingSources() throws Exception {
        save(line("央视", "CCTV-5+", "sport") + line("高清", "CCTV-5+", "alternate")
                + line("央视", "CCTV-5+", "sport2") + line("", "新闻", "news"));
        List<ChannelGuide.Channel> all = ChannelGuide.load(context);
        assertEquals(3, all.size());
        ChannelGuide.Channel sports = all.get(0);
        assertEquals(2, sports.sources.size());
        assertNotEquals(sports.id, all.get(1).id);
        assertEquals("未分组", all.get(2).group);
        assertEquals(2, ChannelGuide.filter(context, all, "", " cCtV 5+", false).size());
        assertEquals(1, ChannelGuide.filter(context, all, "高清", "5+", false).size());
        assertEquals(1, ChannelGuide.filter(context, all, "", "央视", false).size());
        assertTrue(ChannelGuide.filter(context, all, "", "", true).isEmpty());
        ChannelGuide.toggleFavorite(context, sports.id);
        assertTrue(ChannelGuide.favorite(context, sports.id));
        assertTrue(ChannelGuide.filter(context, all, "高清", "", true).isEmpty());
        assertEquals(sports, ChannelGuide.filter(context, all, "央视", "5+", true).get(0));
        save(line("央视", "CCTV-5+", "replacement"));
        List<ChannelGuide.Channel> saved = ChannelGuide.filter(context, ChannelGuide.load(context), "", "", true);
        assertEquals(1, saved.size());
        assertEquals(sports.id, saved.get(0).id);
        assertEquals(1,saved.get(0).sources.size());
        assertEquals("https://example.org/replacement",saved.get(0).sources.get(0).url);
        assertFalse(Node.prefs(context).getAll().containsKey(sports.id));
        ChannelGuide.toggleFavorite(context, sports.id);
        assertFalse(ChannelGuide.favorite(context, sports.id));
    }

    private void sample(Catalog.Entry e, long time, int status, int ms, int passes, int count) throws Exception {
        JSONObject row = new JSONObject().put("ok", status == 200 || status == 206)
                .put("time", time).put("status", status).put("responseMs", ms)
                .put("passes", passes).put("samples", count);
        Node.prefs(context).edit().putString(Node.resultKey(context, e.id), row.toString()).commit();
    }

    private List<String> order() {
        List<String> result = new ArrayList<>();
        for (Catalog.Entry e : ChannelGuide.load(context).get(0).sources) {
            result.add(e.url.substring(e.url.lastIndexOf('/') + 1));
        }
        return result;
    }

    @Test public void recentSuccessBeatsUnknownThenFailuresWithStableTies() throws Exception {
        List<String> keys = Arrays.asList("offline", "untested", "fresh", "fast", "expired",
                "reliable", "future", "corrupt", "tie", "timeout");
        StringBuilder playlist = new StringBuilder();
        for (String key : keys) playlist.append(line("央视", "CCTV1", key));
        save(playlist.toString());
        List<Catalog.Entry> entries = Node.load(context);
        long now = System.currentTimeMillis();
        sample(entries.get(0), now, 403, 0, 18, 19);
        sample(entries.get(2), now, 200, 210, 1, 1);
        sample(entries.get(3), now, 206, 10, 1, 1);
        sample(entries.get(4), now - 7L * 86400000, 200, 0, 9, 9);
        sample(entries.get(5), now, 200, 60000, 9, 9);
        sample(entries.get(6), now + 86400000, 200, 0, 9, 9);
        Node.prefs(context).edit().putString(Node.resultKey(context, entries.get(7).id), "bad").commit();
        sample(entries.get(8), now, 200, 10, 1, 1);
        sample(entries.get(9), now, 0, 60000, 0, 1);
        assertEquals(Arrays.asList("reliable", "fast", "tie", "fresh", "untested", "expired",
                "future", "corrupt", "offline", "timeout"), order());
        Node.prefs(context).edit().putString("carrier", "telecom").commit();
        assertEquals(keys, order());
    }

    @Test public void hopsOnlyBreakAnOtherwiseEqualQualityScore() throws Exception {
        save(line("测试","A","two")+line("测试","A","direct")+line("测试","A","one"));
        List<Catalog.Entry> entries=Node.load(context);
        long now=System.currentTimeMillis();
        SharedPreferences p=Node.prefs(context);
        int[] hops={2,0,1};
        for(int i=0;i<hops.length;i++){
            Catalog.Entry entry=entries.get(i);
            sample(entry,now,200,300,10,10);
            String key=Node.resultKey(context,entry.id);
            JSONObject row=new JSONObject(p.getString(key,"{}")).put("redirects",hops[i]);
            p.edit().putString(key,row.toString()).commit();
        }
        assertEquals(Arrays.asList("direct","one","two"),order());
        assertEquals(entries.get(1).id,Catalog.parse(Node.ranked(context)).get(0).id);
        assertTrue(ChannelGuide.httpScore(80,299,3)>ChannelGuide.httpScore(80,300,0));
        assertTrue(ChannelGuide.httpScore(81,60000,3)>ChannelGuide.httpScore(80,0,0));
    }

    @Test public void repeatedSuccessOutranksAFlukeAndUsesTheDisplayedConfidence() throws Exception {
        save(line("测试","A","single")+line("测试","A","repeated")+line("测试","A","established"));
        List<Catalog.Entry> entries=Node.load(context);
        long now=System.currentTimeMillis();
        sample(entries.get(0),now,200,1,1,1);
        sample(entries.get(1),now,200,70,5,5);
        sample(entries.get(2),now,206,220,94,100);
        assertTrue(LineQuality.confidence(94,100,220)>LineQuality.confidence(5,5,70));
        assertEquals(Arrays.asList("established","repeated","single"),order());
    }

    @Test public void actualOutputWinsAndChangingNetworksKeepsIndependentHistory() throws Exception {
        save(line("新闻", "本地", "http") + line("新闻", "本地", "slow")
                + line("新闻", "本地", "fast") + line("新闻", "本地", "unknown"));
        List<Catalog.Entry> entries = Node.load(context);
        sample(entries.get(0), System.currentTimeMillis(), 200, 15, 20, 20);
        ChannelGuide.Channel channel = ChannelGuide.load(context).get(0);
        ChannelGuide.played(context, entries.get(1), 2100);
        ChannelGuide.played(context, entries.get(2), 350);
        ChannelGuide.played(context, entries.get(3), -1);
        assertEquals(Arrays.asList("fast", "slow", "http", "unknown"), order());
        // An in-flight failover retains the original snapshot until the next tune.
        assertSame(channel, ChannelGuide.ranked(context, channel));
        assertEquals(entries.get(2).id, channel.sources.get(0).id);
        ChannelGuide.failed(context, entries.get(2));
        assertEquals(entries.get(2).id, channel.sources.get(0).id);
        assertEquals(Arrays.asList("slow", "http", "unknown", "fast"), order());
        assertEquals(entries.get(1).id, ChannelGuide.ranked(context, channel).sources.get(0).id);
        assertEquals(1, Node.report(context, entries).length());
        Node.prefs(context).edit().putString("carrier", "unicom").commit();
        assertEquals(Arrays.asList("http", "slow", "fast", "unknown"), order());
        Node.prefs(context).edit().putString("carrier", "mobile").commit();
        assertEquals(Arrays.asList("slow", "http", "unknown", "fast"), order());
        ChannelGuide.played(context, entries.get(2), 300);
        assertEquals("fast", order().get(0));
    }

    @Test public void staleFeedbackExpiresAndCooldownNeverRemovesTheOnlySource() throws Exception {
        save(line("新闻", "地方", "one") + line("新闻", "地方", "two"));
        List<Catalog.Entry> entries = Node.load(context);
        SharedPreferences feedback = context.getSharedPreferences("channel_feedback", Context.MODE_PRIVATE);
        ChannelGuide.failed(context, entries.get(0));
        assertEquals(Arrays.asList("two", "one"), order());
        String key = feedback.getAll().keySet().iterator().next();
        long now = System.currentTimeMillis();
        feedback.edit().putLong(key, (now - 601000L) << 16).commit();
        assertEquals(Arrays.asList("one", "two"), order());
        ChannelGuide.played(context, entries.get(1), 200);
        assertEquals("two", order().get(0));
        for (String k : feedback.getAll().keySet()) {
            assertFalse(k.contains("example.org"));
            feedback.edit().putLong(k, ((now - 8L * 86400000) << 16) | 201).commit();
        }
        assertEquals(Arrays.asList("one", "two"), order());
        save(line("新闻", "地方", "one"));
        ChannelGuide.failed(context, entries.get(0));
        assertEquals(Arrays.asList("one"), order());
    }

    @Test public void onlyBoundedLocalDigestsRemain() throws Exception {
        save(line("新闻", "新闻", "stream"));
        SharedPreferences feedback = context.getSharedPreferences("channel_feedback", Context.MODE_PRIVATE);
        SharedPreferences.Editor editor = feedback.edit();
        long base = System.currentTimeMillis() - 1000;
        for (int i = 0; i < 512; i++) editor.putLong("entry-" + i, ((base + i) << 16) | 1);
        editor.commit();
        ChannelGuide.played(context, Node.load(context).get(0), 500);
        assertEquals(512, feedback.getAll().size());
        assertFalse(feedback.contains("entry-0"));
        assertEquals(0, Node.report(context, Node.load(context)).length());
    }

    @Test public void startupAndStallsHaveSeparateDeadlinesAndFocusLossSuspendsTiming() {
        LiveEngine.Deadline startup = new LiveEngine.Deadline(0);
        assertNull(startup.tick(4000, false, false, 0));
        assertNull(startup.tick(4999, false, false, 0));
        assertEquals("开播超时", startup.tick(5000, false, false, 0));
        LiveEngine.Deadline live = new LiveEngine.Deadline(0);
        assertNull(live.tick(1000, false, true, 100));
        assertNull(live.tick(6000, false, true, 5100));
        assertNull(live.tick(6500, true, false, 5100));
        assertNull(live.tick(26000, false, false, 5100));
        assertNull(live.tick(31000, false, true, 5100));
        assertNull(live.tick(37499, false, true, 5100));
        assertEquals("持续缓冲超时", live.tick(37500, false, true, 5100));
    }
}
