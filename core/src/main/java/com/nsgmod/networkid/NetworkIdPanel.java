package com.nsgmod.networkid;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.ContextWrapper;
import android.content.SharedPreferences;
import android.graphics.Typeface;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;

import com.nsgmod.networkid.NetworkIdEngine.ResultSnapshot;

import java.lang.ref.WeakReference;
import java.util.List;

/** Main-thread UI state shared by the overflow menu and the header in the current NSG process. */
final class NetworkIdPanel {
    static final String PREFS = "com.nsgmod.networkid";
    private static final String SHOW_BAR = "show_header";
    private static final int MATCH = ViewGroup.LayoutParams.MATCH_PARENT;
    private static final int WRAP = ViewGroup.LayoutParams.WRAP_CONTENT;

    interface OpenDetails {
        void open(Context context);
    }

    private final Runnable clearCache;
    private final String moduleVersion;
    private final OpenDetails openUpdater;
    private WeakReference<View> rootRef = new WeakReference<>(null);
    private WeakReference<TextView> barRef = new WeakReference<>(null);
    private WeakReference<TextView> detailsRef = new WeakReference<>(null);
    private WeakReference<TextView> updateRowRef = new WeakReference<>(null);
    private WeakReference<AlertDialog> dialogRef = new WeakReference<>(null);
    private SharedPreferences preferences;
    private ResultSnapshot result;
    private String rat = "";
    private boolean hideNrVendor;
    private String nrVendorPlaceholder;
    private String nrVendorDetailNote;
    private String nrVendorSuffix;
    private String summary;
    private String availableUpdateVersion;
    private int dialogPrimaryColor;

    NetworkIdPanel(Runnable clearCache) {
        this(clearCache, null, null);
    }

    NetworkIdPanel(Runnable clearCache, String moduleVersion, OpenDetails openUpdater) {
        this.clearCache = clearCache;
        String trimmed = moduleVersion == null ? null : moduleVersion.trim();
        this.moduleVersion = (trimmed == null || trimmed.isEmpty()) ? null : trimmed;
        this.openUpdater = openUpdater;
    }

    void setAvailableUpdate(String version) {
        if (moduleVersion != null && UpdateChecker.isNewer(version, moduleVersion)) {
            this.availableUpdateVersion = UpdateChecker.normalizeVersion(version);
        } else {
            this.availableUpdateVersion = null;
        }
        renderUpdateRow();
    }

    private SharedPreferences prefs(Context context) {
        if (preferences == null) preferences = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        return preferences;
    }

    void attach(View root, OpenDetails open) {
        TextView bar = barRef.get();
        if (root == rootRef.get() && bar != null && bar.getParent() != null) return;
        TextView next = HeaderBar.ensure(root);
        if (bar != null && bar != next) bar.setVisibility(View.GONE);
        rootRef = new WeakReference<>(root);
        barRef = new WeakReference<>(next);
        if (next == null) return;
        next.setOnClickListener(v -> open.open(v.getContext()));
        renderBar();
    }

    void reset() {
        update(null, "");
    }

    void update(ResultSnapshot result, String rat) {
        update(result, rat, false, null, null, null);
    }

    void update(ResultSnapshot result, String rat, boolean hideNrVendor,
                String nrVendorPlaceholder, String nrVendorDetailNote, String nrVendorSuffix) {
        this.result = result;
        this.rat = rat;
        this.hideNrVendor = hideNrVendor;
        this.nrVendorPlaceholder = nrVendorPlaceholder;
        this.nrVendorDetailNote = nrVendorDetailNote;
        this.nrVendorSuffix = nrVendorSuffix;
        summary = result == null ? null : result.formatCompactSummary(rat, hideNrVendor, nrVendorPlaceholder);
        renderBar();
        renderDetails();
    }

    private void renderBar() {
        TextView bar = barRef.get();
        if (bar == null) return;
        boolean visible = !TextUtils.isEmpty(summary) && prefs(bar.getContext()).getBoolean(SHOW_BAR, true);
        if (visible && !TextUtils.equals(bar.getText(), summary)) bar.setText(summary);
        bar.setVisibility(visible ? View.VISIBLE : View.GONE);
    }

    private void renderDetails() {
        TextView text = detailsRef.get();
        if (text == null) return;
        List<String> lines = result == null ? null
                : result.formatDetailLines(rat, hideNrVendor, nrVendorPlaceholder, nrVendorDetailNote, nrVendorSuffix);
        String body = lines == null || lines.isEmpty()
                ? "暂无识别结果，正在等待当前小区的信令。"
                : TextUtils.join("\n", lines);
        if (!TextUtils.equals(text.getText(), body)) text.setText(body);
    }

