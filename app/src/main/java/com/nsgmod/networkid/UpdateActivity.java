package com.nsgmod.networkid;

import android.app.Activity;
import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.content.pm.Signature;
import android.content.pm.SigningInfo;
import android.graphics.Typeface;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.util.DisplayMetrics;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.TextView;

import com.nsgmod.networkid.UpdateChecker.UpgradeRejectReason;

import java.io.File;
import java.io.IOException;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HashSet;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

/** In-module updater dialog activity: checks GitHub Releases, verifies APK & launches installer. */
public final class UpdateActivity extends Activity {
    private static final int ACCENT_COLOR = 0xFF58D1EB;
    private static final int MATCH = ViewGroup.LayoutParams.MATCH_PARENT;
    private static final int WRAP = ViewGroup.LayoutParams.WRAP_CONTENT;

    private final Handler main = new Handler(Looper.getMainLooper());
    private final AtomicInteger generation = new AtomicInteger();
    private volatile Thread activeWorker;
    private volatile AtomicBoolean activeCancel;

    private TextView statusView;
    private ProgressBar progressBar;
    private TextView progressText;
    private ScrollView notesScroll;
    private TextView notesView;
    private TextView hintView;
    private Button secondaryBtn;
    private Button primaryBtn;
    private Button closeBtn;

