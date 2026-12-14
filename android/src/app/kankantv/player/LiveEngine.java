package app.kankantv.player;

import android.content.Context;
import android.net.Network;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.view.SurfaceView;
import android.view.TextureView;
import android.view.View;
import androidx.media3.common.AudioAttributes;
import androidx.media3.common.C;
import androidx.media3.common.Format;
import androidx.media3.common.MediaItem;
import androidx.media3.common.PlaybackException;
import androidx.media3.common.Player;
import androidx.media3.common.Timeline;
import androidx.media3.common.VideoSize;
import androidx.media3.common.Tracks;
import androidx.media3.common.text.Cue;
import androidx.media3.common.text.CueGroup;
import androidx.media3.exoplayer.DecoderReuseEvaluation;
import androidx.media3.datasource.BaseDataSource;
import androidx.media3.datasource.DataSource;
import androidx.media3.datasource.DataSpec;
import androidx.media3.datasource.HttpDataSource;
import androidx.media3.exoplayer.DecoderCounters;
import androidx.media3.exoplayer.ExoPlayer;
import androidx.media3.exoplayer.analytics.AnalyticsListener;
import androidx.media3.exoplayer.hls.HlsMediaSource;
import androidx.media3.exoplayer.rtsp.RtspMediaSource;
import androidx.media3.exoplayer.source.MediaSource;
import androidx.media3.exoplayer.source.ProgressiveMediaSource;
import java.io.BufferedInputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.io.InterruptedIOException;
import java.net.HttpURLConnection;
import java.net.InetAddress;
import java.net.MalformedURLException;
import java.net.ProtocolException;
import java.net.SocketException;
import java.net.SocketTimeoutException;
import java.net.URL;
import javax.net.ssl.SSLException;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/** One explicitly selected stream. Public methods and listener callbacks run on the main thread. */
@androidx.annotation.OptIn(markerClass=androidx.media3.common.util.UnstableApi.class)
public final class LiveEngine implements LiveSession {
    public interface Listener {
        void onPlaying();
        default void onPlaying(boolean video){onPlaying();}
        void onBuffering();
        void onFailure(String reason);
        void onSize(int width, int height);
        default void onSize(int width,int height,float pixelRatio){onSize(width,height);}
        default void onVideoFormat(String description){}
        default void onVideoDecoder(boolean software){}
        default void onVideoDecoder(boolean software,boolean extension){onVideoDecoder(software);}
        default void onSlowDecode(boolean automatic){}
        default void onDecoderReset(){}
        default View replaceDecoderOutput(View previous){return previous;}
        default void onLegacyUhd(){}
        default void onQualityAvailable(boolean available){}
        default void onCaptions(CaptionTracks captions){}
        default void onCues(List<Cue> cues){}
    }

    public static final String NETWORK_CHANGED = "网络已切换或断开";
    public static final String AUDIO_INTERRUPTED = "音频播放已中断";
    public static final String LIVE_INTERRUPTED = "直播信号中断";
    public static final String FINISHED = "播放已结束";
    public static final String ACCESS_DENIED = "当前线路无访问权限";
    public static final String INVALID_SOURCE = "线路地址或内容无效";
    static final int DEFAULT_START_SECONDS=5;
    static boolean validTimeout(int value){return value==5 || value==10 || value==15 || value==20;}
    static int startupSeconds(Context c){
        int value;
        try{value=Node.prefs(c).getInt("lineTimeoutSeconds",DEFAULT_START_SECONDS);}
        catch(ClassCastException invalid){return DEFAULT_START_SECONDS;}
        return validTimeout(value)?value:DEFAULT_START_SECONDS;
    }
    private static final long STALL_TIMEOUT_MS = 12000;
    private static final long STALL_NOTICE_MS = 1500;
    private final Context context;
    private View surface;
    private final Listener listener;
    private final Handler main = new Handler(Looper.getMainLooper());
    private Session active;
    private final VideoDecode decode;
    private Deadline nextBudget;

