package com.nsgmod.networkid;

import android.app.Activity;
import android.util.Log;
import android.view.Menu;
import android.view.MenuItem;
import android.view.View;

import io.github.libxposed.api.XposedModule;

public final class MainHook extends XposedModule {
    private static final String TAG = "NSGNetworkId";
    private final int itemId = View.generateViewId();

    @Override
    public void onPackageReady(PackageReadyParam param) {
        if (!"com.qtrun.QuickTest".equals(param.getPackageName())) return;
        ClassLoader loader = param.getClassLoader();
        NetworkIdHook network = new NetworkIdHook(this, loader, () -> true, BuildConfig.VERSION_NAME);
        if (!network.install()) return;
        installMenu(loader, "com.qtrun.nsg.NormalActivity", network);
        installMenu(loader, "com.qtrun.nsg.AdvancedActivity", network);
    }

    private void installMenu(ClassLoader loader, String name, NetworkIdHook network) {
        try {
            hook(HostBindings.menuCallback(loader, name)).intercept(chain -> {
                Object result = chain.proceed();
                if (!Boolean.TRUE.equals(result)) return result;
                try {
                    Menu menu = (Menu) chain.getArg(0);
                    Activity activity = (Activity) chain.getThisObject();
                    if (menu != null && menu.findItem(itemId) == null) {
                        MenuItem entry = addEntry(menu);
                        entry.setShowAsAction(MenuItem.SHOW_AS_ACTION_NEVER);
                        entry.setOnMenuItemClickListener(item -> {
                            network.showDetails(activity);
                            return true;
                        });
                    }
                } catch (RuntimeException e) {
                    Log.w(TAG, "Cannot add network identification menu", e);
                }
                return result;
            });
        } catch (Throwable t) {
            Log.w(TAG, "Menu unavailable for " + name, t);
        }
    }

    private MenuItem addEntry(Menu menu) {
        // AppCompat sorts category 5 before default items. Keep NSG's Exit action last.
        try {
            return menu.add(Menu.NONE, itemId, 5 << 16, "网络识别");
        } catch (IllegalArgumentException unsupportedCategory) {
            return menu.add(Menu.NONE, itemId, Menu.NONE, "网络识别");
        }
    }
}
