package app.kankantv.player;

import android.app.Dialog;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.os.Build;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.ShadowDialog;
import static org.junit.Assert.*;

/** Use the release resources and real activity lifecycle. Replace only external I/O. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk={23,24,25,26,27,30,35},qualifiers="zh-rCN-w360dp-h720dp-port-mdpi")
public class LegacyStartupTest {
    public static class Offline extends LiveActivity {
        int plays, work;
        @Override boolean networkAvailable(){return true;}
        @Override void regionTask(Runnable task){work++;}
        @Override void regionLookupTask(Runnable task){work++;}
        @Override void readGuide(boolean online,boolean silent){if(online)work++;else super.readGuide(false,silent);}
        @Override LiveSession createEngine(LiveEngine.Listener e){
            return new LiveSession(){
                public void play(String url){plays++;e.onSize(1920,1080);e.onPlaying();}
                public void pause(){}
                public void resume(){e.onPlaying();}
                public void release(){}
            };
        }
    }
    private static Button button(View root,String label){
        if(root instanceof Button && label.contentEquals(((Button)root).getText()))return (Button)root;
        if(root instanceof ViewGroup){
            ViewGroup group=(ViewGroup)root;
            for(int i=0;i<group.getChildCount();i++){
                Button b=button(group.getChildAt(i),label);
                if(b!=null)return b;
            }
        }
        return null;
    }
    private static void choose(String label){
        Dialog d=ShadowDialog.getLatestDialog();
        assertNotNull(d);assertTrue(d.isShowing());
        Button b=button(d.getWindow().getDecorView(),label);
        assertNotNull(label,b);assertTrue(b.performClick());
        assertFalse(d.isShowing());
    }
    private static void assertIdle(Offline a){
        assertFalse(Terms.ready(a));
        assertFalse(Terms.online(a));assertNoReports(a);
        assertFalse(a.canView());
        assertFalse(a.rendering);
        assertEquals(0,a.work);
        assertEquals(0,a.plays);
    }
    private static void assertNoReports(Offline a){
        assertFalse(a.prefs().getBoolean("httpConsent",false));
        assertFalse(a.prefs().getBoolean("communityAuto",false));
        assertFalse(ReportSync.enabled(a));
    }

    @Test @Config(sdk={23,27}) public void searchRestoresHeightWhenLegacyKeyboardHides() {
        int minimum=288;
        // Full-height Flyme window, visible frame reduced by the keyboard.
        assertEquals(759,SearchKeyboard.overlap(0,2160,1401,minimum));
        assertEquals(0,SearchKeyboard.overlap(0,2160,2160,minimum));
        // A window that the OS already reduced must not subtract the inset again.
        assertEquals(0,SearchKeyboard.overlap(0,1401,1401,minimum));
        assertEquals(759,SearchKeyboard.overlap(84,2076,1401,minimum));
        assertEquals(0,SearchKeyboard.overlap(0,2160,2016,minimum));
        assertEquals(0,SearchKeyboard.overlap(0,2160,0,minimum));
    }

    private static boolean bundled(Context c) {
        boolean hasList=AppConfig.hasList(c,"cn") || AppConfig.hasList(c,"hn");
        String edition=System.getenv("KANKAN_BUILD_EDITION");
        if("Community".equalsIgnoreCase(edition))assertFalse("Community has no built-in list",hasList);
        if("Personal".equalsIgnoreCase(edition))assertTrue("Personal includes channels",hasList);
        return hasList;
    }

    private static LauncherIcon expectedDefault(Context c){
        return bundled(c)?LauncherIcon.WINK:LauncherIcon.SUN;
    }

    private static String expectedName(Context c){
        return bundled(c)?"看看电视":"看看TV";
    }

    private static int banner(LauncherIcon icon){
        switch(icon){
            case SUN: return R.drawable.tv_banner;
            case WINK: return R.drawable.tv_banner_wink;
            case RETRO: return R.drawable.tv_banner_retro;
            case NIGHT: return R.drawable.tv_banner_night;
            case MINT: return R.drawable.tv_banner_mint;
            default: throw new AssertionError(icon);
        }
    }

    private static String originalSlot(LauncherIcon icon){
        switch(icon){
            case SUN: return "LaunchSun";
            case WINK: return "LaunchWink";
            case RETRO: return "LaunchRetro";
            case NIGHT: return "LaunchNight";
            case MINT: return "LaunchMint";
            default: throw new AssertionError(icon);
        }
    }

    private static LauncherIcon artworkForSlot(Context c,LauncherIcon slot){
        if(bundled(c)){
            if(slot==LauncherIcon.SUN)return LauncherIcon.WINK;
            if(slot==LauncherIcon.WINK)return LauncherIcon.SUN;
        }
        return slot;
    }

    private static void assertLauncher(Context c,LauncherIcon artwork){
        PackageManager pm=c.getPackageManager();
        String slot="app.kankantv.player."+originalSlot(artworkForSlot(c,artwork));
        for(String category:new String[]{Intent.CATEGORY_LAUNCHER,Intent.CATEGORY_LEANBACK_LAUNCHER}){
            Intent intent=new Intent(Intent.ACTION_MAIN).addCategory(category).setPackage(c.getPackageName());
            java.util.List<ResolveInfo> entries=pm.queryIntentActivities(intent,0);
            assertEquals("Single "+category+" entry for "+artwork,1,entries.size());
            android.content.pm.ActivityInfo activity=entries.get(0).activityInfo;
            assertEquals(slot,activity.name);
            assertEquals(LiveActivity.class.getName(),activity.targetActivity);
            assertEquals(expectedName(c),activity.loadLabel(pm).toString());
            assertEquals(artwork.icon,activity.icon);
            assertEquals(banner(artwork),activity.banner);
            assertNotNull(c.getDrawable(activity.icon));
            assertNotNull(c.getDrawable(activity.banner));
        }
    }

    @Test @Config(sdk={23,27,35}) public void phoneAndTvLaunchersRetainExactlyOneEntry(){
        Context c=RuntimeEnvironment.getApplication();
        PackageManager pm=c.getPackageManager();
        LauncherIcon initial=expectedDefault(c);
        assertEquals(expectedName(c),LauncherIcon.appName(c));
        assertEquals(expectedName(c),pm.getApplicationLabel(c.getApplicationInfo()).toString());
        assertEquals(initial.icon,c.getApplicationInfo().icon);
        assertEquals(banner(initial),c.getApplicationInfo().banner);
        assertEquals(initial,LauncherIcon.defaultFor(c));
        assertEquals(initial,LauncherIcon.current(c));
        assertLauncher(c,initial);
        for(LauncherIcon icon:LauncherIcon.values()){
            assertTrue("Activate "+icon,LauncherIcon.select(c,icon));
            assertEquals(icon,LauncherIcon.current(c));
            assertLauncher(c,icon);
        }
        assertTrue(LauncherIcon.select(c,initial));
        assertLauncher(c,initial);
    }

    @Test @Config(sdk={23,27,35}) public void upgradePreservesAnEntryBeforeAnyActivityCanRepairAliases(){
        Context c=RuntimeEnvironment.getApplication();
        PackageManager pm=c.getPackageManager();
        for(LauncherIcon previous:LauncherIcon.values()){
            // Simulate the old component override, independently of today's artwork.
            // Previously a non-default selection always disabled LaunchSun.
            for(LauncherIcon slot:LauncherIcon.values()){
                ComponentName component=new ComponentName(c.getPackageName(),
                        "app.kankantv.player."+originalSlot(slot));
                pm.setComponentEnabledSetting(component,slot==previous?
                        PackageManager.COMPONENT_ENABLED_STATE_ENABLED:
                        PackageManager.COMPONENT_ENABLED_STATE_DISABLED,PackageManager.DONT_KILL_APP);
            }
            Node.prefs(c).edit().putString("launcher.icon",previous.name()).commit();
            assertLauncher(c,artworkForSlot(c,previous));
            assertTrue(LauncherIcon.reconcile(c));
            assertEquals(previous,LauncherIcon.current(c));
            assertLauncher(c,previous);
            assertTrue(LauncherIcon.reconcile(c));
            assertLauncher(c,previous);
        }
        Node.prefs(c).edit().remove("launcher.icon").commit();
        for(LauncherIcon slot:LauncherIcon.values()){
            pm.setComponentEnabledSetting(new ComponentName(c.getPackageName(),
                    "app.kankantv.player."+originalSlot(slot)),
                    PackageManager.COMPONENT_ENABLED_STATE_DEFAULT,PackageManager.DONT_KILL_APP);
        }
        assertLauncher(c,expectedDefault(c));
        assertTrue(LauncherIcon.reconcile(c));
        assertEquals(expectedDefault(c),LauncherIcon.current(c));
        assertLauncher(c,expectedDefault(c));
    }

    @Test @Config(sdk={23,27,35}) public void headerUsesOneBrandBackgroundWithoutLauncherMask(){
        Context c=RuntimeEnvironment.getApplication();
        ActivityController<Offline> controller=Robolectric.buildActivity(Offline.class).setup();
        try {
            Offline activity=controller.get();
            PlayerStage ui=activity.player;
            android.widget.ImageView image=(android.widget.ImageView)ui.heading.getChildAt(0);
            assertNull(ui.scope.getBackground());
            for(LauncherIcon choice:LauncherIcon.values()){
                assertTrue(LauncherIcon.select(c,choice));
                activity.render();
                assertNotEquals(choice.icon,choice.artwork);
                assertTrue(image.getDrawable() instanceof android.graphics.drawable.VectorDrawable);
                assertTrue(image.getBackground() instanceof android.graphics.drawable.GradientDrawable);
                if(Build.VERSION.SDK_INT>=24){
                    android.graphics.drawable.GradientDrawable paper=(android.graphics.drawable.GradientDrawable)image.getBackground();
                    assertEquals(choice.paper,paper.getColor().getDefaultColor());
                    assertNotEquals(android.graphics.Color.BLACK,choice.paper);
                }
            }
        }finally{
            LauncherIcon.select(c,expectedDefault(c));
            controller.close();
        }
    }

    // FileProvider uses the Android separator after its canonical root.
    // Robolectric's root remains a Windows host path on Windows test machines.
    private static java.io.File androidChild(java.io.File parent,String leaf){
        if(java.io.File.separatorChar=='/')return new java.io.File(parent,leaf);
        return new java.io.File(parent,leaf){
            @Override public String getCanonicalPath() throws java.io.IOException {
                return getParentFile().getCanonicalPath()+"/"+getName();
            }
        };
    }

    @Test public void firstLaunchExitAndResumeOnPhoneAndTelevision() throws Exception {
        Context c=RuntimeEnvironment.getApplication();
        boolean personal="Personal".equalsIgnoreCase(System.getenv("KANKAN_BUILD_EDITION"));
        boolean community="Community".equalsIgnoreCase(System.getenv("KANKAN_BUILD_EDITION"));
        java.util.List<String> assets=Arrays.asList(c.getAssets().list(""));
        assertTrue(assets.containsAll(Arrays.asList("LICENSE-VSTV.txt","LICENSE-2.0.txt","NOTICE.txt")));
        boolean autoRegion=AppConfig.autoRegion(c);
        if(community)assertFalse(autoRegion);
        if(personal)assertTrue(autoRegion);
        boolean updater=!AppConfig.updateBase(c).isEmpty();
        android.content.pm.PackageInfo info=c.getPackageManager().getPackageInfo(c.getPackageName(),PackageManager.GET_PERMISSIONS);
        boolean installer=info.requestedPermissions!=null && Arrays.asList(info.requestedPermissions).contains(
                "android.permission.REQUEST_INSTALL_PACKAGES");
        assertEquals(updater,installer);
        assertEquals(updater,c.getPackageManager().resolveContentProvider(c.getPackageName()+".updates",0)!=null);
        if(updater){
            android.content.pm.ProviderInfo provider=c.getPackageManager().resolveContentProvider(c.getPackageName()+".updates",0);
            assertFalse(provider.exported);assertTrue(provider.grantUriPermissions);
            java.io.File folder=new java.io.File(c.getCacheDir(),"app-updates");
            assertTrue(folder.isDirectory()||folder.mkdirs());
            java.io.File archive=androidChild(folder,"example.apk");
            Intent action=AppUpdates.installIntent(c,archive);
            assertEquals(Intent.ACTION_VIEW,action.getAction());
            assertEquals("application/vnd.android.package-archive",action.getType());
            assertEquals("content",action.getData().getScheme());
            assertEquals("/updates/example.apk",action.getData().getPath());
            assertEquals(c.getPackageName()+".updates",action.getData().getAuthority());
            assertEquals(Intent.FLAG_GRANT_READ_URI_PERMISSION,action.getFlags());
            assertThrows(IllegalArgumentException.class,()->AppUpdates.installIntent(c,
                    androidChild(c.getFilesDir(),"unrelated.apk")));
        }
        if(community)assertFalse(updater);
        if(personal){
            if("1".equals(System.getenv("KANKAN_TEST_UPDATES")))assertTrue(updater);
            String expectedRules=System.getenv("KANKAN_EXPECTED_RULES");
            if(expectedRules!=null){
                assertTrue(OfficialBlocklist.available(c));
                assertFalse(OfficialBlocklist.enabled(c));
                assertEquals(Integer.parseInt(expectedRules),OfficialBlocklist.count(c));
            }
            assertTrue(AppConfig.directory(c));
            assertTrue(AppConfig.subscriptions(c));
            assertFalse(AppConfig.service(c).isEmpty());
            assertTrue(Lists.one(c,"cn").size()>1);
            assertTrue(Lists.one(c,"hn").size()>1);
            String privateIndex=System.getenv("KANKAN_PRIVATE_INDEX");
            if(privateIndex!=null && Build.VERSION.SDK_INT==27){
                Regional.saveDirectory(c,java.nio.file.Files.readAllBytes(java.nio.file.Paths.get(privateIndex)));
                assertTrue(CarrierDirectory.size()>=AppConfig.minRoutes(c));
                String stamp=System.getenv("KANKAN_GUIDE_AT");
                if(stamp!=null && AppConfig.bundledGuide(c)){
                    long when=Long.parseLong(stamp);
                    byte[] snapshot;
                    try(java.io.InputStream input=c.getAssets().open("epg.xml")){
                        snapshot=input.readAllBytes();
                    }
                    GuideNow parsed=GuideNow.parse(snapshot,when);
                    java.util.Set<String> names=new java.util.LinkedHashSet<>();
                    java.util.EnumMap<Catalog.SourceClass,Integer> classes=new java.util.EnumMap<>(Catalog.SourceClass.class);
                    for(Catalog.SourceClass kind:Catalog.SourceClass.values())classes.put(kind,0);
                    for(String id:new String[]{"cn","hn"}){
                        for(Catalog.Entry e:Lists.one(c,id)){
                            classes.put(e.sourceClass,classes.get(e.sourceClass)+1);
                            names.add(e.name);
                        }
                    }
                    int current=0;
                    for(String name:names)if(!parsed.at(name,when,false).isEmpty())current++;
                    String expected=System.getenv("KANKAN_GUIDE_MINIMUM");
                    if(expected!=null)assertTrue(current>=Integer.parseInt(expected));
                    System.out.println("Embedded current guide: "+current+"/"+names.size()+", parsed sources "+classes);
                    String sample=System.getenv("KANKAN_GUIDE_STATIONS");
                    if(sample!=null){
                        java.util.List<String> expectedStations=java.nio.file.Files.readAllLines(
                                java.nio.file.Paths.get(sample),java.nio.charset.StandardCharsets.UTF_8);
                        assertFalse(expectedStations.isEmpty());
                        int matched=0,reference=0;
                        for(String station:expectedStations){
                            if(station.trim().isEmpty())continue;
                            if(!parsed.at(station,when,false).isEmpty())matched++;
                            if(parsed.usesStandardSchedule(station,when))reference++;
                        }
                        assertEquals("missing station in the packaged guide",expectedStations.size(),matched);
                        System.out.println("Regional guide: "+matched+" matches, "+reference+" standard references");
                    }
                }
                String mobile=System.getenv("KANKAN_PRIVATE_MOBILE_SAMPLE");
                if(mobile!=null&&CarrierDirectory.has("migu")){
                    byte[] data=java.nio.file.Files.readAllBytes(java.nio.file.Paths.get(mobile));
                    java.util.List<Catalog.Entry> entries=CarrierDirectory.parse("migu",data);
                    for(Catalog.Entry item:entries){
                        assertEquals(Catalog.SourceClass.MIGU,item.sourceClass);
                        assertEquals("migu",item.operator);
                        assertNotEquals("Github「使用说明」",item.name);
                    }
                    System.out.println("Dedicated mobile catalogue: "+entries.size());
                }
                String samples=System.getenv("KANKAN_PRIVATE_SAMPLES");
                if(samples!=null){
                    int lists=0,rows=0;
                    for(java.io.File sample:new java.io.File(samples).listFiles()){
                        String name=sample.getName();
                        if(!name.matches("sample-[a-z0-9_-]+[.]m3u"))continue;
                        String id=name.substring(7,name.length()-4);
                        if(!CarrierDirectory.has(id))continue;
                        rows+=CarrierDirectory.parse(id,java.nio.file.Files.readAllBytes(sample.toPath())).size();
                        lists++;
                    }
                    assertEquals(CarrierDirectory.size(),lists);
                    System.out.println("Offline catalogue: "+lists+" routes, "+rows+" rows");
                }
            }
        }
        if(community){
            assertFalse(OfficialBlocklist.available(c));
            assertFalse(assets.contains("blocklist.json"));
            assertTrue(AppConfig.project(c).isEmpty());
            assertFalse(AppConfig.subscriptions(c));
            assertTrue(AppConfig.service(c).isEmpty());
            for(String name:new String[]{"android.json","cn.m3u","hn.m3u","regions.json","epg.xml"})
                assertFalse(name,assets.contains(name));
        }
        LauncherIcon initial=expectedDefault(c);
        assertNotNull(c.getDrawable(initial.artwork));
        assertNotNull(c.getDrawable(initial.icon));
        assertNotNull(c.getDrawable(banner(initial)));
        ActivityController<Offline> first=Robolectric.buildActivity(Offline.class).setup();
        Offline a=first.get();
        assertIdle(a);
        choose("退出");
        assertTrue(a.isFinishing());assertIdle(a);
        first.pause().stop().destroy();

        ActivityController<Offline> phone=Robolectric.buildActivity(Offline.class).setup();
        a=phone.get();assertFalse(a.tv);assertIdle(a);
        a.updates.setAutomatic(false);
        choose(autoRegion?"同意并看电视":"同意，仅播放");
        assertTrue(Terms.ready(a));
        assertEquals(autoRegion,Terms.testing(a));
        assertEquals(autoRegion,Terms.online(a));
        if(autoRegion){
            assertTrue(Regional.auto(a));
            assertTrue(ReportSync.enabled(a));
            assertEquals(0,AutoReports.pending(a));
            if(a.openingCatalog)a.finishOpening(true);
        }else assertNoReports(a);
        if(community){
            assertNotNull(a.chooser);assertTrue(a.chooser.isShowing());
            assertTrue(a.chooser instanceof VsPanel.Sheet);
            assertEquals(0,a.plays);
            a.importPlaylist();
            assertEquals(android.content.Intent.ACTION_OPEN_DOCUMENT,
                org.robolectric.Shadows.shadowOf(a).getNextStartedActivity().getAction());
        }
        if(personal || (assets.contains("cn.m3u") && !Lists.one(c,"cn").isEmpty())){
            assertTrue(a.rendering);assertEquals(1,a.plays);assertNull(a.chooser);
        }
        phone.pause().stop().destroy();

        Node.prefs(c).edit().clear().putString("profile","cn").commit();
        Lists.put(c,"cn",("#EXTM3U\n#EXTINF:-1,频道甲\nhttps://example.org/a\n"+
            "#EXTINF:-1,频道乙\nhttps://example.org/b\n").getBytes(StandardCharsets.UTF_8));
        RuntimeEnvironment.setQualifiers("zh-rCN-w960dp-h540dp-land-television-mdpi");
        ActivityController<Offline> tv=Robolectric.buildActivity(Offline.class).setup();
        a=tv.get();assertTrue(a.tv);assertIdle(a);
        a.updates.setAutomatic(false);
        choose(autoRegion?"同意并看电视":AppConfig.service(a).isEmpty()?"同意并开启本机测速":"仅本机测速");
        assertTrue(Terms.testing(a));
        assertEquals(autoRegion,Terms.online(a));
        if(autoRegion){
            assertTrue(ReportSync.enabled(a));
            assertEquals(0,AutoReports.pending(a));
            if(a.openingCatalog)a.finishOpening(true);
        }else assertNoReports(a);
        assertTrue(a.rendering);
        assertEquals(1,a.plays);assertNull(a.chooser);
        if(autoRegion){
            // An explicit manual choice and a disabled report switch survive a warm launch.
            a.setCommunity(false);
            assertTrue(a.chooseArea("41","telecom"));
            assertFalse(Regional.auto(a));assertNoReports(a);
        }
        a.step(1);
        String station=a.channel.id;
        assertEquals(2,a.plays);
        a.quickMenu();assertNotNull(a.chooser);assertTrue(a.chooser.isShowing());
        tv.pause().stop();assertNull(a.chooser);assertNull(a.session);
        tv.restart().start().resume().visible();
        assertTrue(a.rendering);assertNull(a.chooser);assertEquals(3,a.plays);
        assertEquals(station,a.channel.id);
        if(autoRegion){
            assertFalse(Regional.auto(a));
            assertEquals("41",Node.region(a));
            assertEquals("telecom",Node.carrier(a));
            assertNoReports(a);
        }
        tv.pause().stop().destroy();
        System.out.println("API "+Build.VERSION.SDK_INT+" phone, TV, consent, cached restart passed");
    }
}
