package com.hanagan.sheli;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.net.Uri;
import android.net.wifi.WifiManager;
import android.os.Build;
import android.os.Environment;
import android.os.IBinder;
import android.os.PowerManager;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.List;

/**
 * Films and episodes kept on the phone. One file at a time, because most accounts allow a single connection; for the same reason it
 * steps aside while something is played from the server. A file that was cut continues from where it stopped, also after the app was closed.
 * The files are in the app's own folder: no other app sees them, and they go when the app is removed.
 */
public class Downloads extends Service {
    private static final String CHANNEL = "downloads";
    private static final int NOTE = 7;
    private static final long SPARE = 300L << 20; // room that is always left free on the phone

    static class Item {
        String key, url, title, meta, file, state = "wait", error = ""; // state: wait, run, pause, done, error
        long size, got;

        JSONObject json(boolean all) throws JSONException {
            JSONObject o = new JSONObject().put("key", key).put("title", title).put("meta", meta).put("file", file)
                    .put("state", state).put("error", error).put("size", size).put("got", got);
            return all ? o.put("url", url) : o;
        }
    }

    private static final List<Item> items = new ArrayList<>();
    private static boolean loaded;
    private static volatile boolean held; // something is played from the server now
    private static boolean working;

    // ---- the list

    private static File store(Context c) {
        return new File(c.getFilesDir(), "downloads.json");
    }

    private static File folder(Context c) {
        File f = c.getExternalFilesDir(Environment.DIRECTORY_MOVIES);
        if (f == null) f = new File(c.getFilesDir(), "movies");
        f.mkdirs();
        return f;
    }

    private static void load(Context c) {
        synchronized (items) {
            if (loaded) return;
            loaded = true;
            try (InputStream in = new FileInputStream(store(c))) {
                java.io.ByteArrayOutputStream b = new java.io.ByteArrayOutputStream();
                byte[] buf = new byte[8192];
                for (int n; (n = in.read(buf)) > 0; ) b.write(buf, 0, n);
                JSONArray a = new JSONArray(b.toString("UTF-8"));
                for (int i = 0; i < a.length(); i++) {
                    JSONObject o = a.getJSONObject(i);
                    Item d = new Item();
                    d.key = o.getString("key");
                    d.url = o.getString("url");
                    d.title = o.optString("title");
                    d.meta = o.optString("meta");
                    d.file = o.getString("file");
                    d.state = o.optString("state", "wait");
                    d.error = o.optString("error");
                    d.size = o.optLong("size");
                    if (d.state.equals("run")) d.state = "wait";
                    if (d.state.equals("done") && !new File(folder(c), d.file).exists()) continue; // the file was removed from outside
                    d.got = d.state.equals("done") ? d.size : new File(folder(c), d.file + ".part").length();
                    items.add(d);
                }
            } catch (Exception e) {
                // the first time, or a broken list: it starts empty
            }
        }
    }

    private static void save(Context c) {
        synchronized (items) {
            File f = store(c), t = new File(f.getPath() + ".new");
            try (FileOutputStream out = new FileOutputStream(t)) {
                JSONArray a = new JSONArray();
                for (Item d : items) a.put(d.json(true));
                out.write(a.toString().getBytes(StandardCharsets.UTF_8));
            } catch (Exception e) {
                return;
            }
            t.renameTo(f);
        }
    }

    /** For the interface: everything but the address, which holds the login. */
    static String list(Context c) {
        load(c);
        synchronized (items) {
            JSONArray a = new JSONArray();
            for (Item d : items) {
                try {
                    JSONObject o = d.json(false);
                    if (d.state.equals("done")) o.put("path", Uri.fromFile(new File(folder(c), d.file)).toString());
                    a.put(o);
                } catch (JSONException e) { /* cannot happen */ }
            }
            return a.toString();
        }
    }

    static void add(Context c, String json) throws Exception {
        load(c);
        JSONObject o = new JSONObject(json);
        Item d = new Item();
        d.key = o.getString("key");
        d.url = o.getString("url");
        d.title = o.optString("title");
        d.meta = o.optString("meta");
        String scheme = Uri.parse(d.url).getScheme(), ext = o.optString("ext").replaceAll("[^A-Za-z0-9]", "");
        if (!"http".equals(scheme) && !"https".equals(scheme)) return;
        StringBuilder name = new StringBuilder();
        byte[] h = MessageDigest.getInstance("SHA-256").digest(d.key.getBytes(StandardCharsets.UTF_8));
        for (int i = 0; i < 12; i++) name.append(String.format("%02x", h[i]));
        d.file = name + "." + (ext.isEmpty() ? "mp4" : ext);
        synchronized (items) {
            for (Item x : items) if (x.key.equals(d.key)) return;
            items.add(d);
        }
        save(c);
        wake(c);
    }

