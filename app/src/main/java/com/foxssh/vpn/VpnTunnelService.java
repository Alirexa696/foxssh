package com.foxssh.vpn;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.net.VpnService;
import android.os.Build;
import android.os.ParcelFileDescriptor;

import com.foxssh.vpn.core.BypassRules;
import com.foxssh.vpn.core.OpenerSource;
import com.foxssh.vpn.core.ChannelOpener;
import com.foxssh.vpn.core.Socks5Server;
import com.foxssh.vpn.core.UdpGwMux;

import java.io.DataInputStream;
import java.io.File;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.io.FileOutputStream;
import java.io.IOException;
import java.util.concurrent.atomic.AtomicLong;

import hev.htproxy.TProxyService;

public final class VpnTunnelService extends VpnService {
    public static final String ACTION_CONNECT = "com.foxssh.vpn.CONNECT";
    public static final String ACTION_DISCONNECT = "com.foxssh.vpn.DISCONNECT";
    public static final String ACTION_RELOAD = "com.foxssh.vpn.RELOAD";
    private static final String CHANNEL = "fox_vpn";
    private static final int NOTIF_ID = 1;

    private volatile boolean running;
    private Thread worker;
    private volatile SshTunnel tunnel;
    private volatile BypassRules rules;
    private Socks5Server socks;
    private UdpGwMux mux;
    private ParcelFileDescriptor tun;
    private TProxyService hev;
    private final AtomicLong tx = new AtomicLong(), rx = new AtomicLong();

    @Override
    protected void attachBaseContext(android.content.Context b) {
        super.attachBaseContext(Lang.wrap(b));
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        String a = intent == null ? null : intent.getAction();
        if (ACTION_DISCONNECT.equals(a)) {
            running = false;
            SshTunnel inflight = tunnel;
            if (inflight != null) inflight.close(); // اتصال نیمه‌کاره را همان لحظه می‌بندد
            if (worker != null) worker.interrupt();
            if (worker == null) {
                stopForeground(true);
                stopSelf();
            }
            return START_NOT_STICKY;
        }
        if (ACTION_RELOAD.equals(a)) {
            final BypassRules r = rules;
            if (r != null) new Thread(() -> loadRules(r)).start();
            return START_NOT_STICKY;
        }
        if (running) return START_NOT_STICKY;
        startFg(getString(R.string.notif_connecting));
        running = true;
        worker = new Thread(this::runTunnel, "fox-vpn");
        worker.start();
        return START_NOT_STICKY;
    }

    @Override
    public void onRevoke() {
        running = false;
        if (worker != null) worker.interrupt();
    }

    @Override
    public void onDestroy() {
        running = false;
        super.onDestroy();
    }

    // ───────────── اجرای اصلی ─────────────

