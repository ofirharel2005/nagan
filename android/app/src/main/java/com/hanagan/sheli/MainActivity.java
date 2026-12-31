package com.hanagan.sheli;

import android.app.Activity;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.webkit.JavascriptInterface;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;

import org.json.JSONObject;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;

/** Shows the interface (assets/index.html) and fetches the lists from the user's server for it. */
public class MainActivity extends Activity {
    private static final String HOST = "app.local";
    static final String USER_AGENT = "HanaganSheli/1.0 (Android)";
    private WebView web;
    private Updates updates;
    private String link; // a Watchlist link that waits for the interface to start
    private boolean started;

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        updates = new Updates(this);
        if (state == null) link = linkIn(getIntent());
        web = new WebView(this);
        web.setBackgroundColor(0xFF0E1719);
        setContentView(web);
        WebSettings s = web.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        // A trailer starts by itself after its button was pressed.
        s.setMediaPlaybackRequiresUserGesture(false);
        s.setTextZoom(100);
        // Channel logos and posters are often served over plain http.
        s.setMixedContentMode(WebSettings.MIXED_CONTENT_ALWAYS_ALLOW);
        web.addJavascriptInterface(new Bridge(), "Native");
        web.setWebViewClient(new WebViewClient() {
            @Override
            public WebResourceResponse shouldInterceptRequest(WebView v, WebResourceRequest r) {
                Uri u = r.getUrl();
                if (!HOST.equals(u.getHost())) return null;
                if ("/api".equals(u.getPath())) return fetch(u.getQueryParameter("u"));
                if ("/img".equals(u.getPath())) return image(u.getQueryParameter("u"));
                if ("/".equals(u.getPath())) {
                    try {
                        return new WebResourceResponse("text/html", "utf-8", updates.page());
                    } catch (IOException e) {
                        return answer(500, "error", text(""));
                    }
                }
                return answer(404, "Not Found", text(""));
            }

            @Override
            public boolean shouldOverrideUrlLoading(WebView v, WebResourceRequest r) {
                return !HOST.equals(r.getUrl().getHost());
            }
        });
        web.loadUrl("https://" + HOST + "/");
        web.requestFocus();
    }

    /** The part after "?" of serieshub://open?..., or null. The interface only looks the title up and shows its page. */
    private static String linkIn(Intent i) {
        Uri u = i == null || !Intent.ACTION_VIEW.equals(i.getAction()) ? null : i.getData();
        if (u == null || !"serieshub".equals(u.getScheme()) || !u.isHierarchical()) return null;
        return u.getEncodedQuery();
    }

    private void openLink() {
        if (!started || link == null) return;
        String q = link;
        link = null;
        web.evaluateJavascript("window.openLink&&openLink(" + JSONObject.quote(q) + ")", null);
    }

    @Override
    protected void onNewIntent(Intent i) {
        super.onNewIntent(i);
        String q = linkIn(i);
        if (q == null) return;
        link = q;
        openLink();
    }

    private static InputStream text(String s) {
        return new ByteArrayInputStream(s.getBytes(StandardCharsets.UTF_8));
    }

    private static WebResourceResponse answer(int code, String reason, InputStream body) {
        WebResourceResponse r = new WebResourceResponse("application/json", "utf-8", body);
        r.setStatusCodeAndReasonPhrase(code, reason);
        return r;
    }

    /** Follows redirects, also between http and https. Null if the address is not a web address. */
    private static HttpURLConnection open(String address) throws IOException {
        URL url = new URL(address);
        for (int hop = 0; hop < 6; hop++) {
            String scheme = url.getProtocol();
            if (!scheme.equals("http") && !scheme.equals("https")) break;
            HttpURLConnection c = (HttpURLConnection) url.openConnection();
            c.setInstanceFollowRedirects(false); // the built-in one refuses http <-> https
            c.setConnectTimeout(15000);
            c.setReadTimeout(60000);
            c.setRequestProperty("User-Agent", USER_AGENT);
            int code = c.getResponseCode();
            String next = c.getHeaderField("Location");
            if (code >= 300 && code < 400 && next != null) {
                url = new URL(url, next);
                c.disconnect();
                continue;
            }
            return c;
        }
        return null;
    }

    private static WebResourceResponse fetch(String address) {
        try {
            HttpURLConnection c = open(address);
            if (c != null) {
                int code = c.getResponseCode();
                if (code >= 200 && code < 300) return answer(200, "OK", c.getInputStream());
                c.disconnect();
                return answer(code >= 400 ? code : 502, "Server error", text("{}"));
            }
        } catch (Exception e) {
            // falls through: the interface shows "could not connect"
        }
        return answer(504, "No connection", text("{}"));
    }

    /** A picture the WebView could not load by itself. Connects only when read, so others are not held up. */
    private static WebResourceResponse image(String address) {
        return new WebResourceResponse("image/jpeg", null, new InputStream() {
            private InputStream in;

            private InputStream in() throws IOException {
                if (in == null) {
                    HttpURLConnection c = open(address);
                    if (c == null || c.getResponseCode() != 200) throw new IOException("no picture");
                    in = c.getInputStream();
                }
                return in;
            }

            @Override
            public int read() throws IOException {
                return in().read();
            }

            @Override
            public int read(byte[] b, int off, int len) throws IOException {
                return in().read(b, off, len);
            }

            @Override
            public void close() throws IOException {
                if (in != null) in.close();
            }
        });
    }

    private class Bridge {
        /** request: {items:[{key,title,urls,start}], index, live} */
        @JavascriptInterface
        public void play(String request) {
            runOnUiThread(() -> {
                PlayerActivity.request = request;
                startActivity(new Intent(MainActivity.this, PlayerActivity.class));
            });
        }

        /** Opens the phone's own screen-cast chooser: the whole screen then shows on the TV. */
        @JavascriptInterface
        public void cast() {
            runOnUiThread(() -> {
                try {
                    startActivity(new Intent("android.settings.CAST_SETTINGS"));
                } catch (Exception e) {
                    try { startActivity(new Intent("android.settings.WIFI_DISPLAY_SETTINGS")); }
                    catch (Exception e2) { /* no screen-cast settings on this phone */ }
                }
            });
        }

        /** Keeps a film or an episode on the phone: {key,url,ext,title,meta}. */
        @JavascriptInterface
        public void download(String json) {
            runOnUiThread(() -> {
                if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission("android.permission.POST_NOTIFICATIONS") != PackageManager.PERMISSION_GRANTED)
                    requestPermissions(new String[]{"android.permission.POST_NOTIFICATIONS"}, 1);
                try { Downloads.add(MainActivity.this, json); } catch (Exception e) { /* a broken request: nothing is kept */ }
            });
        }

        @JavascriptInterface
        public String downloads() {
            return Downloads.list(MainActivity.this);
        }

        /** what: pause, resume or delete */
        @JavascriptInterface
        public void downloadDo(String key, String what) {
            runOnUiThread(() -> Downloads.act(MainActivity.this, key, what));
        }

        /** What is installed, so that the interface can tell whether the server has something newer. */
        @JavascriptInterface
        public String about() {
            return "{\"platform\":\"android\",\"app\":" + BuildConfig.VERSION_CODE + "}";
        }

        /** The interface started properly: keep the downloaded one. */
        @JavascriptInterface
        public void ready() {
            updates.confirm();
            runOnUiThread(() -> {
                started = true;
                openLink();
            });
        }

        @JavascriptInterface
        public void update(String kind, String url, String sha256) {
            new Thread(() -> {
                String state;
                try {
                    if (kind.equals("app")) {
                        updates.installApp(url, sha256);
                        state = "install";
                    } else if (kind.equals("app-later")) { // only brought; the installer opens another time
                        updates.fetchApp(url, sha256);
                        state = "fetched";
                    } else if (kind.equals("code-later")) { // shown the next time the page is loaded
                        updates.savePage(url, sha256);
                        state = "saved";
                    } else {
                        updates.savePage(url, sha256);
                        state = "reload";
                    }
                } catch (Exception e) {
                    state = kind.endsWith("-later") ? "later" : "permission".equals(e.getMessage()) ? "permission" : "error";
                }
                String done = state;
                runOnUiThread(() -> {
                    if (done.equals("reload")) web.loadUrl("https://" + HOST + "/");
                    else web.evaluateJavascript("onUpdate('" + done + "')", null);
                });
            }).start();
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        web.onResume();
        Downloads.wake(this);
        String result = PlayerActivity.result;
        if (result != null) {
            PlayerActivity.result = null;
            web.evaluateJavascript("window.onPlayed&&onPlayed(" + JSONObject.quote(result) + ")", null);
        }
    }

    @Override
    protected void onPause() {
        web.onPause();
        super.onPause();
    }

    @Override
    protected void onDestroy() {
        web.destroy();
        super.onDestroy();
    }

    @Override
    public void onBackPressed() {
        web.evaluateJavascript("window.goBack?goBack():false", handled -> {
            if (!"true".equals(handled)) finish();
        });
    }
}
