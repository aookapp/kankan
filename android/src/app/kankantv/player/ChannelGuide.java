package app.kankantv.player;

import android.content.Context;
import android.content.SharedPreferences;
import android.net.Network;
import java.nio.charset.StandardCharsets;
import java.text.Normalizer;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Set;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.json.JSONException;
import org.json.JSONObject;

public final class ChannelGuide {
    private static final long WEEK = 7L * 86400000;
    private static final Pattern SEPARATORS = Pattern.compile("[-_\\s　]+");
    private static final String FAVORITES = "channel_favorites";
    private static final String FEEDBACK = "channel_feedback";
    private static final int MAX_RESULTS = 512;
    private static final long COOLDOWN = 10 * 60 * 1000L;
    private static final long DAY = 86400000L;

    private ChannelGuide() {}

    /** Local XMLTV hints only. Ignore titles, logos, playback URLs and provider directives. */
    private static final class GuideHints {
        private static final Pattern FIELD=Pattern.compile(
                "\\s+([A-Za-z0-9_.:-]+)\\s*=\\s*(?:\"([^\"]*)\"|([^\\s\",]+))(?=\\s|$)");
        private static final Pattern ADDRESS=Pattern.compile("(?:[0-9]{1,3}\\.){3}[0-9]{1,3}");
        String name,id,simulcast;
        boolean conflict;

        private static boolean safe(String value){
            if(value.length()>256 || ADDRESS.matcher(value).matches())return false;
            for(int i=0;i<value.length();i++){
                char ch=value.charAt(i);
                if(!Character.isLetterOrDigit(ch) && " -_.+＋,，·()（）[]【】".indexOf(ch)<0)return false;
            }
            return true;
        }

        void add(String info){
            int end=Catalog.titleSeparator(info),pos=8;
            if(end<=pos)return;
            while(pos<end && Character.isWhitespace(info.charAt(pos)))pos++;
            while(pos<end && !Character.isWhitespace(info.charAt(pos)))pos++;
            // Consume whole attributes, including quoted values of unrelated keys.
            // A nested string in a logo or group must never become a second attribute.
            Matcher field=FIELD.matcher(info);
            while(pos<end && field.region(pos,end).lookingAt()){
                pos=field.end();
                String key=field.group(1);
                boolean title="tvg-name".equalsIgnoreCase(key);
                boolean same="kankan-simulcast".equalsIgnoreCase(key);
                if(!title && !same && !"tvg-id".equalsIgnoreCase(key))continue;
                String value=(field.group(2)==null?field.group(3):field.group(2)).trim();
                if(same){
                    // A publisher's explicit scheduling assertion, never an XMLTV hint.
                    simulcast=simulcast==null?value:"";
                    continue;
                }
                if(value.isEmpty())continue;
                String previous=title?name:id;
                if(!safe(value) || (previous!=null && !previous.equals(value))){
                    conflict=true;
                    return;
                }
                if(title)name=value;else id=value;
            }
        }
    }

    public static final class Channel {
        public final String id, name, group;
        /** Assigned only when the player accepts the catalogue. Zero has no numeric shortcut. */
        public int number;
        final String numberKey, alternateNumberKey, mergedPersonal;
        final int suggestedNumber;
        final boolean managed;
        final String station;
        final boolean personal;
        public final List<Catalog.Entry> sources;
        private final List<Catalog.Entry> original, ordered;
        private final String searchName, searchGroup, tvgName, tvgId;
        // Snapshot-local only. A discarded background load must never migrate preferences.
        private final Set<String> aliases;
        private String previousPersonal;

        public boolean matchesId(String saved) {
            return id.equals(saved) || aliases.contains(saved)
                    || (previousPersonal!=null && previousPersonal.equals(saved));
        }

        public String guideName(GuideNow guide){
            return guide==null || (tvgName==null && tvgId==null)
                    ?name:guide.lookupName(name,tvgName,tvgId);
        }

        private Channel(String identity, List<Catalog.Entry> entries, boolean personal, Set<String> aliases) {
            this(identity, entries, personal, aliases, null);
        }

