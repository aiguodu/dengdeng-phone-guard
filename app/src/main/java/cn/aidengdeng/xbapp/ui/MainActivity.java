package cn.aidengdeng.xbapp.ui;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.DialogInterface;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.PackageManager;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.Typeface;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.text.InputType;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONObject;

import java.io.File;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;

import cn.aidengdeng.xbapp.BuildConfig;
import cn.aidengdeng.xbapp.R;
import cn.aidengdeng.xbapp.api.ApiClient;
import cn.aidengdeng.xbapp.api.SessionManager;
import cn.aidengdeng.xbapp.helper.HyperOsAdaptationHelper;
import cn.aidengdeng.xbapp.service.AppControlAccessibilityService;
import cn.aidengdeng.xbapp.service.MonitorForegroundService;
import cn.aidengdeng.xbapp.tracker.UsageTracker;
import cn.aidengdeng.xbapp.update.AppUpdateManager;

/**
 * Main child control dashboard tailored for Xiaomi 10 5G (umi) · HyperOS 1.0.
 */
public class MainActivity extends Activity {
    private static final int REQ_POST_NOTIFICATIONS = 101;
    private static final int REQ_DEVICE_ADMIN = 102;
    private static final long AUTO_UPDATE_CHECK_INTERVAL_MS = 30L * 60L * 1000L;

    private SessionManager session;
    private ApiClient apiClient;
    private UsageTracker usageTracker;
    private final ExecutorService executor = Executors.newSingleThreadExecutor();
    private final ExecutorService updateExecutor = Executors.newSingleThreadExecutor();
    private final Handler uiHandler = new Handler(Looper.getMainLooper());

    private View cardUpdateBanner;
    private TextView tvUpdateBannerTitle;
    private TextView tvUpdateBannerSub;
    private Button btnUpdateNow;
    private Button btnCheckUpdate;
    private AppUpdateManager.ReleaseInfo availableRelease;
    private long lastAutoUpdateCheckElapsedMs = 0L;
    private boolean updateCheckInFlight = false;
    private boolean updateDownloadInFlight = false;
    private String promptedUpdateVersion = "";
    private File pendingInstallApkFile;
    private AlertDialog updateAvailableDialog;
    private AlertDialog downloadProgressDialog;
    private AtomicBoolean activeDownloadCancelled;

    private TextView tvUserTitle;
    private TextView tvHardwareInfo;
    private TextView tvDeviceMeta;
    private TextView tvSyncStatus;
    private TextView tvLockPill;
    private TextView tvLockReason;
    private TextView tvUsageSummary;
    private ProgressBar progressDailyUsage;

    private TextView tvPermA11yStatus;
    private TextView tvPermUsageStatus;
    private TextView tvPermOverlayStatus;
    private TextView tvPermAutostartStatus;
    private TextView tvPermDeviceAdminStatus;
    private TextView tvPermProgress;
    private TextView tvOemTip;
    private Button btnPermA11y;
    private Button btnPermUsage;
    private Button btnPermOverlay;
    private Button btnPermAutostart;
    private Button btnPermDeviceAdmin;
    private Button btnWechatMpBind;
    private Runnable activeBindPollRunnable;
    private long deviceAdminLaunchElapsedMs = 0L;
    private boolean deviceAdminDirectFailedOrCanceled = false;
    private boolean deviceAdminWaitingFocusLoss = false;
    private boolean deviceAdminLaunchInFlight = false;
    private AlertDialog deviceAdminGuideDialog;
    private final Runnable deviceAdminFallbackWatchdog = new Runnable() {
        @Override
        public void run() {
            if (deviceAdminWaitingFocusLoss && !isFinishing() && !HyperOsAdaptationHelper.isDeviceAdminActive(MainActivity.this)) {
                deviceAdminWaitingFocusLoss = false;
                deviceAdminLaunchInFlight = false;
                deviceAdminDirectFailedOrCanceled = true;
                showDeviceAdminManualGuideDialog();
            }
        }
    };

    private TextView tvAppListHeader;
    private LinearLayout layoutAppList;

