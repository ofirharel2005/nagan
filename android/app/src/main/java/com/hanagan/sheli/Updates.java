package com.hanagan.sheli;

import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.net.Uri;
import android.os.Build;

import androidx.core.content.FileProvider;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.security.MessageDigest;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Downloads new versions from the app's own repository, and only from there. */
class Updates {
    private static final String SOURCE = "https://raw.githubusercontent.com/ofirharel2005/nagan/";
    private static final Pattern VERSION = Pattern.compile("name=\"ui-version\" content=\"(\\d+)\"");
    private final Context context;
    private final File page;
    private final SharedPreferences prefs;

    Updates(Context c) {
        context = c;
        page = new File(c.getFilesDir(), "index.html");
        prefs = c.getSharedPreferences("updates", Context.MODE_PRIVATE);
    }

    /** The newer of the built-in and the downloaded interface; one that failed to start last time is dropped. */
    synchronized InputStream page() throws IOException {
        byte[] builtIn = readAll(context.getAssets().open("index.html"));
        if (page.exists()) {
            byte[] downloaded = readAll(new FileInputStream(page));
            if (!prefs.getBoolean("trying", false) && version(downloaded) > version(builtIn)) {
                prefs.edit().putBoolean("trying", true).commit();
                return new ByteArrayInputStream(downloaded);
            }
            page.delete();
            prefs.edit().remove("trying").commit();
        }
        return new ByteArrayInputStream(builtIn);
    }

    void confirm() {
        prefs.edit().remove("trying").apply();
    }

    private static int version(byte[] html) {
        Matcher m = VERSION.matcher(new String(html, java.nio.charset.StandardCharsets.UTF_8));
        return m.find() ? Integer.parseInt(m.group(1)) : 0;
    }

    synchronized void savePage(String url, String sha256) throws Exception {
        byte[] data = download(url, sha256);
        File temp = new File(context.getFilesDir(), "index.new");
        write(temp, data);
        if (!temp.renameTo(page)) throw new IOException("rename");
        prefs.edit().remove("trying").commit();
    }

    void installApp(String url, String sha256) throws Exception {
        // Android asks first that the app may install apps; without that the installer would never open
        if (Build.VERSION.SDK_INT >= 26 && !context.getPackageManager().canRequestPackageInstalls()) {
            Intent allow = new Intent(android.provider.Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                    Uri.parse("package:" + context.getPackageName()));
            context.startActivity(allow.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
            throw new IOException("permission");
        }
        File apk = fetchApp(url, sha256);
        boolean old = Build.VERSION.SDK_INT < 24;
        Uri uri = old ? Uri.fromFile(apk) : FileProvider.getUriForFile(context, "com.hanagan.sheli.files", apk);
        context.startActivity(new Intent(Intent.ACTION_VIEW)
                .setDataAndType(uri, "application/vnd.android.package-archive")
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_ACTIVITY_NEW_TASK));
    }

    /** Brings the app's file, or finds the one that was already brought. */
    synchronized File fetchApp(String url, String sha256) throws Exception {
        // Before Android 7 the installer reads only plain, shared files.
        File dir = new File(Build.VERSION.SDK_INT < 24 ? context.getExternalCacheDir() : context.getCacheDir(), "update");
        dir.mkdirs();
        File apk = new File(dir, "HanaganSheli.apk");
        if (apk.exists() && hash(readAll(new FileInputStream(apk))).equals(sha256)) return apk;
        write(apk, download(url, sha256));
        return apk;
    }

    private static String hash(byte[] data) throws Exception {
        StringBuilder hex = new StringBuilder();
        for (byte b : MessageDigest.getInstance("SHA-256").digest(data)) hex.append(String.format("%02x", b));
        return hex.toString();
    }

    private static byte[] download(String url, String sha256) throws Exception {
        if (!url.startsWith(SOURCE)) throw new IOException("address");
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        c.setConnectTimeout(15000);
        c.setReadTimeout(60000);
        if (c.getResponseCode() != 200) throw new IOException("status");
        byte[] data = readAll(c.getInputStream());
        if (!hash(data).equals(sha256)) throw new IOException("checksum");
        return data;
    }

    private static byte[] readAll(InputStream in) throws IOException {
        try (InputStream i = in) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buffer = new byte[65536];
            for (int n; (n = i.read(buffer)) > 0; ) out.write(buffer, 0, n);
            return out.toByteArray();
        }
    }

    private static void write(File f, byte[] data) throws IOException {
        try (FileOutputStream out = new FileOutputStream(f)) {
            out.write(data);
            out.getFD().sync();
        }
    }
}
