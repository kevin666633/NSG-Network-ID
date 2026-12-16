package probe;

import android.app.Activity;
import android.content.Context;
import android.content.SharedPreferences;
import android.content.res.Resources;
import android.graphics.Typeface;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.view.ContextThemeWrapper;
import android.view.Menu;
import android.view.MenuItem;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.PopupMenu;
import android.widget.TextView;

import com.nsgmod.networkid.MainHook;
import com.qtrun.nsg.AdvancedActivity;
import com.qtrun.nsg.NormalActivity;
import com.qtrun.sys.DataSource;
import com.qtrun.udv.header.HeaderCGIFragment;

import io.github.libxposed.api.XposedInterface;
import io.github.libxposed.api.XposedInterface.Chain;
import io.github.libxposed.api.XposedInterface.HookBuilder;
import io.github.libxposed.api.XposedInterface.Hooker;
import io.github.libxposed.api.XposedModuleInterface.PackageReadyParam;

import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;

@SuppressWarnings("deprecation")
public final class Flow {
    private static final String HOST = "com.qtrun.QuickTest";
    private static final int CGI = 0x7f090101, PAGER = 0x7f090102;
    private static final int SETTINGS = 0x7f090103, EXIT = 0x7f090104;
    private static final ClassLoader LOADER = Flow.class.getClassLoader();
    private final Map<Method,Hooker> hooks = new HashMap<>();
    private final DataSource data = new DataSource();
    private final Handler main = new Handler(Looper.getMainLooper());
    private final LinearLayout parent;
    private final FrameLayout header, pager;
    private final TextView detail;
    private final View footer;
    private final HeaderCGIFragment fragment;
    private final Method update, print;
    private Boolean showHeader;

    private static void check(boolean ok, String message) {
        if (!ok) throw new AssertionError(message);
    }

    private static <T> T proxy(Class<T> type, InvocationHandler invoke) {
        return type.cast(Proxy.newProxyInstance(LOADER, new Class<?>[]{type}, invoke));
    }

    private static PackageReadyParam ready(String packageName) {
        return proxy(PackageReadyParam.class, (p,m,args) -> {
            switch (m.getName()) {
                case "getPackageName": return packageName;
                case "getClassLoader": return LOADER;
                default: throw new AssertionError(m);
            }
        });
    }

    private XposedInterface framework() {
        return proxy(XposedInterface.class, (p,m,args) -> {
            if (!m.getName().equals("hook")) throw new AssertionError(m);
            Method target = (Method)args[0];
            return proxy(HookBuilder.class, (builder,op,params) -> {
                if (!op.getName().equals("intercept")) throw new AssertionError(op);
                check(hooks.put(target, (Hooker)params[0]) == null, "duplicate registration");
                return null;
            });
        });
    }

    private Object call(Method target, Object object, Object... values) {
        int[] proceeded = {0};
        Chain chain = proxy(Chain.class, (p,m,args) -> {
            switch (m.getName()) {
                case "getThisObject": return object;
                case "getArg": return values[(int)args[0]];
                case "proceed":
                    proceeded[0]++;
                    return target.invoke(object, values);
                default: throw new AssertionError(m);
            }
        });
        try {
            Object result = hooks.get(target).intercept(chain);
            check(proceeded[0] == 1, "host original must run once");
            return result;
        } catch (Throwable e) {
            throw new AssertionError(e);
        }
    }

    private void verifyMenu(Activity activity, Context ctx) throws Exception {
        Method prepare = activity.getClass().getDeclaredMethod("onPrepareOptionsMenu", Menu.class);
        check(hooks.containsKey(prepare), "missing callback " + prepare);
        Menu menu = new PopupMenu(ctx, parent).getMenu();
        for (int exitOrder : new int[]{0, 50}) {
            menu.clear();
            check(Boolean.FALSE.equals(call(prepare, activity, menu)) && menu.size() == 0,
                    "menu rejected by host was changed");

            MenuItem settings = menu.add(0, SETTINGS, 0, "设置");
            MenuItem exit = menu.add(0, EXIT, exitOrder, "退出");
            int[] clicks = {0};
            settings.setOnMenuItemClickListener(item -> { clicks[0]++; return true; });
            for (int refresh = 0; refresh < 3; refresh++) {
                check(Boolean.TRUE.equals(call(prepare, activity, menu)), "host return changed");
                check(menu.size() == 3, "missing or duplicate network menu entry");
                check(menu.findItem(SETTINGS) == settings && menu.findItem(EXIT) == exit
                        && "设置".contentEquals(settings.getTitle()) && "退出".contentEquals(exit.getTitle()),
                        "host items changed");
                MenuItem added = menu.getItem(0);
                check("网络识别".contentEquals(added.getTitle()) && added.isVisible() && added.isEnabled(),
                        "network menu entry must be visible at the top");
                check(menu.getItem(1) == settings && menu.getItem(2) == exit, "host item order changed");
            }
            check(menu.performIdentifierAction(SETTINGS, 0) && clicks[0] == 1,
                    "host click handler lost");
        }
        System.out.println("PASS " + activity.getClass().getSimpleName()
                + " menu prepare, refresh, rebuild, order, rejection and original click");
    }

