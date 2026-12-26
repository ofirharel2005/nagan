package com.hanagan.sheli;

import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * Learns the opening and the closing song of a series from its own sound, with no outside data.
 *
 * The sound becomes one number for every 128 ms (which of 33 tone bands grew against its neighbour: the method of Haitsma and
 * Kalker). The numbers of two episodes are laid over each other at every shift; a long stretch that is the same in both is the
 * song. From then on the song is recognised a few seconds after it begins, wherever in the episode that is.
 *
 * No Android classes here, so it can be tried on a computer. All calls but the constructor come from one thread.
 */
final class Songs {
    static final int RATE = 8000, HOP = 1024, WIN = 4096;
    static final double FRAME = HOP * 1000.0 / RATE; // ms
    private static final int BANDS = 33, LAG = 3, LOOK = 36; // LOOK: the frames that must agree to recognise a song, 4.6 s
    private static final int HEAD = frames(15 * 60_000), TAIL = frames(8 * 60_000);
    private static final int KEEP = 3, SONGS = 6, MAGIC = 0x534F4E31;

    static int frames(long ms) {
        return (int) (ms / FRAME);
    }

    /** What was heard of one episode. A frame that was not heard, or was silent, is 0. */
    static final class Episode {
        final String key;
        long dur;
        int[] fp = new int[4096];
        int used;
        // where the opening ended and the credits began by other knowledge, or -1
        long introStart = -1, introEnd = -1, creditsStart = -1;
        final List<Hit> hits = new ArrayList<>();

        Episode(String key, long dur) {
            this.key = key;
            this.dur = dur;
        }

        void put(int n, int v) {
            if (n < 0 || n > 400_000) return;
            if (n >= fp.length) fp = Arrays.copyOf(fp, Math.max(n + 1, fp.length * 2));
            fp[n] = v;
            used = Math.max(used, n + 1);
        }

        int at(int n) {
            return n >= 0 && n < used ? fp[n] : 0;
        }
    }

    static final class Song {
        boolean tail;   // the closing song
        int[] fp;
        int length;     // frames from the first of fp to the song's end; 0: the end was not heard yet
        boolean begins; // fp starts where the song does
    }

    /** A song that is heard now: its start and end in the episode in ms; end is 0 when not known. */
    static final class Hit {
        final boolean tail;
        final long start, end;
        final int bits; // of the frames that were compared, how many differ
        int times = 1;  // how many matches put the song at this place

        Hit(boolean tail, long start, long end, int bits) {
            this.tail = tail;
            this.bits = bits;
            this.start = start;
            this.end = end;
        }
    }

    final List<Episode> episodes = new ArrayList<>();
    final List<Song> songs = new ArrayList<>();
    private final File file;

    Songs(File file) {
        this.file = file;
        if (file != null && file.exists()) try (DataInputStream in = new DataInputStream(new java.io.BufferedInputStream(new FileInputStream(file)))) {
            if (in.readInt() != MAGIC) return;
            for (int i = in.readInt(); i > 0; i--) {
                Episode e = new Episode(in.readUTF(), in.readLong());
                e.introStart = in.readLong();
                e.introEnd = in.readLong();
                e.creditsStart = in.readLong();
                for (int part = 0; part < 2; part++) {
                    int from = in.readInt(), n = in.readInt();
                    for (int k = 0; k < n; k++) {
                        int v = in.readInt();
                        if (v != 0) e.put(from + k, v);
                    }
                }
                episodes.add(e);
            }
            for (int i = in.readInt(); i > 0; i--) {
                Song s = new Song();
                s.tail = in.readBoolean();
                s.begins = in.readBoolean();
                s.length = in.readInt();
                s.fp = new int[in.readInt()];
                for (int k = 0; k < s.fp.length; k++) s.fp[k] = in.readInt();
                songs.add(s);
            }
        } catch (IOException | RuntimeException e) {
            episodes.clear();
            songs.clear();
        }
    }

    void save() {
        if (file == null) return;
        File part = new File(file.getPath() + ".part");
        try (DataOutputStream out = new DataOutputStream(new java.io.BufferedOutputStream(new FileOutputStream(part)))) {
            out.writeInt(MAGIC);
            out.writeInt(episodes.size());
            for (Episode e : episodes) {
                out.writeUTF(e.key);
                out.writeLong(e.dur);
                out.writeLong(e.introStart);
                out.writeLong(e.introEnd);
                out.writeLong(e.creditsStart);
                int head = Math.min(e.used, headOf(e)), from = Math.max(head, tailOf(e));
                writePart(out, e, 0, head);
                writePart(out, e, from, Math.max(0, e.used - from));
            }
            out.writeInt(songs.size());
            for (Song s : songs) {
                out.writeBoolean(s.tail);
                out.writeBoolean(s.begins);
                out.writeInt(s.length);
                out.writeInt(s.fp.length);
                for (int v : s.fp) out.writeInt(v);
            }
        } catch (IOException e) {
            part.delete();
            return;
        }
        if (!part.renameTo(file)) part.delete();
    }

