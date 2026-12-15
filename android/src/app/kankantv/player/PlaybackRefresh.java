package app.kankantv.player;

import app.kankantv.player.ChannelGuide.Channel;
import java.util.Collections;
import java.util.List;

/** Main-thread handoff. A downloaded list is never a command to change stations. */
final class PlaybackRefresh {
    private final LiveActivity a;
    private List<Channel> pending;
    private List<Channel> numbered = Collections.emptyList();
    private List<Channel> formerOrder = Collections.emptyList();

    PlaybackRefresh(LiveActivity a){this.a=a;}

    static int index(List<Channel> rows,String id){
        int alias=-1;
        for(int i=0;i<rows.size();i++){
            Channel row=rows.get(i);
            if(row.id.equals(id))return i;
            if(alias<0 && row.matchesId(id))alias=i;
        }
        return alias;
    }
    static Channel find(List<Channel> rows,String id){
        int i=index(rows,id);
        return i<0?null:rows.get(i);
    }
    static Channel matchVisible(List<Channel> visible,Channel original){
        if(original==null)return null;
        Channel latest=original.number>0 ? StationNumbers.find(visible,original.number) : find(visible,original.id);
        return latest!=null && (latest.matchesId(original.id)||original.matchesId(latest.id)) ? latest : null;
    }
    static boolean sameStream(Catalog.Entry left,Catalog.Entry right){
        return left!=null && right!=null && left.id.equals(right.id) && left.url.equals(right.url)
            && left.name.equals(right.name) && left.group.equals(right.group);
    }
    private static Channel continuingStream(List<Channel> rows,Catalog.Entry playing){
        // Two catalogues may intentionally have different station identities
        // but share a stream. Reuse only that live session, never its preferences.
        Channel found=null;
        for(Channel row:rows)for(Catalog.Entry candidate:row.sources){
            if(!sameStream(playing,candidate))continue;
            if(found!=null && found!=row)return null;
            found=row;
        }
        return found;
    }
    static int source(Channel ch,String id){
        if(ch!=null)for(int i=0;i<ch.sources.size();i++)if(ch.sources.get(i).id.equals(id))return i;
        return -1;
    }
    void reset(){
        pending=null;
        numbered=formerOrder=Collections.emptyList();
    }
    void beginNumber(List<Channel> visible){numbered=visible;}
    void endNumber(){numbered=Collections.emptyList();}
    Channel numbered(int number){
        // The first key binds the lookup to what the viewer saw. Do not dial
        // a newly assigned station if an update arrives before confirmation.
        Channel original=StationNumbers.find(numbered,number);
        return matchVisible(a.shown,original);
    }
    void tuned(){formerOrder=Collections.emptyList();}
    Channel adjacent(int delta){
        int count=a.shown.size();
        if(count==0)return null;
        if(a.channel!=null){
            int at=index(a.shown,a.channel.id);
            if(at>=0)return a.shown.get((at+delta+count)%count);
            // If the current entry disappeared, prefer its surviving neighbour.
            int old=index(formerOrder,a.channel.id);
            if(old>=0)for(int i=1;i<formerOrder.size();i++){
                int next=(old+i*delta+formerOrder.size())%formerOrder.size();
                Channel match=find(a.shown,formerOrder.get(next).id);
                if(match!=null)return match;
            }
        }
        return a.shown.get(delta<0?count-1:0);
    }
    void flush(){
        if(pending!=null && a.canView())apply(pending,false,false);
    }
    void offer(List<Channel> fresh){
        if(!a.canView())return;
        if(a.chooser!=null&&a.channel!=null){
            // Keep the visible menu stable until the viewer chooses a row or leaves.
            a.quiet.stop();
            pending=fresh;
            return;
        }
        apply(fresh,false,false);
    }
    void apply(List<Channel> fresh,boolean networkChanged,boolean manual){
        pending=null;
        if(!a.canView())return;
        fresh=HiddenChannels.visible(a,StationNumbers.assign(a,fresh));
        a.quiet.stop();
        Channel current=a.channel;
        Channel match=current==null?null:find(fresh,current.id);
        Catalog.Entry active=current==null||a.line<0||a.line>=current.sources.size()?null:current.sources.get(a.line);
        if(match==null && manual && !networkChanged && active!=null && a.session!=null &&
                a.rendering && !a.paused && !a.buffering && !a.failed && !a.waiting){
            match=continuingStream(fresh,active);
        }
        int line=active==null?-1:source(match,active.id);
        if(networkChanged||manual){
            if(a.pairing!=null&&a.pairing.isOpen())a.pairing.close();
            a.clearNumber();
        }
        if(current!=null&&match==null&&index(a.shown,current.id)>=0)formerOrder=a.shown;
        a.all=fresh;
        if(a.paused&&!manual){
            // A paused decoder was released. Do not resume it for a network
            // event. A subsequent play action resolves the current link again.
            if(networkChanged){a.release();a.paused=true;a.message="已暂停";}
            if(line>=0){a.channel=match;a.line=line;}
            a.refreshChannels();
            return;
        }
        if(!networkChanged&&a.session!=null&&(!manual||line>=0)){
            // Keep the actual playing source even when its URL was replaced
            // or removed. Never repurpose its array index for a different URL.
            if(line>=0){a.channel=match;a.line=line;}
            a.refreshChannels();
            if(a.deferredStation!=null && a.automatic&&!a.rendering&&!a.paused){
                Channel preferred=find(a.shown,a.deferredStation);
                if(preferred!=null){
                    a.deferredStation=null;
                    if(preferred!=a.channel)a.startChannel(preferred,true);
                }
            }
            if(a.rendering&&!a.paused&&!a.buffering)a.quiet.stable();
            return;
        }
        if(!networkChanged&&!manual&&a.automatic&&a.failed&&a.deferredStation!=null){
            a.refreshChannels();
            Channel preferred=find(a.shown,a.deferredStation);
            if(preferred!=null){
                a.deferredStation=null;
                a.startChannel(preferred,true);
                return;
            }
        }
        if(!networkChanged&&!manual&&a.failed&&current!=null&&
                (match==null || (line>=0&&match.sources.size()==current.sources.size()))){
            if(line>=0){a.channel=match;a.line=line;}
            a.refreshChannels();
            return;
        }
        a.release();
        a.channel=null;a.line=0;
        a.refreshChannels();
        if(match!=null&&a.shown.contains(match))a.startChannel(match,true);
        else a.openLast();
    }
}
