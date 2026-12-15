package app.kankantv.player;

import android.content.Context;
import android.content.SharedPreferences;
import app.kankantv.player.ChannelGuide.Channel;
import java.util.ArrayList;
import java.util.BitSet;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/** A display number belongs to a station, never to a visible row or an individual URL. */
final class StationNumbers {
    private StationNumbers() {}

    static final int MAX = 9999;
    static final String PREFS = "station_numbers_v1";
    private static final int DYNAMIC = 101;
    // A local M3U and the user's separate saved feeds can each contribute 2,000
    // stations. Leave 1,000 additional slots for retired or newly added entries.
    private static final int PERSONAL = 5000;
    private static final String MIXED = "mixed";
    private static final String PAIRS = "file_pairs";
    private static final Pattern ID = Pattern.compile("[0-9a-f]{8}-(?:[0-9a-f]{4}-){3}[0-9a-f]{12}");
    private static final Map<String,Integer> STANDARD = standard();

    // This is the same table on every device. Never reorder or recycle an existing slot.
    private static Map<String,Integer> standard() {
        Map<String,Integer> map = new HashMap<>();
        for (int n=1; n<=17; ++n) map.put("cctv"+n,n);
        map.put("cctv5+",18);
        map.put("cctv4k",19);
        map.put("cctv8k",20);
        String[] satellite = ("北京 天津 河北 山西 内蒙古 辽宁 吉林 黑龙江 上海 江苏 浙江 安徽 福建 江西 "
                + "山东 河南 湖北 湖南 广东 广西 海南 重庆 四川 贵州 云南 西藏 陕西 甘肃 青海 宁夏 新疆 "
                + "台湾 香港 澳门 东方 东南 深圳 厦门 三沙 康巴 兵团 大湾区").split(" ");
        for (int i=0;i<satellite.length;i++) map.put(satellite[i]+"卫视", 21+i);
        return Collections.unmodifiableMap(map);
    }

    private static int standard(Channel item) {
        Integer n = item.managed ? STANDARD.get(item.station) : null;
        return n == null ? 0 : n;
    }

    static Set<String> paired(Context c) {
        try {
            return c.getSharedPreferences(PREFS,Context.MODE_PRIVATE)
                    .getStringSet(PAIRS,Collections.emptySet());
        } catch (ClassCastException invalid) {
            return Collections.emptySet();
        }
    }

    // Keep current and retired numbers occupied. A disappearing playlist must not lend
    // its numbers to another station. Corrupt and duplicate records are repaired once.
    private static final class Registry {
        final SharedPreferences.Editor edits;
        final Map<String,Integer> saved = new HashMap<>();
        final BitSet occupied = new BitSet(MAX+1);
        final Map<Integer,String> owners = new HashMap<>();
        final Set<String> ambiguous = new HashSet<>();
        final boolean mixed;
        int nextManaged = DYNAMIC;
        int nextPrivate;
        boolean dirty;

