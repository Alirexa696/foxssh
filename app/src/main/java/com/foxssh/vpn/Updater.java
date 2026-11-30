package com.foxssh.vpn;

import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageInstaller;
import android.os.Build;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.InetSocketAddress;
import java.net.Proxy;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;

/** بررسی و نصب آپدیت از GitHub Releases. با VPN وصل، درخواست‌ها از داخل تونل می‌روند. */
final class Updater {
    private Updater() {}

    static final String REPO = "Alirexa696/foxssh";
    static final String REPO_URL = "https://github.com/" + REPO;
    static final String ACTION_INSTALL = "com.foxssh.vpn.INSTALL_STATUS";

    interface Progress {
        void onProgress(int percent);
    }

    static final class Info {
        String tag = "", version = "", notes = "", apkUrl = "", shaUrl = "";
        long size;
    }

    /** آخرین ریلیز؛ null یعنی ریلیزی وجود ندارد. */
    static Info latest() throws IOException {
        HttpURLConnection c = open("https://api.github.com/repos/" + REPO + "/releases/latest");
        c.setRequestProperty("Accept", "application/vnd.github+json");
        int code = c.getResponseCode();
        if (code == 404) return null;
        if (code != 200) throw new IOException("HTTP " + code);
        try (InputStream in = c.getInputStream()) {
            JSONObject j = new JSONObject(new String(readAll(in), StandardCharsets.UTF_8));
            Info i = new Info();
            i.tag = j.optString("tag_name");
            i.version = i.tag.startsWith("v") ? i.tag.substring(1) : i.tag;
            i.notes = j.optString("body");
            JSONArray as = j.optJSONArray("assets");
            if (as != null) {
                for (int k = 0; k < as.length(); k++) {
                    JSONObject a = as.getJSONObject(k);
                    String n = a.optString("name");
                    if (n.endsWith(".apk")) {
                        i.apkUrl = a.optString("browser_download_url");
                        i.size = a.optLong("size");
                    }
                }
                for (int k = 0; k < as.length(); k++) {
                    JSONObject a = as.getJSONObject(k);
                    if (a.optString("name").endsWith(".apk.sha256")) i.shaUrl = a.optString("browser_download_url");
                }
            }
            return i;
        } catch (org.json.JSONException e) {
            throw new IOException("bad response");
        } finally {
            c.disconnect();
        }
    }

    /** a جدیدتر از b است؟ (نسخه‌های x.y.z) */
    static boolean newer(String a, String b) {
        int[] x = parse(a), y = parse(b);
        for (int i = 0; i < 3; i++) {
            if (x[i] != y[i]) return x[i] > y[i];
        }
        return false;
    }

    private static int[] parse(String v) {
        int[] r = new int[3];
        String[] p = v.replaceAll("[^0-9.]", "").split("\\.");
        for (int i = 0; i < 3 && i < p.length; i++) {
            try {
                r[i] = Integer.parseInt(p[i]);
            } catch (NumberFormatException ignored) {
            }
        }
        return r;
    }

    static File download(Context ctx, Info info, Progress cb) throws IOException {
        File dir = new File(ctx.getCacheDir(), "update");
        if (!dir.isDirectory() && !dir.mkdirs()) throw new IOException("cache");
        File[] old = dir.listFiles();
        if (old != null) for (File f : old) f.delete();
        File out = new File(dir, "FoxVPN-" + info.version + ".apk");

        String expected = "";
        if (!info.shaUrl.isEmpty()) {
            HttpURLConnection h = open(info.shaUrl);
            try (InputStream in = h.getInputStream()) {
                expected = new String(readAll(in), StandardCharsets.UTF_8).trim().split("\\s+")[0].toLowerCase();
            } catch (IOException ignored) {
                // بدون checksum هم ادامه می‌دهیم؛ امضای اندروید خودش معتبر بودن APK را چک می‌کند
            } finally {
                h.disconnect();
            }
        }

        HttpURLConnection c = open(info.apkUrl);
        if (c.getResponseCode() != 200) throw new IOException("HTTP " + c.getResponseCode());
        long total = c.getContentLengthLong() > 0 ? c.getContentLengthLong() : info.size;
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            try (InputStream in = c.getInputStream(); OutputStream os = new FileOutputStream(out)) {
                byte[] buf = new byte[32768];
                long got = 0;
                int last = -1, n;
                while ((n = in.read(buf)) > 0) {
                    os.write(buf, 0, n);
                    md.update(buf, 0, n);
                    got += n;
                    if (total > 0) {
                        int pct = (int) (got * 100 / total);
                        if (pct != last) {
                            last = pct;
                            cb.onProgress(pct);
                        }
                    }
                }
            }
            if (!expected.isEmpty()) {
                StringBuilder sb = new StringBuilder();
                for (byte b : md.digest()) sb.append(String.format("%02x", b));
                if (!sb.toString().equals(expected)) {
                    out.delete();
                    throw new IOException("checksum");
                }
            }
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IOException(e);
        } finally {
            c.disconnect();
        }
        return out;
    }

    /** نصب با PackageInstaller؛ سیستم خودش تأیید کاربر را می‌پرسد. */
    static void install(Context ctx, File apk) throws IOException {
        PackageInstaller pi = ctx.getPackageManager().getPackageInstaller();
        PackageInstaller.SessionParams sp = new PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL);
        int id = pi.createSession(sp);
        try (PackageInstaller.Session s = pi.openSession(id)) {
            try (OutputStream out = s.openWrite("FoxVPN.apk", 0, apk.length());
                 InputStream in = new FileInputStream(apk)) {
                byte[] buf = new byte[32768];
                int n;
                while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
                s.fsync(out);
            }
            Intent i = new Intent(ctx, InstallReceiver.class).setAction(ACTION_INSTALL);
            int flags = PendingIntent.FLAG_UPDATE_CURRENT | (Build.VERSION.SDK_INT >= 31 ? PendingIntent.FLAG_MUTABLE : 0);
            PendingIntent pe = PendingIntent.getBroadcast(ctx, id, i, flags);
            s.commit(pe.getIntentSender());
        }
    }

    private static HttpURLConnection open(String url) throws IOException {
        Proxy proxy = VpnState.socksPort > 0
                ? new Proxy(Proxy.Type.SOCKS, new InetSocketAddress("127.0.0.1", VpnState.socksPort))
                : Proxy.NO_PROXY;
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection(proxy);
        c.setConnectTimeout(12000);
        c.setReadTimeout(25000);
        c.setInstanceFollowRedirects(true);
        c.setRequestProperty("User-Agent", "FoxVPN-Android");
        return c;
    }

    private static byte[] readAll(InputStream in) throws IOException {
        java.io.ByteArrayOutputStream bo = new java.io.ByteArrayOutputStream();
        byte[] b = new byte[8192];
        int n;
        while ((n = in.read(b)) > 0) bo.write(b, 0, n);
        return bo.toByteArray();
    }
}
