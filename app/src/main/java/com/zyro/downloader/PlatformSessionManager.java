package com.zyro.downloader;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.os.Build;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import android.view.ViewGroup;
import android.webkit.CookieManager;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.security.KeyStore;
import java.util.Iterator;
import java.util.Locale;

import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;

/**
 * In-app platform sign-in. WebView owns the live cookie jar; Zyro stores only
 * an AES-GCM encrypted snapshot and materializes a private, short-lived
 * Netscape jar for yt-dlp/CurlCFFI calls. Cookie values are never logged.
 */
public final class PlatformSessionManager {
    private static final String STORE = "platform-sessions.enc";
    private static final String TEMP_JAR = "platform-session-cookies.txt";
    private static final String KEY_ALIAS = "com.zyro.downloader.platform.sessions.v1";

    private static final class Provider {
        final String id;
        final String label;
        final String loginUrl;
        final String baseDomain;
        final String[] origins;
        final String[] authNames;
        Provider(String id, String label, String loginUrl, String baseDomain,
                 String[] origins, String[] authNames) {
            this.id=id; this.label=label; this.loginUrl=loginUrl; this.baseDomain=baseDomain;
            this.origins=origins; this.authNames=authNames;
        }
    }

    private static final Provider[] PROVIDERS = new Provider[]{
        new Provider("facebook","Facebook","https://www.facebook.com/login/","facebook.com",
            new String[]{"www.facebook.com","facebook.com","m.facebook.com"},new String[]{"c_user","xs"}),
        new Provider("instagram","Instagram","https://www.instagram.com/accounts/login/","instagram.com",
            new String[]{"www.instagram.com","instagram.com"},new String[]{"sessionid"}),
        new Provider("tiktok","TikTok","https://www.tiktok.com/login","tiktok.com",
            new String[]{"www.tiktok.com","tiktok.com","m.tiktok.com"},new String[]{"sessionid","sid_tt"}),
        new Provider("snapchat","Snapchat","https://accounts.snapchat.com/","snapchat.com",
            new String[]{"accounts.snapchat.com","www.snapchat.com","snapchat.com"},new String[]{"web_client_session_id","sc-cookies","xsrf_token"}),
        new Provider("x","X / Twitter","https://x.com/i/flow/login","x.com",
            new String[]{"x.com","www.x.com","twitter.com","www.twitter.com"},new String[]{"auth_token","ct0"}),
        new Provider("threads","Threads","https://www.threads.net/login","threads.net",
            new String[]{"www.threads.net","threads.net","www.threads.com","threads.com"},new String[]{"sessionid"})
    };

    private PlatformSessionManager() { }

    public static String[] providerLabels() {
        String[] labels = new String[PROVIDERS.length];
        for (int i=0;i<PROVIDERS.length;i++) labels[i]=PROVIDERS[i].label;
        return labels;
    }

    public static String[] providerIds() {
        String[] ids = new String[PROVIDERS.length];
        for (int i=0;i<PROVIDERS.length;i++) ids[i]=PROVIDERS[i].id;
        return ids;
    }