    public LiveEngine(Context c, View surface, Listener listener) {
        this(c,surface,listener,new VideoDecode(VideoDecode.Mode.AUTO),null);
    }

    LiveEngine(Context c,View surface,Listener listener,VideoDecode decode,Deadline budget) {
        this.decode=decode;
        nextBudget=budget;
        if(!(surface instanceof SurfaceView) && !(surface instanceof TextureView))
            throw new IllegalArgumentException("Missing video output");
        context = c.getApplicationContext();
        this.surface = surface;
        this.listener = listener;
    }

    // The affected overlay path handles both HLG and SDR UHD HEVC. Some streams
    // only report their coded dimensions once the first decoded size is known.
    static boolean legacyUhd(Format format,int sdk){
        return format!=null && legacyUhd(format,sdk,format.width,format.height);
    }
    static boolean legacyUhd(Format format,int sdk,int width,int height){
        return sdk>=26 && sdk<=27 && format!=null && "video/hevc".equals(format.sampleMimeType)
                && Math.min(width,height)>=2160 && Math.max(width,height)>=3840;
    }

    @Override public void play(String url) {
        play(null, url);
    }

    @Override public void play(Catalog.Entry item) {
        play(item, item.url);
    }

    private void play(Catalog.Entry item, String url) {
        release();
        Network network = Node.viewNetwork(context);
        if (network == null || (item == null && !Catalog.isPublicUrl(url)) ||
                !CarrierMedia.allowed(context, network, item, url)) {
            main.post(() -> listener.onFailure(network == null ? NETWORK_CHANGED : "不支持的播放地址"));
            return;
        }
        InetAddress peer = null;
        if ("rtsp".equalsIgnoreCase(Uri.parse(url).getScheme())) {
            peer = RtspSockets.endpoint(url);
            if (item == null || item.operator == null || item.operator.isEmpty() || peer == null ||
                    !CarrierMedia.addressAllowed(item, url, peer)) {
                main.post(() -> listener.onFailure("不支持的播放地址"));
                return;
            }
        }
        active = new Session(network, item, url, peer);
        active.start();
    }

    @Override public void caption(String id){
        Session s=active;
        if(s==null || s.paused || s.player==null || s.restarting)return;
        s.updateCaptions(s.player);
    }

    @Override public void quality(StreamQuality quality) {
        Session current=active;
        ExoPlayer owner=current==null?null:current.player;
        if(owner!=null&&StreamQuality.available(owner.getCurrentTracks())){
            current.economize=false;
            quality.apply(owner);
        }
    }

    @Override public void pause() {
        if (active == null || active.paused) return;
        active.paused = true;
        active.disposePlayer();
    }

    @Override public void resume() {
        if (active != null && active.paused) {
            active.deadline=null;
            active.start();
        }
    }

    @Override public void release() {
        Session old = active;
        active = null;
        main.removeCallbacksAndMessages(null);
        if (old != null) old.disposePlayer();
    }

    // A media clock can keep moving when only audio is advancing. Only trust a
    // video counter after seeing it advance on this decoder and this format.
    // Sparse video, audio-only streams and unsupported counters use the clock.
    static final class VideoProgress {
        private DecoderCounters decoder;
        private Format format;
        private int previous;
        private boolean reliable;

        int sample(DecoderCounters counters, Format current) {
            if (counters == null || current == null || !(current.frameRate >= 10f)) {
                reset();
                return -1;
            }
            counters.ensureUpdated();
            int count = counters.renderedOutputBufferCount;
            if (decoder != counters || format != current || count < previous || count <= 0) {
                decoder = counters;
                format = current;
                reliable = false;
            } else if (previous > 0 && count > previous) {
                reliable = true;
            }
            previous = count;
            return reliable ? count : -1;
        }