    private static void writePart(DataOutputStream out, Episode e, int from, int n) throws IOException {
        out.writeInt(from);
        out.writeInt(n);
        for (int k = 0; k < n; k++) out.writeInt(e.fp[from + k]);
    }

    /** The opening is looked for before this frame, the closing song after tailOf. */
    private static int headOf(Episode e) {
        return Math.min(HEAD, frames(e.dur / 2));
    }

    private static int tailOf(Episode e) {
        return Math.max(frames(e.dur / 2), frames(e.dur) - TAIL);
    }

    // ---- recognising

    /**
     * Whether the last frames that were heard, up to n, are a part of a known song. A song resembles itself some seconds away, so
     * a single match can be off: the answer is the place that most of the matches so far agree on.
     */
    Hit recognise(Episode e, int n) {
        int from = n - LOOK + 1, sound = 0;
        for (int k = from; k <= n; k++) if (e.at(k) != 0) sound++;
        if (sound < LOOK * 0.9) return null;
        boolean head = n < headOf(e) + frames(120_000) && n < frames(e.dur * 6 / 10), tail = from >= tailOf(e) - frames(10_000);
        Hit best = null;
        int bestBits = (int) (LOOK * 32 * 0.30);
        for (Song s : songs) {
            if (s.tail ? !tail : !head) continue;
            for (int p = 0; p + LOOK <= s.fp.length; p++) {
                int bits = 0;
                for (int k = 0; k < LOOK && bits < bestBits; k++) {
                    int a = s.fp[p + k], b = e.fp[from + k];
                    bits += a == 0 || b == 0 ? 16 : Integer.bitCount(a ^ b);
                }
                if (bits >= bestBits) continue;
                bestBits = bits;
                long start = Math.round((from - p) * FRAME);
                best = new Hit(s.tail, Math.max(0, start), s.length > 0 ? Math.min(e.dur, start + Math.round(s.length * FRAME)) : 0, bits);
            }
        }
        if (best == null) return null;
        Hit top = null;
        for (Hit h : e.hits) if (h.tail == best.tail && Math.abs(h.start - best.start) < 400) top = h;
        if (top == null) e.hits.add(top = best);
        else top.times++;
        for (Hit h : e.hits) if (h.tail == top.tail && Math.abs(h.start - top.start) < 240_000
                && (h.times > top.times || h.times == top.times && h.bits < top.bits)) top = h;
        return top;
    }

    // ---- learning

    /** Compares what was heard of this episode with the ones before it, and keeps it for the next ones. */
    void learn(Episode e) {
        for (Episode o : episodes) {
            if (o.key.equals(e.key)) continue;
            add(common(e, o, false));
            add(common(e, o, true));
        }
        Episode old = null;
        for (Episode o : episodes) if (o.key.equals(e.key)) old = o;
        if (old != null) { // seen in parts: put them together
            for (int k = 0; k < old.used; k++) if (old.fp[k] != 0 && e.at(k) == 0) e.put(k, old.fp[k]);
            if (e.introEnd < 0) {
                e.introStart = old.introStart;
                e.introEnd = old.introEnd;
            }
            if (e.creditsStart < 0) e.creditsStart = old.creditsStart;
            episodes.remove(old);
        }
        episodes.add(e);
        while (episodes.size() > KEEP) episodes.remove(0);
    }

    private void add(Song s) {
        if (s == null) return;
        for (Song o : songs) {
            if (o.tail != s.tail || !same(o, s)) continue;
            // the same song again: the one that tells more stays
            if (worth(s) <= worth(o)) return;
            songs.remove(o);
            break;
        }
        songs.add(s);
        int n = 0;
        for (Song o : songs) if (o.tail == s.tail) n++;
        for (int i = 0; n > SONGS && i < songs.size(); i++) if (songs.get(i).tail == s.tail) {
            songs.remove(i);
            break;
        }
    }

    private static int worth(Song s) {
        return (s.length > 0 ? 100_000 : 0) + (s.begins ? 50_000 : 0) + s.fp.length;
    }

