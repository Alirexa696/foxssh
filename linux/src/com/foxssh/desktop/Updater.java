package com.foxssh.desktop;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.IntConsumer;

/** بررسی و نصب آپدیت از GitHub Releases (لینوکس: deb، ویندوز: Setup.exe). */
final class Updater {
    private Updater() {}

    static final String REPO = "Alirexa696/foxssh";
    static final String REPO_URL = "https://github.com/" + REPO;

    static final class Info {
        String tag = "", version = "", notes = "", url = "", shaUrl = "", name = "";
        long size;
    }

    static String current() {
        try (InputStream in = Updater.class.getResourceAsStream("/version.txt")) {
            if (in != null) {
                String v = new String(in.readAllBytes(), StandardCharsets.UTF_8).trim();
                if (!v.isEmpty()) return v;
            }
        } catch (IOException ignored) {
        }
        return "dev";
    }

    /** آخرین ریلیز؛ null یعنی ریلیزی منتشر نشده. */
    @SuppressWarnings("unchecked")
    static Info latest() throws IOException {
        HttpURLConnection c = open("https://api.github.com/repos/" + REPO + "/releases/latest");
        c.setRequestProperty("Accept", "application/vnd.github+json");
        int code = c.getResponseCode();
        if (code == 404) return null;
        if (code != 200) throw new IOException("HTTP " + code);
        Object root;
        try (InputStream in = c.getInputStream()) {
            root = new Json(new String(in.readAllBytes(), StandardCharsets.UTF_8)).value();
        } finally {
            c.disconnect();
        }
        if (!(root instanceof Map)) throw new IOException("bad response");
        Map<String, Object> j = (Map<String, Object>) root;
        Info i = new Info();
        i.tag = str(j.get("tag_name"));
        i.version = i.tag.startsWith("v") ? i.tag.substring(1) : i.tag;
        i.notes = str(j.get("body"));
        Object as = j.get("assets");
        if (as instanceof List) {
            String want = wantedSuffix();
            for (Object o : (List<Object>) as) {
                Map<String, Object> a = (Map<String, Object>) o;
                String n = str(a.get("name"));
                if (matches(n)) {
                    i.name = n;
                    i.url = str(a.get("browser_download_url"));
                    Object sz = a.get("size");
                    i.size = sz instanceof Number ? ((Number) sz).longValue() : 0;
                }
            }
            if (!i.name.isEmpty()) {
                for (Object o : (List<Object>) as) {
                    Map<String, Object> a = (Map<String, Object>) o;
                    if (str(a.get("name")).equals(i.name + ".sha256")) i.shaUrl = str(a.get("browser_download_url"));
                }
            }
        }
        return i;
    }

    private static String wantedSuffix() {
        return Platform.WIN ? ".exe" : ".deb";
    }

    private static boolean matches(String n) {
        if (Platform.WIN) return n.startsWith("FoxVPN-Setup") && n.endsWith(".exe");
        String arch = System.getProperty("os.arch", "").toLowerCase(Locale.ROOT);
        String a = arch.contains("aarch64") || arch.contains("arm64") ? "arm64" : "amd64";
        return n.endsWith(".deb") && n.contains(a);
    }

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