        private Channel(String identity, List<Catalog.Entry> entries, boolean personal, Set<String> aliases,
                        Catalog.Entry fileStation) {
            this.personal=personal;
            this.aliases=aliases==null?Collections.emptySet():Collections.unmodifiableSet(aliases);
            Catalog.Entry first = fileStation==null ? entries.get(0) : fileStation;
            name = first.name;
            group = first.group.isEmpty() ? "未分组" : first.group;
            // A length prefix keeps the original group/name boundary unambiguous.
            id = channelId(identity);
            Catalog.Entry owner=first;
            for(Catalog.Entry entry:entries)if(anchorOrder(entry)<anchorOrder(owner))owner=entry;
            managed=!personal && anchorOrder(owner)<4;
            // Unrelated regional catalogues can reuse an identical group and title.
            // Keep numbering independent of whichever source happens to rank first.
            String scope=fileStation!=null || imported(owner) ? "extra" :
                    personal ? "personal" : anchorOrder(owner)<2 ? "publisher" : owner.feed;
            numberKey=channelId(scope+":"+identity(owner));
            mergedPersonal=fileStation==null?null:channelId(personalIdentity(first));
            // Keep an existing slot across transitions between the file and a saved
            // subscription. Both identities include the exact group and title.
            alternateNumberKey=fileStation==null?null:channelId("personal:"+identity(first));
            // Consult original playlist order, never the continuously changing quality ranking.
            int requested=0;
            if(!managed)for(Catalog.Entry entry:entries){
                requested=Catalog.channelNumber(entry);
                if(requested!=0)break;
            }
            suggestedNumber=requested;
            String confirmed=managed?commonName(name):null;
            if(confirmed==null&&managed){
                confirmed=simulcast(owner);
                if(confirmed!=null)for(Catalog.Entry row:entries){
                    if(!confirmed.equals(simulcast(row))){confirmed=null;break;}
                }
            }
            station=confirmed;
            searchName = normalize(name);
            searchGroup = normalize(group);
            original = entries;
            // Collect once, before ranking. Trying or preferring another line must
            // never switch schedules. Conflicting sources fall back to the visible name.
            GuideHints hints=new GuideHints();
            for(Catalog.Entry entry:original){
                hints.add(entry.info);
                if(hints.conflict)break;
            }
            tvgName=hints.conflict?null:hints.name;
            tvgId=hints.conflict?null:hints.id;
            ordered = new ArrayList<>(entries);
            sources = Collections.unmodifiableList(ordered);
        }
    }

    private static String normalize(String text) {
        return SEPARATORS.matcher(text.toLowerCase(Locale.ROOT)).replaceAll("");
    }

    // Latency includes all hops. Prefer the shorter path only when confidence
    // and end-to-end latency tie, without penalizing an otherwise faster stream.
    static int httpScore(int rate,int ms,int hops){
        return (1+rate*60001+60000-Math.max(0,Math.min(ms,60000)))*4-Math.max(0,Math.min(3,hops));
    }

    // Node stores the latest HTTP measurement and cumulative counters per network.
    private static int priority(String stored, long now, String network, Catalog.Entry entry) {
        if (stored == null) return 0;
        try {
            JSONObject row = new JSONObject(stored);
            if (row.has("networkScope") && !sameMeasurement(row, network, entry)) return 0;
            long time = row.optLong("time");
            if (time > now || time <= now - WEEK) return 0;
            int status = row.optInt("status", -1);
            if (status != 0 && (status < 100 || status > 599)) return 0;
            boolean passed = status == 200 || status == 206;
            if (!Boolean.valueOf(passed).equals(row.opt("ok"))) return 0;
            if (!passed) return -1;

            int ms = row.optInt("responseMs", -1);
            if (ms < 0 || ms > 60000) return 0;
            int passes = row.optInt("passes", 1);
            int samples = row.optInt("samples", 1);
            if (passes < 1 || samples < passes) return 0;
            int rate = LineQuality.confidence(passes,samples,ms);
            return httpScore(rate,ms,row.optInt("redirects",0));
        } catch (JSONException ignored) {
            return 0;
        }
    }

