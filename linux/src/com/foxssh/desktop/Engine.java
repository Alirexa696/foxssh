package com.foxssh.desktop;

import com.foxssh.vpn.core.BypassRules;
import com.foxssh.vpn.core.ChannelOpener;
import com.foxssh.vpn.core.CoreLog;
import com.foxssh.vpn.core.OpenerSource;
import com.foxssh.vpn.core.Socks5Server;
import com.foxssh.vpn.core.UdpGwMux;

import java.io.DataInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.PosixFilePermissions;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.Properties;
import java.util.concurrent.atomic.AtomicLong;

/**
 * موتور بدون‌پنجره (با کاربر سیستمی foxssh اجرا می‌شود): SSH + SOCKS5 محلی + بایپس ایران.
 * وضعیت را در فایل status می‌نویسد تا برنامهٔ گرافیکی بخواند.
 */
public final class Engine {
    private final Path configFile, statusFile, logFile, stateDir, sharedDir, runDir;
    private final AtomicLong tx = new AtomicLong(), rx = new AtomicLong();
    private final SimpleDateFormat fmt = new SimpleDateFormat("HH:mm:ss", Locale.US);
    private volatile boolean running = true;
    private volatile DSshTunnel tunnel;
    private volatile int socksPort;
    private volatile String serverIp = "";
    private volatile String state = "connecting", error = "", banner = "", profileName = "", server = "";
    private volatile long since;
    private boolean fa = true;
    private final List<Tunnel> tunnelList = new ArrayList<>();
    private boolean anyLocal, anyRemote;
    private final List<Socks5Server> dynServers = new ArrayList<>();

    private String m(String f, String e) {
        return fa ? f : e;
    }

    private Engine(Path config, Path runDir, Path stateDir, Path sharedDir) {
        this.configFile = config;
        this.runDir = runDir;
        this.statusFile = runDir.resolve("status.properties");
        this.logFile = runDir.resolve("engine.log");
        this.stateDir = stateDir;
        this.sharedDir = sharedDir;
    }

    public static void main(String[] a) throws Exception {
        Path config = Paths.get("/run/foxssh/config.properties");
        Path run = Paths.get("/run/foxssh");
        Path state = Paths.get("/var/lib/foxssh");
        Path shared = Paths.get("/usr/share/foxssh");
        boolean updateOnly = false;
        for (int i = 0; i < a.length; i++) {
            switch (a[i]) {
                case "--config": config = Paths.get(a[++i]); break;
                case "--run": run = Paths.get(a[++i]); break;
                case "--state": state = Paths.get(a[++i]); break;
                case "--shared": shared = Paths.get(a[++i]); break;
                case "--update-list": updateOnly = true; break;
                default: break;
            }
        }
        if (updateOnly) {
            try {
                System.out.println("OK " + IranList.update(state));
            } catch (IOException e) {
                System.out.println("ERR " + e.getMessage());
                System.exit(1);
            }
            return;
        }
        final Engine e = new Engine(config, run, state, shared);
        Runtime.getRuntime().addShutdownHook(new Thread(e::shutdown));
        System.exit(e.run());
    }