    static void act(Context c, String key, String what) {
        load(c);
        synchronized (items) {
            for (int i = items.size() - 1; i >= 0; i--) {
                Item d = items.get(i);
                if (!d.key.equals(key)) continue;
                if (what.equals("delete")) {
                    items.remove(i);
                    d.state = "gone";
                    new File(folder(c), d.file).delete();
                    new File(folder(c), d.file + ".part").delete();
                } else if (what.equals("pause") && !d.state.equals("done")) {
                    d.state = "pause";
                } else if (what.equals("resume") && !d.state.equals("done") && !d.state.equals("run")) {
                    d.state = "wait";
                    d.error = "";
                }
            }
            items.notifyAll();
        }
        save(c);
        wake(c);
    }

    /** Starts the work if there is any and it is not running. Called while the app is on the screen. */
    static void wake(Context c) {
        load(c);
        synchronized (items) {
            if (working || next() == null) return;
        }
        try {
            Intent i = new Intent(c, Downloads.class);
            if (Build.VERSION.SDK_INT >= 26) c.startForegroundService(i);
            else c.startService(i);
        } catch (Exception e) {
            // not allowed right now (the app is in the background): the next opening of the app starts it
        }
    }

    /** While a film is played from the server the download waits, so that it does not take the account's only connection. */
    static void hold(boolean on) {
        held = on;
        synchronized (items) {
            items.notifyAll();
        }
    }

    private static Item next() {
        for (Item d : items) if (d.state.equals("wait") || d.state.equals("run")) return d;
        return null;
    }

    // ---- the work

    private volatile int last;
    private PowerManager.WakeLock awake;
    private WifiManager.WifiLock wifi;