    private static boolean same(Song a, Song b) {
        Song small = a.fp.length < b.fp.length ? a : b, big = small == a ? b : a;
        for (int start = 0; start + LOOK <= small.fp.length; start += LOOK / 2)
            for (int p = 0; p + LOOK <= big.fp.length; p++) {
                int bits = 0;
                for (int k = 0; k < LOOK; k++) bits += Integer.bitCount(small.fp[start + k] ^ big.fp[p + k]);
                if (bits < LOOK * 32 * 0.30) return true;
            }
        return false;
    }

    /** The longest stretch that is the same in both episodes: in their first part, or in their last. */
    static Song common(Episode a, Episode b, boolean tail) {
        int a0 = tail ? tailOf(a) : 0, a1 = tail ? a.used : Math.min(a.used, headOf(a));
        int b0 = tail ? tailOf(b) : 0, b1 = tail ? b.used : Math.min(b.used, headOf(b));
        final int soft = 16; // frames that are judged together
        int bestLen = 0, bestA = 0, bestB = 0;
        int[] ring = new int[soft];
        for (int shift = a0 - b1 + soft; shift <= a1 - b0 - soft; shift++) {
            int from = Math.max(a0, b0 + shift), to = Math.min(a1, b1 + shift), sum = 0, run = -1, holes = 0;
            Arrays.fill(ring, 16);
            sum = 16 * soft;
            for (int i = from; i <= to; i++) {
                int d = 16;
                if (i < to) {
                    int x = a.fp[i], y = b.fp[i - shift];
                    if (x != 0 && y != 0) d = Integer.bitCount(x ^ y);
                }
                sum += d - ring[i % soft];
                ring[i % soft] = d;
                boolean good = i < to && sum < soft * 32 * 0.32;
                if (good && run < 0) run = i;
                else if (!good && run >= 0) {
                    if (i - run > bestLen) {
                        bestLen = i - run;
                        bestA = run;
                        bestB = run - shift;
                    }
                    run = -1;
                }
            }
        }
        if (bestLen < frames(4500) || bestLen > frames(200_000)) return null; // more is the same film twice
        // the judged window makes both edges late or early by some frames: the exact ones are found frame by frame
        int shift = bestA - bestB, s = bestA - soft, t = bestA + bestLen;
        while (s < bestA + bestLen && !(near(a, b, s, shift) && near(a, b, s + 1, shift) && near(a, b, s + 2, shift))) s++;
        while (t > s && !(near(a, b, t, shift) && near(a, b, t - 1, shift) && near(a, b, t - 2, shift))) t--;
        t++;
        int len = t - s;
        if (len < frames(4500)) return null;
        // An edge is real when both episodes were heard on its other side too, and differ there.
        boolean begins = s <= 2 || s - shift <= 2 || heard(a, s - 12, s) && heard(b, s - shift - 12, s - shift);
        boolean ends = heard(a, t, t + 12) && heard(b, t - shift, t - shift + 12)
                || tail && (t >= frames(a.dur) - 8 || t - shift >= frames(b.dur) - 8);
        Song song = new Song();
        song.tail = tail;
        song.begins = begins;
        long at = Math.round(s * FRAME), end = Math.round(t * FRAME), other = Math.round((s - shift) * FRAME);
        if (tail) {
            // Short stretches are bits of music that return in every episode, unless they are where the credits are known to begin.
            boolean known = a.creditsStart > 0 && Math.abs(a.creditsStart - at) < 12_000 || b.creditsStart > 0 && Math.abs(b.creditsStart - other) < 12_000;
            if (!begins || len < frames(known ? 4500 : 28_000)) return null;
            song.length = ends ? len : 0;
        } else {
            if (ends && len >= frames(12_000)) song.length = len;
            else {
                // The rest was skipped. Where it ends is taken from the times that were known for one of the two.
                long left = a.introEnd > 0 && at < a.introEnd - 4000 && at > a.introStart - 15_000 ? a.introEnd - at
                        : b.introEnd > 0 && other < b.introEnd - 4000 && other > b.introStart - 15_000 ? b.introEnd - other : 0;
                if (left <= 0 || left > 200_000 || ends) return null;
                song.length = frames(left);
            }
        }
        song.fp = new int[len];
        for (int k = 0; k < len; k++) {
            int x = a.at(s + k), y = b.at(s - shift + k);
            song.fp[k] = x != 0 ? x : y;
        }
        return song;
    }

    private static boolean near(Episode a, Episode b, int i, int shift) {
        int x = a.at(i), y = b.at(i - shift);
        return x != 0 && y != 0 && Integer.bitCount(x ^ y) <= 11;
    }

