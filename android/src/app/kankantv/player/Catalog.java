package app.kankantv.player;

import java.net.InetAddress;
import java.net.URI;
import java.net.UnknownHostException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/** Offline parser for the extended M3U emitted by Kankan. */
public final class Catalog {
    private Catalog() {}

    private static final Pattern DNS = Pattern.compile(
            "(?:[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?\\.)+[a-z][a-z0-9-]{0,61}[a-z0-9]");
    private static final Pattern IPV4 = Pattern.compile(
            "(?:0|[1-9][0-9]{0,2})(?:\\.(?:0|[1-9][0-9]{0,2})){3}");
    private static final Pattern IPV6 = Pattern.compile("[a-f0-9:.]+");

    /** Display/ranking provenance only. It never grants playback or network privileges. */
    public enum SourceClass {
        LOCAL("本地"), NATIONAL("全国"), MIGU("咪咕"), OTHER("其他");

        public final String label;
        SourceClass(String label) { this.label = label; }
    }

    public static final class Entry {
        public final String id, name, url, group, info;
        // Only the fixed carrier catalogue can attach a provider to an entry.
        final String operator;
        public final SourceClass sourceClass;
        // The owning list is independent of operator authorization and visible channel groups.
        final String feed;
        Entry withLabel(Entry alias) {
            return new Entry(alias.name,alias.group,url,id,info,operator,feed,sourceClass);
        }
        Entry fromList(String list, SourceClass source) {
            if (operator != null) return this;
            return new Entry(name,group,url,id,info,null,list,source);
        }
        private Entry(String name, String group, String url, String id, String info, String operator,
                      String feed, SourceClass sourceClass) {
            this.operator = operator;
            this.feed = feed;
            this.sourceClass = sourceClass;
            this.info = info;
            this.name = name;
            this.group = group;
            this.url = url;
            this.id = id;
        }
    }

    /** Check every DNS result on the actual Wi-Fi network before playback. */
    public static boolean isPublicAddress(InetAddress address) {
        if (address == null || address.isAnyLocalAddress() || address.isLoopbackAddress()
                || address.isLinkLocalAddress() || address.isSiteLocalAddress()
                || address.isMulticastAddress()) return false;
        byte[] raw = address.getAddress();
        int a = raw[0] & 255, b = raw[1] & 255, c = raw[2] & 255;
        if (raw.length == 4) {
            return a > 0 && a < 224 && !(a == 100 && b >= 64 && b <= 127)
                    && !(a == 192 && b == 0 && (c == 0 || c == 2))
                    && !(a == 192 && b == 88 && c == 99)
                    && !(a == 198 && (b == 18 || b == 19 || (b == 51 && c == 100)))
                    && !(a == 203 && b == 0 && c == 113);
        }
        // Accept native global unicast, excluding transition and documentation prefixes.
        int prefix = a * 256 + b, next = c * 256 + (raw[3] & 255);
        return raw.length == 16 && (prefix & 0xe000) == 0x2000
                && prefix != 0x2002 && prefix != 0x3ffe
                && !(prefix == 0x2001 && (next < 0x200 || next == 0xdb8))
                && !(prefix == 0x3fff && next < 0x1000);
    }

    private static String urlKey(String text) {
        if (text == null || text.length() > 8192) return null;
        try {
            URI uri = URI.create(text);
            String scheme = uri.getScheme();
            if (!"http".equalsIgnoreCase(scheme) && !"https".equalsIgnoreCase(scheme)) return null;
            if (uri.getHost() == null || uri.getRawUserInfo() != null
                    || uri.getRawAuthority().endsWith(":") || uri.getPort() == 0
                    || uri.getPort() > 65535 || uri.getRawFragment() != null) return null;
            String host = uri.getHost().toLowerCase(Locale.ROOT);
            if (host.startsWith("[") && host.endsWith("]")) host = host.substring(1, host.length()-1);
            if (host.indexOf(':') >= 0) {
                if (!IPV6.matcher(host).matches() || !isPublicAddress(InetAddress.getByName(host))) return null;
                host = "[" + host + "]";
            } else if (IPV4.matcher(host).matches()) {
                String[] parts = host.split("\\.");
                byte[] octets = new byte[4];
                for (int i = 0; i < 4; i++) {
                    int n = Integer.parseInt(parts[i]);
                    if (n > 255) return null;
                    octets[i] = (byte)n;
                }
                if (!isPublicAddress(InetAddress.getByAddress(octets))) return null;
            } else {
                if (host.length() > 253 || !DNS.matcher(host).matches()) return null;
                for (String suffix : new String[]{".local", ".localhost", ".internal", ".lan",
                        ".home", ".home.arpa", ".invalid", ".test", ".onion"}) {
                    if (host.endsWith(suffix)) return null;
                }
            }
            int port = uri.getPort();
            String protocol = scheme.toLowerCase(Locale.ROOT);
            String authority = host;
            if (port > 0 && port != (protocol.equals("http") ? 80 : 443)) authority += ":" + port;
            String path = uri.getRawPath();
            String query = uri.getRawQuery();
            return protocol + "://" + authority + (path.isEmpty() ? "/" : path)
                    + (query == null ? "" : "?" + query);
        } catch (IllegalArgumentException | UnknownHostException e) {
            return null;
        }
    }