    private int run() {
        try {
            Files.write(logFile, new byte[0]);
            setPerm(logFile);
        } catch (IOException ignored) {
        }
        CoreLog.sink = this::log;
        Properties cfg = new Properties();
        try (java.io.Reader r = Files.newBufferedReader(configFile, StandardCharsets.UTF_8)) {
            cfg.load(r);
        } catch (IOException e) {
            return fail(m("فایل تنظیمات خوانده نشد: ", "Could not read config: ") + e.getMessage());
        }
        final String host = cfg.getProperty("host", "").trim();
        final int port = toInt(cfg.getProperty("port"), 22);
        final String user = cfg.getProperty("user", "");
        final String pass = cfg.getProperty("pass", "");
        profileName = cfg.getProperty("name", "");
        server = host + ":" + port;
        int udpgw = toInt(cfg.getProperty("udpgw"), 7300);
        boolean bypass = !"false".equals(cfg.getProperty("bypass", "true"));
        fa = !"en".equals(cfg.getProperty("lang", "fa"));
        String bindIp = cfg.getProperty("bindIp", "").trim();
        if (!bindIp.isEmpty()) {
            try {
                com.foxssh.vpn.core.DirectBind.local = InetAddress.getByName(bindIp);
            } catch (IOException ignored) {
            }
        }
        tunnelList.addAll(Tunnel.parseList(cfg.getProperty("tunnels", "")));
        anyLocal = "true".equals(cfg.getProperty("anyLocal"));
        anyRemote = "true".equals(cfg.getProperty("anyRemote"));
        List<String> manual = new ArrayList<>();
        for (String s : cfg.getProperty("manual", "").split(";")) if (!s.trim().isEmpty()) manual.add(s.trim());
        // رمز را از حافظهٔ فایل پاک می‌کنیم (فقط در RAM می‌ماند)
        try {
            Files.deleteIfExists(configFile);
        } catch (IOException ignored) {
        }

        Socks5Server socks = null;
        UdpGwMux mux = null;
        try {
            if (host.isEmpty() || user.isEmpty()) return fail(m("اطلاعات سرور ناقص است", "Server details are incomplete"));
            log("Running on " + System.getProperty("os.name") + " " + System.getProperty("os.version")
                    + "; Java " + System.getProperty("java.version"));
            log(m("شروع سرویس", "Starting service"));
            log("Using profile " + (profileName.isEmpty() ? host : profileName) + ", Address: " + host + ":" + port + ", Protocol: ssh, User: " + user);
            // تبدیل نام به IP «قبل» از تغییر مسیرها؛ برای اتصال مجدد هم از همین IP استفاده می‌شود
            final String ip = InetAddress.getByName(host).getHostAddress();
            serverIp = ip;
            log("Resolved " + host + " to " + ip);
            writeStatus();

            final BypassRules rules = new BypassRules();
            rules.setEnabled(bypass);
            rules.setIranList(IranList.load(stateDir, sharedDir));
            rules.setManualEntries(manual);
            rules.resolveDomains();
            log(m("لیست ایران: ", "Iran list: ") + rules.iranCount() + m(" رنج، بایپس ", " ranges, bypass ") + (bypass ? m("روشن", "on") : m("خاموش", "off")));
            if (IranList.needsUpdate(stateDir)) {
                Thread t = new Thread(() -> {
                    try {
                        int n = IranList.update(stateDir);
                        rules.setIranList(IranList.load(stateDir, sharedDir));
                        log(m("لیست ایران به‌روز شد: ", "Iran list updated: ") + n);
                    } catch (IOException ex) {
                        log(m("به‌روزرسانی لیست ایران نشد: ", "Iran list update failed: ") + ex.getMessage());
                    }
                }, "fox-iran-update");
                t.setDaemon(true);
                t.start();
            }

            Path hk = stateDir.resolve("known_hosts.properties");
            DSshTunnel t = new DSshTunnel(hk, tx, rx);
            log(m("در حال اتصال به سرور", "Connecting to server"));
            t.connect(ip, host + ":" + port, port, user, pass);
            tunnel = t;
            banner = t.banner();
            log("Server version: " + t.serverVersion());
            log("Fingerprint: " + t.fingerprint());
            log(m("احراز هویت موفق برای کاربر '", "Authentication succeeded for user '") + user + "'" + (banner.isEmpty() ? "" : m("؛ طول بنر: ", "; banner length: ") + banner.length()));
            applyForwards(t);

            OpenerSource src = () -> {
                DSshTunnel c = tunnel;
                return c != null && c.isAlive() ? (ChannelOpener) c : null;
            };
            mux = new UdpGwMux(src, udpgw, 200);
            socks = new Socks5Server(src, rules, mux);
            socksPort = socks.start();
            log(m("SOCKS محلی روی 127.0.0.1:", "Local SOCKS on 127.0.0.1:") + socksPort + ", udpgw=" + udpgw);
            startDynamic(src);
            writeStatus();

            // منتظر می‌مانیم اسکریپت راه‌انداز تونل و مسیرها را بسازد
            Path up = runDir.resolve("vpn-up");
            long deadline = System.currentTimeMillis() + 60000;
            while (running && !Files.exists(up)) {
                if (System.currentTimeMillis() > deadline) return fail(m("راه‌اندازی تونل سیستم زمان‌بر شد", "System tunnel setup timed out"));
                Thread.sleep(200);
            }
            since = System.currentTimeMillis();
            state = "connected";
            writeStatus();
            selfTest(socksPort);
            if ("true".equals(cfg.getProperty("adblock"))) startAdBlock(socksPort);

            monitor(host, ip, port, user, pass, rules, hk);
            return 0;
        } catch (InterruptedException e) {
            return 0;
        } catch (Throwable e) {
            String m = e.getMessage() == null ? e.toString() : e.getMessage();
            if (m.contains("HostKey has been changed")) {
                m = m("کلید سرور تغییر کرده است. اگر سرور را دوباره نصب کرده‌اید، در تنظیمات «پاک‌کردن کلیدهای ذخیره‌شده» را بزنید.", "The server key has changed. If you reinstalled the server, use Settings → Forget saved server keys.");
            }
            log(m("خطا: ", "ERROR: ") + diagnose(m, host, port, user));
            return fail(m, isAuth(m) ? 78 : 1); // رمز/کلید اشتباه: کد ۷۸ → سرویس خودکار دوباره تلاش نمی‌کند (بلاک نشویم)
        } finally {
            log(m("سرویس متوقف شد", "Service stopped"));
            if (socks != null) socks.close();
            for (Socks5Server d : dynServers) d.close();
            if (mux != null) mux.close();
            DSshTunnel t = tunnel;
            tunnel = null;
            if (t != null) t.close();
        }
    }

