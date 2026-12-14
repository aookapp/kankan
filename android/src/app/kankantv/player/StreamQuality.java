package app.kankantv.player;

import android.content.Context;
import androidx.media3.common.C;
import androidx.media3.common.Format;
import androidx.media3.common.TrackSelectionOverride;
import androidx.media3.common.TrackSelectionParameters;
import androidx.media3.common.Tracks;
import androidx.media3.exoplayer.ExoPlayer;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/** A preference for the current stream's video renditions, never a claim about its output. */
@androidx.annotation.OptIn(markerClass=androidx.media3.common.util.UnstableApi.class)
enum StreamQuality {
    AUTO("自动"), ORIGINAL("原画优先"), ECONOMY("流畅优先");

    private static final String KEY="streamQuality";
    final String label;
    StreamQuality(String label){this.label=label;}

    static StreamQuality get(Context c){
        try{return valueOf(Node.prefs(c).getString(KEY,AUTO.name()));}
        catch(IllegalArgumentException|ClassCastException ignored){return AUTO;}
    }

    static void set(Context c, StreamQuality quality){
        Node.prefs(c).edit().putString(KEY,quality.name()).apply();
    }

    private static boolean playable(Tracks.Group group,int index){
        // A trick-play image, sign-language overlay or other camera angle isn't an ABR rung.
        int other=C.ROLE_FLAG_TRICK_PLAY|C.ROLE_FLAG_AUXILIARY|C.ROLE_FLAG_ALTERNATE|
                C.ROLE_FLAG_SUPPLEMENTARY|C.ROLE_FLAG_SIGN;
        return group.isTrackSupported(index) && (group.getTrackFormat(index).roleFlags & other)==0;
    }

    private static long pixels(Format f){
        return f.width>0 && f.height>0 ? (long)f.width*f.height : 0;
    }

    private static int bitrate(Format f){
        return f.averageBitrate>0 ? f.averageBitrate : f.peakBitrate;
    }

    private static boolean hasRate(Format f){
        return f.frameRate>0 && !Float.isInfinite(f.frameRate);
    }

    static boolean available(Tracks tracks){
        if(tracks==null)return false;
        long size=0;
        int bits=0,rate=0;
        for(Tracks.Group group:tracks.getGroups()){
            if(group.getType()!=C.TRACK_TYPE_VIDEO)continue;
            for(int i=0;i<group.length;i++){
                if(!playable(group,i))continue;
                Format f=group.getTrackFormat(i);
                long p=pixels(f);
                int b=bitrate(f), r=hasRate(f)?Math.round(f.frameRate):0;
                // Missing fields don't distinguish two otherwise identical video variants.
                if((p>0 && size>0 && p!=size) || (b>0 && bits>0 && b!=bits) ||
                        (r>0 && rate>0 && r!=rate))return true;
                if(p>0)size=p;
                if(b>0)bits=b;
                if(r>0)rate=r;
            }
        }
        return false;
    }

    private static boolean withinLimit(Format f){
        return pixels(f)>0 && Math.min(f.width,f.height)<=720 && Math.max(f.width,f.height)<=1280;
    }

    private static boolean better(Format candidate,Format best){
        if(best==null || pixels(candidate)!=pixels(best))return best==null || pixels(candidate)>pixels(best);
        if(bitrate(candidate)!=bitrate(best))return bitrate(candidate)>bitrate(best);
        return hasRate(candidate) && (!hasRate(best) || candidate.frameRate>best.frameRate);
    }

    private TrackSelectionOverride override(Tracks tracks){
        if(this==AUTO || !available(tracks))return null;
        Tracks.Group chosen=null;
        Format best=null;
        int index=-1;
        boolean aboveLimit=false;
        for(Tracks.Group group:tracks.getGroups()){
            if(group.getType()!=C.TRACK_TYPE_VIDEO)continue;
            for(int i=0;i<group.length;i++){
                if(!playable(group,i))continue;
                Format format=group.getTrackFormat(i);
                if(this==ECONOMY && !withinLimit(format)){aboveLimit=true;continue;}
                if(better(format,best)){chosen=group;index=i;best=format;}
            }
        }
        // Leave the automatic selector in control if there is nothing to cap, or
        // no proven <=720p option. Never install an empty (disabled) override.
        if(chosen==null || (this==ECONOMY && !aboveLimit))return null;
        if(this==ORIGINAL || !chosen.isAdaptiveSupported())
            return new TrackSelectionOverride(chosen.getMediaTrackGroup(),index);
        List<Integer> indices=new ArrayList<>();
        for(int i=0;i<chosen.length;i++){
            if(playable(chosen,i) && withinLimit(chosen.getTrackFormat(i)))indices.add(i);
        }
        return new TrackSelectionOverride(chosen.getMediaTrackGroup(),indices);
    }

    static boolean canEconomize(Tracks tracks){
        return ECONOMY.override(tracks)!=null;
    }

    void apply(ExoPlayer player){
        TrackSelectionOverride desired=override(player.getCurrentTracks());
        TrackSelectionParameters current=player.getTrackSelectionParameters();
        int count=0;
        for(TrackSelectionOverride item:current.overrides.values()){
            if(item.getType()==C.TRACK_TYPE_VIDEO)count++;
        }
        // Safe on every onTracksChanged, even if the setter triggers another callback.
        if(desired==null ? count==0 : count==1 && desired.equals(current.overrides.get(desired.mediaTrackGroup)))return;
        TrackSelectionParameters.Builder builder=current.buildUpon().clearOverridesOfType(C.TRACK_TYPE_VIDEO);
        if(desired!=null)builder.addOverride(desired);
        player.setTrackSelectionParameters(builder.build());
    }

    private static String decimal(double value){
        return String.format(Locale.ROOT,"%.2f",value).replaceFirst("\\.?0+$","");
    }

    static String describe(Format format){
        if(format==null || (format.sampleMimeType!=null && !format.sampleMimeType.startsWith("video/")))return "";
        StringBuilder text=new StringBuilder();
        if(pixels(format)>0)text.append(format.width).append('×').append(format.height);
        if(hasRate(format)){
            if(text.length()>0)text.append(" · ");
            text.append(decimal(format.frameRate)).append(" fps");
        }
        int b=bitrate(format);
        if(b>0){
            if(text.length()>0)text.append(" · ");
            text.append(format.averageBitrate>0?"标称 ":"峰值 ");
            if(b>=1_000_000)text.append(decimal(b/1_000_000d)).append(" Mbps");
            else if(b>=1000)text.append(decimal(b/1000d)).append(" kbps");
            else text.append(b).append(" bps");
        }
        return text.toString();
    }
}
