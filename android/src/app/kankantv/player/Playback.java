package app.kankantv.player;

import android.content.Context;
import android.graphics.ImageFormat;
import android.media.Image;
import android.media.ImageReader;
import android.media.MediaDataSource;
import android.media.MediaPlayer;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.SystemClock;

import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.InetAddress;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** A bounded video sample. The platform player only receives bytes, never a network URL. */
public final class Playback {
    public static final class Result {
        public final boolean ok;
        public final int firstMs, width, height;
        public final String reason;

        private Result(boolean ok, int firstMs, int width, int height, String reason) {
            this.ok = ok;
            this.firstMs = firstMs;
            this.width = width;
            this.height = height;
            this.reason = reason;
        }

        static Result failed(String reason) {
            return new Result(false, -1, 0, 0, reason);
        }
    }

    private static final int TIMEOUT_MS = 15000;
    private static final int MAX_BYTES = 2 * 1024 * 1024;
    private static final int MAX_LIST = 256 * 1024;
    private static final Pattern MAP_URI = Pattern.compile("(?:^|,)URI=\"([^\"]+)\"");
    private final long started = SystemClock.elapsedRealtime();
    private final ConnectivityManager manager;
    private final Network wifi;
    private final AtomicBoolean cancelled;
    private final CountDownLatch done = new CountDownLatch(1);
    private final HandlerThread thread = new HandlerThread("KankanPlayback");
    private Handler handler;
    private volatile boolean stopped;
    private Result result;
    private ImageReader reader;
    private MediaPlayer player;
    private int budget = MAX_BYTES;
    private int requests;
    private int frames;
    private long firstFrame;

    private Playback(Context context, Network network, AtomicBoolean cancel) {
        manager = context.getSystemService(ConnectivityManager.class);
        wifi = network;
        cancelled = cancel;
    }

    public static Result play(Context context, Network network, String url, AtomicBoolean cancelled) {
        if (!Catalog.isPublicUrl(url)) return Result.failed("不支持的地址");
        if (network == null) return Result.failed("无可用网络");
        if (cancelled.get()) return Result.failed("已取消");
        return new Playback(context, network, cancelled).run(url);
    }

