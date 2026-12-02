package cn.aidengdeng.xbapp.service;

import android.app.KeyguardManager;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.os.Build;
import android.os.IBinder;
import android.os.PowerManager;

import org.json.JSONObject;

import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

import cn.aidengdeng.xbapp.BuildConfig;
import cn.aidengdeng.xbapp.R;
import cn.aidengdeng.xbapp.api.ApiClient;
import cn.aidengdeng.xbapp.api.SessionManager;
import cn.aidengdeng.xbapp.helper.HyperOsAdaptationHelper;
import cn.aidengdeng.xbapp.tracker.UsageTracker;
import cn.aidengdeng.xbapp.ui.MainActivity;

/**
 * Persistent foreground service syncing device status & usage every 15s with DengDeng Cloud API
 * and refreshing AppControlAccessibilityService policy overlay state.
 */
public class MonitorForegroundService extends Service {
    public static final String ACTION_SYNC_NOW = "cn.aidengdeng.xbapp.ACTION_SYNC_NOW";
    public static final String ACTION_SYNC_UPDATED = "cn.aidengdeng.xbapp.ACTION_SYNC_UPDATED";
    private static final String CHANNEL_ID = "xbapp_monitor_channel";
    private static final int NOTIFICATION_ID = 10086;
    private static final long SYNC_INTERVAL_SECONDS = 15L;

    private ScheduledExecutorService scheduler;
    private SessionManager session;
    private ApiClient apiClient;
    private UsageTracker usageTracker;

