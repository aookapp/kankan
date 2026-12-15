package app.kankantv.player;

import android.content.Context;
import android.content.ContextWrapper;
import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.util.List;
import java.util.zip.CRC32;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk={23,27,35},manifest=Config.NONE)
public class PersonalFeedsTest {
    private static final String LIVE="https://example.org/live.m3u8?stream=one";
    private static final String FEED="https://example.org/list.m3u";
    private Context app;

    @Before public void setUp(){
        app=RuntimeEnvironment.getApplication();
        assertTrue(PersonalFeeds.items(app).isEmpty());
    }

    private static byte[] playlist(String name,String url){
        return ("\uFEFF#EXTM3U\n#EXTINF:-1 group-title=\"External\","+name+"\n"+url+"\n")
                .getBytes(StandardCharsets.UTF_8);
    }

    @Test public void unnamedAddressesRemainIndividuallySelectable() throws Exception {
        PersonalFeeds.Item first=PersonalFeeds.save(app,null,"", "https://example.org/red",false,null);
        PersonalFeeds.Item next=PersonalFeeds.save(app,null,"", "https://example.org/green",false,null);
        assertNotEquals(first.name,next.name);
        assertEquals(2,PersonalFeeds.playback(app).size());
        assertNotEquals(PersonalFeeds.playback(app).get(0).name,PersonalFeeds.playback(app).get(1).name);
    }

    @Test public void liveLinkLifecycleAndPrivateStorage() throws Exception {
        PersonalFeeds.Item item=PersonalFeeds.save(app,null,"  "," "+LIVE+" ",false,null);
        assertEquals("自定义频道",item.name);
        assertFalse(item.subscription);
        assertEquals(1,item.count);
        assertEquals(item.id,PersonalFeeds.items(app).get(0).id);
        assertFalse(item.toString().contains(LIVE));
        Catalog.Entry line=PersonalFeeds.playback(app).get(0);
        assertEquals("我的频道",line.group);
        assertEquals(LIVE,line.url);
        assertEquals(line.id,PersonalFeeds.firstId(app,item.id));
        assertNull(line.operator);
        assertTrue(app.getSharedPreferences("monitor",0).getAll().isEmpty());
        assertFalse(new File(app.getFilesDir(),"extra.m3u").exists());
        PersonalFeeds.Item edited=PersonalFeeds.save(app,item.id,"新闻","https://example.org/news",false,null);
        assertEquals(item.id,edited.id);
        assertTrue(edited.updated>item.updated);
        assertNotEquals(line.id,PersonalFeeds.firstId(app,item.id));
        assertFalse(PersonalFeeds.refresh(app,edited,playlist("Wrong",LIVE)));
        PersonalFeeds.remove(app,edited.id);
        assertNull(PersonalFeeds.firstId(app,edited.id));
        assertTrue(PersonalFeeds.playback(app).isEmpty());
    }

    @Test public void rejectInjectionAndPrivateOrInvalidEndpointWithoutExposingIt() throws Exception {
        for(String bad:new String[]{"","https://localhost/a","http://127.0.0.1/private",
                "http://192.168.1.3/secret","file:///secret","https://test:private@example.org/secret",
                LIVE+"\r\n#EXTINF:-1,another",LIVE+"\u2028next","rtsp://example.org/live"}){
            PersonalFeeds.Error error=assertThrows(PersonalFeeds.Error.class,
                    ()->PersonalFeeds.save(app,null,"Test",bad,false,null));
            assertFalse(error.getMessage().contains("://"));
            assertFalse(error.getMessage().contains("secret"));
        }
        for(String name:new String[]{"x\n"+LIVE,"x\r#EXTINF:-1,test","x\u2029y","x\0",new String(new char[257]).replace('\0','A')}){
            assertThrows(PersonalFeeds.Error.class,()->PersonalFeeds.save(app,null,name,LIVE,false,null));
        }
        assertThrows(PersonalFeeds.Error.class,
                ()->PersonalFeeds.save(app,null,"bad","http://localhost/feed",true,playlist("One",LIVE)));
        assertTrue(PersonalFeeds.items(app).isEmpty());
    }

