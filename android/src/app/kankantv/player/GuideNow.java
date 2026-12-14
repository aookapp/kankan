package app.kankantv.player;

import android.content.Context;
import android.net.Network;
import android.util.AtomicFile;
import java.io.ByteArrayOutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import android.util.Xml;
import org.xmlpull.v1.XmlPullParser;
import org.xmlpull.v1.XmlPullParserException;
import java.io.BufferedInputStream;
import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.text.Normalizer;
import java.util.GregorianCalendar;
import java.util.TimeZone;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.GZIPInputStream;

/** XMLTV schedules in memory. Only the validated XMLTV feed is persisted. */
public final class GuideNow {
    private static final int MAX_FILE = 8 * 1024 * 1024;
    private static final int MAX_XML = 64 * 1024 * 1024;
    private static final long DAY = 86400000L;
    private static final long BEIJING = 8L * 3600000;
    private static long midnight(long time){return (time+BEIJING)/DAY*DAY-BEIJING;}
    // load() runs off the UI thread. Let due() reuse its verdict without
    // parsing XML again or deleting the user's last cached file.
    private static volatile File rejectedCache;
    private static final Pattern SEPARATORS = Pattern.compile("[\\s_—-]+");
    private static final Pattern QUALITY = Pattern.compile(
            "[\\[(【]?(超高清|高清|标清|標清|超清|FULLHD|FHD|UHD|HD|SD|1080[IP]|720[IP]|4K|8K|2160P|4320P)[\\])】]?$");
    private static final Set<String> SATELLITE=new HashSet<>();
    static {
        for(int i=1;i<Lists.names.length;i++)SATELLITE.add(Lists.names[i]+"卫视");
        SATELLITE.add("东方卫视");
        SATELLITE.add("东南卫视");
        SATELLITE.add("深圳卫视");
    }

    private static final class Show {
        final long end;
        final String title;
        Show(long end, String title) {
            this.end = end;
            this.title = title;
        }
    }

    private static final class Station {
        final TreeMap<Long, Show> schedule = new TreeMap<>();
        String display;
        Map.Entry<Long,Show> current(long time){
            Map.Entry<Long,Show> slot=schedule.floorEntry(time);
            return slot!=null && slot.getValue().end>time?slot:null;
        }
    }

    // Different broadcasters can supply the same display name. Do not merge their
    // individual time slots or use prefix matching (CCTV1 is not CCTV10).
    private final Map<String, List<Station>> byName = new HashMap<>();
    private final Map<String,Station> byId=new HashMap<>();

    private static String key(String value) {
        if(value==null || value.isEmpty())return "";
        String name = Normalizer.normalize(value, Normalizer.Form.NFKC).toUpperCase(Locale.ROOT);
        name = SEPARATORS.matcher(name).replaceAll("").replace("衛視","卫视");
        // Preserve UHD as part of the primary identity. In particular CCTV4K
        // and CCTV16-4K must never fall through to CCTV4 and CCTV16.
        String variant="";
        Matcher suffix=QUALITY.matcher(name);
        while(suffix.find()){
            String token=suffix.group(1);
            if(token.equals("4K")||token.equals("8K")||token.equals("UHD")
                    ||token.equals("2160P")||token.equals("4320P")){
                if(!variant.isEmpty())break;
                variant=token;
            }
            name=name.substring(0,suffix.start());
            suffix.reset(name);
        }
        name+=variant;
        if(!name.startsWith("CCTV"))return name;
        name=name.replace("PLUS","+");
        // Recognize the same full labels as the channel list (e.g. CCTV1综合).
        // A different number, plus channel or UHD edition remains distinct.
        String common=ChannelGuide.commonName(name);
        return common==null?name:common.toUpperCase(Locale.ROOT);
    }

    private static String ordinarySatellite(String name){
        int end=name.indexOf("卫视");
        if(end<1)return null;
        String marker=name.substring(end+2);
        if(!"4K".equals(marker) && !"8K".equals(marker) && !"UHD".equals(marker)
                && !"2160P".equals(marker) && !"4320P".equals(marker))return null;
        String base=name.substring(0,end+2);
        return SATELLITE.contains(base)?base:null;
    }

    private void alias(String text, Station station) throws IOException {
        String name = key(text);
        if (name.isEmpty()) return;
        if (byName.size() >= 24000) throw new IOException("Too many XMLTV aliases");
        List<Station> options = byName.get(name);
        if (options == null) {
            options = new ArrayList<>();
            byName.put(name, options);
        }
        if (!options.contains(station)) options.add(station);
    }

