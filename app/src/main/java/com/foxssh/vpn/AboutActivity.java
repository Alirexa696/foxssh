package com.foxssh.vpn;

import android.content.Intent;
import android.content.pm.PackageInfo;
import android.net.Uri;
import android.os.Bundle;
import android.provider.Settings;
import android.view.View;
import android.widget.Button;
import android.widget.ProgressBar;
import android.widget.TextView;
import android.widget.Toast;

import java.io.File;

/** درباره: نسخه، آدرس گیت‌هاب و آپدیت از GitHub. */
public final class AboutActivity extends BaseActivity {
    private TextView status, notes;
    private Button check, install;
    private ProgressBar bar;
    private Updater.Info found;
    private String curVersion = "1.0.0";
    private volatile boolean busy;

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        setContentView(R.layout.activity_about);
        Bar.setup(this, R.string.menu_about, true, false);
        status = findViewById(R.id.updStatus);
        notes = findViewById(R.id.updNotes);
        check = findViewById(R.id.btnCheck);
        install = findViewById(R.id.btnInstall);
        bar = findViewById(R.id.updProgress);

        int code = 0;
        try {
            PackageInfo pi = getPackageManager().getPackageInfo(getPackageName(), 0);
            curVersion = pi.versionName == null ? "1.0.0" : pi.versionName;
            code = pi.versionCode;
        } catch (Exception ignored) {
        }
        ((TextView) findViewById(R.id.aboutVersion)).setText(getString(R.string.about_version, curVersion, code));
        TextView gh = findViewById(R.id.aboutGit);
        gh.setText(Updater.REPO_URL);
        gh.setOnClickListener(v -> {
            try {
                startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(Updater.REPO_URL)));
            } catch (Exception ignored) {
            }
        });
        check.setOnClickListener(v -> doCheck());
        install.setOnClickListener(v -> doInstall());
    }

    private void doCheck() {
        if (busy) return;
        busy = true;
        found = null;
        install.setVisibility(View.GONE);
        notes.setVisibility(View.GONE);
        check.setEnabled(false);
        status.setText(R.string.update_checking);
        new Thread(() -> {
            Updater.Info info = null;
            String err = null;
            try {
                info = Updater.latest();
            } catch (Exception e) {
                err = getString(R.string.update_net_failed);
            }
            final Updater.Info fi = info;
            final String fe = err;
            runOnUiThread(() -> {
                busy = false;
                check.setEnabled(true);
                if (isFinishing()) return;
                if (fe != null) {
                    status.setText(fe);
                } else if (fi == null || !Updater.newer(fi.version, curVersion)) {
                    status.setText(R.string.update_latest);
                } else if (fi.apkUrl.isEmpty()) {
                    status.setText(R.string.update_no_apk);
                } else {
                    found = fi;
                    status.setText(getString(R.string.update_available, fi.version));
                    install.setVisibility(View.VISIBLE);
                    String n = fi.notes.trim();
                    if (!n.isEmpty()) {
                        notes.setText(n.length() > 700 ? n.substring(0, 700) + "…" : n);
                        notes.setVisibility(View.VISIBLE);
                    }
                }
            });
        }).start();
    }

    private void doInstall() {
        if (busy || found == null) return;
        if (!getPackageManager().canRequestPackageInstalls()) {
            Toast.makeText(this, R.string.update_perm, Toast.LENGTH_LONG).show();
            startActivity(new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:" + getPackageName())));
            return;
        }
        busy = true;
        check.setEnabled(false);
        install.setEnabled(false);
        bar.setProgress(0);
        bar.setVisibility(View.VISIBLE);
        final Updater.Info info = found;
        new Thread(() -> {
            String err = null;
            try {
                File f = Updater.download(this, info, p -> runOnUiThread(() -> {
                    bar.setProgress(p);
                    status.setText(getString(R.string.update_downloading, p));
                }));
                runOnUiThread(() -> status.setText(R.string.update_installing));
                Updater.install(this, f);
            } catch (Exception e) {
                err = "checksum".equals(e.getMessage()) ? getString(R.string.update_bad_hash) : getString(R.string.update_net_failed);
            }
            final String fe = err;
            runOnUiThread(() -> {
                busy = false;
                check.setEnabled(true);
                install.setEnabled(true);
                bar.setVisibility(View.GONE);
                if (fe != null) status.setText(fe);
            });
        }).start();
    }
}