    @Test public void sanitizeSubscriptionsAndKeepTheFirstLiveAddressAcrossItems() throws Exception {
        PersonalFeeds.Item live=PersonalFeeds.save(app,null,"体育",LIVE,false,null);
        String source="#EXTM3U url-tvg=\"https://example.org/metadata\"\n"+
                "#EXTINF:-1 group-title=\"假分组\",同一地址\n"+LIVE+"\n"+
                "#EXTINF:-1,重复地址\nhttps://EXAMPLE.ORG:443/live.m3u8?stream=one\n"+
                "#EXTINF:-1,私网\nhttp://10.0.0.1/private\n"+
                "#EXTINF:-1,无效\njavascript:alert(1)\n"+
                "#EXTINF:-1 tvg-logo=\"https://example.org/logo\" group-title=\"央视\",新闻,高清\n"+
                "#EXTVLCOPT:http-user-agent=Other\nhttps://example.org/news.ts\n";
        PersonalFeeds.Item sub=PersonalFeeds.save(app,null,"",FEED,true,source.getBytes(StandardCharsets.UTF_8));
        assertEquals("我的订阅",sub.name);
        assertEquals(2,sub.count);
        assertEquals(PersonalFeeds.firstId(app,live.id),PersonalFeeds.firstId(app,sub.id));
        List<Catalog.Entry> channels=PersonalFeeds.playback(app);
        assertEquals(2,channels.size());
        assertEquals("体育",channels.get(0).name);
        assertEquals("新闻,高清",channels.get(1).name);
        assertEquals("#EXTINF:-1 group-title=\"央视\",新闻,高清",channels.get(1).info);
        PersonalFeeds.remove(app,live.id);
        assertEquals("同一地址",PersonalFeeds.playback(app).get(0).name);
        assertThrows(PersonalFeeds.Error.class,()->PersonalFeeds.save(app,null,"Duplicate",
                "https://EXAMPLE.ORG:443/list.m3u",true,playlist("Other",LIVE)));
    }

    private File localFile() {
        return new File(app.getNoBackupFilesDir(),"personal-feeds.bin");
    }

    // Force a disk decode with an unchanged payload, as after a process restart.
    private List<Catalog.Entry> reopen() {
        File file=localFile();
        assertTrue(file.setLastModified(file.lastModified()-5000));
        return PersonalFeeds.playback(app);
    }

    @Test public void groupsAndOptionalNumbersSurviveRenameReloadAndFailedRefresh() throws Exception {
        String text="#EXTM3U\n"
                +"#EXTINF:-1 tvg-id=\"drop\" tvg-logo=\"https://example.org/x\" group-title=\"  央视, 高清  \" tvg-chno=\"7\",新闻\n"
                +"#EXTVLCOPT:http-user-agent=Other\n"+LIVE+"\n"
                +"#EXTINF:-1 tvg-chno=\"9999\",城市\n#EXTGRP:河南频道\nhttps://example.org/city\n"
                +"#EXTINF:-1 tvg-chno=\"10000\",其它\nhttps://example.org/more\n"
                +"#EXTINF:-1 group-title=\"错\u202e组\",安全\nhttps://example.org/safe\n"
                +"#EXTINF:-1 group-title=\"A=attribute\" tvg-chno=\"0\",零\nhttps://example.org/zero\n";
        PersonalFeeds.Item item=PersonalFeeds.save(app,null,"来源",FEED,true,text.getBytes(StandardCharsets.UTF_8));
        PersonalFeeds.Item renamed=PersonalFeeds.save(app,item.id,"新名称",FEED,true,null);
        byte[] saved=Files.readAllBytes(localFile().toPath());
        assertThrows(PersonalFeeds.Error.class,()->PersonalFeeds.refresh(app,renamed,new byte[0]));
        assertArrayEquals(saved,Files.readAllBytes(localFile().toPath()));
        List<Catalog.Entry> channels=reopen();
        assertEquals(5,channels.size());
        assertEquals("#EXTINF:-1 group-title=\"央视, 高清\" tvg-chno=\"7\",新闻",channels.get(0).info);
        assertEquals("河南频道",channels.get(1).group);
        assertEquals(7,Catalog.channelNumber(channels.get(0)));
        assertEquals(9999,Catalog.channelNumber(channels.get(1)));
        for(int i=2;i<channels.size();i++) {
            assertEquals(PersonalFeeds.GROUP,channels.get(i).group);
            assertEquals(0,Catalog.channelNumber(channels.get(i)));
        }
        assertEquals("新名称",PersonalFeeds.items(app).get(0).name);
        assertTrue(PersonalFeeds.refresh(app,renamed,playlist("更新",LIVE)));
        List<Catalog.Entry> changed=reopen();
        assertEquals(1,changed.size());
        assertEquals("External",changed.get(0).group);
        assertEquals(0,Catalog.channelNumber(changed.get(0)));
    }

