package app.kankantv.player;

import androidx.media3.common.C;
import androidx.media3.common.Format;
import androidx.media3.common.MediaItem;
import androidx.media3.common.PlaybackException;
import androidx.media3.exoplayer.DecoderCounters;
import androidx.media3.exoplayer.DefaultLoadControl;
import androidx.media3.exoplayer.LoadControl;
import androidx.media3.exoplayer.analytics.PlayerId;
import androidx.media3.exoplayer.source.MediaSource;
import androidx.media3.exoplayer.source.SinglePeriodTimeline;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk={30,35})
public class LiveBufferTest {
    private static LoadControl.Parameters media(int bufferedMs, boolean rebuffering) {
        MediaItem item = MediaItem.fromUri("https://example.org/live.m3u8");
        SinglePeriodTimeline timeline = new SinglePeriodTimeline(C.TIME_UNSET, true, true, true, null, item);
        MediaSource.MediaPeriodId period = new MediaSource.MediaPeriodId(timeline.getUidOfPeriod(0));
        return new LoadControl.Parameters(PlayerId.UNSET, timeline, period, 0, bufferedMs * 1000L,
                1f, true, rebuffering, C.TIME_UNSET, C.TIME_UNSET);
    }

    @Test public void actualMedia3StreamingThresholdsAndForwardBufferBound() {
        for (boolean small : new boolean[]{true, false}) {
            int min = small ? 12000 : 20000, max = small ? 24000 : 45000;
            int rebuffer = small ? 3500 : 5000;
            DefaultLoadControl buffer = VsTvPlayback.liveBuffer(small);
            buffer.onPrepared(PlayerId.UNSET);
            try {
                assertEquals(0, buffer.getBackBufferDurationUs(PlayerId.UNSET));
                assertFalse(buffer.shouldStartPlayback(media(1499, false)));
                assertTrue(buffer.shouldStartPlayback(media(1500, false)));
                assertFalse(buffer.shouldStartPlayback(media(rebuffer - 1, true)));
                assertTrue(buffer.shouldStartPlayback(media(rebuffer, true)));
                assertTrue(buffer.shouldContinueLoading(media(0, false)));
                assertTrue(buffer.shouldContinueLoading(media(max - 1, false)));
                assertFalse(buffer.shouldContinueLoading(media(max, false)));
                assertFalse(buffer.shouldContinueLoading(media(min + 1, false)));
                assertTrue(buffer.shouldContinueLoading(media(min - 1, false)));
            } finally {
                buffer.onReleased(PlayerId.UNSET);
            }
        }
    }

    @Test public void liveWindowRecoveryIsSingleUseAndKeepsOriginalBudget() {
        LiveEngine.Deadline start = new LiveEngine.Deadline(0,10);
        assertNull(start.tick(9900, false, false, 0));
        assertEquals(100, start.nextCheckMs());
        assertFalse(start.retryLiveWindow(PlaybackException.ERROR_CODE_TIMEOUT));
        assertTrue(start.retryLiveWindow(PlaybackException.ERROR_CODE_BEHIND_LIVE_WINDOW));
        assertFalse(start.retryLiveWindow(PlaybackException.ERROR_CODE_BEHIND_LIVE_WINDOW));
        assertEquals("开播超时", start.tick(10001, false, true, 1));

        LiveEngine.Deadline live = new LiveEngine.Deadline(0);
        assertNull(live.tick(1000, false, true, 100));
        assertNull(live.tick(12999, false, false, 500));
        assertTrue(live.retryLiveWindow(PlaybackException.ERROR_CODE_BEHIND_LIVE_WINDOW));
        assertEquals("持续缓冲超时", live.tick(13000, false, false, 500));
    }

    @Test public void tenSecondHiccupRecoversWhenFramesResumeWithinStallBudget() {
        LiveEngine.Deadline live = new LiveEngine.Deadline(0,10);
        assertNull(live.tick(9500, false, true, 0, 10));
        assertNull(live.tick(16500, false, false, 0));
        assertTrue(live.stalling());
        assertNull(live.tick(19500, false, true, 20, 11));
        assertFalse(live.stalling());
        assertNull(live.tick(31499, false, false, 20));
        assertEquals("持续缓冲超时", live.tick(31500, false, false, 20));
    }

    @Test public void clockAloneCannotMaskAStuckVideoDecoder() {
        LiveEngine.Deadline live = new LiveEngine.Deadline(0);
        assertNull(live.tick(1000, false, true, 100, 10));
        assertNull(live.tick(2499, false, true, 1599, 10));
        assertFalse(live.stalling());
        assertNull(live.tick(2500, false, true, 1600, 10));
        assertTrue(live.stalling());
        assertNull(live.tick(5000, false, false, 4100));
        assertNull(live.tick(12999, false, true, 12099, 10));
        assertTrue(live.stalling());
        assertEquals("持续缓冲超时", live.tick(13000, false, true, 12100, 10));
    }