    public static final class Slot {
        public final long start,end;
        public final String title;
        Slot(long start,Show show){this.start=start;end=show.end;title=show.title;}
    }

    // Pick one broadcaster for the current, next and list views. Empty/stale
    // entries cannot mask a namesake with a usable guide.
    private Station best(String name,long time){
        List<Station> candidates=byName.get(name);
        if(candidates==null)return null;
        Station future=null;
        long earliest=Long.MAX_VALUE;
        for(Station candidate:candidates){
            if(candidate.current(time)!=null)return candidate;
            Long next=candidate.schedule.higherKey(time);
            if(next!=null && next<earliest){earliest=next;future=candidate;}
        }
        return future;
    }

    private Station station(String value,long time){
        String name=key(value);
        Station direct=best(name,time);
        if(direct!=null && direct.current(time)!=null)return direct;
        String base=ordinarySatellite(name);
        if(base==null)return direct;
        Station ordinary=best(base,time);
        if(direct==null || (ordinary!=null && ordinary.current(time)!=null))return ordinary;
        return direct;
    }

    public boolean usesStandardSchedule(String channel,long time){
        String name=key(channel);
        String ordinary=ordinarySatellite(name);
        if(ordinary==null)return false;
        Station chosen=station(channel,time);
        return chosen!=null && chosen!=best(name,time) && chosen==best(ordinary,time);
    }

    private static boolean identified(String name){
        return name.startsWith("CCTV") || name.contains("卫视");
    }

    String lookupName(String displayName,String tvgName,String tvgId){
        long time=System.currentTimeMillis();
        // A named station with a future slot is safer than a conflicting live
        // metadata entry. A missing CCTV or satellite edition must stay missing.
        if(station(displayName,time)!=null || identified(key(displayName)))return displayName;
        Station alias=station(tvgName,time);
        // Provider-local integer IDs often refer to another station. Use a raw
        // XMLTV id only as the last resort, never a normalized guess at an ID.
        Station exact=byId.get(tvgId);
        if(exact!=null){
            List<Station> matches=byName.get(key(tvgId));
            if(matches==null || matches.size()!=1 || station(tvgId,time)!=exact)exact=null;
        }
        if(alias!=null)return exact!=null && exact!=alias?displayName:tvgName;
        return exact!=null && !identified(key(tvgName))?tvgId:displayName;
    }

    List<Slot> programmes(String channel){return programmes(channel,System.currentTimeMillis());}
    private Station history(String name,long day){
        List<Station> options=byName.get(name);
        if(options!=null)for(Station station:options)
            if(station.schedule.ceilingKey(day)!=null)return station;
        return null;
    }

    List<Slot> programmes(String channel,long now) {
        List<Slot> rows=new ArrayList<>();
        long day=midnight(now);
        Station chosen=station(channel,now);
        if(chosen==null){
            // Keep today's completed slots in the list without making a stale
            // station compete with a live or upcoming one during lookup.
            String name=key(channel);
            chosen=history(name,day);
            if(chosen==null)chosen=history(ordinarySatellite(name),day);
            if(chosen==null)return rows;
        }
        for(Map.Entry<Long,Show> item:chosen.schedule.entrySet()) {
            if(item.getKey()>=day+2*DAY)break;
            if(item.getKey()>=day || item.getValue().end>now)rows.add(new Slot(item.getKey(),item.getValue()));
        }
        return rows;
    }
    public String now(String name) { return at(name, System.currentTimeMillis(), false); }
    public String next(String name) { return at(name, System.currentTimeMillis(), true); }

    String at(String name, long time, boolean upcoming) {
        Station chosen=station(name,time);
        if(chosen==null)return "";
        Map.Entry<Long,Show> slot=upcoming?chosen.schedule.higherEntry(time):chosen.current(time);
        return slot==null?"":slot.getValue().title;
    }

    private static AtomicFile cache(Context c) {
        return new AtomicFile(new File(c.getFilesDir(), "guide.xml.gz"));
    }

    public static boolean cached(Context c) {
        long length = cache(c).getBaseFile().length();
        return length > 0 && length <= MAX_FILE;
    }

    // Only matching station IDs with compatible display names may share slots.
    // Public aliases alone are never evidence that two schedules are identical.
    private static boolean sameStation(String id,Station a,Station b){
        if(a.display!=null && b.display!=null)return a.display.equals(b.display);
        // Some feeds omit <channel> and use the actual station name as the
        // programme ID. Never infer a shared broadcaster from a bare number.
        String name=key(id);
        return identified(name) && (a.display==null || name.equals(a.display))
                && (b.display==null || name.equals(b.display));
    }

