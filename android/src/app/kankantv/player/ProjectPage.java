package app.kankantv.player;

import android.app.AlertDialog;
import android.content.ActivityNotFoundException;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.BitmapDrawable;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Build;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import com.google.zxing.BarcodeFormat;
import com.google.zxing.WriterException;
import com.google.zxing.common.BitMatrix;
import com.google.zxing.qrcode.QRCodeWriter;
import java.lang.ref.WeakReference;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** The QR is generated locally. Only an explicit tap may launch another app. */
final class ProjectPage {
    private static final String BASE = "https://github.com/";
    private static final String FAMILY_META = "app.kankantv.player.PUBLIC_FAMILY_PAGE";
    private static final String FAMILY_PATH = "/family/";
    private static final Pattern FAMILY_LINK = Pattern.compile(
            "https://(?:[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?\\.)+([a-z]{2,63})" + FAMILY_PATH);
    private static WeakReference<AlertDialog> shown = new WeakReference<>(null);
    private ProjectPage() {}

    static String address(String repository) {
        if (repository == null || repository.length() > 140) return "";
        int slash = repository.indexOf('/');
        if (slash < 1 || slash > 39) return "";
        String owner = repository.substring(0, slash);
        String repo = repository.substring(slash + 1);
        if (!owner.matches("[A-Za-z0-9-]+") || owner.startsWith("-") || owner.endsWith("-")
                || owner.contains("--") || !repo.matches("[A-Za-z0-9._-]{1,100}")
                || repo.equals(".") || repo.equals("..") || repo.toLowerCase(Locale.ROOT).endsWith(".git"))
            return "";
        return BASE + repository;
    }

    // Match the build-time policy without resolving a host, following a redirect or reading a feed.
    static String familyAddress(String value) {
        if (value == null || value.length() > "https://".length() + 253 + FAMILY_PATH.length()) return "";
        Matcher match = FAMILY_LINK.matcher(value);
        if (!match.matches()) return "";
        switch (match.group(1)) {
            case "local": case "localhost": case "internal": case "lan": case "home":
            case "arpa": case "invalid": case "test": case "onion": case "example":
            case "corp": case "intranet": case "private": case "localdomain":
                return "";
            default:
                return value;
        }
    }

    static String familyUrl(Context context) {
        try {
            ApplicationInfo app = context.getPackageManager().getApplicationInfo(
                    context.getPackageName(), PackageManager.GET_META_DATA);
            if (app.metaData == null) return "";
            return familyAddress(app.metaData.getString(FAMILY_META));
        } catch (PackageManager.NameNotFoundException | RuntimeException unavailable) {
            return "";
        }
    }

    static String websiteUrl(Context context) {
        String family = familyUrl(context);
        return family.isEmpty() ? "" : family.substring(0, family.length() - FAMILY_PATH.length()) + "/";
    }

    static void dismiss(LiveActivity a) {
        AlertDialog dialog = shown.get();
        if (dialog != null && dialog.getOwnerActivity() == a) dialog.dismiss();
    }

    private static int dp(LiveActivity a, int value) {
        return Math.round(a.getResources().getDisplayMetrics().density * value);
    }

    private static GradientDrawable rounded(LiveActivity a, int color, int radius) {
        GradientDrawable fill = new GradientDrawable();
        fill.setColor(color);
        fill.setCornerRadius(dp(a, radius));
        return fill;
    }

    private static TextView text(LiveActivity a, String value, int size, int color) {
        TextView label = new TextView(a);
        label.setText(value);
        label.setTextSize(size);
        label.setTextColor(color);
        label.setGravity(Gravity.CENTER);
        label.setIncludeFontPadding(false);
        label.setLineSpacing(dp(a, 3), 1f);
        return label;
    }

    private static Button button(LiveActivity a, String name, boolean primary) {
        return PlayerStyle.button(a,name,primary,false,a.simple?18:16);
    }

    private static ImageView qr(LiveActivity a, String url, int edge, String title) throws WriterException {
        int padding = dp(a, 6);
        int side = Math.min(640, Math.max(160, edge - 2 * padding));
        BitMatrix matrix = new QRCodeWriter().encode(url, BarcodeFormat.QR_CODE, side, side);
        int[] pixels = new int[side * side];
        for (int y = 0; y < side; y++) for (int x = 0; x < side; x++)
            pixels[y * side + x] = matrix.get(x, y) ? Color.BLACK : Color.WHITE;
        Bitmap bitmap = Bitmap.createBitmap(pixels, side, side, Bitmap.Config.ARGB_8888);
        BitmapDrawable image = new BitmapDrawable(a.getResources(), bitmap);
        image.setFilterBitmap(false);
        ImageView code = new ImageView(a);
        code.setImageDrawable(image);
        code.setBackground(rounded(a, Color.WHITE, 18));
        code.setPadding(padding, padding, padding, padding);
        code.setClipToOutline(true);
        code.setContentDescription(title + "二维码");
        return code;
    }