    private void runTunnel() {
        Prefs p = new Prefs(this);
        AppLog.install();
        AppLog.clear();
        VpnState.error = "";
        VpnState.banner = "";
        VpnState.bannerShown = false;
        VpnState.tx = VpnState.rx = 0;
        setStatus(VpnState.CONNECTING);
        Profile pr = p.selected();
        try {
            logHeader();
            AppLog.add("Starting service");
            if (pr == null) throw new IOException(getString(R.string.err_no_profile));
            AppLog.add("Using profile " + pr.title() + ", Address: " + pr.host + ":" + pr.port + ", Protocol: ssh, User: " + pr.user);
            if (!ErrorText.hasNet(this)) throw new IOException("No internet connection: network is unreachable");
            String ip = java.net.InetAddress.getByName(pr.host).getHostAddress();
            AppLog.add("Resolved " + pr.host + " to " + ip);
            BypassRules r = new BypassRules();
            r.setEnabled(p.bypassEnabled());
            loadRules(r);
            rules = r;
            AppLog.add("Iran list: " + r.iranCount() + " ranges, bypass " + (p.bypassEnabled() ? "on" : "off"));

            SshTunnel t = new SshTunnel(p, tx, rx);
            AppLog.add("Connecting to server");
            tunnel = t; // تا دکمهٔ «قطع» وسط اتصال هم کار کند
            t.connect(pr.host, pr.port, pr.user, pr.pass);
            VpnState.banner = t.banner();
            AppLog.add("Server version: " + t.serverVersion());
            AppLog.add("Fingerprint: " + t.fingerprint());
            AppLog.add("Authentication succeeded for user '" + pr.user + "'" + (t.banner().isEmpty() ? "" : "; server banner: " + t.banner().length() + " chars"));

            OpenerSource src = () -> {
                SshTunnel c = tunnel;
                return c != null && c.isAlive() ? (ChannelOpener) c : null;
            };
            mux = new UdpGwMux(src, pr.udpgw, 200);
            socks = new Socks5Server(src, r, mux);
            int port = socks.start();
            VpnState.socksPort = port;
            AppLog.add("SSH SOCKS forwarding listening on 127.0.0.1:" + port + ", udpgw port " + pr.udpgw);
            AppLog.add("Preparing VPN routes");

            Builder b = new Builder()
                    .setSession(getString(R.string.app_name))
                    .setMtu(1500)
                    .addAddress("26.26.26.1", 30)
                    .addRoute("0.0.0.0", 0)
                    .addDnsServer(p.dns1())
                    .setBlocking(false);
            if (!p.dns2().isEmpty()) b.addDnsServer(p.dns2());
            if (p.ipv6()) {
                b.addAddress("da26:2626::1", 126).addRoute("::", 0);
            }
            try {
                b.addDisallowedApplication(getPackageName());
            } catch (Exception ignored) {
            }
            tun = b.establish();
            if (tun == null) throw new IOException(getString(R.string.err_vpn_permission));

            File cfg = new File(getFilesDir(), "hev.yml");
            try (FileOutputStream o = new FileOutputStream(cfg)) {
                o.write(hevConfig(port, p.ipv6()).getBytes("UTF-8"));
            }
            hev = new TProxyService();
            if (!hev.TProxyStartService(cfg.getAbsolutePath(), tun.getFd())) {
                throw new IOException("tun2socks");
            }
            AppLog.add("VPN service started; DNS: " + p.dns1() + (p.dns2().isEmpty() ? "" : ", " + p.dns2())
                    + ", IPv6 " + (p.ipv6() ? "on" : "off"));
            AppLog.add("Checking UDP support…");

            VpnState.since = System.currentTimeMillis();
            setStatus(VpnState.CONNECTED);
            updateNotif(getString(R.string.notif_connected));
            selfTest(port);
            com.foxssh.vpn.core.AdBlock.clear();
            if (p.adblockEnabled()) startAdBlock(port);

            monitor(p, pr);
        } catch (InterruptedException e) {
            // قطع توسط کاربر
        } catch (Exception e) {
            String m = e.getMessage() == null ? e.toString() : e.getMessage();
            if (!running) {
                AppLog.add("Cancelled by user");
            } else {
            VpnState.error = m;
            if (pr != null) AppLog.add("ERROR: " + ErrorText.diagnose(this, m, pr.host, pr.port, pr.user));
            AppLog.add("Details: " + m);
            }
        } finally {
            cleanup();
        }
    }

    /** لیست از کش خوانده می‌شود و اگر قدیمی‌تر از یک هفته بود از داخل تونل به‌روز می‌شود. */
    private void startAdBlock(final int socksPort) {
        new Thread(() -> {
            File list = new File(getFilesDir(), "adblock_hosts.txt");
            try {
                if (list.exists()) loadAdList(list);
                if (list.exists() && System.currentTimeMillis() - list.lastModified() < 7L * 86400000) return;
                java.net.Proxy px = new java.net.Proxy(java.net.Proxy.Type.SOCKS, new InetSocketAddress("127.0.0.1", socksPort));
                java.net.URLConnection c = new java.net.URL("https://raw.githubusercontent.com/StevenBlack/hosts/master/hosts").openConnection(px);
                c.setConnectTimeout(20000);
                c.setReadTimeout(30000);
                File tmp = new File(getFilesDir(), "adblock_hosts.tmp");
                try (java.io.InputStream in = c.getInputStream(); FileOutputStream out = new FileOutputStream(tmp)) {
                    byte[] buf = new byte[16384];
                    int n;
                    while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
                }
                if (!tmp.renameTo(list)) throw new IOException("rename failed");
                loadAdList(list);
            } catch (IOException e) {
                AppLog.add("Ad list download failed: " + e.getMessage());
            }
        }, "fox-adblock").start();
    }

