package com.foxssh.vpn;

import android.app.Activity;
import android.content.Intent;
import android.os.Bundle;
import android.widget.EditText;
import android.widget.Switch;
import android.widget.Toast;

import com.foxssh.vpn.core.CidrSet;

public final class SettingsActivity extends BaseActivity {
    private Prefs prefs;
    private EditText dns1, dns2;
    private Switch ipv6, bypass, adblock;
    private final int[] catIds = {R.id.catAds, R.id.catGambling, R.id.catPorn, R.id.catSocial};
    private EditText allow, deny;

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        setContentView(R.layout.activity_settings);
        prefs = new Prefs(this);
        dns1 = findViewById(R.id.dns1);
        dns2 = findViewById(R.id.dns2);
        ipv6 = findViewById(R.id.ipv6);
        bypass = findViewById(R.id.bypass);
        adblock = findViewById(R.id.adblock);

        dns1.setText(prefs.dns1());
        dns2.setText(prefs.dns2());
        ipv6.setChecked(prefs.ipv6());
        bypass.setChecked(prefs.bypassEnabled());
        adblock.setChecked(prefs.adblockEnabled());
        java.util.List<String> on = java.util.Arrays.asList(prefs.adLists().split(","));
        for (int i = 0; i < catIds.length; i++) {
            ((android.widget.CheckBox) findViewById(catIds[i])).setChecked(on.contains(com.foxssh.vpn.core.AdBlock.IDS[i]));
        }
        allow = findViewById(R.id.adAllow);
        deny = findViewById(R.id.adDeny);
        allow.setText(prefs.adAllow());
        deny.setText(prefs.adBlockRules());

        final android.widget.RadioGroup lg = findViewById(R.id.langGroup);
        lg.check("en".equals(Lang.get(this)) ? R.id.langEn : R.id.langFa);
        lg.setOnCheckedChangeListener((g, id) -> {
            String nl = id == R.id.langEn ? "en" : "fa";
            if (!nl.equals(Lang.get(this))) {
                Lang.set(this, nl);
                recreate();
            }
        });

        if (android.os.Build.VERSION.SDK_INT >= 33) {
            android.widget.Button at = findViewById(R.id.addTile);
            at.setVisibility(android.view.View.VISIBLE);
            at.setOnClickListener(v -> {
                android.app.StatusBarManager sbm = getSystemService(android.app.StatusBarManager.class);
                sbm.requestAddTileService(new android.content.ComponentName(this, FoxTileService.class),
                        getString(R.string.app_name),
                        android.graphics.drawable.Icon.createWithResource(this, R.drawable.ic_tile),
                        getMainExecutor(), r -> { });
            });
        }

        findViewById(R.id.manageBypass).setOnClickListener(v -> startActivity(new Intent(this, BypassActivity.class)));
        findViewById(R.id.viewLog).setOnClickListener(v -> startActivity(new Intent(this, LogActivity.class)));
        findViewById(R.id.forgetKeys).setOnClickListener(v -> {
            prefs.forgetAllHostKeys();
            Toast.makeText(this, R.string.keys_cleared, Toast.LENGTH_SHORT).show();
        });
        Bar.setup(this, R.string.settings, true, false);
        Bar.action1(this, R.drawable.ic_check, this::save);
    }

    private void save() {
        String a = dns1.getText().toString().trim();
        String c = dns2.getText().toString().trim();
        if (!validIp(a) || (!c.isEmpty() && !validIp(c))) {
            Toast.makeText(this, R.string.err_dns, Toast.LENGTH_SHORT).show();
            return;
        }
        prefs.setDns(a, c);
        prefs.setIpv6(ipv6.isChecked());
        prefs.setBypassEnabled(bypass.isChecked());
        prefs.setAdblockEnabled(adblock.isChecked());
        StringBuilder sel = new StringBuilder();
        for (int i = 0; i < catIds.length; i++) {
            if (((android.widget.CheckBox) findViewById(catIds[i])).isChecked()) sel.append(com.foxssh.vpn.core.AdBlock.IDS[i]).append(',');
        }
        prefs.setAdRules(sel.toString(), allow.getText().toString(), deny.getText().toString());
        if (VpnState.active()) {
            startService(new Intent(this, VpnTunnelService.class).setAction(VpnTunnelService.ACTION_RELOAD));
        }
        Toast.makeText(this, R.string.saved, Toast.LENGTH_SHORT).show();
        finish();
    }

    private static boolean validIp(String s) {
        long v = CidrSet.parseIp(s);
        return v >= 0;
    }
}