    public static void showLoginDialog(Activity activity, String providerId, Runnable onSaved) {
        final Provider provider = find(providerId);
        if (provider == null || activity == null || activity.isFinishing()) return;

        LinearLayout root = new LinearLayout(activity);
        root.setOrientation(LinearLayout.VERTICAL);
        int pad = Ui.dp(activity, 12);
        root.setPadding(pad, pad, pad, pad);
        TextView status = new TextView(activity);
        status.setText("Sign in normally. Zyro captures the authenticated session and stores it encrypted on this device.");
        status.setTextSize(12);
        status.setPadding(0, 0, 0, Ui.dp(activity, 8));
        root.addView(status, new LinearLayout.LayoutParams(-1, -2));

        WebView web = new WebView(activity);
        WebSettings settings = web.getSettings();
        settings.setJavaScriptEnabled(true);
        settings.setDomStorageEnabled(true);
        settings.setDatabaseEnabled(true);
        settings.setUserAgentString(WebSettings.getDefaultUserAgent(activity));
        CookieManager cookies = CookieManager.getInstance();
        cookies.setAcceptCookie(true);
        if (Build.VERSION.SDK_INT >= 21) cookies.setAcceptThirdPartyCookies(web, true);
        root.addView(web, new LinearLayout.LayoutParams(-1, Ui.dp(activity, 440)));

        AlertDialog dialog = new AlertDialog.Builder(activity)
            .setTitle("Sign in to " + provider.label)
            .setView(root)
            .setNegativeButton("Close", (d,w) -> { })
            .setPositiveButton("Save session", null)
            .create();

        web.setWebViewClient(new WebViewClient() {
            @Override public void onPageFinished(WebView view, String url) {
                try {
                    cookies.flush();
                    if (capture(activity, provider, view.getSettings().getUserAgentString(), true)) {
                        status.setText("Authenticated session captured and encrypted.");
                        if (dialog.isShowing()) dialog.getButton(AlertDialog.BUTTON_POSITIVE).setText("Session saved");
                    } else {
                        status.setText("Complete sign-in. Zyro will capture the session when authentication cookies appear.");
                    }
                } catch (Exception ignored) {
                    status.setText("Session capture is waiting. You can retry Save session after sign-in.");
                }
            }
        });
        dialog.setOnShowListener(ignored -> {
            Button save = dialog.getButton(AlertDialog.BUTTON_POSITIVE);
            save.setOnClickListener(v -> {
                if (capture(activity, provider, web.getSettings().getUserAgentString(), false)) {
                    status.setText("Session saved encrypted in Zyro's private storage.");
                    if (onSaved != null) onSaved.run();
                    dialog.dismiss();
                } else {
                    status.setText("No session cookies found yet. Finish signing in, then save again.");
                }
            });
        });
        dialog.setOnDismissListener(ignored -> {
            try { web.stopLoading(); web.loadUrl("about:blank"); web.destroy(); } catch (Exception ignored2) { }
        });
        dialog.show();
        web.loadUrl(provider.loginUrl);
    }

    private static boolean capture(Context context, Provider provider, String userAgent, boolean authRequired) {
        try {
            CookieManager manager = CookieManager.getInstance();
            JSONObject store = readStore(context);
            JSONObject session = new JSONObject();
            JSONArray origins = new JSONArray();
            boolean any = false;
            boolean authenticated = false;
            for (String host : provider.origins) {
                String header = manager.getCookie("https://" + host + "/");
                if (header == null || header.trim().isEmpty()) continue;
                any = true;
                origins.put(new JSONObject().put("host", host).put("header", header));
                authenticated |= hasAuthCookie(header, provider.authNames);
            }
            if (!any || (authRequired && !authenticated)) return false;
            session.put("provider", provider.id);
            session.put("base_domain", provider.baseDomain);
            session.put("user_agent", userAgent == null ? "" : userAgent);
            session.put("saved_at", System.currentTimeMillis());
            session.put("origins", origins);
            store.put(provider.id, session);
            writeStore(context, store);
            return true;
        } catch (Exception ignored) {
            return false;
        }
    }

    private static boolean hasAuthCookie(String header, String[] names) {
        for (String part : header.split(";")) {
            int split = part.indexOf('=');
            if (split <= 0) continue;
            String name = part.substring(0, split).trim();
            for (String expected : names) if (expected.equalsIgnoreCase(name)) return true;
        }
        return false;
    }

