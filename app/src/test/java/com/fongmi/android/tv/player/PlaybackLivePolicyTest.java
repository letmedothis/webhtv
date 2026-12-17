package com.fongmi.android.tv.player;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import androidx.media3.common.C;

import org.junit.Test;

public class PlaybackLivePolicyTest {

    private static final long UNKNOWN = C.TIME_UNSET;

    @Test
    public void mediaItemFlagWinsImmediately() {
        assertTrue(PlaybackLivePolicy.isLive(true, false, UNKNOWN));
        assertTrue(PlaybackLivePolicy.isLive(true, false, 30_000));
    }

    @Test
    public void shortFiniteDurationIsVodNotLive() {
        assertFalse(PlaybackLivePolicy.isLive(false, false, 30_000));
        assertTrue(PlaybackLivePolicy.isVod(false, false, 30_000));
    }

    @Test
    public void unknownDurationIsNotLiveWithoutADynamicWindow() {
        assertFalse("still preparing, not live yet", PlaybackLivePolicy.isLive(false, false, UNKNOWN));
        assertFalse("still preparing, not vod yet", PlaybackLivePolicy.isVod(false, false, UNKNOWN));
    }

    @Test
    public void dynamicWindowWithUnknownDurationIsLive() {
        assertTrue(PlaybackLivePolicy.isLive(false, true, UNKNOWN));
        assertFalse(PlaybackLivePolicy.isVod(false, true, UNKNOWN));
    }

    @Test
    public void dynamicWindowWithKnownDurationIsVod() {
        assertFalse(PlaybackLivePolicy.isLive(false, true, 600_000));
        assertTrue(PlaybackLivePolicy.isVod(false, true, 600_000));
    }

    @Test
    public void liveFlagBeatsAFiniteDuration() {
        assertTrue(PlaybackLivePolicy.isLive(true, false, 600_000));
        assertFalse(PlaybackLivePolicy.isVod(true, false, 600_000));
    }
}