    private static boolean overlaps(Station target,long start,long end){
        Map.Entry<Long,Show> before=target.schedule.floorEntry(start);
        if(before!=null && before.getValue().end>start)return true;
        Long following=target.schedule.ceilingKey(start);
        return following!=null && following<end;
    }

    // Operates only on fresh, unpublished parses. Reuse the stored shows and
    // station references rather than retaining two copies of matching slots.
    static GuideNow supplement(GuideNow primary,GuideNow extra,long now){
        if(primary==null)return extra==null?new GuideNow():extra;
        if(extra==null || primary==extra)return primary;
        Map<Station,Station> shared=new HashMap<>();
        for(Map.Entry<String,Station> entry:extra.byId.entrySet()){
            Station fallback=entry.getValue(),target=primary.byId.get(entry.getKey());
            if(target==null){
                primary.byId.put(entry.getKey(),fallback);
                continue;
            }
            if(!sameStation(entry.getKey(),target,fallback))continue;
            Map.Entry<Long,Show> live=fallback.current(now);
            // Where the publisher's future start cuts across a bundled live slot,
            // retain the two alternatives instead of suppressing the only live one.
            if(live!=null && target.current(now)==null &&
                    overlaps(target,live.getKey(),live.getValue().end))continue;
            for(Map.Entry<Long,Show> show:fallback.schedule.entrySet()){
                if(!overlaps(target,show.getKey(),show.getValue().end))
                    target.schedule.put(show.getKey(),show.getValue());
            }
            shared.put(fallback,target);
        }
        for(Map.Entry<String,List<Station>> alias:extra.byName.entrySet()){
            List<Station> options=primary.byName.get(alias.getKey());
            if(options==null){
                options=new ArrayList<>();
                primary.byName.put(alias.getKey(),options);
            }
            for(Station source:alias.getValue()){
                Station replacement=shared.get(source);
                Station candidate=replacement==null?source:replacement;
                if(!options.contains(candidate))options.add(candidate);
            }
        }
        return primary;
    }

    interface BundleSource { InputStream open() throws IOException; }
    private static BundleSource bundle(Context c){
        return AppConfig.bundledGuide(c)?()->c.getAssets().open("epg.xml"):null;
    }
    private static GuideNow withBundle(BundleSource bundle,GuideNow primary,long now){
        if(bundle!=null){
            // The asset may be several MB. Stream it once without an intermediate byte array.
            try(InputStream in=bundle.open()){
                return supplement(primary,parse(in,now),now);
            }catch(IOException ignored){ /* Keep the independently validated online guide. */ }
        }
        return primary==null?new GuideNow():primary;
    }

    public static GuideNow load(Context c){return load(c,bundle(c));}
    static synchronized GuideNow load(Context c,BundleSource bundle) {
        AtomicFile file = cache(c);
        long now=System.currentTimeMillis();
        GuideNow primary=null;
        if (cached(c)) {
            try {
                primary = parse(file.readFully(),now);
                rejectedCache = null;
            } catch (IOException ignored) {
                rejectedCache = file.getBaseFile();
            }
        }
        return withBundle(bundle,primary,now);
    }

    static boolean due(Context c){
        if (!AppConfig.onlineGuide(c)) return false;
        File file = cache(c).getBaseFile();
        long age = System.currentTimeMillis() - file.lastModified();
        return file.equals(rejectedCache) || !cached(c) || age < 0 || age >= 6L * 3600000;
    }