    // Local scope only. No SSID or other persistent network identifier is needed.
    static String scope(Context c) { return scope(c,Node.viewNetwork(c)); }

    static String scope(Context c,Network network) {
        String link = network == null ? "offline" : Long.toString(network.getNetworkHandle());
        String key = Node.region(c) + ":" + Node.carrier(c) + ":link:" + link;
        return UUID.nameUUIDFromBytes(key.getBytes(StandardCharsets.UTF_8)).toString() + ".";
    }

    // One local value per network and URL digest: timestamp in the high bits,
    // first-frame latency + 1 in the low 16 bits. Zero denotes a failed tune.
    private static boolean valid(long value, long now) {
        long age = now - (value >>> 16);
        return age >= 0 && age < ((value & 0xffff) == 0 ? COOLDOWN : WEEK);
    }

    // Never reuse a private channel's first frame or imported HTTP samples as
    // evidence about a publisher entry, even when their URL digests coincide.
    static String sourceScope(Catalog.Entry item) {
        if (item.operator != null || "hn".equals(item.feed) || "cn".equals(item.feed)) return "";
        if (item.feed == null) return "personal.";
        return "extra".equals(item.feed) ? "extra." : "import.";
    }

    static boolean sameMeasurement(JSONObject row, String network, Catalog.Entry item) {
        return network.equals(row.opt("networkScope")) &&
                sourceScope(item).equals(row.has("sourceScope") ? row.opt("sourceScope") : "");
    }

    static SharedPreferences feedback(Context c) {
        return c.getSharedPreferences(FEEDBACK, Context.MODE_PRIVATE);
    }

    // -2 means no usable evidence. -1 is the same failure cooldown the ranker uses.
    static int feedbackMs(SharedPreferences feedback, String network, Catalog.Entry item, long now) {
        try {
            long value=feedback.getLong(network + sourceScope(item) + item.id, 0);
            int delay=(int)(value & 0xffff)-1;
            return delay<=60000 && valid(value,now) ? delay : -2;
        } catch (ClassCastException invalid) { return -2; }
    }

    private static synchronized void remember(Context c, Catalog.Entry item, int latency) {
        SharedPreferences p = feedback(c);
        String key = scope(c) + sourceScope(item) + item.id;
        long now = System.currentTimeMillis();
        SharedPreferences.Editor edit = p.edit();
        long oldest = Long.MAX_VALUE;
        String victim = null;
        int size = 0;
        for (Map.Entry<String, ?> entry : p.getAll().entrySet()) {
            if (key.equals(entry.getKey())) continue;
            Object data = entry.getValue();
            if (!(data instanceof Long) || !valid((Long)data, now)) {
                edit.remove(entry.getKey());
                continue;
            }
            size++;
            if ((Long)data < oldest) {
                oldest = (Long)data;
                victim = entry.getKey();
            }
        }
        if (size >= MAX_RESULTS && victim != null) edit.remove(victim);
        edit.putLong(key, (now << 16) | (latency + 1)).apply();
    }

    public static void played(Context c, Catalog.Entry item, int firstFrameMs) {
        if (firstFrameMs >= 0) remember(c, item, Math.min(firstFrameMs, 60000));
    }

    public static void failed(Context c, Catalog.Entry item) {
        remember(c, item, -1);
    }

    private static final class Ranking {
        private final SharedPreferences http;
        private final Map<String, ?> feedback;
        private final Map<String,Integer> nearby;
        private final String prefix, network;
        private final long now = System.currentTimeMillis();

        Ranking(Context c) {
            http = Node.prefs(c);
            feedback = c.getSharedPreferences(FEEDBACK, Context.MODE_PRIVATE).getAll();
            prefix = Node.resultKey(c, "");
            network = scope(c);
            nearby = NearbyQuality.scores(c);
        }

        long score(Catalog.Entry e) {
            long httpScore = priority(http.getString(prefix + e.id, null), now, network, e);
            Object stored = feedback.get(network + sourceScope(e) + e.id);
            if (!(stored instanceof Long)) return httpScore;
            long value = (Long)stored;
            if (!valid(value, now)) return httpScore;
            int frame = (int)(value & 0xffff) - 1;
            if (frame < 0) return -1_000_000_000L + httpScore;
            // Recent rendering beats HTTP alone. Prefer today's successful tunes,
            // then 100ms startup bands, then the HTTP pass rate and response time.
            long tier = now - (value >>> 16) < DAY ? 2 : 1;
            return tier * 40_000_000_000L - (frame / 100) * 40_000_000L + httpScore;
        }