    /** Refresh encrypted snapshots from the WebView cookie store, then build a private Netscape jar. */
    public static synchronized File materializeCookieFile(Context context, File legacyJar) {
        try {
            JSONObject store = readStore(context);
            boolean changed = false;
            CookieManager manager = CookieManager.getInstance();
            for (Provider provider : PROVIDERS) {
                JSONObject previous = store.optJSONObject(provider.id);
                if (previous == null) continue;
                JSONArray origins = new JSONArray();
                boolean authenticated = false;
                for (String host : provider.origins) {
                    String header = manager.getCookie("https://" + host + "/");
                    if (header == null || header.trim().isEmpty()) continue;
                    origins.put(new JSONObject().put("host", host).put("header", header));
                    authenticated |= hasAuthCookie(header, provider.authNames);
                }
                if (authenticated && origins.length() > 0) {
                    previous.put("origins", origins);
                    previous.put("saved_at", System.currentTimeMillis());
                    store.put(provider.id, previous);
                    changed = true;
                }
            }
            if (changed) writeStore(context, store);

            StringBuilder jar = new StringBuilder("# Netscape HTTP Cookie File\n");
            if (legacyJar != null && legacyJar.isFile()) {
                try (BufferedReader reader = new BufferedReader(new InputStreamReader(
                        new FileInputStream(legacyJar), StandardCharsets.UTF_8))) {
                    String line;
                    while ((line = reader.readLine()) != null) {
                        if (!line.trim().isEmpty() && (!line.startsWith("#") || line.startsWith("#HttpOnly_"))) jar.append(line).append('\n');
                    }
                }
            }
            Iterator<String> keys = store.keys();
            while (keys.hasNext()) {
                String id = keys.next();
                Provider provider = find(id);
                JSONObject session = store.optJSONObject(id);
                if (provider == null || session == null) continue;
                JSONArray origins = session.optJSONArray("origins");
                if (origins == null) continue;
                for (int i=0;i<origins.length();i++) {
                    JSONObject origin = origins.optJSONObject(i);
                    if (origin == null) continue;
                    String header = origin.optString("header", "");
                    for (String part : header.split(";")) {
                        int split = part.indexOf('=');
                        if (split <= 0) continue;
                        String name = part.substring(0, split).trim();
                        String value = part.substring(split + 1).trim();
                        if (name.isEmpty() || name.indexOf('\t') >= 0 || name.indexOf('\n') >= 0
                                || value.indexOf('\t') >= 0 || value.indexOf('\n') >= 0) continue;
                        String host = origin.optString("host", provider.baseDomain).toLowerCase(Locale.ROOT);
                        String cookieDomain = (host.equals(provider.baseDomain) || host.endsWith("." + provider.baseDomain))
                            ? provider.baseDomain : host.replaceFirst("^www\\.", "");
                        jar.append('.').append(cookieDomain)
                            .append("\tTRUE\t/\tTRUE\t0\t").append(name).append('\t').append(value).append('\n');

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.os.Build;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import android.view.ViewGroup;
import android.webkit.CookieManager;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.security.KeyStore;
import java.util.Iterator;
import java.util.Locale;

import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;

/**
 * In-app platform sign-in. WebView owns the live cookie jar; Zyro stores only
 * an AES-GCM encrypted snapshot and materializes a private, short-lived
 * Netscape jar for yt-dlp/CurlCFFI calls. Cookie values are never logged.
 */
public final class PlatformSessionManager {
    private static final String STORE = "platform-sessions.enc";
    private static final String TEMP_JAR = "platform-session-cookies.txt";
    private static final String KEY_ALIAS = "com.zyro.downloader.platform.sessions.v1";

    private static final class Provider {
        final String id;
        final String label;
        final String loginUrl;
        final String baseDomain;
        final String[] origins;
        final String[] authNames;
        Provider(String id, String label, String loginUrl, String baseDomain,
                 String[] origins, String[] authNames) {
            this.id=id; this.label=label; this.loginUrl=loginUrl; this.baseDomain=baseDomain;
            this.origins=origins; this.authNames=authNames;
        }
    }

    private static final Provider[] PROVIDERS = new Provider[]{
        new Provider("facebook","Facebook","https://www.facebook.com/login/","facebook.com",
            new String[]{"www.facebook.com","facebook.com","m.facebook.com"},new String[]{"c_user","xs"}),
        new Provider("instagram","Instagram","https://www.instagram.com/accounts/login/","instagram.com",
            new String[]{"www.instagram.com","instagram.com"},new String[]{"sessionid"}),
        new Provider("tiktok","TikTok","https://www.tiktok.com/login","tiktok.com",
            new String[]{"www.tiktok.com","tiktok.com","m.tiktok.com"},new String[]{"sessionid","sid_tt"}),
        new Provider("snapchat","Snapchat","https://accounts.snapchat.com/","snapchat.com",
            new String[]{"accounts.snapchat.com","www.snapchat.com","snapchat.com"},new String[]{"web_client_session_id","sc-cookies","xsrf_token"}),
        new Provider("x","X / Twitter","https://x.com/i/flow/login","x.com",
            new String[]{"x.com","www.x.com","twitter.com","www.twitter.com"},new String[]{"auth_token","ct0"}),
        new Provider("threads","Threads","https://www.threads.net/login","threads.net",
            new String[]{"www.threads.net","threads.net","www.threads.com","threads.com"},new String[]{"sessionid"})
    };

    private PlatformSessionManager() { }

    public static String[] providerLabels() {
        String[] labels = new String[PROVIDERS.length];
        for (int i=0;i<PROVIDERS.length;i++) labels[i]=PROVIDERS[i].label;
        return labels;
    }

    public static String[] providerIds() {
        String[] ids = new String[PROVIDERS.length];
        for (int i=0;i<PROVIDERS.length;i++) ids[i]=PROVIDERS[i].id;
        return ids;
    }

    public static void showLoginDialog(Activity activity, String providerId, Runnable onSaved) {
        final Provider provider = find(providerId);
        if (provider == null || activity == null || activity.isFinishing()) return;

        LinearLayout root = new LinearLayout(activity);
        root.setOrientation(LinearLayout.VERTICAL);
        int pad = Ui.dp(activity, 12);
        root.setPadding(pad, pad, pad, pad);
        TextView status = new TextView(activity);
        status.setText("Sign in normally. Zyro captures the authenticated session and stores it encrypted on this device.");
        status.setTextSize(12);
        status.setPadding(0, 0, 0, Ui.dp(activity, 8));
        root.addView(status, new LinearLayout.LayoutParams(-1, -2));

        WebView web = new WebView(activity);
        WebSettings settings = web.getSettings();
        settings.setJavaScriptEnabled(true);
        settings.setDomStorageEnabled(true);
        settings.setDatabaseEnabled(true);
        settings.setUserAgentString(WebSettings.getDefaultUserAgent(activity));
        CookieManager cookies = CookieManager.getInstance();
        cookies.setAcceptCookie(true);
        if (Build.VERSION.SDK_INT >= 21) cookies.setAcceptThirdPartyCookies(web, true);
        root.addView(web, new LinearLayout.LayoutParams(-1, Ui.dp(activity, 440)));

        AlertDialog dialog = new AlertDialog.Builder(activity)
            .setTitle("Sign in to " + provider.label)
            .setView(root)
            .setNegativeButton("Close", (d,w) -> { })
            .setPositiveButton("Save session", null)
            .create();

        web.setWebViewClient(new WebViewClient() {
            @Override public void onPageFinished(WebView view, String url) {
                try {
                    cookies.flush();
                    if (capture(activity, provider, view.getSettings().getUserAgentString(), true)) {
                        status.setText("Authenticated session captured and encrypted.");
                        if (dialog.isShowing()) dialog.getButton(AlertDialog.BUTTON_POSITIVE).setText("Session saved");
                    } else {
                        status.setText("Complete sign-in. Zyro will capture the session when authentication cookies appear.");
                    }
                } catch (Exception ignored) {
                    status.setText("Session capture is waiting. You can retry Save session after sign-in.");
                }
            }
        });
        dialog.setOnShowListener(ignored -> {
            Button save = dialog.getButton(AlertDialog.BUTTON_POSITIVE);
            save.setOnClickListener(v -> {
                if (capture(activity, provider, web.getSettings().getUserAgentString(), false)) {
                    status.setText("Session saved encrypted in Zyro's private storage.");
                    if (onSaved != null) onSaved.run();
                    dialog.dismiss();
                } else {
                    status.setText("No session cookies found yet. Finish signing in, then save again.");
                }
            });
        });
        dialog.setOnDismissListener(ignored -> {
            try { web.stopLoading(); web.loadUrl("about:blank"); web.destroy(); } catch (Exception ignored2) { }
        });
        dialog.show();
        web.loadUrl(provider.loginUrl);
    }

    private static boolean capture(Context context, Provider provider, String userAgent, boolean authRequired) {
        try {
            CookieManager manager = CookieManager.getInstance();
            JSONObject store = readStore(context);
            JSONObject session = new JSONObject();
            JSONArray origins = new JSONArray();
            boolean any = false;
            boolean authenticated = false;
            for (String host : provider.origins) {
                String header = manager.getCookie("https://" + host + "/");
                if (header == null || header.trim().isEmpty()) continue;
                any = true;
                origins.put(new JSONObject().put("host", host).put("header", header));
                authenticated |= hasAuthCookie(header, provider.authNames);
            }
            if (!any || (authRequired && !authenticated)) return false;
            session.put("provider", provider.id);
            session.put("base_domain", provider.baseDomain);
            session.put("user_agent", userAgent == null ? "" : userAgent);
            session.put("saved_at", System.currentTimeMillis());
            session.put("origins", origins);
            store.put(provider.id, session);
            writeStore(context, store);
            return true;
        } catch (Exception ignored) {
            return false;
        }
    }

    private static boolean hasAuthCookie(String header, String[] names) {
        for (String part : header.split(";")) {
            int split = part.indexOf('=');
            if (split <= 0) continue;
            String name = part.substring(0, split).trim();
            for (String expected : names) if (expected.equalsIgnoreCase(name)) return true;
        }
        return false;
    }

    /** Refresh encrypted snapshots from the WebView cookie store, then build a private Netscape jar. */
    public static synchronized File materializeCookieFile(Context context, File legacyJar) {
        try {
            JSONObject store = readStore(context);
            boolean changed = false;
            CookieManager manager = CookieManager.getInstance();
            for (Provider provider : PROVIDERS) {
                JSONObject previous = store.optJSONObject(provider.id);
                if (previous == null) continue;
                JSONArray origins = new JSONArray();
                boolean authenticated = false;
                for (String host : provider.origins) {
                    String header = manager.getCookie("https://" + host + "/");
                    if (header == null || header.trim().isEmpty()) continue;
                    origins.put(new JSONObject().put("host", host).put("header", header));
                    authenticated |= hasAuthCookie(header, provider.authNames);
                }
                if (authenticated && origins.length() > 0) {
                    previous.put("origins", origins);
                    previous.put("saved_at", System.currentTimeMillis());
                    store.put(provider.id, previous);
                    changed = true;
                }
            }
            if (changed) writeStore(context, store);

            StringBuilder jar = new StringBuilder("# Netscape HTTP Cookie File\n");
            if (legacyJar != null && legacyJar.isFile()) {
                try (BufferedReader reader = new BufferedReader(new InputStreamReader(
                        new FileInputStream(legacyJar), StandardCharsets.UTF_8))) {
                    String line;
                    while ((line = reader.readLine()) != null) {
                        if (!line.trim().isEmpty() && !line.startsWith("#")) jar.append(line).append('\n');
                    }
                }
            }
            Iterator<String> keys = store.keys();
            while (keys.hasNext()) {
                String id = keys.next();
                Provider provider = find(id);
                JSONObject session = store.optJSONObject(id);
                if (provider == null || session == null) continue;
                JSONArray origins = session.optJSONArray("origins");
                if (origins == null) continue;
                for (int i=0;i<origins.length();i++) {
                    JSONObject origin = origins.optJSONObject(i);
                    if (origin == null) continue;
                    String header = origin.optString("header", "");
                    for (String part : header.split(";")) {
                        int split = part.indexOf('=');
                        if (split <= 0) continue;
                        String name = part.substring(0, split).trim();
                        String value = part.substring(split + 1).trim();
                        if (name.isEmpty() || name.indexOf('\t') >= 0 || name.indexOf('\n') >= 0
                                || value.indexOf('\t') >= 0 || value.indexOf('\n') >= 0) continue;
                        jar.append('.').append(provider.baseDomain)
                            .append("\tTRUE\t/\tTRUE\t0\t").append(name).append('\t').append(value).append('\n');
                    }
                }
            }
            if (jar.length() <= "# Netscape HTTP Cookie File\n".length()) {
                File temp = new File(context.getCacheDir(), TEMP_JAR);
                if (temp.exists()) temp.delete();
                return legacyJar != null && legacyJar.isFile() && legacyJar.length() > 0 ? legacyJar : null;
            }
            File temp = new File(context.getCacheDir(), TEMP_JAR);
            if (temp.exists() && !temp.delete()) return null;
            try (FileOutputStream out = new FileOutputStream(temp, false)) {
                out.write(jar.toString().getBytes(StandardCharsets.UTF_8));
                out.flush();
            }
            temp.setReadable(false, false); temp.setReadable(true, true);
            temp.setWritable(false, true);
            return temp;
        } catch (Exception ignored) {
            return legacyJar != null && legacyJar.isFile() && legacyJar.length() > 0 ? legacyJar : null;
        }
    }

    public static synchronized boolean hasAnySession(Context context) {
        try { return readStore(context).length() > 0; }
        catch (Exception ignored) { return false; }
    }

    public static synchronized void clear(Context context) {
        File encrypted = new File(context.getFilesDir(), STORE);
        File temp = new File(context.getCacheDir(), TEMP_JAR);
        File pending = new File(context.getFilesDir(), STORE + ".tmp");
        if (encrypted.exists()) encrypted.delete();
        if (temp.exists()) temp.delete();
        if (pending.exists()) pending.delete();
        try { CookieManager.getInstance().removeAllCookies(null); CookieManager.getInstance().flush(); }
        catch (Exception ignored) { }
        try {
            KeyStore keyStore = KeyStore.getInstance("AndroidKeyStore");
            keyStore.load(null);
            if (keyStore.containsAlias(KEY_ALIAS)) keyStore.deleteEntry(KEY_ALIAS);
        } catch (Exception ignored) { }
    }

    private static Provider find(String id) {
        if (id == null) return null;
        for (Provider provider : PROVIDERS) if (provider.id.equalsIgnoreCase(id)) return provider;
        return null;
    }

    private static JSONObject readStore(Context context) throws Exception {
        File file = new File(context.getFilesDir(), STORE);
        if (!file.isFile() || file.length() < 14) return new JSONObject();
        byte[] all;
        try (FileInputStream in = new FileInputStream(file); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            byte[] buffer = new byte[4096]; int count;
            while ((count = in.read(buffer)) != -1) out.write(buffer, 0, count);
            all = out.toByteArray();
        }
        int ivLength = all[0] & 0xff;
        if (ivLength < 12 || all.length <= 1 + ivLength) return new JSONObject();
        byte[] iv = new byte[ivLength];
        System.arraycopy(all, 1, iv, 0, ivLength);
        byte[] encrypted = new byte[all.length - 1 - ivLength];
        System.arraycopy(all, 1 + ivLength, encrypted, 0, encrypted.length);
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.DECRYPT_MODE, key(), new GCMParameterSpec(128, iv));
        return new JSONObject(new String(cipher.doFinal(encrypted), StandardCharsets.UTF_8));
    }

    private static void writeStore(Context context, JSONObject store) throws Exception {
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.ENCRYPT_MODE, key());
        byte[] iv = cipher.getIV();
        byte[] encrypted = cipher.doFinal(store.toString().getBytes(StandardCharsets.UTF_8));
        File file = new File(context.getFilesDir(), STORE);
        File temp = new File(context.getFilesDir(), STORE + ".tmp");
        if (temp.exists()) temp.delete();
        try (FileOutputStream out = new FileOutputStream(temp, false)) {
            out.write(iv.length);
            out.write(iv);
            out.write(encrypted);
            out.flush();
        }
        temp.setReadable(false, false); temp.setReadable(true, true);
        temp.setWritable(false, true);
        if (file.exists() && !file.delete()) throw new IllegalStateException("Could not replace encrypted session store");
        if (!temp.renameTo(file)) throw new IllegalStateException("Could not commit encrypted session store");
    }

    private static SecretKey key() throws Exception {
        KeyStore store = KeyStore.getInstance("AndroidKeyStore");
        store.load(null);
        if (!store.containsAlias(KEY_ALIAS)) {
            KeyGenerator generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore");
            generator.init(new KeyGenParameterSpec.Builder(KEY_ALIAS,
                    KeyProperties.PURPOSE_ENCRYPT | KeyProperties.PURPOSE_DECRYPT)
                    .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                    .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                    .setRandomizedEncryptionRequired(true)
                    .build());
            return generator.generateKey();
        }
        return (SecretKey) store.getKey(KEY_ALIAS, null);
    }
}
