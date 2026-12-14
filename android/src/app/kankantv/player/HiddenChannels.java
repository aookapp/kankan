package app.kankantv.player;

import android.content.Context;
import android.content.SharedPreferences;
import app.kankantv.player.ChannelGuide.Channel;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import org.json.JSONArray;
import org.json.JSONException;

/** Local display preferences, independent of subscriptions, URLs and favourites. */
public final class HiddenChannels {
    private HiddenChannels() {}

    public static final class Item {
        public final String id, name, group;
        private Item(String id, String name, String group) {
            this.id = id;
            this.name = name;
            this.group = group;
        }
    }

    private static SharedPreferences prefs(Context c) {
        return c.getSharedPreferences("hidden_channels", Context.MODE_PRIVATE);
    }

    public static boolean contains(Context c, String id) {
        return id != null && prefs(c).contains(id);
    }

    public static void hide(Context c, Channel channel) {
        if (channel == null) return;
        JSONArray labels = new JSONArray().put(label(channel.name, "未命名频道"))
                .put(label(channel.group, "未分组"));
        prefs(c).edit().putString(channel.id, labels.toString()).apply();
    }

    private static String label(String text, String fallback) {
        return text == null || text.isEmpty() || text.contains("://") ? fallback : text;
    }

    public static void restore(Context c, String id) {
        if (id != null) prefs(c).edit().remove(id).apply();
    }

    public static void restoreAll(Context c) {
        prefs(c).edit().clear().apply();
    }

    public static List<Item> items(Context c) {
        List<Item> result = new ArrayList<>();
        for (Map.Entry<String, ?> row : prefs(c).getAll().entrySet()) {
            String name = "未命名频道", group = "未分组";
            if (row.getValue() instanceof String) {
                try {
                    JSONArray labels = new JSONArray((String) row.getValue());
                    name = label(labels.optString(0), name);
                    group = label(labels.optString(1), group);
                } catch (JSONException ignored) {
                    // The ID can still be restored even if its labels are unreadable.
                }
            }
            result.add(new Item(row.getKey(), name, group));
        }
        Collections.sort(result, (a,b) -> {
            int byGroup = a.group.compareToIgnoreCase(b.group);
            if (byGroup != 0) return byGroup;
            int byName = a.name.compareToIgnoreCase(b.name);
            return byName != 0 ? byName : a.id.compareTo(b.id);
        });
        return result;
    }

    public static List<Channel> visible(Context c, List<Channel> channels) {
        Map<String, ?> hidden = prefs(c).getAll();
        List<Channel> result = new ArrayList<>(channels.size());
        for (Channel channel : channels) {
            if (!hidden.containsKey(channel.id)) result.add(channel);
        }
        return result;
    }
}