    private void monitor(String host, String ip, int port, String user, String pass, BypassRules rules, Path hk)
            throws Exception {
        int backoff = 2, tick = 0;
        while (running) {
            Thread.sleep(1000);
            tick++;
            if (tick % 600 == 0) rules.resolveDomains();
            DSshTunnel cur = tunnel;
            if (cur != null && cur.isAlive()) {
                if (!"connected".equals(state)) {
                    state = "connected";
                    backoff = 2;
                }
                writeStatus();
                continue;
            }
            state = "reconnecting";
            writeStatus();
            DSshTunnel n = new DSshTunnel(hk, tx, rx);
            try {
                n.connect(ip, host + ":" + port, port, user, pass);
                tunnel = n;
                if (cur != null) cur.close();
                log(m("اتصال SSH دوباره برقرار شد", "SSH reconnected"));
                applyForwards(n);
            } catch (Exception e) {
                n.close();
                String why = e.getMessage() == null ? e.toString() : e.getMessage();
                log(m("اتصال مجدد ناموفق: ", "Reconnect failed: ") + diagnose(why, host, port, user));
                if (isAuth(why)) throw new IOException(why); // دوباره تلاش نکن؛ ممکن است سرور بلاک کند
                for (int i = 0; i < backoff && running; i++) Thread.sleep(1000);
                backoff = Math.min(backoff * 2, 30);
            }
        }
    }

    /** بررسی خودکار تونل: HEAD به 1.1.1.1 از طریق SOCKS خودمان (نتیجه در لاگ). */
    private void selfTest(final int socksPort) {
        Thread th = new Thread(() -> {
            try (Socket s = new Socket()) {
                s.connect(new InetSocketAddress("127.0.0.1", socksPort), 3000);
                s.setSoTimeout(20000);
                OutputStream o = s.getOutputStream();
                DataInputStream in = new DataInputStream(s.getInputStream());
                o.write(new byte[]{5, 1, 0});
                in.readFully(new byte[2]);
                o.write(new byte[]{5, 1, 0, 1, 1, 1, 1, 1, 0, 80});
                byte[] r = new byte[10];
                in.readFully(r);
                if (r[1] != 0) {
                    log(m("تست تونل ✗ (کد SOCKS ", "Tunnel test ✗ (SOCKS code ") + r[1] + m(") — AllowTcpForwarding سرور را بررسی کنید", ") — check AllowTcpForwarding on the server"));
                    return;
                }
                o.write("HEAD / HTTP/1.0\r\nHost: 1.1.1.1\r\n\r\n".getBytes(StandardCharsets.US_ASCII));
                o.flush();
                StringBuilder line = new StringBuilder();
                int c;
                while ((c = in.read()) != -1 && c != '\n' && line.length() < 100) line.append((char) c);
                log(m("تست تونل ✓ پاسخ 1.1.1.1: ", "Tunnel test ✓ reply from 1.1.1.1: ") + line.toString().trim());
            } catch (Exception e) {
                log(m("تست تونل ✗ ", "Tunnel test ✗ ") + e);
            }
        }, "fox-selftest");
        th.setDaemon(true);
        th.start();
    }

