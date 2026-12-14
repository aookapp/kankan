package app.kankantv.player;

import android.content.Context;
import android.net.Network;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.view.SurfaceView;
import androidx.media3.common.AudioAttributes;
import androidx.media3.common.C;
import androidx.media3.common.MediaItem;
import androidx.media3.common.PlaybackException;
import androidx.media3.common.Player;
import androidx.media3.common.VideoSize;
import androidx.media3.datasource.BaseDataSource;
import androidx.media3.datasource.DataSource;
import androidx.media3.datasource.DataSpec;
import androidx.media3.exoplayer.ExoPlayer;
import androidx.media3.exoplayer.analytics.AnalyticsListener;
import androidx.media3.exoplayer.hls.HlsMediaSource;
import androidx.media3.exoplayer.source.MediaSource;
import androidx.media3.exoplayer.source.ProgressiveMediaSource;
import java.io.BufferedInputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.io.InterruptedIOException;
import java.net.HttpURLConnection;
import java.net.InetAddress;
import java.net.URL;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/** One explicitly selected stream. Public methods and listener callbacks run on the main thread. */
public final class LiveEngine implements LiveSession {
    public interface Listener {
        void onPlaying();
        void onBuffering();
        void onFailure(String reason);
        void onSize(int width, int height);
    }

    public static final String NETWORK_CHANGED = "网络已切换或断开";
    public static final String AUDIO_INTERRUPTED = "音频播放已中断";
    private static final long START_TIMEOUT_MS = 8000;
    private static final long STALL_TIMEOUT_MS = 6000;
    private final Context context;
    private final SurfaceView surface;
    private final Listener listener;
    private final Handler main = new Handler(Looper.getMainLooper());
    private Session active;

    public LiveEngine(Context c, SurfaceView surface, Listener listener) {
        context = c.getApplicationContext();
        this.surface = surface;
        this.listener = listener;
    }

    @Override public void play(String url) {
        release();
        Network network = Node.wifi(context);
        if (network == null || !Catalog.isPublicUrl(url)) {
            main.post(() -> listener.onFailure(network == null ? NETWORK_CHANGED : "不支持的播放地址"));
            return;
        }
        active = new Session(network, url);
        active.start();
    }

    @Override public void pause() {
        if (active == null || active.paused) return;
        active.paused = true;
        active.disposePlayer();
    }

    @Override public void resume() {
        if (active != null && active.paused) active.start();
    }

    @Override public void release() {
        Session old = active;
        active = null;
        main.removeCallbacksAndMessages(null);
        if (old != null) old.disposePlayer();
    }

    // One startup budget across manifest detection, retries and buffering transitions.
    // After real output, only progress of the media clock renews the stall budget.
    static final class Deadline {
        private long previous, remaining, position;
        private boolean output, suspended;

        Deadline(long now) {
            previous = now;
            remaining = START_TIMEOUT_MS;
        }

        String tick(long now, boolean suppressed, boolean playing, long mediaPosition) {
            if (!suspended) remaining -= Math.max(0, now - previous);
            previous = now;
            suspended = suppressed;
            if (suppressed) return null;
            if (playing && (!output || mediaPosition != position)) {
                output = true;
                position = mediaPosition;
                remaining = STALL_TIMEOUT_MS;
            }
            if (remaining > 0) return null;
            return output ? "持续缓冲超时" : "开播超时";
        }
    }

    private final class Session {
        final Network network;
        final String url;
        Deadline deadline;
        boolean videoFrame, audioStarted, announced;
        final Runnable monitor = new Runnable() {
            @Override public void run() {
                if (active != Session.this || paused) return;
                if (!connected()) {
                    fail(NETWORK_CHANGED);
                    return;
                }
                ExoPlayer current = player;
                if (current != null) checkProgress(current);
                if (active == Session.this && !paused) main.postDelayed(this, 500);
            }
        };
        boolean paused;
        boolean hls;
        volatile ExoPlayer player;
        final Set<HttpURLConnection> requests = ConcurrentHashMap.newKeySet();

        Session(Network network, String url) {
            this.network = network;
            this.url = url;
            hls = isHls(Uri.parse(url));
        }

        boolean connected() {
            return network.equals(Node.wifi(context));
        }

        void start() {
            paused = false;
            deadline = new Deadline(SystemClock.elapsedRealtime());
            main.post(monitor);
            prepare();
        }

        void checkProgress(ExoPlayer owner) {
            if (owner != player || paused) return;
            boolean suppressed = owner.getPlaybackSuppressionReason() != Player.PLAYBACK_SUPPRESSION_REASON_NONE;
            boolean audioOnly = audioStarted && !owner.getCurrentTracks().containsType(C.TRACK_TYPE_VIDEO)
                    && owner.getCurrentTracks().isTypeSelected(C.TRACK_TYPE_AUDIO);
            boolean playing = !suppressed && owner.isPlaying() && (videoFrame || audioOnly);
            String failure = deadline.tick(SystemClock.elapsedRealtime(), suppressed, playing,
                    owner.getCurrentPosition());
            if (failure != null) {
                fail(failure);
            } else if (playing && !announced) {
                if (!connected()) { fail(NETWORK_CHANGED); return; }
                announced = true;
                listener.onPlaying();
            }
        }

