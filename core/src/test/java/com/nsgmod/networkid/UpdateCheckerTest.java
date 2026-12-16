package com.nsgmod.networkid;

import org.junit.Test;

import static org.junit.Assert.*;

public class UpdateCheckerTest {

    @Test
    public void testVersionNormalizationAndComparison() {
        assertEquals("1.2.0", UpdateChecker.normalizeVersion(" v1.2.0 "));
        assertEquals("1.2.0", UpdateChecker.normalizeVersion("V1.2.0"));
        assertEquals("", UpdateChecker.normalizeVersion(null));

        assertTrue(UpdateChecker.isNewer("v1.2.0", "1.1.9"));
        assertTrue(UpdateChecker.isNewer("1.10.0", "1.2.0"));
        assertFalse(UpdateChecker.isNewer("1.2", "1.2.0"));
        assertFalse(UpdateChecker.isNewer("1.2.0", "1.2.0"));
        assertFalse(UpdateChecker.isNewer("1.1.9", "1.2.0"));
        assertFalse(UpdateChecker.isNewer(null, "1.1.9"));
        assertFalse(UpdateChecker.isNewer("invalid", "1.1.9"));

        assertTrue(UpdateChecker.compareVersions("1.2.0", "1.2.0-beta.1") > 0);
        assertTrue(UpdateChecker.compareVersions("1.2.0-beta.2", "1.2.0-beta.1") > 0);
        assertEquals(0, UpdateChecker.compareVersions("v1.2", "1.2.0"));
    }

    @Test
    public void testAutoCheckInterval() {
        long t0 = 1_700_000_000_000L;
        assertTrue(UpdateChecker.shouldAutoCheck(0L, t0));
        assertFalse(UpdateChecker.shouldAutoCheck(t0, t0 + UpdateChecker.CHECK_INTERVAL_MS - 1L));
        assertTrue(UpdateChecker.shouldAutoCheck(t0, t0 + UpdateChecker.CHECK_INTERVAL_MS));
        assertTrue(UpdateChecker.shouldAutoCheck(t0 + 1000L, t0));
    }

    @Test
    public void testAllowedUrls() {
        assertTrue(UpdateChecker.isAllowedPageUrl("https://github.com/kevin666633/NSG-Network-ID/releases"));
        assertFalse(UpdateChecker.isAllowedPageUrl("https://objects.githubusercontent.com/a.apk"));
        assertFalse(UpdateChecker.isAllowedPageUrl("http://github.com/kevin666633/NSG-Network-ID"));
        assertFalse(UpdateChecker.isAllowedPageUrl("https://github.com.evil.com/a"));
        assertFalse(UpdateChecker.isAllowedPageUrl("https://user@github.com/a"));
        assertFalse(UpdateChecker.isAllowedPageUrl("https://github.com:8443/a"));

        assertTrue(UpdateChecker.isAllowedApkUrl(
                "https://github.com/kevin666633/NSG-Network-ID/releases/download/v1.2.0/NSG-Network-ID-1.2.0.apk"));
        assertTrue(UpdateChecker.isAllowedApkUrl("https://objects.githubusercontent.com/github-production-release-asset/1.apk"));
        assertTrue(UpdateChecker.isAllowedApkUrl("https://release-assets.githubusercontent.com/1.apk"));
        assertFalse(UpdateChecker.isAllowedApkUrl("http://objects.githubusercontent.com/1.apk"));
        assertFalse(UpdateChecker.isAllowedApkUrl("https://notgithubusercontent.com/1.apk"));
        assertFalse(UpdateChecker.isAllowedApkUrl("https://.githubusercontent.com/1.apk"));
        assertFalse(UpdateChecker.isAllowedApkUrl("https://evil.com/1.apk"));
    }

