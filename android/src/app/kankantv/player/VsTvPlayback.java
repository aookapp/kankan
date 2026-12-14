/*
 * SPDX-License-Identifier: MIT
 * Copyright (c) 2020-PRESENT yaoxieyoulei
 * Copyright (c) 2026 vesaaa (vstv fork)
 * Java adaptations from vesaaa/vstv v2.2.3; see player-deps/LICENSE-VSTV.txt.
 * Media3VideoPlayer.kt, VideoPlayerState.kt, PanelChannelNoSelectScreen.kt.
 */
package app.kankantv.player;

import android.app.ActivityManager;
import android.content.Context;
import android.os.Handler;
import androidx.media3.exoplayer.Renderer;
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector;
import androidx.media3.exoplayer.video.MediaCodecVideoRenderer;
import androidx.media3.exoplayer.video.VideoRendererEventListener;
import java.util.ArrayList;
import androidx.media3.common.PlaybackException;
import androidx.media3.common.audio.AudioProcessor;
import androidx.media3.exoplayer.DefaultLoadControl;
import androidx.media3.exoplayer.DefaultRenderersFactory;
import androidx.media3.exoplayer.ExoPlayer;
import androidx.media3.exoplayer.audio.AudioSink;
import androidx.media3.exoplayer.audio.DefaultAudioSink;

@androidx.annotation.OptIn(markerClass=androidx.media3.common.util.UnstableApi.class)
final class VsTvPlayback {
    private VsTvPlayback() {}

    static ExoPlayer.Builder builder(Context app) {
        return builder(app,new VideoDecode(VideoDecode.Mode.AUTO).picker());
    }

    static ExoPlayer.Builder builder(Context app, VideoDecode.Picker picker) {
        ActivityManager manager=app.getSystemService(ActivityManager.class);
        boolean small=manager!=null && (manager.isLowRamDevice() || manager.getMemoryClass()<=192);
        DefaultRenderersFactory renderers=new DefaultRenderersFactory(app){
            @Override protected void buildVideoRenderers(Context context,int extensionMode,
                    MediaCodecSelector selector,boolean fallback,Handler handler,
                    VideoRendererEventListener events,long joinMs,ArrayList<Renderer> out){
                // Rank the system decoders after the actual input format is known.
                MediaCodecVideoRenderer.Builder video=new MediaCodecVideoRenderer.Builder(context)
                    .setCodecAdapterFactory(getCodecAdapterFactory())
                    .setMediaCodecSelector(selector)
                    .setAllowedJoiningTimeMs(joinMs)
                    .setEnableDecoderFallback(fallback)
                    .setEventHandler(handler)
                    .setEventListener(events)
                    .setMaxDroppedFramesToNotify(MAX_DROPPED_VIDEO_FRAME_COUNT_TO_NOTIFY);
                Renderer platform=new VideoDecode.Renderer(video,context,picker);
                Renderer extra=VideoExtension.create(context,picker,platform,joinMs,handler,events,
                        MAX_DROPPED_VIDEO_FRAME_COUNT_TO_NOTIFY);
                if(extra!=null)out.add(extra);
                out.add(platform);
            }
            @Override protected AudioSink buildAudioSink(Context context,boolean floatOutput,
                                                         boolean outputParameters){
                return new DefaultAudioSink.Builder(context)
                    .setEnableFloatOutput(floatOutput)
                    .setEnableAudioOutputPlaybackParameters(outputParameters)
                    .setAudioProcessors(new AudioProcessor[]{new ChannelLeveler(context)})
                    .build();
            }
        }
            .setExtensionRendererMode(DefaultRenderersFactory.EXTENSION_RENDERER_MODE_ON)
            .setEnableDecoderFallback(true);
        return new ExoPlayer.Builder(app,renderers).setLoadControl(liveBuffer(small));
    }

    static DefaultLoadControl liveBuffer(boolean small) {
        // Separate initial tuning from underrun recovery. Keep memory caps on older TVs
        // and allow longer forward buffering when the stream's live window permits it.
        return new DefaultLoadControl.Builder()
            .setBufferDurationsMs(small?12000:20000,small?24000:45000,1500,small?3500:5000)
            .setPrioritizeTimeOverSizeThresholds(false)
            .setTargetBufferBytes((small?20:48)*1024*1024)
            .setBackBuffer(0,false)
            .build();
    }

    // Map standard Media3 codes rather than exposing provider URLs in player errors.
    static String error(PlaybackException failure) {
        int code=failure.errorCode;
        if(code==PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT ||
           code==PlaybackException.ERROR_CODE_TIMEOUT)return "加载超时，请切换线路";
        if(code>=4000 && code<5000)return "设备解码失败，请切换线路";
        if(code>=3000 && code<4000)return "节目格式无法解析";
        if(code>=2000 && code<3000)return "线路无法连接，请稍后重试";
        if(code>=5000 && code<6000)return "设备音频输出异常";
        return "播放失败（"+code+"）";
    }

    /** Debounce the most recent channel number, capped at four digits. */
    static long confirmDelay(int digits){return Math.max(0,4-digits)*1000L;}
}
