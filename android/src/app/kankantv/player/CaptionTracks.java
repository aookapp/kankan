package app.kankantv.player;

import android.content.Context;
import android.content.SharedPreferences;
import androidx.media3.common.C;
import androidx.media3.common.Format;
import androidx.media3.common.TrackSelectionOverride;
import androidx.media3.common.TrackSelectionParameters;
import androidx.media3.common.Tracks;
import androidx.media3.exoplayer.ExoPlayer;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;

/** Immutable, display-safe snapshot. No player, manifest or stream address is retained. */
@androidx.annotation.OptIn(markerClass=androidx.media3.common.util.UnstableApi.class)
public final class CaptionTracks {
    public static final String AUTO="auto", OFF="off";
    public static final CaptionTracks EMPTY=new CaptionTracks(Collections.emptyList(),AUTO,"");
    private static final String KEY="captions.";

    public static final class Option {
        public final String id,label;
        private Option(String id,String label){this.id=id;this.label=label;}
        @Override public boolean equals(Object other){
            if(!(other instanceof Option))return false;
            Option option=(Option)other;
            return id.equals(option.id) && label.equals(option.label);
        }
        @Override public int hashCode(){return Objects.hash(id,label);}
    }

    public final List<Option> options;
    public final String selected,activeLabel;

    private CaptionTracks(List<Option> options,String selected,String activeLabel){
        this.options=Collections.unmodifiableList(options);
        this.selected=selected;
        this.activeLabel=activeLabel;
    }

    public boolean available(){return !options.isEmpty();}
    public boolean accepts(String id){
        if(AUTO.equals(id) || OFF.equals(id))return true;
        for(Option option:options)if(option.id.equals(id))return true;
        return false;
    }
    public CaptionTracks withSelection(String id){
        return accepts(id)?new CaptionTracks(options,id,""):this;
    }

    @Override public boolean equals(Object other){
        if(!(other instanceof CaptionTracks))return false;
        CaptionTracks snapshot=(CaptionTracks)other;
        return selected.equals(snapshot.selected) && activeLabel.equals(snapshot.activeLabel)
                && options.equals(snapshot.options);
    }
    @Override public int hashCode(){return Objects.hash(options,selected,activeLabel);}

    private static String key(String source){
        return source==null || source.trim().isEmpty()?null:KEY+OfficialBlocklist.hash(source);
    }

    public static void choose(Context c,String sourceId,String id){
        String key=key(sourceId);
        if(key==null || id==null)return;
        SharedPreferences.Editor edit=Node.prefs(c).edit();
        if(AUTO.equals(id))edit.remove(key);
        else if(OFF.equals(id) || id.matches("[0-9a-f]{64}"))edit.putString(key,id);
        else return;
        edit.apply();
    }

    // A manifest label can be a signed URL or provider metadata. Only use it as
    // a language hint. The UI gets a localized language name or a neutral label.
    private static String language(Format f){
        String tag=f.language==null?"":f.language.trim().replace('_','-').toLowerCase(Locale.ROOT);
        if(!tag.matches("[a-z]{2,3}(-[a-z0-9]{2,8})*"))tag="";
        String base=tag.split("-",2)[0];
        if(base.equals("zh") || base.equals("cmn") || base.equals("zho") || base.equals("chi")
                || base.equals("yue") || base.isEmpty() || base.equals("und")){
            String parts="-"+tag+"-";
            if(parts.contains("-hans-") || parts.contains("-chs-"))return "简体中文";
            if(parts.contains("-hant-") || parts.contains("-cht-"))return "繁体中文";
            if(parts.contains("-cn-") || parts.contains("-sg-"))return "简体中文";
            if(parts.contains("-tw-") || parts.contains("-hk-") || parts.contains("-mo-"))return "繁体中文";
            String hint=f.label==null?"":f.label.trim().toLowerCase(Locale.ROOT);
            if(hint.matches("简体(中文|字幕)?|简中|簡體(中文|字幕)?|簡中|simplified chinese|zh-hans|chs"))
                return "简体中文";
            if(hint.matches("繁体(中文|字幕)?|繁體(中文|字幕)?|繁中|traditional chinese|zh-hant|cht"))
                return "繁体中文";
            if(base.equals("yue"))return "粤语";
            if((!base.isEmpty() && !base.equals("und")) || hint.matches("中文(字幕)?|普通话|chinese"))return "中文";
            if(hint.matches("english|英语|英文"))return "英语";
            return "字幕";
        }
        String name=Locale.forLanguageTag(tag).getDisplayLanguage(Locale.SIMPLIFIED_CHINESE);
        return name.isEmpty() || name.equalsIgnoreCase(base)?"字幕":name;
    }

