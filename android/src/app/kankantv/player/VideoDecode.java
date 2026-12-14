package app.kankantv.player;

import android.content.Context;
import android.content.SharedPreferences;
import androidx.media3.common.C;
import androidx.media3.common.Format;
import androidx.media3.common.MimeTypes;
import androidx.media3.common.PlaybackException;
import androidx.media3.exoplayer.DecoderCounters;
import androidx.media3.exoplayer.ExoPlaybackException;
import androidx.media3.exoplayer.mediacodec.MediaCodecInfo;
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector;
import androidx.media3.exoplayer.mediacodec.MediaCodecUtil.DecoderQueryException;
import androidx.media3.exoplayer.video.MediaCodecVideoRenderer;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/** One preference per source, one bounded video-only recovery per tune. */
@androidx.annotation.OptIn(markerClass=androidx.media3.common.util.UnstableApi.class)
public final class VideoDecode {
    public enum Mode {
        AUTO("自动"), HARDWARE("优先硬解"), SOFTWARE("优先软解");
        public final String label;
        Mode(String label){this.label=label;}
    }

    private static final String KEY="video.decoder.";
    static Mode get(Context c,String id){
        if(id==null)return Mode.AUTO;
        String value=Node.prefs(c).getString(KEY+id,"");
        for(Mode mode:Mode.values())if(mode.name().equals(value))return mode;
        return Mode.AUTO;
    }
    static void set(Context c,String id,Mode mode){
        SharedPreferences.Editor edit=Node.prefs(c).edit();
        if(mode==Mode.AUTO)edit.remove(KEY+id);
        else edit.putString(KEY+id,mode.name());
        edit.apply();
    }

    final Mode preference;
    private Mode mode;
    private boolean retried,preferExtension;
    VideoDecode(Mode mode){this.preference=mode;this.mode=mode;}
    Mode mode(){return mode;}
    boolean retried(){return retried;}

    static boolean clearVideo(Format format){
        return format!=null && MimeTypes.isVideo(format.sampleMimeType)
                && format.drmInitData==null && format.cryptoType==C.CRYPTO_TYPE_NONE;
    }

    // Only terminal video renderer errors count. A codec warning may be followed by
    // a successful built-in fallback. Audio errors share the same numeric range.
    static Format videoFailure(PlaybackException error){
        if(!(error instanceof ExoPlaybackException))return null;
        ExoPlaybackException ex=(ExoPlaybackException)error;
        if(ex.type!=ExoPlaybackException.TYPE_RENDERER || !clearVideo(ex.rendererFormat))return null;
        switch(ex.errorCode){
            case PlaybackException.ERROR_CODE_DECODER_INIT_FAILED:
            case PlaybackException.ERROR_CODE_DECODING_FAILED:
            case PlaybackException.ERROR_CODE_DECODING_FORMAT_EXCEEDS_CAPABILITIES:
            case PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED:
                return ex.rendererFormat;
            default:return null;
        }
    }

    /** Selected on the playback thread, read on the main thread after codec initialization. */
    static final class Candidates {
        final List<MediaCodecInfo> choices;
        final Format format;
        final boolean hardware, software;
        Candidates(List<MediaCodecInfo> choices,Format format,boolean hardware,boolean software){
            this.choices=choices;this.format=format;this.hardware=hardware;this.software=software;
        }
        Boolean actual(String name){
            if(name!=null)for(MediaCodecInfo info:choices)if(info.name.equals(name)){
                if(info.softwareOnly)return Boolean.TRUE;
                if(info.hardwareAccelerated)return Boolean.FALSE;
            }
            return null;
        }
        boolean matches(Format current){
            return clearVideo(current) && clearVideo(format)
                    && current.sampleMimeType.equals(format.sampleMimeType)
                    && current.width==format.width && current.height==format.height
                    && java.util.Objects.equals(current.codecs,format.codecs);
        }
    }

    static Candidates select(Context c,Format format,List<MediaCodecInfo> codecs,
            Mode mode,boolean retry,boolean secure){
        if(secure || !clearVideo(format) || codecs.isEmpty())
            return new Candidates(codecs,format,false,false);
        boolean hardware=false,software=false;
        List<MediaCodecInfo> preferred=new ArrayList<>(),others=new ArrayList<>();
        for(MediaCodecInfo codec:codecs){
            boolean usable=false;
            try{usable=!codec.secure && codec.isFormatSupported(c,format);}
            catch(RuntimeException badCapabilities){ /* Leave the platform's ordering intact. */ }
            boolean sw=usable && codec.softwareOnly;
            boolean hw=usable && codec.hardwareAccelerated && !codec.softwareOnly;
            software|=sw;
            hardware|=hw;
            if((mode==Mode.SOFTWARE && sw) || (mode==Mode.HARDWARE && hw))preferred.add(codec);
            else others.add(codec);
        }
        if(preferred.isEmpty())return new Candidates(codecs,format,hardware,software);
        // On a manual preference keep Media3's initialization fallback. A runtime
        // retry must not go straight back to the decoder which just failed.
        if(!retry)preferred.addAll(others);
        return new Candidates(Collections.unmodifiableList(preferred),format,hardware,software);
    }