        void reset() {
            decoder = null;
            format = null;
            previous = 0;
            reliable = false;
        }
    }

    // Manifest detection, retries and a live-window recovery share a single
    // budget. Re-entering READY without output cannot buy another six seconds.
    static final class Deadline {
        private long previous, remaining, position;
        private boolean output, suspended, advanced, retriedLiveWindow;
        private int frames = -1;

        Deadline(long now){this(now,DEFAULT_START_SECONDS);}
        Deadline(long now,int seconds){
            previous=now;
            remaining=1000L*(validTimeout(seconds)?seconds:DEFAULT_START_SECONDS);
        }
        boolean started(){return output;}
        boolean expiredBeforeStart(long now){
            return !output && !suspended && now-previous>=remaining;
        }

        String tick(long now, boolean suppressed, boolean playing, long mediaPosition) {
            return tick(now, suppressed, playing, mediaPosition, -1);
        }

        String tick(long now, boolean suppressed, boolean playing, long mediaPosition, int rendered) {
            advanced = false;
            if (!suspended) remaining -= Math.max(0, now - previous);
            previous = now;
            suspended = suppressed;
            if (suppressed) return null;
            if (remaining <= 0) return output ? "持续缓冲超时" : "开播超时";
            if (!playing) return null;
            advanced = !output || (rendered > 0 && frames > 0
                    ? rendered != frames : mediaPosition != position);
            frames = rendered;
            position = mediaPosition;
            if (advanced) {
                output = true;
                remaining = STALL_TIMEOUT_MS;
            }
            return null;
        }

        boolean stalling() {
            return output && !suspended && remaining <= STALL_TIMEOUT_MS - STALL_NOTICE_MS;
        }

        long nextCheckMs() {
            return suspended ? 500 : Math.max(1, Math.min(500, remaining));
        }

        boolean retryLiveWindow(int code) {
            if (code != PlaybackException.ERROR_CODE_BEHIND_LIVE_WINDOW ||
                    retriedLiveWindow || remaining <= 0) return false;
            retriedLiveWindow = true;
            return true;
        }
    }

    /** One stream per session. A sliding playlist may become static at ENDLIST. */
    static final class LiveEnd {
        private final Timeline.Window window = new Timeline.Window();
        private boolean wasLive, indefinite;

        void observe(Timeline timeline, int index) {
            if (index < 0 || index >= timeline.getWindowCount()) return;
            timeline.getWindow(index, window);
            if (window.isPlaceholder) return;
            wasLive |= window.isLive() || window.isDynamic;
            // Unknown duration alone is common during VOD preparation. Only
            // accept it on a non-seekable continuous transport, never by suffix.
            indefinite = !window.isSeekable && window.durationUs == C.TIME_UNSET;
        }

        boolean canResume(boolean played, boolean continuous) {
            return played && (wasLive || (indefinite && continuous));
        }

        String ended(boolean played, boolean continuous) {
            return canResume(played, continuous) ? LIVE_INTERRUPTED : FINISHED;
        }

        String timeout(String failure, boolean played, boolean continuous) {
            return canResume(played, continuous) ? LIVE_INTERRUPTED : failure;
        }