    static void show(LiveActivity a, String url) {
        if (url == null || !url.startsWith(BASE) || !url.equals(address(url.substring(BASE.length())))) return;
        present(a, url, "项目主页", "查看源代码");
    }

    static void showFamily(LiveActivity a) {
        present(a, familyUrl(a), "看看电视公益版", "了解公益版");
    }

    static void showWebsite(LiveActivity a) {
        present(a, websiteUrl(a), "看看TV 官网", "访问官网");
    }

    private static void present(LiveActivity a, String url, String heading, String action) {
        if (url.isEmpty() || a.isFinishing() || a.isDestroyed()) return;
        AlertDialog previous = shown.get();
        if (previous != null && previous.isShowing() && previous.getOwnerActivity() == a) return;

        int width = a.getResources().getConfiguration().screenWidthDp;
        int height = a.getResources().getConfiguration().screenHeightDp;
        boolean side = width >= 520 && width > height;
        int pad = dp(a, side ? 22 : 18);
        ScrollView scroll = new ScrollView(a);
        LinearLayout body = new LinearLayout(a);
        body.setOrientation(side ? LinearLayout.HORIZONTAL : LinearLayout.VERTICAL);
        body.setGravity(Gravity.CENTER);
        body.setPadding(pad, pad, pad, pad);
        scroll.addView(body, -1, -2);
        TextView title = text(a, heading, a.simple ? 25 : 22, PlayerStyle.PEARL);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        if (Build.VERSION.SDK_INT >= 28) title.setAccessibilityHeading(true);
        LinearLayout details = new LinearLayout(a);
        details.setOrientation(LinearLayout.VERTICAL);
        details.setGravity(Gravity.CENTER);
        if (side) details.addView(title, -1, -2);
        else {
            title.setPadding(0, 0, 0, dp(a, 16));
            body.addView(title, -1, -2);
        }

        int edge = dp(a, Math.min(a.tv ? 224 : 184, Math.max(128, (side ? height : width) - 96)));
        String hint = (a.tv ? "用手机扫码" : "扫码或在浏览器中") + action;
        try {
            body.addView(qr(a, url, edge, heading), edge, edge);
            if (side) details.setPadding(dp(a, 20), 0, 0, 0);
        } catch (WriterException | IllegalArgumentException unavailable) {
            hint = "请访问下方地址" + action;
        }
        TextView help = text(a, hint, a.simple ? 17 : 15, PlayerStyle.MUTED);
        help.setPadding(0, dp(a, 12), 0, dp(a, 4));
        details.addView(help, -1, -2);
        TextView link = text(a, url, a.tv || a.simple ? 17 : 15, PlayerStyle.ACCENT);
        link.setTextDirection(View.TEXT_DIRECTION_LTR);
        link.setPadding(0, dp(a, 6), 0, dp(a, 10));
        details.addView(link, -1, -2);
        if (side) body.addView(details, new LinearLayout.LayoutParams(0, -2, 1f));
        else body.addView(details, -1, -2);

        AlertDialog dialog = new AlertDialog.Builder(a).setView(scroll).create();
        dialog.setOwnerActivity(a);
        if (!a.tv) {
            View.OnClickListener browse = v -> {
                try {
                    a.startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(url)).addCategory(Intent.CATEGORY_BROWSABLE));
                    dialog.dismiss();
                } catch (ActivityNotFoundException | SecurityException unavailable) {
                    help.setText("无法打开浏览器，请用其他设备扫码");
                }
            };
            link.setMinHeight(dp(a, 48));
            link.setOnClickListener(browse);
            Button open = button(a, "在浏览器中打开", true);
            open.setOnClickListener(browse);
            details.addView(open, -1, -2);
        }
        Button close = button(a, "关闭", false);
        close.setOnClickListener(v -> dialog.dismiss());
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(-1, -2);
        params.topMargin = dp(a, 8);
        details.addView(close, params);
        shown = new WeakReference<>(dialog);
        PlaybackWindow.show(dialog);
        if (dialog.getWindow() != null) dialog.getWindow().setLayout(
                Math.min(a.getResources().getDisplayMetrics().widthPixels, dp(a, side ? (a.tv ? 616 : 546) : 388)), -2);
        if (a.tv) close.requestFocusFromTouch();
    }
}