    private Flow(Context base) throws Exception {
        Resources r = base.getResources();
        Resources ids = new Resources(r.getAssets(),r.getDisplayMetrics(),r.getConfiguration()) {
            @Override public int getIdentifier(String name,String type,String pkg) {
                if (HOST.equals(pkg) && "id".equals(type)) {
                    if ("cgi_fragment".equals(name)) return CGI;
                    if ("viewpager".equals(name)) return PAGER;
                    if ("menu_exit".equals(name)) return EXIT;
                }
                return super.getIdentifier(name,type,pkg);
            }
        };
        // Do not open the Android system context's real preferences in this shell process.
        SharedPreferences preferences = proxy(SharedPreferences.class, (p, m, args) -> {
            if ("getBoolean".equals(m.getName())) {
                return showHeader != null && "show_header".equals(args[0]) ? showHeader : args[1];
            }
            throw new AssertionError(m);
        });
        Context ctx = new ContextThemeWrapper(base,android.R.style.Theme_Material) {
            @Override public String getPackageName() { return HOST; }
            @Override public Resources getResources() { return ids; }
            @Override public Context getApplicationContext() { return this; }
            @Override public SharedPreferences getSharedPreferences(String name, int mode) {
                return preferences;
            }
        };
        parent = new LinearLayout(ctx);
        parent.setOrientation(LinearLayout.VERTICAL);
        header = new FrameLayout(ctx);
        FrameLayout cgi = new FrameLayout(ctx);
        cgi.setId(CGI);
        View root = new View(ctx);
        cgi.addView(root);
        header.addView(cgi);
        pager = new FrameLayout(ctx);
        pager.setId(PAGER);
        detail = new TextView(ctx);
        detail.setText("Host signaling detail");
        pager.addView(detail);
        footer = new View(ctx);
        parent.addView(header);
        parent.addView(pager);
        parent.addView(footer);
        fragment = new HeaderCGIFragment(root);
        update = HeaderCGIFragment.class.getMethod("arbitraryName",DataSource.class,long.class,short.class,Object.class);
        print = DataSource.class.getMethod("printDetail",long.class,int.class);

        MainHook module = new MainHook();
        module.attachFramework(framework(), () -> {});
        module.onPackageReady(ready(HOST + ".unrelated"));
        check(hooks.isEmpty(), "foreign package was hooked");
        module.onPackageReady(ready(HOST));
        check(hooks.size() == 4 && hooks.containsKey(update) && hooks.containsKey(print),
              "expected header, printDetail and two menu hooks: " + hooks.keySet());
        verifyMenu(new NormalActivity(ctx), ctx);
        verifyMenu(new AdvancedActivity(ctx), ctx);
        System.out.println("PASS package filter, four intercepts: " + hooks.keySet());
    }

    private <T> T ui(Callable<T> task) throws Exception {
        FutureTask<T> call = new FutureTask<>(task);
        main.post(call);
        return call.get(5,TimeUnit.SECONDS);
    }

    private void waitFor(String reason, Callable<Boolean> condition) throws Exception {
        long limit = SystemClock.uptimeMillis() + 5000;
        do {
            if (ui(condition)) return;
            Thread.sleep(20);
        } while (SystemClock.uptimeMillis() < limit);
        throw new AssertionError("timeout: " + reason + " reads=" + data.autoReads.get());
    }

    private TextView bar() {
        check(parent.getChildCount() == 4 && parent.getChildAt(0)==header && parent.getChildAt(2)==pager
                && parent.getChildAt(3)==footer && parent.getChildAt(1) instanceof TextView,
                "unexpected bar position or duplicate");
        check(pager.getChildCount()==1 && pager.getChildAt(0)==detail
                && "Host signaling detail".contentEquals(detail.getText()), "signaling view changed");
        return (TextView)parent.getChildAt(1);
    }

