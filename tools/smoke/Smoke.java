package com.nsgmod.networkid;

import android.app.Activity;
import android.content.Context;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.content.res.Resources;
import android.content.res.XmlResourceParser;
import android.graphics.Typeface;
import android.os.Looper;
import android.view.ContextThemeWrapper;
import android.view.Menu;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import dalvik.system.PathClassLoader;

/** Runs via app_process on an emulator. Never instantiates NSG classes or calls their methods. */
@SuppressWarnings("deprecation")
public final class Smoke {
    private static final String PACKAGE = "com.qtrun.QuickTest";
    private static final String ANDROID = "http://schemas.android.com/apk/res/android";

    private static void check(boolean ok, String message) {
        if (!ok) throw new AssertionError(message);
    }

    private static int id(Context context, String name) {
        int id = context.getResources().getIdentifier(name, "id", PACKAGE);
        check(id != 0, "missing NSG id/" + name);
        return id;
    }

    // Keep the APK's container order, IDs, and LinearLayout orientations without loading
    // NSG widgets. Nonlinear views are placeholders, not a rendering of the app.
    private static void hostLayout(Context ctx, String name) throws Exception {
        FrameLayout window = new FrameLayout(ctx);
        ViewGroup current = window;
        Resources resources = ctx.getResources();
        int layout = resources.getIdentifier(name, "layout", PACKAGE);
        try (XmlResourceParser xml = resources.getLayout(layout)) {
            for (int event = xml.next(); event != XmlResourceParser.END_DOCUMENT; event = xml.next()) {
                if (event == XmlResourceParser.START_TAG) {
                    ViewGroup child;
                    if ("LinearLayout".equals(xml.getName())) {
                        LinearLayout linear = new LinearLayout(ctx);
                        linear.setOrientation(xml.getAttributeIntValue(ANDROID, "orientation", 0));
                        child = linear;
                    } else {
                        child = new FrameLayout(ctx);
                    }
                    child.setId(xml.getAttributeResourceValue(ANDROID, "id", View.NO_ID));
                    current.addView(child);
                    current = child;
                } else if (event == XmlResourceParser.END_TAG) {
                    current = (ViewGroup) current.getParent();
                }
            }
        }
        int header = id(ctx, "cgi_fragment");
        int pager = id(ctx, "viewpager");
        ViewGroup cgi = window.findViewById(header);
        check(cgi != null, name + ": CGI container missing");
        View fragment = new View(ctx);
        cgi.addView(fragment);
        TextView bar = HeaderBar.ensure(fragment);
        check(bar != null && bar == HeaderBar.ensure(fragment), name + ": missing or duplicate bar");
        LinearLayout parent = (LinearLayout) bar.getParent();
        int index = parent.indexOfChild(bar);
        check(index > 0 && index + 1 < parent.getChildCount()
                && parent.getChildAt(index - 1).findViewById(header) == cgi
                && parent.getChildAt(index + 1).findViewById(pager) != null,
                name + ": bar must sit between the CGI header and page container");
    }

    private static void layout(Context ctx, String scenario) {
        FrameLayout window = new FrameLayout(ctx);
        LinearLayout root = new LinearLayout(ctx);
        root.setOrientation(scenario.equals("horizontal") ? LinearLayout.HORIZONTAL : LinearLayout.VERTICAL);
        window.addView(root);

        FrameLayout header = new FrameLayout(ctx);
        FrameLayout cgi = new FrameLayout(ctx);
        View fragment = new View(ctx);
        header.addView(cgi);
        cgi.addView(fragment);
        if (!scenario.equals("missing-cgi")) cgi.setId(id(ctx, "cgi_fragment"));

        FrameLayout pages = new FrameLayout(ctx);
        FrameLayout pager = new FrameLayout(ctx);
        if (!scenario.equals("missing-pager")) pager.setId(id(ctx, "viewpager"));
        TextView detail = new TextView(ctx);
        detail.setText("Signaling");
        pager.addView(detail);
        pages.addView(pager);

        boolean reversed = scenario.equals("reversed");
        root.addView(reversed ? pages : header);
        root.addView(reversed ? header : pages);
        View footer = new View(ctx);
        root.addView(footer);

        View anchor = scenario.equals("wrong-fragment") ? detail : fragment;
        TextView first = HeaderBar.ensure(anchor);
        check(first == HeaderBar.ensure(anchor), scenario + ": repeated call changed the view");
        if (scenario.equals("valid")) {
            check(first != null && root.getChildCount() == 4 && root.getChildAt(0) == header
                    && root.getChildAt(1) == first && root.getChildAt(2) == pages,
                    "result must be immediately below the CGI section");
        } else {
            check(first == null && root.getChildCount() == 3, scenario + ": unsafe insertion");
        }
        check(window.getChildCount() == 1 && root.getChildAt(root.getChildCount() - 1) == footer
                && header.getChildCount() == 1 && cgi.getChildCount() == 1
                && pages.getChildCount() == 1 && pager.getChildCount() == 1
                && pager.getChildAt(0) == detail && "Signaling".contentEquals(detail.getText()),
                scenario + ": unexpected change to window, footer, or signaling content");
    }

