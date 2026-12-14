package app.kankantv.player;

import android.content.Context;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.ArrayList;
import java.util.List;
import org.json.JSONObject;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;

import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = {30, 35})
public class ChannelGuideTest {
    private Context context;

    @Before public void setup() {
        context = RuntimeEnvironment.getApplication();
        Lists.migrate(context);
        Node.prefs(context).edit().putString("region", "41").putString("carrier", "mobile").commit();
    }

    private String line(String group, String title, String key) {
        return "#EXTINF:-1 group-title=\"" + group + "\"," + title + "\nhttps://example.org/" + key + "\n";
    }

    private void save(String contents) throws Exception {
        Node.save(context, ("#EXTM3U\n" + contents).getBytes(StandardCharsets.UTF_8), true);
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
}