        Registry(SharedPreferences prefs, boolean hasManaged) {
            Map<String,?> records = prefs.getAll();
            edits = prefs.edit();
            mixed = hasManaged || Boolean.TRUE.equals(records.get(MIXED));
            nextPrivate = mixed ? PERSONAL : 1;
            if (mixed && !Boolean.TRUE.equals(records.get(MIXED))) {
                edits.putBoolean(MIXED,true);
                dirty=true;
            }
            Map<Integer,String> taken = new HashMap<>();
            for (Map.Entry<String,?> e : records.entrySet()) {
                String key=e.getKey();
                Object v=e.getValue();
                if (key==null) { discard(null); continue; }
                if (PAIRS.equals(key)) {
                    if (!(v instanceof Set)) discard(key);
                    continue;
                }
                if (key.startsWith("split.")) {
                    if (Boolean.TRUE.equals(v) && ID.matcher(key.substring(6)).matches())
                        ambiguous.add(key.substring(6));
                    else discard(key);
                    continue;
                }
                if (MIXED.equals(key)) {
                    if (!mixed) discard(key);
                    continue;
                }
                if (key.startsWith("owner.")) {
                    int n=0;
                    try { n=Integer.parseInt(key.substring(6)); }
                    catch (NumberFormatException ignored) {}
                    if (mixed && n>0 && n<DYNAMIC && key.equals("owner."+n)
                            && v instanceof String && ID.matcher((String)v).matches()) {
                        owners.put(n,(String)v);
                    } else discard(key);
                    continue;
                }
                int number=v instanceof Integer ? (Integer)v : 0;
                if (key.length()!=38 || !ID.matcher(key.substring(2)).matches() ||
                        !(key.startsWith("p.") && number>=1 && number<=MAX ||
                          mixed && key.startsWith("b.") && number>=DYNAMIC && number<PERSONAL)) {
                    discard(key);
                    continue;
                }
                int display=display(key,number);
                // A formerly manual-only installation can gain built-in lists on update.
                // A private ordinal beyond the mixed range stays reserved, never wraps.
                int unique=key.startsWith("p.") ? number+MAX : number;
                String old=taken.get(unique);
                if (old!=null) {
                    if (key.compareTo(old)>0) { discard(key); continue; }
                    saved.remove(old);
                    discard(old);
                }
                taken.put(unique,key);
                saved.put(key,number);
                if (display<=MAX) occupied.set(display);
            }
            // An old personal-only catalogue may already use 5000..9999 explicitly.
            // Preserve those numbers before moving lower personal ordinals out of
            // the managed range. Never wrap a higher number onto a different user.
            if (mixed && !Boolean.TRUE.equals(records.get(MIXED)) && !taken.isEmpty()) {
                occupied.clear(PERSONAL,MAX+1);
                int next=PERSONAL;
                for (int i=0;i<MAX;i++) {
                    int old=(i+PERSONAL-1)%MAX+1;
                    String key=taken.get(MAX+old);
                    if (key==null) continue;
                    int n=old>=PERSONAL?old:occupied.nextClearBit(next);
                    if (old<PERSONAL) next=n+1;
                    occupied.set(n);
                    int ordinal=n-PERSONAL+1;
                    if (ordinal!=old) {
                        saved.put(key,ordinal);
                        edits.putInt(key,ordinal);
                        dirty=true;
                    }
                }
            }
        }

        private void discard(String key) {
            edits.remove(key);
            dirty=true;
        }

        private int display(String key,int n) {
            return mixed && key.startsWith("p.") ? n+PERSONAL-1 : n;
        }

        private void fixed(Channel item,int slot) {
            item.number=slot;
            if (!item.numberKey.equals(owners.get(slot))) {
                edits.putString("owner."+slot,item.numberKey);
                dirty=true;
            }
        }

        private String key(Channel item) {
            return (item.managed?"b.":"p.")+item.numberKey;
        }

        private void moveNumber(String former,String current) {
            Integer slot=saved.remove(former);
            if(slot==null)return;
            saved.put(current,slot);
            edits.remove(former).putInt(current,slot);
            dirty=true;
        }

        private void adoptGroups(Context context,List<Channel> rows) {
            Set<String> names=new HashSet<>(), duplicates=new HashSet<>();
            Set<String> pairs=new HashSet<>();
            for(Channel row:rows){
                if(!row.personal)continue;
                if(!names.add(row.name))duplicates.add(row.name);
                if(row.mergedPersonal==null)continue;
                String file=key(row), subscription="p."+row.alternateNumberKey;
                if(saved.containsKey(file) && saved.containsKey(subscription))continue;
                if(!saved.containsKey(file))moveNumber(subscription,file);
                pairs.add(row.mergedPersonal);
            }
            if(!pairs.equals(paired(context))){
                if(pairs.isEmpty())edits.remove(PAIRS);
                else edits.putStringSet(PAIRS,pairs);
                dirty=true;
            }
            if(names.isEmpty())return;
            SharedPreferences prefs=Node.prefs(context);
            String last=prefs.getString("lastStation",""), previous=prefs.getString("previousStation","");
            for(Channel row:rows) {
                if(!row.personal)continue;
                if(row.mergedPersonal!=null && HiddenChannels.contains(context,row.mergedPersonal)){
                    HiddenChannels.hide(context,row);
                    HiddenChannels.restore(context,row.mergedPersonal);
                }
                if(PersonalFeeds.GROUP.equals(row.group))continue;
                String old=ChannelGuide.legacyPersonalId(row.name);
                if(ambiguous.contains(old))continue;
                if(duplicates.contains(row.name)){
                    // A later removal of one group is not evidence of the user's
                    // intended destination for an ambiguous pre-upgrade favourite.
                    ambiguous.add(old);
                    edits.putBoolean("split."+old,true);
                    dirty=true;
                    continue;
                }
                String key=key(row);
                if(saved.containsKey(key))continue;
                String former="p."+ChannelGuide.legacyPersonalNumber(row.name);
                if(!saved.containsKey(former) && !old.equals(last) && !old.equals(previous)
                        && !ChannelGuide.favorite(context,old) && !HiddenChannels.contains(context,old))continue;
                moveNumber(former,key);
                ChannelGuide.adoptPersonal(context,row,old);
            }
        }