    private static int rank(String language,int flags){
        if("简体中文".equals(language))return 0;
        if("中文".equals(language))return 1;
        if("繁体中文".equals(language))return 2;
        return (flags & (C.SELECTION_FLAG_DEFAULT|C.SELECTION_FLAG_FORCED))!=0?3:4;
    }

    /** A group and index are valid only for this enumeration, never as saved preferences. */
    private static final class Entry {
        final Tracks.Group group;
        final int index,priority;
        final String id,label;
        Entry(Tracks.Group group,int index,Map<String,Integer> seen){
            this.group=group;this.index=index;
            Format f=group.getTrackFormat(index);
            String name=language(f);
            priority=rank(name,f.selectionFlags);
            if((f.selectionFlags&C.SELECTION_FLAG_FORCED)!=0)name+=" · 强制";
            else if((f.roleFlags&C.ROLE_FLAG_DESCRIBES_MUSIC_AND_SOUND)!=0)name+=" · 听障";
            label=name;
            String signature=group.getMediaTrackGroup().id+"\n"+f.id+"\n"+f.language+"\n"+f.label+"\n"
                    +f.sampleMimeType+"\n"+f.roleFlags+"\n"+f.accessibilityChannel;
            // Identical entries have no distinguishing key. Only those need an ordinal.
            id=OfficialBlocklist.hash(signature+"\n"+increment(seen,signature));
        }
    }

    private static int increment(Map<String,Integer> counts,String key){
        Integer previous=counts.get(key);
        int next=previous==null?1:previous+1;
        counts.put(key,next);
        return next;
    }

    private static List<Entry> entries(Tracks tracks){
        List<Entry> entries=new ArrayList<>();
        if(tracks==null)return entries;
        Map<String,Integer> seen=new HashMap<>();
        for(Tracks.Group group:tracks.getGroups()){
            if(group.getType()!=C.TRACK_TYPE_TEXT)continue;
            for(int i=0;i<group.length;i++)
                if(group.isTrackSupported(i))entries.add(new Entry(group,i,seen));
        }
        return entries;
    }

    public static CaptionTracks read(Context c,String sourceId,Tracks tracks){
        String key=key(sourceId),saved=AUTO;
        if(key!=null){
            try{saved=Node.prefs(c).getString(key,AUTO);}
            catch(ClassCastException ignored){ /* Invalid legacy preference. */ }
        }
        List<Entry> rows=entries(tracks);
        if(rows.isEmpty() && !OFF.equals(saved))return EMPTY;
        String selected=OFF.equals(saved)?OFF:AUTO, active="";
        Map<String,Integer> counts=new HashMap<>(),ordinals=new HashMap<>();
        for(Entry row:rows)increment(counts,row.label);
        List<Option> options=new ArrayList<>(rows.size());
        for(Entry row:rows){
            String label=row.label;
            if(counts.get(label)>1)label+=" "+increment(ordinals,row.label);
            options.add(new Option(row.id,label));
            if(row.id.equals(saved))selected=saved;
            if(active.isEmpty() && row.group.isTrackSelected(row.index))active=label;
        }
        return new CaptionTracks(options,selected,OFF.equals(selected)?"":active);
    }

    public void apply(ExoPlayer player){
        boolean off=OFF.equals(selected);
        Entry target=null;
        if(!off)for(Entry row:entries(player.getCurrentTracks())){
            if(selected.equals(row.id)){target=row;break;}
            if(target==null || row.priority<target.priority)target=row;
        }
        TrackSelectionOverride desired=target==null?null:
                new TrackSelectionOverride(target.group.getMediaTrackGroup(),target.index);
        TrackSelectionParameters current=player.getTrackSelectionParameters();
        int count=0;
        for(TrackSelectionOverride item:current.overrides.values())
            if(item.getType()==C.TRACK_TYPE_TEXT)count++;
        boolean matching=desired==null?count==0:
                count==1 && desired.equals(current.overrides.get(desired.mediaTrackGroup));
        if(matching && current.disabledTrackTypes.contains(C.TRACK_TYPE_TEXT)==off)return;
        TrackSelectionParameters.Builder builder=current.buildUpon().clearOverridesOfType(C.TRACK_TYPE_TEXT)
                .setTrackTypeDisabled(C.TRACK_TYPE_TEXT,off);
        if(desired!=null)builder.addOverride(desired);
        player.setTrackSelectionParameters(builder.build());
    }
}