        long priorityOf(Catalog.Entry entry){
            return score(entry)*256L + NearbyQuality.bonus(nearby,entry);
        }

        Channel sort(Channel channel) {
            if (channel.original.size() < 2) return channel;
            Map<String, Long> scores = new HashMap<>();
            // The full regional adjustment is smaller than one unit of local evidence.
            for (Catalog.Entry e : channel.original)
                scores.put(e.id, priorityOf(e));
            channel.ordered.clear();
            channel.ordered.addAll(channel.original);
            Collections.sort(channel.ordered,(a, b) -> Catalog.compare(a,scores.get(a.id),b,scores.get(b.id)));
            return channel;
        }
    }

    // A refresh may have prepended high quality local lines to the playing
    // national stream. Re-evaluate candidates by ID, without moving the menu.
    static int bestRemaining(Context c,Channel channel,Set<String> attempted){
        Ranking ranking=new Ranking(c);
        int chosen=-1;
        long best=Long.MIN_VALUE;
        for(int i=0;i<channel.sources.size();i++){
            Catalog.Entry entry=channel.sources.get(i);
            if(attempted.contains(entry.id))continue;
            long score=ranking.priorityOf(entry);
            if(chosen<0||Catalog.compare(entry,score,channel.sources.get(chosen),best)<0){
                best=score;chosen=i;
            }
        }
        return chosen;
    }

    // Re-rank only when selecting a channel, never while cycling its alternatives.
    public static Channel ranked(Context c, Channel channel) {
        return new Ranking(c).sort(channel);
    }

    // Android 8.1 uses ICU 58.2, which rejects the JDK's IsHan alias when
    // constructing a Pattern. Avoid a startup failure in the class initializer.
    private static final Pattern COMMON=Pattern.compile("cctv(?:[1-9]|1[0-7])(?:[+])?");
    private static final Pattern QUALITY=Pattern.compile("(?:高清|标清|fhd|hd|sd)$");
    private static final Pattern VARIANT=Pattern.compile("(.+?)(?:4k|8k|2160p|\\((?:4k|8k|2160p)\\))");
    private static final Map<String,String> STATIONS=knownStations();

    private static Map<String,String> knownStations(){
        Map<String,String> labels=new HashMap<>();
        String[] cctv={"","综合","财经","综艺","中文国际","体育","电影","国防军事","电视剧",
                "纪录","科教","戏曲","社会与法","新闻","少儿","音乐","奥林匹克","农业农村"};
        for(int i=1;i<cctv.length;i++)labels.put("cctv"+i+cctv[i],"cctv"+i);
        labels.put("cctv5+体育赛事","cctv5+");
        for(int i=1;i<Lists.names.length;i++){
            String name=Lists.names[i]+"卫视";
            labels.put(name,name);
        }
        for(String name:new String[]{"东方卫视","东南卫视","深圳卫视","厦门卫视","三沙卫视","康巴卫视",
                "兵团卫视","大湾区卫视","cctv4k","cctv8k"})labels.put(name,name);
        return labels;
    }

    static String commonName(String name) {
        String label=normalize(Normalizer.normalize(name,Normalizer.Form.NFKC)).replace("plus","+");
        label=QUALITY.matcher(label).replaceFirst("");
        String known=STATIONS.get(label);
        if(known!=null)return known;
        return COMMON.matcher(label).matches()?label:null;
    }