    private int primaryTextColor;
    private int secondaryTextColor;
    private UpdateChecker.ReleaseInfo latestInfo;
    private boolean verifiedApkReady;
    private boolean waitingInstallPermission;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        requestWindowFeature(Window.FEATURE_NO_TITLE);
        buildUi();
        startCheck();
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (waitingInstallPermission) {
            waitingInstallPermission = false;
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O
                    && getPackageManager().canRequestPackageInstalls()
                    && verifiedApkReady) {
                launchInstaller();
            }
        }
    }

    @Override
    protected void onDestroy() {
        cancelActiveWorker();
        super.onDestroy();
    }

    private void buildUi() {
        primaryTextColor = resolvePrimaryColor();
        secondaryTextColor = (primaryTextColor & 0x00ffffff) | 0xB3000000;

        int padH = dp(20);
        int padV = dp(16);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(padH, padV, padH, dp(10));

        TextView title = new TextView(this);
        title.setText(R.string.update_header_title);
        title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 18);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        title.setTextColor(primaryTextColor);
        root.addView(title, MATCH, WRAP);

        TextView currentVer = new TextView(this);
        currentVer.setText(getString(R.string.update_current_version,
                BuildConfig.VERSION_NAME, BuildConfig.VERSION_CODE));
        currentVer.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        currentVer.setTextColor(secondaryTextColor);
        currentVer.setPadding(0, dp(4), 0, dp(10));
        root.addView(currentVer, MATCH, WRAP);

        statusView = new TextView(this);
        statusView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
        statusView.setTextColor(primaryTextColor);
        statusView.setLineSpacing(dp(3), 1f);
        root.addView(statusView, MATCH, WRAP);

        progressBar = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        progressBar.setMax(1000);
        progressBar.setVisibility(View.GONE);
        LinearLayout.LayoutParams pbLp = new LinearLayout.LayoutParams(MATCH, WRAP);
        pbLp.topMargin = dp(10);
        root.addView(progressBar, pbLp);

        progressText = new TextView(this);
        progressText.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        progressText.setTextColor(secondaryTextColor);
        progressText.setVisibility(View.GONE);
        progressText.setPadding(0, dp(4), 0, 0);
        root.addView(progressText, MATCH, WRAP);

        final int maxNotesPx = dp(240);
        notesScroll = new ScrollView(this) {
            @Override
            protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
                super.onMeasure(widthMeasureSpec, MeasureSpec.makeMeasureSpec(maxNotesPx, MeasureSpec.AT_MOST));
            }
        };
        notesScroll.setVisibility(View.GONE);
        LinearLayout.LayoutParams scrollLp = new LinearLayout.LayoutParams(MATCH, WRAP);
        scrollLp.topMargin = dp(10);

        notesView = new TextView(this);
        notesView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        notesView.setTextColor(secondaryTextColor);
        notesView.setLineSpacing(dp(3), 1f);
        notesScroll.addView(notesView, MATCH, WRAP);
        root.addView(notesScroll, scrollLp);

        hintView = new TextView(this);
        hintView.setText(R.string.update_install_hint);
        hintView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        hintView.setTextColor(secondaryTextColor);
        hintView.setPadding(0, dp(10), 0, 0);
        hintView.setVisibility(View.GONE);
        root.addView(hintView, MATCH, WRAP);

        LinearLayout buttons = new LinearLayout(this);
        buttons.setOrientation(LinearLayout.HORIZONTAL);
        buttons.setGravity(Gravity.END | Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams btnBarLp = new LinearLayout.LayoutParams(MATCH, WRAP);
        btnBarLp.topMargin = dp(12);

        secondaryBtn = new Button(this, null, android.R.attr.borderlessButtonStyle);
        secondaryBtn.setTextColor(primaryTextColor);
        secondaryBtn.setAllCaps(false);
        secondaryBtn.setVisibility(View.GONE);
        buttons.addView(secondaryBtn, WRAP, WRAP);

        primaryBtn = new Button(this, null, android.R.attr.borderlessButtonStyle);
        primaryBtn.setTextColor(ACCENT_COLOR);
        primaryBtn.setTypeface(Typeface.DEFAULT_BOLD);
        primaryBtn.setAllCaps(false);
        primaryBtn.setVisibility(View.GONE);
        buttons.addView(primaryBtn, WRAP, WRAP);

        closeBtn = new Button(this, null, android.R.attr.borderlessButtonStyle);
        closeBtn.setText(R.string.update_btn_close);
        closeBtn.setTextColor(primaryTextColor);
        closeBtn.setAllCaps(false);
        closeBtn.setOnClickListener(v -> finish());
        buttons.addView(closeBtn, WRAP, WRAP);

        root.addView(buttons, btnBarLp);
        setContentView(root);

        DisplayMetrics dm = getResources().getDisplayMetrics();
        int width = Math.min(Math.round(dm.widthPixels * 0.9f), dp(420));
        if (getWindow() != null) {
            getWindow().setLayout(width, WRAP);
        }
    }

    private void startCheck() {
        cancelActiveWorker();
        final int gen = generation.incrementAndGet();
        verifiedApkReady = false;
        waitingInstallPermission = false;
        latestInfo = null;

        statusView.setText(R.string.update_status_checking);
        progressBar.setVisibility(View.GONE);
        progressText.setVisibility(View.GONE);
        notesScroll.setVisibility(View.GONE);
        hintView.setVisibility(View.GONE);
        primaryBtn.setVisibility(View.GONE);
        secondaryBtn.setVisibility(View.GONE);

        Thread worker = new Thread(() -> {
            try {
                UpdateChecker.ReleaseInfo info = UpdateChecker.fetchLatest(BuildConfig.VERSION_NAME);
                main.post(() -> {
                    if (gen != generation.get() || isFinishing() || isDestroyed()) return;
                    onCheckResult(info);
                });
            } catch (Exception e) {
                String msg = e.getMessage() != null ? e.getMessage() : e.getClass().getSimpleName();
                main.post(() -> {
                    if (gen != generation.get() || isFinishing() || isDestroyed()) return;
                    onCheckError(msg);
                });
            }
        }, "nsg-netid-check");
        worker.setDaemon(true);
        activeWorker = worker;
        worker.start();
    }

    private void onCheckResult(UpdateChecker.ReleaseInfo info) {
        if (info == null) {
            onCheckError(getString(R.string.update_error_no_release));
            return;
        }
        latestInfo = info;
        if (UpdateChecker.isNewer(info.version, BuildConfig.VERSION_NAME)) {
            String sizeLabel = info.apkSize > 0
                    ? getString(R.string.update_found_size, UpdateChecker.formatBytes(info.apkSize))
                    : "";
            statusView.setText(getString(R.string.update_found_new_version, info.version, sizeLabel));
            if (info.notes != null && !info.notes.trim().isEmpty()) {
                notesView.setText(info.notes.trim());
                notesScroll.setVisibility(View.VISIBLE);
            } else {
                notesScroll.setVisibility(View.GONE);
            }
            hintView.setVisibility(View.VISIBLE);

            if (info.apkUrl != null) {
                primaryBtn.setText(R.string.update_btn_download_install);
                primaryBtn.setVisibility(View.VISIBLE);
                primaryBtn.setOnClickListener(v -> startDownload());
            } else {
                primaryBtn.setVisibility(View.GONE);
            }
            secondaryBtn.setText(R.string.update_btn_open_web);
            secondaryBtn.setVisibility(View.VISIBLE);
            secondaryBtn.setOnClickListener(v -> openBrowser(info.htmlUrl));
        } else {
            File stale = UpdateApkProvider.apkFile(this);
            if (stale.exists()) stale.delete();
            statusView.setText(getString(R.string.update_status_latest, BuildConfig.VERSION_NAME));
            notesScroll.setVisibility(View.GONE);
            hintView.setVisibility(View.GONE);

            primaryBtn.setText(R.string.update_btn_recheck);
            primaryBtn.setVisibility(View.VISIBLE);
            primaryBtn.setOnClickListener(v -> startCheck());

            secondaryBtn.setText(R.string.update_btn_open_releases);
            secondaryBtn.setVisibility(View.VISIBLE);
            secondaryBtn.setOnClickListener(v -> openBrowser(UpdateChecker.WEB_RELEASES_URL));
        }
    }

    private void onCheckError(String msg) {
        statusView.setText(getString(R.string.update_status_check_failed, msg));
        notesScroll.setVisibility(View.GONE);
        hintView.setVisibility(View.GONE);

        primaryBtn.setText(R.string.update_btn_retry);
        primaryBtn.setVisibility(View.VISIBLE);
        primaryBtn.setOnClickListener(v -> startCheck());

        secondaryBtn.setText(R.string.update_btn_open_releases);
        secondaryBtn.setVisibility(View.VISIBLE);
        secondaryBtn.setOnClickListener(v -> openBrowser(UpdateChecker.WEB_RELEASES_URL));
    }

    private void startDownload() {
        UpdateChecker.ReleaseInfo info = latestInfo;
        if (info == null || info.apkUrl == null) return;

        cancelActiveWorker();
        final int gen = generation.incrementAndGet();
        final AtomicBoolean cancelFlag = new AtomicBoolean();
        activeCancel = cancelFlag;
        verifiedApkReady = false;

        File dest = UpdateApkProvider.apkFile(this);
        statusView.setText(getString(R.string.update_status_downloading, info.version));
        progressBar.setIndeterminate(true);
        progressBar.setProgress(0);
        progressBar.setVisibility(View.VISIBLE);
        progressText.setText(R.string.update_progress_preparing);
        progressText.setVisibility(View.VISIBLE);

        primaryBtn.setText(R.string.update_btn_cancel);
        primaryBtn.setVisibility(View.VISIBLE);
        primaryBtn.setOnClickListener(v -> {
            cancelFlag.set(true);
            cancelActiveWorker();
            onCheckResult(info);
        });

        Thread worker = new Thread(() -> {
            try {
                String actualSha256 = UpdateChecker.downloadApk(
                        info.apkUrl,
                        dest,
                        (done, total) -> main.post(() -> {
                            if (gen != generation.get() || isFinishing() || isDestroyed()) return;
                            if (total > 0) {
                                int pct = (int) Math.min(1000L, (done * 1000L) / total);
                                progressBar.setIndeterminate(false);
                                progressBar.setProgress(pct);
                                progressText.setText(getString(R.string.update_progress_ratio,
                                        UpdateChecker.formatBytes(done),
                                        UpdateChecker.formatBytes(total),
                                        pct / 10));
                            } else {
                                progressBar.setIndeterminate(true);
                                progressText.setText(getString(R.string.update_progress_bytes,
                                        UpdateChecker.formatBytes(done)));
                            }
                        }),
                        cancelFlag::get);

                if (info.apkSha256 != null && !info.apkSha256.equalsIgnoreCase(actualSha256)) {
                    dest.delete();
                    throw new IOException("安装包 SHA-256 校验失败，已删除");
                }
                verifyDownloadedApk(dest);

                main.post(() -> {
                    if (gen != generation.get() || isFinishing() || isDestroyed()) return;
                    verifiedApkReady = true;
                    progressBar.setVisibility(View.GONE);
                    progressText.setVisibility(View.GONE);
                    statusView.setText(R.string.update_status_verified);
                    primaryBtn.setText(R.string.update_btn_install_now);
                    primaryBtn.setOnClickListener(v -> launchInstaller());
                    launchInstaller();
                });
            } catch (Exception e) {
                dest.delete();
                if (cancelFlag.get()) return;
                String msg = e.getMessage() != null ? e.getMessage() : e.getClass().getSimpleName();
                main.post(() -> {
                    if (gen != generation.get() || isFinishing() || isDestroyed()) return;
                    progressBar.setVisibility(View.GONE);
                    progressText.setVisibility(View.GONE);
                    statusView.setText(getString(R.string.update_status_download_failed, msg));
                    primaryBtn.setText(R.string.update_btn_retry_download);
                    primaryBtn.setOnClickListener(v -> startDownload());
                });
            }
        }, "nsg-netid-download");
        worker.setDaemon(true);
        activeWorker = worker;
        worker.start();
    }

    private void verifyDownloadedApk(File file) throws IOException {
        if (!file.isFile()) throw new IOException("安装包文件不存在");
        PackageManager pm = getPackageManager();
        PackageInfo archive = getArchiveInfo(pm, file.getAbsolutePath());
        if (archive == null) throw new IOException("无法解析下载的安装包");
        PackageInfo installed;
        try {
            installed = getInstalledInfo(pm);
        } catch (PackageManager.NameNotFoundException e) {
            throw new IOException("无法读取当前安装信息", e);
        }
        Set<String> installedSigners = signerHashes(installed);
        Set<String> archiveSigners = signerHashes(archive);
        UpgradeRejectReason reason = UpdateChecker.verifyUpgradeMeta(
                getPackageName(), archive.packageName,
                versionCodeOf(installed), versionCodeOf(archive),
                installedSigners, archiveSigners);
        if (reason != UpgradeRejectReason.OK) {
            file.delete();
            switch (reason) {
                case PACKAGE_MISMATCH:
                    throw new IOException("安装包包名不匹配，已删除");
                case VERSION_NOT_HIGHER:
                    throw new IOException("安装包版本号未高于当前版本，已删除");
                case SIGNATURE_MISSING:
                case SIGNATURE_MISMATCH:
                default:
                    throw new IOException("安装包签名与当前版本不一致，已删除");
            }
        }
    }

    @SuppressWarnings("deprecation")
    private PackageInfo getArchiveInfo(PackageManager pm, String path) {
        if (Build.VERSION.SDK_INT >= 33) {
            return pm.getPackageArchiveInfo(path,
                    PackageManager.PackageInfoFlags.of(PackageManager.GET_SIGNING_CERTIFICATES));
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            return pm.getPackageArchiveInfo(path, PackageManager.GET_SIGNING_CERTIFICATES);
        }
        return pm.getPackageArchiveInfo(path, PackageManager.GET_SIGNATURES);
    }

    @SuppressWarnings("deprecation")
    private PackageInfo getInstalledInfo(PackageManager pm) throws PackageManager.NameNotFoundException {
        String pkg = getPackageName();
        if (Build.VERSION.SDK_INT >= 33) {
            return pm.getPackageInfo(pkg,
                    PackageManager.PackageInfoFlags.of(PackageManager.GET_SIGNING_CERTIFICATES));
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            return pm.getPackageInfo(pkg, PackageManager.GET_SIGNING_CERTIFICATES);
        }
        return pm.getPackageInfo(pkg, PackageManager.GET_SIGNATURES);
    }

    @SuppressWarnings("deprecation")
    private static long versionCodeOf(PackageInfo info) {
        return Build.VERSION.SDK_INT >= Build.VERSION_CODES.P ? info.getLongVersionCode() : info.versionCode;
    }

    @SuppressWarnings("deprecation")
    private static Set<String> signerHashes(PackageInfo info) throws IOException {
        Set<String> hashes = new HashSet<>();
        Signature[] sigs = null;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            SigningInfo si = info.signingInfo;
            if (si != null) {
                sigs = si.hasMultipleSigners() ? si.getApkContentsSigners() : si.getSigningCertificateHistory();
            }
        } else {
            sigs = info.signatures;
        }
        if (sigs == null) return hashes;
        MessageDigest sha256;
        try {
            sha256 = MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException e) {
            throw new IOException(e);
        }
        for (Signature sig : sigs) {
            if (sig != null) {
                hashes.add(UpdateChecker.hex(sha256.digest(sig.toByteArray())));
            }
        }
        return hashes;
    }

    private void launchInstaller() {
        File file = UpdateApkProvider.apkFile(this);
        if (!file.isFile()) {
            statusView.setText(R.string.update_status_cache_expired);
            primaryBtn.setText(R.string.update_btn_retry_download);
            primaryBtn.setOnClickListener(v -> startDownload());
            return;
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && !getPackageManager().canRequestPackageInstalls()) {
            waitingInstallPermission = true;
            statusView.setText(R.string.update_status_need_unknown_sources);
            Intent perm = new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                    Uri.parse("package:" + getPackageName()));
            try {
                startActivity(perm);
            } catch (ActivityNotFoundException | SecurityException e) {
                waitingInstallPermission = false;
                statusView.setText(R.string.update_status_open_settings_failed);
            }
            return;
        }
        Intent install = new Intent(Intent.ACTION_VIEW);
        install.setDataAndType(UpdateApkProvider.CONTENT_URI, "application/vnd.android.package-archive");
        install.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_ACTIVITY_NEW_TASK);
        try {
            startActivity(install);
        } catch (ActivityNotFoundException | SecurityException e) {
            String msg = e.getMessage() != null ? e.getMessage() : e.getClass().getSimpleName();
            statusView.setText(getString(R.string.update_status_installer_failed, msg));
        }
    }

    private void openBrowser(String url) {
        if (!UpdateChecker.isAllowedPageUrl(url)) return;
        try {
            startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(url)));
        } catch (ActivityNotFoundException e) {
            statusView.setText(getString(R.string.update_status_no_browser, url));
        }
    }

    private void cancelActiveWorker() {
        generation.incrementAndGet();
        AtomicBoolean cancel = activeCancel;
        if (cancel != null) cancel.set(true);
        Thread t = activeWorker;
        if (t != null) t.interrupt();
        activeWorker = null;
        activeCancel = null;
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