    private void loadAdList(File list) throws IOException {
        try (java.io.Reader r = new java.io.InputStreamReader(new java.io.FileInputStream(list), "UTF-8")) {
            AppLog.add("Ad blocker: " + com.foxssh.vpn.core.AdBlock.load(r) + " domains");
        }
    }

    /** بررسی خودکار: آیا کانال عبوری از SSH به اینترنت باز می‌شود؟ نتیجه در لاگ. */
    private void selfTest(final int socksPort) {
        new Thread(() -> {
            try (Socket s = new Socket()) {
                s.connect(new InetSocketAddress("127.0.0.1", socksPort), 3000);
                s.setSoTimeout(20000);
                OutputStream o = s.getOutputStream();
                DataInputStream in = new DataInputStream(s.getInputStream());
                o.write(new byte[]{5, 1, 0});
                byte[] g = new byte[2];
                in.readFully(g);
                o.write(new byte[]{5, 1, 0, 1, 1, 1, 1, 1, 0, 80});
                byte[] r = new byte[10];
                in.readFully(r);
                if (r[1] != 0) {
                    AppLog.add("Tunnel test failed (SOCKS code " + r[1] + ") - the server refuses outbound channels; check AllowTcpForwarding");
                    return;
                }
                o.write("HEAD / HTTP/1.0\r\nHost: 1.1.1.1\r\n\r\n".getBytes("US-ASCII"));
                o.flush();
                StringBuilder line = new StringBuilder();
                int c;
                while ((c = in.read()) != -1 && c != '\n' && line.length() < 100) line.append((char) c);
                AppLog.add("Tunnel test OK: " + line.toString().trim());
            } catch (Exception e) {
                AppLog.add("Tunnel test failed: " + e);
            }
        }, "fox-selftest").start();
    }

    private void monitor(Prefs p, Profile pr) throws Exception {
        int backoff = 2;
        int tick = 0;
        while (running) {
            Thread.sleep(1000);
            VpnState.tx = tx.get();
            VpnState.rx = rx.get();
            tick++;
            if (tick == 8 || tick == 40) logStats();
            if (tick % 600 == 0) {
                BypassRules r = rules;
                if (r != null) r.resolveDomains();
            }
            SshTunnel cur = tunnel;
            if (cur != null && cur.isAlive()) {
                if (VpnState.status != VpnState.CONNECTED) {
                    backoff = 2;
                    setStatus(VpnState.CONNECTED);
                    updateNotif(getString(R.string.notif_connected));
                }
                VpnState.changed();
                continue;
            }
            setStatus(VpnState.RECONNECTING);
            updateNotif(getString(R.string.notif_reconnecting));
            SshTunnel n = new SshTunnel(p, tx, rx);
            try {
                n.connect(pr.host, pr.port, pr.user, pr.pass);
                tunnel = n;
                if (cur != null) cur.close();
                if (!n.banner().isEmpty() && VpnState.banner.isEmpty()) VpnState.banner = n.banner();
            } catch (Exception e) {
                n.close();
                String why = e.getMessage() == null ? e.toString() : e.getMessage();
                AppLog.add("Reconnect failed: " + ErrorText.diagnose(this, why, pr.host, pr.port, pr.user));
                if (ErrorText.isAuth(why)) throw new IOException(why); // رمز/کلید اشتباه: دوباره تلاش نکن (بلاک نشویم)
                for (int i = 0; i < backoff && running; i++) Thread.sleep(1000);
                backoff = Math.min(backoff * 2, 30);
            }
        }
    }

    private void logStats() {
        try {
            long[] st = hev == null ? null : hev.TProxyGetStats();
            if (st != null && st.length >= 4) {
                AppLog.add("Traffic: sent " + st[0] + " pkts/" + st[1] + " B, received " + st[2] + " pkts/" + st[3] + " B");
            }
        } catch (Throwable ignored) {
        }
    }