    private static void checkMenuCallback(ClassLoader loader, String activityName)
            throws ReflectiveOperationException {
        Method callback = HostBindings.menuCallback(loader, activityName);
        check(callback != null, activityName + ": missing options menu callback");
        Class<?> owner = callback.getDeclaringClass();
        check(owner.getClassLoader() == loader && activityName.equals(owner.getName())
                        && Activity.class.isAssignableFrom(owner),
                activityName + ": unexpected menu callback owner " + owner);
        int flags = callback.getModifiers();
        Class<?>[] params = callback.getParameterTypes();
        check(Modifier.isPublic(flags) && !Modifier.isStatic(flags) && !Modifier.isAbstract(flags)
                        && "onPrepareOptionsMenu".equals(callback.getName())
                        && callback.getReturnType() == boolean.class
                        && params.length == 1 && params[0] == Menu.class,
                activityName + ": unexpected menu callback signature " + callback);
    }

    private static void run(Context base, String apk) throws Exception {
        PathClassLoader loader = new PathClassLoader(apk, Smoke.class.getClassLoader());
        Method update = HostBindings.resolve(loader).update;
        check(update.getDeclaringClass().getClassLoader() == loader
                && "com.qtrun.udv.header.HeaderCGIFragment".equals(update.getDeclaringClass().getName()),
                "unexpected callback owner");
        checkMenuCallback(loader, "com.qtrun.nsg.NormalActivity");
        checkMenuCallback(loader, "com.qtrun.nsg.AdvancedActivity");

        PackageManager pm = base.getPackageManager();
        PackageInfo info = pm.getPackageArchiveInfo(apk, 0);
        check(info != null && PACKAGE.equals(info.packageName), "unexpected APK package");
        info.applicationInfo.sourceDir = info.applicationInfo.publicSourceDir = apk;
        Resources resources = pm.getResourcesForApplication(info.applicationInfo);
        Context ctx = new ContextThemeWrapper(base, android.R.style.Theme_Material) {
            @Override public Resources getResources() { return resources; }
            @Override public String getPackageName() { return PACKAGE; }
        };
        hostLayout(ctx, "content_normal");
        hostLayout(ctx, "content_advanced");
        for (String scenario : new String[] {"valid", "missing-cgi", "missing-pager",
                "reversed", "horizontal", "wrong-fragment"}) {
            layout(ctx, scenario);
        }
        System.out.println("PASS NSG " + info.versionName + " " + update
                + " | normal + advanced menu callbacks and XML, 6 synthetic layouts");
    }

    public static void main(String[] args) {
        try {
            Looper.prepareMainLooper();
            Class<?> thread = Class.forName("android.app.ActivityThread");
            Object current = thread.getMethod("systemMain").invoke(null);
            Context base = (Context) thread.getMethod("getSystemContext").invoke(current);
            // app_process skips the normal application binding that initializes TextView fonts.
            if (Typeface.DEFAULT == null)
                Typeface.class.getMethod("loadPreinstalledSystemFontMap").invoke(null);
            run(base, args[0]);
        } catch (Throwable error) {
            error.printStackTrace();
            System.exit(1);
        }
        System.exit(0);
    }
}