    private final BroadcastReceiver syncReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            renderDashboard();
        }
    };

    private final Runnable liveRefreshRunnable = new Runnable() {
        @Override
        public void run() {
            renderDashboard();
            uiHandler.postDelayed(this, 3000L);
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        session = SessionManager.getInstance(this);
        apiClient = new ApiClient(this);
        usageTracker = UsageTracker.getInstance(this);

        if (!session.isLoggedIn()) {
            goToLogin();
            return;
        }

        setContentView(R.layout.activity_main);
        bindViews();
        requestNotificationPermissionIfNeeded();
        MonitorForegroundService.start(this);
        MonitorForegroundService.requestImmediateSync(this);
    }

    @Override
    protected void onStart() {
        super.onStart();
        IntentFilter filter = new IntentFilter(MonitorForegroundService.ACTION_SYNC_UPDATED);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            registerReceiver(syncReceiver, filter, Context.RECEIVER_NOT_EXPORTED);
        } else {
            registerReceiver(syncReceiver, filter);
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (!session.isLoggedIn()) {
            goToLogin();
            return;
        }
        executor.execute(new Runnable() {
            @Override
            public void run() {
                usageTracker.calibrateWithUsageStats();
                runOnUiThread(new Runnable() {
                    @Override
                    public void run() {
                        renderDashboard();
                    }
                });
            }
        });
        refreshWechatMpBindingStatus();
        uiHandler.removeCallbacks(liveRefreshRunnable);
        uiHandler.postDelayed(liveRefreshRunnable, 3000L);

        // Resume APK installation automatically right after user grants "Install unknown apps"
        if (pendingInstallApkFile != null && pendingInstallApkFile.exists()
                && AppUpdateManager.canInstallPackages(this)) {
            File toInstall = pendingInstallApkFile;
            pendingInstallApkFile = null;
            if (!AppUpdateManager.launchApkInstaller(this, toInstall)) {
                Toast.makeText(this, "⚠️ 无法唤起系统安装器，请点击「立即更新」重试", Toast.LENGTH_LONG).show();
            }
        }

        // Throttled automatic GitHub Release update check (every 30m)
        long nowElapsed = SystemClock.elapsedRealtime();
        if (lastAutoUpdateCheckElapsedMs == 0L
                || (nowElapsed - lastAutoUpdateCheckElapsedMs) >= AUTO_UPDATE_CHECK_INTERVAL_MS) {
            checkForAppUpdate(false);
        }

        if (deviceAdminLaunchInFlight) {
            deviceAdminLaunchInFlight = false;
            deviceAdminWaitingFocusLoss = false;
            uiHandler.removeCallbacks(deviceAdminFallbackWatchdog);
            renderPermissionStatuses();
            if (!HyperOsAdaptationHelper.isDeviceAdminActive(this)) {
                deviceAdminDirectFailedOrCanceled = true;
                long elapsed = SystemClock.elapsedRealtime() - deviceAdminLaunchElapsedMs;
                if (elapsed < 3000L) {
                    uiHandler.post(new Runnable() {
                        @Override
                        public void run() {
                            showDeviceAdminManualGuideDialog();
                        }
                    });
                }
            }
        }
    }

    @Override
    protected void onPause() {
        deviceAdminWaitingFocusLoss = false;
        uiHandler.removeCallbacks(deviceAdminFallbackWatchdog);
        uiHandler.removeCallbacks(liveRefreshRunnable);
        super.onPause();
    }

    @Override
    protected void onStop() {
        try {
            unregisterReceiver(syncReceiver);
        } catch (Throwable ignored) {
        }
        super.onStop();
    }

    @Override
    protected void onDestroy() {
        uiHandler.removeCallbacks(deviceAdminFallbackWatchdog);
        if (deviceAdminGuideDialog != null && deviceAdminGuideDialog.isShowing()) {
            try {
                deviceAdminGuideDialog.dismiss();
            } catch (Throwable ignored) {
            }
        }
        if (updateAvailableDialog != null && updateAvailableDialog.isShowing()) {
            try {
                updateAvailableDialog.dismiss();
            } catch (Throwable ignored) {
            }
        }
        if (downloadProgressDialog != null && downloadProgressDialog.isShowing()) {
            try {
                downloadProgressDialog.dismiss();
            } catch (Throwable ignored) {
            }
        }
        if (activeDownloadCancelled != null) {
            activeDownloadCancelled.set(true);
        }
        stopWechatBindPolling();
        executor.shutdownNow();
        updateExecutor.shutdownNow();
        super.onDestroy();
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == REQ_DEVICE_ADMIN) {
            deviceAdminWaitingFocusLoss = false;
            deviceAdminLaunchInFlight = false;
            uiHandler.removeCallbacks(deviceAdminFallbackWatchdog);
            renderPermissionStatuses();
            if (HyperOsAdaptationHelper.isDeviceAdminActive(this)) {
                deviceAdminDirectFailedOrCanceled = false;
                session.clearSetupPassIfShort();
                Toast.makeText(this, "✅ 设备管理器防卸载保护已激活", Toast.LENGTH_SHORT).show();
            } else {
                long elapsed = SystemClock.elapsedRealtime() - deviceAdminLaunchElapsedMs;
                deviceAdminDirectFailedOrCanceled = true;
                if (elapsed < 3000L) {
                    uiHandler.post(new Runnable() {
                        @Override
                        public void run() {
                            showDeviceAdminManualGuideDialog();
                        }
                    });
                } else {
                    Toast.makeText(this,
                            "未完成激活；若系统限制无法直接开启，可再次点击查看手动开启步骤",
                            Toast.LENGTH_LONG).show();
                }
            }
        }
    }

    private void tryLaunchDeviceAdminDirect() {
        uiHandler.removeCallbacks(deviceAdminFallbackWatchdog);
        deviceAdminWaitingFocusLoss = true;
        deviceAdminLaunchInFlight = true;
        deviceAdminLaunchElapsedMs = SystemClock.elapsedRealtime();
        boolean launched = HyperOsAdaptationHelper.launchDeviceAdminActivationForResult(MainActivity.this, REQ_DEVICE_ADMIN);
        if (!launched) {
            deviceAdminWaitingFocusLoss = false;
            deviceAdminLaunchInFlight = false;
            deviceAdminDirectFailedOrCanceled = true;
            showDeviceAdminManualGuideDialog();
        } else {
            uiHandler.postDelayed(deviceAdminFallbackWatchdog, 800L);
        }
    }

    private void showDeviceAdminManualGuideDialog() {
        if (isFinishing()) {
            return;
        }
        if (deviceAdminGuideDialog != null && deviceAdminGuideDialog.isShowing()) {
            return;
        }
        deviceAdminGuideDialog = new AlertDialog.Builder(this)
                .setTitle("🛡️ 手动激活设备管理器（防卸载保护）")
                .setMessage(
                        "如因系统限制无法直接弹出设备管理器激活页，请按以下步骤手动开启：\n\n"
                                + "1. 点击下方「打开系统设置」进入手机设置\n"
                                + "2. 在顶部搜索框搜索「设备管理器」（或「设备管理应用」）\n"
                                + "3. 在列表中找到「登登自律管控」并点击进入\n"
                                + "4. 选择「允许 / 激活」，等待安全倒计时结束后点击「允许 / 保存」即可"
                )
                .setPositiveButton("打开系统设置", new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface dialog, int which) {
                        boolean opened = HyperOsAdaptationHelper.openSystemSettingsForDeviceAdmin(MainActivity.this);
                        if (!opened) {
                            Toast.makeText(MainActivity.this,
                                    "无法自动跳转，请返回桌面手动打开「设置」并搜索「设备管理器」",
                                    Toast.LENGTH_LONG).show();
                        }
                    }
                })
                .setNeutralButton("重试直接弹起", new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface dialog, int which) {
                        tryLaunchDeviceAdminDirect();
                    }
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private void requestNotificationPermissionIfNeeded() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            if (checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
                requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, REQ_POST_NOTIFICATIONS);
            }
        }
    }

    private void bindViews() {
        tvUserTitle = findViewById(R.id.tvUserTitle);
        tvHardwareInfo = findViewById(R.id.tvHardwareInfo);
        tvDeviceMeta = findViewById(R.id.tvDeviceMeta);
        tvSyncStatus = findViewById(R.id.tvSyncStatus);
        tvLockPill = findViewById(R.id.tvLockPill);
        tvLockReason = findViewById(R.id.tvLockReason);
        tvUsageSummary = findViewById(R.id.tvUsageSummary);
        progressDailyUsage = findViewById(R.id.progressDailyUsage);

        tvPermA11yStatus = findViewById(R.id.tvPermA11yStatus);
        tvPermUsageStatus = findViewById(R.id.tvPermUsageStatus);
        tvPermOverlayStatus = findViewById(R.id.tvPermOverlayStatus);
        tvPermAutostartStatus = findViewById(R.id.tvPermAutostartStatus);
        tvPermDeviceAdminStatus = findViewById(R.id.tvPermDeviceAdminStatus);
        tvPermProgress = findViewById(R.id.tvPermProgress);
        tvOemTip = findViewById(R.id.tvOemTip);
        btnPermA11y = findViewById(R.id.btnPermA11y);
        btnPermUsage = findViewById(R.id.btnPermUsage);
        btnPermOverlay = findViewById(R.id.btnPermOverlay);
        btnPermAutostart = findViewById(R.id.btnPermAutostart);
        btnPermDeviceAdmin = findViewById(R.id.btnPermDeviceAdmin);
        btnWechatMpBind = findViewById(R.id.btnWechatMpBind);

        tvAppListHeader = findViewById(R.id.tvAppListHeader);
        layoutAppList = findViewById(R.id.layoutAppList);

        cardUpdateBanner = findViewById(R.id.cardUpdateBanner);
        tvUpdateBannerTitle = findViewById(R.id.tvUpdateBannerTitle);
        tvUpdateBannerSub = findViewById(R.id.tvUpdateBannerSub);
        btnUpdateNow = findViewById(R.id.btnUpdateNow);
        btnCheckUpdate = findViewById(R.id.btnCheckUpdate);

        if (btnCheckUpdate != null) {
            btnCheckUpdate.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    checkForAppUpdate(true);
                }
            });
        }

        if (btnUpdateNow != null) {
            btnUpdateNow.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    if (availableRelease != null) {
                        showUpdateAvailableDialog(availableRelease);
                    } else {
                        checkForAppUpdate(true);
                    }
                }
            });
        }

        findViewById(R.id.btnSettingsUrl).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (HyperOsAdaptationHelper.isAccessibilityEnabled(MainActivity.this)
                        && !session.hasActiveParentSettingsPass()) {
                    Toast.makeText(MainActivity.this,
                            "🔒 守护生效中，修改服务器配置请先点击「📱 短信验证」授权",
                            Toast.LENGTH_LONG).show();
                    return;
                }
                showServerUrlDialog();
            }
        });

        findViewById(R.id.btnSyncNow).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                MonitorForegroundService.requestImmediateSync(MainActivity.this);
                Toast.makeText(MainActivity.this, "已触发立即同步", Toast.LENGTH_SHORT).show();
            }
        });

        findViewById(R.id.btnNotifyParent).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                sendNotifyParentRequest();
            }
        });

        findViewById(R.id.btnParentUnlockLogout).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                showParentPasswordDialog();
            }
        });

        if (btnWechatMpBind != null) {
            btnWechatMpBind.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    showWechatMpBindDialog();
                }
            });
            renderWechatMpButton();
        }

        btnPermA11y.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (HyperOsAdaptationHelper.isAccessibilityEnabled(MainActivity.this)
                        && !session.hasActiveParentSettingsPass()) {
                    Toast.makeText(MainActivity.this,
                            "✅ 无障碍守护已开启；如需修改请先点击上方「📱 短信验证」授权",
                            Toast.LENGTH_LONG).show();
                    return;
                }
                HyperOsAdaptationHelper.openAccessibilitySettings(MainActivity.this);
            }
        });

        btnPermUsage.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (HyperOsAdaptationHelper.isUsageStatsGranted(MainActivity.this)
                        && !session.hasActiveParentSettingsPass()) {
                    Toast.makeText(MainActivity.this,
                            "🔒 应用使用情况访问已授权保护中；如需修改请先点击上方「📱 短信验证」授权",
                            Toast.LENGTH_LONG).show();
                    return;
                }
                HyperOsAdaptationHelper.openUsageStatsSettings(MainActivity.this);
            }
        });

        btnPermOverlay.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (HyperOsAdaptationHelper.isOverlayAndPopupReady(MainActivity.this)
                        && !session.hasActiveParentSettingsPass()) {
                    Toast.makeText(MainActivity.this,
                            "🔒 悬浮窗与后台弹出已就绪保护中；如需修改请先点击上方「📱 短信验证」授权",
                            Toast.LENGTH_LONG).show();
                    return;
                }
                HyperOsAdaptationHelper.openOverlayAndPopupSettings(MainActivity.this);
            }
        });

        btnPermAutostart.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (HyperOsAdaptationHelper.isAutostartAndBatteryReady(MainActivity.this)
                        && !session.hasActiveParentSettingsPass()) {
                    Toast.makeText(MainActivity.this,
                            "🔒 自启动与省电策略已配置保护中；如需修改请先点击上方「📱 短信验证」授权",
                            Toast.LENGTH_LONG).show();
                    return;
                }
                showAutostartGuideAndOpen();
            }
        });

        btnPermDeviceAdmin.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (HyperOsAdaptationHelper.isDeviceAdminActive(MainActivity.this)
                        && !session.hasActiveParentSettingsPass()) {
                    Toast.makeText(MainActivity.this,
                            "✅ 设备管理器已激活保护中；如需停用请先点击上方「📱 短信验证」授权",
                            Toast.LENGTH_LONG).show();
                    return;
                }
                if (!HyperOsAdaptationHelper.isDeviceAdminActive(MainActivity.this)
                        && deviceAdminDirectFailedOrCanceled) {
                    showDeviceAdminManualGuideDialog();
                    return;
                }
                tryLaunchDeviceAdminDirect();
            }
        });
    }

    private void renderDashboard() {
        String name = session.getUserName();
        String phone = session.getUserPhone();
        String userLabel = !TextUtils.isEmpty(name) ? (name + " (" + phone + ")") : phone;
        tvUserTitle.setText("🛡️ " + (TextUtils.isEmpty(userLabel) ? "登登自律管控" : userLabel));
        tvHardwareInfo.setText(session.getDisplayHardwareBanner());
        tvDeviceMeta.setText("v" + BuildConfig.VERSION_NAME + "  ·  设备ID: " + session.getDeviceId() + "  ·  " + session.getServerBaseUrl());
        String syncText = "同步状态: " + session.getLastSyncMessage();
        int passRem = session.getParentSettingsPassRemainingSeconds();
        if (passRem > 0) {
            syncText += "  |  🔓 家长设置已解锁（剩余 " + passRem + " 秒）";
        }
        tvSyncStatus.setText(syncText);

        int todaySeconds = Math.max(usageTracker.getTodayTotalSeconds(), session.getServerTodayTotalSeconds());
        int screenOnSeconds = Math.max(
                Math.max(usageTracker.getTodayScreenOnSeconds(), session.getServerTodayScreenOnSeconds()),
                todaySeconds
        );
        int rawLimitMinutes = session.getDailyLimitMinutes();
        int limitMinutes = rawLimitMinutes > 0 ? rawLimitMinutes : 120;
        boolean locked = session.isLocked();
        boolean netBlocked = session.isAppNetworkBlockedGuardActive();
        boolean exceeded = limitMinutes > 0 && todaySeconds >= limitMinutes * 60;

        if (locked) {
            int lockHours = session.getLockDurationHours();
            int remSec = session.getLockRemainingSeconds();
            tvLockPill.setText(lockHours > 0 ? ("⏳ 管控" + lockHours + "小时中") : "🔒 设备已锁定");
            tvLockPill.setBackgroundResource(R.drawable.bg_pill_red);
            tvLockPill.setTextColor(Color.parseColor("#DC2626"));
            String reason = session.getLockReason();
            if (TextUtils.isEmpty(reason)) {
                reason = "家长已远程开启设备锁定";
            }
            if (lockHours > 0 && remSec > 0) {
                reason += " · 剩余 " + (remSec / 3600) + "小时" + ((remSec % 3600) / 60) + "分（微信页面可随时解开）";
            }
            tvLockReason.setText("锁定原因：" + reason);
            tvLockReason.setTextColor(Color.parseColor("#DC2626"));
            tvLockReason.setVisibility(View.VISIBLE);
        } else if (netBlocked) {
            tvLockPill.setText("📡 联网异常保护");
            tvLockPill.setBackgroundResource(R.drawable.bg_pill_red);
            tvLockPill.setTextColor(Color.parseColor("#DC2626"));
            tvLockReason.setText("检测到手机已联网但守护端被禁用网络，恢复本应用联网权限后将自动解除保护");
            tvLockReason.setTextColor(Color.parseColor("#DC2626"));
            tvLockReason.setVisibility(View.VISIBLE);
        } else if (exceeded) {
            tvLockPill.setText("⏰ 已达设定量·提醒中");
            tvLockPill.setBackgroundResource(R.drawable.bg_pill_red);
            tvLockPill.setTextColor(Color.parseColor("#D97706"));
            tvLockReason.setText("今日已达设定可用时长，每增加30分钟将提醒家长与弹窗提示（未自动锁定）");
            tvLockReason.setTextColor(Color.parseColor("#B45309"));
            tvLockReason.setVisibility(View.VISIBLE);
        } else {
            tvLockPill.setText("✅ 正常使用中");
            tvLockPill.setBackgroundResource(R.drawable.bg_pill_green);
            tvLockPill.setTextColor(Color.parseColor("#16A34A"));
            tvLockReason.setVisibility(View.GONE);
        }

        String usedFormatted = formatDuration(todaySeconds);
        String screenFormatted = formatDuration(screenOnSeconds);
        String limitText = limitMinutes > 0
                ? (limitMinutes % 60 == 0 ? ((limitMinutes / 60) + " 小时") : (limitMinutes + " 分钟"))
                : "不限时";
        tvUsageSummary.setText("今日APP已用：" + usedFormatted + " / " + limitText
                + "\n☀️ 今日亮屏总时长：" + screenFormatted);
        if (limitMinutes > 0) {
            int pct = Math.min(100, Math.round((todaySeconds * 100f) / (limitMinutes * 60f)));
            progressDailyUsage.setProgress(pct);
        } else {
            progressDailyUsage.setProgress(0);
        }

        renderPermissionStatuses();
        renderAppList();
    }

    private void renderPermissionStatuses() {
        boolean a11y = HyperOsAdaptationHelper.isAccessibilityEnabled(this);
        updatePermRow(tvPermA11yStatus, btnPermA11y, a11y,
                "已开启 · 实时守护生效中",
                "未开启 · 请先完成前4项后再最后开启",
                "去开启");

        boolean usage = HyperOsAdaptationHelper.isUsageStatsGranted(this);
        updatePermRow(tvPermUsageStatus, btnPermUsage, usage, "已授权 · 双引擎校准生效", "未授权 · 点击开启使用情况访问", "去授权");

        boolean overlay = HyperOsAdaptationHelper.isOverlayGranted(this);
        boolean bgPopup = HyperOsAdaptationHelper.isXiaomiBackgroundPopupGranted(this);
        boolean overlayReady = overlay && bgPopup;
        String overlayMsg;
        if (BuildConfig.IS_UNIVERSAL_EDITION) {
            overlayMsg = overlayReady
                    ? "已就绪 · 锁屏浮窗与后台弹出已允许"
                    : (!overlay ? "未开启悬浮窗权限 · 点击授权" : "未开启后台弹出界面权限");
        } else {
            overlayMsg = overlayReady
                    ? "已就绪 · 悬浮窗与后台弹出已允许"
                    : (!overlay ? "未开启悬浮窗权限" : "未开启小米后台弹出界面 (10021)");
        }
        updatePermRow(tvPermOverlayStatus, btnPermOverlay, overlayReady, overlayMsg, overlayMsg, "去设置");

        boolean batteryIgnored = HyperOsAdaptationHelper.isIgnoringBatteryOptimizations(this);
        boolean autostartConfirmed = session.isAutostartConfirmed();
        boolean autoReady = batteryIgnored && autostartConfirmed;
        String autoMsg;
        if (BuildConfig.IS_UNIVERSAL_EDITION) {
            autoMsg = autoReady
                    ? "已配置 · 省电无限制 + 后台保活已就绪"
                    : (!batteryIgnored
                    ? "电池策略未设为无限制 · 点击设置"
                    : "请点击进入" + HyperOsAdaptationHelper.getOemDisplayName() + "后台自启动管理开启");
        } else {
            autoMsg = autoReady
                    ? "已配置 · 省电无限制 + 自启动已配置"
                    : (!batteryIgnored ? "省电策略未设为无限制" : "请点击进入小米自启动管理开启");
        }
        updatePermRow(tvPermAutostartStatus, btnPermAutostart, autoReady, autoMsg, autoMsg, "去配置");

        boolean deviceAdminActive = HyperOsAdaptationHelper.isDeviceAdminActive(this);
        updatePermRow(tvPermDeviceAdminStatus, btnPermDeviceAdmin, deviceAdminActive,
                "已激活 · 禁止桌面长按直接卸载",
                "未激活 · 点击激活（若系统限制可按指引手动开启）",
                "去激活");

        if (BuildConfig.IS_UNIVERSAL_EDITION) {
            int readyCount = (a11y ? 1 : 0)
                    + (usage ? 1 : 0)
                    + (overlayReady ? 1 : 0)
                    + (autoReady ? 1 : 0)
                    + (deviceAdminActive ? 1 : 0);
            if (tvPermProgress != null) {
                tvPermProgress.setText("已就绪 " + readyCount + "/5");
                if (readyCount == 5) {
                    tvPermProgress.setBackgroundResource(R.drawable.bg_pill_green);
                    tvPermProgress.setTextColor(Color.parseColor("#16A34A"));
                } else {
                    tvPermProgress.setBackgroundResource(R.drawable.bg_pill_amber);
                    tvPermProgress.setTextColor(Color.parseColor("#D97706"));
                }
            }
            if (tvOemTip != null) {
                if (Build.VERSION.SDK_INT >= 33 && !a11y) {
                    tvOemTip.setText("💡 Android 13+ 开启无障碍如遇「受限设置」灰色提示：请先点「系统应用信息 → 右上角⋮ → 允许受限设置」再开启。");
                } else {
                    tvOemTip.setText("💡 当前已识别为「" + HyperOsAdaptationHelper.getOemDisplayName()
                            + "」设备：" + HyperOsAdaptationHelper.getOemKeepaliveGuideMessage());
                }
            }
        }
    }

    private void updatePermRow(TextView statusTv, Button actionBtn, boolean granted,
                               String okText, String missingText, String actionLabel) {
        if (granted) {
            statusTv.setText("✅ " + okText);
            statusTv.setTextColor(Color.parseColor("#16A34A"));
            actionBtn.setText(session.hasActiveParentSettingsPass() ? "可修改" : "🔒 已就绪");
        } else {
            statusTv.setText("⚠️ " + missingText);
            statusTv.setTextColor(Color.parseColor("#DC2626"));
            actionBtn.setText(actionLabel);
        }
    }

    private void renderAppList() {
        List<UsageTracker.AppUsageItem> items = usageTracker.getTodayAppsSnapshot();
        tvAppListHeader.setText("今日应用使用明细 (" + items.size() + " 款应用)");
        layoutAppList.removeAllViews();

        if (items.isEmpty()) {
            TextView empty = new TextView(this);
            empty.setText("今日暂无应用使用记录，开启无障碍与 UsageStats 后将实时统计。");
            empty.setTextColor(Color.parseColor("#6B7280"));
            empty.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
            layoutAppList.addView(empty);
            return;
        }

        JSONObject rules = session.getAppRules();
        for (UsageTracker.AppUsageItem item : items) {
            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            int padV = dp(8);
            row.setPadding(0, padV, 0, padV);

            LinearLayout left = new LinearLayout(this);
            left.setOrientation(LinearLayout.VERTICAL);
            LinearLayout.LayoutParams leftLp = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
            left.setLayoutParams(leftLp);

            JSONObject rule = rules.optJSONObject(item.packageName);
            boolean disabled = rule != null && rule.optBoolean("disabled", false);
            int appLimitMin = rule != null ? rule.optInt("daily_limit_minutes", rule.optInt("limit_minutes", 0)) : 0;

            String titleText = item.appName;
            if (disabled) {
                titleText += "  [已禁用]";
            } else if (appLimitMin > 0) {
                titleText += "  [限" + appLimitMin + "分]";
            }

            TextView tvName = new TextView(this);
            tvName.setText(titleText);
            tvName.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
            tvName.setTypeface(null, Typeface.BOLD);
            tvName.setTextColor(disabled ? Color.parseColor("#DC2626") : Color.parseColor("#111827"));

            String sub = item.packageName + " · 启动 " + item.launchCount + " 次";
            if (item.blockedCount > 0) {
                sub += " · 拦截 " + item.blockedCount + " 次";
            }
            TextView tvSub = new TextView(this);
            tvSub.setText(sub);
            tvSub.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
            tvSub.setTextColor(Color.parseColor("#6B7280"));

            left.addView(tvName);
            left.addView(tvSub);

            TextView tvTime = new TextView(this);
            tvTime.setText(formatDuration(item.durationSeconds));
            tvTime.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
            tvTime.setTypeface(null, Typeface.BOLD);
            tvTime.setTextColor(Color.parseColor("#2563EB"));

            row.addView(left);
            row.addView(tvTime);
            layoutAppList.addView(row);

            View divider = new View(this);
            divider.setBackgroundColor(Color.parseColor("#F3F4F6"));
            layoutAppList.addView(divider, new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, dp(1)));
        }
    }

    private void showAutostartGuideAndOpen() {
        final boolean batteryAlreadyIgnored = HyperOsAdaptationHelper.isIgnoringBatteryOptimizations(this);
        if (!batteryAlreadyIgnored) {
            HyperOsAdaptationHelper.openBatteryOptimizationRequest(this);
            return;
        }
        final boolean allowEditBattery = session.hasActiveParentSettingsPass();
        if (BuildConfig.IS_UNIVERSAL_EDITION) {
            AlertDialog.Builder builder = new AlertDialog.Builder(this)
                    .setTitle(HyperOsAdaptationHelper.getOemKeepaliveGuideTitle())
                    .setMessage(HyperOsAdaptationHelper.getOemKeepaliveGuideMessage())
                    .setPositiveButton("打开后台自启动管理", new DialogInterface.OnClickListener() {
                        @Override
                        public void onClick(DialogInterface dialog, int which) {
                            HyperOsAdaptationHelper.openOemAutostartSettings(MainActivity.this);
                            renderPermissionStatuses();
                        }
                    })
                    .setNegativeButton("取消", null);
            if (allowEditBattery) {
                builder.setNeutralButton("打开省电设置", new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface dialog, int which) {
                        HyperOsAdaptationHelper.openBatteryOptimizationRequest(MainActivity.this);
                    }
                });
            }
            builder.show();
            return;
        }
        AlertDialog.Builder builder = new AlertDialog.Builder(this)
                .setTitle("HyperOS 1.0 自启动与省电配置")
                .setMessage("小米 10 (umi) 建议同时打开「自启动」开关，并将省电策略设为「无限制」，确保守护服务不被系统清理。")
                .setPositiveButton("打开自启动管理", new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface dialog, int which) {
                        HyperOsAdaptationHelper.openXiaomiAutostartSettings(MainActivity.this);
                        renderPermissionStatuses();
                    }
                })
                .setNegativeButton("取消", null);
        if (allowEditBattery) {
            builder.setNeutralButton("打开省电设置", new DialogInterface.OnClickListener() {
                @Override
                public void onClick(DialogInterface dialog, int which) {
                    HyperOsAdaptationHelper.openBatteryOptimizationRequest(MainActivity.this);
                }
            });
        }
        builder.show();
    }

    private void showServerUrlDialog() {
        final EditText input = new EditText(this);
        input.setText(session.getServerBaseUrl());
        input.setSingleLine(true);
        new AlertDialog.Builder(this)
                .setTitle("服务器地址")
                .setView(input)
                .setPositiveButton("保存并同步", new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface dialog, int which) {
                        confirmAndSaveServerUrl(input.getText().toString());
                    }
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private void confirmAndSaveServerUrl(String rawUrl) {
        final String normalized = SessionManager.normalizeBaseUrl(rawUrl);
        if (!SessionManager.isCustomServerUrl(normalized)) {
            session.setServerBaseUrl(normalized);
            renderDashboard();
            MonitorForegroundService.requestImmediateSync(MainActivity.this);
            return;
        }
        new AlertDialog.Builder(this)
                .setTitle("⚠️ 切换自建 / 第三方服务器安全提醒")
                .setMessage(
                        "您即将把服务器地址切换为非官方域名：\n"
                                + normalized + "\n\n"
                                + "• 该服务器将拥有远程锁定本设备、读取应用使用记录等最高管控权限；\n"
                                + "• 请仅连接您本人部署且完全信任的自建服务端；\n"
                                + "• 切勿听信陌生人指示填入未知服务器地址，以防设备被恶意锁定。"
                )
                .setPositiveButton("确认这是我的服务器并切换", new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface dialog, int which) {
                        session.setServerBaseUrl(normalized);
                        renderDashboard();
                        MonitorForegroundService.requestImmediateSync(MainActivity.this);
                        Toast.makeText(MainActivity.this, "已切换至自建服务器并触发同步", Toast.LENGTH_LONG).show();
                    }
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private void sendNotifyParentRequest() {
        Toast.makeText(this, "正在发送微信通知给家长...", Toast.LENGTH_SHORT).show();
        final String fgPkg = usageTracker.getActivePackage();
        final String fgApp = usageTracker.getActiveAppName();
        final int used = Math.max(usageTracker.getTodayTotalSeconds(), session.getServerTodayTotalSeconds());
        final int limit = session.getDailyLimitMinutes();
        executor.execute(new Runnable() {
            @Override
            public void run() {
                final ApiClient.ApiResult res = apiClient.requestUnlock(
                        "孩子在主界面申请家长查看或调整管控权限", fgPkg, fgApp, used, limit);
                runOnUiThread(new Runnable() {
                    @Override
                    public void run() {
                        Toast.makeText(MainActivity.this,
                                res.success ? "✅ 已向家长微信发送通知" : ("⚠️ " + res.message),
                                Toast.LENGTH_LONG).show();
                    }
                });
            }
        });
    }

    private void showParentPasswordDialog() {
        String phone = session.getUserPhone();
        String maskedPhone = (!TextUtils.isEmpty(phone) && phone.length() >= 7)
                ? phone.substring(0, 3) + "****" + phone.substring(phone.length() - 4)
                : (TextUtils.isEmpty(phone) ? "家长绑定手机" : phone);

        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(18), dp(8), dp(18), 0);

        final TextView tvHint = new TextView(this);
        tvHint.setText("将调用登登云端短信验证服务向 " + maskedPhone + " 发送验证码；断网或异常时也可直接输入 8 位离线应急恢复码（每码仅生效一次）。验证成功后可解锁设备并授予 3 分钟系统设置操作权限。");
        tvHint.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
        tvHint.setTextColor(Color.parseColor("#4B5563"));
        box.addView(tvHint);

        LinearLayout codeRow = new LinearLayout(this);
        codeRow.setOrientation(LinearLayout.HORIZONTAL);
        codeRow.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams rowLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        rowLp.topMargin = dp(10);
        box.addView(codeRow, rowLp);

        final EditText input = new EditText(this);
        input.setHint("输入短信验证码或8位离线应急码");
        input.setInputType(InputType.TYPE_CLASS_NUMBER);
        input.setSingleLine(true);
        codeRow.addView(input, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

        final Button btnSendCode = new Button(this);
        btnSendCode.setText("获取验证码");
        btnSendCode.setAllCaps(false);
        btnSendCode.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        btnSendCode.setTextColor(Color.WHITE);
        btnSendCode.setBackgroundResource(R.drawable.bg_btn_primary);
        LinearLayout.LayoutParams sendLp = new LinearLayout.LayoutParams(dp(96), dp(38));
        sendLp.leftMargin = dp(8);
        codeRow.addView(btnSendCode, sendLp);

        btnSendCode.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                btnSendCode.setEnabled(false);
                btnSendCode.setText("发送中...");
                executor.execute(new Runnable() {
                    @Override
                    public void run() {
                        final ApiClient.ApiResult res = apiClient.sendParentSmsCode();
                        runOnUiThread(new Runnable() {
                            @Override
                            public void run() {
                                if (res.success) {
                                    Toast.makeText(MainActivity.this, "✅ 短信验证码已发送", Toast.LENGTH_SHORT).show();
                                    startDialogCodeCountdown(btnSendCode, 60);
                                } else {
                                    btnSendCode.setEnabled(true);
                                    btnSendCode.setText("获取验证码");
                                    Toast.makeText(MainActivity.this, "⚠️ " + res.message, Toast.LENGTH_LONG).show();
                                }
                            }
                        });
                    }
                });
            }
        });

        new AlertDialog.Builder(this)
                .setTitle("📱 家长短信验证")
                .setView(box)
                .setPositiveButton("验证并解锁/授权设置", new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface dialog, int which) {
                        verifyParentSmsCode(input.getText().toString().trim(), false);
                    }
                })
                .setNeutralButton("验证并退出登录", new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface dialog, int which) {
                        verifyParentSmsCode(input.getText().toString().trim(), true);
                    }
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private void startDialogCodeCountdown(final Button btn, final int sec) {
        if (isFinishing() || isDestroyed()) {
            return;
        }
        if (sec <= 0) {
            btn.setEnabled(true);
            btn.setText("重新获取");
            return;
        }
        btn.setText(sec + "s");
        uiHandler.postDelayed(new Runnable() {
            @Override
            public void run() {
                startDialogCodeCountdown(btn, sec - 1);
            }
        }, 1000L);
    }

    private void verifyParentSmsCode(final String code, final boolean logoutAfter) {
        if (TextUtils.isEmpty(code)) {
            Toast.makeText(this, "请输入短信验证码或8位离线应急码", Toast.LENGTH_SHORT).show();
            return;
        }
        if (code.length() == 8 && session.consumeOfflineRecoveryCode(code)) {
            int left = session.getRemainingRecoveryCodeCount();
            if (logoutAfter) {
                session.clearSession();
                AppControlAccessibilityService.refreshFromService();
                stopService(new Intent(MainActivity.this, MonitorForegroundService.class));
                Toast.makeText(MainActivity.this,
                        "✅ 离线应急恢复码验证成功（已作废，剩余 " + left + " 个），已退出登录",
                        Toast.LENGTH_LONG).show();
                goToLogin();
            } else {
                AppControlAccessibilityService.refreshFromService();
                renderDashboard();
                MonitorForegroundService.requestImmediateSync(MainActivity.this);
                Toast.makeText(MainActivity.this,
                        "✅ 离线应急恢复码验证成功（已作废，剩余 " + left + " 个），已解锁并授权设置 3 分钟",
                        Toast.LENGTH_LONG).show();
            }
            return;
        }
        executor.execute(new Runnable() {
            @Override
            public void run() {
                final ApiClient.ApiResult res = apiClient.verifyParentSmsCode(code, !logoutAfter);
                runOnUiThread(new Runnable() {
                    @Override
                    public void run() {
                        if (res.success) {
                            if (logoutAfter) {
                                session.clearSession();
                                AppControlAccessibilityService.refreshFromService();
                                stopService(new Intent(MainActivity.this, MonitorForegroundService.class));
                                Toast.makeText(MainActivity.this, "已验证家长短信并退出登录", Toast.LENGTH_SHORT).show();
                                goToLogin();
                            } else {
                                AppControlAccessibilityService.refreshFromService();
                                renderDashboard();
                                MonitorForegroundService.requestImmediateSync(MainActivity.this);
                                Toast.makeText(MainActivity.this, "✅ 短信验证成功！已解锁并授权设置 3 分钟", Toast.LENGTH_LONG).show();
                            }
                        } else {
                            Toast.makeText(MainActivity.this, "❌ " + res.message, Toast.LENGTH_LONG).show();
                        }
                    }
                });
            }
        });
    }

    private void stopWechatBindPolling() {
        if (activeBindPollRunnable != null) {
            uiHandler.removeCallbacks(activeBindPollRunnable);
            activeBindPollRunnable = null;
        }
    }

    private void refreshWechatMpBindingStatus() {
        executor.execute(new Runnable() {
            @Override
            public void run() {
                apiClient.getWechatMpInfo();
                if (session.needsRecoveryCodesWechatPush()) {
                    apiClient.pushRecoveryCodesToWechat();
                }
                runOnUiThread(new Runnable() {
                    @Override
                    public void run() {
                        renderWechatMpButton();
                    }
                });
            }
        });
    }

    private void renderWechatMpButton() {
        if (btnWechatMpBind == null) {
            return;
        }
        if (session.isWxMpBound()) {
            btnWechatMpBind.setText("✅ 已绑定「登登集合」服务号（点此查看 / 换绑）");
            btnWechatMpBind.setTextColor(Color.parseColor("#16A34A"));
            btnWechatMpBind.setBackgroundResource(R.drawable.bg_pill_green);
        } else {
            btnWechatMpBind.setText("💬 关注并绑定「登登集合」服务号（未绑定 · 点此扫码）");
            btnWechatMpBind.setTextColor(Color.parseColor("#D97706"));
            btnWechatMpBind.setBackgroundResource(R.drawable.bg_pill_amber);
        }
    }

    private void showWechatMpBindDialog() {
        ScrollView scrollView = new ScrollView(this);
        LinearLayout container = new LinearLayout(this);
        container.setOrientation(LinearLayout.VERTICAL);
        container.setPadding(dp(18), dp(10), dp(18), dp(8));
        scrollView.addView(container);

        final TextView tvStatus = new TextView(this);
        tvStatus.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        tvStatus.setTypeface(null, Typeface.BOLD);
        container.addView(tvStatus);

        final ImageView ivQr = new ImageView(this);
        LinearLayout.LayoutParams qrLp = new LinearLayout.LayoutParams(dp(210), dp(210));
        qrLp.gravity = Gravity.CENTER_HORIZONTAL;
        qrLp.topMargin = dp(12);
        ivQr.setScaleType(ImageView.ScaleType.FIT_CENTER);
        ivQr.setVisibility(View.GONE);
        container.addView(ivQr, qrLp);

        TextView tvGuide = new TextView(this);
        tvGuide.setText(
                "📌 关注绑定服务号入口：\n"
                        + "1. 家长用自己手机微信「扫一扫」上方二维码，关注「登登集合」即可自动绑定；\n"
                        + "2. 也可在「登登AI大屏」关注并绑定您的账户；\n"
                        + "3. 绑定后在公众号发送「孩子手机使用 / 手机时长 / 手机管控 / 查看孩子手机」，随时获取控制页面！"
        );
        tvGuide.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        tvGuide.setTextColor(Color.parseColor("#4B5563"));
        LinearLayout.LayoutParams guideLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        guideLp.topMargin = dp(10);
        container.addView(tvGuide, guideLp);

        LinearLayout actionRow = new LinearLayout(this);
        actionRow.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams rowLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        rowLp.topMargin = dp(12);
        container.addView(actionRow, rowLp);

        final Button btnLoadQr = new Button(this);
        btnLoadQr.setText(session.isWxMpBound() ? "重新扫码换绑" : "获取关注二维码");
        btnLoadQr.setAllCaps(false);
        btnLoadQr.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
        btnLoadQr.setTextColor(Color.WHITE);
        btnLoadQr.setBackgroundResource(R.drawable.bg_btn_primary);
        actionRow.addView(btnLoadQr, new LinearLayout.LayoutParams(0, dp(38), 1f));

        final Button btnRefreshBind = new Button(this);
        btnRefreshBind.setText("刷新绑定状态");
        btnRefreshBind.setAllCaps(false);
        btnRefreshBind.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
        btnRefreshBind.setTextColor(Color.parseColor("#2563EB"));
        btnRefreshBind.setBackgroundResource(R.drawable.bg_btn_secondary);
        LinearLayout.LayoutParams refLp = new LinearLayout.LayoutParams(0, dp(38), 1f);
        refLp.leftMargin = dp(8);
        actionRow.addView(btnRefreshBind, refLp);

        final String[] currentBindToken = new String[]{""};
        final boolean[] dialogOpen = new boolean[]{true};

        final Runnable updateBoundHeader = new Runnable() {
            @Override
            public void run() {
                if (session.isWxMpBound()) {
                    String oid = session.getWxMpOpenId();
                    String masked = (!TextUtils.isEmpty(oid) && oid.length() > 10)
                            ? (oid.substring(0, 6) + "..." + oid.substring(oid.length() - 4))
                            : oid;
                    tvStatus.setText("✅ 已绑定「登登集合」服务号"
                            + (!TextUtils.isEmpty(masked) ? (" (" + masked + ")") : ""));
                    tvStatus.setTextColor(Color.parseColor("#16A34A"));
                } else {
                    tvStatus.setText("⚠️ 尚未绑定微信服务号 · 请使用家长微信扫一扫下方二维码");
                    tvStatus.setTextColor(Color.parseColor("#D97706"));
                }
            }
        };
        updateBoundHeader.run();

        final Runnable startPolling = new Runnable() {
            @Override
            public void run() {
                stopWechatBindPolling();
                if (!dialogOpen[0] || TextUtils.isEmpty(currentBindToken[0])) {
                    return;
                }
                final String tokenSnapshot = currentBindToken[0];
                activeBindPollRunnable = new Runnable() {
                    @Override
                    public void run() {
                        if (!dialogOpen[0] || isFinishing() || isDestroyed()) {
                            stopWechatBindPolling();
                            return;
                        }
                        executor.execute(new Runnable() {
                            @Override
                            public void run() {
                                final ApiClient.ApiResult pollRes = apiClient.pollWechatMpBindStatus(tokenSnapshot);
                                runOnUiThread(new Runnable() {
                                    @Override
                                    public void run() {
                                        if (!dialogOpen[0] || isFinishing() || isDestroyed()) {
                                            return;
                                        }
                                        if (pollRes.success && pollRes.data != null) {
                                            String status = pollRes.data.optString("status", "");
                                            boolean bound = pollRes.data.optBoolean("bound", false)
                                                    || "confirmed".equalsIgnoreCase(status);
                                            if (bound) {
                                                stopWechatBindPolling();
                                                updateBoundHeader.run();
                                                tvStatus.setText("🎉 服务号绑定成功！正在向家长微信推送离线应急恢复码...");
                                                tvStatus.setTextColor(Color.parseColor("#16A34A"));
                                                btnLoadQr.setText("重新扫码换绑");
                                                renderWechatMpButton();
                                                MonitorForegroundService.requestImmediateSync(MainActivity.this);
                                                executor.execute(new Runnable() {
                                                    @Override
                                                    public void run() {
                                                        final ApiClient.ApiResult pushRes = apiClient.pushRecoveryCodesToWechat();
                                                        runOnUiThread(new Runnable() {
                                                            @Override
                                                            public void run() {
                                                                if (!isFinishing() && !isDestroyed()) {
                                                                    if (pushRes.success) {
                                                                        tvStatus.setText("🎉 服务号绑定成功！已通过模板消息向家长推送离线应急恢复码，请妥善保存");
                                                                        Toast.makeText(MainActivity.this,
                                                                                "✅ 服务号绑定成功！离线应急恢复码已推送至家长微信",
                                                                                Toast.LENGTH_LONG).show();
                                                                    } else {
                                                                        tvStatus.setText("🎉 服务号绑定成功！在公众号发「手机管控」可随时查看与控制");
                                                                        Toast.makeText(MainActivity.this,
                                                                                "✅ 微信服务号绑定成功！",
                                                                                Toast.LENGTH_LONG).show();
                                                                    }
                                                                }
                                                            }
                                                        });
                                                    }
                                                });
                                                return;
                                            }
                                            if ("expired".equalsIgnoreCase(status)) {
                                                stopWechatBindPolling();
                                                tvStatus.setText("⌛ 二维码已过期，请点击「获取关注二维码」刷新");
                                                tvStatus.setTextColor(Color.parseColor("#DC2626"));
                                                return;
                                            }
                                        }
                                        if (dialogOpen[0] && activeBindPollRunnable != null) {
                                            uiHandler.postDelayed(activeBindPollRunnable, 3000L);
                                        }
                                    }
                                });
                            }
                        });
                    }
                };
                uiHandler.postDelayed(activeBindPollRunnable, 3000L);
            }
        };

        final Runnable fetchAndRenderQr = new Runnable() {
            @Override
            public void run() {
                stopWechatBindPolling();
                btnLoadQr.setEnabled(false);
                tvStatus.setText("正在生成「登登集合」服务号关注二维码...");
                tvStatus.setTextColor(Color.parseColor("#2563EB"));
                executor.execute(new Runnable() {
                    @Override
                    public void run() {
                        final ApiClient.ApiResult res = apiClient.createWechatMpBindQrCode();
                        Bitmap bmp = null;
                        String qrUrl = "";
                        String bindToken = "";
                        if (res.success && res.data != null) {
                            qrUrl = res.data.optString("qrImageUrl", "");
                            bindToken = res.data.optString("bindToken", "");
                            bmp = apiClient.downloadBitmap(qrUrl);
                        }
                        final Bitmap finalBmp = bmp;
                        final String finalToken = bindToken;
                        runOnUiThread(new Runnable() {
                            @Override
                            public void run() {
                                if (!dialogOpen[0] || isFinishing() || isDestroyed()) {
                                    return;
                                }
                                btnLoadQr.setEnabled(true);
                                if (res.success && finalBmp != null && !TextUtils.isEmpty(finalToken)) {
                                    currentBindToken[0] = finalToken;
                                    ivQr.setImageBitmap(finalBmp);
                                    ivQr.setVisibility(View.VISIBLE);
                                    tvStatus.setText("请用家长微信「扫一扫」关注「登登集合」即自动完成绑定");
                                    tvStatus.setTextColor(Color.parseColor("#2563EB"));
                                    startPolling.run();
                                } else {
                                    tvStatus.setText("⚠️ 获取二维码失败："
                                            + (res.success ? "图片加载失败，请重试或前往登登AI大屏扫码" : res.message));
                                    tvStatus.setTextColor(Color.parseColor("#DC2626"));
                                }
                            }
                        });
                    }
                });
            }
        };

        btnLoadQr.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                fetchAndRenderQr.run();
            }
        });

        btnRefreshBind.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                btnRefreshBind.setEnabled(false);
                executor.execute(new Runnable() {
                    @Override
                    public void run() {
                        final ApiClient.ApiResult infoRes = apiClient.getWechatMpInfo();
                        boolean pushedNow = false;
                        if (session.needsRecoveryCodesWechatPush()) {
                            ApiClient.ApiResult pushRes = apiClient.pushRecoveryCodesToWechat();
                            pushedNow = pushRes.success;
                        }
                        final boolean finalPushed = pushedNow;
                        runOnUiThread(new Runnable() {
                            @Override
                            public void run() {
                                if (!dialogOpen[0] || isFinishing() || isDestroyed()) {
                                    return;
                                }
                                btnRefreshBind.setEnabled(true);
                                updateBoundHeader.run();
                                renderWechatMpButton();
                                if (session.isWxMpBound()) {
                                    stopWechatBindPolling();
                                    Toast.makeText(MainActivity.this,
                                            finalPushed
                                                    ? "✅ 已确认绑定服务号，离线应急恢复码已推送至家长微信"
                                                    : "✅ 已确认绑定服务号",
                                            Toast.LENGTH_LONG).show();
                                } else if (!infoRes.success) {
                                    Toast.makeText(MainActivity.this, "⚠️ " + infoRes.message, Toast.LENGTH_SHORT).show();
                                }
                            }
                        });
                    }
                });
            }
        });

        AlertDialog dialog = new AlertDialog.Builder(this)
                .setTitle("💬 关注并绑定「登登集合」服务号")
                .setView(scrollView)
                .setNegativeButton("关闭", null)
                .create();
        dialog.setOnDismissListener(new DialogInterface.OnDismissListener() {
            @Override
            public void onDismiss(DialogInterface d) {
                dialogOpen[0] = false;
                stopWechatBindPolling();
            }
        });
        dialog.show();

        if (!session.isWxMpBound()) {
            fetchAndRenderQr.run();
        }
    }

    private void checkForAppUpdate(final boolean manual) {
        if (updateCheckInFlight) {
            if (manual) {
                Toast.makeText(this, "正在检查新版本，请稍候...", Toast.LENGTH_SHORT).show();
            }
            return;
        }
        updateCheckInFlight = true;
        if (manual) {
            Toast.makeText(this, "正在检查 GitHub 最新版本...", Toast.LENGTH_SHORT).show();
            if (btnCheckUpdate != null) {
                btnCheckUpdate.setEnabled(false);
                btnCheckUpdate.setText("检查中");
            }
        }
        updateExecutor.execute(new Runnable() {
            @Override
            public void run() {
                final AppUpdateManager.CheckResult result = AppUpdateManager.checkForUpdate(MainActivity.this);
                runOnUiThread(new Runnable() {
                    @Override
                    public void run() {
                        updateCheckInFlight = false;
                        if (isFinishing() || isDestroyed()) {
                            return;
                        }
                        if (btnCheckUpdate != null) {
                            btnCheckUpdate.setEnabled(true);
                            btnCheckUpdate.setText(result.hasUpdate ? "🆕 有新版" : "⬆️ 更新");
                        }
                        if (result.success) {
                            lastAutoUpdateCheckElapsedMs = SystemClock.elapsedRealtime();
                        }
                        if (result.hasUpdate && result.release != null) {
                            availableRelease = result.release;
                            renderUpdateBanner(result.release);
                            if (manual || !TextUtils.equals(promptedUpdateVersion, result.release.version)) {
                                promptedUpdateVersion = result.release.version;
                                showUpdateAvailableDialog(result.release);
                            }
                        } else {
                            availableRelease = null;
                            if (cardUpdateBanner != null) {
                                cardUpdateBanner.setVisibility(View.GONE);
                            }
                            if (manual) {
                                Toast.makeText(MainActivity.this,
                                        result.success ? ("✅ " + result.message) : ("⚠️ " + result.message),
                                        Toast.LENGTH_LONG).show();
                            }
                        }
                    }
                });
            }
        });
    }

    private void renderUpdateBanner(AppUpdateManager.ReleaseInfo release) {
        if (cardUpdateBanner == null || release == null) {
            return;
        }
        cardUpdateBanner.setVisibility(View.VISIBLE);
        if (tvUpdateBannerTitle != null) {
            tvUpdateBannerTitle.setText("🆕 发现新版本 v" + release.version + "（" + release.editionLabel + "）");
        }
        if (tvUpdateBannerSub != null) {
            String sizeText = AppUpdateManager.formatFileSize(release.fileSizeBytes);
            String sub = "当前 v" + BuildConfig.VERSION_NAME
                    + (!TextUtils.isEmpty(sizeText) ? (" · " + sizeText) : "")
                    + " · 来源：" + release.sourceLabel;
            tvUpdateBannerSub.setText(sub);
        }
        if (btnCheckUpdate != null) {
            btnCheckUpdate.setText("🆕 有新版");
        }
    }

    private void showUpdateAvailableDialog(final AppUpdateManager.ReleaseInfo release) {
        if (isFinishing() || isDestroyed() || release == null) {
            return;
        }
        if (updateAvailableDialog != null && updateAvailableDialog.isShowing()) {
            try {
                updateAvailableDialog.dismiss();
            } catch (Throwable ignored) {
            }
        }
        String sizeText = AppUpdateManager.formatFileSize(release.fileSizeBytes);
        StringBuilder msg = new StringBuilder();
        msg.append("检测到新的已签名发行版本，是否立即拉取并覆盖更新？\n\n");
        msg.append("• 当前版本：v").append(BuildConfig.VERSION_NAME).append("\n");
        msg.append("• 最新版本：v").append(release.version).append(" (").append(release.editionLabel).append(")\n");
        msg.append("• 安装包：").append(release.assetFileName);
        if (!TextUtils.isEmpty(sizeText)) {
            msg.append("（").append(sizeText).append("）");
        }
        msg.append("\n• 更新源：").append(release.sourceLabel);
        if (!TextUtils.isEmpty(release.expectedSha256)) {
            msg.append("\n• 安全校验：SHA-256 自动核验");
        }
        if (!TextUtils.isEmpty(release.releaseNotes)) {
            msg.append("\n\n更新说明：\n").append(release.releaseNotes);
        }

        updateAvailableDialog = new AlertDialog.Builder(this)
                .setTitle("🆕 发现新版本 v" + release.version)
                .setMessage(msg.toString())
                .setPositiveButton("立即下载更新", new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface dialog, int which) {
                        startApkDownloadAndInstall(release);
                    }
                })
                .setNegativeButton("暂不更新", null)
                .show();
    }

    private void startApkDownloadAndInstall(final AppUpdateManager.ReleaseInfo release) {
        if (release == null || updateDownloadInFlight) {
            return;
        }
        updateDownloadInFlight = true;
        final AtomicBoolean cancelled = new AtomicBoolean(false);
        activeDownloadCancelled = cancelled;

        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(20), dp(14), dp(20), dp(8));

        final TextView tvStage = new TextView(this);
        tvStage.setText("正在拉取 v" + release.version + "（" + release.editionLabel + "）...");
        tvStage.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f);
        tvStage.setTextColor(Color.parseColor("#111827"));
        box.addView(tvStage);

        final ProgressBar progressBar = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        progressBar.setMax(100);
        progressBar.setProgress(0);
        LinearLayout.LayoutParams pbLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(10));
        pbLp.topMargin = dp(12);
        box.addView(progressBar, pbLp);

        final TextView tvProgressDetail = new TextView(this);
        tvProgressDetail.setText("准备下载...");
        tvProgressDetail.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
        tvProgressDetail.setTextColor(Color.parseColor("#6B7280"));
        LinearLayout.LayoutParams dtLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        dtLp.topMargin = dp(6);
        box.addView(tvProgressDetail, dtLp);

        downloadProgressDialog = new AlertDialog.Builder(this)
                .setTitle("⬇️ 正在更新至 v" + release.version)
                .setView(box)
                .setCancelable(false)
                .setNegativeButton("取消下载", new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface dialog, int which) {
                        cancelled.set(true);
                    }
                })
                .show();

        updateExecutor.execute(new Runnable() {
            @Override
            public void run() {
                final AppUpdateManager.DownloadResult res = AppUpdateManager.downloadApk(
                        MainActivity.this,
                        release,
                        new AppUpdateManager.DownloadProgressListener() {
                            @Override
                            public void onProgress(final long downloadedBytes, final long totalBytes,
                                                   final int percent, final String stageText) {
                                runOnUiThread(new Runnable() {
                                    @Override
                                    public void run() {
                                        if (isFinishing() || isDestroyed()) {
                                            return;
                                        }
                                        if (!TextUtils.isEmpty(stageText)) {
                                            tvStage.setText(stageText);
                                        }
                                        progressBar.setProgress(Math.max(0, Math.min(100, percent)));
                                        String dlStr = AppUpdateManager.formatFileSize(downloadedBytes);
                                        String totStr = AppUpdateManager.formatFileSize(totalBytes);
                                        if (!TextUtils.isEmpty(totStr)) {
                                            tvProgressDetail.setText(percent + "%  (" + dlStr + " / " + totStr + ")");
                                        } else if (!TextUtils.isEmpty(dlStr)) {
                                            tvProgressDetail.setText("已下载 " + dlStr);
                                        }
                                    }
                                });
                            }
                        },
                        cancelled
                );

                runOnUiThread(new Runnable() {
                    @Override
                    public void run() {
                        updateDownloadInFlight = false;
                        if (downloadProgressDialog != null && downloadProgressDialog.isShowing()) {
                            try {
                                downloadProgressDialog.dismiss();
                            } catch (Throwable ignored) {
                            }
                        }
                        if (isFinishing() || isDestroyed()) {
                            return;
                        }
                        if (res.cancelled) {
                            Toast.makeText(MainActivity.this, "已取消下载更新", Toast.LENGTH_SHORT).show();
                            return;
                        }
                        if (!res.success || res.apkFile == null) {
                            Toast.makeText(MainActivity.this, "⚠️ " + res.message, Toast.LENGTH_LONG).show();
                            return;
                        }
                        proceedToInstallApk(res.apkFile, release.version);
                    }
                });
            }
        });
    }

    private void proceedToInstallApk(final File apkFile, String version) {
        if (!AppUpdateManager.canInstallPackages(this)) {
            pendingInstallApkFile = apkFile;
            new AlertDialog.Builder(this)
                    .setTitle("📦 需要授予「安装未知应用」权限")
                    .setMessage("新版本 v" + version + " 安装包已下载并校验完成。\n\n"
                            + "请在下一步系统设置中打开「允许来自此来源的应用」开关，返回本界面后将自动唤起系统更新安装。")
                    .setPositiveButton("去授权并继续安装", new DialogInterface.OnClickListener() {
                        @Override
                        public void onClick(DialogInterface dialog, int which) {
                            if (!AppUpdateManager.openUnknownSourcesSettings(MainActivity.this)) {
                                Toast.makeText(MainActivity.this,
                                        "无法直接打开授权页，请在系统设置中允许本应用安装未知应用后重试",
                                        Toast.LENGTH_LONG).show();
                            }
                        }
                    })
                    .setNegativeButton("取消", new DialogInterface.OnClickListener() {
                        @Override
                        public void onClick(DialogInterface dialog, int which) {
                            pendingInstallApkFile = null;
                        }
                    })
                    .show();
            return;
        }
        if (!AppUpdateManager.launchApkInstaller(this, apkFile)) {
            Toast.makeText(this, "⚠️ 唤起系统安装器失败，请重试", Toast.LENGTH_LONG).show();
        }
    }

    private void goToLogin() {
        Intent intent = new Intent(this, LoginActivity.class);
        startActivity(intent);
        finish();
    }

    private int dp(int val) {
        return Math.round(val * getResources().getDisplayMetrics().density);
    }

    private static String formatDuration(int totalSeconds) {
        if (totalSeconds <= 0) {
            return "0秒";
        }
        int hours = totalSeconds / 3600;
        int minutes = (totalSeconds % 3600) / 60;
        int seconds = totalSeconds % 60;
        if (hours > 0) {
            return hours + "小时" + minutes + "分";
        }
        if (minutes > 0) {
            return minutes + "分" + seconds + "秒";
        }
        return seconds + "秒";
    }
}
