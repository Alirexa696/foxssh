package com.foxssh.vpn;

import android.app.Activity;
import android.content.Intent;
import android.net.VpnService;
import android.os.Bundle;
import android.widget.Toast;

/** صفحهٔ شفاف برای اتصال از کاشی Quick Settings؛ کار تمام شد بسته می‌شود. */
public final class ConnectActivity extends Activity {
    private static final int REQ_VPN = 1;

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        Prefs prefs = new Prefs(this);
        Profile cur = prefs.selected();
        if (cur == null) {
            Toast.makeText(Lang.wrap(this), R.string.select_first, Toast.LENGTH_SHORT).show();
            startActivity(new Intent(this, ProfilesActivity.class));
            finish();
            return;
        }
        if (cur.user == null || cur.user.isEmpty() || cur.pass == null || cur.pass.isEmpty()) {
            Toast.makeText(Lang.wrap(this), R.string.err_fields, Toast.LENGTH_SHORT).show();
            startActivity(new Intent(this, ProfileEditActivity.class).putExtra("id", cur.id));
            finish();
            return;
        }
        Intent i = VpnService.prepare(this);
        if (i != null) {
            startActivityForResult(i, REQ_VPN);
        } else {
            go();
        }
    }

    @Override
    protected void onActivityResult(int req, int res, Intent data) {
        super.onActivityResult(req, res, data);
        if (req == REQ_VPN && res == RESULT_OK) {
            go();
        } else {
            Toast.makeText(Lang.wrap(this), R.string.err_vpn_permission, Toast.LENGTH_SHORT).show();
            finish();
        }
    }

    private void go() {
        if (!VpnState.active()) {
            startForegroundService(new Intent(this, VpnTunnelService.class).setAction(VpnTunnelService.ACTION_CONNECT));
        }
        finish();
    }
}