    public static void start(Context context) {
        Intent intent = new Intent(context, MonitorForegroundService.class);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            context.startForegroundService(intent);
        } else {
            context.startService(intent);
        }
    }

    public static void requestImmediateSync(Context context) {
        Intent intent = new Intent(context, MonitorForegroundService.class);
        intent.setAction(ACTION_SYNC_NOW);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            context.startForegroundService(intent);
        } else {
            context.startService(intent);
        }
    }

    @Override
    public void onCreate() {
        super.onCreate();
        session = SessionManager.getInstance(this);
        apiClient = new ApiClient(this);
        usageTracker = UsageTracker.getInstance(this);

        ensureNotificationChannel();
        String bootNotice = BuildConfig.IS_UNIVERSAL_EDITION
                ? ("正在守护 " + session.getDisplayHardwareBanner())
                : "正在守护小米 10 (umi) · HyperOS 1.0";
        startForeground(NOTIFICATION_ID, buildNotification(bootNotice));

        scheduler = Executors.newSingleThreadScheduledExecutor();
        scheduler.scheduleWithFixedDelay(new Runnable() {
            @Override
            public void run() {
                performSyncOnce();
            }
        }, 1L, SYNC_INTERVAL_SECONDS, TimeUnit.SECONDS);
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent != null && ACTION_SYNC_NOW.equals(intent.getAction()) && scheduler != null) {
            scheduler.execute(new Runnable() {
                @Override
                public void run() {
                    performSyncOnce();
                }
            });
        }
        return START_STICKY;
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    @Override
    public void onDestroy() {
        if (scheduler != null) {
            scheduler.shutdownNow();
            scheduler = null;
        }
        super.onDestroy();
    }

    private void performSyncOnce() {
        if (session == null || !session.isLoggedIn()) {
            return;
        }
        try {
            session.noteNetworkConnectivity(session.isNetworkAvailable());
            if (session.checkAndApplyAutoUnlockIfExpired()) {
                AppControlAccessibilityService.refreshFromService();
            }

            PowerManager pm = (PowerManager) getSystemService(POWER_SERVICE);
            KeyguardManager km = (KeyguardManager) getSystemService(KEYGUARD_SERVICE);
            boolean unlockedInteractive = (pm == null || pm.isInteractive())
                    && (km == null || (!km.isKeyguardLocked() && !km.isDeviceLocked()));
            usageTracker.onScreenInteractiveStateChanged(unlockedInteractive);
            usageTracker.calibrateWithUsageStats();

            boolean a11y = HyperOsAdaptationHelper.isAccessibilityEnabled(this);
            boolean usageStats = HyperOsAdaptationHelper.isUsageStatsGranted(this);
            boolean overlay = HyperOsAdaptationHelper.isOverlayAndPopupReady(this);
            boolean autostart = HyperOsAdaptationHelper.isAutostartAndBatteryReady(this);
            int localScreenOnSec = usageTracker.getTodayScreenOnSeconds();

            JSONObject payload = new JSONObject();
            payload.put("device_id", session.getDeviceId());
            payload.put("device_name", session.getDeviceName());
            payload.put("device_model", session.getDeviceModel());
            payload.put("device_code", session.getDeviceCode());
            payload.put("os_version", session.getOsVersion());
            payload.put("accessibility_enabled", a11y ? 1 : 0);
            payload.put("usage_stats_enabled", usageStats ? 1 : 0);
            payload.put("overlay_enabled", overlay ? 1 : 0);
            payload.put("autostart_confirmed", autostart ? 1 : 0);
            payload.put("current_foreground_pkg", usageTracker.getActivePackage());
            payload.put("current_foreground_app", usageTracker.getActiveAppName());
            payload.put("usage_date", usageTracker.getTrustedBeijingDateStr());
            payload.put("usage_reset_version", session.getAppliedUsageResetVersion());
            payload.put("screen_on_seconds", localScreenOnSec);
            payload.put("apps", usageTracker.buildSyncAppsJsonArray());
            payload.put("remaining_recovery_codes", session.getRemainingRecoveryCodeCount());

            if (session.hasPendingClientUnlockSync()) {
                String unlockReason = session.getPendingUnlockReason();
                long unlockAtMs = session.getPendingUnlockAtMs();
                payload.put("client_auto_unlocked", true);
                payload.put("client_unlock_reason", unlockReason);
                payload.put("client_unlocked_at", SessionManager.formatIsoUtcMillis(
                        unlockAtMs > 0L ? unlockAtMs : session.getTrustedNowMillis()));
                payload.put("request_server_unlock", true);
                // Also report to dedicated client-unlock endpoint (gracefully ignored if server uses /sync only)
                apiClient.reportClientAutoUnlock(unlockReason, unlockAtMs);
            }

            ApiClient.ApiResult res = apiClient.syncDevice(payload);
            if (res.success) {
                usageTracker.applyServerResetIfNeeded();
                if (session.needsRecoveryCodesWechatPush()) {
                    apiClient.pushRecoveryCodesToWechat();
                }
                session.setLastSyncMessage("同步正常 · " + usageTracker.getTrustedBeijingTimestampStr().substring(11, 19));
                AppControlAccessibilityService.refreshFromService();

                int usedMin = Math.max(usageTracker.getTodayTotalSeconds(), session.getServerTodayTotalSeconds()) / 60;
                int screenMin = Math.max(Math.max(usageTracker.getTodayScreenOnSeconds(), session.getServerTodayScreenOnSeconds()), usedMin * 60) / 60;
                int limitMin = session.getDailyLimitMinutes();
                String statusText = session.isEffectiveLocked()
                        ? "🔒 已锁定 · APP " + usedMin + "分 / 亮屏 " + screenMin + "分"
                        : "🛡️ 守护中 · APP " + usedMin + (limitMin > 0 ? ("/" + limitMin + "分") : "分") + " · 亮屏 " + screenMin + "分";
                updateNotification(statusText);
            } else {
                session.setLastSyncMessage("同步失败: " + res.message);
                if (session.isAppNetworkBlockedGuardActive()) {
                    updateNotification("⚠️ 检测到守护联网权限被限制，请恢复联网权限");
                    AppControlAccessibilityService.refreshFromService();
                } else if (!session.isLocked()) {
                    AppControlAccessibilityService.refreshFromService();
                }
            }

            Intent broadcast = new Intent(ACTION_SYNC_UPDATED);
            broadcast.setPackage(getPackageName());
            sendBroadcast(broadcast);
        } catch (Throwable t) {
            session.setLastSyncMessage("同步异常: " + t.getMessage());
        }
    }

    private void ensureNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            NotificationChannel channel = new NotificationChannel(
                    CHANNEL_ID,
                    "登登自律管控守护服务",
                    NotificationManager.IMPORTANCE_LOW
            );
            channel.setDescription("每15秒同步一次手机使用时长与家长端管控策略");
            NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
            if (nm != null) {
                nm.createNotificationChannel(channel);
            }
        }
    }

    private Notification buildNotification(String contentText) {
        Intent openIntent = new Intent(this, MainActivity.class);
        openIntent.setFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        int flags = PendingIntent.FLAG_UPDATE_CURRENT;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            flags |= PendingIntent.FLAG_IMMUTABLE;
        }
        PendingIntent pi = PendingIntent.getActivity(this, 0, openIntent, flags);

        Notification.Builder builder = Build.VERSION.SDK_INT >= Build.VERSION_CODES.O
                ? new Notification.Builder(this, CHANNEL_ID)
                : new Notification.Builder(this);

        builder.setSmallIcon(R.drawable.ic_stat_shield)
                .setContentTitle("登登自律管控")
                .setContentText(contentText)
                .setContentIntent(pi)
                .setOngoing(true);
        return builder.build();
    }

    private void updateNotification(String contentText) {
        NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
        if (nm != null) {
            nm.notify(NOTIFICATION_ID, buildNotification(contentText));
        }
    }
}
