package app.kankantv.player;

import android.content.Context;
import androidx.media3.common.C;
import androidx.media3.common.audio.BaseAudioProcessor;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;

/** Channel-linked RMS control for decoded PCM. Never changes device volume. */
@androidx.annotation.OptIn(markerClass=androidx.media3.common.util.UnstableApi.class)
final class ChannelLeveler extends BaseAudioProcessor {
    private static final String FILE="player_audio", KEY="level_channels";
    private static volatile boolean selected=true;
    private static final float TARGET=3277f;   // -20 dBFS RMS
    private static final float MIN_GAIN=.1585f, MAX_GAIN=3.1623f; // -16 to +10 dB
    private static final int CEILING=29204;    // -1 dBFS sample peak
    private float gain;
    private int silentFrames;
    private boolean primed;

    static synchronized boolean enabled(Context c) {
        return c.getSharedPreferences(FILE,Context.MODE_PRIVATE).getBoolean(KEY,true);
    }

    static synchronized void setEnabled(Context c,boolean enabled) {
        c.getSharedPreferences(FILE,Context.MODE_PRIVATE).edit().putBoolean(KEY,enabled).apply();
        selected=enabled;
    }

    ChannelLeveler(Context app) {
        synchronized(ChannelLeveler.class){selected=enabled(app);}
        clearGain();
    }

    @Override protected AudioFormat onConfigure(AudioFormat format) {
        // Remain in the PCM chain even if switched off, so re-enabling does
        // not require recreating the renderer or opening the stream again.
        return format.encoding==C.ENCODING_PCM_16BIT && format.sampleRate>0 && format.channelCount>0
                ? format : AudioFormat.NOT_SET;
    }

    private void clearGain(){gain=1f;silentFrames=0;primed=false;}
    @Override protected void onFlush(){clearGain();}
    @Override protected void onReset(){clearGain();}

    @Override public void queueInput(ByteBuffer input) {
        int bytes=input.remaining();
        if(bytes==0)return;
        ByteBuffer out=replaceOutputBuffer(bytes);
        int frameBytes=inputAudioFormat.bytesPerFrame;
        if(!selected || inputAudioFormat.encoding!=C.ENCODING_PCM_16BIT ||
                frameBytes<=0 || bytes%frameBytes!=0){
            clearGain();
            out.put(input);
            out.flip();
            return;
        }
        int rate=inputAudioFormat.sampleRate;
        int window=Math.max(1,rate/50);
        ByteOrder previous=input.order();
        input.order(ByteOrder.LITTLE_ENDIAN);
        out.order(ByteOrder.LITTLE_ENDIAN);
        // Use only this decoder buffer, balancing the last two windows to
        // avoid treating a small tail as another full loudness observation.
        for(int left=bytes/frameBytes;left>0;){
            int frames=left<=window?left:left>=2*window?window:left/2;
            process(input,out,frames,rate,frameBytes);
            left-=frames;
        }
        input.order(previous);
        out.flip();
    }

    private void process(ByteBuffer in,ByteBuffer out,int frames,int rate,int frameBytes) {
        int end=in.position()+frames*frameBytes;
        long power=0;
        int peak=0;
        // One envelope for all channels. A silent surround channel should
        // not cause the dialogue channel to be boosted.
        for(int pos=in.position();pos<end;){
            int loudest=0;
            for(int next=pos+frameBytes;pos<next;pos+=2)
                loudest=Math.max(loudest,Math.abs((int)in.getShort(pos)));
            peak=Math.max(peak,loudest);
            power+=(long)loudest*loudest;
        }
        float rms=(float)Math.sqrt((double)power/frames);
        float from=gain,to=gain;
        if(rms<=100f){
            // Hold the envelope through short pauses. Do not lift the noise floor.
            from=to=Math.min(1f,gain);
            silentFrames+=frames;
            if(silentFrames>=rate/4)clearGain();
        }else{
            silentFrames=0;
            float limit=(float)CEILING/peak;
            float goal=Math.max(MIN_GAIN,Math.min(MAX_GAIN,TARGET/rms));
            if(rms<500f)goal=Math.min(goal,1f+(MAX_GAIN-1f)*(rms-100f)/400f);
            if(!primed && frames>=rate/200){
                // Attenuate an already loud first packet before sending it to AudioTrack.
                from=Math.min(from,goal);
                primed=true;
            }
            from=Math.min(from,limit);
            float tau=goal<from?.045f:.8f;
            to=Math.min(limit,from+(goal-from)*frames/(frames+rate*tau));
            gain=to;
        }
        float step=(to-from)/frames;
        for(int frame=1;frame<=frames;frame++){
            float scale=from+frame*step;
            for(int next=in.position()+frameBytes;in.position()<next;){
                int value=Math.round(in.getShort()*scale);
                out.putShort((short)Math.max(-CEILING,Math.min(CEILING,value)));
            }
        }
    }
}