    private void renderUpdateRow() {
        TextView row = updateRowRef.get();
        if (row == null || moduleVersion == null) return;
        if (availableUpdateVersion != null) {
            row.setText("发现新版本 v" + availableUpdateVersion + "（当前 v" + moduleVersion + "）· 点击更新");
            row.setTextColor(0xFF58D1EB);
            row.setTypeface(Typeface.DEFAULT_BOLD);
        } else {
            row.setText("当前版本 v" + moduleVersion + " · 检查更新");
            row.setTextColor((dialogPrimaryColor & 0x00ffffff) | 0xB3000000);
            row.setTypeface(Typeface.DEFAULT);
        }
    }

    // Only framework widgets are available across the different NSG class loaders.
    @android.annotation.SuppressLint("UseSwitchCompatOrMaterialCode")
    void show(Context context) {
        while (context instanceof ContextWrapper && !(context instanceof Activity)) {
            context = ((ContextWrapper) context).getBaseContext();
        }
        if (!(context instanceof Activity)) return;
        Activity activity = (Activity) context;
        if (activity.isFinishing() || activity.isDestroyed()) return;
        AlertDialog existing = dialogRef.get();
        if (existing != null && existing.isShowing()) return;

        AlertDialog.Builder builder = new AlertDialog.Builder(activity,
                android.R.style.Theme_DeviceDefault_Dialog_Alert);
        Context themed = builder.getContext();
        int unit = Math.round(4 * themed.getResources().getDisplayMetrics().density);
        LinearLayout content = new LinearLayout(themed);
        content.setOrientation(LinearLayout.VERTICAL);
        content.setPadding(6 * unit, 2 * unit, 6 * unit, unit);

        Switch toggle = new Switch(themed);
        toggle.setText("显示顶部识别条");
        toggle.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16);
        toggle.setMinHeight(12 * unit);
        toggle.setSwitchPadding(3 * unit);
        toggle.setChecked(prefs(activity).getBoolean(SHOW_BAR, true));
        toggle.setOnCheckedChangeListener((button, checked) -> {
            preferences.edit().putBoolean(SHOW_BAR, checked).apply();
            renderBar();
        });
        content.addView(toggle, MATCH, WRAP);

        int primary = toggle.getCurrentTextColor();
        dialogPrimaryColor = primary;
        TextView updateRow = null;
        if (moduleVersion != null && openUpdater != null) {
            updateRow = new TextView(themed);
            updateRow.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
            updateRow.setPadding(0, 2 * unit, 0, 2 * unit);
            updateRow.setMinHeight(10 * unit);
            updateRow.setGravity(Gravity.CENTER_VERTICAL);
            updateRow.setClickable(true);
            TypedValue ripple = new TypedValue();
            if (themed.getTheme().resolveAttribute(android.R.attr.selectableItemBackground, ripple, true)
                    && ripple.resourceId != 0) {
                updateRow.setBackgroundResource(ripple.resourceId);
            }
            content.addView(updateRow, MATCH, WRAP);
        }

        TextView text = new TextView(themed);
        text.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16);
        text.setLineSpacing(unit, 1f);
        text.setPadding(0, 3 * unit, 0, unit);
        text.setTextColor(primary);
        View divider = new View(themed);
        divider.setBackgroundColor((primary & 0x00ffffff) | 0x30000000);
        content.addView(divider, MATCH, Math.max(1, unit / 4));
        content.addView(text, MATCH, WRAP);
        ScrollView scroll = new ScrollView(themed);
        scroll.addView(content, MATCH, WRAP);

        AlertDialog dialog = builder.setTitle("网络识别")
                .setView(scroll)
                .setPositiveButton("关闭", null)
                .setNeutralButton("清除缓存", (d, which) -> {
                    clearCache.run();
                    Toast.makeText(activity, "已清除网络识别缓存", Toast.LENGTH_SHORT).show();
                }).create();
        dialog.setOnDismissListener(d -> {
            if (dialogRef.get() == d) {
                dialogRef.clear();
                detailsRef.clear();
                updateRowRef.clear();
            }
        });
        if (updateRow != null) {
            updateRow.setOnClickListener(v -> {
                dialog.dismiss();
                openUpdater.open(activity);
            });
        }
        dialog.show();
        dialogRef = new WeakReference<>(dialog);
        detailsRef = new WeakReference<>(text);
        updateRowRef = new WeakReference<>(updateRow);
        renderUpdateRow();
        renderDetails();
        // DeviceDefault can assign black button text even on a dark ColorOS dialog.
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setTextColor(primary);
        dialog.getButton(AlertDialog.BUTTON_NEUTRAL).setTextColor(primary);
    }
}