    // A 4K suffix or an EPG key alone cannot establish simultaneity. Only a
    // reviewed variant declared by our primary catalogue can join the base feed.
    private static String simulcast(Catalog.Entry e){
        if(anchorOrder(e)>=2)return null;
        String label=normalize(Normalizer.normalize(e.name,Normalizer.Form.NFKC));
        Matcher variant=VARIANT.matcher(label);
        if(!variant.matches())return null;
        // Standalone CCTV-4K / CCTV-8K reduce to "CCTV", which is not a station.
        String base=commonName(variant.group(1));
        if(base==null)return null;
        GuideHints metadata=new GuideHints();
        metadata.add(e.info);
        if(metadata.conflict || metadata.simulcast==null || metadata.simulcast.isEmpty())return null;
        return base.equals(commonName(metadata.simulcast))?base:null;
    }

    private static String identity(String group,String name) {
        return group.length() + ":" + group + name;
    }
    private static String identity(Catalog.Entry e) {
        return identity(e.group,e.name);
    }
    private static String personalIdentity(Catalog.Entry e) {
        return PersonalFeeds.GROUP.equals(e.group) || e.group.isEmpty()
                ? "personal:"+e.name : "personal-group:"+identity(e);
    }
    private static String channelId(String identity) {
        return UUID.nameUUIDFromBytes(identity.getBytes(StandardCharsets.UTF_8)).toString();
    }

    // Preserve the existing public channel's label, group and ID, regardless of
    // which URL currently ranks first. User imports are not alias authorities.
    private static boolean imported(Catalog.Entry e) {
        // The older manual picker stored a user file under local-<region>-<carrier>.
        // Only downloaded operator lists have an operator identity.
        return e.operator==null && ("extra".equals(e.feed) || (e.feed!=null && e.feed.startsWith("local-")));
    }

    private static int anchorOrder(Catalog.Entry e){
        if("hn".equals(e.feed))return 0;
        if("cn".equals(e.feed))return 1;
        if(e.operator!=null)return "migu".equals(e.operator)?3:2;
        return 4;
    }
    private static void anchor(Map<String,Catalog.Entry> index,String key,Catalog.Entry candidate){
        Catalog.Entry old=index.get(key);
        if(old==null||anchorOrder(candidate)<anchorOrder(old))index.put(key,candidate);
    }

