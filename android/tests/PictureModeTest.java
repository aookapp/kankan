package app.kankantv.player;

import android.content.Context;
import android.content.SharedPreferences;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk={23,27,35},manifest=Config.NONE)
public class PictureModeTest {
    private Context app;

    @Before public void resetPreferences() {
        app=RuntimeEnvironment.getApplication();
        app.getSharedPreferences("picture_modes",Context.MODE_PRIVATE).edit().clear().commit();
    }

    private static void size(PictureMode.Size result,int w,int h) {
        assertEquals(w,result.width);
        assertEquals(h,result.height);
    }

    @Test public void supportedMenuOrderAndLabels() {
        String[] titles={"原比例","占满","拉伸","原画 1:1","16:9","4:3"};
        PictureMode[] modes=PictureMode.values();
        assertEquals(titles.length,modes.length);
        for(int i=0;i<modes.length;i++)assertEquals(titles[i],modes[i].label);
    }

    @Test public void standardDefinitionOnWidescreenAndPortrait() {
        size(PictureMode.FIT.measure(1920,1080,640,480,1f),1440,1080);
        size(PictureMode.COVER.measure(1920,1080,640,480,1f),1920,1440);
        size(PictureMode.STRETCH.measure(1920,1080,640,480,1f),1920,1080);
        size(PictureMode.ORIGINAL.measure(1920,1080,640,480,1f),640,480);
        size(PictureMode.ORIGINAL.measure(360,800,1920,1080,1f),1920,1080);
        size(PictureMode.FIT.measure(1080,2400,1920,1080,1f),1080,608);
        size(PictureMode.COVER.measure(1080,2400,1920,1080,1f),4267,2400);
        size(PictureMode.COVER.measure(1280,720,720,1280,1f),1280,2276);
    }

    @Test public void anamorphicAndCorrectedSources() {
        size(PictureMode.ORIGINAL.measure(1280,720,720,576,16f/15),768,576);
        size(PictureMode.FIT.measure(1920,1080,720,576,16f/15),1440,1080);
        size(PictureMode.FIT.measure(1920,1080,720,576,64f/45),1920,1080);
        size(PictureMode.COVER.measure(1920,1080,720,576,16f/15),1920,1440);
        size(PictureMode.WIDE.measure(1024,768,720,576,16f/15),1024,576);
        size(PictureMode.CLASSIC.measure(1920,1080,720,576,64f/45),1440,1080);
    }

    @Test public void safeFallbackForUnknownVideoAndCorruptMetadata() {
        size(PictureMode.FIT.measure(800,600,0,0,1f),800,600);
        size(PictureMode.COVER.measure(800,600,-1,1,1f),800,600);
        size(PictureMode.FIT.measure(800,600,Integer.MAX_VALUE,1,1f),800,600);
        for(float invalid:new float[]{Float.NaN,Float.NEGATIVE_INFINITY,Float.POSITIVE_INFINITY,
                Float.MAX_VALUE,Float.MIN_VALUE,0f,-1f}){
            size(PictureMode.ORIGINAL.measure(640,480,720,576,invalid),720,576);
        }
        PictureMode.Size atLimit=PictureMode.ORIGINAL.measure(1920,1080,4267,5529,1.5f);
        assertTrue((long)atLimit.width*atLimit.height<=8192L*4320);
        for(PictureMode mode:PictureMode.values()){
            size(mode.measure(0,0,1920,1080,1f),1,1);
            for(int source:new int[]{1,1080,Integer.MAX_VALUE}){
                for(int width:new int[]{1,8192,Integer.MAX_VALUE}){
                    PictureMode.Size measured=mode.measure(width,Integer.MAX_VALUE,source,source,16f);
                    assertTrue(measured.width>0 && measured.width<=8192);
                    assertTrue(measured.height>0 && measured.height<=8192);
                    assertTrue((long)measured.width*measured.height<=8192L*4320);
                }
            }
        }
    }

    @Test public void fitAndCoverKeepRatioOnCommonScreens() {
        for(int[] screen:new int[][]{{320,568},{360,203},{800,360},{960,540},{1365,767},{3840,2160}}){
            int x=screen[0], y=screen[1];
            for(int[] source:new int[][]{{16,9},{4,3},{9,16},{1,1}}){
                int w=source[0], h=source[1];
                PictureMode.Size fit=PictureMode.FIT.measure(x,y,w,h,1f);
                PictureMode.Size cover=PictureMode.COVER.measure(x,y,w,h,1f);
                assertTrue(fit.width<=x && fit.height<=y);
                assertTrue(cover.width>=x && cover.height>=y);
                for(PictureMode.Size size:new PictureMode.Size[]{fit,cover}){
                    assertTrue(size.width==x || size.height==y);
                    assertTrue(Math.abs(size.width*h-size.height*w)<=Math.max(w,h)/2);
                }
            }
        }
    }

    @Test public void separateDefaultsAndStationOverrides() {
        assertSame(PictureMode.FIT,PictureMode.defaultMode(app,true));
        assertSame(PictureMode.FIT,PictureMode.get(app,false,"news"));
        PictureMode.set(app,true,"news",PictureMode.COVER,false);
        PictureMode.set(app,false,"news",PictureMode.WIDE,false);
        PictureMode.set(app,true,"news",PictureMode.CLASSIC,true);
        PictureMode.set(app,true,"movies",PictureMode.ORIGINAL,true);
        PictureMode.set(app,false,"news",PictureMode.STRETCH,true);
        assertTrue(PictureMode.overridden(app,true,"news"));
        assertSame(PictureMode.CLASSIC,PictureMode.get(app,true,"news"));
        assertSame(PictureMode.COVER,PictureMode.get(app,true,"sports"));
        assertSame(PictureMode.WIDE,PictureMode.defaultMode(app,false));

        PictureMode.set(app,true,"news",PictureMode.FIT,false);
        assertFalse(PictureMode.overridden(app,true,"news"));
        assertSame(PictureMode.FIT,PictureMode.get(app,true,"news"));
        assertSame(PictureMode.ORIGINAL,PictureMode.get(app,true,"movies"));
        assertSame(PictureMode.STRETCH,PictureMode.get(app,false,"news"));
        PictureMode.reset(app,false,"news");
        assertFalse(PictureMode.overridden(app,false,"news"));
        assertSame(PictureMode.WIDE,PictureMode.get(app,false,"news"));
    }

    @Test public void missingChannelAndUnknownSavedValues() {
        PictureMode.set(app,false,null,PictureMode.COVER,false);
        PictureMode.set(app,false,null,PictureMode.CLASSIC,true);
        PictureMode.set(app,false," ",PictureMode.CLASSIC,true);
        PictureMode.reset(app,false,null);
        assertFalse(PictureMode.overridden(app,false,null));
        assertSame(PictureMode.COVER,PictureMode.get(app,false," "));
        PictureMode.set(app,false,"news",PictureMode.COVER,true);
        PictureMode.set(app,false,"movies",PictureMode.WIDE,false);
        assertSame(PictureMode.COVER,PictureMode.get(app,false,"news"));
        SharedPreferences p=app.getSharedPreferences("picture_modes",Context.MODE_PRIVATE);
        p.edit().putString("portrait/news","UNKNOWN").putInt("wide",100).commit();
        assertFalse(PictureMode.overridden(app,false,"news"));
        assertSame(PictureMode.WIDE,PictureMode.get(app,false,"news"));
        assertSame(PictureMode.FIT,PictureMode.get(app,true,"movies"));
    }
}