    @Test public void versionOneIsReadWithoutRewriteAndUpgradesOnSuccessfulEdit() throws Exception {
        ByteArrayOutputStream bytes=new ByteArrayOutputStream();
        try(DataOutputStream out=new DataOutputStream(bytes)) {
            out.writeInt(0x4b504601);out.writeInt(1);
            out.writeUTF("legacy");out.writeUTF("旧订阅");out.writeUTF(FEED);
            out.writeLong(12L);out.writeInt(1);out.writeUTF("旧频道");out.writeUTF(LIVE);
            CRC32 crc=new CRC32();crc.update(bytes.toByteArray());
            out.writeInt((int)crc.getValue());
        }
        Files.write(localFile().toPath(),bytes.toByteArray());
        assertFalse(PersonalFeeds.damaged(app));
        assertEquals("legacy",PersonalFeeds.items(app).get(0).id);
        Catalog.Entry old=PersonalFeeds.playback(app).get(0);
        assertEquals(PersonalFeeds.GROUP,old.group);
        assertEquals(0,Catalog.channelNumber(old));
        assertArrayEquals(bytes.toByteArray(),Files.readAllBytes(localFile().toPath()));
        PersonalFeeds.save(app,null,"增加",FEED+"?new",true,playlist("新频道","https://example.org/new"));
        assertEquals(0x4b504602,ByteBuffer.wrap(Files.readAllBytes(localFile().toPath())).getInt());
        List<Catalog.Entry> channels=reopen();
        assertEquals(2,channels.size());
        assertEquals(old.id,channels.get(0).id);
        assertEquals("旧频道",channels.get(0).name);
        assertEquals("我的频道",channels.get(0).group);
        assertEquals("External",channels.get(1).group);
        assertEquals(0,backups().length);
    }

    @Test public void renameReusesOnlyMatchingSourceAndOldDownloadsCannotOverwriteChanges() throws Exception {
        PersonalFeeds.Item first=PersonalFeeds.save(app,null,"A",FEED,true,playlist("One",LIVE));
        PersonalFeeds.Item renamed=PersonalFeeds.save(app,first.id,"B",FEED,true,null);
        assertFalse(PersonalFeeds.refresh(app,first,playlist("Late",LIVE)));
        assertEquals("One",PersonalFeeds.playback(app).get(0).name);
        assertThrows(PersonalFeeds.Error.class,()->PersonalFeeds.save(app,first.id,"C",FEED+"?new",true,null));
        assertEquals("B",PersonalFeeds.items(app).get(0).name);
        assertTrue(PersonalFeeds.refresh(app,renamed,playlist("Two",LIVE)));
        assertFalse(PersonalFeeds.refresh(app,renamed,playlist("Late",LIVE)));
        assertEquals("Two",PersonalFeeds.playback(app).get(0).name);
        PersonalFeeds.Item latest=PersonalFeeds.items(app).get(0);
        PersonalFeeds.remove(app,first.id);
        assertFalse(PersonalFeeds.refresh(app,latest,playlist("Late",LIVE)));
        assertThrows(PersonalFeeds.Error.class,()->PersonalFeeds.save(app,first.id,"Deleted",FEED,false,null));
        assertTrue(PersonalFeeds.items(app).isEmpty());
    }