    private static boolean sameCatalogue(Catalog.Entry a,Catalog.Entry b){
        // hn and cn share a publisher and a channel template. Exact group + name
        // was always one channel even for non-network titles such as cartoons.
        return a.feed.equals(b.feed) || (anchorOrder(a)<2 && anchorOrder(b)<2);
    }
    public static List<Channel> load(Context c) {
        List<Catalog.Entry> entries = Lists.forPlayback(c);
        Ranking ranking = new Ranking(c);
        Map<String,Catalog.Entry> stations=new HashMap<>(), owners=new HashMap<>();
        Map<String,String> names=new HashMap<>(), labelsByFeed=new HashMap<>();
        Map<String,String> simulcasts=new HashMap<>();
        Set<String> ambiguous=new HashSet<>(), multipleGroups=new HashSet<>();
        for(Catalog.Entry e:entries){
            String raw=identity(e);
            Catalog.Entry owner=owners.get(raw);
            if(owner!=null&&!sameCatalogue(owner,e))ambiguous.add(raw);
            anchor(owners,raw,e);
            if(anchorOrder(e)==4)continue;
            String verified=simulcast(e);
            if(verified!=null){simulcasts.put(e.id,verified);continue;}
            if(!names.containsKey(e.name))names.put(e.name,commonName(e.name));
            String common=names.get(e.name);
            if(common==null)continue;
            String previous=labelsByFeed.put(e.feed+":"+common,raw);
            if(previous!=null&&!previous.equals(raw))multipleGroups.add(common);
            anchor(stations,common,e);
        }
        Map<String,Set<String>> aliases=new HashMap<>();
        Map<String,List<Catalog.Entry>> grouped=new LinkedHashMap<>();
        Map<String,List<Catalog.Entry>> supplements=new HashMap<>();
        for(Catalog.Entry e:entries){
            String verified=simulcasts.get(e.id);
            String common=verified!=null?verified:anchorOrder(e)==4?null:names.get(e.name);
            Catalog.Entry target=common==null||multipleGroups.contains(common)?null:stations.get(common);
            // Keep repeated labels in different groups of a single list intact.
            if(target==null || (verified==null?target.feed.equals(e.feed):anchorOrder(target)>=2))target=e;
            String key=identity(target);
            // Generic local titles can be identical in unrelated lists. Never mix
            // them with another provider or an independently imported playlist.
            // A regional "News" channel must not inherit another city's favourites
            // merely because the two feeds were never visible at the same time.
            if((target.operator!=null && common==null) || !sameCatalogue(owners.get(key),target))
                key="feed:"+target.feed+":"+key;
            boolean supplement=false;
            if(target!=e){
                String raw=identity(e);
                if(!raw.equals(key)){
                    String previous=channelId(raw);
                    // A viewer may have hidden just the supplemental version.
                    // Omit its URLs, not the separate national station it would join.
                    if(HiddenChannels.contains(c,previous))continue;
                    if(!ambiguous.contains(raw) && !ambiguous.contains(key)){
                        Set<String> ids=aliases.get(key);
                        if(ids==null){ids=new HashSet<>();aliases.put(key,ids);}
                        ids.add(previous);
                    }
                }
                supplement="migu".equals(e.operator);
                e=e.withLabel(target);
            }
            // Migu may load ahead of the national list. Do not let a supplement
            // reorder existing channel numbers when it only supplies a new URL.
            Map<String,List<Catalog.Entry>> bucket=supplement?supplements:grouped;
            List<Catalog.Entry> lines=bucket.get(key);
            if(lines==null){lines=new ArrayList<>();bucket.put(key,lines);}
            lines.add(e);
        }
        // Imported rows can supplement the user's standalone M3U, never a
        // managed channel. The primary order decides link priority on ties.
        Map<String,List<Catalog.Entry>> mine=new LinkedHashMap<>();
        for(Catalog.Entry e:PersonalFeeds.playback(c)){
            String key=identity(e);
            List<Catalog.Entry> group=mine.get(key);
            if(group==null){group=new ArrayList<>();mine.put(key,group);}
            group.add(e);
        }
        // The file and publisher views are mutually exclusive. They must still
        // have separate IDs when an app offers both. Standalone installations
        // keep the original file ID across upgrades.
        String filePrefix=AppConfig.subscriptions(c)||AppConfig.hasList(c,"cn")||AppConfig.hasList(c,"hn")
                ? "feed:extra:" : "";
        boolean fileProfile=!mine.isEmpty() && PersonalLineup.hasImport(c);
        boolean subscriptionFirst=fileProfile && PersonalLineup.preferSubscription(c);
        Set<String> previousPairs=mine.isEmpty()?Collections.emptySet():StationNumbers.paired(c);
        Set<String> joinedFiles=new HashSet<>();
        List<Channel> published=new ArrayList<>(grouped.size());
        Map<String,Channel> personalRows=new LinkedHashMap<>();
        for(Map.Entry<String,List<Catalog.Entry>> row:mine.entrySet()){
            List<Catalog.Entry> own=row.getValue(), file=grouped.get(row.getKey());
            String personalKey=personalIdentity(own.get(0));
            String previous=channelId(personalKey);
            if(file!=null && "extra".equals(file.get(0).feed)){
                joinedFiles.add(row.getKey());
                LinkedHashMap<String,Catalog.Entry> lines=new LinkedHashMap<>();
                for(Catalog.Entry e:subscriptionFirst?own:file) lines.put(e.id,e);
                for(Catalog.Entry e:subscriptionFirst?file:own) if(!lines.containsKey(e.id))lines.put(e.id,e);
                Channel merged=new Channel(filePrefix+row.getKey(),new ArrayList<>(lines.values()),true,
                        Collections.singleton(previous),file.get(0));
                personalRows.put(row.getKey(),ranking.sort(merged));
            }else if(previousPairs.contains(previous) && (file==null || !filePrefix.isEmpty())){
                // The file can lose a line or become inactive on a profile switch.
                // Keep the user's paired identity, without crossing into a managed row.
                personalRows.put(row.getKey(),ranking.sort(new Channel(filePrefix+row.getKey(),own,true,
                        Collections.singleton(previous),own.get(0))));
            }else{
                personalRows.put(row.getKey(),ranking.sort(new Channel(personalKey,own,true,null)));
            }
        }
        for(Map.Entry<String,List<Catalog.Entry>> item:grouped.entrySet()){
            Channel merged=personalRows.get(item.getKey());
            if(merged!=null && joinedFiles.contains(item.getKey())){
                if(!subscriptionFirst)published.add(merged);
                continue;
            }
            List<Catalog.Entry> extra=supplements.get(item.getKey());
            if(extra!=null)item.getValue().addAll(extra);
            Catalog.Entry first=item.getValue().get(0);
            String key=imported(first) && !filePrefix.isEmpty() ? filePrefix+identity(first) : item.getKey();
            published.add(ranking.sort(new Channel(key,item.getValue(),false,aliases.get(item.getKey()))));
        }
        List<Channel> channels=new ArrayList<>(grouped.size()+mine.size());
        if(!subscriptionFirst)channels.addAll(published);
        for(Map.Entry<String,Channel> item:personalRows.entrySet()){
            if(subscriptionFirst || !joinedFiles.contains(item.getKey()))
                channels.add(item.getValue());
        }
        if(subscriptionFirst)channels.addAll(published);
        return channels;
    }