        private void prefer(Channel item) {
            int requested=item.suggestedNumber;
            if(requested<(mixed?PERSONAL:1) || requested>MAX || occupied.get(requested))return;
            String key=key(item);
            if(saved.containsKey(key))return;
            occupied.set(requested);
            int stored=mixed?requested-PERSONAL+1:requested;
            saved.put(key,stored);
            edits.putInt(key,stored);
            dirty=true;
        }

        private void allocate(Channel item) {
            String key=key(item);
            Integer savedNumber=saved.get(key);
            if (savedNumber!=null) {
                int n=display(key,savedNumber);
                item.number=n<=MAX?n:0;
                return;
            }
            int limit=item.managed ? PERSONAL-1 : MAX;
            int n=occupied.nextClearBit(item.managed ? nextManaged : nextPrivate);
            if (item.managed) nextManaged=n+1;
            else nextPrivate=n+1;
            if (n>limit) {
                // Keep the channel in the list without forging someone else's shortcut.
                item.number=0;
                return;
            }
            occupied.set(n);
            item.number=n;
            int ordinal=item.managed || !mixed ? n : n-PERSONAL+1;
            saved.put(key,ordinal);
            edits.putInt(key,ordinal);
            dirty=true;
        }
    }

    /** Call on acceptance of a complete snapshot, before filtering favourites and hidden rows. */
    static synchronized List<Channel> assign(Context context,List<Channel> rows) {
        List<Channel> result=new ArrayList<>(rows);
        if (result.isEmpty()) return result;
        boolean managed=false;
        for (Channel row : result) if (row.managed) { managed=true; break; }
        Registry registry=new Registry(context.getSharedPreferences(PREFS,Context.MODE_PRIVATE),managed);
        registry.adoptGroups(context,result);
        // Existing reservations win, then the first station in the main playlist
        // claiming a free number. Only then fill gaps for stations without a claim.
        for(Channel row:result)if(!row.managed && row.suggestedNumber>0)registry.prefer(row);
        Map<Integer,Channel> winners=new HashMap<>();
        for (Channel row : result) {
            int slot=standard(row);
            if (slot==0) continue;
            String owner=registry.owners.get(slot);
            // An intentionally separate group with the same network label keeps its
            // extended number even when the ordinary station temporarily disappears.
            if (registry.saved.containsKey("b."+row.numberKey) && owner!=null && !row.numberKey.equals(owner)) continue;
            Channel other=winners.get(slot);
            if (other==null || row.numberKey.equals(owner) ||
                    (!other.numberKey.equals(owner) && row.numberKey.compareTo(other.numberKey)<0)) {
                winners.put(slot,row);
            }
        }
        List<Channel> newcomers=new ArrayList<>();
        for (Channel row : result) {
            int slot=standard(row);
            if (slot!=0 && winners.get(slot)==row) registry.fixed(row,slot);
            else if (row.managed) newcomers.add(row);
            else registry.allocate(row);
        }
        // The order of simultaneous provider downloads must not choose the first number.
        Collections.sort(newcomers,(a,b)->{
            int byName=a.name.compareTo(b.name);
            return byName!=0 ? byName : a.numberKey.compareTo(b.numberKey);
        });
        for (Channel row : newcomers) registry.allocate(row);
        if (registry.dirty) registry.edits.apply();
        Collections.sort(result,(a,b)->Integer.compare(a.number>0?a.number:MAX+1,b.number>0?b.number:MAX+1));
        return result;
    }

    static int number(List<Channel> visible, Channel item) {
        if (item==null) return 0;
        Channel alias=null;
        boolean ambiguous=false;
        for (Channel row : visible) {
            if (row==item || row.id.equals(item.id)) return row.number;
            if (row.matchesId(item.id) || item.matchesId(row.id)) {
                if (alias!=null) ambiguous=true;
                alias=row;
            }
        }
        return ambiguous || alias==null?0:alias.number;
    }

    static Channel find(List<Channel> visible, int number) {
        if (number<1 || number>MAX) return null;
        for (Channel row : visible) if (row.number==number) return row;
        return null;
    }
}