    @Override
    public IBinder onBind(Intent i) {
        return null;
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int id) {
        last = id;
        load(this);
        try {
            if (Build.VERSION.SDK_INT >= 26) {
                NotificationChannel ch = new NotificationChannel(CHANNEL, "הורדות", NotificationManager.IMPORTANCE_LOW);
                getSystemService(NotificationManager.class).createNotificationChannel(ch);
            }
            Notification n = note("מתחיל להוריד…", 0, 0);
            if (Build.VERSION.SDK_INT >= 29) startForeground(NOTE, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC);
            else startForeground(NOTE, n);
        } catch (Exception e) {
            stopSelf();
            return START_NOT_STICKY;
        }
        synchronized (items) {
            if (working) return START_STICKY;
            working = true;
        }
        if (awake != null && awake.isHeld()) awake.release();
        if (wifi != null && wifi.isHeld()) wifi.release();
        awake = ((PowerManager) getSystemService(POWER_SERVICE)).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "SeriesHub:download");
        awake.acquire(6 * 3600_000L);
        wifi = ((WifiManager) getApplicationContext().getSystemService(WIFI_SERVICE)).createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "SeriesHub");
        wifi.acquire();
        new Thread(this::work, "downloads").start();
        return START_STICKY;
    }

    @Override
    public void onDestroy() {
        if (awake != null && awake.isHeld()) awake.release();
        if (wifi != null && wifi.isHeld()) wifi.release();
        super.onDestroy();
    }

    private void work() {
        while (true) {
            Item d;
            synchronized (items) {
                d = next();
                if (d == null) {
                    working = false;
                    break;
                }
                d.state = "run";
            }
            try {
                fetch(d);
            } catch (Exception e) {
                fail(d, "ההורדה נכשלה");
            }
            synchronized (items) {
                if (d.state.equals("run")) d.state = "wait";
            }
            save(this);
        }
        stopSelfResult(last); // not when a new download was asked for at this very moment: then the service goes on
    }

    private void fail(Item d, String why) {
        synchronized (items) {
            if (!d.state.equals("run")) return;
            d.state = "error";
            d.error = why;
        }
    }

    private boolean on(Item d) {
        return d.state.equals("run");
    }

    /** Brings one file, as many times as it takes: every try goes on from the last byte that was kept. */
    private void fetch(Item d) throws InterruptedException {
        File part = new File(folder(this), d.file + ".part"), whole = new File(folder(this), d.file);
        int bad = 0;
        while (on(d)) {
            synchronized (items) {
                while (held && on(d)) items.wait(5000);
            }
            if (!on(d)) return;
            long have = part.length(), before = have;
            HttpURLConnection c = null;
            try {
                c = connect(d.url, have);
                int code = c.getResponseCode();
                if (code == 416 && have > 0 && d.size > 0 && have >= d.size) {
                    finish(d, part, whole);
                    return;
                }
                if (code == 416) {
                    part.delete();
                    throw new IOException("range");
                }
                if (code == 404 || code == 410) {
                    fail(d, "הקובץ לא נמצא אצל הספק");
                    return;
                }
                if (code != 200 && code != 206) throw new Refused();
                String type = String.valueOf(c.getContentType());
                if (type.startsWith("text/") || type.contains("json") || type.contains("mpegurl")) throw new Refused();
                boolean more = code == 206 && have > 0;
                if (!more) have = 0; // this server starts from the beginning again
                long length = length(c);
                if (length > 0) d.size = have + length;
                if (d.size > 0 && folder(this).getUsableSpace() < d.size - have + SPARE) {
                    fail(d, "אין מספיק מקום פנוי בטלפון");
                    return;
                }
                try (InputStream in = c.getInputStream(); FileOutputStream out = new FileOutputStream(part, more)) {
                    byte[] buf = new byte[128 << 10];
                    long shown = 0;
                    for (int n; (n = in.read(buf)) > 0; ) {
                        out.write(buf, 0, n);
                        d.got = have += n;
                        if (!on(d)) return;
                        if (held) break;
                        long now = System.currentTimeMillis();
                        if (now - shown > 1000) {
                            shown = now;
                            show(d);
                        }
                    }
                }
                if (held) continue;
                if (d.size > 0 && have < d.size) throw new IOException("cut");
                if (have < 200_000) {
                    part.delete();
                    throw new Refused();
                }
                d.size = have;
                finish(d, part, whole);
                return;
            } catch (Exception e) {
                if (!on(d)) return;
                if (part.length() - before > (2 << 20)) bad = 0; // it did move on: a new count
                if (folder(this).getUsableSpace() < (20 << 20)) {
                    fail(d, "אין מספיק מקום פנוי בטלפון");
                    return;
                }
                if (++bad >= (e instanceof Refused ? 6 : 30)) {
                    fail(d, e instanceof Refused ? "הספק לא מאפשר להוריד כרגע. אולי צופים במכשיר אחר" : "החיבור נותק. אפשר להמשיך מאותה נקודה");
                    return;
                }
                synchronized (items) {
                    if (on(d)) items.wait(Math.min(60_000, 3000L * bad));
                }
            } finally {
                if (c != null) c.disconnect();
            }
        }
    }

    private static class Refused extends IOException { }

    private void finish(Item d, File part, File whole) {
        synchronized (items) {
            if (!on(d)) return;
            if (part.renameTo(whole)) {
                d.state = "done";
                d.got = d.size;
            } else {
                d.state = "error";
                d.error = "לא הצלחתי לשמור את הקובץ";
            }
        }
    }

    private static long length(HttpURLConnection c) {
        try {
            return Long.parseLong(c.getHeaderField("Content-Length"));
        } catch (Exception e) {
            return -1;
        }
    }

    /** Follows redirects, also between http and https; asks for the rest of the file when a part of it is here. */
    private static HttpURLConnection connect(String address, long from) throws IOException {
        URL url = new URL(address);
        for (int hop = 0; hop < 8; hop++) {
            HttpURLConnection c = (HttpURLConnection) url.openConnection();
            c.setInstanceFollowRedirects(false);
            c.setConnectTimeout(20000);
            c.setReadTimeout(30000);
            c.setRequestProperty("User-Agent", MainActivity.USER_AGENT);
            c.setRequestProperty("Accept-Encoding", "identity");
            if (from > 0) c.setRequestProperty("Range", "bytes=" + from + "-");
            int code = c.getResponseCode();
            String next = c.getHeaderField("Location");
            if (code >= 300 && code < 400 && next != null) {
                c.disconnect();
                url = new URL(url, next);
                if (!url.getProtocol().equals("http") && !url.getProtocol().equals("https")) break;
                continue;
            }
            return c;
        }
        throw new IOException("redirects");
    }

    // ---- the line in the phone's notifications

    private Notification note(String title, long got, long size) {
        PendingIntent open = PendingIntent.getActivity(this, 0, new Intent(this, MainActivity.class), PendingIntent.FLAG_IMMUTABLE);
        Notification.Builder b = Build.VERSION.SDK_INT >= 26 ? new Notification.Builder(this, CHANNEL) : new Notification.Builder(this);
        b.setSmallIcon(android.R.drawable.stat_sys_download).setContentTitle(title).setContentIntent(open).setOngoing(true).setOnlyAlertOnce(true);
        if (size > 0) b.setProgress(1000, (int) (got * 1000 / size), false).setContentText(got * 100 / size + "%");
        return b.build();
    }

    private void show(Item d) {
        try {
            ((NotificationManager) getSystemService(NOTIFICATION_SERVICE)).notify(NOTE, note(d.title, d.got, d.size));
        } catch (Exception e) { /* notifications are off: the download goes on */ }
    }
}