        void prepare() {
            if (!connected()) {
                fail(NETWORK_CHANGED);
                return;
            }
            try {
                ExoPlayer owner = VsTvPlayback.builder(context)
                        .setLooper(Looper.getMainLooper())
                        .setAudioAttributes(AudioAttributes.DEFAULT, true)
                        .setHandleAudioBecomingNoisy(true)
                        .build();
                player = owner;
                videoFrame = audioStarted = announced = false;
                owner.setVideoSurfaceView(surface);
                owner.addAnalyticsListener(new AnalyticsListener() {
                    @Override public void onAudioPositionAdvancing(EventTime event, long startTimeMs) {
                        if (player != owner) return;
                        audioStarted = true;
                        checkProgress(owner);
                    }
                });
                owner.addListener(new Player.Listener() {
                    @Override public void onPlaybackStateChanged(int state) {
                        if (player != owner) return;
                        if (state == Player.STATE_BUFFERING) {
                            announced = false;
                            listener.onBuffering();
                        }
                        if (state == Player.STATE_ENDED) fail("播放已结束");
                    }
                    @Override public void onRenderedFirstFrame() {
                        if (player != owner) return;
                        videoFrame = true;
                        checkProgress(owner);
                    }
                    @Override public void onIsPlayingChanged(boolean playing) {
                        checkProgress(owner);
                    }
                    @Override public void onPlaybackSuppressionReasonChanged(int reason) {
                        checkProgress(owner);
                    }
                    @Override public void onPlayWhenReadyChanged(boolean ready, int reason) {
                        if (player != owner || ready || paused) return;
                        if (reason == Player.PLAY_WHEN_READY_CHANGE_REASON_AUDIO_FOCUS_LOSS ||
                                reason == Player.PLAY_WHEN_READY_CHANGE_REASON_AUDIO_BECOMING_NOISY)
                            fail(AUDIO_INTERRUPTED);
                    }
                    @Override public void onVideoSizeChanged(VideoSize size) {
                        if (player == owner && size.width > 0 && size.height > 0)
                            listener.onSize(size.width, size.height);
                    }
                    @Override public void onPlayerError(PlaybackException error) {
                        if (player == owner) fail(VsTvPlayback.error(error));
                    }
                });
                DataSource.Factory data = () -> new BoundSource(this, owner);
                MediaItem item = MediaItem.fromUri(url);
                MediaSource source = hls ? new HlsMediaSource.Factory(data).createMediaSource(item)
                        : new ProgressiveMediaSource.Factory(data).createMediaSource(item);
                owner.setMediaSource(source);
                if (player == owner) owner.prepare();
                if (player == owner) owner.play();
            } catch (RuntimeException e) {
                fail("无法启动播放器");
            }
        }

        // Some servers expose a playlist without any extension. Retry only the same URL,
        // only once, and keep the original startup deadline.
        void useHls(ExoPlayer owner) {
            main.post(() -> {
                if (player != owner || hls) return;
                disposePlayer();
                hls = true;
                main.post(monitor);
                prepare();
            });
        }

        void fail(String reason) {
            if (active != this || paused) return;
            String result = connected() ? reason : NETWORK_CHANGED;
            release();
            main.post(() -> listener.onFailure(result));
        }

        void disposePlayer() {
            main.removeCallbacks(monitor);
            ExoPlayer old = player;
            player = null;
            if (old == null) return;
            // Break blocked HTTP reads without doing network I/O on the UI thread.
            HttpURLConnection[] closing = requests.toArray(new HttpURLConnection[0]);
            if (closing.length > 0) {
                new Thread(() -> {
                    for (HttpURLConnection c : closing) {
                        try { c.disconnect(); } catch (RuntimeException ignored) {}
                    }
                }, "KankanLiveClose").start();
            }
            old.release();
        }
    }

    private static boolean isHls(Uri uri) {
        String path = uri.getPath();
        return path != null && path.toLowerCase(Locale.ROOT).endsWith(".m3u8");
    }

    /** Shared by manifest, media, initialization and HLS key requests. No local URI dispatch. */
    private static final class BoundSource extends BaseDataSource {
        private final Session session;
        private final ExoPlayer owner;
        private HttpURLConnection connection;
        private InputStream input;
        private Uri resolved;
        private long remaining;
        private boolean opened;

        BoundSource(Session session, ExoPlayer owner) {
            super(true);
            this.session = session;
            this.owner = owner;
        }

        private void check() throws IOException {
            if (session.player != owner || Thread.currentThread().isInterrupted() || !session.connected())
                throw new InterruptedIOException();
        }

