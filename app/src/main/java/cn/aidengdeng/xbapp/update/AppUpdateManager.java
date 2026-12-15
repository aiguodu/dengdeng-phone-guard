package cn.aidengdeng.xbapp.update;

import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.os.Build;
import android.provider.Settings;
import android.text.TextUtils;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedInputStream;
import java.io.BufferedReader;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicBoolean;

import cn.aidengdeng.xbapp.BuildConfig;
import cn.aidengdeng.xbapp.api.SessionManager;

/**
 * Checks GitHub Releases (with domestic DengDeng mirror acceleration/fallback) for newer APKs
 * matching the installed flavor (universal vs mi10), verifies SHA-256 when available,
 * and hands off installation to Android's system PackageInstaller.
 */
public class AppUpdateManager {
    public static final String GITHUB_LATEST_RELEASE_URL =
            "https://api.github.com/repos/aiguodu/dengdeng-phone-guard/releases/latest";
    public static final String UNIVERSAL_APK_NAME = "xbAPP-universal-android.apk";
    public static final String MI10_APK_NAME = "xbAPP-umi-hyperos1.0.apk";
    private static final String SHA256SUMS_NAME = "SHA256SUMS.txt";

    private static final int GITHUB_TIMEOUT_MS = 7000;
    private static final int MIRROR_TIMEOUT_MS = 6000;
    private static final int DOWNLOAD_CONNECT_TIMEOUT_MS = 12000;
    private static final int DOWNLOAD_READ_TIMEOUT_MS = 25000;
    private static final int MAX_REDIRECTS = 6;
    private static final long MIN_VALID_APK_BYTES = 100L * 1024L;
    private static final long MAX_VALID_APK_BYTES = 80L * 1024L * 1024L;

    public static class ReleaseInfo {
        public final String version;
        public final String tagName;
        public final String assetFileName;
        public final String editionLabel;
        public final String primaryDownloadUrl;
        public final String fallbackDownloadUrl;
        public final String expectedSha256;
        public final long fileSizeBytes;
        public final String releaseNotes;
        public final String sourceLabel;

        public ReleaseInfo(String version, String tagName, String assetFileName, String editionLabel,
                           String primaryDownloadUrl, String fallbackDownloadUrl, String expectedSha256,
                           long fileSizeBytes, String releaseNotes, String sourceLabel) {
            this.version = version;
            this.tagName = tagName;
            this.assetFileName = assetFileName;
            this.editionLabel = editionLabel;
            this.primaryDownloadUrl = primaryDownloadUrl;
            this.fallbackDownloadUrl = fallbackDownloadUrl;
            this.expectedSha256 = expectedSha256;
            this.fileSizeBytes = fileSizeBytes;
            this.releaseNotes = releaseNotes;
            this.sourceLabel = sourceLabel;
        }
    }

    public static class CheckResult {
        public final boolean success;
        public final boolean hasUpdate;
        public final ReleaseInfo release;
        public final String currentVersion;
        public final String message;

        public CheckResult(boolean success, boolean hasUpdate, ReleaseInfo release,
                           String currentVersion, String message) {
            this.success = success;
            this.hasUpdate = hasUpdate;
            this.release = release;
            this.currentVersion = currentVersion;
            this.message = message;
        }
    }

    public interface DownloadProgressListener {
        void onProgress(long downloadedBytes, long totalBytes, int percent, String stageText);
    }

    public static class DownloadResult {
        public final boolean success;
        public final boolean cancelled;
        public final File apkFile;
        public final String message;

        public DownloadResult(boolean success, boolean cancelled, File apkFile, String message) {
            this.success = success;
            this.cancelled = cancelled;
            this.apkFile = apkFile;
            this.message = message;
        }
    }

    public static String getTargetApkFileName() {
        return BuildConfig.IS_UNIVERSAL_EDITION ? UNIVERSAL_APK_NAME : MI10_APK_NAME;
    }

    public static String getTargetEditionLabel() {
        return BuildConfig.IS_UNIVERSAL_EDITION ? "通用安卓版" : "小米 10 专版";
    }

    public static String normalizeVersion(String raw) {
        if (TextUtils.isEmpty(raw)) {
            return "";
        }
        String s = raw.trim();
        if (s.startsWith("v") || s.startsWith("V")) {
            s = s.substring(1).trim();
        }
        return s;
    }

