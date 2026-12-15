package app.kankantv.player;

import android.content.Context;
import android.content.SharedPreferences;
import java.util.Objects;

/** Local, user-initiated checkpoints. Only readability, direction and global geometry are in scope. */
final class FamilySettings {
    static final String STORE = "family_settings";
    private static final String SAVED = "saved";
    private static final String UNDO = "undo";
    static final Values DEFAULTS = new Values(false, true, PictureMode.FIT, PictureMode.FIT);

    static final class Values {
        final boolean simple, up;
        final PictureMode wide, portrait;

        Values(boolean simple, boolean up, PictureMode wide, PictureMode portrait) {
            this.simple = simple;
            this.up = up;
            this.wide = Objects.requireNonNull(wide);
            this.portrait = Objects.requireNonNull(portrait);
        }

        Values withSimple(boolean enabled) { return new Values(enabled, up, wide, portrait); }
        Values withDirection(boolean increases) { return new Values(simple, increases, wide, portrait); }
        Values withPicture(boolean landscape, PictureMode mode) {
            return new Values(simple, up, landscape ? mode : wide, landscape ? portrait : mode);
        }

        private String encode() {
            return "1:" + (simple ? "1:" : "0:") + (up ? "1:" : "0:") + wide.name() + ":" + portrait.name();
        }

        static Values parse(String text) {
            if (text == null || text.length() > 48) return null;
            String[] p = text.split(":", -1);
            if (p.length != 5 || !"1".equals(p[0])) return null;
            try {
                Values value = new Values("1".equals(p[1]), "1".equals(p[2]),
                        PictureMode.valueOf(p[3]), PictureMode.valueOf(p[4]));
                return value.encode().equals(text) ? value : null;
            } catch (IllegalArgumentException invalid) {
                return null;
            }
        }

        @Override public boolean equals(Object other) {
            if (!(other instanceof Values)) return false;
            Values value = (Values) other;
            return simple == value.simple && up == value.up && wide == value.wide && portrait == value.portrait;
        }

        @Override public int hashCode() { return Objects.hash(simple, up, wide, portrait); }
    }

    final Values current, saved;
    final boolean damaged, canUndo;
    private final String original, previous;
    private final Values undoValues, undoHome;

    private static String read(SharedPreferences prefs, String key) {
        try { return prefs.getString(key, null); }
        catch (ClassCastException invalid) { return "?"; }
    }

    private static String encode(Values value) { return value == null ? "-" : value.encode(); }

    static FamilySettings load(Context context) {
        SharedPreferences prefs = Node.prefs(context);
        Values values = new Values(prefs.getBoolean("simple", false), prefs.getBoolean("upIncreases", true),
                PictureMode.defaultMode(context, true), PictureMode.defaultMode(context, false));
        SharedPreferences storage = context.getSharedPreferences(STORE, Context.MODE_PRIVATE);
        return new FamilySettings(values, read(storage, SAVED), read(storage, UNDO));
    }

    private FamilySettings(Values values, String snapshot, String history) {
        original = snapshot;
        previous = history;
        current = values;
        saved = Values.parse(snapshot);
        damaged = snapshot != null && saved == null;
        // The expected post-state prevents old history from overwriting newer changes in another menu.
        String[] parts = history == null || history.length() > 200 ? null : history.split("[|]", -1);
        boolean complete = parts != null && parts.length == 4;
        undoValues = complete ? Values.parse(parts[0]) : null;
        undoHome = complete ? Values.parse(parts[1]) : null;
        canUndo = complete && undoValues != null && (undoHome != null || "-".equals(parts[1]))
                && values.encode().equals(parts[2]) && encode(saved).equals(parts[3]);
    }

    boolean remember(Context c) { return change(c, current, current, false); }
    boolean restore(Context c) { return saved != null && change(c, saved, saved, false); }
    boolean defaults(Context c) { return change(c, DEFAULTS, saved, false); }
    boolean edit(Context c, Values next) { return change(c, next, saved, false); }
    boolean undo(Context c) { return canUndo && change(c, undoValues, undoHome, true); }

    private boolean change(Context c, Values next, Values home, boolean undoing) {
        FamilySettings now = load(c);
        if (next == null || !now.current.equals(current) || !Objects.equals(original, now.original)
                || !Objects.equals(previous, now.previous)) return false;
        if (next.equals(current) && Objects.equals(home, saved)) return true;

        SharedPreferences storage = c.getSharedPreferences(STORE, Context.MODE_PRIVATE);
        String history = undoing ? null : current.encode() + "|" + encode(saved) + "|"
                + next.encode() + "|" + encode(home);
        // The small checkpoint file is independent of the channel and measurement databases.
        // Confirm it has reached disk before changing user preferences.
        SharedPreferences.Editor writer = storage.edit().putString(UNDO, history);
        boolean replace = !Objects.equals(home, saved);
        if (replace) writer.putString(SAVED, home == null ? null : home.encode());
        if (!writer.commit()) {
            // Android also updates the in-memory map when commit reports a disk failure.
            SharedPreferences.Editor rollback = storage.edit().putString(UNDO, previous);
            if (replace) rollback.putString(SAVED, original);
            rollback.apply();
            return false;
        }
        if (next.simple != current.simple || next.up != current.up) {
            SharedPreferences prefs = Node.prefs(c);
            SharedPreferences.Editor settings = prefs.edit();
            // Older installs infer favoritesOnly from the old simple flag on restart.
            if (next.simple != current.simple && !prefs.contains("favoritesOnly"))
                settings.putBoolean("favoritesOnly", current.simple);
            settings.putBoolean("simple", next.simple).putBoolean("upIncreases", next.up).apply();
        }
        // A null station ID changes only the orientation's default. Per-channel overrides survive.
        if (next.wide != current.wide) PictureMode.set(c, true, null, next.wide, false);
        if (next.portrait != current.portrait) PictureMode.set(c, false, null, next.portrait, false);
        return true;
    }
}
