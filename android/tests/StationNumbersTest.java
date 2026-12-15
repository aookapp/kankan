package app.kankantv.player;

import android.content.Context;
import android.content.SharedPreferences;
import app.kankantv.player.ChannelGuide.Channel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;

import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk={27,35})
public class StationNumbersTest {
    private Context c;
    private SharedPreferences numbers;

    @Before public void setup() {
        c=RuntimeEnvironment.getApplication();
        TestAccess.accept(c);
        Node.busy=Node.watching=false;
        CarrierDirectory.activate(null);
        Regional.invalidate();
        Lists.migrate(c);
        Node.prefs(c).edit().putString("profile","cn").putBoolean(Regional.AUTO,false).commit();
        numbers=c.getSharedPreferences(StationNumbers.PREFS,Context.MODE_PRIVATE);
        numbers.edit().clear().commit();
    }
    @After public void close(){
        Regional.invalidate();
        CarrierDirectory.activate(null);
    }
    private byte[] rows(String... names){
        StringBuilder text=new StringBuilder("#EXTM3U\n");
        for(int i=0;i<names.length;i++)
            text.append("#EXTINF:-1 group-title=\"频道\",").append(names[i]).append("\nhttps://example.org/n/").append(i).append(".m3u8\n");
        return text.toString().getBytes(StandardCharsets.UTF_8);
    }
    private List<Channel> load(String... names)throws Exception {
        Lists.put(c,"cn",rows(names));
        return StationNumbers.assign(c,ChannelGuide.load(c));
    }
    private List<Integer> nums(List<Channel> rows){
        List<Integer> result=new ArrayList<>();
        for(Channel row:rows)result.add(row.number);
        return result;
    }

    private static String local(String group,String name,int number,String key) {
        String preferred = number==0 ? "" : " tvg-chno=\""+number+"\"";
        return "#EXTINF:-1 group-title=\""+group+"\""+preferred+","+name+
                "\nhttps://example.org/user/"+key+".m3u8\n";
    }

    private static byte[] playlist(String lines) {
        return ("#EXTM3U\n"+lines).getBytes(StandardCharsets.UTF_8);
    }

    private PersonalFeeds.Item personal(String lines) throws Exception {
        return PersonalFeeds.save(c,null,"自订","https://example.org/subscription.m3u",true,playlist(lines));
    }

    private List<Channel> accept() {
        return StationNumbers.assign(c,ChannelGuide.load(c));
    }

    @Test public void fileHintsAreReservedBeforeFillingGapsAndNeverReplaceRetiredSlots() throws Exception {
        Lists.saveExtra(c,playlist(local("甲","自动",0,"auto")+local("甲","主台",1,"main")
                +local("乙","重复",1,"dup")+local("乙","尾号",9999,"last")));
        List<Channel> first=accept();
        assertEquals(Arrays.asList(1,2,3,9999),nums(first));
        assertEquals("主台",StationNumbers.find(first,1).name);
        assertEquals("自动",StationNumbers.find(first,2).name);
        assertEquals("重复",StationNumbers.find(first,3).name);
        Lists.saveExtra(c,playlist(local("甲","替代",1,"new")+local("甲","自动",88,"moved")));
        List<Channel> next=accept();
        assertEquals(Arrays.asList(2,4),nums(next));
        assertNull(StationNumbers.find(next,1));
        assertEquals("自动",StationNumbers.find(next,2).name);
        Lists.saveExtra(c,playlist(local("甲","主台",99,"returned")));
        assertEquals("主台",StationNumbers.find(accept(),1).name);
    }

    @Test public void legacyUngroupedPreferenceMovesOnlyOnUnambiguousAcceptedSnapshot() throws Exception {
        Node.prefs(c).edit().putString("profile","extra").commit();
        PersonalFeeds.Item item=personal(local("","新闻",366,"old"));
        Channel old=accept().get(0);
        assertEquals("我的频道",old.group);
        assertEquals(366,old.number);
        assertEquals(UUID.nameUUIDFromBytes("personal:新闻".getBytes(StandardCharsets.UTF_8)).toString(),old.id);
        ChannelGuide.toggleFavorite(c,old);
        HiddenChannels.hide(c,old);
        Node.prefs(c).edit().putString("lastStation",old.id).commit();
        assertTrue(PersonalFeeds.refresh(c,item,playlist(local("新分组","新闻",808,"new"))));
        Channel draft=ChannelGuide.load(c).get(0);
        assertNotEquals(old.id,draft.id);
        assertTrue(HiddenChannels.contains(c,old.id));
        assertFalse(HiddenChannels.contains(c,draft.id));
        assertTrue(ChannelGuide.favorite(c,old.id));
        assertFalse(ChannelGuide.favorite(c,draft.id));
        Channel accepted=accept().get(0);
        assertTrue(accepted.matchesId(old.id));
        assertEquals(old.number,accepted.number);
        assertEquals(accepted.id,Node.prefs(c).getString("lastStation",""));
        assertTrue(ChannelGuide.favorite(c,accepted));
        assertTrue(HiddenChannels.visible(c,accept()).isEmpty());
        assertEquals(1,HiddenChannels.items(c).size());
        assertEquals(366,accept().get(0).number);
    }