    @Test
    public void testParseLatestReleaseJson() {
        String json = "{\n"
                + "  \"tag_name\": \"v1.2.0\",\n"
                + "  \"name\": \"NSG 网络识别 v1.2.0\",\n"
                + "  \"draft\": false,\n"
                + "  \"prerelease\": false,\n"
                + "  \"html_url\": \"https://github.com/kevin666633/NSG-Network-ID/releases/tag/v1.2.0\",\n"
                + "  \"body\": \"第一行\\n第二行 \\\"引号\\\" \\/ \\u4e2d\\u6587\",\n"
                + "  \"assets\": [\n"
                + "    {\n"
                + "      \"name\": \"source.zip\",\n"
                + "      \"size\": 100,\n"
                + "      \"browser_download_url\": \"https://github.com/kevin666633/NSG-Network-ID/releases/download/v1.2.0/source.zip\"\n"
                + "    },\n"
                + "    {\n"
                + "      \"name\": \"NSG-Network-ID-1.2.0.apk\",\n"
                + "      \"size\": 67890,\n"
                + "      \"digest\": \"sha256:E909B4BAB0CC76A38352A36A82DC4E8A0F5518649510A7FBA5B73286343D9578\",\n"
                + "      \"browser_download_url\": \"https://github.com/kevin666633/NSG-Network-ID/releases/download/v1.2.0/NSG-Network-ID-1.2.0.apk\"\n"
                + "    }\n"
                + "  ]\n"
                + "}";
        UpdateChecker.ReleaseInfo info = UpdateChecker.parseLatestReleaseJson(json);
        assertNotNull(info);
        assertEquals("1.2.0", info.version);
        assertEquals("v1.2.0", info.tagName);
        assertEquals("第一行\n第二行 \"引号\" / 中文", info.notes);
        assertEquals("NSG-Network-ID-1.2.0.apk", info.apkName);
        assertEquals(67890L, info.apkSize);
        assertEquals("e909b4bab0cc76a38352a36a82dc4e8a0f5518649510a7fba5b73286343d9578", info.apkSha256);

        // Draft / prerelease / malformed / untrusted URLs rejected
        assertNull(UpdateChecker.parseLatestReleaseJson("{\"tag_name\":\"v1.2.0\",\"draft\":true}"));
        assertNull(UpdateChecker.parseLatestReleaseJson("{\"tag_name\":\"v1.2.0\",\"prerelease\":true}"));
        assertNull(UpdateChecker.parseLatestReleaseJson("{not valid json"));

        String badAsset = "{\n"
                + "  \"tag_name\": \"v1.2.0\",\n"
                + "  \"html_url\": \"https://evil.com/phish\",\n"
                + "  \"assets\": [{\"name\":\"NSG-Network-ID-1.2.0.apk\",\"digest\":\"sha256:bad\",\"browser_download_url\":\"https://evil.com/x.apk\"}]\n"
                + "}";
        UpdateChecker.ReleaseInfo sanitized = UpdateChecker.parseLatestReleaseJson(badAsset);
        assertNotNull(sanitized);
        assertEquals("https://github.com/kevin666633/NSG-Network-ID/releases/tag/v1.2.0", sanitized.htmlUrl);
        assertNull(sanitized.apkUrl);
        assertNull(sanitized.apkSha256);
    }

    @Test
    public void testParseRedirectLocationAndFormatBytes() {
        UpdateChecker.ReleaseInfo info = UpdateChecker.parseRedirectLocation(
                "https://github.com/kevin666633/NSG-Network-ID/releases/tag/v1.2.0?foo=bar#top");
        assertNotNull(info);
        assertEquals("1.2.0", info.version);
        assertEquals("NSG-Network-ID-1.2.0.apk", info.apkName);
        assertEquals("https://github.com/kevin666633/NSG-Network-ID/releases/download/v1.2.0/NSG-Network-ID-1.2.0.apk",
                info.apkUrl);

        assertNull(UpdateChecker.parseRedirectLocation("https://github.com/other/NSG-Network-ID/releases/tag/v1.2.0"));
        assertNull(UpdateChecker.parseRedirectLocation("https://github.com/kevin666633/NSG-Network-ID/releases"));
        assertNull(UpdateChecker.parseRedirectLocation("https://github.com/kevin666633/NSG-Network-ID/releases/tag/v1.2.0-rc1"));

        assertEquals("512 B", UpdateChecker.formatBytes(512L));
        assertEquals("64.9 KB", UpdateChecker.formatBytes(66460L));
        assertEquals("1.50 MB", UpdateChecker.formatBytes(1572864L));
    }
}
