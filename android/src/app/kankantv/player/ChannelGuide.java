package app.kankantv.player;

import android.content.Context;
import android.content.SharedPreferences;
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

    private ChannelGuide() {}

    public static final class Channel {
        public final String id, name, group;
        public final List<Catalog.Entry> sources;
        private final String searchName, searchGroup;

        private Channel(String identity, List<Catalog.Entry> entries) {
            Catalog.Entry first = entries.get(0);
            name = first.name;
            group = first.group.isEmpty() ? "未分组" : first.group;
            // A length prefix keeps the original group/name boundary unambiguous.
            id = UUID.nameUUIDFromBytes(identity.getBytes(StandardCharsets.UTF_8)).toString();
            searchName = normalize(name);
            searchGroup = normalize(group);
            sources = Collections.unmodifiableList(entries);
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

    public static List<Channel> load(Context c) {
        List<Catalog.Entry> entries = Node.load(c);
        SharedPreferences prefs = Node.prefs(c);
        long now = System.currentTimeMillis();
        Map<String, List<Catalog.Entry>> grouped = new LinkedHashMap<>();
        Map<String, Integer> scores = new HashMap<>();
        for (Catalog.Entry e : entries) {
            String key = e.group.length() + ":" + e.group + e.name;
            grouped.computeIfAbsent(key, ignored -> new ArrayList<>()).add(e);
            scores.put(e.id, priority(prefs.getString(Node.resultKey(c, e.id), null), now));
        }
        List<Channel> channels = new ArrayList<>(grouped.size());
        for (Map.Entry<String, List<Catalog.Entry>> item : grouped.entrySet()) {
            List<Catalog.Entry> group = item.getValue();
            // Stable sort preserves playlist order among all ties and untested sources.
            group.sort((a, b) -> Integer.compare(scores.get(b.id), scores.get(a.id)));
            channels.add(new Channel(item.getKey(), group));
        }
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