    static String legacyPersonalNumber(String name) {
        return channelId("personal:"+identity(PersonalFeeds.GROUP,name));
    }

    static String legacyPersonalId(String name) {
        return channelId("personal:"+name);
    }

    /** Move preference ownership only when accepting a unique upgrade from the old ungrouped list. */
    static void adoptPersonal(Context c,Channel channel,String old) {
        channel.previousPersonal=old;
        SharedPreferences favorites=favorites(c);
        if(favorite(c,old))
            favorites.edit().putBoolean(channel.id,true).remove(old).apply();
        if(HiddenChannels.contains(c,old)){
            HiddenChannels.hide(c,channel);
            HiddenChannels.restore(c,old);
        }
        SharedPreferences settings=Node.prefs(c);
        for(String key:new String[]{"lastStation","previousStation"}){
            if(old.equals(settings.getString(key,"")))settings.edit().putString(key,channel.id).apply();
        }
    }

    private static SharedPreferences favorites(Context c) {
        return c.getSharedPreferences(FAVORITES, Context.MODE_PRIVATE);
    }

    public static boolean favorite(Context c, String id) {
        return favorites(c).getBoolean(id, false);
    }

    private static boolean favorite(SharedPreferences saved, Channel channel) {
        if (saved.getBoolean(channel.id, false)) return true;
        for (String alias : channel.aliases) if (saved.getBoolean(alias, false)) return true;
        return false;
    }

    public static boolean favorite(Context c, Channel channel) {
        return channel != null && favorite(favorites(c), channel);
    }

    /** Only a viewer action may change the favourite of an unambiguous folded station. */
    public static synchronized void toggleFavorite(Context c, Channel channel) {
        if (channel == null) return;
        SharedPreferences saved = favorites(c);
        SharedPreferences.Editor edit = saved.edit();
        boolean remove = favorite(saved, channel);
        if (remove) edit.remove(channel.id); else edit.putBoolean(channel.id, true);
        for (String alias : channel.aliases) {
            if (remove) edit.remove(alias); else edit.putBoolean(alias, true);
        }
        edit.apply();
    }

    public static synchronized void toggleFavorite(Context c, String id) {
        SharedPreferences prefs = favorites(c);
        if (prefs.getBoolean(id, false)) prefs.edit().remove(id).apply();
        else prefs.edit().putBoolean(id, true).apply();
    }

    public static List<Channel> filter(Context c, List<Channel> all, String group,
                                       String query, boolean favoritesOnly) {
        String term = query == null ? "" : normalize(query);
        SharedPreferences saved = favoritesOnly ? favorites(c) : null;
        List<Channel> result = new ArrayList<>();
        for (Channel channel : all) {
            if (group != null && !group.isEmpty() && !channel.group.equals(group)) continue;
            if (saved != null && !favorite(saved, channel)) continue;
            if (!term.isEmpty() && !channel.searchName.contains(term)
                    && !channel.searchGroup.contains(term)) continue;
            result.add(channel);
        }
        return result;
    }
}
