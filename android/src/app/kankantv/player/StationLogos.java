package app.kankantv.player;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Rect;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.AtomicFile;
import android.util.LruCache;
import android.view.View;
import android.view.ViewTreeObserver;
import android.widget.ImageView;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.lang.ref.WeakReference;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

/** Optional public artwork. Keep the channel text independent of this ImageView. */
final class StationLogos {
    private StationLogos() {}

    private static final String[] BASES = {
        "https://raw.giteeusercontent.com/mytv-android/myTVlogo/raw/main/img/",
        "https://raw.githubusercontent.com/mytv-android/myTVlogo/main/img/"
    };
    private static final int MAX_BYTES = 512 * 1024;
    private static final long CACHE_MS = TimeUnit.DAYS.toMillis(7);
    private static final long RETRY_MS = TimeUnit.MINUTES.toMillis(5);
    private static final Map<String, String> FILES = new HashMap<>();
    private static final Map<String, Long> misses = new ConcurrentHashMap<>();
    private static final LruCache<String, Bitmap> images = new LruCache<String, Bitmap>(3 * 1024 * 1024) {
        @Override protected int sizeOf(String key, Bitmap value) { return value.getAllocationByteCount(); }
    };
    private static final ThreadPoolExecutor pool = new ThreadPoolExecutor(
            2, 2, 20, TimeUnit.SECONDS, new LinkedBlockingQueue<>());
    private static final Handler main = new Handler(Looper.getMainLooper());

    // Verified filenames from github.com/mytv-android/myTVlogo, main/img, 5e0c9e8.
    // Always use a fixed file from this list, never construct paths from user input.
    static {
        pool.allowCoreThreadTimeOut(true);
        String names = "CCTV1 CCTV2 CCTV3 CCTV4 CCTV5 CCTV5+ CCTV6 CCTV7 CCTV8 CCTV9 CCTV10 CCTV11 "
                + "CCTV12 CCTV13 CCTV14 CCTV15 CCTV16 CCTV17 CCTV4K CCTV8K CCTV风云音乐 CCTV风云足球 "
                + "CCTV世界地理 CCTV第一剧场 CCTV怀旧剧场 CCTV高尔夫网球 CCTV央视台球 "
                + "河南卫视 北京卫视 天津卫视 河北卫视 山西卫视 江苏卫视 浙江卫视 安徽卫视 江西卫视 "
                + "山东卫视 湖南卫视 海南卫视 重庆卫视 四川卫视 CHC动作电影 CHC家庭影院 CHC影迷电影 "
                + "经典电影 浙江少儿 卡酷少儿 金鹰卡通 少儿动画 动漫秀场 嘉佳卡通 优漫卡通 新动漫 "
                + "猫和老鼠 海绵宝宝 中华小当家 CGTN CGTN纪录 CGTN英语 CGTN阿拉伯语 CGTN法语 CGTN俄语 "
                + "CGTN西班牙语 东方卫视 上海卫视 辽宁卫视 吉林卫视 黑龙江卫视 内蒙古卫视 湖北卫视 "
                + "广东卫视 广西卫视 青海卫视 宁夏卫视 新疆卫视 西藏卫视 深圳卫视 云南卫视 贵州卫视 "
                + "陕西卫视 甘肃卫视 东南卫视 兵团卫视 三沙卫视 厦门卫视 大湾区卫视 广东珠江 "
                + "浙江新闻 浙江民生 浙江经济 浙江国际 河南都市 河南民生 河南法治 河南电视剧 河南新闻 "
                + "河南公共 河南乡村 河南梨园 河南卫视4K 河南文物宝库 河南武术世界 河南戏曲 福建卫视 "
                + "哈哈炫动 炫动卡通 中国教育1 中国教育2 CETV1 CETV2 CETV3 CETV4 北京新闻 北京文艺 "
                + "北京体育 北京影视 凤凰中文 凤凰资讯 凤凰香港 翡翠台 明珠台 凤凰中文台 凤凰资讯台 凤凰香港台";
        for (String name : names.split(" ")) FILES.put(name, name + ".png");
        FILES.put("CCTV5PLUS", FILES.get("CCTV5+"));
    }

    static String filename(String channel) {
        if (channel == null || channel.length() > 64) return null;
        String key = channel.trim().toUpperCase(Locale.ROOT).replace(" ", "").replace("-", "");
        String file = FILES.get(key);
        if (file == null) file = FILES.get(key.replaceFirst("(?:FHD|HD|高清)$", ""));
        return file;
    }