    /**
     * Compares numeric dot-separated version strings (e.g. "1.5.8" > "1.5.7").
     * Returns >0 if a > b, 0 if equal, <0 if a < b.
     */
    public static int compareVersions(String a, String b) {
        String na = normalizeVersion(a);
        String nb = normalizeVersion(b);
        if (na.equals(nb)) {
            return 0;
        }
        String[] pa = na.split("\\.");
        String[] pb = nb.split("\\.");
        int len = Math.max(pa.length, pb.length);
        for (int i = 0; i < len; i++) {
            int va = i < pa.length ? parseLeadingInt(pa[i]) : 0;
            int vb = i < pb.length ? parseLeadingInt(pb[i]) : 0;
            if (va != vb) {
                return Integer.compare(va, vb);
            }
        }
        return 0;
    }

    private static int parseLeadingInt(String segment) {
        if (TextUtils.isEmpty(segment)) {
            return 0;
        }
        StringBuilder digits = new StringBuilder();
        for (int i = 0; i < segment.length(); i++) {
            char c = segment.charAt(i);
            if (c >= '0' && c <= '9') {
                digits.append(c);
            } else {
                break;
            }
        }
        if (digits.length() == 0) {
            return 0;
        }
        try {
            return Integer.parseInt(digits.toString());
        } catch (NumberFormatException ignored) {
            return 0;
        }
    }

    /**
     * Queries GitHub Releases latest AND DengDeng server mirror, picks the newest version
     * matching this APK's flavor (universal vs mi10), and prefers the fast domestic mirror
     * whenever it already hosts that exact latest version (with GitHub as direct fallback).
     */
    public static CheckResult checkForUpdate(Context context) {
        String currentVersion = normalizeVersion(BuildConfig.VERSION_NAME);
        String targetAsset = getTargetApkFileName();
        String editionLabel = getTargetEditionLabel();

        ReleaseInfo githubInfo = fetchFromGitHub(targetAsset, editionLabel);
        ReleaseInfo mirrorInfo = fetchFromServerMirror(context, targetAsset, editionLabel);

        if (githubInfo == null && mirrorInfo == null) {
            return new CheckResult(false, false, null, currentVersion,
                    "检查更新失败，请确认网络畅通后重试");
        }

        ReleaseInfo selected;
        if (githubInfo != null && mirrorInfo != null) {
            int cmp = compareVersions(githubInfo.version, mirrorInfo.version);
            if (cmp > 0) {
                // GitHub has a newer release not yet synced to mirror -> use GitHub directly
                selected = githubInfo;
            } else if (cmp == 0) {
                // Both have the same newest release -> prefer fast domestic mirror, fallback to GitHub,
                // while preserving GitHub release notes and SHA256SUMS verification!
                selected = new ReleaseInfo(
                        githubInfo.version,
                        githubInfo.tagName,
                        targetAsset,
                        editionLabel,
                        mirrorInfo.primaryDownloadUrl,
                        githubInfo.primaryDownloadUrl,
                        githubInfo.expectedSha256,
                        mirrorInfo.fileSizeBytes > 0 ? mirrorInfo.fileSizeBytes : githubInfo.fileSizeBytes,
                        githubInfo.releaseNotes,
                        "GitHub Release · 国内高速镜像"
                );
            } else {
                // Mirror is newer
                selected = new ReleaseInfo(
                        mirrorInfo.version,
                        mirrorInfo.tagName,
                        targetAsset,
                        editionLabel,
                        mirrorInfo.primaryDownloadUrl,
                        githubInfo.primaryDownloadUrl,
                        "",
                        mirrorInfo.fileSizeBytes,
                        "",
                        "登登官方镜像"
                );
            }
        } else if (githubInfo != null) {
            selected = githubInfo;
        } else {
            selected = mirrorInfo;
        }

        if (compareVersions(selected.version, currentVersion) > 0) {
            return new CheckResult(true, true, selected, currentVersion,
                    "发现新版本 v" + selected.version);
        }
        return new CheckResult(true, false, selected, currentVersion,
                "当前已是最新版本 v" + currentVersion + "（" + editionLabel + "）");
    }

