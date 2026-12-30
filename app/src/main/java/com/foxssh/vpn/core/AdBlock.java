package com.foxssh.vpn.core;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.Reader;
import java.util.Arrays;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;

/** مسدودکنندهٔ تبلیغ/ردیاب در سطح DNS: دامنه‌های داخل لیست پاسخ NXDOMAIN می‌گیرند. */
public final class AdBlock {
    private static volatile Set<String> domains = new HashSet<String>();

    private AdBlock() {
    }

    /** قالب hosts («0.0.0.0 domain») یا هر خط یک دامنه. تعداد دامنه‌ها را برمی‌گرداند. */
    public static int load(Reader r) throws IOException {
        Set<String> s = new HashSet<String>();
        BufferedReader in = new BufferedReader(r);
        String line;
        while ((line = in.readLine()) != null) {
            int hash = line.indexOf('#');
            if (hash >= 0) line = line.substring(0, hash);
            String[] p = line.trim().split("\\s+");
            String d = p[p.length - 1].toLowerCase(Locale.ROOT);
            if (d.indexOf('.') > 0 && !d.matches("[0-9.]+") && !d.equals("localhost.localdomain")) s.add(d);
        }
        domains = s;
        return s.size();
    }

    public static void clear() {
        domains = new HashSet<String>();
    }

    /** خود دامنه یا یکی از دامنه‌های والدش در لیست است. */
    static boolean blocked(String name) {
        Set<String> s = domains;
        String n = name.toLowerCase(Locale.ROOT);
        while (n.indexOf('.') > 0) {
            if (s.contains(n)) return true;
            n = n.substring(n.indexOf('.') + 1);
        }
        return false;
    }

    /** پاسخ NXDOMAIN اگر پرس‌وجو مسدود است؛ وگرنه null. */
    static byte[] answer(byte[] q) {
        if (domains.isEmpty() || q.length < 17 || (q[2] & 0x80) != 0 || q[4] != 0 || q[5] != 1) return null;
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
        byte[] r = Arrays.copyOf(q, end);
        r[2] = (byte) (0x80 | (q[2] & 0x01));
        r[3] = (byte) 0x83;
        for (int k = 6; k < 12; k++) r[k] = 0;
        return r;
    }
}