    static void bind(ImageView view, String channelName, boolean enabled) {
        Object old = view.getTag();
        String file = enabled ? filename(channelName) : null;
        if (old instanceof Binding) {
            Binding previous = (Binding)old;
            if (previous.file.equals(file) && previous.pending) return;
            previous.detach(view);
            view.removeOnAttachStateChangeListener(previous);
        }
        view.setTag(null);
        view.setImageDrawable(null);
        view.setVisibility(file == null ? View.GONE : View.INVISIBLE);
        if (file == null) return;
        Bitmap cached = images.get(file);
        if (cached != null) {
            view.setImageBitmap(cached);
            view.setVisibility(View.VISIBLE);
            return;
        }
        Binding binding = new Binding(view, file);
        view.setTag(binding);
        view.addOnAttachStateChangeListener(binding);
        if (view.isAttachedToWindow()) binding.onViewAttachedToWindow(view);
    }

    private static final class Binding implements View.OnAttachStateChangeListener,
            ViewTreeObserver.OnPreDrawListener {
        final WeakReference<ImageView> target;
        final String file;
        volatile boolean pending;
        Runnable work;

        Binding(ImageView view, String file) {
            target = new WeakReference<>(view);
            this.file = file;
        }

        @Override public void onViewAttachedToWindow(View view) {
            view.getViewTreeObserver().addOnPreDrawListener(this);
        }

        @Override public void onViewDetachedFromWindow(View view) { detach(view); }

        void detach(View view) {
            pending = false;
            if (work != null) pool.remove(work);
            work = null;
            ViewTreeObserver tree = view.getViewTreeObserver();
            if (tree.isAlive()) tree.removeOnPreDrawListener(this);
        }

        @Override public boolean onPreDraw() {
            ImageView view = target.get();
            if (view == null || view.getTag() != this || pending || !view.isAttachedToWindow()
                    || view.getWindowVisibility() != View.VISIBLE
                    || !(view.getParent() instanceof View) || !((View)view.getParent()).isShown()
                    || !view.getGlobalVisibleRect(new Rect())) return true;
            view.getViewTreeObserver().removeOnPreDrawListener(this);
            Context context = view.getContext().getApplicationContext();
            pending = true;
            work = new Runnable() {
                @Override public void run() {
                    if (!pending) return;
                    Bitmap result = load(context, file, Binding.this);
                    main.post(() -> {
                        ImageView image = target.get();
                        if (image == null || image.getTag() != Binding.this || work != this) return;
                        pending = false;
                        work = null;
                        if (result != null) {
                            image.setImageBitmap(result);
                            image.setVisibility(View.VISIBLE);
                        }
                    });
                }
            };
            pool.execute(work);
            return true;
        }
    }

    static Bitmap decode(byte[] bytes) {
        if (bytes == null || bytes.length < 24 || bytes.length > MAX_BYTES) return null;
        BitmapFactory.Options opts = new BitmapFactory.Options();
        opts.inJustDecodeBounds = true;
        BitmapFactory.decodeByteArray(bytes, 0, bytes.length, opts);
        if (!"image/png".equals(opts.outMimeType) || opts.outWidth < 1 || opts.outHeight < 1
                || opts.outWidth > 4096 || opts.outHeight > 4096) return null;
        opts.inSampleSize = 1;
        while (Math.max(opts.outWidth, opts.outHeight) > 256 * opts.inSampleSize) opts.inSampleSize *= 2;
        opts.inJustDecodeBounds = false;
        return BitmapFactory.decodeByteArray(bytes, 0, bytes.length, opts);
    }

    private static Bitmap load(Context c, String file, Binding binding) {
        // All callers share the same canonical filename object from FILES.
        synchronized (file) {
            if (!binding.pending) return null;
            Bitmap hit = images.get(file);
            if (hit != null) return hit;
            Long retry = misses.get(file);
            if (retry != null && retry > SystemClock.elapsedRealtime()) return null;
            AtomicFile local = new AtomicFile(new File(new File(c.getCacheDir(), "logos"), file));
            Bitmap logo = null;
            try {
                long age = System.currentTimeMillis() - local.getBaseFile().lastModified();
                if (age >= 0 && age < CACHE_MS && local.getBaseFile().length() <= MAX_BYTES)
                    logo = decode(local.readFully());
            } catch (IOException | RuntimeException ignored) { }
            if (logo == null) {
                for (String base : BASES) {
                    if (!binding.pending) return null;
                    try {
                        byte[] data = PublicFeeds.get(c, base + Uri.encode(file), MAX_BYTES);
                        logo = decode(data);
                        if (logo == null) continue;
                        save(local, data);
                        break;
                    } catch (IOException | RuntimeException ignored) { }
                }
            }
            if (logo != null) {
                images.put(file, logo);
                misses.remove(file);
            } else if (binding.pending) {
                misses.put(file, SystemClock.elapsedRealtime() + RETRY_MS);
            }
            return logo;
        }
    }

    private static void save(AtomicFile file, byte[] data) {
        FileOutputStream out = null;
        try {
            out = file.startWrite();
            out.write(data);
            file.finishWrite(out);
        } catch (IOException | RuntimeException ignored) {
            if (out != null) file.failWrite(out);
        }
    }
}
