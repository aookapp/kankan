package com.dayucg.kankan;

import android.content.Context;
import android.util.AtomicFile;
import android.util.Xml;
import org.xmlpull.v1.XmlPullParser;
import org.xmlpull.v1.XmlPullParserException;
import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.text.Normalizer;
import java.time.DateTimeException;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;
import java.util.regex.Pattern;
import java.util.zip.GZIPInputStream;

/** XMLTV schedules in memory. Only the validated gzip file is persisted. */
public final class GuideNow {
    private static final String[] FEEDS = {
        "https://github.com/mytv-android/myEPG/raw/refs/heads/master/output/epg.gz",
        "https://gitee.com/mytv-android/myepg/raw/master/output/epg.gz"
    };
    private static final int MAX_FILE = 8 * 1024 * 1024;
    private static final int MAX_XML = 64 * 1024 * 1024;
    private static final long DAY = 86400000L;
    private static final Pattern SEPARATORS = Pattern.compile("[\\s_-]+");
    private static final Pattern QUALITY = Pattern.compile("(?:高清|标清|超清|FHD|HD|SD)$");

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
    }

    // Different broadcasters can supply the same display name. Do not merge their
    // individual time slots or use prefix matching (CCTV1 is not CCTV10).
    private final Map<String, List<Station>> byName = new HashMap<>();

    private static String key(String value) {
        String name = Normalizer.normalize(value, Normalizer.Form.NFKC).toUpperCase(Locale.ROOT);
        name = SEPARATORS.matcher(name).replaceAll("");
        name = QUALITY.matcher(name).replaceFirst("");
        return name.startsWith("CCTV") ? name.replace("PLUS", "+") : name;
    }

    private void alias(String text, Station station) throws IOException {
        String name = key(text);
        if (name.isEmpty()) return;
        if (byName.size() >= 24000) throw new IOException("Too many XMLTV aliases");
        List<Station> options = byName.computeIfAbsent(name, k -> new ArrayList<>());
        if (!options.contains(station)) options.add(station);
    }

    public static final class Slot {
        public final long start,end;
        public final String title;
        Slot(long start,Show show){this.start=start;end=show.end;title=show.title;}
    }

    List<Slot> programmes(String channel) {
        List<Slot> rows=new ArrayList<>();
        List<Station> options=byName.get(key(channel));
        if(options==null || options.isEmpty()) return rows;
        long now=System.currentTimeMillis();
        Station chosen=options.get(0);
        for(Station candidate:options){
            Map.Entry<Long,Show> item=candidate.schedule.floorEntry(now);
            if(item!=null&&item.getValue().end>now){chosen=candidate;break;}
        }
        for(Map.Entry<Long,Show> item:chosen.schedule.entrySet()) {
            if(item.getValue().end>now-3600000L) rows.add(new Slot(item.getKey(),item.getValue()));
        }
        return rows;
    }
    public String now(String name) { return at(name, System.currentTimeMillis(), false); }
    public String next(String name) { return at(name, System.currentTimeMillis(), true); }

    String at(String name, long time, boolean upcoming) {
        if (name == null) return "";
        List<Station> options = byName.get(key(name));
        if (options == null) return "";
        Map.Entry<Long, Show> earliest = null;
        for (Station station : options) {
            Map.Entry<Long, Show> current = station.schedule.floorEntry(time);
            if (current != null && current.getValue().end > time) {
                if (!upcoming) return current.getValue().title;
                Map.Entry<Long, Show> following = station.schedule.higherEntry(time);
                return following == null ? "" : following.getValue().title;
            }
            if (upcoming) {
                Map.Entry<Long, Show> future = station.schedule.higherEntry(time);
                if (future != null && (earliest == null || future.getKey() < earliest.getKey())) earliest = future;
            }
        }
        return earliest == null ? "" : earliest.getValue().title;
    }

    private static AtomicFile cache(Context c) {
        return new AtomicFile(new File(c.getFilesDir(), "guide.xml.gz"));
    }

    public static boolean cached(Context c) {
        long length = cache(c).getBaseFile().length();
        return length > 0 && length <= MAX_FILE;
    }

    public static synchronized GuideNow load(Context c) {
        AtomicFile file = cache(c);
        if (cached(c)) {
            try { return parse(file.readFully(), System.currentTimeMillis()); }
            catch (IOException ignored) { }
        }
        return new GuideNow();
    }

    public static GuideNow refresh(Context c) throws IOException {
        IOException failure = new IOException("节目单暂时不可用");
        for (String source : FEEDS) {
            byte[] data;
            try {
                data = PublicFeeds.get(c, source, MAX_FILE);
                return install(c, data, System.currentTimeMillis());
            } catch (IOException e) {
                failure.addSuppressed(e);
            }
        }
        throw failure;
    }

    static GuideNow install(Context c, byte[] data, long time) throws IOException {
        GuideNow guide = parse(data, time);
        synchronized (GuideNow.class) {
            AtomicFile file = cache(c);
            FileOutputStream out = file.startWrite();
            try {
                out.write(data);
                file.finishWrite(out);
            } catch (IOException e) {
                file.failWrite(out);
                throw e;
            }
        }
        return guide;
    }

    private static final class BoundedInput extends FilterInputStream {
        private int remaining = MAX_XML;
        BoundedInput(InputStream source) { super(source); }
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
        if (data == null || data.length == 0 || data.length > MAX_FILE) throw new IOException("Invalid gzip size");
        try (InputStream stream = new BoundedInput(new GZIPInputStream(new ByteArrayInputStream(data)))) {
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
        Map<String, Station> stations = new HashMap<>();
        Station channel = null;
        String programmeId = null;
        StringBuilder text = null;
        long start = 0, end = 0;
        int retained = 0;
        boolean root = false, complete = false;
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
                        channel = stations.computeIfAbsent(id, k -> new Station());
                        alias(id, channel);
                    } else if ("programme".equals(tag)) {
                        end = timestamp(xml.getAttributeValue(null, "stop"));
                        if (end <= time) continue;
                        start = timestamp(xml.getAttributeValue(null, "start"));
                        if (start <= 0 || start >= end || start > time + 2 * DAY) continue;
                        programmeId = xml.getAttributeValue(null, "channel");
                        if (programmeId != null && programmeId.length() > 256) programmeId = null;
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
                if (channel != null) alias(label, channel);
                else if (programmeId != null) {
                    if (++retained > 80000 || stations.size() >= 4096) throw new IOException("XMLTV limit");
                    Station station = stations.get(programmeId);
                    if (station == null) {
                        station = new Station();
                        stations.put(programmeId, station);
                        alias(programmeId, station);
                    }
                    station.schedule.putIfAbsent(start, new Show(end, label));
                    programmeId = null;
                }
            } else if (text != null && (event == XmlPullParser.TEXT || event == XmlPullParser.CDSECT
                    || event == XmlPullParser.ENTITY_REF)) {
                if (xml.getText() == null) throw new IOException("Unresolved entity");
                if (text.length() < 256) text.append(xml.getText(), 0, Math.min(xml.getText().length(), 256 - text.length()));
            }
        }
        if (!root || !complete || retained == 0 || byName.isEmpty()) throw new IOException("No current or upcoming programmes");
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

    // XMLTV uses local civil time followed by an offset. The two configured
    // Chinese feeds use Beijing time for any timestamps with no explicit offset.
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
            long day = LocalDate.of(number(value, 0, 4), number(value, 4, 6), number(value, 6, 8)).toEpochDay();
            return day * DAY + ((hours * 60L + minutes - offset) * 60 + seconds) * 1000;
        } catch (DateTimeException invalid) {
            return -1;
        }
    }
}
