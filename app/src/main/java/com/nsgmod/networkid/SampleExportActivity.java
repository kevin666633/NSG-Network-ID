package com.nsgmod.networkid;

import android.app.Activity;
import android.content.Intent;
import android.graphics.Typeface;
import android.net.Uri;
import android.os.Bundle;
import android.util.DisplayMetrics;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;

/**
 * User-triggered SAF export activity saving sanitized JSON or readable summary to a
 * user-selected location without requesting storage permissions or network access.
 */
public final class SampleExportActivity extends Activity {
    static final String EXTRA_JSON = "sanitized_json";
    static final String EXTRA_SUMMARY = "sanitized_summary";
    static final String EXTRA_BASE_NAME = "suggested_name";

    private static final int REQUEST_CREATE_FILE = 4101;
    private static final int ACCENT_COLOR = 0xFF58D1EB;
    private static final int MATCH = ViewGroup.LayoutParams.MATCH_PARENT;
    private static final int WRAP = ViewGroup.LayoutParams.WRAP_CONTENT;

    private String jsonPayload;
    private String summaryPayload;
    private String baseName;
    private boolean exportJson = true;

    private TextView statusView;
    private TextView previewView;
    private Button formatBtn;
    private Button saveBtn;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        requestWindowFeature(Window.FEATURE_NO_TITLE);

        Intent intent = getIntent();
        jsonPayload = intent != null ? intent.getStringExtra(EXTRA_JSON) : null;
        summaryPayload = intent != null ? intent.getStringExtra(EXTRA_SUMMARY) : null;
        baseName = intent != null ? intent.getStringExtra(EXTRA_BASE_NAME) : null;
        if (baseName == null || baseName.trim().isEmpty()) {
            baseName = "nsg-network-sample";
        }

