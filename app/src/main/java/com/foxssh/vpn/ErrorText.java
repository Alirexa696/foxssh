package com.foxssh.vpn;

import android.content.Context;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;

import java.util.Locale;

/** تبدیل پیام خام خطا (JSch/Java) به عنوان + توضیح قابل فهم. */
final class ErrorText {
    private ErrorText() {}

    /** @return {title, detail} */
    static String[] friendly(Context c, String raw) {
        String r = raw == null ? "" : raw.trim();
        String s = r.toLowerCase(Locale.ROOT);
        if (s.contains("auth fail") || s.contains("auth cancel") || s.contains("userauth")
                || s.contains("permission denied") || s.contains("authentication failed")) {
            return new String[]{c.getString(R.string.e_auth_t), c.getString(R.string.e_auth_d)};
        }
        if (s.contains("hostkey has been changed") || s.contains("server key")) {
            return new String[]{c.getString(R.string.e_key_t), c.getString(R.string.err_hostkey)};
        }
        boolean hostErr = s.contains("unknownhost") || s.contains("unresolved") || s.contains("no address associated")
                || s.contains("name or service not known");
        boolean netErr = s.contains("network is unreachable") || s.contains("no route to host")
                || s.contains("enetunreach");
        boolean timeout = s.contains("timed out") || s.contains("timeout");
        if (hostErr || netErr || timeout) {
            if (!hasNet(c) || (netErr && !timeout)) {
                return new String[]{c.getString(R.string.e_nonet_t), c.getString(R.string.e_nonet_d)};
            }
            if (hostErr) return new String[]{c.getString(R.string.e_host_t), c.getString(R.string.e_host_d)};
            return new String[]{c.getString(R.string.e_timeout_t), c.getString(R.string.e_timeout_d)};
        }
        if (s.contains("invalid server") || s.contains("packet corrupt") || s.contains("algorithm negotiation")
                || s.contains("unsupported protocol")) {
            return new String[]{c.getString(R.string.e_proto_t), c.getString(R.string.e_proto_d)};
        }
        if (s.contains("connection refused") || s.contains("econnrefused")) {
            return new String[]{c.getString(R.string.e_refused_t), c.getString(R.string.e_refused_d)};
        }
        if (s.contains("connection reset") || s.contains("broken pipe") || s.contains("end of io stream")
                || s.contains("socket is closed") || s.contains("connection closed")) {
            return new String[]{c.getString(R.string.e_drop_t), c.getString(R.string.e_drop_d)};
        }
        return new String[]{c.getString(R.string.e_fail_t), r};
    }

    static boolean hasNet(Context c) {
        try {
            ConnectivityManager cm = (ConnectivityManager) c.getSystemService(Context.CONNECTIVITY_SERVICE);
            Network n = cm.getActiveNetwork();
            if (n == null) return false;
            NetworkCapabilities nc = cm.getNetworkCapabilities(n);
            return nc != null && nc.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET);
        } catch (Exception e) {
            return true;
        }
    }

    static boolean isAuth(String raw) {
        String s = raw == null ? "" : raw.toLowerCase(Locale.ROOT);
        return s.contains("auth fail") || s.contains("auth cancel") || s.contains("userauth")
                || s.contains("permission denied") || s.contains("authentication failed")
                || s.contains("hostkey has been changed");
    }

    /** توضیح فنی یک‌خطی برای لاگ (انگلیسی). */
    static String diagnose(Context c, String raw, String host, int port, String user) {
        String r = raw == null ? "" : raw;
        String s = r.toLowerCase(Locale.ROOT);
        String hp = host + ":" + port;
        if (s.contains("hostkey has been changed")) {
            return "Server key for " + hp + " has changed. If you reinstalled the server, use Settings > Forget saved server keys";
        }
        if (isAuth(r)) {
            return "Authentication failed: wrong username or password for '" + user + "' (the server at " + hp
                    + " is reachable). Not retrying, to avoid being blocked by the server";
        }
        boolean hostErr = s.contains("unknownhost") || s.contains("unresolved") || s.contains("no address associated")
                || s.contains("name or service not known");
        boolean netErr = s.contains("network is unreachable") || s.contains("no route to host") || s.contains("enetunreach");
        boolean timeout = s.contains("timed out") || s.contains("timeout");
        if (hostErr || netErr || timeout) {
            if (!hasNet(c)) return "No internet connection - check the device's network";
            if (hostErr) return "Cannot resolve '" + host + "' - check the server address";
            if (netErr) return "Network unreachable while connecting to " + hp;
            return "Connection to " + hp + " timed out - wrong port, server is down, or it is blocked";
        }
        if (s.contains("connection refused") || s.contains("econnrefused")) {
            return "Connection refused by " + hp + " - nothing is listening on this port (check the SSH port)";
        }
        if (s.contains("invalid server") || s.contains("packet corrupt") || s.contains("unsupported protocol")) {
            return hp + " is not an SSH server (invalid SSH banner) - check the port";
        }
        if (s.contains("algorithm negotiation")) {
            return "No common SSH algorithms with " + hp;
        }
        if (s.contains("connection reset") || s.contains("broken pipe") || s.contains("end of io stream")
                || s.contains("socket is closed") || s.contains("connection closed")) {
            return "Server closed the connection - the port may not be SSH, or the server rejected/limited this login";
        }
        return r;
    }
}
