package app.kankantv.player;

import android.content.Context;
import android.os.Handler;
import androidx.media3.common.C;
import androidx.media3.common.Format;
import androidx.media3.exoplayer.ExoPlaybackException;
import androidx.media3.exoplayer.ForwardingRenderer;
import androidx.media3.exoplayer.Renderer;
import androidx.media3.exoplayer.RendererCapabilities;
import androidx.media3.exoplayer.mediacodec.MediaCodecInfo;
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector;
import androidx.media3.exoplayer.mediacodec.MediaCodecUtil.DecoderQueryException;
import androidx.media3.exoplayer.video.VideoRendererEventListener;
import java.lang.reflect.Constructor;
import java.lang.reflect.Method;

/** The optional module supplies a video renderer only. Network and audio stay in Media3. */
@androidx.annotation.OptIn(markerClass=androidx.media3.common.util.UnstableApi.class)
final class VideoExtension extends ForwardingRenderer implements RendererCapabilities {
    private static final String PACKAGE="io.github.anilbeesetti.nextlib.media3ext.ffdecoder.";
    private static final Constructor<?> FACTORY=lookup();
    private final Context context;
    private final RendererCapabilities delegate;
    private final VideoDecode.Picker picker;
    private final RendererCapabilities platform;

    private static Constructor<?> lookup(){
        try{
            return Class.forName(PACKAGE+"FfmpegVideoRenderer").getConstructor(
                    long.class,Handler.class,VideoRendererEventListener.class,int.class);
        }catch(ReflectiveOperationException | LinkageError ignored){return null;}
    }
    static Renderer create(Context c,VideoDecode.Picker picker,Renderer platform,long joinMs,
            Handler handler,VideoRendererEventListener listener,int maxDropped){
        if(FACTORY==null || (picker.retry && picker.mode==VideoDecode.Mode.HARDWARE))return null;
        try{
            Renderer decoder=(Renderer)FACTORY.newInstance(joinMs,handler,listener,maxDropped);
            return new VideoExtension(c,picker,decoder,platform.getCapabilities());
        }catch(ReflectiveOperationException | LinkageError ignored){return null;}
    }
    static boolean supports(Format format){
        if(FACTORY==null || !VideoDecode.clearVideo(format))return false;
        try{
            Method check=Class.forName(PACKAGE+"FfmpegLibrary").getMethod("supportsFormat",String.class);
            return Boolean.TRUE.equals(check.invoke(null,format.sampleMimeType));
        }catch(ReflectiveOperationException | LinkageError ignored){return false;}
    }
    static boolean active(String name){return name!=null && name.startsWith("ffmpeg");}

    private VideoExtension(Context c,VideoDecode.Picker picker,Renderer decoder,RendererCapabilities platform){
        super(decoder);
        this.context=c;this.picker=picker;this.platform=platform;
        this.delegate=decoder.getCapabilities();
    }
    @Override public RendererCapabilities getCapabilities(){return this;}
    @Override public int supportsMixedMimeTypeAdaptation()throws ExoPlaybackException{
        return delegate.supportsMixedMimeTypeAdaptation();
    }
    @Override public int supportsFormat(Format format)throws ExoPlaybackException{
        if(!VideoDecode.clearVideo(format))return RendererCapabilities.create(C.FORMAT_UNSUPPORTED_TYPE);
        if(picker.mode!=VideoDecode.Mode.SOFTWARE){
            if(RendererCapabilities.getFormatSupport(platform.supportsFormat(format))==C.FORMAT_HANDLED)
                return RendererCapabilities.create(C.FORMAT_UNSUPPORTED_SUBTYPE);
        }else if(!picker.preferExtension && hasSoftwareCodec(format)){
            return RendererCapabilities.create(C.FORMAT_UNSUPPORTED_SUBTYPE);
        }
        try{return delegate.supportsFormat(format);}
        catch(LinkageError | RuntimeException unavailable){
            return RendererCapabilities.create(C.FORMAT_UNSUPPORTED_SUBTYPE);
        }
    }
    private boolean hasSoftwareCodec(Format format){
        try{
            for(MediaCodecInfo info:MediaCodecSelector.DEFAULT.getDecoderInfos(format.sampleMimeType,false,false)){
                if(info.softwareOnly && !info.secure && info.isFormatSupported(context,format))return true;
            }
        }catch(DecoderQueryException | RuntimeException ignored){}
        return false;
    }
}