    @Test public void ambiguousPersonalNamesAreNotMigratedEvenIfOneLaterDisappears() throws Exception {
        Node.prefs(c).edit().putString("profile","extra").commit();
        PersonalFeeds.Item item=personal(local("我的频道","新闻",36,"old"));
        Channel old=accept().get(0);
        ChannelGuide.toggleFavorite(c,old);HiddenChannels.hide(c,old);
        String south=local("南","新闻",36,"south");
        assertTrue(PersonalFeeds.refresh(c,item,playlist(local("北","新闻",36,"north")+south)));
        List<Channel> split=accept();
        assertEquals(2,split.size());
        assertNotEquals(split.get(0).id,split.get(1).id);
        assertNotEquals(split.get(0).number,split.get(1).number);
        assertTrue(HiddenChannels.contains(c,old.id));
        assertTrue(ChannelGuide.favorite(c,old.id));
        for(Channel row:split){
            assertFalse(row.matchesId(old.id));
            assertFalse(ChannelGuide.favorite(c,row));
            assertFalse(HiddenChannels.contains(c,row.id));
            assertNotEquals(old.number,row.number);
        }
        assertTrue(PersonalFeeds.refresh(c,PersonalFeeds.items(c).get(0),playlist(south)));
        Channel only=accept().get(0);
        assertFalse(ChannelGuide.favorite(c,only));
        assertFalse(HiddenChannels.contains(c,only.id));
        assertNotEquals(old.number,only.number);
    }

    @Test public void mixedPersonalHintsStayInThePrivateRange() throws Exception {
        personal(local("北","综合",1,"north")+local("南","综合",5666,"south")
                +local("西","民生",5000,"west"));
        List<Channel> all=load("CCTV1");
        assertEquals(Arrays.asList(1,5000,5001,5666),nums(all));
        assertFalse(StationNumbers.find(all,1).personal);
        assertEquals("南",StationNumbers.find(all,5666).group);
        assertEquals("北",StationNumbers.find(all,5001).group);
    }

    @Test public void upgradingToMixedModeDoesNotDropAnExplicitHighNumber() throws Exception {
        Node.prefs(c).edit().putString("profile","extra").commit();
        personal(local("北","民生",1,"north")+local("东","民生",5000,"east")+local("南","民生",9999,"south"));
        assertEquals(Arrays.asList(1,5000,9999),nums(accept()));
        Node.prefs(c).edit().putString("profile","cn").commit();
        List<Channel> active=load("CCTV1");
        assertEquals(Arrays.asList(1,5000,5001,9999),nums(active));
        assertEquals("北",StationNumbers.find(active,5001).group);
        assertEquals("东",StationNumbers.find(active,5000).group);
        assertEquals("南",StationNumbers.find(active,9999).group);
        assertEquals(nums(active),nums(accept()));
    }

    @Test public void sparseOfficialNumbersSurviveChangingSourcesAndFiltering() throws Exception {
        List<Channel> all=load("CCTV-5+","CCTV8K","CCTV16","CCTV-4K","CCTV3","CCTV1","CCTV5","CCTV4");
        assertEquals(Arrays.asList(1,3,4,5,16,18,19,20),nums(all));
        assertEquals("CCTV-4K",StationNumbers.find(all,19).name);
        assertEquals("CCTV5",StationNumbers.find(all,5).name);
        assertNull(StationNumbers.find(all,2));
        Channel old=StationNumbers.find(all,16);
        ChannelGuide.toggleFavorite(c,old);
        HiddenChannels.hide(c,all.get(0));
        List<Channel> visible=HiddenChannels.visible(c,all);
        assertEquals(0,StationNumbers.number(visible,all.get(0)));
        assertNull(StationNumbers.find(visible,1));
        assertEquals(16,StationNumbers.number(visible,old));
        assertEquals(Collections.singletonList(16),nums(ChannelGuide.filter(c,visible,"","",true)));
        assertEquals(Arrays.asList(1,2,5,16),nums(load("CCTV16","CCTV2","CCTV1","CCTV5")));
        assertEquals(Arrays.asList(1,3,5),nums(load("CCTV3","CCTV5","CCTV1")));
        assertEquals("CCTV-16奥林匹克",StationNumbers.find(load("CCTV-16奥林匹克"),16).name);
        assertEquals(36,load("河南卫视高清").get(0).number);
        assertEquals(36,load("河南卫视").get(0).number);
    }

