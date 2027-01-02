package com.nsgmod.networkid;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InterruptedIOException;
import java.net.HttpURLConnection;
import java.net.URI;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Pure-Java GitHub Releases checker and APK downloader for NSG Network ID. */
final class UpdateChecker {
    static final String REPO = "kevin666633/NSG-Network-ID";
    static final String API_LATEST_URL = "https://api.github.com/repos/" + REPO + "/releases/latest";
    static final String WEB_LATEST_URL = "https://github.com/" + REPO + "/releases/latest";
    static final String WEB_RELEASES_URL = "https://github.com/" + REPO + "/releases";
    static final String MODULE_PACKAGE = "com.nsgmod.networkid";
    static final String UPDATE_ACTIVITY = "com.nsgmod.networkid.UpdateActivity";
    static final String EXPORT_ACTIVITY = "com.nsgmod.networkid.SampleExportActivity";
    static final long CHECK_INTERVAL_MS = 24L * 60L * 60L * 1000L;

    private static final int CONNECT_TIMEOUT_MS = 8_000;
    private static final int READ_TIMEOUT_MS = 10_000;
    private static final int DOWNLOAD_READ_TIMEOUT_MS = 20_000;
    private static final long MAX_API_BYTES = 512L * 1024L;
    private static final long MAX_APK_BYTES = 20L * 1024L * 1024L;
    private static final int MAX_REDIRECTS = 5;
    private static final String GH_USER_CONTENT_SUFFIX = ".githubusercontent.com";
    private static final Pattern P_REDIRECT_TAG = Pattern.compile(
            "^/kevin666633/NSG-Network-ID/releases/tag/([^/?#]+)$",
            Pattern.CASE_INSENSITIVE);

    interface ProgressListener {
        void onProgress(long downloadedBytes, long totalBytes);
    }

    interface CancelCheck {
        boolean isCancelled();
    }

    static final class ReleaseInfo {
        final String version;
        final String tagName;
        final String title;
        final String notes;
        final String htmlUrl;
        final String apkName;
        final String apkUrl;
        final long apkSize;
        final String apkSha256;

        ReleaseInfo(String version, String tagName, String title, String notes, String htmlUrl,
                    String apkName, String apkUrl, long apkSize, String apkSha256) {
            this.version = version;
            this.tagName = tagName;
            this.title = title;
            this.notes = notes;
            this.htmlUrl = htmlUrl;
            this.apkName = apkName;
            this.apkUrl = apkUrl;
            this.apkSize = apkSize;
            this.apkSha256 = apkSha256;
        }
    }

    private UpdateChecker() {}

    static String normalizeVersion(String raw) {
        if (raw == null) return "";
        String s = raw.trim();
        if (s.length() >= 2 && (s.charAt(0) == 'v' || s.charAt(0) == 'V') && isAsciiDigit(s.charAt(1))) {
            s = s.substring(1);
        }
        return s;
    }

    static int compareVersions(String a, String b) {
        String na = normalizeVersion(a);
        String nb = normalizeVersion(b);
        String coreA = stripBuildAndPre(na);
        String coreB = stripBuildAndPre(nb);
        String[] pa = coreA.isEmpty() ? new String[0] : coreA.split("\\.");
        String[] pb = coreB.isEmpty() ? new String[0] : coreB.split("\\.");
        int len = Math.max(pa.length, pb.length);
        for (int i = 0; i < len; i++) {
            long va = i < pa.length ? parsePart(pa[i]) : 0L;
            long vb = i < pb.length ? parsePart(pb[i]) : 0L;
            int cmp = Long.compare(va, vb);
            if (cmp != 0) return cmp;
        }
        String preA = extractPre(na);
        String preB = extractPre(nb);
        if (preA == null && preB == null) return 0;
        if (preA == null) return 1;
        if (preB == null) return -1;
        return preA.compareTo(preB);
    }

    static boolean isNewer(String candidate, String current) {
        String norm = normalizeVersion(candidate);
        if (norm.isEmpty() || !isAsciiDigit(norm.charAt(0))) return false;
        return compareVersions(norm, current) > 0;
    }

    static boolean shouldAutoCheck(long lastCheckMs, long nowMs) {
        return lastCheckMs <= 0L || nowMs < lastCheckMs || (nowMs - lastCheckMs) >= CHECK_INTERVAL_MS;
    }

