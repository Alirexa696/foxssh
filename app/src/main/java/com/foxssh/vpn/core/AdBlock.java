package com.foxssh.vpn.core;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.Proxy;
import java.net.URL;
import java.net.URLConnection;
import java.util.Arrays;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;

/**
 * مسدودکنندهٔ DNS: دسته‌بندی‌ها + قانون‌های کاربر. ترتیب: مجاز &gt; مسدودِ کاربر &gt; لیست‌ها.
 * دامنهٔ مسدود پاسخ 0.0.0.0 یا :: می‌گیرد.
 */
public final class AdBlock {
    public interface Log {
        void add(String s);
    }

    private static final String BASE = "https://raw.githubusercontent.com/StevenBlack/hosts/master/";
    public static final String[] IDS = {"ads", "gambling", "porn", "social"};
    private static final String[] URLS = {BASE + "hosts", BASE + "alternates/gambling-only/hosts",
            BASE + "alternates/porn-only/hosts", BASE + "alternates/social-only/hosts"};

    private static volatile Set<String> listed = new HashSet<String>();
    private static volatile Set<String> allow = new HashSet<String>();
    private static volatile Set<String> deny = new HashSet<String>();
    private static volatile int generation;

    private AdBlock() {
    }

    public static void clear() {
        generation++;
        listed = new HashSet<String>();
        allow = new HashSet<String>();
        deny = new HashSet<String>();
    }

    /** دامنه‌ها با فاصله، ویرگول یا خط جدید؛ آدرس کامل هم پذیرفته می‌شود. */
    public static Set<String> parseRules(String text) {
        Set<String> s = new HashSet<String>();
        if (text == null) return s;
        for (String t : text.toLowerCase(Locale.ROOT).split("[\\s,;،]+")) {
            String d = t.replaceFirst("^[a-z]+://", "").replaceFirst("[/:].*$", "").replaceFirst("^\\*\\.", "");
            if (d.indexOf('.') > 0) s.add(d);
        }
        return s;
    }

    /**
     * قانون‌ها فوراً اعمال می‌شوند، بعد لیست‌های کش‌شده، و در آخر لیست‌های قدیمی‌تر از یک هفته
     * از داخل تونل (socksPort) به‌روز می‌شوند. مسدودکننده است؛ در یک thread جدا صدا بزنید.
     */
    public static void apply(File dir, String categories, String allowed, String blocked, int socksPort, Log log) {
        int gen;
        synchronized (AdBlock.class) {
            clear();
            allow = parseRules(allowed);
            deny = parseRules(blocked);
            gen = generation;
        }
        Set<String> on = new HashSet<String>(Arrays.asList(categories.split(",")));
        publish(gen, dir, on, log);
        boolean changed = false;
        Proxy px = new Proxy(Proxy.Type.SOCKS, new InetSocketAddress("127.0.0.1", socksPort));
        for (int i = 0; i < IDS.length; i++) {
            File f = new File(dir, "block_" + IDS[i] + ".txt");
            if (!on.contains(IDS[i]) || (f.exists() && System.currentTimeMillis() - f.lastModified() < 7L * 86400000)) continue;
            File tmp = new File(dir, f.getName() + ".tmp");
            try {
                URLConnection c = new URL(URLS[i]).openConnection(px);
                c.setConnectTimeout(20000);
                c.setReadTimeout(30000);
                try (InputStream in = c.getInputStream(); OutputStream out = new FileOutputStream(tmp)) {
                    byte[] buf = new byte[16384];
                    int n;
                    while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
                }
                if (!tmp.renameTo(f)) throw new IOException("rename failed");
                changed = true;
            } catch (IOException e) {
                log.add("Blocklist " + IDS[i] + " download failed: " + e.getMessage());
            }
        }
        if (changed) publish(gen, dir, on, log);
    }

    private static void publish(int gen, File dir, Set<String> on, Log log) {
        Set<String> s = new HashSet<String>();
        for (String id : IDS) {
            File f = new File(dir, "block_" + id + ".txt");
            if (!on.contains(id) || !f.exists()) continue;
            try (BufferedReader in = new BufferedReader(new InputStreamReader(new FileInputStream(f), "UTF-8"))) {
                String line;
                while ((line = in.readLine()) != null) {
                    int hash = line.indexOf('#');
                    if (hash >= 0) line = line.substring(0, hash);
                    String[] p = line.trim().split("\\s+");
                    String d = p[p.length - 1].toLowerCase(Locale.ROOT);
                    if (d.indexOf('.') > 0 && !d.matches("[0-9.]+") && !d.equals("localhost.localdomain")) s.add(d);
                }
            } catch (IOException e) {
                log.add("Blocklist " + id + ": " + e.getMessage());
            }
        }
        synchronized (AdBlock.class) {
            if (gen != generation) return;
            listed = s;
        }
        log.add("Ad blocker: " + s.size() + " domains, " + deny.size() + " blocked rules, " + allow.size() + " allowed");
    }

    private static boolean matches(Set<String> s, String n) {
        while (n.indexOf('.') > 0) {
            if (s.contains(n)) return true;
            n = n.substring(n.indexOf('.') + 1);
        }
        return false;
    }

    static boolean blocked(String name) {
        String n = name.toLowerCase(Locale.ROOT);
        if (matches(allow, n)) return false;
        return matches(deny, n) || matches(listed, n);
    }

    /** پاسخ جعلی اگر دامنه مسدود است؛ وگرنه null. */
    static byte[] answer(byte[] q) {
        if (q.length < 17 || (q[2] & 0x80) != 0 || q[4] != 0 || q[5] != 1) return null;
        StringBuilder name = new StringBuilder();
        int i = 12;
        while (i < q.length && q[i] != 0) {
            int len = q[i] & 0xFF;
            if (len > 63 || i + 1 + len >= q.length) return null;
            if (name.length() > 0) name.append('.');
            for (int k = 1; k <= len; k++) name.append((char) q[i + k]);
            i += len + 1;
        }
        int end = i + 5; // بایت صفر + QTYPE + QCLASS
        if (end > q.length || !blocked(name.toString())) return null;
        int type = ((q[i + 1] & 0xFF) << 8) | (q[i + 2] & 0xFF);
        int size = type == 1 ? 4 : type == 28 ? 16 : 0;
        byte[] r = Arrays.copyOf(q, size == 0 ? end : end + 12 + size);
        r[2] = (byte) (0x80 | (q[2] & 0x01));
        r[3] = (byte) 0x80;
        for (int k = 6; k < 12; k++) r[k] = 0;
        if (size > 0) {
            r[7] = 1;
            byte[] rr = {(byte) 0xC0, 0x0C, 0, (byte) type, 0, 1, 0, 0, 0, 10, 0, (byte) size};
            System.arraycopy(rr, 0, r, end, 12);
        }
        return r;
    }
}