        private HttpURLConnection connect(URL url, DataSpec spec) throws IOException {
            for (int redirects = 0; redirects <= 4; redirects++) {
                check();
                if (!Catalog.isPublicUrl(url.toString()) || url.getUserInfo() != null)
                    throw new IOException("Unsupported address");
                InetAddress[] addresses = session.network.getAllByName(url.getHost());
                if (addresses.length == 0) throw new IOException("No address");
                for (InetAddress ip : addresses)
                    if (!Catalog.isPublicAddress(ip)) throw new IOException("Not a public host");
                check();
                HttpURLConnection c = (HttpURLConnection) session.network.openConnection(url);
                session.requests.add(c);
                boolean accepted = false;
                try {
                    check();
                    c.setInstanceFollowRedirects(false);
                    c.setUseCaches(false);
                    c.setConnectTimeout(3500);
                    c.setReadTimeout(5000);
                    c.setRequestProperty("Accept-Encoding", "identity");
                    if (spec.position != 0 || spec.length != C.LENGTH_UNSET) {
                        String end = spec.length == C.LENGTH_UNSET ? ""
                                : Long.toString(Math.addExact(spec.position, spec.length - 1));
                        c.setRequestProperty("Range", "bytes=" + spec.position + "-" + end);
                    }
                    int status = c.getResponseCode();
                    if (status == 301 || status == 302 || status == 303 || status == 307 || status == 308) {
                        String next = c.getHeaderField("Location");
                        if (next == null) throw new IOException("Missing redirect");
                        url = new URL(url, next);
                        continue;
                    }
                    if (status != 200 && status != 206) throw new IOException("HTTP " + status);
                    check();
                    accepted = true;
                    return c;
                } finally {
                    if (!accepted) {
                        session.requests.remove(c);
                        c.disconnect();
                    }
                }
            }
            throw new IOException("Too many redirects");
        }

        @Override public long open(DataSpec spec) throws IOException {
            if (spec.httpMethod != DataSpec.HTTP_METHOD_GET || !Catalog.isPublicUrl(spec.uri.toString()))
                throw new IOException("Unsupported media request");
            transferInitializing(spec);
            try {
                connection = connect(new URL(spec.uri.toString()), spec);
                resolved = Uri.parse(connection.getURL().toString());
                long skip = connection.getResponseCode() == 200 ? spec.position : 0;
                long length = connection.getContentLengthLong();
                if (length >= 0 && skip > length) throw new EOFException();
                remaining = spec.length != C.LENGTH_UNSET ? spec.length
                        : length < 0 ? C.LENGTH_UNSET : length - skip;
                input = new BufferedInputStream(connection.getInputStream());
                if (skip > 0) {
                    byte[] scratch = new byte[8192];
                    while (skip > 0) {
                        check();
                        int read = input.read(scratch, 0, (int) Math.min(skip, scratch.length));
                        if (read < 0) throw new EOFException();
                        skip -= read;
                    }
                }
                if (!session.hls && spec.position == 0 && (isHls(resolved) || hasPlaylistHeader(input))) {
                    session.useHls(owner);
                    throw new IOException("HLS manifest");
                }
                opened = true;
                transferStarted(spec);
                return remaining;
            } catch (IOException | RuntimeException e) {
                close();
                if (e instanceof IOException) throw (IOException)e;
                throw new IOException("Invalid media request");
            }
        }

        private static boolean hasPlaylistHeader(InputStream input) throws IOException {
            input.mark(10);
            try {
                int first = input.read();
                if (first == 0xef && input.read() == 0xbb && input.read() == 0xbf) first = input.read();
                if (first != '#') return false;
                for (char c : "EXTM3U".toCharArray()) if (input.read() != c) return false;
                return true;
            } finally {
                input.reset();
            }
        }

        @Override public int read(byte[] buffer, int offset, int length) throws IOException {
            if (length == 0) return 0;
            if (remaining == 0) return C.RESULT_END_OF_INPUT;
            if (session.player != owner || Thread.currentThread().isInterrupted()) throw new InterruptedIOException();
            int size = remaining < 0 ? length : (int)Math.min(length, remaining);
            int count = input.read(buffer, offset, size);
            if (count < 0) return C.RESULT_END_OF_INPUT;
            if (remaining > 0) remaining -= count;
            bytesTransferred(count);
            return count;
        }

        @Override public Uri getUri() { return resolved; }

        @Override public Map<String, List<String>> getResponseHeaders() {
            if (connection == null) return Collections.emptyMap();
            Map<String, List<String>> headers = new LinkedHashMap<>(connection.getHeaderFields());
            headers.remove(null); // HTTP status line, not a response header
            return headers;
        }

        @Override public void close() {
            try {
                if (input != null) input.close();
            } catch (IOException ignored) {
            } finally {
                if (connection != null) {
                    session.requests.remove(connection);
                    connection.disconnect();
                }
                connection = null;
                input = null;
                resolved = null;
                if (opened) {
                    opened = false;
                    transferEnded();
                }
            }
        }
    }
}