    static boolean isAllowedPageUrl(String rawUrl) {
        String host = validatedHttpsHost(rawUrl);
        return "github.com".equals(host);
    }

    static boolean isAllowedApkUrl(String rawUrl) {
        String host = validatedHttpsHost(rawUrl);
        if (host == null) return false;
        if ("github.com".equals(host)) return true;
        return host.endsWith(GH_USER_CONTENT_SUFFIX) && host.length() > GH_USER_CONTENT_SUFFIX.length();
    }

    static boolean isAllowedApiUrl(String rawUrl) {
        String host = validatedHttpsHost(rawUrl);
        return "api.github.com".equals(host) || "github.com".equals(host);
    }

    static String parseSha256Digest(String digest) {
        if (digest == null) return null;
        String s = digest.trim();
        if (s.length() != 71) return null;
        if (!s.regionMatches(true, 0, "sha256:", 0, 7)) return null;
        String hex = s.substring(7).toLowerCase(Locale.ROOT);
        for (int i = 0; i < hex.length(); i++) {
            char c = hex.charAt(i);
            boolean isHex = (c >= '0' && c <= '9') || (c >= 'a' && c <= 'f');
            if (!isHex) return null;
        }
        return hex;
    }

    static ReleaseInfo parseLatestReleaseJson(String json) {
        if (json == null || json.isEmpty()) return null;
        Object parsed = new JsonParser(json).parse();
        if (!(parsed instanceof Map)) return null;
        Map<?, ?> root = (Map<?, ?>) parsed;
        if (Boolean.TRUE.equals(root.get("draft")) || Boolean.TRUE.equals(root.get("prerelease"))) {
            return null;
        }
        String tag = strVal(root.get("tag_name"));
        String version = normalizeVersion(tag);
        if (version.isEmpty() || !isAsciiDigit(version.charAt(0))) return null;

        String title = strVal(root.get("name"));
        if (title == null || title.isEmpty()) title = tag;
        String notes = strVal(root.get("body"));
        if (notes == null) notes = "";

        String htmlUrl = strVal(root.get("html_url"));
        if (!isAllowedPageUrl(htmlUrl)) {
            htmlUrl = "https://github.com/" + REPO + "/releases/tag/" + tag;
        }

        String bestName = null;
        String bestUrl = null;
        long bestSize = -1L;
        String bestSha = null;
        int bestPriority = 0;

        Object assetsObj = root.get("assets");
        if (assetsObj instanceof List) {
            for (Object item : (List<?>) assetsObj) {
                if (!(item instanceof Map)) continue;
                Map<?, ?> asset = (Map<?, ?>) item;
                String name = strVal(asset.get("name"));
                String dlUrl = strVal(asset.get("browser_download_url"));
                if (name == null || !name.toLowerCase(Locale.ROOT).endsWith(".apk")) continue;
                if (!isAllowedApkUrl(dlUrl)) continue;

                int priority = 1;
                if (name.contains(version)) priority = 3;
                else if (name.toLowerCase(Locale.ROOT).startsWith("nsg-network-id-")) priority = 2;

                if (priority > bestPriority) {
                    bestPriority = priority;
                    bestName = name;
                    bestUrl = dlUrl;
                    bestSize = longVal(asset.get("size"), -1L);
                    bestSha = parseSha256Digest(strVal(asset.get("digest")));
                }
            }
        }
        return new ReleaseInfo(version, tag, title, notes, htmlUrl, bestName, bestUrl, bestSize, bestSha);
    }

    static ReleaseInfo parseRedirectLocation(String location) {
        if (!isAllowedPageUrl(location)) return null;
        URI uri;
        try {
            uri = URI.create(location.trim());
        } catch (IllegalArgumentException e) {
            return null;
        }
        String path = uri.getPath();
        if (path == null) return null;
        Matcher m = P_REDIRECT_TAG.matcher(path);
        if (!m.matches()) return null;
        String tag = m.group(1);
        if (tag.indexOf('-') >= 0) return null;
        String version = normalizeVersion(tag);
        if (version.isEmpty() || !isAsciiDigit(version.charAt(0))) return null;

        String apkName = "NSG-Network-ID-" + version + ".apk";
        String apkUrl = "https://github.com/" + REPO + "/releases/download/" + tag + "/" + apkName;
        String htmlUrl = "https://github.com/" + REPO + "/releases/tag/" + tag;
        return new ReleaseInfo(version, tag, tag, "", htmlUrl, apkName, apkUrl, -1L, null);
    }

