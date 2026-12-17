package com.fongmi.android.tv.player;

/**
 * Shared live/VOD verdict for every engine. An unknown duration means "unknown":
 * the old heuristic (duration under one minute equals live) misclassified short
 * VODs and everything still preparing, disabling speed and resume features.
 */
public final class PlaybackLivePolicy {

    private PlaybackLivePolicy() {
    }

    public static boolean isLive(boolean mediaItemLive, boolean windowDynamic, long durationMs) {
        if (mediaItemLive) return true;
        // a known finite duration is a VOD no matter how short it is
        if (durationMs > 0) return false;
        // duration still unknown: only a dynamic (manifest-declared live) window counts
        return windowDynamic;
    }

    public static boolean isVod(boolean mediaItemLive, boolean windowDynamic, long durationMs) {
        return durationMs > 0 && !isLive(mediaItemLive, windowDynamic, durationMs);
    }
}