    @Test public void failedRefreshAndWriteKeepTheLastGoodSnapshot() throws Exception {
        PersonalFeeds.Item original=PersonalFeeds.save(app,null,"stable",FEED,true,playlist("News",LIVE));
        byte[] hls=("#EXTM3U\n#EXT-X-TARGETDURATION:5\n#EXTINF:5,clip\n"+LIVE).getBytes(StandardCharsets.UTF_8);
        for(byte[] bad:new byte[][]{null,new byte[0],new byte[PersonalFeeds.MAX_BYTES+1],hls,
                "not a playlist".getBytes(StandardCharsets.UTF_8),playlist("private","http://127.0.0.1/news")}){
            assertThrows(PersonalFeeds.Error.class,()->PersonalFeeds.refresh(app,original,bad));
        }
        assertEquals(original.updated,PersonalFeeds.items(app).get(0).updated);
        assertEquals("News",PersonalFeeds.playback(app).get(0).name);
        Context missingStorage=new ContextWrapper(app){
            @Override public File getNoBackupFilesDir(){return null;}
        };
        assertThrows(IOException.class,()->PersonalFeeds.save(missingStorage,null,"unavailable",LIVE,false,null));
        assertEquals("News",PersonalFeeds.playback(app).get(0).name);
    }

    @Test public void snapshotsAreImmutableAndChangedFilesAreRevalidated() throws Exception {
        PersonalFeeds.Item item=PersonalFeeds.save(app,null,"stable",FEED,true,playlist("News",LIVE));
        List<PersonalFeeds.Item> items=PersonalFeeds.items(app);
        List<Catalog.Entry> channels=PersonalFeeds.playback(app);
        assertSame(items,PersonalFeeds.items(app));
        assertSame(channels,PersonalFeeds.playback(app));
        assertThrows(UnsupportedOperationException.class,items::clear);
        assertThrows(UnsupportedOperationException.class,channels::clear);
        File f=new File(app.getNoBackupFilesDir(),"personal-feeds.bin");
        byte[] saved=Files.readAllBytes(f.toPath());
        byte[] corrupt=saved.clone();
        corrupt[corrupt.length-1]^=1;
        try(FileOutputStream out=new FileOutputStream(f)){out.write(corrupt);}
        assertTrue(f.setLastModified(f.lastModified()-5000));
        assertTrue(PersonalFeeds.items(app).isEmpty());
        assertTrue(PersonalFeeds.playback(app).isEmpty());
        assertNull(PersonalFeeds.firstId(app,item.id));
        assertThrows(IOException.class,()->PersonalFeeds.save(app,null,"Other",LIVE,false,null));
        try(FileOutputStream out=new FileOutputStream(f)){out.write(saved);}
        assertEquals(item.id,PersonalFeeds.items(app).get(0).id);
        assertEquals("News",PersonalFeeds.playback(app).get(0).name);
        assertTrue(PersonalFeeds.refresh(app,item,playlist("Changed",LIVE)));
        assertEquals("News",channels.get(0).name);
        assertEquals("Changed",PersonalFeeds.playback(app).get(0).name);
    }

    @Test public void twoRefreshesOfOneRevisionCannotBothWin() throws Exception {
        PersonalFeeds.Item old=PersonalFeeds.save(app,null,"News",FEED,true,playlist("Old",LIVE));
        ExecutorService pool=Executors.newFixedThreadPool(2);
        CountDownLatch start=new CountDownLatch(1);
        try{
            Future<Boolean> a=pool.submit(()->{
                start.await();
                return PersonalFeeds.refresh(app,old,playlist("A",LIVE));
            });
            Future<Boolean> b=pool.submit(()->{
                start.await();
                return PersonalFeeds.refresh(app,old,playlist("B",LIVE));
            });
            start.countDown();
            boolean first=a.get(10,TimeUnit.SECONDS);
            assertNotEquals(first,b.get(10,TimeUnit.SECONDS));
            assertEquals(first?"A":"B",PersonalFeeds.playback(app).get(0).name);
        }finally{
            pool.shutdownNow();
        }
    }

    @Test public void rejectedLargeSubscriptionDoesNotReplaceOtherChannels() throws Exception {
        PersonalFeeds.Item saved=PersonalFeeds.save(app,null,"Live",LIVE,false,null);
        StringBuilder many=new StringBuilder("#EXTM3U\n");
        for(int i=0;i<2000;i++)many.append("#EXTINF:-1,N\nhttps://example.org/").append(i).append('\n');
        byte[] bytes=many.toString().getBytes(StandardCharsets.UTF_8);
        assertTrue(bytes.length<PersonalFeeds.MAX_BYTES);
        PersonalFeeds.Error error=assertThrows(PersonalFeeds.Error.class,
                ()->PersonalFeeds.save(app,null,"Big",FEED,true,bytes));
        assertTrue(error.getMessage().contains("2,000"));
        assertEquals(1,PersonalFeeds.items(app).size());
        assertEquals(saved.id,PersonalFeeds.items(app).get(0).id);
    }