    static String formatBytes(long bytes) {
        if (bytes < 0L) return "未知大小";
        if (bytes < 1024L) return bytes + " B";
        if (bytes < 1024L * 1024L) return String.format(Locale.US, "%.1f KB", bytes / 1024.0);
        return String.format(Locale.US, "%.2f MB", bytes / (1024.0 * 1024.0));
    }

    static String hex(byte[] bytes) {
        if (bytes == null) return "";
        char[] hexDigits = "0123456789abcdef".toCharArray();
        char[] out = new char[bytes.length * 2];
        for (int i = 0; i < bytes.length; i++) {
            int v = bytes[i] & 0xFF;
            out[i * 2] = hexDigits[v >>> 4];
            out[i * 2 + 1] = hexDigits[v & 0x0F];
        }
        return new String(out);
    }

    static String sanitizeUserAgent(String v) {
        if (v == null || v.isEmpty()) return "0";
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < v.length(); i++) {
            char c = v.charAt(i);
            if ((c >= 'A' && c <= 'Z') || (c >= 'a' && c <= 'z')
                    || (c >= '0' && c <= '9') || c == '.' || c == '_' || c == '-') {
                sb.append(c);
            }
        }
        return sb.length() > 0 ? sb.toString() : "0";
    }

    static ReleaseInfo fetchLatest(String currentVersion) throws IOException {
        String ua = "NSG-Network-ID/" + sanitizeUserAgent(currentVersion);
        String url = API_LATEST_URL;
        for (int redirects = 0; redirects <= MAX_REDIRECTS; redirects++) {
            if (!isAllowedApiUrl(url)) {
                throw new IOException("不允许的更新地址");
            }
            HttpURLConnection conn = openGet(url, ua, READ_TIMEOUT_MS, true);
            try {
                int code = conn.getResponseCode();
                if (isRedirect(code)) {
                    String loc = conn.getHeaderField("Location");
                    if (loc == null) throw new IOException("重定向缺少地址");
                    url = URI.create(url).resolve(loc.trim()).toString();
                    continue;
                }
                if (code == HttpURLConnection.HTTP_OK) {
                    String body = readUtf8Limited(conn.getInputStream(), MAX_API_BYTES);
                    return parseLatestReleaseJson(body);
                }
                if (code == HttpURLConnection.HTTP_FORBIDDEN || code == 429) {
                    return fetchLatestViaRedirect(ua);
                }
                if (code == HttpURLConnection.HTTP_NOT_FOUND) {
                    throw new IOException("仓库暂无已发布的正式版本");
                }
                throw new IOException("GitHub 返回 HTTP " + code);
            } finally {
                conn.disconnect();
            }
        }
        throw new IOException("重定向次数过多");
    }

    private static ReleaseInfo fetchLatestViaRedirect(String ua) throws IOException {
        if (!isAllowedPageUrl(WEB_LATEST_URL)) throw new IOException("不允许的更新地址");
        HttpURLConnection conn = openGet(WEB_LATEST_URL, ua, READ_TIMEOUT_MS, false);
        try {
            int code = conn.getResponseCode();
            if (isRedirect(code)) {
                String loc = conn.getHeaderField("Location");
                if (loc == null) return null;
                String resolved = URI.create(WEB_LATEST_URL).resolve(loc.trim()).toString();
                return parseRedirectLocation(resolved);
            }
            if (code == HttpURLConnection.HTTP_NOT_FOUND) {
                throw new IOException("仓库暂无已发布的正式版本");
            }
            throw new IOException("GitHub 返回 HTTP " + code);
        } finally {
            conn.disconnect();
        }
    }

    static String downloadApk(String url, File destFile, ProgressListener progress,
                              CancelCheck cancelled) throws IOException {
        if (url == null || destFile == null) throw new IOException("无效的下载参数");
        String currentUrl = url;
        for (int redirects = 0; redirects <= MAX_REDIRECTS; redirects++) {
            if (!isAllowedApkUrl(currentUrl)) {
                throw new IOException("不允许的下载地址");
            }
            HttpURLConnection conn = openGet(currentUrl, "NSG-Network-ID/updater", DOWNLOAD_READ_TIMEOUT_MS, false);
            try {
                int code = conn.getResponseCode();
                if (isRedirect(code)) {
                    String loc = conn.getHeaderField("Location");
                    if (loc == null) throw new IOException("下载重定向缺少地址");
                    currentUrl = URI.create(currentUrl).resolve(loc.trim()).toString();
                    continue;
                }
                if (code != HttpURLConnection.HTTP_OK) {
                    throw new IOException("下载失败 (HTTP " + code + ")");
                }
                long contentLength = parseContentLength(conn.getHeaderField("Content-Length"));
                if (contentLength > MAX_APK_BYTES) {
                    throw new IOException("安装包体积超过限制");
                }
                return streamToFileWithSha256(conn.getInputStream(), contentLength, destFile, progress, cancelled);
            } finally {
                conn.disconnect();
            }
        }
        throw new IOException("下载重定向次数过多");
    }

    private static long parseContentLength(String raw) {
        if (raw == null) return -1L;
        try {
            long val = Long.parseLong(raw.trim());
            return val >= 0L ? val : -1L;
        } catch (NumberFormatException e) {
            return -1L;
        }
    }

    private static String streamToFileWithSha256(InputStream in, long totalBytes, File destFile,
                                                 ProgressListener progress, CancelCheck cancelled) throws IOException {
        File parent = destFile.getParentFile();
        if (parent != null && !parent.exists() && !parent.mkdirs()) {
            throw new IOException("无法创建缓存目录");
        }
        File partFile = new File(parent, destFile.getName() + ".part");
        if (partFile.exists() && !partFile.delete()) {
            throw new IOException("无法清理旧的临时文件");
        }

        MessageDigest sha256;
        try {
            sha256 = MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException e) {
            throw new IOException("缺少 SHA-256 算法", e);
        }

        long totalRead = 0L;
        long lastNotify = 0L;
        byte[] buf = new byte[8192];
        try (InputStream input = in; FileOutputStream out = new FileOutputStream(partFile)) {
            int n;
            while ((n = input.read(buf)) >= 0) {
                if (cancelled != null && cancelled.isCancelled()) {
                    throw new InterruptedIOException("已取消");
                }
                if (n == 0) continue;
                totalRead += n;
                if (totalRead > MAX_APK_BYTES) {
                    throw new IOException("安装包体积超过限制");
                }
                sha256.update(buf, 0, n);
                out.write(buf, 0, n);
                long now = System.currentTimeMillis();
                if (progress != null && now - lastNotify >= 100L) {
                    lastNotify = now;
                    progress.onProgress(totalRead, totalBytes);
                }
            }
            out.getFD().sync();
        } catch (IOException e) {
            partFile.delete();
            throw e;
        }

        if (progress != null) {
            progress.onProgress(totalRead, totalBytes > 0 ? totalBytes : totalRead);
        }
        if (destFile.exists() && !destFile.delete()) {
            partFile.delete();
            throw new IOException("无法替换旧安装包");
        }
        if (!partFile.renameTo(destFile)) {
            partFile.delete();
            throw new IOException("无法保存安装包");
        }
        return hex(sha256.digest());
    }

    private static HttpURLConnection openGet(String rawUrl, String ua, int readTimeoutMs, boolean jsonAccept)
            throws IOException {
        HttpURLConnection conn = (HttpURLConnection) new URL(rawUrl).openConnection();
        conn.setInstanceFollowRedirects(false);
        conn.setRequestMethod("GET");
        conn.setConnectTimeout(CONNECT_TIMEOUT_MS);
        conn.setReadTimeout(readTimeoutMs);
        conn.setRequestProperty("User-Agent", ua);
        if (jsonAccept) {
            conn.setRequestProperty("Accept", "application/vnd.github+json");
            conn.setRequestProperty("X-GitHub-Api-Version", "2022-11-28");
        }
        return conn;
    }

    private static boolean isRedirect(int code) {
        return code == HttpURLConnection.HTTP_MOVED_PERM
                || code == HttpURLConnection.HTTP_MOVED_TEMP
                || code == HttpURLConnection.HTTP_SEE_OTHER
                || code == 307 || code == 308;
    }

    private static String readUtf8Limited(InputStream in, long maxBytes) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buf = new byte[4096];
        long total = 0L;
        try (InputStream input = in) {
            int n;
            while ((n = input.read(buf)) >= 0) {
                total += n;
                if (total > maxBytes) throw new IOException("响应体过大");
                out.write(buf, 0, n);
            }
        }
        return out.toString(StandardCharsets.UTF_8.name());
    }

    static Object parseJsonForInternal(String json) {
        if (json == null || json.isEmpty()) return null;
        return new JsonParser(json).parse();
    }

    enum UpgradeRejectReason {
        OK,
        PACKAGE_MISMATCH,
        VERSION_NOT_HIGHER,
        SIGNATURE_MISSING,
        SIGNATURE_MISMATCH
    }

    static UpgradeRejectReason verifyUpgradeMeta(String expectedPkg, String archivePkg,
                                                   long installedVersionCode, long archiveVersionCode,
                                                   java.util.Set<String> installedSigners,
                                                   java.util.Set<String> archiveSigners) {
        if (expectedPkg == null || !expectedPkg.equals(archivePkg)) {
            return UpgradeRejectReason.PACKAGE_MISMATCH;
        }
        if (archiveVersionCode <= installedVersionCode) {
            return UpgradeRejectReason.VERSION_NOT_HIGHER;
        }
        if (installedSigners == null || installedSigners.isEmpty() || archiveSigners == null || archiveSigners.isEmpty()) {
            return UpgradeRejectReason.SIGNATURE_MISSING;
        }
        if (!installedSigners.equals(archiveSigners)) {
            return UpgradeRejectReason.SIGNATURE_MISMATCH;
        }
        return UpgradeRejectReason.OK;
    }

    private static String validatedHttpsHost(String rawUrl) {
        if (rawUrl == null) return null;
        String s = rawUrl.trim();
        if (s.isEmpty()) return null;
        URI uri;
        try {
            uri = URI.create(s);
        } catch (IllegalArgumentException e) {
            return null;
        }
        if (!"https".equalsIgnoreCase(uri.getScheme())) return null;
        if (uri.getRawUserInfo() != null) return null;
        int port = uri.getPort();
        if (port != -1 && port != 443) return null;
        String host = uri.getHost();
        return host == null ? null : host.toLowerCase(Locale.ROOT);
    }

    private static boolean isAsciiDigit(char c) {
        return c >= '0' && c <= '9';
    }

    private static String stripBuildAndPre(String v) {
        int dash = v.indexOf('-');
        int plus = v.indexOf('+');
        int cut = -1;
        if (dash >= 0 && plus >= 0) cut = Math.min(dash, plus);
        else if (dash >= 0) cut = dash;
        else if (plus >= 0) cut = plus;
        return cut >= 0 ? v.substring(0, cut) : v;
    }

    private static String extractPre(String v) {
        int dash = v.indexOf('-');
        if (dash < 0) return null;
        int plus = v.indexOf('+', dash + 1);
        String pre = plus >= 0 ? v.substring(dash + 1, plus) : v.substring(dash + 1);
        return pre.isEmpty() ? null : pre;
    }

    private static long parsePart(String part) {
        if (part == null || part.isEmpty()) return 0L;
        int end = 0;
        while (end < part.length() && isAsciiDigit(part.charAt(end))) end++;
        if (end == 0) return 0L;
        try {
            return Long.parseLong(part.substring(0, end));
        } catch (NumberFormatException e) {
            return Long.MAX_VALUE;
        }
    }

    private static String strVal(Object o) {
        return o instanceof String ? (String) o : null;
    }

    private static long longVal(Object o, long fallback) {
        return o instanceof Number ? ((Number) o).longValue() : fallback;
    }

    /** Minimal recursive-descent JSON parser with no external dependencies. */
    private static final class JsonParser {
        private static final int MAX_DEPTH = 32;
        private final String s;
        private int pos;

        JsonParser(String s) {
            this.s = s;
        }

        Object parse() {
            try {
                Object val = readValue(0);
                skipWs();
                return pos == s.length() ? val : null;
            } catch (RuntimeException e) {
                return null;
            }
        }

        private Object readValue(int depth) {
            if (depth > MAX_DEPTH) throw new IllegalStateException();
            skipWs();
            if (pos >= s.length()) throw new IllegalStateException();
            char c = s.charAt(pos);
            if (c == '{') return readObject(depth + 1);
            if (c == '[') return readArray(depth + 1);
            if (c == '"') return readString();
            if (c == 't') { expect("true"); return Boolean.TRUE; }
            if (c == 'f') { expect("false"); return Boolean.FALSE; }
            if (c == 'n') { expect("null"); return null; }
            if (c == '-' || isAsciiDigit(c)) return readNumber();
            throw new IllegalStateException();
        }

        private Map<String, Object> readObject(int depth) {
            pos++;
            Map<String, Object> map = new LinkedHashMap<>();
            skipWs();
            if (peek('}')) { pos++; return map; }
            while (true) {
                skipWs();
                if (!peek('"')) throw new IllegalStateException();
                String key = readString();
                skipWs();
                if (!peek(':')) throw new IllegalStateException();
                pos++;
                map.put(key, readValue(depth));
                skipWs();
                if (peek('}')) { pos++; return map; }
                if (!peek(',')) throw new IllegalStateException();
                pos++;
            }
        }

        private List<Object> readArray(int depth) {
            pos++;
            List<Object> list = new ArrayList<>();
            skipWs();
            if (peek(']')) { pos++; return list; }
            while (true) {
                list.add(readValue(depth));
                skipWs();
                if (peek(']')) { pos++; return list; }
                if (!peek(',')) throw new IllegalStateException();
                pos++;
            }
        }

        private String readString() {
            pos++;
            StringBuilder sb = new StringBuilder();
            while (pos < s.length()) {
                char c = s.charAt(pos++);
                if (c == '"') return sb.toString();
                if (c < 0x20) throw new IllegalStateException();
                if (c == '\\') {
                    if (pos >= s.length()) throw new IllegalStateException();
                    char esc = s.charAt(pos++);
                    switch (esc) {
                        case '"': case '\\': case '/': sb.append(esc); break;
                        case 'b': sb.append('\b'); break;
                        case 'f': sb.append('\f'); break;
                        case 'n': sb.append('\n'); break;
                        case 'r': sb.append('\r'); break;
                        case 't': sb.append('\t'); break;
                        case 'u':
                            if (pos + 4 > s.length()) throw new IllegalStateException();
                            sb.append((char) Integer.parseInt(s.substring(pos, pos + 4), 16));
                            pos += 4;
                            break;
                        default:
                            throw new IllegalStateException();
                    }
                } else {
                    sb.append(c);
                }
            }
            throw new IllegalStateException();
        }

        private Number readNumber() {
            int start = pos;
            if (peek('-')) pos++;
            if (pos >= s.length() || !isAsciiDigit(s.charAt(pos))) throw new IllegalStateException();
            while (pos < s.length() && isAsciiDigit(s.charAt(pos))) pos++;
            boolean isFloat = false;
            if (pos < s.length() && s.charAt(pos) == '.') {
                isFloat = true;
                pos++;
                if (pos >= s.length() || !isAsciiDigit(s.charAt(pos))) throw new IllegalStateException();
                while (pos < s.length() && isAsciiDigit(s.charAt(pos))) pos++;
            }
            if (pos < s.length() && (s.charAt(pos) == 'e' || s.charAt(pos) == 'E')) {
                isFloat = true;
                pos++;
                if (pos < s.length() && (s.charAt(pos) == '+' || s.charAt(pos) == '-')) pos++;
                if (pos >= s.length() || !isAsciiDigit(s.charAt(pos))) throw new IllegalStateException();
                while (pos < s.length() && isAsciiDigit(s.charAt(pos))) pos++;
            }
            String num = s.substring(start, pos);
            return isFloat ? Double.valueOf(num) : Long.valueOf(num);
        }

        private void expect(String lit) {
            if (!s.startsWith(lit, pos)) throw new IllegalStateException();
            pos += lit.length();
        }

        private void skipWs() {
            while (pos < s.length()) {
                char c = s.charAt(pos);
                if (c == ' ' || c == '\t' || c == '\n' || c == '\r') pos++;
                else break;
            }
        }

        private boolean peek(char c) {
            return pos < s.length() && s.charAt(pos) == c;
        }
    }
}
