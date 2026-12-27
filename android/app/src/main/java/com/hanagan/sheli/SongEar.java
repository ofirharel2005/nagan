package com.hanagan.sheli;

import android.content.Context;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.Looper;

import androidx.annotation.OptIn;
import androidx.media3.common.C;
import androidx.media3.common.Format;
import androidx.media3.common.audio.AudioProcessor;
import androidx.media3.common.util.UnstableApi;
import androidx.media3.exoplayer.DefaultRenderersFactory;
import androidx.media3.exoplayer.audio.AudioSink;
import androidx.media3.exoplayer.audio.DefaultAudioSink;
import androidx.media3.exoplayer.audio.ForwardingAudioSink;

import java.io.File;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;

/** Listens to one episode as it plays: tells when a song of the series begins, and at the end learns from what it heard. */
@OptIn(markerClass = UnstableApi.class)
final class SongEar {
    interface Listener {
        /** The songs of the series were read: whether its closing song is known. */
        void ready(boolean knowsEnding);

        void heard(Songs.Hit hit);
    }

    private static Handler worker;
    private static final Handler main = new Handler(Looper.getMainLooper());

    private final Songs.Episode episode;
    private final Listener listener;
    private Songs songs;
    private Songs.Ear ear;
    private int seen = -1, waiting;
    volatile long place = -1; // ms of the episode, the last sound that came
    private boolean over;

    SongEar(Context context, String series, String key, long dur, Listener listener) {
        this.listener = listener;
        episode = new Songs.Episode(key, dur);
        File dir = new File(context.getFilesDir(), "songs");
        synchronized (SongEar.class) {
            if (worker == null) {
                HandlerThread t = new HandlerThread("songs", android.os.Process.THREAD_PRIORITY_BACKGROUND);
                t.start();
                worker = new Handler(t.getLooper());
            }
        }
        worker.post(() -> {
            dir.mkdirs();
            File[] all = dir.listFiles();
            if (all != null && all.length > 80) { // the series that were not seen for the longest time
                java.util.Arrays.sort(all, (x, y) -> Long.compare(x.lastModified(), y.lastModified()));
                for (int i = 0; i < all.length - 80; i++) all[i].delete();
            }
            songs = new Songs(new File(dir, series.replaceAll("[^A-Za-z0-9_-]", "_") + ".bin"));
            ear = new Songs.Ear(episode);
            boolean ending = false;
            for (Songs.Song s : songs.songs) ending |= s.tail;
            boolean known = ending;
            main.post(() -> listener.ready(known));
        });
    }

    private void sound(float[] mono, int rate, long us) {
        place = us / 1000;
        synchronized (this) {
            if (waiting > 200) return; // a very slow device: better to miss some sound than to fill the memory
            waiting++;
        }
        worker.post(() -> {
            synchronized (this) {
                waiting--;
            }
            if (over || ear == null) return;
            ear.hear(mono, mono.length, rate, us);
            if (ear.last == seen) return;
            seen = ear.last;
            Songs.Hit hit = songs.recognise(episode, seen);
            if (hit != null) main.post(() -> listener.heard(hit));
        });
    }

    /** The episode is left. The times that were known for it (ms, or -1) help when a part of the song was skipped. */
    void close(long introStart, long introEnd, long creditsStart) {
        worker.post(() -> {
            if (over || songs == null) return;
            over = true;
            int heard = 0;
            for (int i = 0; i < episode.used; i++) if (episode.fp[i] != 0) heard++;
            if (heard < Songs.frames(60_000)) return;
            episode.introStart = introStart;
            episode.introEnd = introEnd;
            episode.creditsStart = creditsStart;
            songs.learn(episode);
            songs.save();
        });
    }

    /** The regular sound output, with a copy of the sound for the one who listens now. */
    static final class Factory extends DefaultRenderersFactory {
        volatile SongEar to;
        volatile boolean packed; // the sound goes to the television still packed (Dolby), so nothing here can change it

        Factory(Context context) {
            super(context);
        }

        @Override
        protected AudioSink buildAudioSink(Context context, boolean enableFloatOutput, boolean enableAudioTrackPlaybackParams) {
            AudioSink sink = new DefaultAudioSink.Builder(context).setEnableFloatOutput(enableFloatOutput)
                    .setEnableAudioTrackPlaybackParams(enableAudioTrackPlaybackParams)
                    .setAudioProcessors(new AudioProcessor[]{new NightSound()}).build();
            return new Tap(sink, this);
        }
    }

    private static final class Tap extends ForwardingAudioSink {
        // the player counts the time of its first item from here (MediaPeriodQueue.INITIAL_RENDERER_POSITION_OFFSET_US)
        private static final long ZERO = 1_000_000_000_000L;
        private final Factory factory;
        private int rate, channels, encoding;
        private long last = Long.MIN_VALUE;

        Tap(AudioSink sink, Factory factory) {
            super(sink);
            this.factory = factory;
        }

        @Override
        public void configure(Format format, int bufferSize, int[] outputChannels) throws ConfigurationException {
            super.configure(format, bufferSize, outputChannels);
            rate = format.sampleRate;
            channels = format.channelCount;
            encoding = C.ENCODING_INVALID;
            factory.packed = !"audio/raw".equals(format.sampleMimeType);
            // sound that goes to the television still packed (Dolby) cannot be listened to
            if ("audio/raw".equals(format.sampleMimeType)) encoding = format.pcmEncoding;
        }

        @Override
        public void flush() {
            last = Long.MIN_VALUE;
            super.flush();
        }

        @Override
        public boolean handleBuffer(ByteBuffer buffer, long timeUs, int count) throws InitializationException, WriteException {
            SongEar ear = factory.to;
            if (ear != null && timeUs != last) { // the same buffer comes again until all of it is taken
                last = timeUs;
                try {
                    float[] mono = mono(buffer);
                    if (mono != null) ear.sound(mono, rate, timeUs - ZERO);
                } catch (RuntimeException e) {
                    factory.to = null; // the film matters more
                }
            }
            return super.handleBuffer(buffer, timeUs, count);
        }

        private float[] mono(ByteBuffer from) {
            boolean floats = encoding == C.ENCODING_PCM_FLOAT;
            if (!floats && encoding != C.ENCODING_PCM_16BIT || channels <= 0 || rate <= 0) return null;
            ByteBuffer b = from.duplicate().order(ByteOrder.nativeOrder());
            int n = b.remaining() / (channels * (floats ? 4 : 2));
            float[] out = new float[n];
            for (int i = 0; i < n; i++) {
                float v = 0;
                for (int c = 0; c < channels; c++) v += floats ? b.getFloat() : b.getShort() / 32768f;
                out[i] = v / channels;
            }
            return out;
        }
    }
}