    private boolean connected() {
        if (manager == null || !wifi.equals(manager.getActiveNetwork())) return false;
        NetworkCapabilities caps = manager.getNetworkCapabilities(wifi);
        return caps != null && (caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) || caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET))
                && !caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR)
                && caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN);
    }

    private Result run(String url) {
        thread.start();
        handler = new Handler(thread.getLooper());
        handler.post(() -> {
            try {
                Sample sample = sample(new URL(url));
                if (!stopped && !cancelled.get()) decode(sample);
            } catch (Failure e) {
                finish(Result.failed(e.getMessage()));
            } catch (IOException | RuntimeException e) {
                finish(Result.failed(player == null ? "取样失败" : "解码未完成"));
            }
        });
        try {
            while (!cancelled.get()) {
                if (SystemClock.elapsedRealtime() - started >= TIMEOUT_MS) return Result.failed("试播超时");
                if (!connected()) return Result.failed("网络已切换");
                if (done.await(150, TimeUnit.MILLISECONDS)) return result;
            }
            return Result.failed("已取消");
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return Result.failed("已取消");
        } catch (SecurityException e) {
            return Result.failed("网络权限不足");
        } finally {
            stopped = true;
            handler.postAtFrontOfQueue(() -> {
                try {
                    if (player != null) player.release();
                } finally {
                    if (reader != null) reader.close();
                    thread.quit();
                }
            });
        }
    }

    private void finish(Result value) {
        if (result != null) return;
        result = value;
        done.countDown();
    }

    private static final class Failure extends IOException {
        Failure(String message) { super(message); }
    }

    private void checkTime() throws Failure {
        if (stopped || cancelled.get() || SystemClock.elapsedRealtime() - started >= TIMEOUT_MS)
            throw new Failure("试播超时");
    }

    private static final class Sample extends MediaDataSource {
        final byte[] bytes = new byte[MAX_BYTES];
        int length;

        @Override public int readAt(long offset, byte[] out, int start, int size) {
            if (size == 0) return 0;
            if (offset < 0 || offset >= length) return -1;
            int n = Math.min(size, length - (int) offset);
            System.arraycopy(bytes, (int) offset, out, start, n);
            return n;
        }

        @Override public long getSize() { return length; }
        @Override public void close() {}
    }

    private static boolean isPlaylist(Sample s) {
        int i = 0;
        if (s.length >= 3 && s.bytes[0] == (byte) 0xef && s.bytes[1] == (byte) 0xbb
                && s.bytes[2] == (byte) 0xbf) i = 3;
        String marker = "#EXTM3U";
        for (int j = 0; j < marker.length(); j++) {
            if (i + j >= s.length || s.bytes[i + j] != marker.charAt(j)) return false;
        }
        return true;
    }

    // Resolve redirects ourselves so each destination is checked on the selected network.
    private URL read(URL url, Sample s, boolean init) throws IOException {
        while (++requests <= 8) {
            checkTime();
            if (!connected()) throw new Failure("网络已切换");
            if (!Catalog.isPublicUrl(url.toString()) || url.getUserInfo() != null)
                throw new Failure("不支持的地址");
            for (InetAddress address : wifi.getAllByName(url.getHost())) {
                if (!Catalog.isPublicAddress(address)) throw new Failure("非公网地址");
            }
            checkTime();
            HttpURLConnection c = (HttpURLConnection) wifi.openConnection(url);
            c.setInstanceFollowRedirects(false);
            c.setUseCaches(false);
            c.setConnectTimeout(4000);
            c.setReadTimeout(3500);
            c.setRequestProperty("Accept-Encoding", "identity");
            try {
                int code = c.getResponseCode();
                if (code >= 300 && code <= 399 && c.getHeaderField("Location") != null) {
                    url = new URL(url, c.getHeaderField("Location"));
                    continue;
                }
                if (code != 200 && code != 206) throw new Failure("HTTP " + code);
                int start = s.length;
                try (InputStream in = c.getInputStream()) {
                    while (budget > 0) {
                        checkTime();
                        int n = in.read(s.bytes, s.length, Math.min(16384, budget));
                        if (n < 0) break;
                        budget -= n;
                        s.length += n;
                        // Direct transport streams may never reach EOF. Allow some time for decoding.
                        if (!init && s.length >= 128 * 1024 && s.bytes[start] == 0x47
                                && s.length - start >= 377 && s.bytes[start + 188] == 0x47
                                && s.bytes[start + 376] == 0x47
                                && SystemClock.elapsedRealtime() - started >= 9500) break;
                        if (s.length > MAX_LIST && (init || isPlaylist(s)))
                            throw new Failure("清单或初始化段过大");
                    }
                }
                if (s.length == start) throw new Failure("无媒体数据");
                return url;
            } finally {
                c.disconnect();
            }
        }
        throw new Failure("跳转次数过多");
    }

    private Sample sample(URL url) throws IOException {
        Sample s = new Sample();
        for (int level = 0; level < 3; level++) {
            URL base = read(url, s, false);
            if (!isPlaylist(s)) return s;
            String manifest = new String(s.bytes, 0, s.length, StandardCharsets.UTF_8);
            s.length = 0;
            URL variant = null, media = null, init = null;
            boolean stream = false, segment = false;
            for (String raw : manifest.split("\n")) {
                String line = raw.trim();
                if (line.isEmpty()) continue;
                if (line.startsWith("#EXT-X-KEY:") && !line.contains("METHOD=NONE"))
                    throw new Failure("加密节目未检测");
                if (line.startsWith("#EXT-X-BYTERANGE:") || line.startsWith("#EXT-X-MAP:") && line.contains("BYTERANGE="))
                    throw new Failure("暂不支持字节范围");
                if (line.startsWith("#EXT-X-MAP:")) {
                    Matcher m = MAP_URI.matcher(line.substring("#EXT-X-MAP:".length()));
                    if (!m.find()) throw new Failure("缺少初始化段地址");
                    init = new URL(base, m.group(1));
                }
                if (line.startsWith("#EXT-X-STREAM-INF:")) stream = true;
                if (line.startsWith("#EXTINF:")) segment = true;
                if (line.startsWith("#")) continue;
                if (stream && variant == null) variant = new URL(base, line);
                if (segment) media = new URL(base, line);
                stream = segment = false;
            }
            if (media != null) {
                if (init != null) read(init, s, true);
                read(media, s, false);
                if (isPlaylist(s)) throw new Failure("无独立媒体片段");
                return s;
            }
            if (variant == null) throw new Failure("缺少可播放片段");
            url = variant;
        }
        throw new Failure("清单层级过深");
    }

    private void decode(Sample sample) throws IOException {
        player = new MediaPlayer();
        reader = ImageReader.newInstance(64, 64, ImageFormat.PRIVATE, 3);
        reader.setOnImageAvailableListener(r -> {
            if (stopped || result != null) return;
            try (Image frame = r.acquireLatestImage()) {
                if (frame == null) return;
                long now = SystemClock.elapsedRealtime();
                if (frames++ == 0) firstFrame = now;
                // A prepared player or a static poster is not evidence of video playback.
                if (frames >= 4 && now - firstFrame >= 500) {
                    int w = player.getVideoWidth(), h = player.getVideoHeight();
                    if (w > 0 && h > 0) finish(new Result(true, (int) (firstFrame - started), w, h, "片段可播"));
                }
            } catch (RuntimeException e) {
                finish(Result.failed("画面读取失败"));
            }
        }, handler);
        player.setSurface(reader.getSurface());
        player.setOnErrorListener((mp, what, extra) -> {
            finish(Result.failed("片段解码失败"));
            return true;
        });
        player.setOnCompletionListener(mp -> finish(Result.failed("连续画面不足")));
        player.setOnPreparedListener(mp -> {
            if (stopped || result != null) return;
            try {
                mp.setVolume(0f, 0f);
                mp.start();
            } catch (RuntimeException e) {
                finish(Result.failed("无法开始播放"));
            }
        });
        player.setDataSource(sample);
        player.prepareAsync();
    }
}
