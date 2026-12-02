package cn.aidengdeng.xbapp.tracker;

import android.app.KeyguardManager;
import android.app.usage.UsageEvents;
import android.app.usage.UsageStatsManager;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.os.PowerManager;
import android.os.SystemClock;
import android.text.TextUtils;
import android.view.inputmethod.InputMethodInfo;
import android.view.inputmethod.InputMethodManager;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Calendar;
import java.util.Collections;
import java.util.Comparator;
import java.util.Date;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TimeZone;
import java.util.concurrent.ConcurrentHashMap;

import cn.aidengdeng.xbapp.api.SessionManager;
import cn.aidengdeng.xbapp.helper.HyperOsAdaptationHelper;

/**
 * Dual-engine usage tracker:
 * 1) Real-time Accessibility foreground tracking (seconds, launch_count, blocked_count)
 * 2) UsageStatsManager.queryUsageStats(INTERVAL_DAILY, ...) calibration (max with local seconds)
 * Persisted in SharedPreferences per Beijing YYYY-MM-DD.
 */
public class UsageTracker {
    private static final String PREF_NAME = "xbapp_usage_store";
    private static final String KEY_PREFIX_DATE = "usage_";
    private static final String KEY_PREFIX_SCREEN_ON = "screen_on_";
    private static final String KEY_RESET_BASELINE_DATE = "reset_baseline_date";
    private static final String KEY_RESET_BASELINE_MS = "reset_baseline_ms";
    private static final TimeZone BEIJING_TZ = TimeZone.getTimeZone("Asia/Shanghai");
    private static final long IME_CACHE_TTL_MS = 30_000L;

    private static volatile UsageTracker instance;

    private final Context appContext;
    private final SharedPreferences prefs;
    private final PackageManager packageManager;
    private final Object lock = new Object();
    private final Map<String, String> appNameCache = new ConcurrentHashMap<>();
    private final Map<String, Boolean> launchableCache = new ConcurrentHashMap<>();
    private final Set<String> pauseTrackingPackages = new HashSet<>();
    private final Set<String> transientOverlayPackages = new HashSet<>();
    private final Set<String> ignoredStatsPackages = new HashSet<>();
    private final Set<String> staticKnownImePackages = new HashSet<>();
    private volatile Set<String> cachedImePackages = Collections.emptySet();
    private volatile long lastImeCacheElapsedMs = 0L;

    private String currentDateStr;
    private JSONObject dayUsageMap = new JSONObject();
    private int dayScreenOnSeconds = 0;

    private String activePackage = "";
    private String activeAppName = "";
    private long activeStartElapsedMs = 0L;
    private long activeRemainderMs = 0L;

    private boolean screenUnlockedActive = false;
    private long screenOnStartElapsedMs = 0L;
    private long screenOnRemainderMs = 0L;

    public static class AppUsageItem {
        public String packageName;
        public String appName;
        public int durationSeconds;
        public int launchCount;
        public int blockedCount;
        public String lastUsedAt;
    }