    static Path download(Info info, IntConsumer progress) throws IOException {
        String expected = "";
        if (!info.shaUrl.isEmpty()) {
            HttpURLConnection h = open(info.shaUrl);
            try (InputStream in = h.getInputStream()) {
                expected = new String(in.readAllBytes(), StandardCharsets.UTF_8).trim().split("\\s+")[0].toLowerCase(Locale.ROOT);
            } catch (IOException ignored) {
            } finally {
                h.disconnect();
            }
        }
        Path dir = Files.createTempDirectory("foxvpn-update");
        Path out = dir.resolve(info.name);
        HttpURLConnection c = open(info.url);
        if (c.getResponseCode() != 200) throw new IOException("HTTP " + c.getResponseCode());
        long total = c.getContentLengthLong() > 0 ? c.getContentLengthLong() : info.size;
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            try (InputStream in = c.getInputStream(); OutputStream os = Files.newOutputStream(out)) {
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
                            progress.accept(pct);
                        }
                    }
                }
            }
            if (!expected.isEmpty()) {
                StringBuilder sb = new StringBuilder();
                for (byte b : md.digest()) sb.append(String.format("%02x", b));
                if (!sb.toString().equals(expected)) {
                    Files.deleteIfExists(out);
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

    /**
     * نصب فایل دانلودشده. لینوکس: pkexec apt-get install؛ ویندوز: اجرای Setup و خروج از برنامه.
     * @return null اگر موفق، وگرنه پیام خطا
     */
    static String install(Path file) {
        try {
            if (Platform.WIN) {
                WinCtl.stop();
                new ProcessBuilder(file.toString(), "/CLOSEAPPLICATIONS").start();
                return null;
            }
            Process p = new ProcessBuilder("pkexec", "env", "DEBIAN_FRONTEND=noninteractive",
                    "apt-get", "install", "-y", file.toString()).redirectErrorStream(true).start();
            byte[] out = p.getInputStream().readAllBytes();
            int rc = p.waitFor();
            if (rc == 0) return null;
            if (rc == 126 || rc == 127) return "cancelled";
            String t = new String(out, StandardCharsets.UTF_8).trim();
            return t.length() > 400 ? t.substring(t.length() - 400) : t;
        } catch (Exception e) {
            return e.getMessage() == null ? e.toString() : e.getMessage();
        }
    }

    private static HttpURLConnection open(String url) throws IOException {
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        c.setConnectTimeout(12000);
        c.setReadTimeout(25000);
        c.setInstanceFollowRedirects(true);
        c.setRequestProperty("User-Agent", "FoxVPN-Desktop");
        return c;
    }

    private static String str(Object o) {
        return o instanceof String ? (String) o : "";
    }

    /** پارسر کوچک JSON (فقط برای پاسخ GitHub). */
    private static final class Json {
        private final String s;
        private int i;

        Json(String s) {
            this.s = s;
        }

        Object value() throws IOException {
            ws();
            if (i >= s.length()) throw new IOException("json");
            char c = s.charAt(i);
            if (c == '{') {
                Map<String, Object> m = new HashMap<>();
                i++;
                ws();
                if (s.charAt(i) == '}') { i++; return m; }
                while (true) {
                    ws();
                    String k = string();
                    ws();
                    expect(':');
                    m.put(k, value());
                    ws();
                    if (s.charAt(i) == ',') { i++; continue; }
                    expect('}');
                    return m;
                }
            }
            if (c == '[') {
                List<Object> l = new ArrayList<>();
                i++;
                ws();
                if (s.charAt(i) == ']') { i++; return l; }
                while (true) {
                    l.add(value());
                    ws();
                    if (s.charAt(i) == ',') { i++; continue; }
                    expect(']');
                    return l;
                }
            }
            if (c == '"') return string();
            if (s.startsWith("true", i)) { i += 4; return Boolean.TRUE; }
            if (s.startsWith("false", i)) { i += 5; return Boolean.FALSE; }
            if (s.startsWith("null", i)) { i += 4; return null; }
            int st = i;
            while (i < s.length() && "+-0123456789.eE".indexOf(s.charAt(i)) >= 0) i++;
            if (st == i) throw new IOException("json");
            return Double.parseDouble(s.substring(st, i));
        }

        private String string() throws IOException {
            expect('"');
            StringBuilder b = new StringBuilder();
            while (i < s.length()) {
                char c = s.charAt(i++);
                if (c == '"') return b.toString();
                if (c == '\\') {
                    char e = s.charAt(i++);
                    switch (e) {
                        case 'n': b.append('\n'); break;
                        case 't': b.append('\t'); break;
                        case 'r': b.append('\r'); break;
                        case 'b': b.append('\b'); break;
                        case 'f': b.append('\f'); break;
                        case 'u': b.append((char) Integer.parseInt(s.substring(i, i + 4), 16)); i += 4; break;
                        default: b.append(e);
                    }
                } else {
                    b.append(c);
                }
            }
            throw new IOException("json");
        }

        private void ws() {
            while (i < s.length() && Character.isWhitespace(s.charAt(i))) i++;
        }

        private void expect(char c) throws IOException {
            if (i >= s.length() || s.charAt(i) != c) throw new IOException("json");
            i++;
        }
    }
}
