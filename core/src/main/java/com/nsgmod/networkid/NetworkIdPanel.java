package com.nsgmod.networkid;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.ContextWrapper;
import android.content.SharedPreferences;
import android.graphics.Typeface;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;

import com.nsgmod.networkid.NetworkHistoryStore.HistoryEntry;
import com.nsgmod.networkid.NetworkHistoryStore.ModeFilter;
import com.nsgmod.networkid.NetworkIdEngine.ResultSnapshot;
import com.nsgmod.networkid.SampleExporter.ExportSample;

import java.lang.ref.WeakReference;
import java.util.List;
import java.util.Locale;

/**
 * Main-thread UI state shared by the overflow menu and the header in the current NSG process.
 *
 * <p>1.3.0 restores the compact 1.2.4 dialog layout (toggle, version/update row, divider,
 * concise details & scored evidence, clear-cache/close buttons) while preserving all 1.3.0
 * professional diagnostics, local history, and frozen sanitized export behind a zero-footprint
 * long-press entry on the evidence area or the dialog title.
 */
final class NetworkIdPanel {
    static final String PREFS = "com.nsgmod.networkid";
    static final String SHOW_BAR = "show_header";
    static final String KEY_HISTORY_PERSIST = "persist_history";
    static final String KEY_HISTORY_DATA = "history_entries_v1";

    private static final int MATCH = ViewGroup.LayoutParams.MATCH_PARENT;
    private static final int WRAP = ViewGroup.LayoutParams.WRAP_CONTENT;

    interface OpenDetails {
        void open(Context context);
    }

    interface ExportLauncher {
        void export(Context context, ExportSample sample);
    }

    interface HistoryPersistListener {
        void onChanged(boolean enabled);
    }

    private final Runnable clearCache;
    private final String moduleVersion;
    private final OpenDetails openUpdater;
    private final NetworkHistoryStore historyStore;
    private final ExportLauncher exportLauncher;
    private final HistoryPersistListener historyPersistListener;
    private final Runnable clearHistoryAction;

    private WeakReference<View> rootRef = new WeakReference<>(null);
    private WeakReference<TextView> barRef = new WeakReference<>(null);
    private WeakReference<TextView> detailsRef = new WeakReference<>(null);
    private WeakReference<TextView> advancedDetailsRef = new WeakReference<>(null);
    private WeakReference<TextView> updateRowRef = new WeakReference<>(null);
    private WeakReference<AlertDialog> dialogRef = new WeakReference<>(null);
    private WeakReference<AlertDialog> advancedDialogRef = new WeakReference<>(null);

    private SharedPreferences preferences;
    private ResultSnapshot result;
    private NetworkIdEngine.CellContext cellContext;
    private String rat = "";
    private boolean isReplay;
    private long sessionStartedMs = System.currentTimeMillis();
    private boolean hideNrVendor;
    private String nrVendorPlaceholder;
    private String nrVendorDetailNote;
    private String nrVendorSuffix;
    private String summary;
    private String availableUpdateVersion;
    private int dialogPrimaryColor;

    NetworkIdPanel(Runnable clearCache) {
        this(clearCache, null, null, null, null, null, null);
    }

    NetworkIdPanel(Runnable clearCache, String moduleVersion, OpenDetails openUpdater) {
        this(clearCache, moduleVersion, openUpdater, null, null, null, null);
    }

    NetworkIdPanel(Runnable clearCache, String moduleVersion, OpenDetails openUpdater,
                   NetworkHistoryStore historyStore, ExportLauncher exportLauncher,
                   HistoryPersistListener historyPersistListener, Runnable clearHistoryAction) {
        this.clearCache = clearCache;
        String trimmed = moduleVersion == null ? null : moduleVersion.trim();
        this.moduleVersion = (trimmed == null || trimmed.isEmpty()) ? null : trimmed;
        this.openUpdater = openUpdater;
        this.historyStore = historyStore;
        this.exportLauncher = exportLauncher;
        this.historyPersistListener = historyPersistListener;
        this.clearHistoryAction = clearHistoryAction;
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
        this.cellContext = null;
        this.isReplay = false;
        this.sessionStartedMs = System.currentTimeMillis();
        update(null, "");
    }

