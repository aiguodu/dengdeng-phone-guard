package cn.aidengdeng.xbapp.api;

import android.annotation.SuppressLint;
import android.content.Context;
import android.content.SharedPreferences;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.NetworkInfo;
import android.os.Build;
import android.os.SystemClock;
import android.provider.Settings;
import android.text.TextUtils;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.lang.reflect.Method;
import java.net.URL;
import java.security.SecureRandom;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;
import java.util.TimeZone;
import java.util.UUID;

import cn.aidengdeng.xbapp.BuildConfig;

/**
 * Manages device identity (XB-UMI-/XB-AND- + ANDROID_ID), multi-OEM hardware/OS metadata,
 * configurable server URL, user session token, and synced control policies.
 */
public class SessionManager {
    public static final String DEFAULT_BASE_URL = "https://b.aidengdeng.cn";
    public static final String OFFICIAL_HOST = "b.aidengdeng.cn";
    public static final long MAX_LOCK_DURATION_MS = 24L * 60L * 60L * 1000L;
    public static final long OFFLINE_SHADE_RELAX_MS = 5L * 60L * 1000L;
    public static final int CONSECUTIVE_401_UNLOCK_THRESHOLD = 3;
    public static final int APP_NET_BLOCK_STRIKE_THRESHOLD = 3;
    public static final long APP_NET_BLOCK_MIN_DURATION_MS = 35L * 1000L;
    public static final int MAX_LOCK_REASON_LENGTH = 80;
    public static final int RECOVERY_CODE_COUNT = 6;

    private static final String PREF_NAME = "xbapp_session";

    private static final String KEY_BASE_URL = "server_base_url";
    private static final String KEY_TOKEN = "token";
    private static final String KEY_USER_ID = "user_id";
    private static final String KEY_USER_PHONE = "user_phone";
    private static final String KEY_USER_NAME = "user_name";
    private static final String KEY_EXPIRES_AT = "expires_at";
    private static final String KEY_FALLBACK_DEVICE_UUID = "fallback_device_uuid";

    private static final String KEY_IS_LOCKED = "is_locked";
    private static final String KEY_IS_TIME_LIMIT_EXCEEDED = "is_time_limit_exceeded";
    private static final String KEY_EFFECTIVE_LOCKED = "effective_locked";
    private static final String KEY_LOCK_REASON = "lock_reason";
    private static final String KEY_LOCK_UNTIL = "lock_until";
    private static final String KEY_LOCK_UNTIL_MS = "lock_until_ms";
    private static final String KEY_LOCK_STARTED_AT_MS = "lock_started_at_ms";
    private static final String KEY_LOCK_SIGNATURE = "lock_signature";
    private static final String KEY_LOCK_DURATION_HOURS = "lock_duration_hours";
    private static final String KEY_LOCK_REMAINING_SECONDS = "lock_remaining_seconds";
    private static final String KEY_DAILY_LIMIT_MINUTES = "daily_limit_minutes";
    private static final String KEY_SERVER_TODAY_SECONDS = "server_today_total_seconds";
    private static final String KEY_SERVER_TODAY_SCREEN_ON_SECONDS = "server_today_screen_on_seconds";
    private static final String KEY_APP_NET_BLOCK_GUARD = "app_network_block_guard";
    private static final String KEY_APP_RULES_JSON = "app_rules_json";
    private static final String KEY_CONTROL_URL = "control_url";
    private static final String KEY_LAST_SYNC_AT = "last_sync_at";
    private static final String KEY_LAST_SYNC_MSG = "last_sync_msg";
    private static final String KEY_AUTOSTART_CONFIRMED = "autostart_confirmed";
    private static final String KEY_PARENT_SETTINGS_PASS_UNTIL = "parent_settings_pass_until";
    private static final String KEY_LAST_SERVER_EPOCH_MS = "last_server_epoch_ms";
    private static final String KEY_REMINDER_MILESTONE_MIN = "reminder_milestone_minutes";
    private static final String KEY_LAST_POPUP_DATE = "last_popup_date";
    private static final String KEY_LAST_POPUP_MILESTONE_MIN = "last_popup_milestone_minutes";
    private static final String KEY_SERVER_USAGE_RESET_VER = "server_usage_reset_version";
    private static final String KEY_APPLIED_USAGE_RESET_VER = "applied_usage_reset_version";
    private static final String KEY_SERVER_USAGE_RESET_AT_MS = "server_usage_reset_at_ms";
    private static final String KEY_POMODORO_DATE = "pomodoro_completed_date";
    private static final String KEY_POMODORO_COUNT = "pomodoro_completed_count";
    private static final String KEY_WX_MP_BOUND = "wx_mp_bound";
    private static final String KEY_WX_MP_OPENID = "wx_mp_openid";

    // Fail-safe & offline recovery keys
    private static final String KEY_PENDING_CLIENT_UNLOCK = "pending_client_unlock";
    private static final String KEY_PENDING_UNLOCK_REASON = "pending_client_unlock_reason";
    private static final String KEY_PENDING_UNLOCK_AT_MS = "pending_client_unlock_at_ms";
    private static final String KEY_PENDING_UNLOCK_SIGNATURE = "pending_client_unlock_signature";
    private static final String KEY_RECOVERY_CODES_JSON = "offline_recovery_codes_json";
    private static final String KEY_RECOVERY_CODES_PUSHED = "offline_recovery_codes_pushed";
    private static final String KEY_RECOVERY_CODES_PUSHED_OPENID = "offline_recovery_codes_pushed_openid";

    private static volatile SessionManager instance;
    private final Context appContext;
    private final SharedPreferences prefs;

    // Monotonic server time anchor (immune to system date/time tampering)
    private volatile long syncedServerEpochMs = 0L;
    private volatile long syncedElapsedRealtimeMs = 0L;
    private volatile long passExpireElapsedRealtimeMs = 0L;
    private volatile long lockStartedElapsedMs = 0L;
    private volatile long offlineOrSyncFailSinceElapsedMs = 0L;
    private volatile int consecutive401Count = 0;
    private volatile int consecutiveAppNetBlockStrikes = 0;
    private volatile long firstAppNetBlockStrikeElapsedMs = 0L;