    private static boolean heard(Episode e, int from, int to) {
        int n = 0;
        for (int k = Math.max(0, from); k < to; k++) if (e.at(k) != 0) n++;
        return n * 2 >= to - from;
    }

    // ---- the sound

    /** Takes the sound as it is played and writes the numbers of its frames into an episode. */
    static final class Ear {
        private final Episode to;
        private final float[] buf = new float[WIN], window = new float[WIN], re = new float[WIN], im = new float[WIN];
        private final double[][] bands = new double[LAG][BANDS];
        private final int[] edge = new int[BANDS + 1];
        private int have, warm;
        private long next = Long.MIN_VALUE; // the place in the episode, in samples of 8 kHz, of the next sample
        private double sum, left; // of the sample that is being made
        private int parts;
        int last = -1; // the last frame that was written

        Ear(Episode to) {
            this.to = to;
            for (int i = 0; i < WIN; i++) window[i] = (float) (0.5 - 0.5 * Math.cos(2 * Math.PI * i / WIN));
            for (int i = 0; i <= BANDS; i++) edge[i] = (int) Math.round(250 * Math.pow(3000.0 / 250, i / (double) BANDS) * WIN / RATE);
        }

        /** mono: samples of rate Hz, the first of them at us microseconds of the episode. */
        void hear(float[] mono, int n, int rate, long us) {
            long at = Math.round(us * (RATE / 1e6));
            if (next == Long.MIN_VALUE || Math.abs(at - next) > RATE / 20) { // the first sound, or after a seek
                have = 0;
                warm = 0;
                parts = 0;
                sum = left = 0;
                next = at;
            }
            double step = (double) RATE / rate;
            for (int i = 0; i < n; i++) {
                sum += mono[i];
                parts++;
                left += step;
                if (left < 1) continue;
                left -= 1;
                sample((float) (sum / parts));
                sum = 0;
                parts = 0;
            }
        }

        private void sample(float v) {
            long place = next++;
            if (have == 0 && (place < 0 || place % HOP != 0)) return; // the frames begin at the same places in every playing
            buf[have++] = v;
            if (have < WIN) return;
            frame((int) ((place + 1 - WIN) / HOP));
            System.arraycopy(buf, HOP, buf, 0, WIN - HOP);
            have = WIN - HOP;
        }

        private void frame(int n) {
            double power = 0;
            for (int i = 0; i < WIN; i++) {
                re[i] = buf[i] * window[i];
                im[i] = 0;
                power += buf[i] * buf[i];
            }
            fft(re, im);
            double[] now = new double[BANDS];
            for (int b = 0; b < BANDS; b++) {
                double e = 0;
                for (int k = edge[b]; k < edge[b + 1]; k++) e += re[k] * re[k] + im[k] * im[k];
                now[b] = Math.log(e / (edge[b + 1] - edge[b]) + 1e-6);
            }
            double[] was = bands[Math.floorMod(n, LAG)];
            int bits = 0;
            for (int b = 0; b < 32; b++) if (now[b] - now[b + 1] - (was[b] - was[b + 1]) > 0) bits |= 1 << b;
            bands[Math.floorMod(n, LAG)] = now;
            if (warm < LAG) {
                warm++;
                return;
            }
            boolean silent = power / WIN < 1e-6; // -60 dB
            to.put(n, silent ? 0 : bits == 0 ? 1 : bits);
            last = n;
        }

        private static void fft(float[] re, float[] im) {
            int n = re.length;
            for (int i = 1, j = 0; i < n; i++) {
                int bit = n >> 1;
                for (; (j & bit) != 0; bit >>= 1) j ^= bit;
                j ^= bit;
                if (i < j) {
                    float t = re[i];
                    re[i] = re[j];
                    re[j] = t;
                }
            }
            for (int len = 2; len <= n; len <<= 1) {
                double a = -2 * Math.PI / len;
                float wr = (float) Math.cos(a), wi = (float) Math.sin(a);
                for (int i = 0; i < n; i += len) {
                    float cr = 1, ci = 0;
                    for (int k = 0; k < len / 2; k++) {
                        int p = i + k, q = p + len / 2;
                        float xr = re[q] * cr - im[q] * ci, xi = re[q] * ci + im[q] * cr;
                        re[q] = re[p] - xr;
                        im[q] = im[p] - xi;
                        re[p] += xr;
                        im[p] += xi;
                        float t = cr * wr - ci * wi;
                        ci = cr * wi + ci * wr;
                        cr = t;
                    }
                }
            }
        }
    }
}