    private boolean visible() {
        return parent.getChildCount() == 4 && bar().getVisibility()==View.VISIBLE
                && bar().isClickable() && bar().getText().toString().contains("华为");
    }

    private void tick(long cursor,int module) {
        call(update,fragment,data,cursor,(short)module,null);
    }

    private void run() throws Exception {
        tick(120,0); // enter from a background thread, dispatch to the real main handler
        waitFor("initial automatic LTE result",this::visible);
        check(!fragment.wrongThread && !data.wrongThread && "nsg-netid-worker".equals(data.worker),
                "main/worker confinement failed");
        System.out.println("PASS automatic scan " + data.worker + ", CGI > "
                + ui(() -> bar().getText().toString()) + " > pager > original footer");

        ui(() -> { showHeader = false; tick(120,0); return null; });
        waitFor("hidden header preference", () -> bar().getVisibility() == View.GONE);
        ui(() -> { showHeader = true; tick(120,0); return null; });
        waitFor("visible header preference", this::visible);
        System.out.println("PASS hidden and restored header on next update");

        int before = data.messageReads.get();
        ui(() -> { tick(99,0); check(bar().getVisibility()==View.GONE,"rewind retained stale bar");return null; });
        waitFor("rewound scan",() -> data.messageReads.get() > before);
        check(DataSource.LTE.equals(call(print,data,100L,-1)),"detail modified");
        Thread.sleep(450);
        check(ui(() -> bar().getVisibility()==View.GONE), "future detail leaked into replay");
        System.out.println("PASS rewind 120 -> 99, hidden, future key 100 rejected");

        tick(120,0x12);
        waitFor("SIM 2 data",() -> data.lastSim==1);
        check(ui(() -> bar().getVisibility()==View.GONE), "SIM 2 inherited result");
        System.out.println("PASS empty SIM 2 stays hidden");

        int reads = data.autoReads.get();
        data.allowAuto = false;
        tick(120,0);
        waitFor("unavailable auto detail",() -> data.autoReads.get()>reads);
        check(ui(() -> bar().getVisibility()==View.GONE),"missing detail must stay hidden");
        check(DataSource.LTE.equals(call(print,data,100L,-1)),"manual detail changed");
        waitFor("manual recovery",this::visible);
        System.out.println("PASS manual printDetail callback, unmodified body, result shown above pager");

        ui(() -> { tick(121,0x12);check(bar().getVisibility()==View.GONE,"switch retained stale bar");return null; });
        waitFor("SIM 2",() -> data.lastSim==1);
        Thread.sleep(500);
        check(ui(() -> bar().getVisibility()==View.GONE),"delayed result leaked to SIM 2");

        // Reproduce simultaneous header update + host printDetail click (e.g. tapping rrc setup).
        data.allowAuto = true;
        data.printDelayMs = 25;
        ui(() -> { tick(100, 0); return null; });
        check(DataSource.LTE.equals(call(print, data, 100L, -1)), "concurrent host detail modified");
        waitFor("concurrent recovery", this::visible);
        check(!data.concurrentPrint, "concurrent DataSource.printDetail detected");
        data.printDelayMs = 0;

        check(fragment.proceeds==8 && !fragment.wrongThread && !data.wrongThread,"thread or proceed failure");
        System.out.println("PASS SIM switch hides stale result, serialized printDetail, signaling content untouched");
    }

    private static void fail(Throwable e) { e.printStackTrace(); System.exit(1); }

    public static void main(String[] args) {
        try {
            Looper.prepareMainLooper();
            Class<?> thread=Class.forName("android.app.ActivityThread");
            Object current=thread.getMethod("systemMain").invoke(null);
            Context ctx=(Context)thread.getMethod("getSystemContext").invoke(current);
            if (Typeface.DEFAULT==null) Typeface.class.getMethod("loadPreinstalledSystemFontMap").invoke(null);
            System.out.println("Android " + android.os.Build.VERSION.SDK_INT + " " + MainHook.class.getClassLoader());
            Flow flow=new Flow(ctx);
            new Thread(() -> {
                try { flow.run(); System.exit(0); } catch(Throwable e){fail(e);}
            },"driver").start();
            Looper.loop();
        } catch(Throwable e) { fail(e); }
    }
}
