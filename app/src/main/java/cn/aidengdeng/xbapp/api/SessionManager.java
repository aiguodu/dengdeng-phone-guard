package cn.aidengdeng.xbapp.api;

import android.annotation.SuppressLint;
import android.content.Context;
import android.content.SharedPreferences;
import android.os.Build;
import android.os.SystemClock;
import android.provider.Settings;
import android.text.TextUtils;

import org.json.JSONException;
import org.json.JSONObject;

import java.lang.reflect.Method;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;
import java.util.TimeZone;
import java.util.UUID;

import cn.aidengdeng.xbapp.BuildConfig;

/**
 * Manages device identity (XB-UMI-/XB-AND- + ANDROID_ID), multi-OEM hardware/OS metadata,
 * configurable server URL, user session token, and synced control policies.
 */
public class SessionManager {
    public static final String DEFAULT_BASE_URL = "https://b.aidengdeng.cn";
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
    private static final String KEY_LOCK_DURATION_HOURS = "lock_duration_hours";
    private static final String KEY_LOCK_REMAINING_SECONDS = "lock_remaining_seconds";
    private static final String KEY_DAILY_LIMIT_MINUTES = "daily_limit_minutes";
    private static final String KEY_SERVER_TODAY_SECONDS = "server_today_total_seconds";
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

    private static volatile SessionManager instance;
    private final Context appContext;
    private final SharedPreferences prefs;

    // Monotonic server time anchor (immune to system date/time tampering)
    private volatile long syncedServerEpochMs = 0L;
    private volatile long syncedElapsedRealtimeMs = 0L;
    private volatile long passExpireElapsedRealtimeMs = 0L;

    private SessionManager(Context context) {
        this.appContext = context.getApplicationContext();
        this.prefs = appContext.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE);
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
                .putString(KEY_LOCK_REASON, "")
                .putString(KEY_APP_RULES_JSON, "{}")
                .remove(KEY_PARENT_SETTINGS_PASS_UNTIL)
                .apply();
        passExpireElapsedRealtimeMs = 0L;
    }

    public void updatePolicyFromServer(JSONObject data) {
        if (data == null) {
            return;
        }
        boolean isLocked = data.optInt("is_locked", data.optBoolean("is_locked", false) ? 1 : 0) == 1
                || data.optBoolean("is_locked", false);
        boolean timeExceeded = data.optBoolean("is_time_limit_exceeded", false);
        // 到达每日设定时长不自动锁定手机，仅当家长/管理员开启锁定 (isLocked) 时锁定
        boolean effectiveLocked = isLocked;
        int reminderMilestoneMin = data.optInt("reminder_milestone_minutes", 0);
        String lockReason = data.optString("lock_reason", "");
        if ("null".equalsIgnoreCase(lockReason)) {
            lockReason = "";
        }
        String lockUntil = data.optString("lock_until", "");
        if ("null".equalsIgnoreCase(lockUntil)) {
            lockUntil = "";
        }
        int lockDurationHours = data.optInt("lock_duration_hours", 0);
        int lockRemainingSeconds = data.optInt("lock_remaining_seconds", 0);
        int dailyLimit = data.optInt("daily_limit_minutes", 120);
        int serverTodaySeconds = data.optInt("today_total_seconds", 0);
        int serverResetVersion = data.optInt("usage_reset_version", 0);
        long serverResetAtMs = parseIsoUtcMillis(data.optString("usage_reset_at", ""));
        String controlUrl = data.optString("control_url", "");
        String serverTimeIso = data.optString("server_time", "");
        long parsedServerMs = parseIsoUtcMillis(serverTimeIso);
        if (parsedServerMs > 0L) {
            syncedServerEpochMs = parsedServerMs;
            syncedElapsedRealtimeMs = SystemClock.elapsedRealtime();
        }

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
                .putInt(KEY_LOCK_DURATION_HOURS, lockDurationHours)
                .putInt(KEY_LOCK_REMAINING_SECONDS, lockRemainingSeconds)
                .putInt(KEY_DAILY_LIMIT_MINUTES, dailyLimit)
                .putInt(KEY_SERVER_TODAY_SECONDS, serverTodaySeconds)
                .putInt(KEY_SERVER_USAGE_RESET_VER, serverResetVersion)
                .putLong(KEY_SERVER_USAGE_RESET_AT_MS, serverResetAtMs)
                .putString(KEY_APP_RULES_JSON, appRulesJson)
                .putString(KEY_CONTROL_URL, "null".equalsIgnoreCase(controlUrl) ? "" : controlUrl)
                .putLong(KEY_LAST_SYNC_AT, getTrustedNowMillis())
                .putLong(KEY_LAST_SERVER_EPOCH_MS, parsedServerMs > 0L ? parsedServerMs : prefs.getLong(KEY_LAST_SERVER_EPOCH_MS, 0L));

        // 若家长在网页端将今日总可用量调高至超过当前已用时长（或设为不限时），重置已弹窗阶梯记录
        if (dailyLimit <= 0 || serverTodaySeconds < dailyLimit * 60) {
            editor.putInt(KEY_LAST_POPUP_MILESTONE_MIN, 0);
        }
        editor.apply();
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
        return prefs.getBoolean(KEY_IS_LOCKED, false);
    }

    public void setLocked(boolean locked) {
        prefs.edit()
                .putBoolean(KEY_IS_LOCKED, locked)
                .putBoolean(KEY_EFFECTIVE_LOCKED, locked)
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
        return prefs.getBoolean(KEY_EFFECTIVE_LOCKED, false);
    }

    public String getLockReason() {
        return prefs.getString(KEY_LOCK_REASON, "");
    }

    public String getLockUntil() {
        return prefs.getString(KEY_LOCK_UNTIL, "");
    }

    public int getLockDurationHours() {
        return prefs.getInt(KEY_LOCK_DURATION_HOURS, 0);
    }

    public int getLockRemainingSeconds() {
        return prefs.getInt(KEY_LOCK_REMAINING_SECONDS, 0);
    }

    public int getDailyLimitMinutes() {
        return prefs.getInt(KEY_DAILY_LIMIT_MINUTES, 120);
    }

    public int getServerTodayTotalSeconds() {
        return prefs.getInt(KEY_SERVER_TODAY_SECONDS, 0);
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
