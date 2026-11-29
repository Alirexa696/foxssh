package com.foxssh.vpn;

import android.content.Context;
import android.content.res.Configuration;

import java.util.Locale;

/** زبان برنامه (fa / en)؛ مستقل از زبان سیستم، در تنظیمات عوض می‌شود. */
public final class Lang {
    private Lang() {}

    public static String get(Context c) {
        return c.getSharedPreferences("fox", Context.MODE_PRIVATE).getString("lang", "fa");
    }

    public static void set(Context c, String lang) {
        c.getSharedPreferences("fox", Context.MODE_PRIVATE).edit().putString("lang", lang).apply();
    }

    public static Context wrap(Context base) {
        Locale loc = new Locale(get(base));
        Locale.setDefault(loc);
        Configuration cfg = new Configuration(base.getResources().getConfiguration());
        cfg.setLocale(loc);
        cfg.setLayoutDirection(loc);
        return base.createConfigurationContext(cfg);
    }
}
