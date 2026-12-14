package app.kankantv.player;

import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.view.PixelCopy;
import android.view.Surface;
import android.view.SurfaceView;

/**
 * Adapt the space above and below a landscape video. Only a 3x3 color sample
 * lives in memory, once per channel. Never store it, transmit it or retry
 * protected, invalid or unsupported surfaces.
 */
final class AmbientBackdrop {
    private final PlayerStage host;
    private int generation=-1;
    private final Runnable sample=this::readPalette;
    AmbientBackdrop(PlayerStage host){this.host=host;reset();}

    void reset(){
        host.a.main.removeCallbacks(sample);
        generation=-1;
        host.setBackground(gradient(0xff242943,0xff191c2a,0xff0a0b12));
    }

    void consider(){
        // Keep the static gradient through Android 8.1. Some vendor decoders can
        // crash in native code when a fresh video surface is copied.
        if(Build.VERSION.SDK_INT<28 || host.usingTexture())return;
        LiveActivity a=host.a;
        if(a.wide||a.paused||a.failed||!a.rendering||a.buffering||generation==a.generation||
                !(a.session instanceof LiveEngine))return;
        generation=a.generation;
        a.main.postDelayed(sample,450);
    }
    private void readPalette(){
        int run=generation;
        if(Build.VERSION.SDK_INT>=28 && !host.usingTexture() && active(run))FrameCopy.request(this,run);
    }

    // Isolate the callback type too. PixelCopy does not exist at all on Android 6.
    @android.annotation.TargetApi(28)
    private static final class FrameCopy {
        static void request(AmbientBackdrop backdrop,int run){
            SurfaceView view=backdrop.host.surface;
            Surface surface=view.getHolder().getSurface();
            if(surface==null||!surface.isValid())return;
            Bitmap palette=Bitmap.createBitmap(3,3,Bitmap.Config.ARGB_8888);
            try{
                PixelCopy.request(view,palette,result->{
                    try{
                        if(result==PixelCopy.SUCCESS&&backdrop.active(run))backdrop.apply(palette);
                    }finally{palette.recycle();}
                },backdrop.host.a.main);
            }catch(RuntimeException ignored){palette.recycle();}
        }
    }

    private boolean active(int run){
        return run==generation && host.a.generation==run && host.a.foreground && host.a.rendering &&
                !host.a.wide && !host.a.paused && !host.a.buffering && host.isAttachedToWindow();
    }
    private static GradientDrawable gradient(int start,int middle,int end){
        return new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,new int[]{start,middle,end});
    }
    private static int shade(Bitmap image,int row,float light){
        int red=0,green=0,blue=0;
        for(int i=0;i<3;i++){
            int p=image.getPixel(i,row);
            red+=Color.red(p);green+=Color.green(p);blue+=Color.blue(p);
        }
        // Keep even a white scene dark enough for white text and controls.
        return Color.rgb(12+Math.round(red*light/3),14+Math.round(green*light/3),22+Math.round(blue*light/3));
    }
    void apply(Bitmap image){
        host.setBackground(gradient(shade(image,0,.34f),shade(image,2,.34f),shade(image,1,.09f)));
    }
}
