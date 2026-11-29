package com.foxssh.desktop;

import java.net.InetSocketAddress;
import java.net.Socket;
import java.util.Locale;

/** تبدیل پیام خام خطا (JSch/Java) به عنوان + توضیح قابل فهم، به زبان فعلی برنامه. */
final class Errors {
    private Errors() {}

    private static volatile boolean netUp = true;
    private static volatile long probedAt = 0;
    private static volatile boolean probing = false;

    /** @return {title, detail} */
    static String[] friendly(String raw) {
        String r = raw == null ? "" : raw.trim();
        String s = r.toLowerCase(Locale.ROOT);
        if (s.contains("auth fail") || s.contains("auth cancel") || s.contains("permission denied")
                || s.contains("authentication failed")) {
            return pair("e_auth");
        }
        boolean hostErr = s.contains("unknownhost") || s.contains("unresolved") || s.contains("no address associated")
                || s.contains("nodename nor servname") || s.contains("name or service not known");
        boolean netErr = s.contains("network is unreachable") || s.contains("no route to host")
                || s.contains("network unreachable");
        boolean timeout = s.contains("timed out") || s.contains("timeout");
        if (hostErr || netErr || timeout) {
            probeAsync();
            if (!netUp) return pair("e_nonet");
            if (hostErr) return pair("e_host");
            if (timeout) return pair("e_timeout");
            return pair("e_nonet");
        }
        if (s.contains("invalid server") || s.contains("packet corrupt") || s.contains("algorithm negotiation")
                || s.contains("unsupported protocol")) {
            return pair("e_proto");
        }
        if (s.contains("connection refused")) return pair("e_refused");
        if (s.contains("connection reset") || s.contains("broken pipe") || s.contains("end of io stream")
                || s.contains("socket is closed") || s.contains("connection closed")) {
            return pair("e_drop");
        }
        if (s.contains("hostkey") || s.contains("server key") || r.contains("کلید سرور")) {
            return new String[]{L.t("e_key_t"), r};
        }
        return new String[]{L.t("e_fail_t"), r};
    }

    private static String[] pair(String k) {
        return new String[]{L.t(k + "_t"), L.t(k + "_d")};
    }

    /** بررسی سریع اینترنت (پس‌زمینه، حداکثر هر ۵ ثانیه). */
    private static void probeAsync() {
        long now = System.currentTimeMillis();
        if (probing || now - probedAt < 5000) return;
        probing = true;
        Thread t = new Thread(() -> {
            boolean ok = reach("1.1.1.1", 443) || reach("8.8.8.8", 53) || reach("9.9.9.9", 443);
            netUp = ok;
            probedAt = System.currentTimeMillis();
            probing = false;
        }, "net-probe");
        t.setDaemon(true);
        t.start();
    }

    private static boolean reach(String ip, int port) {
        try (Socket s = new Socket()) {
            s.connect(new InetSocketAddress(ip, port), 1500);
            return true;
        } catch (Exception e) {
            return false;
        }
    }
}