    private File[] backups(){
        return app.getNoBackupFilesDir().listFiles((dir,name)->name.startsWith("personal-feeds-damaged-"));
    }

    @Test public void recoveryPreservesEachDamagedSnapshotBeforeAcceptingNewChannels() throws Exception {
        File source=new File(app.getNoBackupFilesDir(),"personal-feeds.bin");
        assertFalse(PersonalFeeds.damaged(app));
        assertFalse(PersonalFeeds.recover(app));
        byte[] broken={1,2,3};
        Files.write(source.toPath(),broken);
        assertTrue(PersonalFeeds.damaged(app));
        assertTrue(PersonalFeeds.recover(app));
        assertEquals(1,backups().length);
        File first=backups()[0];
        assertArrayEquals(broken,Files.readAllBytes(first.toPath()));
        assertFalse(PersonalFeeds.damaged(app));
        PersonalFeeds.save(app,null,"Restored",LIVE,false,null);
        assertEquals("Restored",PersonalFeeds.playback(app).get(0).name);

        byte[] failedCrc=Files.readAllBytes(source.toPath());
        failedCrc[failedCrc.length-1]^=1;
        long before=source.lastModified();
        Files.write(source.toPath(),failedCrc);
        assertTrue(source.setLastModified(before-5000));
        assertTrue(PersonalFeeds.damaged(app));
        assertTrue(PersonalFeeds.recover(app));
        File[] both=backups();
        assertEquals(2,both.length);
        File second=first.equals(both[0])?both[1]:both[0];
        assertArrayEquals(broken,Files.readAllBytes(first.toPath()));
        assertArrayEquals(failedCrc,Files.readAllBytes(second.toPath()));
        assertFalse(PersonalFeeds.recover(app));
        assertTrue(PersonalFeeds.items(app).isEmpty());
        PersonalFeeds.save(app,null,"More",FEED,true,playlist("New",LIVE));
        assertEquals("New",PersonalFeeds.playback(app).get(0).name);
    }

    @Test public void confirmationRevalidatesAndNeverMovesARepairedFile() throws Exception {
        File source=new File(app.getNoBackupFilesDir(),"personal-feeds.bin");
        PersonalFeeds.save(app,null,"Keep",LIVE,false,null);
        byte[] good=Files.readAllBytes(source.toPath());
        byte[] bad=good.clone();
        bad[bad.length-1]^=1;
        long timestamp=source.lastModified()-5000;
        Files.write(source.toPath(),bad);
        assertTrue(source.setLastModified(timestamp));
        assertTrue(PersonalFeeds.damaged(app));
        Files.write(source.toPath(),good);
        assertTrue(source.setLastModified(timestamp));
        assertFalse(PersonalFeeds.recover(app));
        assertFalse(PersonalFeeds.damaged(app));
        assertEquals(0,backups().length);
        assertArrayEquals(good,Files.readAllBytes(source.toPath()));
        assertEquals("Keep",PersonalFeeds.playback(app).get(0).name);
    }

    @Test public void inaccessibleStorageIsNotCorruption() throws Exception {
        PersonalFeeds.save(app,null,"Keep",LIVE,false,null);
        Context blocked=new ContextWrapper(app){
            @Override public File getNoBackupFilesDir(){throw new SecurityException();}
        };
        assertTrue(PersonalFeeds.items(blocked).isEmpty());
        assertTrue(PersonalFeeds.playback(blocked).isEmpty());
        assertFalse(PersonalFeeds.damaged(blocked));
        assertThrows(IOException.class,()->PersonalFeeds.recover(blocked));
        Context missing=new ContextWrapper(app){
            @Override public File getNoBackupFilesDir(){return null;}
        };
        assertFalse(PersonalFeeds.damaged(missing));
        assertThrows(IOException.class,()->PersonalFeeds.recover(missing));
        assertEquals("Keep",PersonalFeeds.playback(app).get(0).name);
        assertEquals(0,backups().length);
    }
}