        String error(PlaybackException error, boolean played, boolean continuous) {
            int code = error.errorCode;
            switch (code) {
                case PlaybackException.ERROR_CODE_PERMISSION_DENIED:
                case PlaybackException.ERROR_CODE_AUTHENTICATION_EXPIRED:
                case PlaybackException.ERROR_CODE_PREMIUM_ACCOUNT_REQUIRED:
                case PlaybackException.ERROR_CODE_PARENTAL_CONTROL_RESTRICTED:
                case PlaybackException.ERROR_CODE_NOT_AVAILABLE_IN_REGION:
                case PlaybackException.ERROR_CODE_IO_NO_PERMISSION:
                case PlaybackException.ERROR_CODE_IO_CLEARTEXT_NOT_PERMITTED:
                    return ACCESS_DENIED;
                case PlaybackException.ERROR_CODE_IO_INVALID_HTTP_CONTENT_TYPE:
                case PlaybackException.ERROR_CODE_IO_FILE_NOT_FOUND:
                case PlaybackException.ERROR_CODE_IO_READ_POSITION_OUT_OF_RANGE:
                    return INVALID_SOURCE;
                case PlaybackException.ERROR_CODE_BEHIND_LIVE_WINDOW:
                    return canResume(played, continuous) ? LIVE_INTERRUPTED : VsTvPlayback.error(error);
            }
            boolean transientIo = code == PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED ||
                    code == PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT;
            // Do not reclassify decoder, DRM, audio or format errors by nested IO causes.
            if (!transientIo && code != PlaybackException.ERROR_CODE_IO_UNSPECIFIED &&
                    code != PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS &&
                    code != PlaybackException.ERROR_CODE_TIMEOUT) return VsTvPlayback.error(error);
            Throwable cause = error.getCause();
            for (int depth = 0; cause != null && depth < 12; depth++, cause = cause.getCause()) {
                if (cause instanceof SecurityException) return ACCESS_DENIED;
                if (cause instanceof SSLException) return "无法建立安全连接";
                if (cause instanceof NonPublicAddress) return "当前网络返回了非公网地址";
                if (cause instanceof RejectedRequest || cause instanceof MalformedURLException) return INVALID_SOURCE;
                if (cause instanceof HttpDataSource.InvalidResponseCodeException) {
                    int status = ((HttpDataSource.InvalidResponseCodeException) cause).responseCode;
                    if (status == 401 || status == 403 || status == 407 || status == 451) return ACCESS_DENIED;
                    if (status == 429) return "当前线路请求过于频繁";
                    if (status != 408 && status != 500 && status != 502 && status != 503 && status != 504)
                        return INVALID_SOURCE;
                    transientIo = true;
                }
                if (cause instanceof SocketTimeoutException || cause instanceof SocketException ||
                        cause instanceof EOFException) transientIo = true;
            }
            if (code == PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS && !transientIo) return INVALID_SOURCE;
            return transientIo && canResume(played, continuous) ? LIVE_INTERRUPTED : VsTvPlayback.error(error);
        }
    }

    /** Policy/URL failures must not be confused with a temporary transport failure. */
    private static final class RejectedRequest extends IOException {}
    private static final class NonPublicAddress extends IOException {}

    private final class Session {
        final Network network;
        final Catalog.Entry entry;
        final String url;
        final InetAddress rtspPeer;
        RtspSockets rtspSockets;
        final VideoProgress videoProgress = new VideoProgress();
        final VideoDecode.FirstFrame firstFrame=new VideoDecode.FirstFrame();
        final VideoDecode.Pace pace=new VideoDecode.Pace();
        boolean slowHandled,economize;
        VideoDecode.Picker picker;
        String videoDecoder,lastDecoder;
        boolean extensionSurface;
        boolean restarting;
        Deadline deadline;
        LiveEnd end;
        volatile boolean continuous;
        boolean videoFrame, audioStarted, announced, buffering;
        final Runnable monitor = new Runnable() {
            @Override public void run() {
                if (active != Session.this || paused) return;
                if (!connected()) {
                    fail(NETWORK_CHANGED);
                    return;
                }
                ExoPlayer current = player;
                if (current != null) checkProgress(current);
                if (active == Session.this && !paused && !restarting) main.postDelayed(this, deadline.nextCheckMs());
            }
        };
        boolean paused;
        boolean hls;
        volatile ExoPlayer player;
        final Set<HttpURLConnection> requests = Collections.newSetFromMap(new ConcurrentHashMap<HttpURLConnection,Boolean>());

        Session(Network network, Catalog.Entry entry, String url, InetAddress rtspPeer) {
            this.network = network;
            this.entry = entry;
            this.url = url;
            this.rtspPeer = rtspPeer;
            hls = isHls(Uri.parse(url));
        }