    void update(ResultSnapshot result, String rat) {
        update(result, null, rat, false, 0L, false, null, null, null);
    }

    void update(ResultSnapshot result, String rat, boolean hideNrVendor,
                String nrVendorPlaceholder, String nrVendorDetailNote, String nrVendorSuffix) {
        update(result, this.cellContext, rat, this.isReplay, this.sessionStartedMs,
                hideNrVendor, nrVendorPlaceholder, nrVendorDetailNote, nrVendorSuffix);
    }

    void update(ResultSnapshot result, NetworkIdEngine.CellContext cellContext, String rat,
                boolean isReplay, long sessionStartedMs, boolean hideNrVendor,
                String nrVendorPlaceholder, String nrVendorDetailNote, String nrVendorSuffix) {
        this.result = result;
        this.cellContext = cellContext;
        this.rat = rat == null ? "" : rat;
        this.isReplay = isReplay;
        this.sessionStartedMs = sessionStartedMs;
        this.hideNrVendor = hideNrVendor;
        this.nrVendorPlaceholder = nrVendorPlaceholder;
        this.nrVendorDetailNote = nrVendorDetailNote;
        this.nrVendorSuffix = nrVendorSuffix;
        summary = result == null ? null : result.formatCompactSummary(this.rat, hideNrVendor, nrVendorPlaceholder);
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
        if (text != null) {
            String body = formatMainBody();
            if (!TextUtils.equals(text.getText(), body)) text.setText(body);
        }
        renderAdvancedDetails();
    }

    private void renderAdvancedDetails() {
        TextView adv = advancedDetailsRef.get();
        if (adv == null) return;
        String body = formatAdvancedBody();
        if (!TextUtils.equals(adv.getText(), body)) adv.setText(body);
    }

    String formatMainBody() {
        List<String> lines = result == null ? null
                : result.formatDetailLines(rat, hideNrVendor, nrVendorPlaceholder, nrVendorDetailNote, nrVendorSuffix);
        return lines == null || lines.isEmpty()
                ? "暂无识别结果，正在等待当前小区的信令。"
                : TextUtils.join("\n", lines);
    }

    String formatAdvancedBody() {
        List<String> lines = result == null ? null
                : result.formatAdvancedLines(rat, hideNrVendor, nrVendorPlaceholder);
        return lines == null || lines.isEmpty()
                ? "暂无识别结果，正在等待当前小区的信令。"
                : TextUtils.join("\n", lines);
    }

    private void renderUpdateRow() {
        TextView row = updateRowRef.get();
        if (row == null || moduleVersion == null) return;
        if (availableUpdateVersion != null) {
            row.setText(formatUpdateAvailableText(availableUpdateVersion, moduleVersion));
            row.setTextColor(0xFF58D1EB);
            row.setTypeface(Typeface.DEFAULT_BOLD);
        } else {
            row.setText(formatUpdateCurrentText(moduleVersion));
            row.setTextColor((dialogPrimaryColor & 0x00ffffff) | 0xB3000000);
            row.setTypeface(Typeface.DEFAULT);
        }
    }

    private static String formatUpdateAvailableText(String available, String current) {
        return String.format(Locale.US, "发现新版本 v%s（当前 v%s）· 点击更新", available, current);
    }

    private static String formatUpdateCurrentText(String current) {
        return String.format(Locale.US, "当前版本 v%s · 检查更新", current);
    }

