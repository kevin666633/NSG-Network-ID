package com.qtrun.nsg;

import android.app.Activity;
import android.content.Context;
import android.view.Menu;

/** Test fixture with the advanced activity's independently declared callback. */
public final class AdvancedActivity extends Activity {
    public AdvancedActivity(Context host) { attachBaseContext(host); }

    @Override public boolean onPrepareOptionsMenu(Menu menu) {
        return menu.size() > 0;
    }
}
