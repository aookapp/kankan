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
import androidx.media3.common.PlaybackException;
import androidx.media3.exoplayer.DefaultLoadControl;
import androidx.media3.exoplayer.DefaultRenderersFactory;
import androidx.media3.exoplayer.ExoPlayer;

final class VsTvPlayback {
    private VsTvPlayback() {}

    static ExoPlayer.Builder builder(Context app) {
        ActivityManager manager=app.getSystemService(ActivityManager.class);
        boolean small=manager!=null && (manager.isLowRamDevice() || manager.getMemoryClass()<=192);
        // Preserve the upstream start and rebuffer policy. Bound memory on small TV boxes.
        DefaultLoadControl.Builder buffer=new DefaultLoadControl.Builder()
            .setBufferDurationsMs(small?10000:60000,small?25000:120000,1500,
                    DefaultLoadControl.DEFAULT_BUFFER_FOR_PLAYBACK_AFTER_REBUFFER_MS)
            .setPrioritizeTimeOverSizeThresholds(false)
            .setTargetBufferBytes((small?20:48)*1024*1024)
            .setBackBuffer(0,false);
        DefaultRenderersFactory renderers=new DefaultRenderersFactory(app)
            .setExtensionRendererMode(DefaultRenderersFactory.EXTENSION_RENDERER_MODE_ON)
            .setEnableDecoderFallback(true);
        return new ExoPlayer.Builder(app,renderers).setLoadControl(buffer.build());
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