    static final class Renderer extends MediaCodecVideoRenderer {
        private final Context app;
        private final Mode mode;
        private final boolean retry;
        private final Picker picker;
        Renderer(Builder builder,Context app,Picker picker){
            super(builder);
            this.app=app;this.picker=picker;this.mode=picker.mode;this.retry=picker.retry;
        }
        @Override protected List<MediaCodecInfo> getDecoderInfos(MediaCodecSelector selector,
                Format format,boolean secure) throws DecoderQueryException {
            List<MediaCodecInfo> platform=super.getDecoderInfos(selector,format,secure);
            Candidates result=select(app,format,platform,mode,retry,secure || getConfiguration().tunneling);
            picker.candidates=result;
            return result.choices;
        }
    }

    /** A new picker per ExoPlayer keeps a retired renderer from changing a new choice. */
    static final class Picker {
        final Mode mode;
        final boolean retry,preferExtension;
        volatile Candidates candidates;
        Picker(Mode mode,boolean retry,boolean preferExtension){
            this.mode=mode;this.retry=retry;this.preferExtension=preferExtension;
        }
        Boolean actual(String name){
            if(VideoExtension.active(name))return Boolean.TRUE;
            Candidates c=candidates;return c==null?null:c.actual(name);
        }
    }
    Picker picker(){return new Picker(mode,retried,preferExtension);}

    // Initialization can fail before any decoder name is announced. By this
    // point Media3 has exhausted the platform candidates for this renderer.
    boolean tryInitAlternative(PlaybackException error){
        if(retried || error.errorCode!=PlaybackException.ERROR_CODE_DECODER_INIT_FAILED)return false;
        Format failed=videoFailure(error);
        if(failed==null)return false;
        String renderer=((ExoPlaybackException)error).rendererName;
        if("FfmpegVideoRenderer".equals(renderer))mode=Mode.HARDWARE;
        else if("MediaCodecVideoRenderer".equals(renderer) && VideoExtension.supports(failed)){
            mode=Mode.SOFTWARE;
            preferExtension=true;
        }else return false;
        retried=true;
        return true;
    }
    boolean tryAlternate(Picker picker,String decoder,Format format){
        if(retried || picker==null || picker.retry)return false;
        if(!clearVideo(format))return false;
        if(VideoExtension.active(decoder)){
            mode=Mode.HARDWARE;
            retried=true;
            return true;
        }
        Candidates list=picker.candidates;
        if(list==null || !list.matches(format))return false;
        Boolean software=list.actual(decoder);
        if(software==null || !(software?list.hardware:list.software || VideoExtension.supports(format)))return false;
        mode=software?Mode.HARDWARE:Mode.SOFTWARE;
        retried=true;
        return true;
    }

    // A low frame rate by itself may be intentional. Require two consecutive
    // periods with both poor output and a substantial number of dropped frames.
    static final class Pace {
        static final int WINDOW_MS=4000;
        private DecoderCounters decoder;
        private Format format;
        private long since;
        private int rendered,dropped,bad;
        void reset(){decoder=null;format=null;bad=0;}
        boolean slow(long now,boolean playing,Format input,DecoderCounters counters){
            if(!playing || input==null || counters==null || !(input.frameRate>=15f)){
                reset();return false;
            }
            counters.ensureUpdated();
            int shown=counters.renderedOutputBufferCount,missed=counters.droppedBufferCount;
            long elapsed=now-since;
            if(counters!=decoder || format!=input || elapsed<0 || elapsed>WINDOW_MS*2
                    || shown<rendered || missed<dropped){
                decoder=counters;format=input;bad=0;
            }else if(elapsed<WINDOW_MS)return false;
            else{
                int frames=shown-rendered,drops=missed-dropped;
                boolean low=frames*1000L<Math.min(20f,input.frameRate*0.65f)*elapsed;
                bad=low && drops>=8 && drops*3L>=frames ? bad+1 : 0;
            }
            since=now;rendered=shown;dropped=missed;
            return bad>=2;
        }
    }

    /** Require sustained playback and queued video, not buffering or audio alone. */
    static final class FirstFrame {
        static final long WAIT_MS=3500;
        private long since=-1;
        void reset(){since=-1;}
        boolean missing(long now,boolean playing,boolean rendered,DecoderCounters counters){
            if(counters!=null)counters.ensureUpdated();
            if(!playing || rendered || counters==null || counters.queuedInputBufferCount<=0
                    || counters.renderedOutputBufferCount!=0){
                reset();return false;
            }
            if(since<0 || now<since)since=now;
            return now-since>=WAIT_MS;
        }
    }
}