    public static boolean isPublicUrl(String url) {
        return urlKey(url) != null;
    }

    private static String digest(MessageDigest sha, String key) {
        byte[] bytes = sha.digest(key.getBytes(StandardCharsets.UTF_8));
        StringBuilder s = new StringBuilder(64);
        for (byte value : bytes) {
            s.append(Character.forDigit((value >>> 4) & 15, 16));
            s.append(Character.forDigit(value & 15, 16));
        }
        return s.toString();
    }

    public static List<Entry> parse(String m3u) {
        return parse(m3u, null, null);
    }

    // Never interpret a comma or an attribute-looking substring inside a value.
    private static int afterQuote(String text, int pos, int end) {
        char quote = text.charAt(pos++);
        while (pos < end) {
            char ch = text.charAt(pos++);
            if (ch == quote) return pos;
            if (ch == '\\' && pos < end) pos++;
        }
        return -1;
    }

    static int titleSeparator(String info) {
        for (int i = 8; i < info.length(); ++i) {
            char ch = info.charAt(i);
            if (ch == ',') return i;
            if (ch == '"' || ch == '\'') {
                int next = afterQuote(info, i, info.length());
                if (next < 0) return -1;
                i = next - 1;
            }
        }
        return -1;
    }

    private static int spaces(String value, int pos, int end) {
        while (pos < end && Character.isWhitespace(value.charAt(pos))) pos++;
        return pos;
    }

    // Read complete fields from left to right. A regex search would also match
    // bogus metadata embedded in logo URLs, notes, or quoted channel names.
    private static String field(String info, int end, String wanted) {
        String found = null;
        int pos = spaces(info, 8, end);
        while (pos < end && !Character.isWhitespace(info.charAt(pos))) {
            if (info.charAt(pos) == '=' || info.charAt(pos) == '"' || info.charAt(pos) == '\'') return "";
            pos++; // duration
        }
        while ((pos = spaces(info, pos, end)) < end) {
            int start = pos;
            while (pos < end) {
                char ch = info.charAt(pos);
                if (!(Character.isLetterOrDigit(ch) || "-_.:".indexOf(ch) >= 0)) break;
                pos++;
            }
            if (start == pos) return "";
            boolean match = wanted.length() == pos - start && info.regionMatches(true, start, wanted, 0, wanted.length());
            pos = spaces(info, pos, end);
            if (pos == end || info.charAt(pos++) != '=') return "";
            pos = spaces(info, pos, end);
            if (pos == end) return "";
            int first = pos, last;
            char quote = info.charAt(pos);
            if (quote == '"' || quote == '\'') {
                pos = afterQuote(info, pos, end);
                if (pos < 0 || (pos < end && !Character.isWhitespace(info.charAt(pos)))) return "";
                first++;
                last = pos - 1;
            } else {
                while (pos < end && !Character.isWhitespace(info.charAt(pos))) {
                    char ch = info.charAt(pos++);
                    if (ch == '"' || ch == '\'') return "";
                }
                last = pos;
            }
            if (match) {
                String value = info.substring(first, last).trim();
                if (found != null && !found.equals(value)) return "";
                found = value;
            }
        }
        return found == null ? "" : found;
    }

    /** Only an explicit, unambiguous, one-to-four digit M3U channel number counts. */
    public static int channelNumber(Entry entry) {
        if (entry == null || entry.info == null) return 0;
        String value = field(entry.info, titleSeparator(entry.info), "tvg-chno");
        if (value.isEmpty() || value.length() > 4) return 0;
        int number = 0;
        for (int i = 0; i < value.length(); i++) {
            char ch = value.charAt(i);
            if (ch < '0' || ch > '9') return 0;
            number = number * 10 + ch - '0';
        }
        return number;
    }

