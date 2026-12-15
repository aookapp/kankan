package app.kankantv.player;

import android.content.Context;
import android.content.SharedPreferences;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/** The primary list is a local preference. A download failure never changes this choice. */
final class PersonalLineup {
    private PersonalLineup() {}
    static final String IMPORTED = "imported";
    private static final String STORE = "personal_lineup";
    private static final String PRIMARY = "primary";

    static boolean hasImport(Context c) {
        return "extra".equals(Node.profile(c)) && Lists.file(c,"extra").getBaseFile().isFile();
    }

    private static SharedPreferences prefs(Context c) {
        return c.getSharedPreferences(STORE, Context.MODE_PRIVATE);
    }

    static String primary(Context c) { return primary(c, PersonalFeeds.items(c)); }

    static String primary(Context c, List<PersonalFeeds.Item> items) {
        String selected = "";
        try { selected = prefs(c).getString(PRIMARY, ""); }
        catch (ClassCastException ignored) { /* Treat a malformed preference like a fresh install. */ }
        String fallback = hasImport(c) ? IMPORTED : "";
        for (PersonalFeeds.Item item : items) {
            if (!item.subscription) continue;
            if (item.id.equals(selected)) return item.id;
            if (fallback.isEmpty()) fallback = item.id;
        }
        return fallback;
    }

    static boolean preferSubscription(Context c) {
        String id = primary(c);
        return !id.isEmpty() && !IMPORTED.equals(id);
    }

    static boolean select(Context c, String id) {
        if (id == null || id.isEmpty()) return false;
        if (IMPORTED.equals(id)) {
            if (!hasImport(c)) return false;
        } else {
            boolean found = false;
            for (PersonalFeeds.Item item : PersonalFeeds.items(c)) {
                if (item.subscription && item.id.equals(id)) { found = true; break; }
            }
            if (!found) return false;
        }
        prefs(c).edit().putString(PRIMARY, id).apply();
        return true;
    }

    /** Keep manually named direct links in front if they were added first. */
    static List<PersonalFeeds.Item> ordered(Context c, List<PersonalFeeds.Item> items) {
        if (items.size() < 2) return items;
        String main = primary(c, items);
        int first = -1;
        for (int i = 0; i < items.size(); ++i) {
            PersonalFeeds.Item item = items.get(i);
            if (!item.subscription) continue;
            if (first < 0) first = i;
            if (!item.id.equals(main)) continue;
            if (i == first) break;
            List<PersonalFeeds.Item> result = new ArrayList<>(items);
            result.add(first, result.remove(i));
            return Collections.unmodifiableList(result);
        }
        return items;
    }
}
