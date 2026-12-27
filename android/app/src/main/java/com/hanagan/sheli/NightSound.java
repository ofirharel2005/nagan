package com.hanagan.sheli;

import androidx.annotation.OptIn;
import androidx.media3.common.C;
import androidx.media3.common.audio.AudioProcessor;
import androidx.media3.common.audio.BaseAudioProcessor;
import androidx.media3.common.util.UnstableApi;

import java.nio.ByteBuffer;

/** The sound of the night mode: quiet talking becomes louder and explosions become quieter. While it is off the sound passes as it is. */
@OptIn(markerClass = UnstableApi.class)
final class NightSound extends BaseAudioProcessor {
    static volatile boolean on;
    private final Leveler leveler = new Leveler();

    @Override
    protected AudioProcessor.AudioFormat onConfigure(AudioProcessor.AudioFormat in) {
        // always in the chain, so that the button works at once and the player is not opened again
        return in.encoding == C.ENCODING_PCM_16BIT ? in : AudioProcessor.AudioFormat.NOT_SET;
    }

    @Override
    protected void onFlush() {
        leveler.start(inputAudioFormat.sampleRate, inputAudioFormat.channelCount);
    }

    @Override
    public void queueInput(ByteBuffer in) {
        int n = in.remaining();
        if (n == 0) return;
        ByteBuffer out = replaceOutputBuffer(n);
        if (!on && leveler.idle()) out.put(in);
        else leveler.run(in, out, on);
        out.flip();
    }

    /** The arithmetic alone, with nothing of Android in it. */
    static final class Leveler {
        private static final int BLOCK = 64; // frames between two looks at how loud it is
        private int channels = 2;
        private float up, down, step, level = 1e-4f, gain = 1, to = 1, peak;
        private int left;

        void start(int rate, int channels) {
            this.channels = Math.max(1, channels);
            float block = BLOCK / (float) Math.max(8000, rate);
            up = 1 - (float) Math.exp(-block / 0.006);
            down = 1 - (float) Math.exp(-block / 0.35);
            step = 1 - (float) Math.exp(-1 / (0.004 * Math.max(8000, rate)));
            left = 0;
            peak = 0;
        }

        boolean idle() {
            return Math.abs(gain - 1) < 0.002f;
        }

        void run(ByteBuffer in, ByteBuffer out, boolean on) {
            int frames = in.remaining() / (2 * channels);
            float middle = channels >= 6 ? 1.35f : 1; // in a surround sound the talking is in the middle speaker
            short[] v = new short[channels];
            for (int i = 0; i < frames; i++) {
                float loud = 0;
                for (int c = 0; c < channels; c++) {
                    v[c] = in.getShort();
                    loud = Math.max(loud, Math.abs(v[c] / 32768f));
                }
                peak = Math.max(peak, loud);
                if (--left <= 0) {
                    left = BLOCK;
                    level += (peak - level) * (peak > level ? up : down);
                    peak = 0;
                    to = on ? target(level) : 1;
                }
                gain += (to - gain) * step;
                float mid = 1 + (middle - 1) * (on ? 1 : 0);
                for (int c = 0; c < channels; c++) {
                    float x = v[c] * gain * (c == 2 ? mid : 1);
                    out.putShort((short) Math.max(-32768, Math.min(32767, Math.round(x))));
                }
            }
            while (in.hasRemaining()) out.put(in.get());
        }

        /** How much to multiply a sound of this level: about 9 dB more for quiet sounds, less from -30 dB up, and no lift for silence. */
        static float target(float level) {
            float db = 20 * (float) Math.log10(Math.max(level, 1e-5f));
            float lift = db < -60 ? 0 : db < -48 ? 9 * (db + 60) / 12 : 9;
            float cut = db > -30 ? (db + 30) * 0.75f : 0;
            return (float) Math.pow(10, (lift - cut) / 20);
        }
    }
}