    private static byte[] readGuide(InputStream in) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buf = new byte[16384];
        for (int n; (n = in.read(buf)) != -1;) {
            if (Thread.currentThread().isInterrupted() || out.size() + n > MAX_FILE)
                throw new IOException("Guide interrupted or too large");
            out.write(buf, 0, n);
        }
        return out.toByteArray();
    }

    public static GuideNow refresh(Context c) throws IOException {
        if(!Terms.ready(c)||!AppConfig.onlineGuide(c))throw new IOException("No guide service");
        Network network = Node.viewNetwork(c);
        if (network == null) throw new IOException("No Wi-Fi or Ethernet");
        HttpURLConnection h = (HttpURLConnection) network.openConnection(new URL(AppConfig.asset(c,"epg.xml")));
        try {
            h.setConnectTimeout(7000);
            h.setReadTimeout(12000);
            h.setUseCaches(false);
            h.setInstanceFollowRedirects(false);
            h.setRequestProperty("User-Agent", Lists.clientName(c));
            if (h.getResponseCode() != 200 || h.getContentLength() > MAX_FILE)
                throw new IOException("Invalid guide response");
            try (InputStream in = h.getInputStream()) {
                byte[] data=readGuide(in);
                if (!network.equals(Node.viewNetwork(c))) throw new IOException("Network changed");
                return install(c, data, System.currentTimeMillis());
            }
        } finally { h.disconnect(); }
    }

    static GuideNow install(Context c, byte[] data, long time) throws IOException {
        return install(c,data,time,bundle(c));
    }

    static GuideNow install(Context c,byte[] data,long time,BundleSource bundle)throws IOException{
        GuideNow guide = parse(data, time);
        synchronized (GuideNow.class) {
            AtomicFile file = cache(c);
            if (android.os.Build.VERSION.SDK_INT >= 26) {
                // Do not clear a failed-load verdict when a replacement silently fails.
                Lists.replace(c, file.getBaseFile(), data);
            } else {
                FileOutputStream out = file.startWrite();
                try {
                    out.write(data);
                    file.finishWrite(out);
                } catch (IOException e) {
                    file.failWrite(out);
                    throw e;
                }
            }
            rejectedCache = null;
        }
        return withBundle(bundle,guide,time);
    }

    private static final class BoundedInput extends FilterInputStream {
        private int remaining;
        BoundedInput(InputStream source,int limit) { super(source);remaining=limit; }
        @Override public int read() throws IOException {
            int value = in.read();
            if (value >= 0 && --remaining < 0) throw new IOException("XMLTV size limit");
            return value;
        }
        @Override public int read(byte[] data, int start, int n) throws IOException {
            int count = in.read(data, start, Math.min(n, remaining + 1));
            if (count > 0 && (remaining -= count) < 0) throw new IOException("XMLTV size limit");
            return count;
        }
    }

    static GuideNow parse(byte[] data, long time) throws IOException {
        if (data == null || data.length == 0 || data.length > MAX_FILE) throw new IOException("Invalid guide size");
        return parse(new ByteArrayInputStream(data),time);
    }

    private static GuideNow parse(InputStream input,long time) throws IOException {
        BufferedInputStream raw=new BufferedInputStream(new BoundedInput(input,MAX_FILE));
        raw.mark(2);
        boolean gzip=raw.read()==0x1f && raw.read()==0x8b;
        raw.reset();
        try(BufferedInputStream stream=new BufferedInputStream(
                new BoundedInput(gzip?new GZIPInputStream(raw):raw,MAX_XML))){
            // Remove only our feed's fixed prologue. Never resolve a DTD or allow custom declarations.
            byte[] prefix=new byte[256];
            stream.mark(prefix.length);
            int read=0;
            while(read<prefix.length){
                int n=stream.read(prefix,read,prefix.length-read);
                if(n<=0)break;
                read+=n;
            }
            stream.reset();
            String head = new String(prefix, 0, read, StandardCharsets.US_ASCII);
            String marker = "<!DOCTYPE tv SYSTEM \"xmltv.dtd\">";
            int pos = head.indexOf(marker);
            if (pos >= 0 && head.substring(0, pos).trim().equals("<?xml version=\"1.0\" encoding=\"UTF-8\"?>"))
                if(stream.skip(pos+marker.length())!=pos+marker.length())throw new IOException("Invalid XMLTV header");
            XmlPullParser xml = Xml.newPullParser();
            xml.setFeature(XmlPullParser.FEATURE_PROCESS_DOCDECL, false);
            xml.setInput(stream, "UTF-8");
            GuideNow guide = new GuideNow();
            guide.read(xml, time);
            return guide;
        } catch (XmlPullParserException | RuntimeException e) {
            throw new IOException("Invalid XMLTV", e);
        }
    }

    private void read(XmlPullParser xml, long time) throws IOException, XmlPullParserException {
        Map<String, Station> stations = byId;
        Station channel = null;
        String programmeId = null;
        StringBuilder text = null;
        long start = 0, end = 0;
        int retained = 0;
        boolean root = false, complete = false, usable=false;
        long today=midnight(time),limit=today+2*DAY;
        for (int event = xml.nextToken(); event != XmlPullParser.END_DOCUMENT; event = xml.nextToken()) {
            int depth = xml.getDepth();
            if (depth > 24 || event == XmlPullParser.DOCDECL) throw new IOException("Unsupported XMLTV");
            if (event == XmlPullParser.START_TAG) {
                String tag = xml.getName();
                if (depth == 1) {
                    if (root || !"tv".equals(tag)) throw new IOException("Expected XMLTV");
                    root = true;
                } else if (depth == 2) {
                    channel = null;
                    programmeId = null;
                    if ("channel".equals(tag)) {
                        String id = xml.getAttributeValue(null, "id");
                        if (id == null || id.isEmpty() || id.length() > 256) continue;
                        if (stations.size() >= 4096) throw new IOException("Too many stations");
                        channel = stations.get(id);
                        if (channel == null) {
                            channel = new Station();
                            stations.put(id, channel);
                        }
                        alias(id, channel);
                    } else if ("programme".equals(tag)) {
                        end = timestamp(xml.getAttributeValue(null, "stop"));
                        start = timestamp(xml.getAttributeValue(null, "start"));
                        if (start <= 0 || start >= end || start >= limit || (start<today && end<=time)) continue;
                        programmeId = xml.getAttributeValue(null, "channel");
                        if (programmeId != null && (programmeId.isEmpty() || programmeId.length() > 256))
                            programmeId = null;
                    }
                } else if (depth == 3 && ((channel != null && "display-name".equals(tag))
                        || (programmeId != null && "title".equals(tag)))) {
                    text = new StringBuilder();
                }
            } else if (event == XmlPullParser.END_TAG && depth == 1) {
                complete = "tv".equals(xml.getName());
            } else if (event == XmlPullParser.END_TAG && depth == 3 && text != null) {
                String label = text.toString().trim();
                text = null;
                if (label.isEmpty()) continue;
                if (channel != null) {
                    alias(label,channel);
                    if(channel.display==null)channel.display=key(label);
                }
                else if (programmeId != null) {
                    if (++retained > 80000) throw new IOException("XMLTV limit");
                    Station station = stations.get(programmeId);
                    if (station == null) {
                        if(stations.size()>=4096)throw new IOException("Too many stations");
                        station = new Station();
                        stations.put(programmeId, station);
                        alias(programmeId, station);
                    }
                    if (!station.schedule.containsKey(start)) {
                        station.schedule.put(start,new Show(end,label));
                        if(end>time)usable=true;
                    }
                    programmeId = null;
                }
            } else if (text != null && (event == XmlPullParser.TEXT || event == XmlPullParser.CDSECT
                    || event == XmlPullParser.ENTITY_REF)) {
                if (xml.getText() == null) throw new IOException("Unresolved entity");
                if (text.length() < 256) text.append(xml.getText(), 0, Math.min(xml.getText().length(), 256 - text.length()));
            }
        }
        if (!root || !complete || !usable || byName.isEmpty()) throw new IOException("No current or upcoming programmes");
    }

    private static int number(String value, int from, int to) {
        int n = 0;
        for (int i = from; i < to; i++) {
            int digit = value.charAt(i) - '0';
            if (digit < 0 || digit > 9) return -1;
            n = n * 10 + digit;
        }
        return n;
    }

    // XMLTV uses local civil time followed by an offset. The feed uses Beijing time for any timestamps with no explicit offset.
    static long timestamp(String raw) {
        if (raw == null) return -1;
        String value = raw.trim();
        int length = value.length();
        if (length < 12 || length > 24) return -1;
        int hours = number(value, 8, 10), minutes = number(value, 10, 12);
        int pos = 12, seconds = 0;
        if (length >= 14 && Character.isDigit(value.charAt(12))) {
            seconds = number(value, 12, 14);
            pos = 14;
        }
        if (hours < 0 || hours > 23 || minutes < 0 || minutes > 59 || seconds < 0 || seconds > 59) return -1;
        while (pos < length && value.charAt(pos) == ' ') pos++;
        int offset = 480;
        if (pos < length) {
            char sign = value.charAt(pos);
            if (sign == 'Z' && pos + 1 == length) offset = 0;
            else if (sign == '+' || sign == '-') {
                int size = length - pos;
                if (size != 5 && !(size == 6 && value.charAt(pos + 3) == ':')) return -1;
                int h = number(value, pos + 1, pos + 3), m = number(value, length - 2, length);
                if (h < 0 || h > 18 || m < 0 || m > 59 || (h == 18 && m > 0)) return -1;
                offset = (h * 60 + m) * (sign == '-' ? -1 : 1);
            } else return -1;
        }
        try {
            GregorianCalendar date = new GregorianCalendar(TimeZone.getTimeZone("UTC"), Locale.ROOT);
            date.clear();
            date.setLenient(false);
            date.set(number(value, 0, 4), number(value, 4, 6)-1, number(value, 6, 8), hours, minutes, seconds);
            return date.getTimeInMillis() - offset * 60000L;
        } catch (IllegalArgumentException invalid) {
            return -1;
        }
    }
}
