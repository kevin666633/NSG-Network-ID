package com.qtrun.udv.header;

import android.os.Looper;
import android.view.View;
import com.qtrun.sys.DataSource;

public final class HeaderCGIFragment {
    private final View root;
    public volatile int proceeds;
    public volatile boolean wrongThread;

    public HeaderCGIFragment(View root) { this.root = root; }

    public View getView() {
        if (Looper.myLooper() != Looper.getMainLooper()) wrongThread = true;
        return root;
    }

    public void arbitraryName(DataSource source, long cursor, short module, Object other) {
        proceeds++;
    }
}
