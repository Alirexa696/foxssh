package com.foxssh.vpn;

import android.app.Activity;
import android.content.Context;

/** پایهٔ همهٔ صفحه‌ها: زبان برنامه را اعمال می‌کند و با تغییر زبان صفحه را بازسازی می‌کند. */
public abstract class BaseActivity extends Activity {
    private String lang;

    @Override
    protected void attachBaseContext(Context base) {
        lang = Lang.get(base);
        super.attachBaseContext(Lang.wrap(base));
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (!Lang.get(this).equals(lang)) recreate();
    }
}