    /** لیست را از کش می‌خواند و اگر قدیمی‌تر از یک هفته بود از داخل تونل به‌روز می‌کند. */
    private void startAdBlock(final int socks) {
        Thread t = new Thread(() -> {
            Path list = stateDir.resolve("adblock_hosts.txt");
            try {
                if (Files.exists(list)) loadAdList(list);
                if (Files.exists(list) && System.currentTimeMillis() - Files.getLastModifiedTime(list).toMillis() < 7L * 86400000) return;
                java.net.Proxy px = new java.net.Proxy(java.net.Proxy.Type.SOCKS, new InetSocketAddress("127.0.0.1", socks));
                java.net.URLConnection c = new java.net.URL("https://raw.githubusercontent.com/StevenBlack/hosts/master/hosts").openConnection(px);
                c.setConnectTimeout(20000);
                c.setReadTimeout(30000);
                Path tmp = stateDir.resolve("adblock_hosts.tmp");
                try (java.io.InputStream in = c.getInputStream()) {
                    Files.copy(in, tmp, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
                }
                Files.move(tmp, list, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
                loadAdList(list);
            } catch (IOException e) {
                log(m("دریافت لیست تبلیغات نشد: ", "Ad list download failed: ") + e.getMessage());
            }
        }, "fox-adblock");
        t.setDaemon(true);
        t.start();
    }

    private void loadAdList(Path list) throws IOException {
        try (java.io.Reader r = Files.newBufferedReader(list, StandardCharsets.UTF_8)) {
            int n = com.foxssh.vpn.core.AdBlock.load(r);
            log(m("مسدودکنندهٔ تبلیغ: ", "Ad blocker: ") + n + m(" دامنه", " domains"));
        }
    }

    /** فوروارد Local/Remote روی نشست فعلی (با هر اتصال مجدد دوباره اعمال می‌شود). */
    private void applyForwards(DSshTunnel t) {
        for (Tunnel f : tunnelList) {
            try {
                if (f.type == 'L') {
                    t.forwardLocal(anyLocal ? "0.0.0.0" : "127.0.0.1", f.srcPort, f.destHost(), f.destPort());
                    log("-L " + f.srcPort + " → " + f.dest + (anyLocal ? " (0.0.0.0)" : ""));
                } else if (f.type == 'R') {
                    t.forwardRemote(anyRemote ? "0.0.0.0" : "127.0.0.1", f.srcPort, f.destHost(), f.destPort());
                    log("-R " + f.srcPort + " → " + f.dest);
                }
            } catch (Exception e) {
                log(m("فوروارد ناموفق ", "Forward failed ") + f + ": " + e.getMessage());
            }
        }
    }

    /** -D: سرور SOCKS روی پورت دلخواه که همهٔ ترافیکش از SSH می‌رود. */
    private void startDynamic(OpenerSource src) {
        for (Tunnel f : tunnelList) {
            if (f.type != 'D') continue;
            try {
                BypassRules off = new BypassRules();
                off.setEnabled(false);
                Socks5Server d = new Socks5Server(src, off, null);
                d.start(f.srcPort, anyLocal);
                dynServers.add(d);
                log("-D " + f.srcPort + (anyLocal ? " (0.0.0.0)" : ""));
            } catch (IOException e) {
                log(m("فوروارد ناموفق ", "Forward failed ") + f + ": " + e.getMessage());
            }
        }
    }


    static boolean isAuth(String raw) {
        String s = raw == null ? "" : raw.toLowerCase(Locale.ROOT);
        return s.contains("auth fail") || s.contains("auth cancel") || s.contains("userauth")
                || s.contains("permission denied") || s.contains("authentication failed")
                || s.contains("hostkey has been changed") || s.contains("server key has changed");
    }

    private static boolean netUp() {
        for (String[] t : new String[][]{{"1.1.1.1", "443"}, {"8.8.8.8", "53"}, {"9.9.9.9", "443"}}) {
            try (Socket s = new Socket()) {
                s.connect(new InetSocketAddress(t[0], Integer.parseInt(t[1])), 1500);
                return true;
            } catch (Exception ignored) {
            }
        }
        return false;
    }

    /** توضیح یک‌خطی برای لاگ: کدام بخش (یوزر/رمز، سرور، پورت، اینترنت) مشکل دارد. */
    private String diagnose(String raw, String host, int port, String user) {
        String r = raw == null ? "" : raw;
        String s = r.toLowerCase(Locale.ROOT);
        String hp = host + ":" + port;
        if (s.contains("hostkey has been changed") || s.contains("server key has changed")) {
            return m("کلید سرور " + hp + " تغییر کرده است؛ در تنظیمات «پاک‌کردن کلیدهای ذخیره‌شده» را بزنید",
                    "Server key for " + hp + " has changed; use Settings > Forget saved server keys");
        }
        if (isAuth(r)) {
            return m("احراز هویت ناموفق: نام کاربری یا رمز عبور '" + user + "' اشتباه است (سرور " + hp + " در دسترس است). برای جلوگیری از بلاک شدن دوباره تلاش نمی‌شود",
                    "Authentication failed: wrong username or password for '" + user + "' (server " + hp + " is reachable). Not retrying, to avoid being blocked");
        }
        boolean hostErr = s.contains("unknownhost") || s.contains("unresolved") || s.contains("no address associated")
                || s.contains("name or service not known") || s.contains("nodename nor servname");
        boolean netErr = s.contains("network is unreachable") || s.contains("no route to host");
        boolean timeout = s.contains("timed out") || s.contains("timeout");
        if (hostErr || netErr || timeout) {
            if (!netUp()) return m("اینترنت وصل نیست؛ اتصال شبکه را بررسی کنید", "No internet connection - check your network");
            if (hostErr) return m("آدرس '" + host + "' پیدا نشد؛ آدرس سرور را بررسی کنید", "Cannot resolve '" + host + "' - check the server address");
            if (netErr) return m("شبکه به " + hp + " در دسترس نیست", "Network unreachable while connecting to " + hp);
            return m("اتصال به " + hp + " زمان‌بر شد؛ پورت اشتباه است، سرور خاموش است یا مسدود شده",
                    "Connection to " + hp + " timed out - wrong port, server is down, or it is blocked");
        }
        if (s.contains("connection refused")) {
            return m(hp + " اتصال را نپذیرفت؛ روی این پورت سرویسی نیست (پورت SSH را بررسی کنید)",
                    "Connection refused by " + hp + " - nothing is listening on this port (check the SSH port)");
        }
        if (s.contains("invalid server") || s.contains("packet corrupt") || s.contains("unsupported protocol")) {
            return m(hp + " سرور SSH نیست (بنر SSH نامعتبر)؛ پورت را بررسی کنید", hp + " is not an SSH server (invalid SSH banner) - check the port");
        }
        if (s.contains("algorithm negotiation")) {
            return m("الگوریتم مشترکی با " + hp + " وجود ندارد", "No common SSH algorithms with " + hp);
        }
        if (s.contains("connection reset") || s.contains("broken pipe") || s.contains("end of io stream")
                || s.contains("socket is closed") || s.contains("connection closed")) {
            return m("سرور ارتباط را بست؛ شاید پورت SSH نیست یا سرور این ورود را رد/محدود کرد",
                    "Server closed the connection - the port may not be SSH, or the server rejected/limited this login");
        }
        return r;
    }

    private int fail(String msg) {
        return fail(msg, 1);
    }

    private int fail(String msg, int code) {
        error = msg;
        state = "stopped";
        log(m("جزئیات: ", "Details: ") + msg);
        writeStatus();
        return code;
    }

    private void shutdown() {
        running = false;
        if (!"stopped".equals(state)) {
            state = "stopped";
            writeStatus();
        }
    }

    // ───────────── فایل‌ها ─────────────

    private synchronized void writeStatus() {
        Properties p = new Properties();
        p.setProperty("state", state);
        p.setProperty("error", error);
        p.setProperty("banner", banner);
        p.setProperty("profile", profileName);
        p.setProperty("server", server);
        p.setProperty("socksPort", String.valueOf(socksPort));
        p.setProperty("serverIp", serverIp);
        p.setProperty("since", String.valueOf(since));
        p.setProperty("tx", String.valueOf(tx.get()));
        p.setProperty("rx", String.valueOf(rx.get()));
        p.setProperty("listUpdated", String.valueOf(IranList.lastUpdate(stateDir)));
        try {
            Path tmp = runDir.resolve("status.tmp");
            try (java.io.Writer w = Files.newBufferedWriter(tmp, StandardCharsets.UTF_8)) {
                p.store(w, null);
            }
            setPerm(tmp);
            Files.move(tmp, statusFile, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } catch (IOException ignored) {
        }
    }

    private synchronized void log(String s) {
        String line = "[" + fmt.format(new Date()) + "] " + s + "\n";
        try {
            Files.write(logFile, line.getBytes(StandardCharsets.UTF_8), StandardOpenOption.CREATE, StandardOpenOption.APPEND);
        } catch (IOException ignored) {
        }
    }

    private static void setPerm(Path p) {
        try {
            Files.setPosixFilePermissions(p, PosixFilePermissions.fromString("rw-r--r--"));
        } catch (Exception ignored) {
        }
    }

    private static int toInt(String s, int def) {
        try {
            int v = Integer.parseInt(s.trim());
            return v >= 0 && v < 65536 ? v : def;
        } catch (Exception e) {
            return def;
        }
    }
}
