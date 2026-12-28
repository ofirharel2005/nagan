package com.hanagan.sheli;

import androidx.annotation.OptIn;
import androidx.media3.common.C;
import androidx.media3.common.util.UnstableApi;
import androidx.media3.exoplayer.DefaultLoadControl;
import androidx.media3.exoplayer.upstream.DefaultAllocator;

/**
 * Keeps the last seconds that were played, so that going back a little is answered from the memory. Without it every step back
 * closes the connection to the server and opens another one, and many servers are slow to let the same viewer in again.
 */
@OptIn(markerClass = UnstableApi.class)
final class KeepBehind extends DefaultLoadControl {
    private static final long LEAST_AHEAD_US = 4_000_000;

    KeepBehind() {
        super(new DefaultAllocator(true, C.DEFAULT_BUFFER_SEGMENT_SIZE), DEFAULT_MIN_BUFFER_MS, DEFAULT_MAX_BUFFER_MS,
                DEFAULT_BUFFER_FOR_PLAYBACK_MS, DEFAULT_BUFFER_FOR_PLAYBACK_AFTER_REBUFFER_MS, DEFAULT_TARGET_BUFFER_BYTES,
                DEFAULT_PRIORITIZE_TIME_OVER_SIZE_THRESHOLDS, behindMs(Runtime.getRuntime().maxMemory()), true);
    }

    static int behindMs(long memory) {
        return memory >= 380L << 20 ? 30_000 : memory >= 250L << 20 ? 20_000 : 12_000;
    }

    @Override
    public boolean shouldContinueLoading(Parameters p) {
        // what is kept behind must never take the place of the next seconds, in a very heavy film
        return super.shouldContinueLoading(p) || p.bufferedDurationUs < LEAST_AHEAD_US;
    }
}
