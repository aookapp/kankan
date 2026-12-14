package app.kankantv.player;

import android.content.Context;
import android.os.Build;
import androidx.media3.common.C;
import androidx.media3.common.audio.AudioProcessor;
import androidx.media3.common.audio.AudioProcessor.AudioFormat;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Locale;
import java.util.Random;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import static org.junit.Assert.*;

/** No microphone, network, AudioTrack or media files. All inputs are synthesized here. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk={23,27,35},manifest=Config.NONE)
public class ChannelLevelerTest {
    private Context app;
    private static final int RATE=48000, FRAMES=960;

    @Before public void defaults(){
        app=RuntimeEnvironment.getApplication();
        assertTrue(ChannelLeveler.enabled(app));
    }

    private ChannelLeveler pcm(int channels) throws Exception{
        ChannelLeveler processor=new ChannelLeveler(app);
        AudioFormat format=new AudioFormat(RATE,channels,C.ENCODING_PCM_16BIT);
        assertEquals(format,processor.configure(format));
        processor.flush();
        assertTrue(processor.isActive());
        return processor;
    }
    private static ByteBuffer block(int length){
        return ByteBuffer.allocateDirect(length).order(ByteOrder.LITTLE_ENDIAN);
    }
    private static ByteBuffer process(ChannelLeveler processor,ByteBuffer data){
        int count=data.remaining();
        processor.queueInput(data);
        assertFalse(data.hasRemaining());
        ByteBuffer out=processor.getOutput();
        assertEquals(count,out.remaining());
        return out;
    }
    private static ByteBuffer tone(int amplitude){
        ByteBuffer data=block(FRAMES*4);
        for(int i=0;i<FRAMES;i++){
            short left=(short)Math.round(amplitude*Math.sin(2*Math.PI*1000*i/RATE));
            data.putShort(left).putShort((short)(-left/2));
        }
        data.flip();
        return data;
    }
    private static double db(double signal){return 20*Math.log10(signal/32768d);}

    private double measure(ChannelLeveler processor,int amplitude){
        ByteBuffer signal=tone(amplitude);
        long before=0,after=0;
        int inPeak=0,outPeak=0;
        // Five seconds of stereo, measuring the louder channel in the final second.
        for(int pass=0;pass<250;pass++){
            signal.rewind();
            ByteBuffer out=process(processor,signal);
            if(pass<200)continue;
            for(int frame=0;frame<FRAMES;frame++){
                int raw=signal.getShort(frame*4),leveled=out.getShort();
                out.getShort();
                before+=(long)raw*raw;after+=(long)leveled*leveled;
                inPeak=Math.max(inPeak,Math.abs(raw));outPeak=Math.max(outPeak,Math.abs(leveled));
            }
        }
        double inDb=db(Math.sqrt((double)before/RATE)),outDb=db(Math.sqrt((double)after/RATE));
        System.out.printf(Locale.ROOT,"API%d RMS %.3f -> %.3f dBFS, peak %d -> %d%n",
            Build.VERSION.SDK_INT,inDb,outDb,inPeak,outPeak);
        assertTrue(outDb-inDb<=10.05);
        assertTrue(outDb-inDb>=-16.05);
        return outDb;
    }

    @Test public void channelChangesConvergeAndBoostIsBounded() throws Exception{
        ChannelLeveler p=pcm(2);
        double quiet=measure(p,1500);
        p.flush();
        double loud=measure(p,26000);
        assertEquals(-20,quiet,.2);
        assertEquals(-20,loud,.2);
        assertTrue(Math.abs(quiet-loud)<.3);
        p.flush();
        assertTrue(measure(p,900)<-23.9);
    }

    @Test public void silenceDoesNotBuildGainOrRaiseTheNoiseFloor() throws Exception{
        ChannelLeveler p=pcm(2);
        ByteBuffer soft=tone(1500);
        for(int i=0;i<100;i++){soft.rewind();process(p,soft);}
        ByteBuffer noise=block(FRAMES*4);
        while(noise.hasRemaining())noise.putShort((short)32).putShort((short)-32);
        noise.flip();
        assertEquals(noise.duplicate(),process(p,noise));
        int peak=0;
        ByteBuffer silence=block(FRAMES*4);
        for(int i=0;i<50;i++){
            silence.rewind();
            ByteBuffer out=process(p,silence);
            while(out.hasRemaining())peak=Math.max(peak,Math.abs((int)out.getShort()));
        }
        assertEquals(0,peak);
        System.out.println("silence peak="+peak+"; low noise unchanged at +/-32");
    }

    @Test public void abruptSixChannelPeakIsLimitedWithOneGainForAllChannels() throws Exception{
        ChannelLeveler p=pcm(6);
        ByteBuffer data=block(FRAMES*12);
        for(int i=0;i<FRAMES;i++){
            data.putShort((short)1150).putShort((short)-575).putLong(0);
        }
        for(int i=0;i<150;i++){data.rewind();process(p,data);}
        data.rewind();
        data.putShort(0,Short.MIN_VALUE).putShort(2,(short)16384).putShort(4,(short)-8192)
            .putShort(6,Short.MAX_VALUE);
        ByteBuffer out=process(p,data);
        int peak=-out.getShort();
        assertTrue(peak<=29204 && peak>=29000);
        assertEquals(peak*.5,out.getShort(),1);
        assertEquals(-peak*.25,out.getShort(),1);
        assertEquals(peak,out.getShort(),1);
        assertEquals(0,out.getShort());assertEquals(0,out.getShort());
        System.out.printf(Locale.ROOT,"6ch peak 32768 -> %d (%.3f dBFS)%n",peak,db(peak));
    }

    @Test public void bypassIsBitExactAcrossExistingPlayersAndFlushResetsGain() throws Exception{
        ChannelLeveler first=pcm(2),second=pcm(2);
        ByteBuffer low=tone(1500);
        for(int i=0;i<125;i++){low.rewind();process(first,low);}
        first.flush();
        assertEquals(process(first,tone(1500)),process(second,tone(1500)));
        ChannelLeveler.setEnabled(app,false);
        assertFalse(ChannelLeveler.enabled(app));
        byte[] bytes=new byte[4096];new Random(55).nextBytes(bytes);
        for(ChannelLeveler p:new ChannelLeveler[]{first,second,pcm(2)}){
            ByteBuffer data=block(bytes.length+8);data.position(8);data.put(bytes);data.flip();data.position(8);
            assertEquals(ByteBuffer.wrap(bytes),process(p,data));
        }
        ChannelLeveler.setEnabled(app,true);
        assertTrue(ChannelLeveler.enabled(app));
        ByteBuffer hot=tone(26000);
        assertNotEquals(hot.duplicate(),process(first,hot));
        first.queueEndOfStream();
        assertEquals(0,first.getOutput().remaining());assertTrue(first.isEnded());
        System.out.println("bypass identical bytes="+bytes.length+" x 3; resume in same processor; tail bytes=0");
    }

    @Test public void inactiveFormatsAndPartialFramesAreNotReinterpreted() throws Exception{
        ChannelLeveler p=new ChannelLeveler(app);
        for(int encoding:new int[]{C.ENCODING_PCM_FLOAT,C.ENCODING_PCM_8BIT,C.ENCODING_AC3}){
            assertSame(AudioFormat.NOT_SET,p.configure(new AudioFormat(RATE,2,encoding)));
            assertFalse(p.isActive());
        }
        p=pcm(2);
        byte[] tail={1,2,3};
        assertEquals(ByteBuffer.wrap(tail),process(p,ByteBuffer.wrap(tail)));
        assertEquals(0,process(p,block(0)).remaining());
        p.reset();
    }
}