        buildUi();
        refreshPreview();
    }

    private void buildUi() {
        int primary = resolvePrimaryColor();
        int secondary = (primary & 0x00ffffff) | 0xB3000000;

        int padH = dp(20);
        int padV = dp(16);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(padH, padV, padH, dp(10));

        TextView title = new TextView(this);
        title.setText(R.string.export_header_title);
        title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 18);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        title.setTextColor(primary);
        root.addView(title, MATCH, WRAP);

        TextView subtitle = new TextView(this);
        subtitle.setText(R.string.export_subtitle);
        subtitle.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        subtitle.setTextColor(secondary);
        subtitle.setPadding(0, dp(4), 0, dp(8));
        root.addView(subtitle, MATCH, WRAP);

        statusView = new TextView(this);
        statusView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        statusView.setTextColor(primary);
        statusView.setPadding(0, 0, 0, dp(8));
        root.addView(statusView, MATCH, WRAP);

        final int maxPreviewPx = dp(260);
        ScrollView scroll = new ScrollView(this) {
            @Override
            protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
                super.onMeasure(widthMeasureSpec, MeasureSpec.makeMeasureSpec(maxPreviewPx, MeasureSpec.AT_MOST));
            }
        };
        previewView = new TextView(this);
        previewView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        previewView.setTextColor(secondary);
        previewView.setTextIsSelectable(true);
        previewView.setLineSpacing(dp(2), 1f);
        scroll.addView(previewView, MATCH, WRAP);
        root.addView(scroll, MATCH, WRAP);

        LinearLayout buttons = new LinearLayout(this);
        buttons.setOrientation(LinearLayout.HORIZONTAL);
        buttons.setGravity(Gravity.END | Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams btnLp = new LinearLayout.LayoutParams(MATCH, WRAP);
        btnLp.topMargin = dp(10);

        formatBtn = new Button(this, null, android.R.attr.borderlessButtonStyle);
        formatBtn.setTextColor(primary);
        formatBtn.setAllCaps(false);
        formatBtn.setOnClickListener(v -> {
            exportJson = !exportJson;
            refreshPreview();
        });
        buttons.addView(formatBtn, WRAP, WRAP);

        saveBtn = new Button(this, null, android.R.attr.borderlessButtonStyle);
        saveBtn.setText(R.string.export_btn_save);
        saveBtn.setTextColor(ACCENT_COLOR);
        saveBtn.setTypeface(Typeface.DEFAULT_BOLD);
        saveBtn.setAllCaps(false);
        saveBtn.setOnClickListener(v -> launchSavePicker());
        buttons.addView(saveBtn, WRAP, WRAP);

        Button closeBtn = new Button(this, null, android.R.attr.borderlessButtonStyle);
        closeBtn.setText(R.string.update_btn_close);
        closeBtn.setTextColor(primary);
        closeBtn.setAllCaps(false);
        closeBtn.setOnClickListener(v -> finish());
        buttons.addView(closeBtn, WRAP, WRAP);

        root.addView(buttons, btnLp);
        setContentView(root);

        DisplayMetrics dm = getResources().getDisplayMetrics();
        int width = Math.min(Math.round(dm.widthPixels * 0.92f), dp(440));
        if (getWindow() != null) {
            getWindow().setLayout(width, WRAP);
        }
    }

    private void refreshPreview() {
        String activeText = exportJson ? jsonPayload : summaryPayload;
        if (activeText == null || activeText.trim().isEmpty()) {
            statusView.setText(R.string.export_status_no_data);
            previewView.setVisibility(View.GONE);
            formatBtn.setVisibility(View.GONE);
            saveBtn.setVisibility(View.GONE);
            return;
        }
        statusView.setText(R.string.export_status_ready);
        previewView.setVisibility(View.VISIBLE);
        previewView.setText(activeText);
        formatBtn.setVisibility(View.VISIBLE);
        formatBtn.setText(exportJson ? R.string.export_btn_format_json : R.string.export_btn_format_text);
        saveBtn.setVisibility(View.VISIBLE);
    }

    private void launchSavePicker() {
        String activeText = exportJson ? jsonPayload : summaryPayload;
        if (activeText == null || activeText.trim().isEmpty()) return;

        Intent create = new Intent(Intent.ACTION_CREATE_DOCUMENT);
        create.addCategory(Intent.CATEGORY_OPENABLE);
        create.setType(exportJson ? "application/json" : "text/plain");
        create.putExtra(Intent.EXTRA_TITLE, baseName + (exportJson ? ".json" : ".txt"));
        try {
            startActivityForResult(create, REQUEST_CREATE_FILE);
        } catch (RuntimeException e) {
            String msg = e.getMessage() != null ? e.getMessage() : e.getClass().getSimpleName();
            statusView.setText(getString(R.string.export_status_save_failed, msg));
        }
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode != REQUEST_CREATE_FILE) return;
        if (resultCode != RESULT_OK || data == null || data.getData() == null) {
            statusView.setText(R.string.export_status_cancelled);
            return;
        }
        Uri uri = data.getData();
        String activeText = exportJson ? jsonPayload : summaryPayload;
        if (activeText == null) return;
        try (OutputStream out = getContentResolver().openOutputStream(uri)) {
            if (out == null) throw new IOException("Empty output stream");
            out.write(activeText.getBytes(StandardCharsets.UTF_8));
            out.flush();
            statusView.setText(R.string.export_status_saved);
        } catch (Exception e) {
            String msg = e.getMessage() != null ? e.getMessage() : e.getClass().getSimpleName();
            statusView.setText(getString(R.string.export_status_save_failed, msg));
        }
    }

    private int resolvePrimaryColor() {
        TypedValue tv = new TypedValue();
        if (getTheme().resolveAttribute(android.R.attr.textColorPrimary, tv, true)) {
            if (tv.resourceId != 0) {
                return getResources().getColor(tv.resourceId, getTheme());
            }
            if (tv.type >= TypedValue.TYPE_FIRST_COLOR_INT && tv.type <= TypedValue.TYPE_LAST_COLOR_INT) {
                return tv.data;
            }
        }
        return 0xFFE6EDF3;
    }

    private int dp(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }
}