        boolean connected() {
            return network.equals(Node.viewNetwork(context)) && (entry == null || entry.operator == null ||
                    Regional.accepts(context, network, entry.operator));
        }

        boolean allowsHttp(String target) {
            return (target.regionMatches(true, 0, "http://", 0, 7) ||
                    target.regionMatches(true, 0, "https://", 0, 8)) &&
                    CarrierMedia.allowed(context, network, entry, target);
        }

        void start() {
            paused = false;
            restarting=false;
            buffering = false;
            // A decoder retry during startup shares the current line's budget.
            // Resuming an explicit pause or recovering after output gets a new one.
            if(deadline==null || deadline.started()){
                deadline=nextBudget!=null?nextBudget:new Deadline(SystemClock.elapsedRealtime(),startupSeconds(context));
                nextBudget=null;
            }
            if(deadline.expiredBeforeStart(SystemClock.elapsedRealtime())){fail("开播超时");return;}
            end = new LiveEnd();
            continuous = rtspPeer != null;
            main.post(monitor);
            prepare();
        }

        void checkProgress(ExoPlayer owner) {
            if (owner != player || paused || restarting) return;
            boolean suppressed = owner.getPlaybackSuppressionReason() != Player.PLAYBACK_SUPPRESSION_REASON_NONE;
            boolean audioOnly = !videoFrame && audioStarted && !owner.getCurrentTracks().containsType(C.TRACK_TYPE_VIDEO)
                    && owner.getCurrentTracks().isTypeSelected(C.TRACK_TYPE_AUDIO);
            boolean playing = !suppressed && owner.isPlaying() && (videoFrame || audioOnly);
            int frames = playing && videoFrame ? videoProgress.sample(
                    owner.getVideoDecoderCounters(), owner.getVideoFormat()) : -1;
            long now=SystemClock.elapsedRealtime();
            if(!videoFrame && !decode.retried() && firstFrame.missing(now,
                    !suppressed && owner.isPlaying() && videoDecoder!=null
                    && owner.getCurrentTracks().isTypeSelected(C.TRACK_TYPE_VIDEO),
                    videoFrame,owner.getVideoDecoderCounters())
                    && tryAlternate(owner,owner.getVideoFormat(),null))return;
            if(!slowHandled && Boolean.TRUE.equals(picker.actual(videoDecoder))
                    && pace.slow(now,playing && videoFrame,owner.getVideoFormat(),owner.getVideoDecoderCounters())){
                slowHandled=true;
                boolean automatic=decode.preference==VideoDecode.Mode.AUTO;
                if(automatic && StreamQuality.get(context)==StreamQuality.AUTO
                        && StreamQuality.canEconomize(owner.getCurrentTracks())){
                    economize=true;
                    StreamQuality.ECONOMY.apply(owner);
                }else listener.onSlowDecode(automatic);
                if(player!=owner)return;
            }
            String failure = deadline.tick(now, suppressed, playing,
                    owner.getCurrentPosition(), frames);
            if (failure != null) {
                fail(end.timeout(failure, deadline.output, continuous));
            } else if (deadline.stalling()) {
                notifyBuffering();
            } else if (deadline.advanced && !announced) {
                if (!connected()) { fail(NETWORK_CHANGED); return; }
                announced = true;
                buffering = false;
                listener.onPlaying(videoFrame);
            }
        }

        // Remain on the same source, network and output. Do not charge a line
        // failure or open a second decoder while the current one is retiring.
        boolean tryAlternate(ExoPlayer owner,Format format,PlaybackException error){
            if(player!=owner || paused || restarting || deadline.expiredBeforeStart(SystemClock.elapsedRealtime())
                    || !connected())return false;
            if(!(error!=null && decode.tryInitAlternative(error))
                    && !decode.tryAlternate(picker,lastDecoder,format))return false;
            restarting=true;
            main.removeCallbacks(monitor);
            listener.onDecoderReset();
            listener.onCues(Collections.emptyList());
            notifyBuffering();
            main.post(()->{
                if(active!=this || player!=owner || paused)return;
                disposePlayer();
                start();
            });
            return true;
        }

