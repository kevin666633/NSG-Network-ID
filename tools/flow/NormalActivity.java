package com.qtrun.nsg;

import android.app.Activity;
import android.content.Context;
import android.view.Menu;

/** Test fixture. The real NSG entry point declares this callback on the activity. */
public final class NormalActivity extends Activity {
    public NormalActivity(Context host) { attachBaseContext(host); }

    @Override public boolean onPrepareOptionsMenu(Menu menu) {
        return menu.size() > 0;
    }
}