    interface MediaRule { boolean test(String value); }
    static List<Entry> parse(String m3u, String provider, MediaRule playbackOnly) {
        List<Entry> entries = new ArrayList<>();
        if (m3u == null || m3u.isEmpty()) return entries;
        MessageDigest sha;
        try {
            sha = MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
        Set<String> seen = new HashSet<>();
        String name = null, group = "", info = "";
        for (String raw : m3u.split("\\r\\n|[\\r\\n]")) {
            String line = raw.trim();
            if (line.startsWith("\uFEFF")) line = line.substring(1).trim();
            if (line.isEmpty()) continue;
            if (line.regionMatches(true, 0, "#EXTM3U", 0, 7)) {
                name = null;
            } else if (line.regionMatches(true, 0, "#EXTINF", 0, 7)) {
                name = null;
                if (!line.startsWith(":", 7) || line.length() > 8192) continue;
                int comma = titleSeparator(line);
                if (comma < 0) continue;
                String title = line.substring(comma+1).trim();
                if (!title.isEmpty() && title.length() <= 256) {
                    name = title;
                    info = line;
                    group = field(line, comma, "group-title");
                }
            } else if (name != null && line.regionMatches(true, 0, "#EXTGRP:", 0, 8)) {
                if (group.isEmpty() && line.length() <= 8192) {
                    group = line.substring(8).trim();
                    if (!group.isEmpty()) info += "\n" + line;
                }
            } else if (!line.startsWith("#") && name != null) {
                // This one publisher puts its help page in a channel record.
                if ("migu".equals(provider) && "Github「使用说明」".equals(name)) {
                    name = null;
                    continue;
                }
                String key = urlKey(line);
                if (key == null && provider != null && playbackOnly != null && playbackOnly.test(line)) {
                    key = provider + "|" + line;
                }
                if (key != null && seen.add(key)) entries.add(new Entry(name,
                    "migu".equals(provider) ? "移动咪咕" : group, line, digest(sha, key), info, provider, provider,
                    provider == null ? SourceClass.OTHER :
                        "migu".equals(provider) ? SourceClass.MIGU : SourceClass.LOCAL));
                name = null;
            }
        }
        return entries;
    }

    /** Advance offset by the number actually consumed, retaining coverage of every alternate. */
    public static List<Entry> select(List<Entry> entries, int offset, int limit) {
        List<Entry> picked = new ArrayList<>();
        if (entries == null || entries.isEmpty() || limit <= 0) return picked;
        Map<String, ArrayDeque<Entry>> channels = new LinkedHashMap<>();
        for (Entry entry : entries) {
            if (!channels.containsKey(entry.name)) channels.put(entry.name, new ArrayDeque<>());
            channels.get(entry.name).add(entry);
        }
        ArrayDeque<ArrayDeque<Entry>> active = new ArrayDeque<>(channels.values());
        List<Entry> ordered = new ArrayList<>(entries.size());
        while (!active.isEmpty()) {
            ArrayDeque<Entry> channel = active.remove();
            ordered.add(channel.remove());
            if (!channel.isEmpty()) active.add(channel);
        }
        int size = ordered.size(), start = offset % size;
        if (start < 0) start += size;
        for (int i = 0; i < Math.min(size, limit); i++) picked.add(ordered.get((start + i) % size));
        return picked;
    }

    // Only reorder URLs inside a channel. Source class breaks equal quality scores.
    static int compare(Entry a, long scoreA, Entry b, long scoreB) {
        int quality = Long.compare(scoreB, scoreA);
        return quality != 0 ? quality : a.sourceClass.compareTo(b.sourceClass);
    }
    public static String ranked(String header, List<Entry> entries, Map<String, Integer> priorities) {
        Map<String, List<Entry>> groups = new LinkedHashMap<>();
        for (Entry e : entries) {
            String key = e.group + "\0" + e.name;
            if (!groups.containsKey(key)) groups.put(key, new ArrayList<>());
            groups.get(key).add(e);
        }
        StringBuilder out = new StringBuilder(header).append('\n');
        for (List<Entry> alternatives : groups.values()) {
            Collections.sort(alternatives, (a, b) -> compare(a,
                    priorities.containsKey(a.id) ? priorities.get(a.id) : 0, b,
                    priorities.containsKey(b.id) ? priorities.get(b.id) : 0));
            for (Entry e : alternatives) out.append(e.info).append('\n').append(e.url).append('\n');
        }
        return out.toString();
    }
}