    private static ReleaseInfo fetchFromGitHub(String targetAsset, String editionLabel) {
        try {
            String jsonText = httpGetText(GITHUB_LATEST_RELEASE_URL, GITHUB_TIMEOUT_MS, true);
            if (TextUtils.isEmpty(jsonText)) {
                return null;
            }
            JSONObject obj = new JSONObject(jsonText);
            String tagName = obj.optString("tag_name", "").trim();
            String version = normalizeVersion(tagName);
            if (TextUtils.isEmpty(version)) {
                return null;
            }
            JSONArray assets = obj.optJSONArray("assets");
            if (assets == null || assets.length() == 0) {
                return null;
            }
            String apkUrl = "";
            long apkSize = 0L;
            String shaUrl = "";
            for (int i = 0; i < assets.length(); i++) {
                JSONObject asset = assets.optJSONObject(i);
                if (asset == null) {
                    continue;
                }
                String name = asset.optString("name", "").trim();
                if (targetAsset.equals(name)) {
                    apkUrl = asset.optString("browser_download_url", "").trim();
                    apkSize = asset.optLong("size", 0L);
                } else if (SHA256SUMS_NAME.equalsIgnoreCase(name)) {
                    shaUrl = asset.optString("browser_download_url", "").trim();
                }
            }
            if (TextUtils.isEmpty(apkUrl) || !apkUrl.toLowerCase(Locale.ROOT).startsWith("https://")) {
                return null;
            }
            String expectedSha = "";
            if (!TextUtils.isEmpty(shaUrl) && shaUrl.toLowerCase(Locale.ROOT).startsWith("https://")) {
                String sumsText = httpGetText(shaUrl, GITHUB_TIMEOUT_MS, false);
                expectedSha = parseSha256ForFile(sumsText, targetAsset);
            }
            String notes = sanitizeReleaseNotes(obj.optString("body", ""));
            return new ReleaseInfo(
                    version,
                    tagName,
                    targetAsset,
                    editionLabel,
                    apkUrl,
                    "",
                    expectedSha,
                    apkSize,
                    notes,
                    "GitHub Release"
            );
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static ReleaseInfo fetchFromServerMirror(Context context, String targetAsset, String editionLabel) {
        try {
            SessionManager sm = SessionManager.getInstance(context);
            String baseUrl = sm.getServerBaseUrl();
            if (TextUtils.isEmpty(baseUrl)) {
                return null;
            }
            String jsonText = httpGetText(baseUrl + "/api/app-versions/public-downloads", MIRROR_TIMEOUT_MS, false);
            if (TextUtils.isEmpty(jsonText)) {
                return null;
            }
            JSONObject root = new JSONObject(jsonText);
            if (!root.optBoolean("success", false)) {
                return null;
            }
            JSONObject data = root.optJSONObject("data");
            JSONObject xbapp = data != null ? data.optJSONObject("xbapp") : null;
            if (xbapp == null) {
                return null;
            }
            String version = normalizeVersion(xbapp.optString("version", ""));
            if (TextUtils.isEmpty(version)) {
                return null;
            }
            String entryKey = BuildConfig.IS_UNIVERSAL_EDITION ? "universalApk" : "mi10Apk";
            JSONObject apkObj = xbapp.optJSONObject(entryKey);
            if (apkObj == null) {
                return null;
            }
            String rawUrl = apkObj.optString("url", "").trim();
            if (TextUtils.isEmpty(rawUrl)) {
                return null;
            }
            String fullUrl = rawUrl.startsWith("http://") || rawUrl.startsWith("https://")
                    ? rawUrl
                    : (baseUrl + (rawUrl.startsWith("/") ? rawUrl : ("/" + rawUrl)));
            if (!fullUrl.toLowerCase(Locale.ROOT).startsWith("https://")) {
                return null;
            }
            long size = apkObj.optLong("size", 0L);
            return new ReleaseInfo(
                    version,
                    "v" + version,
                    targetAsset,
                    editionLabel,
                    fullUrl,
                    "",
                    "",
                    size,
                    "",
                    "登登官方高速镜像"
            );
        } catch (Throwable ignored) {
            return null;
        }
    }

    public static DownloadResult downloadApk(Context context, ReleaseInfo info,
                                             DownloadProgressListener listener, AtomicBoolean cancelled) {
        if (info == null || TextUtils.isEmpty(info.primaryDownloadUrl)) {
            return new DownloadResult(false, false, null, "更新包下载地址无效");
        }
        File updatesDir = ApkUpdateFileProvider.getUpdatesDir(context);
        File finalApk = new File(updatesDir, "v" + info.version + "-" + info.assetFileName);

        // Reuse already-downloaded & verified APK if present
        if (finalApk.exists() && finalApk.isFile() && finalApk.length() >= MIN_VALID_APK_BYTES) {
            if (verifyApkIntegrity(finalApk, info.expectedSha256)) {
                if (listener != null) {
                    listener.onProgress(finalApk.length(), finalApk.length(), 100, "已就绪，正在唤起系统安装...");
                }
                return new DownloadResult(true, false, finalApk, "安装包已就绪");
            } else {
                //noinspection ResultOfMethodCallIgnored
                finalApk.delete();
            }
        }

        // Clean up older cached APKs to avoid storage buildup
        File[] existing = updatesDir.listFiles();
        if (existing != null) {
            for (File f : existing) {
                if (f != null && f.isFile()) {
                    //noinspection ResultOfMethodCallIgnored
                    f.delete();
                }
            }
        }

        DownloadResult primaryRes = downloadFromSingleUrl(
                info.primaryDownloadUrl, updatesDir, finalApk, info, listener, cancelled, false);
        if (primaryRes.success || primaryRes.cancelled) {
            return primaryRes;
        }

        if (!TextUtils.isEmpty(info.fallbackDownloadUrl)
                && !info.fallbackDownloadUrl.equals(info.primaryDownloadUrl)) {
            if (listener != null) {
                listener.onProgress(0L, info.fileSizeBytes, 0, "主线路较慢，正在切换 GitHub 线路重试...");
            }
            return downloadFromSingleUrl(
                    info.fallbackDownloadUrl, updatesDir, finalApk, info, listener, cancelled, true);
        }
        return primaryRes;
    }

    private static DownloadResult downloadFromSingleUrl(String urlStr, File updatesDir, File finalApk,
                                                        ReleaseInfo info, DownloadProgressListener listener,
                                                        AtomicBoolean cancelled, boolean isFallback) {
        File tmpFile = new File(updatesDir, finalApk.getName() + ".tmp");
        if (tmpFile.exists()) {
            //noinspection ResultOfMethodCallIgnored
            tmpFile.delete();
        }
        HttpURLConnection conn = null;
        try {
            if (listener != null) {
                listener.onProgress(0L, info.fileSizeBytes, 0,
                        isFallback ? "正在从 GitHub Release 拉取安装包..." : "正在连接更新服务器...");
            }
            conn = openHttpsWithRedirects(urlStr, DOWNLOAD_CONNECT_TIMEOUT_MS, DOWNLOAD_READ_TIMEOUT_MS, false);
            int code = conn.getResponseCode();
            if (code < 200 || code >= 300) {
                return new DownloadResult(false, false, null, "下载失败（HTTP " + code + "）");
            }
            long contentLength = conn.getContentLengthLong();
            long expectedTotal = contentLength > 0 ? contentLength : info.fileSizeBytes;
            if (contentLength > MAX_VALID_APK_BYTES) {
                return new DownloadResult(false, false, null, "安装包体积异常，已中止下载");
            }

            MessageDigest sha256 = MessageDigest.getInstance("SHA-256");
            long downloaded = 0L;
            long lastNotifyMs = 0L;
            byte[] headerBytes = new byte[4];
            int headerFilled = 0;

            try (InputStream is = new BufferedInputStream(conn.getInputStream());
                 FileOutputStream fos = new FileOutputStream(tmpFile)) {
                byte[] buf = new byte[16 * 1024];
                int n;
                while ((n = is.read(buf)) != -1) {
                    if (cancelled != null && cancelled.get()) {
                        //noinspection ResultOfMethodCallIgnored
                        tmpFile.delete();
                        return new DownloadResult(false, true, null, "已取消下载");
                    }
                    if (headerFilled < 4) {
                        int copy = Math.min(n, 4 - headerFilled);
                        System.arraycopy(buf, 0, headerBytes, headerFilled, copy);
                        headerFilled += copy;
                    }
                    downloaded += n;
                    if (downloaded > MAX_VALID_APK_BYTES) {
                        throw new IOException("APK size limit exceeded");
                    }
                    fos.write(buf, 0, n);
                    sha256.update(buf, 0, n);

                    long now = System.currentTimeMillis();
                    if (listener != null && (now - lastNotifyMs >= 120L || (expectedTotal > 0 && downloaded >= expectedTotal))) {
                        lastNotifyMs = now;
                        int pct = expectedTotal > 0
                                ? (int) Math.min(99L, (downloaded * 100L) / expectedTotal)
                                : 0;
                        listener.onProgress(downloaded, expectedTotal, pct, "正在下载新版本...");
                    }
                }
                fos.flush();
            }

            if (downloaded < MIN_VALID_APK_BYTES || headerFilled < 4
                    || headerBytes[0] != 'P' || headerBytes[1] != 'K'
                    || headerBytes[2] != 0x03 || headerBytes[3] != 0x04) {
                //noinspection ResultOfMethodCallIgnored
                tmpFile.delete();
                return new DownloadResult(false, false, null, "下载的安装包不完整或格式异常");
            }

            if (!TextUtils.isEmpty(info.expectedSha256)) {
                String actualSha = bytesToHex(sha256.digest());
                if (!info.expectedSha256.equalsIgnoreCase(actualSha)) {
                    //noinspection ResultOfMethodCallIgnored
                    tmpFile.delete();
                    return new DownloadResult(false, false, null, "安装包 SHA-256 安全校验未通过，已拒绝安装");
                }
            }

            if (finalApk.exists()) {
                //noinspection ResultOfMethodCallIgnored
                finalApk.delete();
            }
            if (!tmpFile.renameTo(finalApk)) {
                //noinspection ResultOfMethodCallIgnored
                tmpFile.delete();
                return new DownloadResult(false, false, null, "保存安装包失败，请检查存储空间");
            }

            if (listener != null) {
                listener.onProgress(downloaded, downloaded, 100, "校验通过，正在唤起系统安装...");
            }
            return new DownloadResult(true, false, finalApk, "下载完成");
        } catch (Throwable t) {
            if (tmpFile.exists()) {
                //noinspection ResultOfMethodCallIgnored
                tmpFile.delete();
            }
            String msg = t.getMessage();
            return new DownloadResult(false, false, null,
                    "下载失败：" + (TextUtils.isEmpty(msg) ? t.getClass().getSimpleName() : msg));
        } finally {
            if (conn != null) {
                conn.disconnect();
            }
        }
    }

    public static boolean canInstallPackages(Context context) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            try {
                return context.getPackageManager().canRequestPackageInstalls();
            } catch (Throwable ignored) {
                return true;
            }
        }
        return true;
    }