        void notifyBuffering() {
            if (buffering) return;
            announced = false;
            buffering = true;
            listener.onBuffering();
        }

        void resetOutput() {
            videoProgress.reset();
            pace.reset();
            firstFrame.reset();
            videoFrame = audioStarted = announced = false;
        }

        void updateCaptions(ExoPlayer owner){
            if(player!=owner || paused || restarting)return;
            CaptionTracks tracks=CaptionTracks.read(context,entry==null?null:entry.id,owner.getCurrentTracks());
            listener.onCaptions(tracks);
            if(player==owner)tracks.apply(owner);
        }

        void prepare() {
            if (!connected()) {
                fail(NETWORK_CHANGED);
                return;
            }
            try {
                picker=decode.picker();
                videoDecoder=lastDecoder=null;
                ExoPlayer owner = VsTvPlayback.builder(context,picker)
                        .setLooper(Looper.getMainLooper())
                        .setAudioAttributes(AudioAttributes.DEFAULT, true)
                        .setHandleAudioBecomingNoisy(true)
                        .build();
                player = owner;
                resetOutput();
                if(surface instanceof TextureView){
                    if(surface.isAttachedToWindow() && !surface.isHardwareAccelerated()){
                        fail("无法启动播放器");
                        return;
                    }
                    owner.setVideoTextureView((TextureView)surface);
                }else owner.setVideoSurfaceView((SurfaceView)surface);
                owner.addAnalyticsListener(new AnalyticsListener() {
                    @Override public void onVideoDecoderInitialized(EventTime event,String decoderName,
                            long initializedMs,long durationMs){
                        if(player!=owner || restarting)return;
                        videoDecoder=lastDecoder=decoderName;
                        extensionSurface|=VideoExtension.active(decoderName);
                        firstFrame.reset();
                        Boolean software=picker.actual(decoderName);
                        if(software!=null)listener.onVideoDecoder(software,VideoExtension.active(decoderName));
                        else listener.onDecoderReset();
                    }
                    @Override public void onVideoDecoderReleased(EventTime event,String decoderName){
                        if(player!=owner || restarting || !decoderName.equals(videoDecoder))return;
                        videoDecoder=null;
                        firstFrame.reset();
                        listener.onDecoderReset();
                    }
                    @Override public void onVideoInputFormatChanged(EventTime event,Format format,
                            DecoderReuseEvaluation reuse){
                        if(player!=owner)return;
                        listener.onVideoFormat(StreamQuality.describe(format));
                        if(surface instanceof SurfaceView && legacyUhd(format,android.os.Build.VERSION.SDK_INT))
                            listener.onLegacyUhd();
                    }
                    @Override public void onAudioPositionAdvancing(EventTime event, long startTimeMs) {
                        if (player != owner) return;
                        audioStarted = true;
                        checkProgress(owner);
                    }
                });
                owner.addListener(new Player.Listener() {
                    @Override public void onTimelineChanged(Timeline timeline, int reason) {
                        if (player == owner) end.observe(timeline, owner.getCurrentMediaItemIndex());
                    }
                    @Override public void onPlaybackStateChanged(int state) {
                        if (player != owner) return;
                        if (state == Player.STATE_BUFFERING) notifyBuffering();
                        if (state == Player.STATE_ENDED) {
                            end.observe(owner.getCurrentTimeline(), owner.getCurrentMediaItemIndex());
                            fail(owner.getPlaybackSuppressionReason() == Player.PLAYBACK_SUPPRESSION_REASON_TRANSIENT_AUDIO_FOCUS_LOSS
                                    ? AUDIO_INTERRUPTED : end.ended(deadline.output, continuous));
                        }
                    }
                    @Override public void onRenderedFirstFrame() {
                        if (player != owner || restarting) return;
                        videoFrame = true;
                        // A recreated output can produce a new first frame without leaving PLAYING.
                        if (announced && owner.isPlaying()) listener.onPlaying(true);
                        else checkProgress(owner);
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
                    @Override public void onCues(CueGroup group) {
                        if(player==owner && !paused && !restarting)listener.onCues(group.cues);
                    }
                    @Override public void onTracksChanged(Tracks tracks) {
                        if(player!=owner)return;
                        boolean available=StreamQuality.available(tracks);
                        listener.onQualityAvailable(available);
                        if(player==owner)(economize?StreamQuality.ECONOMY:StreamQuality.get(context)).apply(owner);
                        updateCaptions(owner);
                    }
                    @Override public void onVideoSizeChanged(VideoSize size) {
                        if (player != owner || size.width <= 0 || size.height <= 0) return;
                        if(surface instanceof SurfaceView && legacyUhd(owner.getVideoFormat(),
                                android.os.Build.VERSION.SDK_INT,size.width,size.height))
                            listener.onLegacyUhd();
                        listener.onSize(size.width, size.height, size.pixelWidthHeightRatio);
                    }
                    @Override public void onPlayerError(PlaybackException error) {
                        if (player != owner || restarting) return;
                        if (owner.getPlaybackSuppressionReason() == Player.PLAYBACK_SUPPRESSION_REASON_TRANSIENT_AUDIO_FOCUS_LOSS) {
                            fail(AUDIO_INTERRUPTED);
                            return;
                        }
                        Format failedVideo=VideoDecode.videoFailure(error);
                        if(failedVideo!=null && tryAlternate(owner,failedVideo,error))return;
                        if (!hls || !deadline.retryLiveWindow(error.errorCode)) {
                            fail(end.error(error, deadline.output, continuous));
                            return;
                        }
                        // The playlist slid past the current position. Reuse the
                        // player, bound data source and deadline, once per tune.
                        resetOutput();
                        notifyBuffering();
                        if (player != owner || paused) return;
                        if (!connected()) { fail(NETWORK_CHANGED); return; }
                        try {
                            owner.seekToDefaultPosition();
                            if (player == owner) owner.prepare();
                        } catch (RuntimeException ignored) {
                            if (player == owner) fail(end.error(error, deadline.output, continuous));
                        }
                    }
                });
                MediaItem item = MediaItem.fromUri(url);
                MediaSource source;
                if (rtspPeer != null) {
                    rtspSockets = new RtspSockets(network, rtspPeer,
                            () -> player == owner && connected() && CarrierMedia.addressAllowed(entry, url, rtspPeer));
                    source = new RtspMediaSource.Factory().setForceUseRtpTcp(true)
                            .setSocketFactory(rtspSockets).createMediaSource(item);
                } else {
                    DataSource.Factory data = () -> new BoundSource(this, owner);
                    source = hls ? new HlsMediaSource.Factory(data).createMediaSource(item)
                            : new ProgressiveMediaSource.Factory(data).createMediaSource(item);
                }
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
                continuous = false;
                end = new LiveEnd();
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
            // Break blocked connects and reads without doing network I/O on the UI thread.
            HttpURLConnection[] closing = requests.toArray(new HttpURLConnection[0]);
            RtspSockets sockets = rtspSockets;
            rtspSockets = null;
            if (closing.length > 0 || sockets != null) {
                new Thread(() -> {
                    if (sockets != null) sockets.close();
                    for (HttpURLConnection c : closing) {
                        try { c.disconnect(); } catch (RuntimeException ignored) {}
                    }
                }, "KankanLiveClose").start();
            }
            old.release();
            if(extensionSurface){
                extensionSurface=false;
                surface=listener.replaceDecoderOutput(surface);
            }
        }
    }

    private static boolean isHls(Uri uri) {
        String path = uri.getPath();
        return path != null && path.toLowerCase(Locale.ROOT).endsWith(".m3u8");
    }

    // Distinguish a short read from a clean EOF. Some HTTP stacks report a
    // broken chunk boundary as ProtocolException instead of EOFException.
    static int readMedia(InputStream input, byte[] buffer, int offset, int size, long remaining)
            throws IOException {
        int count;
        try {
            count = input.read(buffer, offset, size);
        } catch (ProtocolException truncated) {
            EOFException failure = new EOFException("Interrupted media transfer");
            failure.initCause(truncated);
            throw failure;
        }
        if (count < 0 && remaining > 0) throw new EOFException("Truncated media body");
        return count;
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
            Playback.Hops hops = new Playback.Hops();
            for (int redirects = 0; redirects <= 4; redirects++) {
                check();
                if (!hops.visit(url) || url.getUserInfo() != null || !session.allowsHttp(url.toString()))
                    throw new RejectedRequest();
                InetAddress[] addresses = session.network.getAllByName(url.getHost());
                if (addresses.length == 0) throw new IOException("No address");
                for (InetAddress ip : addresses)
                    if (!CarrierMedia.addressAllowed(session.entry, url.toString(), ip))
                        throw new NonPublicAddress();
                check();
                HttpURLConnection c = (HttpURLConnection) session.network.openConnection(url);
                session.requests.add(c);
                boolean accepted = false;
                try {
                    check();
                    c.setInstanceFollowRedirects(false);
                    c.setUseCaches(false);
                    c.setConnectTimeout(3500);
                    c.setReadTimeout(8000);
                    c.setRequestProperty("Accept-Encoding", "identity");
                    if (spec.position != 0 || spec.length != C.LENGTH_UNSET) {
                        if (spec.length != C.LENGTH_UNSET && (spec.length < 1 ||
                                spec.position > Long.MAX_VALUE - (spec.length - 1)))
                            throw new RejectedRequest();
                        String end = spec.length == C.LENGTH_UNSET ? ""
                                : Long.toString(spec.position + (spec.length - 1));
                        c.setRequestProperty("Range", "bytes=" + spec.position + "-" + end);
                    }
                    int status = c.getResponseCode();
                    if (status == 301 || status == 302 || status == 303 || status == 307 || status == 308) {
                        String next = c.getHeaderField("Location");
                        if (next == null) throw new RejectedRequest();
                        url = new URL(url, next);
                        continue;
                    }
                    if (status != 200 && status != 206) {
                        throw new HttpDataSource.InvalidResponseCodeException(status, null, null,
                                Collections.emptyMap(), spec, new byte[0]);
                    }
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
            throw new RejectedRequest();
        }

        @Override public long open(DataSpec spec) throws IOException {
            if (spec.httpMethod != DataSpec.HTTP_METHOD_GET || !session.allowsHttp(spec.uri.toString()))
                throw new RejectedRequest();
            transferInitializing(spec);
            try {
                connection = connect(new URL(spec.uri.toString()), spec);
                resolved = Uri.parse(connection.getURL().toString());
                long skip = connection.getResponseCode() == 200 ? spec.position : 0;
                long length = android.os.Build.VERSION.SDK_INT>=24?connection.getContentLengthLong():connection.getContentLength();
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
                if (!session.hls && spec.position == 0 && session.player == owner)
                    session.continuous = length < 0 && spec.length == C.LENGTH_UNSET;
                opened = true;
                transferStarted(spec);
                return remaining;
            } catch (IOException | RuntimeException e) {
                close();
                if (e instanceof IOException) throw (IOException)e;
                if (e instanceof SecurityException) throw new IOException(new SecurityException());
                throw new RejectedRequest();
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
            int count = readMedia(input, buffer, offset, size, remaining);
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