    private void loadRules(BypassRules r) {
        Prefs p = new Prefs(this);
        r.setEnabled(p.bypassEnabled());
        r.setIranList(IranList.load(this));
        r.setManualEntries(p.manualEntries());
        r.resolveDomains();
    }

    private String hevConfig(int socksPort, boolean v6) {
        return "tunnel:\n  mtu: 1500\n  ipv4: 26.26.26.1\n" + (v6 ? "  ipv6: 'da26:2626::1'\n" : "")
                + "socks5:\n  port: " + socksPort + "\n  address: 127.0.0.1\n  udp: 'udp'\n"
                + "misc:\n  task-stack-size: 81920\n  tcp-buffer-size: 65536\n  connect-timeout: 15000\n"
                + "  tcp-read-write-timeout: 300000\n  udp-read-write-timeout: 60000\n  log-level: warn\n";
    }

    private void logHeader() {
        String ver = "?";
        try {
            ver = getPackageManager().getPackageInfo(getPackageName(), 0).versionName;
        } catch (Exception ignored) {
        }
        AppLog.add("App version " + ver);
        AppLog.add("Running on " + android.os.Build.MANUFACTURER + " " + android.os.Build.MODEL
                + "; Android " + android.os.Build.VERSION.RELEASE + " (API " + android.os.Build.VERSION.SDK_INT + ")");
        try {
            android.net.ConnectivityManager cm = (android.net.ConnectivityManager) getSystemService(CONNECTIVITY_SERVICE);
            android.net.NetworkCapabilities nc = cm.getNetworkCapabilities(cm.getActiveNetwork());
            String t = nc == null ? "none"
                    : nc.hasTransport(android.net.NetworkCapabilities.TRANSPORT_WIFI) ? "Wi-Fi"
                    : nc.hasTransport(android.net.NetworkCapabilities.TRANSPORT_CELLULAR) ? "Cellular"
                    : nc.hasTransport(android.net.NetworkCapabilities.TRANSPORT_ETHERNET) ? "Ethernet" : "other";
            AppLog.add(nc == null ? "Network down" : "Network up (" + t + ")");
        } catch (Exception ignored) {
        }
    }

    private void cleanup() {
        running = false;
        AppLog.add("Service stopped");
        try {
            if (hev != null) hev.TProxyStopService();
        } catch (Throwable ignored) {
        }
        hev = null;
        try {
            if (tun != null) tun.close();
        } catch (IOException ignored) {
        }
        tun = null;
        if (socks != null) socks.close();
        if (mux != null) mux.close();
        SshTunnel t = tunnel;
        tunnel = null;
        if (t != null) t.close();
        VpnState.since = 0;
        VpnState.socksPort = 0;
        setStatus(VpnState.DISCONNECTED);
        worker = null;
        stopForeground(true);
        stopSelf();
    }

    private void setStatus(int s) {
        VpnState.status = s;
        VpnState.changed();
    }

    // ───────────── اعلان ─────────────

    private Notification build(String text) {
        NotificationManager nm = getSystemService(NotificationManager.class);
        nm.createNotificationChannel(new NotificationChannel(CHANNEL, getString(R.string.app_name),
                NotificationManager.IMPORTANCE_LOW));
        PendingIntent open = PendingIntent.getActivity(this, 0, new Intent(this, MainActivity.class),
                PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
        Intent d = new Intent(this, VpnTunnelService.class).setAction(ACTION_DISCONNECT);
        PendingIntent stop = PendingIntent.getService(this, 1, d, PendingIntent.FLAG_IMMUTABLE);
        return new Notification.Builder(this, CHANNEL)
                .setSmallIcon(R.drawable.ic_stat)
                .setContentTitle(getString(R.string.app_name))
                .setContentText(text)
                .setContentIntent(open)
                .setOngoing(true)
                .addAction(new Notification.Action.Builder(null, getString(R.string.disconnect), stop).build())
                .build();
    }

    private void startFg(String text) {
        Notification n = build(text);
        if (Build.VERSION.SDK_INT >= 34) {
            startForeground(NOTIF_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE);
        } else {
            startForeground(NOTIF_ID, n);
        }
    }

    private void updateNotif(String text) {
        getSystemService(NotificationManager.class).notify(NOTIF_ID, build(text));
    }
}
