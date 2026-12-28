package com.hanagan.sheli;

import android.content.Context;

import androidx.annotation.OptIn;
import androidx.media3.common.util.UnstableApi;
import androidx.media3.database.StandaloneDatabaseProvider;
import androidx.media3.datasource.DataSource;
import androidx.media3.datasource.cache.CacheDataSource;
import androidx.media3.datasource.cache.LeastRecentlyUsedCacheEvictor;
import androidx.media3.datasource.cache.SimpleCache;

import java.io.File;

/**
 * What was already played is kept on the device for a while, so that going far back in a film is read from here and does not wait
 * for the server. The oldest parts go when the room given to it is full. Without enough room the film simply comes from the server.
 */
@OptIn(markerClass = UnstableApi.class)
final class Seen {
    private static final long MB = 1L << 20;
    private static SimpleCache cache; // one for the whole app: two on one folder are not allowed
    private static boolean opened;

    /** The room to use, 0 for none: a third of what is free, up to 1.5 GB. */
    static long room(long free, long used) {
        long third = (free + used) / 3;
        return free + used < 450 * MB ? 0 : Math.min(third, 1536 * MB);
    }

    static synchronized DataSource.Factory over(Context context, DataSource.Factory http) {
        if (!opened) {
            opened = true;
            try {
                Context app = context.getApplicationContext();
                File dir = new File(app.getCacheDir(), "seen");
                long used = dir.exists() ? size(dir) : 0;
                long room = room(app.getCacheDir().getUsableSpace(), used);
                if (room > 0) cache = new SimpleCache(dir, new LeastRecentlyUsedCacheEvictor(room), new StandaloneDatabaseProvider(app));
                else clear(dir);
            } catch (RuntimeException e) {
                cache = null;
            }
        }
        if (cache == null) return http;
        return new CacheDataSource.Factory().setCache(cache).setUpstreamDataSourceFactory(http)
                .setFlags(CacheDataSource.FLAG_IGNORE_CACHE_ON_ERROR);
    }

    private static long size(File f) {
        File[] in = f.listFiles();
        if (in == null) return f.length();
        long all = 0;
        for (File x : in) all += size(x);
        return all;
    }

    private static void clear(File f) {
        File[] in = f.listFiles();
        if (in != null) for (File x : in) clear(x);
        f.delete();
    }
}
