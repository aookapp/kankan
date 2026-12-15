package app.kankantv.player;

import android.view.InputDevice;
import android.view.KeyCharacterMap;
import android.view.KeyEvent;
import android.os.Build;
import android.os.SystemClock;
import android.app.Dialog;
import org.junit.Test;
import static org.junit.Assert.*;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.GraphicsMode;
import org.robolectric.shadows.ShadowDialog;
import org.robolectric.RuntimeEnvironment;
import java.util.ArrayList;
import java.util.List;

/** Exercise actual window-level routing and stop after the first hand-off to Android.
 * A hand-off is not evidence about the selected launcher or a specific OEM remote.
 */
@RunWith(RobolectricTestRunner.class)
@Config(qualifiers="zh-rCN-w960dp-h540dp-land-television-mdpi")
public final class RemoteBackProbe {
  private static void trace(String trial,int tap,KeyEvent e,String target,boolean consumed){
    System.out.println("BACK_EVENT sdk="+Build.VERSION.SDK_INT+" trial="+trial+" tap="+tap
        +" action="+(e.getAction()==KeyEvent.ACTION_DOWN?"DOWN":"UP")
        +" repeat="+e.getRepeatCount()+" canceled="+e.isCanceled()
        +" target="+target+" consumed="+consumed);
  }
  static class RemoteSession extends VsPanelTest {
    void focus(String label){
      for(int i=0;i<18&&!label.equals(current().getFocus());i++)press(KeyEvent.KEYCODE_DPAD_DOWN);
      assertEquals(label,current().getFocus());
    }
    String state(){
      if(a.systemBacks!=0)return "SYSTEM";
      if(a.isFinishing()||a.isDestroyed())return "EXIT";
      if(a.chooser!=null&&a.chooser.isShowing()){
        return a.chooser instanceof VsPanel.Sheet ? current().getPage().name() : "DIALOG";
      }
      return "PLAY";
    }
    void reset(){if(a.chooser!=null)a.dismissPanel();settle();assertEquals("PLAY",state());}
    boolean event(String trial,int tap,long t,int action,int repeat,int flags){
      KeyEvent e=new KeyEvent(t,SystemClock.uptimeMillis(),action,KeyEvent.KEYCODE_BACK,repeat,0,KeyCharacterMap.VIRTUAL_KEYBOARD,0,flags,InputDevice.SOURCE_DPAD);
      Dialog target=a.chooser;
      boolean dialog=target!=null&&target.isShowing();
      String recipient=dialog?"Dialog/"+state():"Activity";
      boolean handled=dialog?target.dispatchKeyEvent(e):a.dispatchKeyEvent(e);
      trace(trial,tap,e,recipient,handled);
      return handled;
    }
    void click(String trial,int tap,int gap){
      long t=SystemClock.uptimeMillis();
      // Independent taps release the key. Do not let settle() add half a second per tap.
      boolean down=event(trial,tap,t,KeyEvent.ACTION_DOWN,0,0);
      if(gap>0)waitMs(Math.min(30,gap/2));
      boolean up=event(trial,tap,t,KeyEvent.ACTION_UP,0,0);
      assertTrue(trial+" tap "+tap+" unhandled",down||up);
      if(gap>0&&a.systemBacks==0)waitMs(gap-Math.min(30,gap/2));
    }
    void experiment(String name,int gap,String path){
      String[] expected=path.split(">");
      String trial=name+"-"+gap;
      int plays=a.tunes;
      String original=a.channel.id;
      List<String> states=new ArrayList<>();
      states.add(state());
      assertEquals(trial+" start",expected[0],states.get(0));
      for(int i=1;i<expected.length;i++){
        assertEquals("Never inject another key after system hand-off",0,a.systemBacks);
        click(trial,i,gap);
        states.add(state());
        assertEquals(trial+" transition "+i,expected[i],states.get(i));
        if(i==1&&"digits".equals(name))assertTrue("first Back cancels digits",a.number.isEmpty());
        if(a.systemBacks==0){
          assertEquals(original,a.channel.id);
          assertTrue(a.canView());
        }
      }
      // Android may finish the activity or send its task to the background. Assert
      // delegation rather than requiring a specific implementation of task management.
      waitMs(500);
      assertEquals(1,a.systemBacks);
      assertNull(a.chooser);
      assertEquals(plays,a.tunes);
      System.out.println("STREAM sdk="+Build.VERSION.SDK_INT+" trial="+name+" gap="+gap+
          " states="+String.join(">",states)+" after="+state()+" delegated="+a.systemBacks+
          " finish="+a.isFinishing()+" destroyed="+a.isDestroyed()+" extraStarts="+(a.tunes-plays));
    }
    void layers(){
      a.quickMenu();settle();focus("设置");press(KeyEvent.KEYCODE_DPAD_CENTER);
      focus("更多设置");press(KeyEvent.KEYCODE_DPAD_CENTER);screen(Page.MORE);
      focus("切换线路");press(KeyEvent.KEYCODE_DPAD_CENTER);screen(Page.LINES);
    }
    void pressAndHold(){
      int k=a.tunes;
      long t=SystemClock.uptimeMillis();event("hold",1,t,KeyEvent.ACTION_DOWN,0,0);
      assertEquals("PLAY",state());
      for(int i=1;i<=7;i++){
        waitMs(136);event("hold",1,t,KeyEvent.ACTION_DOWN,i,i==1?KeyEvent.FLAG_LONG_PRESS:0);
        assertEquals("repeat "+i+" is not a separate tap","PLAY",state());
      }
      event("hold",1,t,KeyEvent.ACTION_UP,0,0);waitMs(500);
      System.out.println("STREAM sdk="+Build.VERSION.SDK_INT+" trial=hold repeats=7 after="+state()+
          " delegated="+a.systemBacks+" finish="+a.isFinishing()+" extraStarts="+(a.tunes-k));
      assertEquals("SYSTEM",state());assertEquals(1,a.systemBacks);
      assertNull(a.chooser);assertEquals(k,a.tunes);
    }
    void transientStates(){
      long t=SystemClock.uptimeMillis();
      event("canceled",1,t,KeyEvent.ACTION_DOWN,0,0);
      event("canceled",1,t,KeyEvent.ACTION_UP,0,KeyEvent.FLAG_CANCELED);settle();
      System.out.println("STREAM sdk="+Build.VERSION.SDK_INT+" trial=canceled after="+state()+" finish="+a.isFinishing());
      assertEquals("PLAY",state());
      reset();a.advance.interrupted();a.liveInterrupted();waitMs(30200);assertTrue(a.advance.counting());
      String before=a.channel.id;
      click("countdown",1,120);settle();
      assertEquals("PLAY",state());assertEquals(before,a.channel.id);
      System.out.println("STREAM sdk="+Build.VERSION.SDK_INT+" trial=countdown after="+state()+" cancel="+!a.advance.counting()+" finish="+a.isFinishing());
      assertFalse(a.advance.counting());assertFalse(a.isFinishing());press(KeyEvent.KEYCODE_DPAD_CENTER);assertTrue(a.rendering);
      String hidden=a.channel.id;
      assertFalse(HiddenChannels.contains(a,hidden));
      a.quickHide();assertTrue(a.canUndoHide());assertTrue(HiddenChannels.contains(a,hidden));
      assertNull(PlaybackRefresh.find(a.shown,hidden));
      click("undo",1,120);settle();
      boolean restored=!HiddenChannels.contains(a,hidden)&&PlaybackRefresh.find(a.shown,hidden)!=null
          &&a.channel!=null&&hidden.equals(a.channel.id);
      System.out.println("STREAM sdk="+Build.VERSION.SDK_INT+" trial=undo after="+state()+" restored="+restored);
      assertTrue("restored channel must be visible and selected",restored);
      assertEquals("PLAY",state());
      assertFalse(a.canUndoHide());assertFalse(a.isFinishing());
    }
  }
  @Test @Config(sdk={23,24,25,26,27,30,35})
  public void initial() throws Exception {
    RuntimeEnvironment.setQualifiers("zh-rCN-w960dp-h540dp-land-television-mdpi");
    org.robolectric.android.controller.ActivityController<LegacyStartupTest.Offline> ctl=org.robolectric.Robolectric.buildActivity(LegacyStartupTest.Offline.class).setup();
    try{
      LegacyStartupTest.Offline a=ctl.get();
      Dialog first=ShadowDialog.getLatestDialog();
      assertTrue(a.tv);assertFalse(a.canView());assertNotNull(first);assertTrue(first.isShowing());
      for(int i=0;i<5;i++){long now=SystemClock.uptimeMillis();
       KeyEvent down=new KeyEvent(now,now,KeyEvent.ACTION_DOWN,KeyEvent.KEYCODE_BACK,0);
       trace("first",i+1,down,"Dialog/Terms",first.dispatchKeyEvent(down));
       VsPanelTest.waitMs(25);
       KeyEvent up=new KeyEvent(now,SystemClock.uptimeMillis(),KeyEvent.ACTION_UP,KeyEvent.KEYCODE_BACK,0);
       trace("first",i+1,up,"Dialog/Terms",first.dispatchKeyEvent(up));
       VsPanelTest.waitMs(90);
       assertTrue(first.isShowing());assertFalse(a.isFinishing());
      }
      System.out.println("START sdk="+Build.VERSION.SDK_INT+" agreement="+first.isShowing()+" exit="+a.isFinishing()+" ready="+a.canView());
      assertFalse(a.canView());assertEquals(0,a.plays);assertEquals(0,a.work);
    }finally{ctl.pause().stop().destroy();}
  }
  interface Scenario { void run(RemoteSession session); }
  private boolean installed;
  void scenario(Scenario trial) throws Exception {
    RemoteSession s=new RemoteSession();try{
      s.restorePackagedConfig();s.setup("w960dp-h540dp-land-television",installed);
      installed=true;
      assertTrue(Node.tv(s.a));assertTrue(s.a.tv);assertTrue(s.a.rendering);
      trial.run(s);
    }finally{if(s.controller!=null)s.teardown();s.restorePackagedConfig();}
  }
  void runStudy() throws Exception {
    scenario(s->{
      System.out.println("TV_READY api="+Build.VERSION.SDK_INT+" app="+LauncherIcon.appName(s.a)+" size="+s.w+"x"+s.h);
      s.experiment("full",0,"PLAY>SYSTEM");
    });
    // Start a fresh activity each time. No further Back press belongs to a
    // playback window once that window has handed control to the platform.
    for(int gap:new int[]{0,50,120,500}){
      scenario(s->{s.layers();s.experiment("layers",gap,"LINES>MORE>SETTINGS>MENU>PLAY>SYSTEM");});
    }
    scenario(s->{
      s.a.showChannels();s.settle();s.screen(Page.CHANNELS);
      s.experiment("list",120,"CHANNELS>PLAY>SYSTEM");
    });
    scenario(s->{
      s.a.quickMenu();s.settle();s.focus("搜索频道");s.press(KeyEvent.KEYCODE_DPAD_CENTER);s.screen(Page.SEARCH);
      s.experiment("search",120,"SEARCH>MENU>PLAY>SYSTEM");
    });
    scenario(s->{
      s.press(KeyEvent.KEYCODE_1);
      assertFalse(s.a.number.isEmpty());
      s.experiment("digits",120,"PLAY>PLAY>SYSTEM");
    });
    scenario(RemoteSession::pressAndHold);
    scenario(RemoteSession::transientStates);
  }
  // API 26 and up use native graphics for Compose vector draw caches.
  @Test @Config(sdk={23,24,25}) @GraphicsMode(GraphicsMode.Mode.LEGACY)
  public void olderTV() throws Exception {runStudy();}
  @Test @Config(sdk={26,27,30,35}) @GraphicsMode(GraphicsMode.Mode.NATIVE)
  public void newerTV() throws Exception {runStudy();}
}