    @Test public void appendingAndRetiringDoNotReassignAnotherChannel() throws Exception {
        List<Channel> original=load("B","A");
        assertEquals("A",original.get(0).name);
        assertEquals(Arrays.asList(101,102),nums(original));
        assertTrue(StationNumbers.assign(c,Collections.<Channel>emptyList()).isEmpty());
        List<Channel> updated=load("C","A");
        assertEquals(Arrays.asList(101,103),nums(updated));
        assertNull(StationNumbers.find(updated,102));
        assertEquals(Arrays.asList(101,102,103),nums(load("C","B","A")));
        List<Channel> pair=load("A","CCTV1");
        assertEquals(Arrays.asList(1,101),nums(pair));
        assertEquals("A",StationNumbers.find(pair,101).name);
        assertEquals(0,StationNumbers.number(pair,original.get(1)));
        assertNull(StationNumbers.find(pair,-1));
        assertNull(StationNumbers.find(pair,0));
        assertNull(StationNumbers.find(pair,10000));
    }

    @Test public void standaloneNumbersStartAtOneAndKeepOriginalOrder() throws Exception {
        Node.save(c,rows("Z","CCTV-16","A"),true);
        List<Channel> first=StationNumbers.assign(c,ChannelGuide.load(c));
        assertEquals(Arrays.asList(1,2,3),nums(first));
        assertEquals("Z",first.get(0).name);
        assertEquals("CCTV-16",first.get(1).name);
        Node.save(c,rows("B","A","Z"),true);
        List<Channel> next=StationNumbers.assign(c,ChannelGuide.load(c));
        assertEquals(Arrays.asList(1,3,4),nums(next));
        assertEquals("B",next.get(2).name);
        Node.save(c,rows("B","CCTV-16","A","Z"),true);
        assertEquals("CCTV-16",StationNumbers.find(StationNumbers.assign(c,ChannelGuide.load(c)),2).name);
    }

    @Test public void userLabelsCannotTakeManagedSlots() throws Exception {
        PersonalFeeds.save(c,null,"CCTV1","https://example.org/theme.m3u8",false,null);
        List<Channel> active=load("CCTV1","CCTV3");
        assertEquals(Arrays.asList(1,3,5000),nums(active));
        assertFalse(StationNumbers.find(active,1).personal);
        assertTrue(StationNumbers.find(active,5000).personal);
        List<Channel> later=load("CCTV3");
        assertEquals(Arrays.asList(3,5000),nums(later));
        assertNull(StationNumbers.find(later,1));
    }

    @Test public void emptyStartDoesNotConsumeNumbersAndMixedProfilesKeepPrivateOrdinals() throws Exception {
        Node.prefs(c).edit().putString("profile","extra").commit();
        assertTrue(StationNumbers.assign(c,ChannelGuide.load(c)).isEmpty());
        assertTrue(numbers.getAll().isEmpty());
        PersonalFeeds.save(c,null,"私人收藏","https://example.org/mine.m3u8",false,null);
        List<Channel> standalone=StationNumbers.assign(c,ChannelGuide.load(c));
        assertEquals(Collections.singletonList(1),nums(standalone));
        Node.prefs(c).edit().putString("profile","cn").commit();
        List<Channel> mixed=load("CCTV1");
        assertEquals(Arrays.asList(1,5000),nums(mixed));
        assertEquals(standalone.get(0).id,mixed.get(1).id);
        Node.prefs(c).edit().putString("profile","extra").commit();
        assertEquals(Collections.singletonList(5000),nums(StationNumbers.assign(c,ChannelGuide.load(c))));
    }