    @Test public void newFramesRestoreOutputEvenWhenHlsPositionRepeats() {
        LiveEngine.Deadline live = new LiveEngine.Deadline(0);
        assertNull(live.tick(1000, false, true, 5000, 40));
        assertNull(live.tick(3000, false, false, 5000));
        assertTrue(live.stalling());
        assertNull(live.tick(3500, false, true, 5000, 44));
        assertFalse(live.stalling());
        assertNull(live.tick(7500, false, true, 1000, 86));
        assertFalse(live.stalling());
        assertNull(live.tick(17500, false, false, 1100));
        assertTrue(live.stalling());
        assertNull(live.tick(19499, false, false, 1100));
        assertEquals("持续缓冲超时", live.tick(19500, false, false, 1100));
    }

    @Test public void sparseUnsupportedAndChangingRenderersUseMediaClock() {
        LiveEngine.VideoProgress video = new LiveEngine.VideoProgress();
        Format hd = new Format.Builder().setFrameRate(25f).build();
        Format sparse = new Format.Builder().setFrameRate(1f).build();
        Format unknown = new Format.Builder().build();
        DecoderCounters decoder = new DecoderCounters();
        assertEquals(-1, video.sample(null, hd));
        assertEquals(-1, video.sample(decoder, null));
        for (int i = 1; i < 4; i++) {
            decoder.renderedOutputBufferCount = i;
            assertEquals(-1, video.sample(decoder, sparse));
            assertEquals(-1, video.sample(decoder, unknown));
        }
        assertEquals(-1, video.sample(decoder, hd));
        assertEquals(-1, video.sample(decoder, hd));
        decoder.renderedOutputBufferCount = 4;
        assertEquals(4, video.sample(decoder, hd));
        decoder.renderedOutputBufferCount = 1;
        assertEquals(-1, video.sample(decoder, hd));
        decoder.renderedOutputBufferCount++;
        assertEquals(2, video.sample(decoder, hd));
        Format switched = new Format.Builder().setFrameRate(30f).build();
        assertEquals(-1, video.sample(decoder, switched));
        decoder.renderedOutputBufferCount++;
        assertEquals(3, video.sample(decoder, switched));
        DecoderCounters other = new DecoderCounters();
        other.renderedOutputBufferCount = 33;
        assertEquals(-1, video.sample(other, switched));
        other.renderedOutputBufferCount++;
        assertEquals(34, video.sample(other, switched));
        video.reset();
        assertEquals(-1, video.sample(other, switched));
    }

    @Test public void audioClockAndFocusSuppressionAreNotVideoStalls() {
        LiveEngine.Deadline live = new LiveEngine.Deadline(0);
        for (int i = 1; i <= 20; i++) {
            assertNull(live.tick(i*500L, false, true, i*500L));
            assertFalse(live.stalling());
        }
        assertNull(live.tick(11000, true, false, 10000));
        assertNull(live.tick(61000, true, false, 10000));
        assertFalse(live.stalling());
        assertNull(live.tick(62000, false, true, 10000));
        assertNull(live.tick(62500, false, true, 10500));
        assertFalse(live.stalling());
        assertNull(live.tick(72500, false, true, 10500));
        assertEquals("持续缓冲超时", live.tick(74500, false, true, 10500));
    }

    @Test public void firstFrameDeadlineIsFiveSecondsByDefaultAndNeverChangesTheStallWindow(){
        for(int value:new int[]{-1,0,3,5,10,15,20,25,Integer.MAX_VALUE}){
            long budget=(value==5||value==10||value==15||value==20?value:5)*1000L;
            LiveEngine.Deadline attempt=new LiveEngine.Deadline(100,value);
            assertFalse(attempt.started());
            assertNull(attempt.tick(1100,false,false,0));
            assertNull(attempt.tick(100+budget-1,false,false,0));
            assertEquals(1,attempt.nextCheckMs());
            assertFalse(attempt.expiredBeforeStart(100+budget-1));
            assertTrue(attempt.expiredBeforeStart(100+budget));
            assertEquals("开播超时",attempt.tick(100+budget,false,false,0));
            LiveEngine.Deadline playing=new LiveEngine.Deadline(0,value);
            assertNull(playing.tick(budget-1,false,true,100,12));
            assertTrue(playing.started());
            assertFalse(playing.expiredBeforeStart(60000));
            assertNull(playing.tick(budget+11998,false,false,100,12));
            assertEquals("持续缓冲超时",playing.tick(budget+11999,false,false,100,12));
        }
    }

    @Test public void suspendedStartupDoesNotSpendTheFiveSecondBudget(){
        LiveEngine.Deadline attempt=new LiveEngine.Deadline(0);
        assertNull(attempt.tick(2400,true,false,0));
        assertFalse(attempt.expiredBeforeStart(30000));
        assertNull(attempt.tick(30000,false,false,0));
        assertNull(attempt.tick(32599,false,false,0));
        assertEquals("开播超时",attempt.tick(32600,false,false,0));
    }
}