    private SessionManager(Context context) {
        this.appContext = context.getApplicationContext();
        this.prefs = appContext.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE);
        ensureOfflineRecoveryCodesInitialized();
    }

    public static SessionManager getInstance(Context context) {
        if (instance == null) {
            synchronized (SessionManager.class) {
                if (instance == null) {
                    instance = new SessionManager(context);
                }
            }
        }
        return instance;
    }

    public String getServerBaseUrl() {
        String raw = prefs.getString(KEY_BASE_URL, DEFAULT_BASE_URL);
        return normalizeBaseUrl(raw);
    }

    public void setServerBaseUrl(String url) {
        prefs.edit().putString(KEY_BASE_URL, normalizeBaseUrl(url)).apply();
    }

    public static String normalizeBaseUrl(String url) {
        if (url == null) {
            return DEFAULT_BASE_URL;
        }
        String trimmed = url.trim();
        if (trimmed.isEmpty()) {
            return DEFAULT_BASE_URL;
        }
        if (!trimmed.startsWith("http://") && !trimmed.startsWith("https://")) {
            trimmed = "https://" + trimmed;
        }
        while (trimmed.endsWith("/")) {
            trimmed = trimmed.substring(0, trimmed.length() - 1);
        }
        return trimmed;
    }

    /**
     * Returns true when the URL points to a third-party / self-hosted server rather than the official host
     * or local debug loopback addresses.
     */
    public static boolean isCustomServerUrl(String rawUrl) {
        String normalized = normalizeBaseUrl(rawUrl);
        try {
            URL parsed = new URL(normalized);
            String host = parsed.getHost() != null ? parsed.getHost().trim().toLowerCase(Locale.ROOT) : "";
            if (OFFICIAL_HOST.equals(host) || "10.0.2.2".equals(host) || "127.0.0.1".equals(host) || "localhost".equals(host)) {
                return false;
            }
            return !TextUtils.isEmpty(host);
        } catch (Throwable ignored) {
            return !DEFAULT_BASE_URL.equalsIgnoreCase(normalized);
        }
    }

    /**
     * Sanitizes and truncates server-provided lock_reason to at most MAX_LOCK_REASON_LENGTH chars.
     */
    public static String sanitizeLockReason(String raw) {
        if (TextUtils.isEmpty(raw) || "null".equalsIgnoreCase(raw.trim())) {
            return "";
        }
        String cleaned = raw.replace('\r', ' ').replace('\n', ' ').replace('\t', ' ').trim();
        while (cleaned.contains("  ")) {
            cleaned = cleaned.replace("  ", " ");
        }
        if (cleaned.length() > MAX_LOCK_REASON_LENGTH) {
            cleaned = cleaned.substring(0, MAX_LOCK_REASON_LENGTH) + "…";
        }
        return cleaned;
    }

    public static String formatIsoUtcMillis(long epochMs) {
        SimpleDateFormat sdf = new SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'", Locale.US);
        sdf.setTimeZone(TimeZone.getTimeZone("UTC"));
        return sdf.format(new Date(epochMs));
    }

    @SuppressLint("HardwareIds")
    public String getDeviceId() {
        String androidId = Settings.Secure.getString(
                appContext.getContentResolver(),
                Settings.Secure.ANDROID_ID
        );
        if (TextUtils.isEmpty(androidId) || "9774d56d682e549c".equalsIgnoreCase(androidId)) {
            String fallback = prefs.getString(KEY_FALLBACK_DEVICE_UUID, "");
            if (TextUtils.isEmpty(fallback)) {
                fallback = UUID.randomUUID().toString().replace("-", "").substring(0, 16).toUpperCase();
                prefs.edit().putString(KEY_FALLBACK_DEVICE_UUID, fallback).apply();
            }
            androidId = fallback;
        }
        return BuildConfig.DEVICE_ID_PREFIX + androidId.trim().toUpperCase(Locale.ROOT);
    }

    public String getDeviceCode() {
        String dev = Build.DEVICE;
        if (!TextUtils.isEmpty(dev)) {
            return dev;
        }
        return BuildConfig.IS_UNIVERSAL_EDITION ? "android" : "umi";
    }

    public String getDeviceModel() {
        String model = Build.MODEL;
        if (!TextUtils.isEmpty(model)) {
            return model;
        }
        return BuildConfig.IS_UNIVERSAL_EDITION ? "Android Device" : "Mi 10";
    }

    public String getDeviceName() {
        String code = getDeviceCode();
        if ("umi".equalsIgnoreCase(code)) {
            return "小米 10 5G (umi)";
        }
        String brand = normalizeBrandLabel(Build.BRAND);
        String model = getDeviceModel();
        String baseName = model;
        if (!TextUtils.isEmpty(brand) && !model.toLowerCase(Locale.ROOT).startsWith(brand.toLowerCase(Locale.ROOT))) {
            baseName = brand + " " + model;
        }
        if (!TextUtils.isEmpty(code) && !code.equalsIgnoreCase(model)) {
            return baseName + " (" + code + ")";
        }
        return baseName;
    }

    private static String normalizeBrandLabel(String rawBrand) {
        if (TextUtils.isEmpty(rawBrand)) {
            return "";
        }
        String lower = rawBrand.trim().toLowerCase(Locale.ROOT);
        if ("xiaomi".equals(lower)) return "Xiaomi";
        if ("redmi".equals(lower)) return "Redmi";
        if ("poco".equals(lower)) return "POCO";
        if ("huawei".equals(lower)) return "HUAWEI";
        if ("honor".equals(lower)) return "HONOR";
        if ("oppo".equals(lower)) return "OPPO";
        if ("oneplus".equals(lower)) return "OnePlus";
        if ("realme".equals(lower)) return "realme";
        if ("vivo".equals(lower)) return "vivo";
        if ("iqoo".equals(lower)) return "iQOO";
        if ("samsung".equals(lower)) return "Samsung";
        if ("google".equals(lower)) return "Google";
        if ("meizu".equals(lower)) return "Meizu";
        if ("motorola".equals(lower)) return "Motorola";
        return Character.toUpperCase(lower.charAt(0)) + lower.substring(1);
    }

    public String getSystemProperty(String key) {
        try {
            @SuppressLint("PrivateApi")
            Class<?> spClass = Class.forName("android.os.SystemProperties");
            Method getMethod = spClass.getMethod("get", String.class, String.class);
            Object val = getMethod.invoke(null, key, "");
            return val != null ? val.toString().trim() : "";
        } catch (Throwable ignored) {
            return "";
        }
    }

    public String getOsVersion() {
        String miOs = getSystemProperty("ro.mi.os.version.name");
        String miuiVer = getSystemProperty("ro.miui.ui.version.name");
        String androidRel = TextUtils.isEmpty(Build.VERSION.RELEASE) ? "13" : Build.VERSION.RELEASE;
        if (!TextUtils.isEmpty(miOs)) {
            if (miOs.toUpperCase(Locale.ROOT).contains("OS1") || miOs.toUpperCase(Locale.ROOT).contains("V816")) {
                return "HyperOS 1.0 (" + miOs + " / Android " + androidRel + ")";
            }
            return "HyperOS (" + miOs + " / Android " + androidRel + ")";
        }
        if (!TextUtils.isEmpty(miuiVer)) {
            String upper = miuiVer.toUpperCase(Locale.ROOT);
            if (upper.contains("V816")) {
                return "HyperOS 1.0 (" + miuiVer + " / Android " + androidRel + ")";
            }
            if (upper.startsWith("V125")) {
                return "MIUI 12.5 (" + miuiVer + " / Android " + androidRel + ")";
            }
            return "MIUI " + miuiVer + " (Android " + androidRel + ")";
        }

        // HarmonyOS (Huawei)
        String harmonyVer = getSystemProperty("hw_sc.build.platform.version");
        if (!TextUtils.isEmpty(harmonyVer)) {
            return "HarmonyOS " + harmonyVer + " (Android " + androidRel + ")";
        }

        // MagicOS (Honor)
        String magicVer = getSystemProperty("ro.build.version.magic");
        if (!TextUtils.isEmpty(magicVer)) {
            return "MagicOS " + magicVer + " (Android " + androidRel + ")";
        }

        // EMUI (Huawei)
        String emuiVer = getSystemProperty("ro.build.version.emui");
        if (!TextUtils.isEmpty(emuiVer)) {
            String cleaned = emuiVer.replace("EmotionUI_", "EMUI ");
            if (!cleaned.toUpperCase(Locale.ROOT).contains("EMUI")) {
                cleaned = "EMUI " + cleaned;
            }
            return cleaned + " (Android " + androidRel + ")";
        }

        // ColorOS / OxygenOS / RealmeUI (OPPO / OnePlus / realme)
        String oplusRom = getSystemProperty("ro.build.version.oplusrom");
        if (!TextUtils.isEmpty(oplusRom)) {
            String brand = Build.BRAND != null ? Build.BRAND.toLowerCase(Locale.ROOT) : "";
            String romName = brand.contains("oneplus") ? "OxygenOS" : (brand.contains("realme") ? "realme UI" : "ColorOS");
            return romName + " " + oplusRom + " (Android " + androidRel + ")";
        }
        String oppoRom = getSystemProperty("ro.build.version.opporom");
        if (!TextUtils.isEmpty(oppoRom)) {
            return "ColorOS " + oppoRom + " (Android " + androidRel + ")";
        }
        String oxygenVer = getSystemProperty("ro.oxygen.version");
        if (!TextUtils.isEmpty(oxygenVer)) {
            return "OxygenOS " + oxygenVer + " (Android " + androidRel + ")";
        }

        // OriginOS / FuntouchOS (vivo / iQOO)
        String vivoDisplay = getSystemProperty("ro.vivo.os.build.display.id");
        if (!TextUtils.isEmpty(vivoDisplay)) {
            return vivoDisplay + " (Android " + androidRel + ")";
        }
        String vivoVer = getSystemProperty("ro.vivo.os.version");
        if (!TextUtils.isEmpty(vivoVer)) {
            return "FuntouchOS " + vivoVer + " (Android " + androidRel + ")";
        }

        // Samsung One UI
        String oneUiVer = getSystemProperty("ro.build.version.oneui");
        String manufacturer = Build.MANUFACTURER != null ? Build.MANUFACTURER.toLowerCase(Locale.ROOT) : "";
        if (!TextUtils.isEmpty(oneUiVer)) {
            return formatOneUiVersion(oneUiVer) + " (Android " + androidRel + ")";
        }
        if (manufacturer.contains("samsung")) {
            return "One UI (Android " + androidRel + ")";
        }

        // Meizu Flyme
        String displayId = Build.DISPLAY != null ? Build.DISPLAY : "";
        if (displayId.toLowerCase(Locale.ROOT).contains("flyme")) {
            return displayId + " (Android " + androidRel + ")";
        }

        if (!BuildConfig.IS_UNIVERSAL_EDITION) {
            return "HyperOS 1.0 适配 · Android " + androidRel;
        }
        return "Android " + androidRel + " (API " + Build.VERSION.SDK_INT + ")";
    }

    private static String formatOneUiVersion(String raw) {
        try {
            int code = Integer.parseInt(raw.trim());
            if (code >= 10000) {
                int major = code / 10000;
                int minor = (code % 10000) / 100;
                return "One UI " + major + "." + minor;
            }
        } catch (Throwable ignored) {
        }
        return "One UI " + raw;
    }

    public String getDisplayHardwareBanner() {
        String code = getDeviceCode();
        String label = "umi".equalsIgnoreCase(code) ? "小米 10 5G (umi)" : getDeviceName();
        return label + " · " + getOsVersion();
    }

    public void saveLogin(String token, JSONObject user, String expiresAt) {
        SharedPreferences.Editor editor = prefs.edit();
        editor.putString(KEY_TOKEN, token != null ? token : "");
        editor.putString(KEY_EXPIRES_AT, expiresAt != null ? expiresAt : "");
        if (user != null) {
            editor.putInt(KEY_USER_ID, user.optInt("id", 0));
            editor.putString(KEY_USER_PHONE, user.optString("phone", ""));
            String name = user.optString("name", "");
            if (TextUtils.isEmpty(name)) {
                name = user.optString("nickname", "");
            }
            editor.putString(KEY_USER_NAME, name);
            String wxOpenId = user.optString("wx_openid", "");
            if ("null".equalsIgnoreCase(wxOpenId)) {
                wxOpenId = "";
            }
            boolean wxBound = user.optBoolean("wx_bound", !TextUtils.isEmpty(wxOpenId));
            editor.putBoolean(KEY_WX_MP_BOUND, wxBound);
            editor.putString(KEY_WX_MP_OPENID, wxOpenId);
        }
        editor.apply();
    }

    public boolean isLoggedIn() {
        return !TextUtils.isEmpty(getToken());
    }

    public String getToken() {
        return prefs.getString(KEY_TOKEN, "");
    }

    public int getUserId() {
        return prefs.getInt(KEY_USER_ID, 0);
    }

    public String getUserPhone() {
        return prefs.getString(KEY_USER_PHONE, "");
    }

    public String getUserName() {
        return prefs.getString(KEY_USER_NAME, "");
    }

    public boolean isWxMpBound() {
        return prefs.getBoolean(KEY_WX_MP_BOUND, false);
    }

    public String getWxMpOpenId() {
        return prefs.getString(KEY_WX_MP_OPENID, "");
    }

    public void setWxMpBound(boolean bound, String openId) {
        String clean = (openId != null && !"null".equalsIgnoreCase(openId)) ? openId.trim() : "";
        prefs.edit()
                .putBoolean(KEY_WX_MP_BOUND, bound || !TextUtils.isEmpty(clean))
                .putString(KEY_WX_MP_OPENID, clean)
                .apply();
    }

    public void clearSession() {
        prefs.edit()
                .remove(KEY_TOKEN)
                .remove(KEY_USER_ID)
                .remove(KEY_USER_PHONE)
                .remove(KEY_USER_NAME)
                .remove(KEY_EXPIRES_AT)
                .remove(KEY_CONTROL_URL)
                .remove(KEY_WX_MP_BOUND)
                .remove(KEY_WX_MP_OPENID)
                .putBoolean(KEY_IS_LOCKED, false)
                .putBoolean(KEY_IS_TIME_LIMIT_EXCEEDED, false)
                .putBoolean(KEY_EFFECTIVE_LOCKED, false)
                .putBoolean(KEY_APP_NET_BLOCK_GUARD, false)
                .putInt(KEY_SERVER_TODAY_SCREEN_ON_SECONDS, 0)
                .putString(KEY_LOCK_REASON, "")
                .putString(KEY_APP_RULES_JSON, "{}")
                .remove(KEY_PARENT_SETTINGS_PASS_UNTIL)
                .apply();
        passExpireElapsedRealtimeMs = 0L;
        consecutiveAppNetBlockStrikes = 0;
        firstAppNetBlockStrikeElapsedMs = 0L;
    }

    public synchronized void updatePolicyFromServer(JSONObject data) {
        if (data == null) {
            return;
        }
        boolean isLocked = data.optInt("is_locked", data.optBoolean("is_locked", false) ? 1 : 0) == 1
                || data.optBoolean("is_locked", false);
        boolean timeExceeded = data.optBoolean("is_time_limit_exceeded", false);
        int reminderMilestoneMin = data.optInt("reminder_milestone_minutes", 0);
        String lockReason = sanitizeLockReason(data.optString("lock_reason", ""));
        String lockUntil = data.optString("lock_until", "");
        if ("null".equalsIgnoreCase(lockUntil)) {
            lockUntil = "";
        }
        long parsedLockUntilMs = parseIsoUtcMillis(lockUntil);
        int lockDurationHours = data.optInt("lock_duration_hours", 0);
        int lockRemainingSeconds = data.optInt("lock_remaining_seconds", 0);
        int dailyLimit = data.optInt("daily_limit_minutes", 120);
        int serverTodaySeconds = data.optInt("today_total_seconds", 0);
        int serverTodayScreenOnSeconds = data.optInt("today_screen_on_seconds", 0);
        int serverResetVersion = data.optInt("usage_reset_version", 0);
        long serverResetAtMs = parseIsoUtcMillis(data.optString("usage_reset_at", ""));
        String controlUrl = data.optString("control_url", "");
        String serverTimeIso = data.optString("server_time", "");
        long parsedServerMs = parseIsoUtcMillis(serverTimeIso);
        if (parsedServerMs > 0L) {
            syncedServerEpochMs = parsedServerMs;
            syncedElapsedRealtimeMs = SystemClock.elapsedRealtime();
        }

        long nowMs = getTrustedNowMillis();
        String incomingSig = lockUntil + "|" + lockDurationHours + "|" + lockReason;
        boolean wasLocked = prefs.getBoolean(KEY_IS_LOCKED, false);
        String prevSig = prefs.getString(KEY_LOCK_SIGNATURE, "");
        long lockStartedAtMs = prefs.getLong(KEY_LOCK_STARTED_AT_MS, 0L);
        boolean clearPendingUnlock = false;
        String autoUnlockReason = null;

        if (!isLocked) {
            // Server confirmed unlocked
            lockStartedAtMs = 0L;
            lockStartedElapsedMs = 0L;
            clearPendingUnlock = true;
        } else {
            // Check if server echoed an already-expired lock_until
            if (parsedLockUntilMs > 0L && nowMs >= parsedLockUntilMs) {
                isLocked = false;
                autoUnlockReason = "lock_until_expired";
            } else if (hasPendingClientUnlockSync()
                    && TextUtils.equals(incomingSig, prefs.getString(KEY_PENDING_UNLOCK_SIGNATURE, ""))) {
                // Keep unlocked locally until server processes our pending client auto-unlock
                isLocked = false;
            } else {
                // Active valid lock (or new lock from parent)
                clearPendingUnlock = true;
                if (!wasLocked || lockStartedAtMs <= 0L || !TextUtils.equals(prevSig, incomingSig)) {
                    lockStartedAtMs = nowMs;
                    lockStartedElapsedMs = SystemClock.elapsedRealtime();
                } else if (lockStartedElapsedMs <= 0L) {
                    lockStartedElapsedMs = SystemClock.elapsedRealtime();
                }
                if ((nowMs - lockStartedAtMs) >= MAX_LOCK_DURATION_MS) {
                    isLocked = false;
                    autoUnlockReason = "max_24h_exceeded";
                }
            }
        }

        boolean effectiveLocked = isLocked;

        String appRulesJson = "{}";
        JSONObject rulesObj = data.optJSONObject("app_rules");
        if (rulesObj != null) {
            appRulesJson = rulesObj.toString();
        } else if (data.has("app_rules_json")) {
            String raw = data.optString("app_rules_json", "{}");
            if (!TextUtils.isEmpty(raw) && !"null".equalsIgnoreCase(raw)) {
                appRulesJson = raw;
            }
        }

        SharedPreferences.Editor editor = prefs.edit()
                .putBoolean(KEY_IS_LOCKED, isLocked)
                .putBoolean(KEY_IS_TIME_LIMIT_EXCEEDED, timeExceeded)
                .putBoolean(KEY_EFFECTIVE_LOCKED, effectiveLocked)
                .putInt(KEY_REMINDER_MILESTONE_MIN, reminderMilestoneMin)
                .putString(KEY_LOCK_REASON, lockReason)
                .putString(KEY_LOCK_UNTIL, lockUntil)
                .putLong(KEY_LOCK_UNTIL_MS, parsedLockUntilMs)
                .putLong(KEY_LOCK_STARTED_AT_MS, isLocked ? lockStartedAtMs : 0L)
                .putString(KEY_LOCK_SIGNATURE, incomingSig)
                .putInt(KEY_LOCK_DURATION_HOURS, lockDurationHours)
                .putInt(KEY_LOCK_REMAINING_SECONDS, isLocked ? lockRemainingSeconds : 0)
                .putInt(KEY_DAILY_LIMIT_MINUTES, dailyLimit)
                .putInt(KEY_SERVER_TODAY_SECONDS, serverTodaySeconds)
                .putInt(KEY_SERVER_TODAY_SCREEN_ON_SECONDS, serverTodayScreenOnSeconds)
                .putInt(KEY_SERVER_USAGE_RESET_VER, serverResetVersion)
                .putLong(KEY_SERVER_USAGE_RESET_AT_MS, serverResetAtMs)
                .putString(KEY_APP_RULES_JSON, appRulesJson)
                .putString(KEY_CONTROL_URL, "null".equalsIgnoreCase(controlUrl) ? "" : controlUrl)
                .putLong(KEY_LAST_SYNC_AT, nowMs)
                .putLong(KEY_LAST_SERVER_EPOCH_MS, parsedServerMs > 0L ? parsedServerMs : prefs.getLong(KEY_LAST_SERVER_EPOCH_MS, 0L));

        if (clearPendingUnlock) {
            editor.putBoolean(KEY_PENDING_CLIENT_UNLOCK, false)
                    .remove(KEY_PENDING_UNLOCK_REASON)
                    .remove(KEY_PENDING_UNLOCK_AT_MS)
                    .remove(KEY_PENDING_UNLOCK_SIGNATURE);
        }

        // 若家长在网页端将今日总可用量调高至超过当前已用时长（或设为不限时），重置已弹窗阶梯记录
        if (dailyLimit <= 0 || serverTodaySeconds < dailyLimit * 60) {
            editor.putInt(KEY_LAST_POPUP_MILESTONE_MIN, 0);
        }
        editor.apply();

        if (!TextUtils.isEmpty(autoUnlockReason)) {
            triggerLocalAutoUnlock(autoUnlockReason);
        }
    }

    private static long parseIsoUtcMillis(String iso) {
        if (TextUtils.isEmpty(iso) || "null".equalsIgnoreCase(iso)) {
            return 0L;
        }
        try {
            String s = iso.trim();
            String pattern = s.contains(".") ? "yyyy-MM-dd'T'HH:mm:ss.SSS'Z'" : "yyyy-MM-dd'T'HH:mm:ss'Z'";
            if (s.contains(".") && s.endsWith("Z")) {
                int dot = s.indexOf('.');
                String frac = s.substring(dot + 1, s.length() - 1);
                if (frac.length() > 3) {
                    frac = frac.substring(0, 3);
                } else {
                    while (frac.length() < 3) {
                        frac = frac + "0";
                    }
                }
                s = s.substring(0, dot + 1) + frac + "Z";
            }
            SimpleDateFormat sdf = new SimpleDateFormat(pattern, Locale.US);
            sdf.setTimeZone(TimeZone.getTimeZone("UTC"));
            Date d = sdf.parse(s);
            return d != null ? d.getTime() : 0L;
        } catch (Throwable ignored) {
            return 0L;
        }
    }

    /**
     * Returns trusted epoch millis anchored to server_time + monotonic elapsedRealtime(),
     * preventing quota reset or pass extension via manual system clock changes.
     */
    public long getTrustedNowMillis() {
        long srvMs = syncedServerEpochMs;
        long srvElapsed = syncedElapsedRealtimeMs;
        long nowElapsed = SystemClock.elapsedRealtime();
        if (srvMs > 0L && srvElapsed > 0L && nowElapsed >= srvElapsed) {
            return srvMs + (nowElapsed - srvElapsed);
        }
        long lastKnownSrv = prefs.getLong(KEY_LAST_SERVER_EPOCH_MS, 0L);
        long sysNow = System.currentTimeMillis();
        // If offline after reboot and system clock was rolled backward, never go earlier than last known server time
        return lastKnownSrv > 0L ? Math.max(sysNow, lastKnownSrv) : sysNow;
    }

    public boolean isLocked() {
        checkAndApplyAutoUnlockIfExpired();
        return prefs.getBoolean(KEY_IS_LOCKED, false);
    }

    public synchronized void setLocked(boolean locked) {
        SharedPreferences.Editor editor = prefs.edit()
                .putBoolean(KEY_IS_LOCKED, locked)
                .putBoolean(KEY_EFFECTIVE_LOCKED, locked);
        if (!locked) {
            editor.putLong(KEY_LOCK_STARTED_AT_MS, 0L)
                    .putInt(KEY_LOCK_REMAINING_SECONDS, 0);
            lockStartedElapsedMs = 0L;
        } else if (prefs.getLong(KEY_LOCK_STARTED_AT_MS, 0L) <= 0L) {
            editor.putLong(KEY_LOCK_STARTED_AT_MS, getTrustedNowMillis());
            lockStartedElapsedMs = SystemClock.elapsedRealtime();
        }
        editor.apply();
    }

    /**
     * Enforces local fail-safe auto-unlock:
     * 1) lock_until expired (even while offline)
     * 2) Hard 24-hour maximum lock cap
     * 3) Consecutive HTTP 401 circuit breaker
     */
    public synchronized boolean checkAndApplyAutoUnlockIfExpired() {
        if (!prefs.getBoolean(KEY_IS_LOCKED, false)) {
            return false;
        }
        long nowMs = getTrustedNowMillis();
        long lockUntilMs = prefs.getLong(KEY_LOCK_UNTIL_MS, 0L);
        if (lockUntilMs <= 0L) {
            lockUntilMs = parseIsoUtcMillis(prefs.getString(KEY_LOCK_UNTIL, ""));
        }
        if (lockUntilMs > 0L && nowMs >= lockUntilMs) {
            triggerLocalAutoUnlock("lock_until_expired");
            return true;
        }
        long lockStartedAtMs = prefs.getLong(KEY_LOCK_STARTED_AT_MS, 0L);
        if (lockStartedAtMs > 0L && (nowMs - lockStartedAtMs) >= MAX_LOCK_DURATION_MS) {
            triggerLocalAutoUnlock("max_24h_exceeded");
            return true;
        }
        if (lockStartedElapsedMs > 0L && (SystemClock.elapsedRealtime() - lockStartedElapsedMs) >= MAX_LOCK_DURATION_MS) {
            triggerLocalAutoUnlock("max_24h_exceeded");
            return true;
        }
        if (consecutive401Count >= CONSECUTIVE_401_UNLOCK_THRESHOLD) {
            triggerLocalAutoUnlock("auth_401_circuit_breaker");
            return true;
        }
        return false;
    }

    public synchronized void triggerLocalAutoUnlock(String reason) {
        long nowMs = getTrustedNowMillis();
        String sig = prefs.getString(KEY_LOCK_SIGNATURE, "");
        lockStartedElapsedMs = 0L;
        prefs.edit()
                .putBoolean(KEY_IS_LOCKED, false)
                .putBoolean(KEY_EFFECTIVE_LOCKED, false)
                .putInt(KEY_LOCK_REMAINING_SECONDS, 0)
                .putLong(KEY_LOCK_STARTED_AT_MS, 0L)
                .putBoolean(KEY_PENDING_CLIENT_UNLOCK, true)
                .putString(KEY_PENDING_UNLOCK_REASON, reason != null ? reason : "client_auto_unlock")
                .putLong(KEY_PENDING_UNLOCK_AT_MS, nowMs)
                .putString(KEY_PENDING_UNLOCK_SIGNATURE, sig)
                .apply();
    }

    public boolean hasPendingClientUnlockSync() {
        return prefs.getBoolean(KEY_PENDING_CLIENT_UNLOCK, false);
    }

    public String getPendingUnlockReason() {
        return prefs.getString(KEY_PENDING_UNLOCK_REASON, "");
    }

    public long getPendingUnlockAtMs() {
        return prefs.getLong(KEY_PENDING_UNLOCK_AT_MS, 0L);
    }

    public void clearPendingClientUnlockSync() {
        prefs.edit()
                .putBoolean(KEY_PENDING_CLIENT_UNLOCK, false)
                .remove(KEY_PENDING_UNLOCK_REASON)
                .remove(KEY_PENDING_UNLOCK_AT_MS)
                .remove(KEY_PENDING_UNLOCK_SIGNATURE)
                .apply();
    }

    // ---- Network & 401 circuit breaker tracking ----

    public void recordSyncSuccess() {
        offlineOrSyncFailSinceElapsedMs = 0L;
        consecutive401Count = 0;
        clearAppNetworkBlockGuard();
    }

    public void recordSyncFailure(boolean unauthorized) {
        if (offlineOrSyncFailSinceElapsedMs == 0L) {
            offlineOrSyncFailSinceElapsedMs = SystemClock.elapsedRealtime();
        }
        if (unauthorized) {
            consecutive401Count++;
            checkAndApplyAutoUnlockIfExpired();
        }
    }

    public synchronized void clearAppNetworkBlockGuard() {
        consecutiveAppNetBlockStrikes = 0;
        firstAppNetBlockStrikeElapsedMs = 0L;
        if (prefs.getBoolean(KEY_APP_NET_BLOCK_GUARD, false)) {
            prefs.edit().putBoolean(KEY_APP_NET_BLOCK_GUARD, false).apply();
        }
    }

    /**
     * Evaluates dual-probe result after a failed sync to distinguish genuine per-app firewall blocking
     * (system reports VALIDATED internet, yet this app cannot reach either our server or public 204 endpoints)
     * from genuine device-offline states or temporary server outages (zero false locks).
     */
    public synchronized boolean recordAppNetworkBlockProbeResult(boolean systemValidated, boolean publicProbeReachable, int httpCode) {
        // Reached our server at HTTP layer (even 401/5xx) or reached public HTTPS 204 -> app is NOT network-blocked
        if (httpCode > 0 || publicProbeReachable) {
            clearAppNetworkBlockGuard();
            return false;
        }
        // Device itself is genuinely offline / captive portal / airplane mode -> do not increment strike count
        if (!systemValidated) {
            return isAppNetworkBlockedGuardActive();
        }
        long now = SystemClock.elapsedRealtime();
        if (firstAppNetBlockStrikeElapsedMs == 0L) {
            firstAppNetBlockStrikeElapsedMs = now;
        }
        consecutiveAppNetBlockStrikes++;
        if (consecutiveAppNetBlockStrikes >= APP_NET_BLOCK_STRIKE_THRESHOLD
                && (now - firstAppNetBlockStrikeElapsedMs) >= APP_NET_BLOCK_MIN_DURATION_MS) {
            if (!prefs.getBoolean(KEY_APP_NET_BLOCK_GUARD, false)) {
                prefs.edit().putBoolean(KEY_APP_NET_BLOCK_GUARD, true).apply();
            }
            return true;
        }
        return isAppNetworkBlockedGuardActive();
    }

    public boolean isAppNetworkBlockedGuardActive() {
        return prefs.getBoolean(KEY_APP_NET_BLOCK_GUARD, false);
    }

    /**
     * Returns true ONLY when Android's ConnectivityManager confirms an active real network
     * (Wi-Fi / Cellular / Ethernet) with both INTERNET and VALIDATED capabilities.
     */
    public boolean isSystemNetworkValidated() {
        try {
            ConnectivityManager cm = (ConnectivityManager) appContext.getSystemService(Context.CONNECTIVITY_SERVICE);
            if (cm == null) {
                return false;
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                Network active = cm.getActiveNetwork();
                if (active == null) {
                    return false;
                }
                NetworkCapabilities caps = cm.getNetworkCapabilities(active);
                if (caps == null) {
                    return false;
                }
                boolean realTransport = caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)
                        || caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR)
                        || caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET);
                return realTransport
                        && caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                        && caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED);
            }
            return false;
        } catch (Throwable ignored) {
            return false;
        }
    }

    public void noteNetworkConnectivity(boolean connected) {
        if (!connected && offlineOrSyncFailSinceElapsedMs == 0L) {
            offlineOrSyncFailSinceElapsedMs = SystemClock.elapsedRealtime();
        }
    }

    public boolean isNetworkAvailable() {
        try {
            ConnectivityManager cm = (ConnectivityManager) appContext.getSystemService(Context.CONNECTIVITY_SERVICE);
            if (cm == null) {
                return true;
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                Network active = cm.getActiveNetwork();
                if (active == null) {
                    return false;
                }
                NetworkCapabilities caps = cm.getNetworkCapabilities(active);
                return caps != null && caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET);
            } else {
                NetworkInfo info = cm.getActiveNetworkInfo();
                return info != null && info.isConnected();
            }
        } catch (Throwable ignored) {
            return true;
        }
    }

    /**
     * Relaxes notification shade dismissal after 5+ minutes offline or failing to reach server,
     * allowing parents/users to pull down quick settings and reconnect Wi-Fi/cellular.
     */
    public boolean shouldRelaxNotificationShadeForNetwork() {
        noteNetworkConnectivity(isNetworkAvailable());
        long since = offlineOrSyncFailSinceElapsedMs;
        return since > 0L && (SystemClock.elapsedRealtime() - since) >= OFFLINE_SHADE_RELAX_MS;
    }

    // ---- One-time Offline Recovery Codes (generated on install, invalidated on use) ----

    private synchronized void ensureOfflineRecoveryCodesInitialized() {
        String existing = prefs.getString(KEY_RECOVERY_CODES_JSON, "");
        if (!TextUtils.isEmpty(existing)) {
            try {
                JSONArray arr = new JSONArray(existing);
                if (arr.length() > 0) {
                    return;
                }
            } catch (Throwable ignored) {
            }
        }
        SecureRandom rng = new SecureRandom();
        Set<String> generated = new HashSet<>();
        JSONArray arr = new JSONArray();
        while (generated.size() < RECOVERY_CODE_COUNT) {
            int val = 10000000 + rng.nextInt(90000000);
            String code = String.valueOf(val);
            if (generated.add(code)) {
                JSONObject item = new JSONObject();
                try {
                    item.put("code", code);
                    item.put("used", false);
                    item.put("used_at", "");
                    arr.put(item);
                } catch (JSONException ignored) {
                }
            }
        }
        prefs.edit()
                .putString(KEY_RECOVERY_CODES_JSON, arr.toString())
                .putBoolean(KEY_RECOVERY_CODES_PUSHED, false)
                .remove(KEY_RECOVERY_CODES_PUSHED_OPENID)
                .apply();
    }

    public synchronized JSONArray getUnusedRecoveryCodesArray() {
        ensureOfflineRecoveryCodesInitialized();
        JSONArray result = new JSONArray();
        try {
            JSONArray arr = new JSONArray(prefs.getString(KEY_RECOVERY_CODES_JSON, "[]"));
            for (int i = 0; i < arr.length(); i++) {
                JSONObject item = arr.optJSONObject(i);
                if (item != null && !item.optBoolean("used", false)) {
                    String c = item.optString("code", "");
                    if (!TextUtils.isEmpty(c)) {
                        result.put(c);
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        return result;
    }

    public synchronized int getRemainingRecoveryCodeCount() {
        return getUnusedRecoveryCodesArray().length();
    }

    /**
     * Validates and consumes a one-time 8-digit offline recovery code.
     * Upon match, immediately invalidates the code, unlocks the device, grants a 3-minute settings pass,
     * and queues a sync notification back to the server.
     */
    public synchronized boolean consumeOfflineRecoveryCode(String rawInput) {
        if (TextUtils.isEmpty(rawInput)) {
            return false;
        }
        String candidate = rawInput.trim();
        if (candidate.length() != 8) {
            return false;
        }
        ensureOfflineRecoveryCodesInitialized();
        try {
            JSONArray arr = new JSONArray(prefs.getString(KEY_RECOVERY_CODES_JSON, "[]"));
            for (int i = 0; i < arr.length(); i++) {
                JSONObject item = arr.optJSONObject(i);
                if (item != null && !item.optBoolean("used", false)
                        && candidate.equals(item.optString("code", ""))) {
                    item.put("used", true);
                    item.put("used_at", formatIsoUtcMillis(getTrustedNowMillis()));
                    prefs.edit().putString(KEY_RECOVERY_CODES_JSON, arr.toString()).apply();
                    triggerLocalAutoUnlock("offline_recovery_code");
                    clearAppNetworkBlockGuard();
                    grantParentSettingsPass(180_000L);
                    return true;
                }
            }
        } catch (Throwable ignored) {
        }
        return false;
    }

    public boolean needsRecoveryCodesWechatPush() {
        if (!isWxMpBound() || getRemainingRecoveryCodeCount() <= 0) {
            return false;
        }
        boolean pushed = prefs.getBoolean(KEY_RECOVERY_CODES_PUSHED, false);
        String pushedOpenId = prefs.getString(KEY_RECOVERY_CODES_PUSHED_OPENID, "");
        String currentOpenId = getWxMpOpenId();
        return !pushed || (!TextUtils.isEmpty(currentOpenId) && !TextUtils.equals(pushedOpenId, currentOpenId));
    }

    public void markRecoveryCodesPushedToWechat() {
        prefs.edit()
                .putBoolean(KEY_RECOVERY_CODES_PUSHED, true)
                .putString(KEY_RECOVERY_CODES_PUSHED_OPENID, getWxMpOpenId())
                .apply();
    }

    public int getServerReminderMilestoneMinutes() {
        return prefs.getInt(KEY_REMINDER_MILESTONE_MIN, 0);
    }

    public int getLastShownReminderMilestone(String dateStr) {
        if (TextUtils.isEmpty(dateStr)) {
            return 0;
        }
        String savedDate = prefs.getString(KEY_LAST_POPUP_DATE, "");
        if (!dateStr.equals(savedDate)) {
            return 0;
        }
        return prefs.getInt(KEY_LAST_POPUP_MILESTONE_MIN, 0);
    }

    public void markReminderMilestoneShown(String dateStr, int milestoneMinutes) {
        if (TextUtils.isEmpty(dateStr)) {
            return;
        }
        prefs.edit()
                .putString(KEY_LAST_POPUP_DATE, dateStr)
                .putInt(KEY_LAST_POPUP_MILESTONE_MIN, Math.max(0, milestoneMinutes))
                .apply();
    }

    public boolean isTimeLimitExceeded() {
        return prefs.getBoolean(KEY_IS_TIME_LIMIT_EXCEEDED, false);
    }

    public boolean isEffectiveLocked() {
        checkAndApplyAutoUnlockIfExpired();
        return prefs.getBoolean(KEY_EFFECTIVE_LOCKED, false);
    }

    public String getLockReason() {
        return sanitizeLockReason(prefs.getString(KEY_LOCK_REASON, ""));
    }

    public String getLockUntil() {
        return prefs.getString(KEY_LOCK_UNTIL, "");
    }

    public int getLockDurationHours() {
        return prefs.getInt(KEY_LOCK_DURATION_HOURS, 0);
    }

    public int getLockRemainingSeconds() {
        long lockUntilMs = prefs.getLong(KEY_LOCK_UNTIL_MS, 0L);
        if (lockUntilMs > 0L) {
            long remMs = lockUntilMs - getTrustedNowMillis();
            return remMs > 0L ? (int) (remMs / 1000L) : 0;
        }
        return prefs.getInt(KEY_LOCK_REMAINING_SECONDS, 0);
    }

    public int getDailyLimitMinutes() {
        return prefs.getInt(KEY_DAILY_LIMIT_MINUTES, 120);
    }

    public int getServerTodayTotalSeconds() {
        return prefs.getInt(KEY_SERVER_TODAY_SECONDS, 0);
    }

    public int getServerTodayScreenOnSeconds() {
        return prefs.getInt(KEY_SERVER_TODAY_SCREEN_ON_SECONDS, 0);
    }

    public int getServerUsageResetVersion() {
        return prefs.getInt(KEY_SERVER_USAGE_RESET_VER, 0);
    }

    public int getAppliedUsageResetVersion() {
        return prefs.getInt(KEY_APPLIED_USAGE_RESET_VER, 0);
    }

    public long getServerUsageResetAtMs() {
        return prefs.getLong(KEY_SERVER_USAGE_RESET_AT_MS, 0L);
    }

    public void markUsageResetApplied(int version) {
        prefs.edit()
                .putInt(KEY_APPLIED_USAGE_RESET_VER, Math.max(0, version))
                .putInt(KEY_SERVER_TODAY_SECONDS, 0)
                .putInt(KEY_SERVER_TODAY_SCREEN_ON_SECONDS, 0)
                .apply();
    }

    public int getTodayPomodoroCount(String dateStr) {
        if (TextUtils.isEmpty(dateStr)) {
            return 0;
        }
        String savedDate = prefs.getString(KEY_POMODORO_DATE, "");
        if (!dateStr.equals(savedDate)) {
            return 0;
        }
        return prefs.getInt(KEY_POMODORO_COUNT, 0);
    }

    public int incrementTodayPomodoroCount(String dateStr) {
        if (TextUtils.isEmpty(dateStr)) {
            return 0;
        }
        int next = getTodayPomodoroCount(dateStr) + 1;
        prefs.edit()
                .putString(KEY_POMODORO_DATE, dateStr)
                .putInt(KEY_POMODORO_COUNT, next)
                .apply();
        return next;
    }

    public JSONObject getAppRules() {
        String raw = prefs.getString(KEY_APP_RULES_JSON, "{}");
        try {
            return new JSONObject(raw);
        } catch (JSONException e) {
            return new JSONObject();
        }
    }

    public String getControlUrl() {
        return prefs.getString(KEY_CONTROL_URL, "");
    }

    public long getLastSyncAt() {
        return prefs.getLong(KEY_LAST_SYNC_AT, 0L);
    }

    public String getLastSyncMessage() {
        return prefs.getString(KEY_LAST_SYNC_MSG, "尚未同步");
    }

    public void setLastSyncMessage(String msg) {
        prefs.edit().putString(KEY_LAST_SYNC_MSG, msg != null ? msg : "").apply();
    }

    public boolean isAutostartConfirmed() {
        return prefs.getBoolean(KEY_AUTOSTART_CONFIRMED, false);
    }

    public void setAutostartConfirmed(boolean confirmed) {
        prefs.edit().putBoolean(KEY_AUTOSTART_CONFIRMED, confirmed).apply();
    }

    public void grantParentSettingsPass(long durationMs) {
        long safeDuration = Math.max(0L, durationMs);
        passExpireElapsedRealtimeMs = SystemClock.elapsedRealtime() + safeDuration;
        long until = getTrustedNowMillis() + safeDuration;
        prefs.edit().putLong(KEY_PARENT_SETTINGS_PASS_UNTIL, until).apply();
    }

    /**
     * Clears short-lived initial setup grace passes (<= 65s) immediately once permission activation finishes,
     * while preserving genuine 3-minute (180s) parent SMS verification passes.
     */
    public void clearSetupPassIfShort() {
        int remSec = getParentSettingsPassRemainingSeconds();
        if (remSec > 0 && remSec <= 65) {
            passExpireElapsedRealtimeMs = 0L;
            prefs.edit().remove(KEY_PARENT_SETTINGS_PASS_UNTIL).apply();
        }
    }

    public boolean hasActiveParentSettingsPass() {
        if (passExpireElapsedRealtimeMs > 0L) {
            return SystemClock.elapsedRealtime() < passExpireElapsedRealtimeMs;
        }
        long until = prefs.getLong(KEY_PARENT_SETTINGS_PASS_UNTIL, 0L);
        long now = getTrustedNowMillis();
        // Guard against corrupted huge future timestamps (> 10 minutes)
        if (until - now > 10 * 60 * 1000L) {
            return false;
        }
        return now < until;
    }

    public int getParentSettingsPassRemainingSeconds() {
        if (passExpireElapsedRealtimeMs > 0L) {
            long rem = passExpireElapsedRealtimeMs - SystemClock.elapsedRealtime();
            return rem > 0L ? (int) Math.ceil(rem / 1000.0) : 0;
        }
        long rem = prefs.getLong(KEY_PARENT_SETTINGS_PASS_UNTIL, 0L) - getTrustedNowMillis();
        if (rem > 10 * 60 * 1000L) {
            return 0;
        }
        return rem > 0L ? (int) Math.ceil(rem / 1000.0) : 0;
    }
}