    @Test public void discardedLoadsAndUnchangedCataloguesDoNotWrite() throws Exception {
        Lists.put(c,"cn",rows("B","CCTV4K","A"));
        List<Channel> rejected=ChannelGuide.load(c);
        assertTrue(numbers.getAll().isEmpty());
        List<Channel> assigned=StationNumbers.assign(c,rejected);
        assertEquals("B",rejected.get(0).name);
        assertEquals("CCTV4K",assigned.get(0).name);
        AtomicInteger writes=new AtomicInteger();
        SharedPreferences.OnSharedPreferenceChangeListener listener=(prefs,key)->writes.incrementAndGet();
        numbers.registerOnSharedPreferenceChangeListener(listener);
        try {
            assertEquals(nums(assigned),nums(load("A","B","CCTV4K")));
            assertEquals(0,writes.get());
            load("A","C","CCTV4K");
            assertTrue(writes.get()>0);
        } finally { numbers.unregisterOnSharedPreferenceChangeListener(listener); }
    }

    @Test public void damagedOrCollidingAssignmentsAreRepairedWithoutUsingReservedSlots() throws Exception {
        List<Channel> old=load("A","B","C","CCTV5");
        String keyA="b."+StationNumbers.find(old,101).numberKey;
        String keyB="b."+StationNumbers.find(old,102).numberKey;
        String keyC="b."+StationNumbers.find(old,103).numberKey;
        numbers.edit().putInt(keyB,101).putString(keyC,"broken").putInt("owner.5",0)
                .putInt("b."+UUID.randomUUID(),2).putInt("unrelated",110).commit();
        List<Channel> corrected=load("B","A","CCTV5","C");
        assertEquals(Arrays.asList(5,101,102,103),nums(corrected));
        assertEquals("CCTV5",StationNumbers.find(corrected,5).name);
        assertNotEquals(numbers.getInt(keyA,0),numbers.getInt(keyB,0));
        assertTrue(numbers.getInt(keyC,0)>=101);
        assertFalse(numbers.contains("unrelated"));
        Map<String,?> saved=numbers.getAll();
        for(String key:saved.keySet())assertFalse(key.contains("example.org"));
        assertEquals(nums(corrected),nums(load("C","B","A","CCTV5")));
        assertEquals(saved,numbers.getAll());
    }

    @Test @Config(sdk=27) public void exhaustionDoesNotRecycleRetiredNumbers() throws Exception {
        SharedPreferences.Editor edit=numbers.edit().putBoolean("mixed",true);
        for(int n=1;n<=4999;n++)edit.putInt("p."+new UUID(0,n),n);
        edit.commit();
        PersonalFeeds.save(c,null,"个人频道","https://example.org/p.m3u8",false,null);
        List<Channel> last=load("CCTV1");
        assertEquals(Arrays.asList(1,9999),nums(last));
        assertEquals("个人频道",StationNumbers.find(last,9999).name);
        PersonalFeeds.save(c,null,"新频道","https://example.org/next.m3u8",false,null);
        List<Channel> active=load("CCTV1");
        assertEquals(Arrays.asList(1,9999,0),nums(active));
        assertEquals("个人频道",StationNumbers.find(active,9999).name);
        assertEquals("新频道",active.get(2).name);
        assertTrue(active.get(2).personal);
        assertNull(StationNumbers.find(active,0));
        assertEquals(4999,numbers.getInt("p."+new UUID(0,4999),0));
        Map<String,?> full=numbers.getAll();
        assertEquals(nums(active),nums(load("CCTV1")));
        assertEquals(full,numbers.getAll());
    }

    @Test public void switchingProviderDoesNotReuseAnUnrelatedLocalIdentity() throws Exception {
        Regional.saveDirectory(c,Files.readAllBytes(Paths.get(System.getenv("KANKAN_REGION_INDEX"))));
        Node.prefs(c).edit().putString("profile","custom").putString("region","41")
                .putString("carrier","mobile").commit();
        Regional.install(c,"hnyd",rows("新闻综合"));
        Channel original=StationNumbers.assign(c,ChannelGuide.load(c)).get(0);
        ChannelGuide.toggleFavorite(c,original);
        Node.prefs(c).edit().putString("carrier","telecom").commit();
        Regional.install(c,"hndx",rows("新闻综合"));
        Channel other=StationNumbers.assign(c,ChannelGuide.load(c)).get(0);
        assertNotEquals(original.id,other.id);
        assertNotEquals(original.number,other.number);
        assertFalse(ChannelGuide.favorite(c,other));
        Node.prefs(c).edit().putString("carrier","mobile").commit();
        Channel restored=StationNumbers.assign(c,ChannelGuide.load(c)).get(0);
        assertEquals(original.number,restored.number);
        assertTrue(ChannelGuide.favorite(c,restored));
    }
}