    public static boolean openUnknownSourcesSettings(Context context) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            try {
                Intent intent = new Intent(
                        Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                        Uri.parse("package:" + context.getPackageName())
                );
                intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                context.startActivity(intent);
                return true;
            } catch (Throwable ignored) {
            }
        }
        return false;
    }

    public static boolean launchApkInstaller(Context context, File apkFile) {
        if (context == null || apkFile == null || !apkFile.exists()) {
            return false;
        }
        try {
            Uri contentUri = ApkUpdateFileProvider.getUriForApk(context, apkFile);
            Intent intent = new Intent(Intent.ACTION_VIEW);
            intent.setDataAndType(contentUri, "application/vnd.android.package-archive");
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_GRANT_READ_URI_PERMISSION);
            context.startActivity(intent);
            return true;
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static boolean verifyApkIntegrity(File file, String expectedSha256) {
        try (InputStream is = new BufferedInputStream(new java.io.FileInputStream(file))) {
            byte[] header = new byte[4];
            if (is.read(header) != 4 || header[0] != 'P' || header[1] != 'K'
                    || header[2] != 0x03 || header[3] != 0x04) {
                return false;
            }
            if (TextUtils.isEmpty(expectedSha256)) {
                return true;
            }
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            md.update(header, 0, 4);
            byte[] buf = new byte[16 * 1024];
            int n;
            while ((n = is.read(buf)) != -1) {
                md.update(buf, 0, n);
            }
            return expectedSha256.equalsIgnoreCase(bytesToHex(md.digest()));
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static HttpURLConnection openHttpsWithRedirects(String initialUrl, int connectTimeoutMs,
                                                            int readTimeoutMs, boolean githubApiHeader) throws IOException {
        String currentUrl = initialUrl;
        for (int hop = 0; hop <= MAX_REDIRECTS; hop++) {
            URL url = new URL(currentUrl);
            if (!"https".equalsIgnoreCase(url.getProtocol())) {
                throw new IOException("Non-HTTPS redirect rejected");
            }
            HttpURLConnection conn = (HttpURLConnection) url.openConnection();
            conn.setInstanceFollowRedirects(false);
            conn.setConnectTimeout(connectTimeoutMs);
            conn.setReadTimeout(readTimeoutMs);
            conn.setRequestMethod("GET");
            conn.setRequestProperty("User-Agent", "xbAPP-Android/" + BuildConfig.VERSION_NAME);
            if (githubApiHeader) {
                conn.setRequestProperty("Accept", "application/vnd.github+json");
            }
            int code = conn.getResponseCode();
            if (code == HttpURLConnection.HTTP_MOVED_PERM
                    || code == HttpURLConnection.HTTP_MOVED_TEMP
                    || code == HttpURLConnection.HTTP_SEE_OTHER
                    || code == 307 || code == 308) {
                String location = conn.getHeaderField("Location");
                conn.disconnect();
                if (TextUtils.isEmpty(location)) {
                    throw new IOException("Redirect missing Location");
                }
                URL next = new URL(url, location);
                currentUrl = next.toString();
                continue;
            }
            return conn;
        }
        throw new IOException("Too many redirects");
    }

    private static String httpGetText(String urlStr, int timeoutMs, boolean githubApiHeader) {
        HttpURLConnection conn = null;
        try {
            conn = openHttpsWithRedirects(urlStr, timeoutMs, timeoutMs, githubApiHeader);
            int code = conn.getResponseCode();
            if (code < 200 || code >= 300) {
                return "";
            }
            try (BufferedReader reader = new BufferedReader(
                    new InputStreamReader(conn.getInputStream(), StandardCharsets.UTF_8))) {
                StringBuilder sb = new StringBuilder();
                char[] buf = new char[4096];
                int n;
                int maxChars = 128 * 1024;
                while ((n = reader.read(buf)) != -1) {
                    if (sb.length() + n > maxChars) {
                        sb.append(buf, 0, Math.max(0, maxChars - sb.length()));
                        break;
                    }
                    sb.append(buf, 0, n);
                }
                return sb.toString();
            }
        } catch (Throwable ignored) {
            return "";
        } finally {
            if (conn != null) {
                conn.disconnect();
            }
        }
    }

    private static String parseSha256ForFile(String sumsText, String targetFileName) {
        if (TextUtils.isEmpty(sumsText) || TextUtils.isEmpty(targetFileName)) {
            return "";
        }
        String[] lines = sumsText.split("\\r?\\n");
        for (String line : lines) {
            String trimmed = line.trim();
            if (trimmed.length() < 66) {
                continue;
            }
            String[] parts = trimmed.split("\\s+");
            if (parts.length >= 2) {
                String hash = parts[0].trim();
                String name = parts[1].trim();
                if (name.startsWith("*")) {
                    name = name.substring(1);
                }
                int slash = name.lastIndexOf('/');
                if (slash >= 0) {
                    name = name.substring(slash + 1);
                }
                if (hash.matches("[a-fA-F0-9]{64}") && targetFileName.equals(name)) {
                    return hash.toLowerCase(Locale.ROOT);
                }
            }
        }
        return "";
    }

    private static String sanitizeReleaseNotes(String raw) {
        if (TextUtils.isEmpty(raw)) {
            return "";
        }
        String cleaned = raw.replace("\r\n", "\n").replace("\r", "\n").trim();
        if (cleaned.length() > 360) {
            cleaned = cleaned.substring(0, 360).trim() + "…";
        }
        return cleaned;
    }

    private static String bytesToHex(byte[] bytes) {
        StringBuilder sb = new StringBuilder(bytes.length * 2);
        for (byte b : bytes) {
            sb.append(String.format(Locale.US, "%02x", b & 0xff));
        }
        return sb.toString();
    }

    public static String formatFileSize(long bytes) {
        if (bytes <= 0L) {
            return "";
        }
        if (bytes >= 1024L * 1024L) {
            return String.format(Locale.US, "%.2f MB", bytes / (1024.0 * 1024.0));
        }
        return Math.max(1L, bytes / 1024L) + " KB";
    }
}
