package com.foxssh.vpn;

import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.os.Build;
import android.service.quicksettings.Tile;
import android.service.quicksettings.TileService;

/** کاشی «Fox VPN» در منوی کشویی بالا (Quick Settings): روشن/خاموش کردن اتصال. */
public final class FoxTileService extends TileService implements VpnState.Listener {

    @Override
    protected void attachBaseContext(Context base) {
        super.attachBaseContext(Lang.wrap(base));
    }

    @Override
    public void onStartListening() {
        VpnState.add(this);
        update();
    }

    @Override
    public void onStopListening() {
        VpnState.remove(this);
    }

    @Override
    public void onVpnStateChanged() {
        update();
    }

    @Override
    public void onClick() {
        if (VpnState.active()) {
            startService(new Intent(this, VpnTunnelService.class).setAction(VpnTunnelService.ACTION_DISCONNECT));
            return;
        }
        // اتصال: از یک صفحهٔ شفاف می‌گذرد (مجوز VPN و شروع سرویس پیش‌زمینه از داخل Activity مطمئن‌تر است)
        Intent i = new Intent(this, ConnectActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        if (Build.VERSION.SDK_INT >= 34) {
            startActivityAndCollapse(PendingIntent.getActivity(this, 0, i, PendingIntent.FLAG_IMMUTABLE));
        } else {
            startActivityAndCollapse(i);
        }
    }

    private void update() {
        Tile t = getQsTile();
        if (t == null) return;
        int st = VpnState.status;
        t.setState(st == VpnState.DISCONNECTED ? Tile.STATE_INACTIVE : Tile.STATE_ACTIVE);
        t.setLabel(getString(R.string.app_name));
        if (Build.VERSION.SDK_INT >= 29) {
            int res = st == VpnState.CONNECTED ? R.string.st_connected
                    : st == VpnState.CONNECTING ? R.string.st_connecting
                    : st == VpnState.RECONNECTING ? R.string.st_reconnecting : R.string.st_disconnected;
            t.setSubtitle(getString(res));
        }
        t.updateTile();
    }
}
