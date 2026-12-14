package app.kankantv.player;

import android.content.Context;
import android.content.SharedPreferences;
import android.net.Network;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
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

    public static final class Channel {
        public final String id, name, group;
        public final List<Catalog.Entry> sources;
        private final List<Catalog.Entry> original, ordered;
        private final String searchName, searchGroup;

        private Channel(String identity, List<Catalog.Entry> entries) {
            Catalog.Entry first = entries.get(0);
            name = first.name;
            group = first.group.isEmpty() ? "未分组" : first.group;
            // A length prefix keeps the original group/name boundary unambiguous.
            id = UUID.nameUUIDFromBytes(identity.getBytes(StandardCharsets.UTF_8)).toString();
            searchName = normalize(name);
            searchGroup = normalize(group);
            original = entries;
            ordered = new ArrayList<>(entries);
            sources = Collections.unmodifiableList(ordered);
        }
    }

    private static String normalize(String text) {
        return SEPARATORS.matcher(text.toLowerCase(Locale.ROOT)).replaceAll("");
    }

    // Node stores the latest HTTP measurement and cumulative counters per network.
    private static int priority(String stored, long now) {
        if (stored == null) return 0;
        try {
            JSONObject row = new JSONObject(stored);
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
            int rate = (int) ((passes + 1L) * 100 / (samples + 2L));
            return 1 + rate * 60001 + 60000 - ms;
        } catch (JSONException ignored) {
            return 0;
        }
    }

    // A bound home remains recognizable on reconnect. Otherwise use only the
    // current network handle. No new location permission or SSID storage.
    private static String scope(Context c) {
        Network network = Node.wifi(c);
        String home = Node.prefs(c).getString("home", "");
        String identity = !Node.tv(c) && !home.isEmpty() && Node.atHome(c)
                ? "home:" + home : "link:" + (network == null ? "offline" : network.getNetworkHandle());
        String key = Node.region(c) + ":" + Node.carrier(c) + ":" + identity;
        return UUID.nameUUIDFromBytes(key.getBytes(StandardCharsets.UTF_8)).toString() + ".";
    }

    // One local value per network and URL digest: timestamp in the high bits,
    // first-frame latency + 1 in the low 16 bits. Zero denotes a failed tune.
    private static boolean valid(long value, long now) {
        long age = now - (value >>> 16);
        return age >= 0 && age < ((value & 0xffff) == 0 ? COOLDOWN : WEEK);
    }

    private static synchronized void remember(Context c, Catalog.Entry item, int latency) {
        SharedPreferences p = c.getSharedPreferences(FEEDBACK, Context.MODE_PRIVATE);
        String key = scope(c) + item.id;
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
        private final String prefix, network;
        private final long now = System.currentTimeMillis();

        Ranking(Context c) {
            http = Node.prefs(c);
            feedback = c.getSharedPreferences(FEEDBACK, Context.MODE_PRIVATE).getAll();
            prefix = Node.resultKey(c, "");
            network = scope(c);
        }

        long score(Catalog.Entry e) {
            long httpScore = priority(http.getString(prefix + e.id, null), now);
            Object stored = feedback.get(network + e.id);
            if (!(stored instanceof Long)) return httpScore;
            long value = (Long)stored;
            if (!valid(value, now)) return httpScore;
            int frame = (int)(value & 0xffff) - 1;
            if (frame < 0) return -1_000_000_000L + httpScore;
            // Recent rendering beats HTTP alone. Prefer today's successful tunes,
            // then 100ms startup bands, then the HTTP pass rate and response time.
            long tier = now - (value >>> 16) < DAY ? 2 : 1;
            return tier * 10_000_000_000L - (frame / 100) * 10_000_000L + httpScore;
        }

        Channel sort(Channel channel) {
            if (channel.original.size() < 2) return channel;
            Map<String, Long> scores = new HashMap<>();
            for (Catalog.Entry e : channel.original) scores.put(e.id, score(e));
            channel.ordered.clear();
            channel.ordered.addAll(channel.original);
            channel.ordered.sort((a, b) -> Long.compare(scores.get(b.id), scores.get(a.id)));
            return channel;
        }
    }

    // Re-rank only when selecting a channel, never while cycling its alternatives.
    public static Channel ranked(Context c, Channel channel) {
        return new Ranking(c).sort(channel);
    }

    public static List<Channel> load(Context c) {
        List<Catalog.Entry> entries = Node.load(c);
        Ranking ranking = new Ranking(c);
        Map<String, List<Catalog.Entry>> grouped = new LinkedHashMap<>();
        for (Catalog.Entry e : entries) {
            String key = e.group.length() + ":" + e.group + e.name;
            grouped.computeIfAbsent(key, ignored -> new ArrayList<>()).add(e);
        }
        List<Channel> channels = new ArrayList<>(grouped.size());
        for (Map.Entry<String, List<Catalog.Entry>> item : grouped.entrySet())
            channels.add(ranking.sort(new Channel(item.getKey(), item.getValue())));
        return channels;
    }

    private static SharedPreferences favorites(Context c) {
        return c.getSharedPreferences(FAVORITES, Context.MODE_PRIVATE);
    }

    public static boolean favorite(Context c, String id) {
        return favorites(c).getBoolean(id, false);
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
            if (saved != null && !saved.getBoolean(channel.id, false)) continue;
            if (!term.isEmpty() && !channel.searchName.contains(term)
                    && !channel.searchGroup.contains(term)) continue;
            result.add(channel);
        }
        return result;
    }
}