    private UsageTracker(Context context) {
        this.appContext = context.getApplicationContext();
        this.prefs = appContext.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE);
        this.packageManager = appContext.getPackageManager();
        initIgnoredPackages();
        this.currentDateStr = getTrustedBeijingDateStr();
        loadDayLocked(this.currentDateStr);
    }

    public static UsageTracker getInstance(Context context) {
        if (instance == null) {
            synchronized (UsageTracker.class) {
                if (instance == null) {
                    instance = new UsageTracker(context);
                }
            }
        }
        return instance;
    }

    private void initIgnoredPackages() {
        // Packages that genuinely leave the foreground app -> pause active timer
        pauseTrackingPackages.add(appContext.getPackageName());
        pauseTrackingPackages.add("com.android.systemui");
        // Multi-OEM Launchers
        pauseTrackingPackages.add("com.miui.home");
        pauseTrackingPackages.add("com.mi.android.globallauncher");
        pauseTrackingPackages.add("com.huawei.android.launcher");
        pauseTrackingPackages.add("com.hihonor.android.launcher");
        pauseTrackingPackages.add("com.oppo.launcher");
        pauseTrackingPackages.add("com.oplus.launcher");
        pauseTrackingPackages.add("net.oneplus.launcher");
        pauseTrackingPackages.add("com.bbk.launcher2");
        pauseTrackingPackages.add("com.sec.android.app.launcher");
        pauseTrackingPackages.add("com.google.android.apps.nexuslauncher");
        pauseTrackingPackages.add("com.meizu.flyme.launcher");
        pauseTrackingPackages.add("com.motorola.launcher3");
        pauseTrackingPackages.add("com.zui.launcher");
        pauseTrackingPackages.add("com.android.launcher");
        pauseTrackingPackages.add("com.android.launcher2");
        pauseTrackingPackages.add("com.android.launcher3");
        try {
            Intent homeIntent = new Intent(Intent.ACTION_MAIN);
            homeIntent.addCategory(Intent.CATEGORY_HOME);
            ResolveInfo homeInfo = packageManager.resolveActivity(homeIntent, PackageManager.MATCH_DEFAULT_ONLY);
            if (homeInfo != null && homeInfo.activityInfo != null
                    && !TextUtils.isEmpty(homeInfo.activityInfo.packageName)
                    && !"android".equals(homeInfo.activityInfo.packageName)) {
                pauseTrackingPackages.add(homeInfo.activityInfo.packageName);
            }
        } catch (Throwable ignored) {
        }
        // Always-On Display (AOD)
        pauseTrackingPackages.add("com.miui.aod");
        pauseTrackingPackages.add("com.huawei.aod");
        pauseTrackingPackages.add("com.samsung.android.app.aodservice");
        pauseTrackingPackages.add("com.oplus.aod");
        pauseTrackingPackages.add("com.vivo.aod");

        // Transient system overlays / non-launchable system host components -> keep previous app timer running!
        transientOverlayPackages.add("com.miui.securitycore");
        transientOverlayPackages.add("com.miui.securityadd");
        transientOverlayPackages.add("com.miui.guardprovider");
        transientOverlayPackages.add("com.lbe.security.miui");
        transientOverlayPackages.add("com.xiaomi.misettings");
        transientOverlayPackages.add("com.huawei.android.hwaps");
        transientOverlayPackages.add("com.huawei.incallui");
        transientOverlayPackages.add("com.hihonor.incallui");
        transientOverlayPackages.add("com.oplus.exsystemservice");
        transientOverlayPackages.add("com.coloros.floatassistant");
        transientOverlayPackages.add("com.vivo.daemonService");
        transientOverlayPackages.add("com.samsung.android.app.cocktailbarservice");
        transientOverlayPackages.add("com.samsung.android.incallui");
        transientOverlayPackages.add("com.android.permissioncontroller");
        transientOverlayPackages.add("com.google.android.permissioncontroller");
        transientOverlayPackages.add("com.miui.notification");
        transientOverlayPackages.add("com.miui.freeform");
        transientOverlayPackages.add("com.miui.contentextension");
        transientOverlayPackages.add("com.miui.touchassistant");
        transientOverlayPackages.add("com.android.incallui");
        transientOverlayPackages.add("com.android.server.telecom");
        transientOverlayPackages.add("android");

        ignoredStatsPackages.addAll(pauseTrackingPackages);
        ignoredStatsPackages.addAll(transientOverlayPackages);

        // Preload multi-OEM default & security keyboards to prevent false app-switch triggers
        staticKnownImePackages.add("com.miui.securityinputmethod");
        staticKnownImePackages.add("com.sohu.inputmethod.sogou.xiaomi");
        staticKnownImePackages.add("com.baidu.input_mi");
        staticKnownImePackages.add("com.iflytek.inputmethod.miui");
        staticKnownImePackages.add("com.samsung.android.honeyboard");
        staticKnownImePackages.add("com.huawei.ohos.inputmethod");
        staticKnownImePackages.add("com.baidu.input_huawei");
        staticKnownImePackages.add("com.baidu.input_hihonor");
        staticKnownImePackages.add("com.baidu.input_oppo");
        staticKnownImePackages.add("com.baidu.input_vivo");
        staticKnownImePackages.add("com.sohu.inputmethod.sogou.oppo");
        staticKnownImePackages.add("com.sohu.inputmethod.sogou.vivo");
        staticKnownImePackages.add("com.baidu.input");
        staticKnownImePackages.add("com.sohu.inputmethod.sogou");
        staticKnownImePackages.add("com.iflytek.inputmethod");
        staticKnownImePackages.add("com.google.android.inputmethod.latin");
        staticKnownImePackages.add("com.tencent.wetype");
    }

    public boolean hasLaunchIntent(String pkg) {
        if (TextUtils.isEmpty(pkg)) {
            return false;
        }
        Boolean cached = launchableCache.get(pkg);
        if (cached != null) {
            return cached;
        }
        boolean launchable = false;
        try {
            launchable = packageManager.getLaunchIntentForPackage(pkg) != null;
        } catch (Throwable ignored) {
        }
        launchableCache.put(pkg, launchable);
        return launchable;
    }

    /**
     * Returns true for non-launchable system overlays/host components (e.g. com.miui.securitycore)
     * that pop up briefly over a real app. Tracking MUST skip them without pausing the underlying app.
     */
    public boolean isTransientOverlayPackage(String pkg) {
        if (TextUtils.isEmpty(pkg)) {
            return true;
        }
        if (pauseTrackingPackages.contains(pkg)) {
            return false;
        }
        if (transientOverlayPackages.contains(pkg) || isInputMethodPackage(pkg)) {
            return true;
        }
        return !hasLaunchIntent(pkg);
    }

    public boolean isIgnoredForStats(String pkg) {
        if (TextUtils.isEmpty(pkg)) {
            return true;
        }
        if (ignoredStatsPackages.contains(pkg) || isInputMethodPackage(pkg)) {
            return true;
        }
        return !hasLaunchIntent(pkg);
    }

    public boolean isInputMethodPackage(String pkg) {
        if (TextUtils.isEmpty(pkg)) {
            return false;
        }
        if (staticKnownImePackages.contains(pkg) || pkg.contains("inputmethod") || pkg.contains(".ime")) {
            return true;
        }
        long nowElapsed = SystemClock.elapsedRealtime();
        Set<String> snapshot = cachedImePackages;
        if (lastImeCacheElapsedMs == 0L || (nowElapsed - lastImeCacheElapsedMs) > IME_CACHE_TTL_MS) {
            try {
                InputMethodManager imm = (InputMethodManager) appContext.getSystemService(Context.INPUT_METHOD_SERVICE);
                if (imm != null) {
                    List<InputMethodInfo> list = imm.getEnabledInputMethodList();
                    Set<String> fresh = new HashSet<>();
                    if (list != null) {
                        for (InputMethodInfo info : list) {
                            if (info != null && !TextUtils.isEmpty(info.getPackageName())) {
                                fresh.add(info.getPackageName());
                            }
                        }
                    }
                    cachedImePackages = fresh;
                    snapshot = fresh;
                    lastImeCacheElapsedMs = nowElapsed;
                }
            } catch (Throwable ignored) {
            }
        }
        return snapshot.contains(pkg);
    }

    private long getTrustedNowMs() {
        return SessionManager.getInstance(appContext).getTrustedNowMillis();
    }

    public String getTrustedBeijingDateStr() {
        SimpleDateFormat sdf = new SimpleDateFormat("yyyy-MM-dd", Locale.US);
        sdf.setTimeZone(BEIJING_TZ);
        return sdf.format(new Date(getTrustedNowMs()));
    }

    public String getTrustedBeijingTimestampStr() {
        SimpleDateFormat sdf = new SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss+08:00", Locale.US);
        sdf.setTimeZone(BEIJING_TZ);
        return sdf.format(new Date(getTrustedNowMs()));
    }

    public static String getBeijingDateStr() {
        SimpleDateFormat sdf = new SimpleDateFormat("yyyy-MM-dd", Locale.US);
        sdf.setTimeZone(BEIJING_TZ);
        return sdf.format(new Date());
    }

    public static String getBeijingTimestampStr() {
        SimpleDateFormat sdf = new SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss+08:00", Locale.US);
        sdf.setTimeZone(BEIJING_TZ);
        return sdf.format(new Date());
    }

    private void ensureDateRolloverLocked() {
        String today = getTrustedBeijingDateStr();
        if (!today.equals(currentDateStr)) {
            saveDayLocked(currentDateStr);
            currentDateStr = today;
            dayUsageMap = new JSONObject();
            dayScreenOnSeconds = 0;
            loadDayLocked(today);
            long nowElapsed = SystemClock.elapsedRealtime();
            activeStartElapsedMs = !TextUtils.isEmpty(activePackage) ? nowElapsed : 0L;
            activeRemainderMs = 0L;
            screenOnStartElapsedMs = screenUnlockedActive ? nowElapsed : 0L;
            screenOnRemainderMs = 0L;
        }
    }

    private void loadDayLocked(String dateStr) {
        String raw = prefs.getString(KEY_PREFIX_DATE + dateStr, "{}");
        try {
            dayUsageMap = new JSONObject(raw);
        } catch (JSONException e) {
            dayUsageMap = new JSONObject();
        }
        dayScreenOnSeconds = Math.max(0, prefs.getInt(KEY_PREFIX_SCREEN_ON + dateStr, 0));
    }

    private void saveDayLocked(String dateStr) {
        prefs.edit()
                .putString(KEY_PREFIX_DATE + dateStr, dayUsageMap.toString())
                .putInt(KEY_PREFIX_SCREEN_ON + dateStr, Math.max(0, dayScreenOnSeconds))
                .apply();
    }

    public String resolveAppName(String pkg) {
        if (TextUtils.isEmpty(pkg)) {
            return "未知应用";
        }
        String cached = appNameCache.get(pkg);
        if (!TextUtils.isEmpty(cached)) {
            return cached;
        }
        try {
            ApplicationInfo info = packageManager.getApplicationInfo(pkg, 0);
            CharSequence label = packageManager.getApplicationLabel(info);
            if (!TextUtils.isEmpty(label)) {
                String name = label.toString().trim();
                appNameCache.put(pkg, name);
                return name;
            }
        } catch (Throwable ignored) {
        }
        return pkg;
    }

    public void onForegroundAppChanged(String pkg) {
        if (TextUtils.isEmpty(pkg)) {
            return;
        }
        // Skip non-launchable pure system overlay packages (e.g. com.miui.securitycore):
        // keep the real underlying foreground app's timer running uninterrupted!
        if (isTransientOverlayPackage(pkg)) {
            return;
        }
        long nowElapsed = SystemClock.elapsedRealtime();
        synchronized (lock) {
            ensureDateRolloverLocked();
            flushActiveElapsedLocked(nowElapsed);

            if (pauseTrackingPackages.contains(pkg) || isIgnoredForStats(pkg)) {
                activePackage = "";
                activeAppName = "";
                activeStartElapsedMs = 0L;
                activeRemainderMs = 0L;
                saveDayLocked(currentDateStr);
                return;
            }

            boolean isNewLaunch = !pkg.equals(activePackage);
            activePackage = pkg;
            activeAppName = resolveAppName(pkg);
            activeStartElapsedMs = nowElapsed;
            if (isNewLaunch) {
                activeRemainderMs = 0L;
                JSONObject item = getOrCreateItemLocked(pkg, activeAppName);
                try {
                    item.put("launch_count", item.optInt("launch_count", 0) + 1);
                    item.put("last_used_at", getTrustedBeijingTimestampStr());
                } catch (JSONException ignored) {
                }
            }
            saveDayLocked(currentDateStr);
        }
    }

    public void onScreenInteractiveStateChanged(boolean unlockedInteractive) {
        long nowElapsed = SystemClock.elapsedRealtime();
        synchronized (lock) {
            ensureDateRolloverLocked();
            flushScreenOnElapsedLocked(nowElapsed);
            if (unlockedInteractive) {
                if (!screenUnlockedActive) {
                    screenUnlockedActive = true;
                    screenOnStartElapsedMs = nowElapsed;
                    screenOnRemainderMs = 0L;
                }
            } else {
                screenUnlockedActive = false;
                screenOnStartElapsedMs = 0L;
                screenOnRemainderMs = 0L;
            }
            saveDayLocked(currentDateStr);
        }
    }

    public void flushActiveElapsed() {
        long nowElapsed = SystemClock.elapsedRealtime();
        synchronized (lock) {
            ensureDateRolloverLocked();
            flushActiveElapsedLocked(nowElapsed);
            flushScreenOnElapsedLocked(nowElapsed);
            saveDayLocked(currentDateStr);
        }
    }

    private void flushScreenOnElapsedLocked(long nowElapsed) {
        if (!screenUnlockedActive || screenOnStartElapsedMs <= 0L) {
            return;
        }
        long deltaMs = (nowElapsed - screenOnStartElapsedMs) + screenOnRemainderMs;
        if (deltaMs < 0L) {
            deltaMs = 0L;
        }
        // Guard against unexpected suspend/resume anomalies (> 10m single gap)
        if (deltaMs > 10L * 60L * 1000L) {
            screenOnStartElapsedMs = nowElapsed;
            screenOnRemainderMs = 0L;
            return;
        }
        int deltaSec = (int) (deltaMs / 1000L);
        screenOnRemainderMs = deltaMs % 1000L;
        screenOnStartElapsedMs = nowElapsed;
        if (deltaSec > 0) {
            dayScreenOnSeconds += deltaSec;
        }
    }

    private void flushActiveElapsedLocked(long nowElapsed) {
        if (TextUtils.isEmpty(activePackage) || activeStartElapsedMs <= 0L) {
            return;
        }
        long deltaMs = (nowElapsed - activeStartElapsedMs) + activeRemainderMs;
        if (deltaMs < 0L) {
            deltaMs = 0L;
        }
        int deltaSec = (int) (deltaMs / 1000L);
        activeRemainderMs = deltaMs % 1000L;
        activeStartElapsedMs = nowElapsed;

        if (deltaSec > 0) {
            JSONObject item = getOrCreateItemLocked(activePackage, activeAppName);
            try {
                item.put("duration_seconds", item.optInt("duration_seconds", 0) + deltaSec);
                item.put("last_used_at", getTrustedBeijingTimestampStr());
            } catch (JSONException ignored) {
            }
        }
    }

    public void incrementBlockedCount(String pkg) {
        if (TextUtils.isEmpty(pkg)) {
            return;
        }
        synchronized (lock) {
            ensureDateRolloverLocked();
            String appName = resolveAppName(pkg);
            JSONObject item = getOrCreateItemLocked(pkg, appName);
            try {
                item.put("blocked_count", item.optInt("blocked_count", 0) + 1);
                item.put("last_used_at", getTrustedBeijingTimestampStr());
                saveDayLocked(currentDateStr);
            } catch (JSONException ignored) {
            }
        }
    }

    /**
     * Applies remote "Reset Today's Usage" command issued from SuperAdmin or Parent H5.
     * Clears local daily buckets, resets reminder milestones, and advances the UsageEvents baseline timestamp
     * so pre-reset foreground time is never re-added.
     */
    public boolean applyServerResetIfNeeded() {
        SessionManager sm = SessionManager.getInstance(appContext);
        int serverVer = sm.getServerUsageResetVersion();
        int appliedVer = sm.getAppliedUsageResetVersion();
        if (serverVer <= appliedVer) {
            return false;
        }
        synchronized (lock) {
            ensureDateRolloverLocked();
            dayUsageMap = new JSONObject();
            dayScreenOnSeconds = 0;
            activeRemainderMs = 0L;
            screenOnRemainderMs = 0L;
            long nowElapsed = SystemClock.elapsedRealtime();
            if (!TextUtils.isEmpty(activePackage)) {
                activeStartElapsedMs = nowElapsed;
            }
            if (screenUnlockedActive) {
                screenOnStartElapsedMs = nowElapsed;
            }
            long nowMs = getTrustedNowMs();
            long srvResetMs = sm.getServerUsageResetAtMs();
            long baselineMs = (srvResetMs > 0L && srvResetMs <= nowMs) ? srvResetMs : nowMs;
            prefs.edit()
                    .putString(KEY_RESET_BASELINE_DATE, currentDateStr)
                    .putLong(KEY_RESET_BASELINE_MS, baselineMs)
                    .apply();
            saveDayLocked(currentDateStr);
        }
        sm.markUsageResetApplied(serverVer);
        sm.markReminderMilestoneShown(currentDateStr, 0);
        return true;
    }

    /**
     * Calibrates local Accessibility seconds using exact UsageEvents within
     * [max(Beijing UTC+8 00:00:00, today's reset baseline), nowMs].
     * Avoids Android's INTERVAL_DAILY UTC+0 bucket bug where 00:00-08:00 Beijing time included yesterday's usage.
     */
    public void calibrateWithUsageStats() {
        applyServerResetIfNeeded();
        flushActiveElapsed();
        if (!HyperOsAdaptationHelper.isUsageStatsGranted(appContext)) {
            return;
        }
        UsageStatsManager usm = (UsageStatsManager) appContext.getSystemService(Context.USAGE_STATS_SERVICE);
        if (usm == null) {
            return;
        }

        long nowMs = getTrustedNowMs();
        // If device wall-clock was tampered > 10 minutes away from trusted server time, skip UsageStatsManager
        // (which uses wall-clock) and rely purely on monotonic Accessibility elapsedRealtime tracking!
        if (Math.abs(System.currentTimeMillis() - nowMs) > 10 * 60 * 1000L) {
            return;
        }

        Calendar cal = Calendar.getInstance(BEIJING_TZ);
        cal.setTimeInMillis(nowMs);
        cal.set(Calendar.HOUR_OF_DAY, 0);
        cal.set(Calendar.MINUTE, 0);
        cal.set(Calendar.SECOND, 0);
        cal.set(Calendar.MILLISECOND, 0);
        long beijingDayStartMs = cal.getTimeInMillis();

        String todayStr = getTrustedBeijingDateStr();
        long effectiveStartMs = beijingDayStartMs;
        String baselineDate = prefs.getString(KEY_RESET_BASELINE_DATE, "");
        if (todayStr.equals(baselineDate)) {
            long baselineMs = prefs.getLong(KEY_RESET_BASELINE_MS, 0L);
            if (baselineMs > effectiveStartMs && baselineMs <= nowMs) {
                effectiveStartMs = baselineMs;
            }
        }
        if (effectiveStartMs >= nowMs) {
            return;
        }

        UsageEvents events;
        try {
            events = usm.queryEvents(effectiveStartMs, nowMs);
        } catch (Throwable e) {
            return;
        }
        if (events == null) {
            return;
        }

        Map<String, Long> activeStartByPkg = new HashMap<>();
        Map<String, Long> totalMsByPkg = new HashMap<>();
        Map<String, Long> lastUsedByPkg = new HashMap<>();

        long screenOpenSinceMs = 0L;
        long sysScreenOnMs = 0L;
        boolean keyguardShown = false;

        UsageEvents.Event ev = new UsageEvents.Event();
        while (events.hasNextEvent()) {
            events.getNextEvent(ev);
            long ts = ev.getTimeStamp();
            if (ts < effectiveStartMs || ts > nowMs) {
                continue;
            }
            int et = ev.getEventType();
            String pkg = ev.getPackageName();

            if (et == UsageEvents.Event.SCREEN_INTERACTIVE) {
                if (!keyguardShown && screenOpenSinceMs == 0L) {
                    screenOpenSinceMs = ts;
                }
                continue;
            }
            if (et == UsageEvents.Event.KEYGUARD_HIDDEN) {
                keyguardShown = false;
                if (screenOpenSinceMs == 0L) {
                    screenOpenSinceMs = ts;
                }
                continue;
            }

            // Screen off or keyguard shown -> close all open foreground & screen-on intervals
            if (et == UsageEvents.Event.SCREEN_NON_INTERACTIVE || et == UsageEvents.Event.KEYGUARD_SHOWN) {
                if (et == UsageEvents.Event.KEYGUARD_SHOWN) {
                    keyguardShown = true;
                }
                if (screenOpenSinceMs > 0L) {
                    long sDelta = ts - screenOpenSinceMs;
                    if (sDelta > 0L) {
                        sysScreenOnMs += sDelta;
                    }
                    screenOpenSinceMs = 0L;
                }
                for (Map.Entry<String, Long> entry : activeStartByPkg.entrySet()) {
                    long delta = ts - entry.getValue();
                    if (delta > 0L) {
                        Long prev = totalMsByPkg.get(entry.getKey());
                        totalMsByPkg.put(entry.getKey(), (prev != null ? prev : 0L) + delta);
                        lastUsedByPkg.put(entry.getKey(), ts);
                    }
                }
                activeStartByPkg.clear();
                continue;
            }

            if (TextUtils.isEmpty(pkg)) {
                continue;
            }

            if (et == UsageEvents.Event.ACTIVITY_RESUMED) {
                if (!keyguardShown && screenOpenSinceMs == 0L) {
                    screenOpenSinceMs = ts;
                }
                // Close any other package still marked foreground so intervals never double-count
                Iterator<Map.Entry<String, Long>> it = activeStartByPkg.entrySet().iterator();
                while (it.hasNext()) {
                    Map.Entry<String, Long> entry = it.next();
                    if (!pkg.equals(entry.getKey())) {
                        long delta = ts - entry.getValue();
                        if (delta > 0L) {
                            Long prev = totalMsByPkg.get(entry.getKey());
                            totalMsByPkg.put(entry.getKey(), (prev != null ? prev : 0L) + delta);
                            lastUsedByPkg.put(entry.getKey(), ts);
                        }
                        it.remove();
                    }
                }
                if (!isIgnoredForStats(pkg) && !activeStartByPkg.containsKey(pkg)) {
                    activeStartByPkg.put(pkg, ts);
                    lastUsedByPkg.put(pkg, ts);
                }
            } else if (et == UsageEvents.Event.ACTIVITY_PAUSED || et == UsageEvents.Event.ACTIVITY_STOPPED) {
                Long start = activeStartByPkg.remove(pkg);
                if (start != null) {
                    long delta = ts - start;
                    if (delta > 0L) {
                        Long prev = totalMsByPkg.get(pkg);
                        totalMsByPkg.put(pkg, (prev != null ? prev : 0L) + delta);
                        lastUsedByPkg.put(pkg, ts);
                    }
                }
            }
        }

        // If screen is currently on & unlocked, credit the currently active foreground app and screen-on interval up to nowMs
        PowerManager pm = (PowerManager) appContext.getSystemService(Context.POWER_SERVICE);
        KeyguardManager km = (KeyguardManager) appContext.getSystemService(Context.KEYGUARD_SERVICE);
        boolean interactive = pm == null || pm.isInteractive();
        boolean keyguardLocked = km != null && (km.isKeyguardLocked() || km.isDeviceLocked());
        if (interactive && !keyguardLocked) {
            if (screenOpenSinceMs > 0L) {
                long sDelta = nowMs - screenOpenSinceMs;
                if (sDelta > 0L) {
                    sysScreenOnMs += sDelta;
                }
            }
            for (Map.Entry<String, Long> entry : activeStartByPkg.entrySet()) {
                long delta = nowMs - entry.getValue();
                if (delta > 0L) {
                    Long prev = totalMsByPkg.get(entry.getKey());
                    totalMsByPkg.put(entry.getKey(), (prev != null ? prev : 0L) + delta);
                    lastUsedByPkg.put(entry.getKey(), nowMs);
                }
            }
        }

        int maxWindowSec = (int) Math.max(0L, (nowMs - effectiveStartMs) / 1000L);
        int sysScreenOnSec = (int) Math.min(maxWindowSec, sysScreenOnMs / 1000L);
        synchronized (lock) {
            ensureDateRolloverLocked();
            for (Map.Entry<String, Long> entry : totalMsByPkg.entrySet()) {
                String pkg = entry.getKey();
                if (isIgnoredForStats(pkg)) {
                    continue;
                }
                int sysSec = (int) Math.min(maxWindowSec, entry.getValue() / 1000L);
                if (sysSec <= 0) {
                    continue;
                }
                if (!dayUsageMap.has(pkg) && packageManager.getLaunchIntentForPackage(pkg) == null) {
                    continue;
                }

                String appName = resolveAppName(pkg);
                JSONObject item = getOrCreateItemLocked(pkg, appName);
                int localSec = item.optInt("duration_seconds", 0);
                if (sysSec > localSec) {
                    try {
                        item.put("duration_seconds", sysSec);
                        Long lu = lastUsedByPkg.get(pkg);
                        if (lu != null && TextUtils.isEmpty(item.optString("last_used_at", ""))) {
                            item.put("last_used_at", formatBeijingTime(lu));
                        }
                    } catch (JSONException ignored) {
                    }
                }
            }
            if (sysScreenOnSec > dayScreenOnSeconds) {
                dayScreenOnSeconds = sysScreenOnSec;
            }
            saveDayLocked(currentDateStr);
        }
    }

    private static String formatBeijingTime(long ms) {
        SimpleDateFormat sdf = new SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss+08:00", Locale.US);
        sdf.setTimeZone(BEIJING_TZ);
        return sdf.format(new Date(ms));
    }

    private JSONObject getOrCreateItemLocked(String pkg, String appName) {
        JSONObject item = dayUsageMap.optJSONObject(pkg);
        if (item == null) {
            item = new JSONObject();
            try {
                item.put("package_name", pkg);
                item.put("app_name", TextUtils.isEmpty(appName) ? pkg : appName);
                item.put("duration_seconds", 0);
                item.put("launch_count", 0);
                item.put("blocked_count", 0);
                item.put("last_used_at", getTrustedBeijingTimestampStr());
                dayUsageMap.put(pkg, item);
            } catch (JSONException ignored) {
            }
        } else if (!TextUtils.isEmpty(appName) && pkg.equals(item.optString("app_name", ""))) {
            try {
                item.put("app_name", appName);
            } catch (JSONException ignored) {
            }
        }
        return item;
    }

    public int getPackageSeconds(String pkg) {
        if (TextUtils.isEmpty(pkg)) {
            return 0;
        }
        synchronized (lock) {
            ensureDateRolloverLocked();
            int base = 0;
            JSONObject item = dayUsageMap.optJSONObject(pkg);
            if (item != null) {
                base = item.optInt("duration_seconds", 0);
            }
            if (pkg.equals(activePackage) && activeStartElapsedMs > 0L) {
                long extraMs = (SystemClock.elapsedRealtime() - activeStartElapsedMs) + activeRemainderMs;
                if (extraMs > 0L) {
                    base += (int) (extraMs / 1000L);
                }
            }
            return base;
        }
    }

    public int getTodayTotalSeconds() {
        synchronized (lock) {
            ensureDateRolloverLocked();
            int total = 0;
            Iterator<String> keys = dayUsageMap.keys();
            while (keys.hasNext()) {
                String k = keys.next();
                if (isIgnoredForStats(k)) {
                    continue;
                }
                JSONObject item = dayUsageMap.optJSONObject(k);
                if (item != null) {
                    total += item.optInt("duration_seconds", 0);
                }
            }
            if (!TextUtils.isEmpty(activePackage) && activeStartElapsedMs > 0L && !isIgnoredForStats(activePackage)) {
                long extraMs = (SystemClock.elapsedRealtime() - activeStartElapsedMs) + activeRemainderMs;
                if (extraMs > 0L) {
                    total += (int) (extraMs / 1000L);
                }
            }
            return total;
        }
    }

    /**
     * Returns today's total screen-on (unlocked & interactive) duration in seconds,
     * floored by app foreground total seconds so screen-on is never less than counted app usage.
     */
    public int getTodayScreenOnSeconds() {
        synchronized (lock) {
            ensureDateRolloverLocked();
            int total = Math.max(0, dayScreenOnSeconds);
            if (screenUnlockedActive && screenOnStartElapsedMs > 0L) {
                long extraMs = (SystemClock.elapsedRealtime() - screenOnStartElapsedMs) + screenOnRemainderMs;
                if (extraMs > 0L && extraMs <= 10L * 60L * 1000L) {
                    total += (int) (extraMs / 1000L);
                }
            }
            int appTotal = getTodayTotalSeconds();
            return Math.max(total, appTotal);
        }
    }

    public List<AppUsageItem> getTodayAppsSnapshot() {
        synchronized (lock) {
            ensureDateRolloverLocked();
            List<AppUsageItem> list = new ArrayList<>();
            Iterator<String> keys = dayUsageMap.keys();
            while (keys.hasNext()) {
                String pkg = keys.next();
                if (isIgnoredForStats(pkg)) {
                    continue;
                }
                JSONObject obj = dayUsageMap.optJSONObject(pkg);
                if (obj == null) {
                    continue;
                }
                AppUsageItem item = new AppUsageItem();
                item.packageName = pkg;
                item.appName = obj.optString("app_name", resolveAppName(pkg));
                item.durationSeconds = obj.optInt("duration_seconds", 0);
                if (pkg.equals(activePackage) && activeStartElapsedMs > 0L) {
                    long extraMs = (SystemClock.elapsedRealtime() - activeStartElapsedMs) + activeRemainderMs;
                    if (extraMs > 0L) {
                        item.durationSeconds += (int) (extraMs / 1000L);
                    }
                }
                item.launchCount = obj.optInt("launch_count", 0);
                item.blockedCount = obj.optInt("blocked_count", 0);
                item.lastUsedAt = obj.optString("last_used_at", "");
                if (item.durationSeconds > 0 || item.launchCount > 0 || item.blockedCount > 0) {
                    list.add(item);
                }
            }
            Collections.sort(list, new Comparator<AppUsageItem>() {
                @Override
                public int compare(AppUsageItem a, AppUsageItem b) {
                    return Integer.compare(b.durationSeconds, a.durationSeconds);
                }
            });
            return list;
        }
    }

    public JSONArray buildSyncAppsJsonArray() {
        List<AppUsageItem> list = getTodayAppsSnapshot();
        JSONArray arr = new JSONArray();
        for (AppUsageItem item : list) {
            JSONObject obj = new JSONObject();
            try {
                obj.put("package_name", item.packageName);
                obj.put("app_name", item.appName);
                obj.put("duration_seconds", item.durationSeconds);
                obj.put("launch_count", item.launchCount);
                obj.put("blocked_count", item.blockedCount);
                obj.put("last_used_at", item.lastUsedAt);
                arr.put(obj);
            } catch (JSONException ignored) {
            }
        }
        return arr;
    }

    public String getActivePackage() {
        return activePackage;
    }

    public String getActiveAppName() {
        return activeAppName;
    }
}
