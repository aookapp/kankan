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

    private List<ChannelGuide.Channel> managed(String text) throws Exception {
        Lists.put(context,"cn",("#EXTM3U\n"+text).getBytes(StandardCharsets.UTF_8));
        Node.prefs(context).edit().putString("profile","cn").commit();
        return StationNumbers.assign(context,ChannelGuide.load(context));
    }

    @Test public void onlyReviewedSimulcastsShareOneNumberAndPreserveOldPreferences() throws Exception {
        String base=line("央视","CCTV-16","hd");
        String variant=line("超清","CCTV16-4K","uhd").replace(" group-title=", " kankan-simulcast=\"cctv16\" group-title=");
        ChannelGuide.Channel initial=managed(variant).get(0);
        assertEquals(16,initial.number);
        ChannelGuide.toggleFavorite(context,initial);
        List<ChannelGuide.Channel> all=managed(base+variant);
        assertEquals(1,all.size());
        assertEquals("CCTV-16",all.get(0).name);
        assertEquals(2,all.get(0).sources.size());
        assertEquals(16,StationNumbers.number(all,initial));
        assertTrue(all.get(0).matchesId(initial.id));
        assertTrue(ChannelGuide.favorite(context,all.get(0)));
        assertEquals(16,managed(variant+base).get(0).number);
        save(base+variant);
        assertEquals(2,ChannelGuide.load(context).size());
    }

    @Test public void qualityNamesOrGuideHintsAloneAreNotProofOfASimulcast() throws Exception {
        String base=line("央视","CCTV16","hd");
        String variant=line("超清","CCTV-16 4K","other");
        assertNull(ChannelGuide.commonName("CCTV16-4K"));
        for(String attrs:new String[]{"", " tvg-id=\"cctv16\"",
                " kankan-simulcast=\"cctv4\"", " kankan-simulcast=\"cctv16\" kankan-simulcast=\"cctv16\"",
                " tvg-name=\"kankan-simulcast=cctv16\""}){
            List<ChannelGuide.Channel> all=managed(base+variant.replace(" group-title=",attrs+" group-title="));
            assertEquals(2,all.size());
            assertEquals(16,all.get(0).number);
            assertEquals(1,all.get(0).sources.size());
            assertTrue(all.get(1).number>=101);
        }
        String independent=line("独立频道","CCTV4K","other").replace(" group-title=", " kankan-simulcast=\"cctv16\" group-title=");
        List<ChannelGuide.Channel> all=managed(base+independent);
        assertEquals(2,all.size());
        assertEquals(19,all.get(1).number);
    }

    @Test public void conflictingNetworkGroupsKeepIndependentNumbers() throws Exception {
        String x=line("央视","CCTV5","sports"), y=line("第二组","CCTV5","another");
        ChannelGuide.Channel first=managed(y).get(0);
        List<ChannelGuide.Channel> groups=managed(x+y);
        assertEquals(2,groups.size());
        assertEquals(5,StationNumbers.number(groups,first));
        assertEquals("第二组",StationNumbers.find(groups,5).group);
        ChannelGuide.Channel extended=groups.get(1);
        assertTrue(extended.number>=101);
        List<ChannelGuide.Channel> isolated=managed(x);
        assertEquals(extended.number,isolated.get(0).number);
        assertNull(StationNumbers.find(isolated,5));
    }

    @Test public void reviewedRegionalUhdVariantRequiresACompatibleOfficialName() throws Exception {
        String base=line("卫视","河南卫视","ordinary");
        String reviewed=line("超清","河南卫视（4K）","reviewed")
                .replace(" group-title=", " kankan-simulcast=\"河南卫视\" group-title=");
        List<ChannelGuide.Channel> together=managed(reviewed+base);
        assertEquals(1,together.size());
        assertEquals(2,together.get(0).sources.size());
        assertEquals(36,together.get(0).number);
        assertEquals(2,managed(base+reviewed.replace("河南卫视（4K）","河北卫视（4K）")).size());
    }

    @Test public void switchingBetweenPublisherAndExternalFileKeepsPreferencesSeparate() throws Exception {
        AppConfig original=ReflectionHelpers.getStaticField(AppConfig.class,"loaded");
        java.lang.reflect.Constructor<AppConfig> constructor=AppConfig.class.getDeclaredConstructor(JSONObject.class);
        constructor.setAccessible(true);
        try{
            ReflectionHelpers.setStaticField(AppConfig.class,"loaded",constructor.newInstance(
                    new JSONObject().put("subscriptionBase","https://example.org")));
            ChannelGuide.Channel publicRow=managed(line("城市","新闻","national")).get(0);
            ChannelGuide.toggleFavorite(context,publicRow);
            HiddenChannels.hide(context,publicRow);
            Node.prefs(context).edit().putString("lastStation",publicRow.id).apply();
            save(line("城市","新闻","legacy"));
            ChannelGuide.Channel legacy=StationNumbers.assign(context,ChannelGuide.load(context)).get(0);
            assertFalse(legacy.matchesId(publicRow.id));
            assertFalse(HiddenChannels.contains(context,legacy.id));
            Lists.saveExtra(context,("#EXTM3U\n"+line("城市","新闻","local")).getBytes(StandardCharsets.UTF_8));
            ChannelGuide.Channel own=StationNumbers.assign(context,ChannelGuide.load(context)).get(0);
            assertEquals(legacy.id,own.id);
            assertEquals(legacy.number,own.number);
            assertFalse(publicRow.id.equals(own.id));
            assertFalse(own.matchesId(publicRow.id));
            assertFalse(HiddenChannels.contains(context,own.id));
            assertFalse(ChannelGuide.favorite(context,own));
            PersonalFeeds.save(context,null,"本地订阅","https://example.org/sub.m3u",true,
                    ("#EXTM3U\n"+line("城市","新闻","backup")).getBytes(StandardCharsets.UTF_8));
            ChannelGuide.Channel merged=StationNumbers.assign(context,ChannelGuide.load(context)).get(0);
            assertEquals(2,merged.sources.size());
            assertEquals(own.id,merged.id);
            assertFalse(merged.matchesId(publicRow.id));
            assertFalse(ChannelGuide.favorite(context,merged));
            assertEquals(publicRow.id,Node.prefs(context).getString("lastStation",""));
            Node.prefs(context).edit().putString("profile","cn").apply();
            ChannelGuide.Channel again=PlaybackRefresh.find(ChannelGuide.load(context),publicRow.id);
            assertNotNull(again);
            assertTrue(ChannelGuide.favorite(context,again));
            assertTrue(HiddenChannels.contains(context,again.id));
        }finally{ ReflectionHelpers.setStaticField(AppConfig.class,"loaded",original); }
    }

    @Test public void personalStateDoesNotResetWhenLeavingTheImportedFileProfile() throws Exception {
        AppConfig original=ReflectionHelpers.getStaticField(AppConfig.class,"loaded");
        java.lang.reflect.Constructor<AppConfig> constructor=AppConfig.class.getDeclaredConstructor(JSONObject.class);
        constructor.setAccessible(true);
        try{
            ReflectionHelpers.setStaticField(AppConfig.class,"loaded",constructor.newInstance(
                    new JSONObject().put("subscriptionBase","https://example.org")));
            ChannelGuide.Channel publisher=managed(line("纪实","节目","publisher")).get(0);
            String row=line("纪实","节目","custom").replace(" group-title="," tvg-chno=\"6010\" group-title=");
            PersonalFeeds.save(context,null,"自选","https://example.org/list.m3u",true,
                    ("#EXTM3U\n"+row).getBytes(StandardCharsets.UTF_8));
            ChannelGuide.Channel sub=StationNumbers.find(StationNumbers.assign(context,ChannelGuide.load(context)),6010);
            assertNotNull(sub);
            HiddenChannels.hide(context,sub);
            ChannelGuide.toggleFavorite(context,sub);
            Lists.saveExtra(context,("#EXTM3U\n"+line("纪实","节目","file")).getBytes(StandardCharsets.UTF_8));
            ChannelGuide.Channel joined=StationNumbers.find(StationNumbers.assign(context,ChannelGuide.load(context)),6010);
            assertNotNull(joined);
            assertEquals(2,joined.sources.size());
            assertTrue(HiddenChannels.contains(context,joined.id));
            Node.prefs(context).edit().putString("profile","cn").apply();
            List<ChannelGuide.Channel> back=StationNumbers.assign(context,ChannelGuide.load(context));
            assertEquals(2,back.size());
            ChannelGuide.Channel personal=StationNumbers.find(back,6010);
            assertNotNull(personal);
            assertEquals(joined.id,personal.id);
            assertEquals(1,personal.sources.size());
            assertEquals("https://example.org/custom",personal.sources.get(0).url);
            assertTrue(HiddenChannels.contains(context,personal.id));
            assertTrue(ChannelGuide.favorite(context,personal));
            assertEquals(1,HiddenChannels.visible(context,back).size());
            assertEquals(publisher.id,HiddenChannels.visible(context,back).get(0).id);
            assertFalse(ChannelGuide.favorite(context,publisher));
        }finally{ ReflectionHelpers.setStaticField(AppConfig.class,"loaded",original); }
    }

    @Test public void extraAndSubscriptionMatchExactLabelOnlyAndRetainTheExistingFileIdentity() throws Exception {
        String file=line("北方","综合","shared")+line("北方","综合","fromfile");
        Lists.saveExtra(context,("#EXTM3U\n"+file).getBytes(StandardCharsets.UTF_8));
        ChannelGuide.Channel standalone=StationNumbers.assign(context,ChannelGuide.load(context)).get(0);
        ChannelGuide.toggleFavorite(context,standalone);
        String subscription=line("北方","综合","shared")+line("北方","综合","fromsub")+line("南方","综合","other");
        PersonalFeeds.Item item=PersonalFeeds.save(context,null,"样例","https://example.org/mine.m3u",true,
                ("#EXTM3U\n"+subscription).getBytes(StandardCharsets.UTF_8));
        List<ChannelGuide.Channel> combined=StationNumbers.assign(context,ChannelGuide.load(context));
        assertEquals(2,combined.size());
        ChannelGuide.Channel merged=combined.get(0);
        assertEquals(standalone.id,merged.id);
        assertEquals(standalone.number,merged.number);
        assertEquals(3,merged.sources.size());
        assertTrue(merged.personal);
        assertFalse(merged.managed);
        assertTrue(ChannelGuide.favorite(context,merged));
        assertFalse(ChannelGuide.favorite(context,combined.get(1)));
        assertEquals("extra.",ChannelGuide.sourceScope(merged.sources.get(0)));
        assertEquals("personal.",ChannelGuide.sourceScope(merged.sources.get(2)));
        assertTrue(PersonalLineup.select(context,item.id));
        ChannelGuide.Channel changed=StationNumbers.assign(context,ChannelGuide.load(context)).get(0);
        assertEquals(merged.id,changed.id);
        assertEquals("personal.",ChannelGuide.sourceScope(changed.sources.get(0)));
        assertEquals("extra.",ChannelGuide.sourceScope(changed.sources.get(2)));
        assertEquals(merged.number,changed.number);
    }

    @Test public void aNewExtraFilePreservesExistingSubscriptionNumbersAndHiddenState() throws Exception {
        Node.prefs(context).edit().putString("profile","extra").commit();
        String row=line("纪实","节目","sub").replace(" group-title="," tvg-chno=\"366\" group-title=");
        PersonalFeeds.save(context,null,"样例","https://example.org/s.m3u",true,
                ("#EXTM3U\n"+row).getBytes(StandardCharsets.UTF_8));
        ChannelGuide.Channel old=StationNumbers.assign(context,ChannelGuide.load(context)).get(0);
        assertEquals(366,old.number);
        ChannelGuide.toggleFavorite(context,old);
        HiddenChannels.hide(context,old);
        String file=line("纪实","节目","file").replace(" group-title="," tvg-chno=\"43\" group-title=");
        Lists.saveExtra(context,("#EXTM3U\n"+file).getBytes(StandardCharsets.UTF_8));
        List<ChannelGuide.Channel> merged=StationNumbers.assign(context,ChannelGuide.load(context));
        assertEquals(1,merged.size());
        assertTrue(HiddenChannels.visible(context,merged).isEmpty());
        assertEquals(366,merged.get(0).number);
        assertTrue(ChannelGuide.favorite(context,merged.get(0)));
        assertTrue(merged.get(0).matchesId(old.id));
        assertEquals(2,merged.get(0).sources.size());
        // Replacing the file removes only its own URL. The surviving subscription
        // keeps the previously accepted paired identity and its display settings.
        Lists.saveExtra(context,("#EXTM3U\n"+line("纪实","别台","other")).getBytes(StandardCharsets.UTF_8));
        List<ChannelGuide.Channel> after=StationNumbers.assign(context,ChannelGuide.load(context));
        ChannelGuide.Channel kept=StationNumbers.find(after,366);
        assertNotNull(kept);
        assertEquals(merged.get(0).id,kept.id);
        assertEquals(1,kept.sources.size());
        assertEquals("personal.",ChannelGuide.sourceScope(kept.sources.get(0)));
        assertTrue(ChannelGuide.favorite(context,kept));
        assertTrue(HiddenChannels.contains(context,kept.id));
        assertEquals(1,HiddenChannels.visible(context,after).size());
    }

    @Test public void unrelatedFileAndPersonalReservationsBeforeJoiningAreNeverOverwritten() throws Exception {
        String local=line("纪录","节目","local").replace(" group-title="," tvg-chno=\"101\" group-title=");
        String remote=line("纪录","节目","remote").replace(" group-title="," tvg-chno=\"303\" group-title=");
        byte[] withFile=("#EXTM3U\n"+local).getBytes(StandardCharsets.UTF_8);
        byte[] noFile=("#EXTM3U\n"+line("纪录","其它","other")).getBytes(StandardCharsets.UTF_8);
        Lists.saveExtra(context,withFile);
        String fileId=StationNumbers.find(StationNumbers.assign(context,ChannelGuide.load(context)),101).id;
        Lists.saveExtra(context,noFile);
        PersonalFeeds.save(context,null,"样例","https://example.org/list.m3u",true,
                ("#EXTM3U\n"+remote).getBytes(StandardCharsets.UTF_8));
        List<ChannelGuide.Channel> separate=StationNumbers.assign(context,ChannelGuide.load(context));
        String personalId=StationNumbers.find(separate,303).id;
        assertNotEquals(fileId,personalId);
        Lists.saveExtra(context,withFile);
        List<ChannelGuide.Channel> merged=StationNumbers.assign(context,ChannelGuide.load(context));
        assertEquals(1,merged.size());
        assertEquals(fileId,StationNumbers.find(merged,101).id);
        Lists.saveExtra(context,noFile);
        List<ChannelGuide.Channel> separateAgain=StationNumbers.assign(context,ChannelGuide.load(context));
        assertEquals(personalId,StationNumbers.find(separateAgain,303).id);
        assertNull(StationNumbers.find(separateAgain,101));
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