    // Only framework widgets are available across the different NSG class loaders.
    @android.annotation.SuppressLint({"UseSwitchCompatOrMaterialCode", "DiscouragedApi"})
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
            applyRipple(themed, updateRow);
            content.addView(updateRow, MATCH, WRAP);
        }

        View divider = new View(themed);
        divider.setBackgroundColor((primary & 0x00ffffff) | 0x30000000);
        content.addView(divider, MATCH, Math.max(1, unit / 4));

        TextView text = new TextView(themed);
        text.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16);
        text.setLineSpacing(unit, 1f);
        text.setPadding(0, 3 * unit, 0, unit);
        text.setTextColor(primary);
        text.setLongClickable(true);
        text.setOnLongClickListener(v -> {
            showAdvancedDialog(activity);
            return true;
        });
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
        // Zero-footprint fallback trigger: long-press the dialog title even when no evidence exists.
        attachTitleLongPress(dialog, themed, activity);
        dialogRef = new WeakReference<>(dialog);
        detailsRef = new WeakReference<>(text);
        updateRowRef = new WeakReference<>(updateRow);
        renderUpdateRow();
        renderDetails();
        // DeviceDefault can assign black button text even on a dark ColorOS dialog.
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setTextColor(primary);
        dialog.getButton(AlertDialog.BUTTON_NEUTRAL).setTextColor(primary);
    }

    @android.annotation.SuppressLint("DiscouragedApi")
    private void attachTitleLongPress(AlertDialog dialog, Context themed, Activity activity) {
        if (dialog == null) return;
        View titleView = null;
        int alertTitleId = themed.getResources().getIdentifier("alertTitle", "id", "android");
        if (alertTitleId != 0) titleView = dialog.findViewById(alertTitleId);
        if (titleView == null) titleView = dialog.findViewById(android.R.id.title);
        if (titleView != null) {
            titleView.setLongClickable(true);
            titleView.setOnLongClickListener(v -> {
                showAdvancedDialog(activity);
                return true;
            });
        }
    }

    void showAdvancedDialog(Activity activity) {
        if (activity == null || activity.isFinishing() || activity.isDestroyed()) return;
        AlertDialog existing = advancedDialogRef.get();
        if (existing != null && existing.isShowing()) return;

        AlertDialog.Builder builder = new AlertDialog.Builder(activity,
                android.R.style.Theme_DeviceDefault_Dialog_Alert);
        Context themed = builder.getContext();
        int unit = Math.round(4 * themed.getResources().getDisplayMetrics().density);

        LinearLayout content = new LinearLayout(themed);
        content.setOrientation(LinearLayout.VERTICAL);
        content.setPadding(5 * unit, 2 * unit, 5 * unit, unit);

        TextView advText = new TextView(themed);
        advText.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f);
        advText.setLineSpacing(unit * 0.7f, 1f);
        advText.setPadding(0, unit, 0, unit);
        advText.setTextIsSelectable(true);
        int primary = dialogPrimaryColor != 0 ? dialogPrimaryColor : advText.getCurrentTextColor();
        advText.setTextColor(primary);
        content.addView(advText, MATCH, WRAP);

        ScrollView scroll = new ScrollView(themed);
        scroll.addView(content, MATCH, WRAP);

        AlertDialog d = builder.setTitle("高级识别详情")
                .setView(scroll)
                .setPositiveButton("关闭", null)
                .setNeutralButton("识别历史", null)
                .setNegativeButton("导出脱敏样本", null)
                .create();
        d.setOnDismissListener(dlg -> {
            if (advancedDialogRef.get() == dlg) {
                advancedDialogRef.clear();
                advancedDetailsRef.clear();
            }
        });
        d.show();
        advancedDialogRef = new WeakReference<>(d);
        advancedDetailsRef = new WeakReference<>(advText);
        renderAdvancedDetails();

        Button closeBtn = d.getButton(AlertDialog.BUTTON_POSITIVE);
        Button historyBtn = d.getButton(AlertDialog.BUTTON_NEUTRAL);
        Button exportBtn = d.getButton(AlertDialog.BUTTON_NEGATIVE);
        if (closeBtn != null) closeBtn.setTextColor(primary);
        if (historyBtn != null) {
            historyBtn.setTextColor(0xFF58D1EB);
            historyBtn.setOnClickListener(v -> showHistoryDialog(activity));
        }
        if (exportBtn != null) {
            exportBtn.setTextColor(0xFF58D1EB);
            exportBtn.setOnClickListener(v -> showExportPreviewDialog(activity));
        }
    }

    @android.annotation.SuppressLint("UseSwitchCompatOrMaterialCode")
    private void showHistoryDialog(Activity activity) {
        if (historyStore == null) {
            Toast.makeText(activity, "当前环境暂不支持本地识别历史", Toast.LENGTH_SHORT).show();
            return;
        }
        AlertDialog.Builder builder = new AlertDialog.Builder(activity,
                android.R.style.Theme_DeviceDefault_Dialog_Alert);
        Context themed = builder.getContext();
        int unit = Math.round(4 * themed.getResources().getDisplayMetrics().density);
        LinearLayout root = new LinearLayout(themed);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(5 * unit, 2 * unit, 5 * unit, unit);

        Switch persistSwitch = new Switch(themed);
        persistSwitch.setText("持久化保存识别历史");
        persistSwitch.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14.5f);
        persistSwitch.setChecked(historyStore.isPersistenceEnabled());
        int primary = persistSwitch.getCurrentTextColor();
        int secondary = (primary & 0x00ffffff) | 0xB3000000;
        root.addView(persistSwitch, MATCH, WRAP);

        LinearLayout filterRow = new LinearLayout(themed);
        filterRow.setOrientation(LinearLayout.HORIZONTAL);
        Button btnAll = new Button(themed, null, android.R.attr.borderlessButtonStyle);
        Button btnLive = new Button(themed, null, android.R.attr.borderlessButtonStyle);
        Button btnReplay = new Button(themed, null, android.R.attr.borderlessButtonStyle);
        btnAll.setText("全部");
        btnLive.setText("实时");
        btnReplay.setText("回放");
        for (Button b : new Button[]{btnAll, btnLive, btnReplay}) {
            b.setAllCaps(false);
            filterRow.addView(b, WRAP, WRAP);
        }
        root.addView(filterRow, MATCH, WRAP);

        TextView listText = new TextView(themed);
        listText.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        listText.setTextColor(secondary);
        listText.setLineSpacing(unit * 0.8f, 1f);
        listText.setPadding(0, 2 * unit, 0, 2 * unit);
        ScrollView scroll = new ScrollView(themed);
        scroll.addView(listText, MATCH, WRAP);
        root.addView(scroll, MATCH, Math.round(280 * themed.getResources().getDisplayMetrics().density));

        final ModeFilter[] currentFilter = {ModeFilter.ALL};
        Runnable refresh = () -> {
            btnAll.setTextColor(currentFilter[0] == ModeFilter.ALL ? 0xFF58D1EB : primary);
            btnLive.setTextColor(currentFilter[0] == ModeFilter.LIVE ? 0xFF58D1EB : primary);
            btnReplay.setTextColor(currentFilter[0] == ModeFilter.REPLAY ? 0xFF58D1EB : primary);
            List<HistoryEntry> items = historyStore.list(currentFilter[0], System.currentTimeMillis());
            if (items.isEmpty()) {
                listText.setText("暂无匹配的识别历史记录。");
            } else {
                StringBuilder sb = new StringBuilder();
                for (int i = 0; i < items.size(); i++) {
                    if (i > 0) sb.append("\n\n");
                    sb.append(items.get(i).formatDisplayLine());
                }
                listText.setText(sb.toString());
            }
        };

        btnAll.setOnClickListener(v -> { currentFilter[0] = ModeFilter.ALL; refresh.run(); });
        btnLive.setOnClickListener(v -> { currentFilter[0] = ModeFilter.LIVE; refresh.run(); });
        btnReplay.setOnClickListener(v -> { currentFilter[0] = ModeFilter.REPLAY; refresh.run(); });
        persistSwitch.setOnCheckedChangeListener((b, checked) -> {
            if (historyPersistListener != null) historyPersistListener.onChanged(checked);
            refresh.run();
        });
        refresh.run();

        AlertDialog d = builder.setTitle("本地识别历史（最多100条 / 7天）")
                .setView(root)
                .setPositiveButton("返回", null)
                .setNeutralButton("清空历史", (dlg, w) -> {
                    if (clearHistoryAction != null) clearHistoryAction.run();
                    Toast.makeText(activity, "已清空本地识别历史", Toast.LENGTH_SHORT).show();
                }).create();
        d.show();
        d.getButton(AlertDialog.BUTTON_POSITIVE).setTextColor(primary);
        d.getButton(AlertDialog.BUTTON_NEUTRAL).setTextColor(primary);
    }

    private void showExportPreviewDialog(Activity activity) {
        if (result == null) {
            Toast.makeText(activity, "当前暂无可导出的识别样本", Toast.LENGTH_SHORT).show();
            return;
        }
        int shift = computeDeterministicShift(cellContext);
        // 1.3.0: freeze snapshot upon opening preview so live station switches cannot mutate exported data.
        final SampleExporter.Snapshot frozen = SampleExporter.freeze(
                result, cellContext, rat, moduleVersion, isReplay,
                Math.max(0L, System.currentTimeMillis() - sessionStartedMs), shift, hideNrVendor);
        if (frozen == null) return;
        ExportSample initialSample = frozen.build("");
        if (initialSample == null) return;

        AlertDialog.Builder builder = new AlertDialog.Builder(activity,
                android.R.style.Theme_DeviceDefault_Dialog_Alert);
        Context themed = builder.getContext();
        int unit = Math.round(4 * themed.getResources().getDisplayMetrics().density);
        LinearLayout root = new LinearLayout(themed);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(5 * unit, 2 * unit, 5 * unit, unit);

        EditText labelInput = new EditText(themed);
        labelInput.setHint("可选人工标注（例如：商圈n78弱覆盖测试）");
        labelInput.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        root.addView(labelInput, MATCH, WRAP);

        TextView preview = new TextView(themed);
        preview.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        preview.setText(initialSample.formatReadableSummary());
        int primary = dialogPrimaryColor != 0 ? dialogPrimaryColor : preview.getCurrentTextColor();
        preview.setTextColor((primary & 0x00ffffff) | 0xD9000000);
        ScrollView scroll = new ScrollView(themed);
        scroll.addView(preview, MATCH, WRAP);
        root.addView(scroll, MATCH, Math.round(250 * themed.getResources().getDisplayMetrics().density));

        AlertDialog d = builder.setTitle("脱敏样本导出预览")
                .setView(root)
                .setPositiveButton("导出文件...", (dlg, w) -> {
                    String label = labelInput.getText() == null ? "" : labelInput.getText().toString().trim();
                    ExportSample finalSample = frozen.build(label);
                    if (finalSample != null && exportLauncher != null) {
                        exportLauncher.export(activity, finalSample);
                    }
                })
                .setNeutralButton("复制脱敏摘要", (dlg, w) -> {
                    String label = labelInput.getText() == null ? "" : labelInput.getText().toString().trim();
                    ExportSample finalSample = frozen.build(label);
                    if (finalSample != null) {
                        ClipboardManager cm = (ClipboardManager) activity.getSystemService(Context.CLIPBOARD_SERVICE);
                        if (cm != null) {
                            cm.setPrimaryClip(ClipData.newPlainText("NSG脱敏样本", finalSample.formatReadableSummary()));
                            Toast.makeText(activity, "已复制脱敏摘要到剪贴板", Toast.LENGTH_SHORT).show();
                        }
                    }
                })
                .setNegativeButton("取消", null)
                .create();
        d.show();
        d.getButton(AlertDialog.BUTTON_POSITIVE).setTextColor(0xFF58D1EB);
        d.getButton(AlertDialog.BUTTON_NEUTRAL).setTextColor(primary);
        d.getButton(AlertDialog.BUTTON_NEGATIVE).setTextColor(primary);
    }

    private static int computeDeterministicShift(NetworkIdEngine.CellContext ctx) {
        int seed = 137;
        if (ctx != null && ctx.nrPci != null) seed = (seed * 31 + ctx.nrPci) % 700 + 47;
        else if (ctx != null && ctx.ltePci != null) seed = (seed * 31 + ctx.ltePci) % 300 + 37;
        return seed;
    }

    private static void applyRipple(Context themed, View v) {
        TypedValue ripple = new TypedValue();
        if (themed.getTheme().resolveAttribute(android.R.attr.selectableItemBackground, ripple, true)
                && ripple.resourceId != 0) {
            v.setBackgroundResource(ripple.resourceId);
        }
    }
}
