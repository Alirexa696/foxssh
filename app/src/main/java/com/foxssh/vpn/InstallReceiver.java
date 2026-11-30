package com.foxssh.vpn;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageInstaller;
import android.widget.Toast;

/** نتیجهٔ نصب آپدیت را از سیستم می‌گیرد (تأیید کاربر / خطا). */
public final class InstallReceiver extends BroadcastReceiver {
    @Override
    public void onReceive(Context ctx, Intent intent) {
        int st = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, -1);
        if (st == PackageInstaller.STATUS_PENDING_USER_ACTION) {
            Intent confirm = intent.getParcelableExtra(Intent.EXTRA_INTENT);
            if (confirm != null) {
                confirm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                ctx.startActivity(confirm);
            }
        } else if (st == PackageInstaller.STATUS_SUCCESS) {
            // برنامه جایگزین می‌شود؛ کاری لازم نیست
        } else if (st == PackageInstaller.STATUS_FAILURE_CONFLICT || st == PackageInstaller.STATUS_FAILURE_INCOMPATIBLE) {
            Toast.makeText(Lang.wrap(ctx), R.string.update_sig_conflict, Toast.LENGTH_LONG).show();
        } else if (st != PackageInstaller.STATUS_FAILURE_ABORTED) {
            String m = intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE);
            Toast.makeText(Lang.wrap(ctx), Lang.wrap(ctx).getString(R.string.update_install_failed, m == null ? "" : m), Toast.LENGTH_LONG).show();
        }
    }
}
