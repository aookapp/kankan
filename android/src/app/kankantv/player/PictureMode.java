package app.kankantv.player;

import android.content.Context;
import android.content.SharedPreferences;

/** Display geometry only. The stage centers the resulting SurfaceView without retuning. */
public enum PictureMode {
    FIT("原比例"),
    COVER("占满"),
    STRETCH("拉伸"),
    ORIGINAL("原画 1:1"),
    WIDE("16:9"),
    CLASSIC("4:3");

    public final String label;
    PictureMode(String label) { this.label = label; }

    public static final class Size {
        public final int width, height;
        private Size(int width, int height) {
            this.width = width;
            this.height = height;
        }
    }

    // Bound layout requests, including pathological decoder metadata and very tall viewports.
    private static final int MAX_EDGE = 8192;
    private static final long MAX_PIXELS = 8192L * 4320;

    public Size measure(int viewportWidth, int viewportHeight, int videoWidth, int videoHeight, float pixelRatio) {
        if (viewportWidth <= 0 || viewportHeight <= 0) return new Size(1, 1);
        Size box = bounded(viewportWidth, viewportHeight);
        if (this == STRETCH) return box;

        double w, h;
        if (this == WIDE || this == CLASSIC) {
            w = this == WIDE ? 16 : 4;
            h = this == WIDE ? 9 : 3;
        } else {
            if (videoWidth <= 0 || videoHeight <= 0) return box;
            // Non-square SD pixels affect display width. The bounds also reject NaN / infinities.
            double pixel = pixelRatio >= 1f / 16 && pixelRatio <= 16f ? pixelRatio : 1.0;
            w = videoWidth * pixel;
            // Float PAR metadata such as 64/45 can place a nominally integral
            // display width just above 1024. Avoid a 1 px jump between equivalent formats.
            if (Math.abs(w - Math.rint(w)) < .001) w = Math.rint(w);
            h = videoHeight;
            if (w > h * 16 || h > w * 16) return box;
            if (this == ORIGINAL) return bounded(w, h);
        }
        double horizontal = box.width / w, vertical = box.height / h;
        double scale = this == COVER ? Math.max(horizontal, vertical) : Math.min(horizontal, vertical);
        return bounded(w * scale, h * scale);
    }

    private static Size bounded(double width, double height) {
        if (width <= MAX_EDGE && height <= MAX_EDGE) {
            int w = Math.max(1, (int)Math.round(width));
            int h = Math.max(1, (int)Math.round(height));
            if ((long)w * h <= MAX_PIXELS) return new Size(w, h);
        }
        // Clamp both axes together and round down so no fractional pixel exceeds the cap.
        double limit = Math.min(1.0, MAX_EDGE / Math.max(width, height));
        limit = Math.min(limit, Math.sqrt(MAX_PIXELS / (width * height)));
        return new Size(Math.max(1, (int)(width * limit)), Math.max(1, (int)(height * limit)));
    }

    private static SharedPreferences preferences(Context c) {
        return c.getSharedPreferences("picture_modes", Context.MODE_PRIVATE);
    }

    private static String scope(boolean wide) { return wide ? "wide" : "portrait"; }

    private static String station(boolean wide, String id) {
        return id == null || id.trim().isEmpty() ? null : scope(wide) + "/" + id;
    }

    // Persist stable names, not menu order. Ignore values left by an unknown or newer version.
    private static PictureMode read(SharedPreferences prefs, String key) {
        if (key == null) return null;
        try {
            String name = prefs.getString(key, null);
            return name == null ? null : valueOf(name);
        } catch (IllegalArgumentException | ClassCastException ignored) {
            return null;
        }
    }

    public static PictureMode get(Context c, boolean wide, String channelId) {
        PictureMode mode = read(preferences(c), station(wide, channelId));
        return mode == null ? defaultMode(c, wide) : mode;
    }

    public static PictureMode defaultMode(Context c, boolean wide) {
        PictureMode mode = read(preferences(c), scope(wide));
        return mode == null ? FIT : mode;
    }

    public static boolean overridden(Context c, boolean wide, String channelId) {
        return read(preferences(c), station(wide, channelId)) != null;
    }

    public static void set(Context c, boolean wide, String channelId, PictureMode mode, boolean channelOnly) {
        String key = station(wide, channelId);
        if (mode == null || (channelOnly && key == null)) return;
        SharedPreferences.Editor edit = preferences(c).edit();
        if (channelOnly) {
            edit.putString(key, mode.name());
        } else {
            edit.putString(scope(wide), mode.name());
            if (key != null) edit.remove(key);
        }
        edit.apply();
    }

    public static void reset(Context c, boolean wide, String channelId) {
        String key = station(wide, channelId);
        if (key != null) preferences(c).edit().remove(key).apply();
    }
}
