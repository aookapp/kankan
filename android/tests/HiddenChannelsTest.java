package app.kankantv.player;

import android.content.Context;
import app.kankantv.player.ChannelGuide.Channel;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import org.json.JSONArray;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk={23,27,35},manifest=Config.NONE)
public class HiddenChannelsTest {
    private Context app;
    private List<Channel> original;

    private static String row(String group,String name,String path){
        return "#EXTINF:-1 group-title=\""+group+"\","+name+"\nhttps://example.org/"+path+"\n";
    }

    private List<Channel> changeToOtherSource(String rows) throws Exception {
        Lists.saveExtra(app,("#EXTM3U\n"+rows).getBytes(StandardCharsets.UTF_8));
        return ChannelGuide.load(app);
    }

    @Before public void setup() throws Exception {
        app=RuntimeEnvironment.getApplication();
        Node.busy=false;
        String local="#EXTM3U\n"+row("本地","新闻","one")+row("本地","新闻","alternate")+
                     row("全国","新闻","two")+row("全国","体育","three");
        Node.save(app,local.getBytes(StandardCharsets.UTF_8),true);
        original=ChannelGuide.load(app);
        assertEquals(3,original.size());
    }

    @Test public void filtersByStationIdentityKeepingOrderObjectsAndFavorites() {
        Channel first=original.get(0),second=original.get(1);
        ChannelGuide.toggleFavorite(app,first.id);
        HiddenChannels.hide(app,first);
        HiddenChannels.hide(app,first);
        assertTrue(HiddenChannels.contains(app,first.id));
        assertFalse(HiddenChannels.contains(app,second.id));
        assertEquals(1,HiddenChannels.items(app).size());
        List<Channel> filtered=HiddenChannels.visible(app,Collections.unmodifiableList(original));
        assertEquals(2,filtered.size());
        assertSame(second,filtered.get(0));assertSame(original.get(2),filtered.get(1));
        assertSame(first,original.get(0));assertEquals(2,first.sources.size());
        assertTrue(ChannelGuide.favorite(app,first.id));
        HiddenChannels.restore(app,first.id);
        assertTrue(ChannelGuide.favorite(app,first.id));
        assertSame(first,HiddenChannels.visible(app,original).get(0));
    }

    @Test public void persistsOnlyTheIdAndLabelsAndSurvivesAddressChanges() throws Exception {
        Channel first=original.get(0);
        HiddenChannels.hide(app,first);
        Map<String,?> saved=app.getSharedPreferences("hidden_channels",Context.MODE_PRIVATE).getAll();
        assertEquals(Collections.singleton(first.id),saved.keySet());
        JSONArray labels=new JSONArray((String)saved.get(first.id));
        assertEquals(2,labels.length());
        assertEquals(first.name,labels.getString(0));assertEquals(first.group,labels.getString(1));
        List<Channel> refreshed=changeToOtherSource(row("本地","新闻","new-address")+row("全国","体育","other"));
        List<Channel> visible=HiddenChannels.visible(app,refreshed);
        assertEquals(1,visible.size());assertEquals("体育",visible.get(0).name);
        assertTrue(HiddenChannels.contains(app,first.id));
    }

    @Test public void restoreOneOrAllEvenWhenTheSourceIsGone() throws Exception {
        for(Channel ch:original)HiddenChannels.hide(app,ch);
        assertTrue(HiddenChannels.visible(app,original).isEmpty());
        ChannelGuide.toggleFavorite(app,original.get(2).id);
        List<Channel> replacement=changeToOtherSource(row("其他","电影","different"));
        assertEquals(1,HiddenChannels.visible(app,replacement).size());
        List<HiddenChannels.Item> hidden=HiddenChannels.items(app);
        assertEquals(3,hidden.size());
        HiddenChannels.Item restored=hidden.get(0);
        assertNotNull(restored.name);assertNotNull(restored.group);
        HiddenChannels.restore(app,restored.id);
        assertFalse(HiddenChannels.contains(app,restored.id));
        assertEquals(2,HiddenChannels.items(app).size());
        HiddenChannels.restoreAll(app);
        assertTrue(HiddenChannels.items(app).isEmpty());
        assertEquals(original,HiddenChannels.visible(app,original));
        assertTrue(ChannelGuide.favorite(app,original.get(2).id));
        assertEquals("extra",Node.profile(app));
    }

    @Test public void labelsCannotPersistLinksAndDamagedLabelsRemainRestorable() throws Exception {
        Channel ch=changeToOtherSource(row("https://example.org/group","https://example.org/label","video")).get(0);
        HiddenChannels.hide(app,ch);
        assertFalse(app.getSharedPreferences("hidden_channels",0).getString(ch.id,"").contains("example.org"));
        app.getSharedPreferences("hidden_channels",0).edit().putString(ch.id,"bad").commit();
        assertEquals(ch.id,HiddenChannels.items(app).get(0).id);
        HiddenChannels.restore(app,ch.id);
        assertTrue(HiddenChannels.items(app).isEmpty());
    }
}
