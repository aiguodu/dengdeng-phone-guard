package cn.aidengdeng.xbapp.service;

import android.accessibilityservice.AccessibilityService;
import android.app.KeyguardManager;
import android.app.admin.DevicePolicyManager;
import android.content.BroadcastReceiver;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.PixelFormat;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.media.AudioManager;
import android.media.ToneGenerator;
import android.net.Uri;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.os.SystemClock;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.WindowManager;
import android.view.accessibility.AccessibilityEvent;
import android.view.accessibility.AccessibilityNodeInfo;
import android.view.accessibility.AccessibilityWindowInfo;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONObject;

import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import cn.aidengdeng.xbapp.api.ApiClient;
import cn.aidengdeng.xbapp.api.SessionManager;
import cn.aidengdeng.xbapp.helper.HyperOsAdaptationHelper;
import cn.aidengdeng.xbapp.receiver.GuardDeviceAdminReceiver;
import cn.aidengdeng.xbapp.tracker.UsageTracker;

/**
 * Core HyperOS 1.0 enforcement service for Xiaomi 10 (umi):
 * - System Keyguard / under-display fingerprint bypass: never covers Android system lock screen.
 * - Built-in custom 0-9 numeric keypad inside upper-middle card: zero system IME, zero window resize flickering,
 *   and zero overlap with Xiaomi 10's under-display fingerprint sensor at digit '5'.
 * - Emergency / normal phone call button ("📞 拨打电话") & full dialer/in-call exemption (including com.android.contacts).
 * - Reaching daily allowance (default 2h) triggers a dismissible reminder popup (+ every 30m thereafter)
 *   without auto-locking; global lock engages only when parent explicitly locks the device.
 */
public class AppControlAccessibilityService extends AccessibilityService {
    private static volatile AppControlAccessibilityService instance;
    private static final int ACTION_DISMISS_NOTIFICATION_SHADE = 15; // GLOBAL_ACTION_DISMISS_NOTIFICATION_SHADE (API 31+)
    private static final long TAMPER_SCAN_THROTTLE_MS = 200L;
    private static final int POMO_FOCUS_SECONDS = 25 * 60;
    private static final int POMO_SHORT_BREAK_SECONDS = 5 * 60;
    private static final int POMO_LONG_BREAK_SECONDS = 15 * 60;

    private enum OverlayMode {
        NONE,
        GLOBAL_LOCK,
        NETWORK_BLOCK_GUARD,
        TAMPER_GUARD,
        SINGLE_APP_BLOCK,
        USAGE_REMINDER_POPUP
    }

    private static final Set<String> EXEMPT_CALL_PACKAGES = new HashSet<>(Arrays.asList(
            "com.android.contacts",
            "com.android.dialer",
            "com.google.android.dialer",
            "com.android.incallui",
            "com.android.phone",
            "com.android.server.telecom",
            "com.miui.dialer",
            "com.miui.voip",
            "com.samsung.android.dialer",
            "com.samsung.android.incallui",
            "com.samsung.android.app.contacts",
            "com.huawei.contacts",
            "com.hihonor.contacts",
            "com.huawei.incallui",
            "com.hihonor.incallui",
            "com.oplus.dialer",
            "com.oneplus.dialer",
            "com.vivo.contacts",
            "com.bbk.dialer",
            "com.coloros.phonemanager",
            "com.android.emergency"
    ));

    private static final Set<String> LAUNCHER_PACKAGES = new HashSet<>(Arrays.asList(
            "com.miui.home",
            "com.mi.android.globallauncher",
            "com.huawei.android.launcher",
            "com.hihonor.android.launcher",
            "com.oppo.launcher",
            "com.oplus.launcher",
            "net.oneplus.launcher",
            "com.bbk.launcher2",
            "com.sec.android.app.launcher",
            "com.google.android.apps.nexuslauncher",
            "com.meizu.flyme.launcher",
            "com.motorola.launcher3",
            "com.zui.launcher",
            "com.android.launcher",
            "com.android.launcher2",
            "com.android.launcher3"
    ));

    private static final Set<String> GUARDED_SETTINGS_PACKAGES = new HashSet<>(Arrays.asList(
            "com.android.settings",
            "com.android.vpndialogs",
            "com.miui.securitycenter",
            "com.miui.securityadd",
            "com.miui.guardprovider",
            "com.miui.networkassistant",
            "com.miui.packageinstaller",
            "com.miui.global.packageinstaller",
            "com.huawei.systemmanager",
            "com.huawei.netassistant",
            "com.hihonor.systemmanager",
            "com.coloros.safecenter",
            "com.coloros.netassistant",
            "com.oplus.safecenter",
            "com.oplus.netassistant",
            "com.oplus.battery",
            "com.oplus.appdetail",
            "com.coloros.oppoguardelf",
            "com.iqoo.secure",
            "com.vivo.permissionmanager",
            "com.vivo.abe",
            "com.vivo.networkstate",
            "com.samsung.android.lool",
            "com.samsung.android.sm_cn",
            "com.samsung.android.packageinstaller",
            "com.android.packageinstaller",
            "com.google.android.packageinstaller",
            "com.android.permissioncontroller",
            "com.google.android.permissioncontroller",
            "com.lbe.security.miui",
            "com.xiaomi.misettings"
    ));

    private static final Set<String> OEM_SECURITY_OPTIMIZER_PACKAGES = new HashSet<>(Arrays.asList(
            "com.miui.securitycenter",
            "com.miui.networkassistant",
            "com.huawei.systemmanager",
            "com.huawei.netassistant",
            "com.hihonor.systemmanager",
            "com.coloros.safecenter",
            "com.coloros.netassistant",
            "com.oplus.safecenter",
            "com.oplus.netassistant",
            "com.oplus.battery",
            "com.iqoo.secure",
            "com.vivo.networkstate",
            "com.samsung.android.lool",
            "com.samsung.android.sm_cn"
    ));

    private static final Set<String> BLOCKED_OVER_KEYGUARD_PACKAGES = new HashSet<>(Arrays.asList(
            "com.android.camera",
            "com.miui.camera",
            "com.huawei.camera",
            "com.hihonor.camera",
            "com.oplus.camera",
            "com.oppo.camera",
            "com.oneplus.camera",
            "com.vivo.camera",
            "com.sec.android.app.camera",
            "com.google.android.GoogleCamera",
            "com.meizu.media.camera",
            "org.codeaurora.snapcam",
            "com.miui.gallery",
            "com.android.gallery3d",
            "com.google.android.apps.photos",
            "com.huawei.photos",
            "com.coloros.gallery3d",
            "com.vivo.gallery",
            "com.sec.android.gallery3d"
    ));

    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final ExecutorService executor = Executors.newSingleThreadExecutor();

    private SessionManager session;
    private UsageTracker usageTracker;
    private ApiClient apiClient;
    private WindowManager windowManager;
    private boolean screenReceiverRegistered = false;

    private LinearLayout overlayRoot;
    private View overlayView;
    private ScrollView overlayScrollView;
    private LinearLayout overlayCard;
    private WindowManager.LayoutParams overlayParams;

    private LinearLayout mainLockPanel;
    private LinearLayout pomodoroPanel;
    private LinearLayout guideBannerRow;
    private LinearLayout btnOpenPomodoro;
    private TextView tvPomodoroEntryLabel;

    private Button btnPomodoroBack;
    private TextView tvPomodoroStreak;
    private Button btnPomoFocus;
    private Button btnPomoShortBreak;
    private Button btnPomoLongBreak;
    private LinearLayout pomodoroDisplayBox;
    private TextView tvPomodoroPhase;
    private TextView tvPomodoroClock;
    private ProgressBar pomodoroProgressBar;
    private TextView tvPomodoroHint;
    private Button btnPomodoroStartPause;
    private Button btnPomodoroReset;

    private boolean pomodoroTabVisible = false;
    private int pomodoroMode = 0; // 0 = focus (25m), 1 = short break (5m), 2 = long break (15m)
    private boolean pomodoroRunning = false;
    private boolean pomodoroFinished = false;
    private int pomodoroRemainingSeconds = POMO_FOCUS_SECONDS;
    private long pomodoroEndElapsedMs = 0L;

    private TextView tvOverlayBadge;
    private TextView tvOverlayTitle;
    private TextView tvOverlayReason;
    private TextView tvOverlayGuide;
    private TextView tvOverlayUsage;
    private TextView tvOverlayFeedback;

    private LinearLayout lockControlsContainer;
    private Button btnOpenDialer;
    private Button btnRefreshPolicy;
    private Button btnNotifyParent;
    private TextView tvSmsCodeDisplay;
    private Button btnSendSmsCode;
    private LinearLayout keypadContainer;
    private boolean keypadExpanded = false;
    private final StringBuilder smsCodeBuffer = new StringBuilder(8);
    private Button btnVerifySmsCode;
    private Button btnDismissHome;
    private Button btnAckReminder;

    private volatile String currentForegroundPkg = "";
    private volatile String defaultLauncherPkg = "";
    private volatile boolean isOverlayShowing = false;
    private volatile OverlayMode currentOverlayMode = OverlayMode.NONE;
    private volatile String lastSingleBlockedPkg = "";
    private volatile long singleBlockShownElapsedMs = 0L;
    private volatile long tamperShownElapsedMs = 0L;
    private volatile long tamperDismissedElapsedMs = 0L;
    private volatile long dialerLaunchGraceUntilElapsedMs = 0L;
    private long lastHomeActionElapsedMs = 0L;
    private long lastShadeDismissElapsedMs = 0L;
    private long lastKeyguardCameraKickElapsedMs = 0L;
    private long lastBlockedCountElapsedMs = 0L;
    private String lastBlockedCountPkg = "";
    private int smsCountdownSec = 0;

    // 200ms throttle state for TYPE_WINDOW_CONTENT_CHANGED inside guarded settings packages
    private long lastTamperScanElapsedMs = 0L;
    private boolean tamperScanPending = false;
    private String pendingTamperPkg = "";

    private final BroadcastReceiver screenStateReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            if (intent == null || intent.getAction() == null) {
                return;
            }
            String action = intent.getAction();
            if (Intent.ACTION_SCREEN_OFF.equals(action)) {
                if (usageTracker != null) {
                    usageTracker.onScreenInteractiveStateChanged(false);
                    usageTracker.onForegroundAppChanged("com.android.systemui");
                }
                removeOverlay();
            } else if (Intent.ACTION_SCREEN_ON.equals(action)) {
                boolean locked = isSystemKeyguardLocked();
                if (usageTracker != null) {
                    usageTracker.onScreenInteractiveStateChanged(!locked);
                }
                if (locked) {
                    removeOverlay();
                }
            } else if (Intent.ACTION_USER_PRESENT.equals(action)) {
                if (usageTracker != null) {
                    usageTracker.onScreenInteractiveStateChanged(true);
                }
                // Fingerprint / PIN unlock completed -> immediately evaluate policy
                if (session != null && session.isLoggedIn()) {
                    evaluatePolicy(currentForegroundPkg, false);
                }
            }
        }
    };

    private final Runnable pendingTamperScanRunnable = new Runnable() {
        @Override
        public void run() {
            tamperScanPending = false;
            String pkg = pendingTamperPkg;
            if (!TextUtils.isEmpty(pkg) && session != null && session.isLoggedIn()
                    && !session.hasActiveParentSettingsPass() && !isSystemKeyguardLocked()) {
                lastTamperScanElapsedMs = SystemClock.elapsedRealtime();
                checkTamperingAndBlock(pkg);
            }
        }
    };

    private final Runnable smsCountdownRunnable = new Runnable() {
        @Override
        public void run() {
            if (btnSendSmsCode == null) {
                return;
            }
            if (smsCountdownSec <= 0) {
                btnSendSmsCode.setEnabled(true);
                btnSendSmsCode.setText("获取验证码");
                return;
            }
            btnSendSmsCode.setEnabled(false);
            btnSendSmsCode.setText(smsCountdownSec + "s");
            smsCountdownSec--;
            mainHandler.postDelayed(this, 1000L);
        }
    };

    private final Runnable tickRunnable = new Runnable() {
        @Override
        public void run() {
            try {
                updatePomodoroTick();
                if (session != null && session.isLoggedIn()) {
                    session.noteNetworkConnectivity(session.isNetworkAvailable());
                    if (session.checkAndApplyAutoUnlockIfExpired()) {
                        MonitorForegroundService.requestImmediateSync(AppControlAccessibilityService.this);
                    }
                }
                PowerManager pm = (PowerManager) getSystemService(POWER_SERVICE);
                boolean interactive = pm == null || pm.isInteractive();
                if (!interactive || isSystemKeyguardLocked()) {
                    // Never cover Android system lock screen or under-display fingerprint sensor
                    if (isOverlayShowing) {
                        removeOverlay();
                    }
                    if (interactive && isSystemKeyguardLocked()
                            && session != null && session.isLoggedIn() && session.isLocked()) {
                        String bypassPkg = findKeyguardBypassAppInWindows();
                        if (!TextUtils.isEmpty(bypassPkg)) {
                            kickKeyguardBypassApp(bypassPkg);
                        }
                    }
                    if (usageTracker != null) {
                        usageTracker.onScreenInteractiveStateChanged(false);
                        if (!"com.android.systemui".equals(currentForegroundPkg)) {
                            currentForegroundPkg = "com.android.systemui";
                            usageTracker.onForegroundAppChanged("com.android.systemui");
                        }
                    }
                } else if (usageTracker != null) {
                    usageTracker.onScreenInteractiveStateChanged(true);
                    usageTracker.flushActiveElapsed();
                    if (session != null && session.isLoggedIn()) {
                        evaluatePolicy(currentForegroundPkg, false);
                    }
                }
                if (isOverlayShowing) {
                    refreshPomodoroUi();
                }
            } catch (Throwable ignored) {
            }
            mainHandler.postDelayed(this, 1000L);
        }
    };

    public static AppControlAccessibilityService getInstance() {
        return instance;
    }

    public static void refreshFromService() {
        AppControlAccessibilityService svc = instance;
        if (svc != null) {
            svc.mainHandler.post(new Runnable() {
                @Override
                public void run() {
                    if (svc.currentOverlayMode == OverlayMode.TAMPER_GUARD) {
                        svc.currentOverlayMode = OverlayMode.NONE;
                    }
                    svc.evaluatePolicy(svc.currentForegroundPkg, false);
                }
            });
        }
    }

    @Override
    protected void onServiceConnected() {
        super.onServiceConnected();
        instance = this;
        session = SessionManager.getInstance(this);
        usageTracker = UsageTracker.getInstance(this);
        apiClient = new ApiClient(this);
        windowManager = (WindowManager) getSystemService(WINDOW_SERVICE);
        resolveDefaultLauncherPkg();
        registerScreenStateReceiverIfNeeded();
        // Trim initial 15s accessibility-enable setup grace to 2.5s once service connects
        int passRem = session.getParentSettingsPassRemainingSeconds();
        if (passRem > 3 && passRem <= 20) {
            session.grantParentSettingsPass(2500L);
        }
        mainHandler.removeCallbacks(tickRunnable);
        mainHandler.postDelayed(tickRunnable, 1000L);

        if (session.isLoggedIn() && !isSystemKeyguardLocked()) {
            evaluatePolicy(currentForegroundPkg, false);
        }
    }

    private void resolveDefaultLauncherPkg() {
        try {
            Intent homeIntent = new Intent(Intent.ACTION_MAIN);
            homeIntent.addCategory(Intent.CATEGORY_HOME);
            ResolveInfo info = getPackageManager().resolveActivity(homeIntent, PackageManager.MATCH_DEFAULT_ONLY);
            if (info != null && info.activityInfo != null
                    && !TextUtils.isEmpty(info.activityInfo.packageName)
                    && !"android".equals(info.activityInfo.packageName)) {
                defaultLauncherPkg = info.activityInfo.packageName;
            }
        } catch (Throwable ignored) {
        }
    }

    private boolean isLauncherPackage(String pkg) {
        if (TextUtils.isEmpty(pkg)) {
            return false;
        }
        return LAUNCHER_PACKAGES.contains(pkg) || pkg.equals(defaultLauncherPkg);
    }

    private void registerScreenStateReceiverIfNeeded() {
        if (screenReceiverRegistered) {
            return;
        }
        try {
            IntentFilter filter = new IntentFilter();
            filter.addAction(Intent.ACTION_SCREEN_OFF);
            filter.addAction(Intent.ACTION_SCREEN_ON);
            filter.addAction(Intent.ACTION_USER_PRESENT);
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                registerReceiver(screenStateReceiver, filter, Context.RECEIVER_NOT_EXPORTED);
            } else {
                registerReceiver(screenStateReceiver, filter);
            }
            screenReceiverRegistered = true;
        } catch (Throwable ignored) {
        }
    }

    @Override
    public void onAccessibilityEvent(AccessibilityEvent event) {
        if (event == null) {
            return;
        }
        int type = event.getEventType();
        CharSequence pkgCs = event.getPackageName();

        // Catch floating dialog window appearances (e.g., com.miui.home uninstall bottom sheet)
        // where TYPE_WINDOWS_CHANGED may carry a null packageName
        if (pkgCs == null || pkgCs.length() == 0) {
            if (isSystemKeyguardLocked()) {
                if (session != null && session.isLoggedIn() && session.isLocked()) {
                    String bypassPkg = findKeyguardBypassAppInWindows();
                    if (!TextUtils.isEmpty(bypassPkg)) {
                        kickKeyguardBypassApp(bypassPkg);
                    }
                }
                return;
            }
            if (type == AccessibilityEvent.TYPE_WINDOWS_CHANGED
                    && !isOverlayShowing
                    && SystemClock.elapsedRealtime() - tamperDismissedElapsedMs >= 1500L
                    && session != null && session.isLoggedIn()
                    && !session.hasActiveParentSettingsPass()
                    && (GUARDED_SETTINGS_PACKAGES.contains(currentForegroundPkg)
                    || isLauncherPackage(currentForegroundPkg))) {
                scheduleThrottledTamperCheck(currentForegroundPkg);
            }
            return;
        }
        String pkg = pkgCs.toString();

        // First-line package filter for high-frequency TYPE_WINDOW_CONTENT_CHANGED
        if (type == AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED) {
            if (isSystemKeyguardLocked()) {
                if (session != null && session.isLoggedIn() && session.isLocked() && isKeyguardBypassApp(pkg)) {
                    kickKeyguardBypassApp(pkg);
                }
                return;
            }
            if ("com.android.systemui".equals(pkg)) {
                if (!isPhoneRinging() && isStrictLockOverlayActive()) {
                    dismissNotificationShadeDebounced();
                }
                return;
            }
            if (!GUARDED_SETTINGS_PACKAGES.contains(pkg) && !isLauncherPackage(pkg)) {
                return;
            }
            if (!isOverlayShowing
                    && SystemClock.elapsedRealtime() - tamperDismissedElapsedMs >= 1500L
                    && session != null && session.isLoggedIn()
                    && !session.hasActiveParentSettingsPass()) {
                String cls = event.getClassName() != null ? event.getClassName().toString() : "";
                String evText = extractEventText(event);
                String fastReason = detectEventLevelTamperReason(pkg, cls, evText);
                if (!TextUtils.isEmpty(fastReason)) {
                    triggerTamperBlock(fastReason);
                    return;
                }
                scheduleThrottledTamperCheck(pkg);
            }
            return;
        }

        if (type != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED
                && type != AccessibilityEvent.TYPE_WINDOWS_CHANGED) {
            return;
        }

        // Do not show overlay or dismiss SystemUI while on Android system lock screen (fingerprint/PIN unlock),
        // EXCEPT actively kick out Camera / Gallery launched over lock screen while parent lock is active.
        if (isSystemKeyguardLocked()) {
            removeOverlay();
            if (session != null && session.isLoggedIn() && session.isLocked() && isKeyguardBypassApp(pkg)) {
                kickKeyguardBypassApp(pkg);
            }
            return;
        }

        // Ignore input methods so keyboard popup in normal apps never triggers false app switch
        if (usageTracker != null && usageTracker.isInputMethodPackage(pkg)) {
            return;
        }

        // Auto-dismiss notification shade / HyperOS Control Center during parent lock (except incoming call ringing)
        if ("com.android.systemui".equals(pkg)) {
            if (!isPhoneRinging() && isStrictLockOverlayActive()) {
                dismissNotificationShadeDebounced();
            }
            return;
        }

        // Ignore own package window events while overlay is visible
        if (getPackageName().equals(pkg) && isOverlayShowing) {
            return;
        }

        // Fast event-level check BEFORE transient filter: catches DeviceAdminAdd & launcher uninstall bottom sheet in <50ms
        if (!isOverlayShowing
                && SystemClock.elapsedRealtime() - tamperDismissedElapsedMs >= 1500L
                && session != null && session.isLoggedIn() && !session.hasActiveParentSettingsPass()) {
            String cls = event.getClassName() != null ? event.getClassName().toString() : "";
            String evText = extractEventText(event);
            String fastReason = detectEventLevelTamperReason(pkg, cls, evText);
            if (!TextUtils.isEmpty(fastReason)) {
                triggerTamperBlock(fastReason);
                return;
            }
        }

        // Skip pure non-launchable system overlays (e.g. com.miui.securitycore privacy banners)
        // so they never hijack currentForegroundPkg or pause the real app timer underneath!
        if (usageTracker != null && usageTracker.isTransientOverlayPackage(pkg)
                && !GUARDED_SETTINGS_PACKAGES.contains(pkg)
                && !EXEMPT_CALL_PACKAGES.contains(pkg)) {
            return;
        }

        currentForegroundPkg = pkg;

        if (usageTracker != null) {
            usageTracker.onForegroundAppChanged(pkg);
        }

        if (session != null && session.isLoggedIn()) {
            evaluatePolicy(pkg, true);
        }
    }

    private void scheduleThrottledTamperCheck(String pkg) {
        long now = SystemClock.elapsedRealtime();
        long elapsed = now - lastTamperScanElapsedMs;
        if (elapsed >= TAMPER_SCAN_THROTTLE_MS) {
            if (tamperScanPending) {
                mainHandler.removeCallbacks(pendingTamperScanRunnable);
                tamperScanPending = false;
            }
            lastTamperScanElapsedMs = now;
            checkTamperingAndBlock(pkg);
        } else {
            pendingTamperPkg = pkg;
            if (!tamperScanPending) {
                tamperScanPending = true;
                long delay = Math.max(30L, TAMPER_SCAN_THROTTLE_MS - elapsed);
                mainHandler.postDelayed(pendingTamperScanRunnable, delay);
            }
        }
    }

    @Override
    public void onInterrupt() {
    }

    @Override
    public boolean onUnbind(Intent intent) {
        cleanup();
        return super.onUnbind(intent);
    }

    @Override
    public void onDestroy() {
        cleanup();
        super.onDestroy();
    }

    private void cleanup() {
        mainHandler.removeCallbacks(tickRunnable);
        mainHandler.removeCallbacks(smsCountdownRunnable);
        mainHandler.removeCallbacks(pendingTamperScanRunnable);
        tamperScanPending = false;
        if (screenReceiverRegistered) {
            try {
                unregisterReceiver(screenStateReceiver);
            } catch (Throwable ignored) {
            }
            screenReceiverRegistered = false;
        }
        removeOverlay();
        instance = null;
    }

    private boolean isSystemKeyguardLocked() {
        try {
            KeyguardManager km = (KeyguardManager) getSystemService(KEYGUARD_SERVICE);
            return km != null && (km.isKeyguardLocked() || km.isDeviceLocked());
        } catch (Throwable ignored) {
            return false;
        }
    }

    private boolean isPhoneRinging() {
        try {
            AudioManager am = (AudioManager) getSystemService(AUDIO_SERVICE);
            return am != null && am.getMode() == AudioManager.MODE_RINGTONE;
        } catch (Throwable ignored) {
            return false;
        }
    }

    private boolean isEmergencyExempt(String pkg) {
        if (isPhoneRinging()) {
            return true;
        }
        if (SystemClock.elapsedRealtime() < dialerLaunchGraceUntilElapsedMs) {
            return true;
        }
        if (TextUtils.isEmpty(pkg)) {
            return false;
        }
        if (EXEMPT_CALL_PACKAGES.contains(pkg)) {
            return true;
        }
        return usageTracker != null && usageTracker.isInputMethodPackage(pkg);
    }

    private boolean isStrictLockOverlayActive() {
        if (isOverlayShowing && (currentOverlayMode == OverlayMode.GLOBAL_LOCK
                || currentOverlayMode == OverlayMode.TAMPER_GUARD)) {
            return true;
        }
        return session != null && session.isLoggedIn() && session.isLocked();
    }

    private boolean isKeyguardBypassApp(String pkg) {
        if (TextUtils.isEmpty(pkg) || getPackageName().equals(pkg)
                || "com.android.systemui".equals(pkg) || isEmergencyExempt(pkg)) {
            return false;
        }
        if (BLOCKED_OVER_KEYGUARD_PACKAGES.contains(pkg)) {
            return true;
        }
        String lower = pkg.toLowerCase(Locale.ROOT);
        return lower.contains("camera") || lower.contains("gallery");
    }

    private String findKeyguardBypassAppInWindows() {
        try {
            List<AccessibilityWindowInfo> windows = getWindows();
            if (windows != null) {
                for (int i = windows.size() - 1; i >= 0; i--) {
                    AccessibilityWindowInfo win = windows.get(i);
                    if (win == null || win.getType() != AccessibilityWindowInfo.TYPE_APPLICATION) {
                        continue;
                    }
                    AccessibilityNodeInfo root = null;
                    try {
                        root = win.getRoot();
                        if (root != null && root.getPackageName() != null) {
                            String winPkg = root.getPackageName().toString();
                            if (isKeyguardBypassApp(winPkg)) {
                                return winPkg;
                            }
                        }
                    } catch (Throwable ignored) {
                    } finally {
                        if (root != null) {
                            try {
                                root.recycle();
                            } catch (Throwable ignored) {
                            }
                        }
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        AccessibilityNodeInfo active = null;
        try {
            active = getRootInActiveWindow();
            if (active != null && active.getPackageName() != null) {
                String activePkg = active.getPackageName().toString();
                if (isKeyguardBypassApp(activePkg)) {
                    return activePkg;
                }
            }
        } catch (Throwable ignored) {
        } finally {
            if (active != null) {
                try {
                    active.recycle();
                } catch (Throwable ignored) {
                }
            }
        }
        return null;
    }

    private void kickKeyguardBypassApp(final String pkg) {
        long now = SystemClock.elapsedRealtime();
        if (now - lastKeyguardCameraKickElapsedMs < 600L) {
            return;
        }
        lastKeyguardCameraKickElapsedMs = now;
        recordBlockedSafely(pkg);
        performGlobalAction(GLOBAL_ACTION_BACK);
        performGlobalAction(GLOBAL_ACTION_HOME);
        mainHandler.postDelayed(new Runnable() {
            @Override
            public void run() {
                if (session == null || !session.isLoggedIn() || !session.isLocked()) {
                    return;
                }
                if (!isSystemKeyguardLocked()) {
                    return;
                }
                String stillBypassing = findKeyguardBypassAppInWindows();
                if (!TextUtils.isEmpty(stillBypassing)) {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                        performGlobalAction(GLOBAL_ACTION_LOCK_SCREEN);
                    } else {
                        try {
                            DevicePolicyManager dpm = (DevicePolicyManager) getSystemService(Context.DEVICE_POLICY_SERVICE);
                            if (dpm != null && HyperOsAdaptationHelper.isDeviceAdminActive(AppControlAccessibilityService.this)) {
                                dpm.lockNow();
                            }
                        } catch (Throwable ignored) {
                        }
                    }
                }
            }
        }, 220L);
    }

    private int getEffectiveTodaySeconds() {
        int localSec = usageTracker != null ? usageTracker.getTodayTotalSeconds() : 0;
        int serverSec = session != null ? session.getServerTodayTotalSeconds() : 0;
        return Math.max(localSec, serverSec);
    }

    private boolean isUserInteractingWithSms() {
        return keypadExpanded || smsCountdownSec > 0 || smsCodeBuffer.length() > 0;
    }

    private void openPhoneDialer() {
        dialerLaunchGraceUntilElapsedMs = SystemClock.elapsedRealtime() + 3500L;
        removeOverlay();
        try {
            Intent dialIntent = new Intent(Intent.ACTION_DIAL, Uri.parse("tel:"));
            dialIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            startActivity(dialIntent);
        } catch (Throwable t) {
            try {
                Intent fallback = new Intent(Intent.ACTION_DIAL);
                fallback.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                startActivity(fallback);
            } catch (Throwable ignored) {
            }
        }
    }

    public void evaluatePolicy(String pkg, boolean fromWindowEvent) {
        if (session == null || !session.isLoggedIn()) {
            pomodoroTabVisible = false;
            removeOverlay();
            return;
        }
        if (isSystemKeyguardLocked()) {
            removeOverlay();
            return;
        }

        if (isEmergencyExempt(pkg)) {
            removeOverlay();
            return;
        }

        int todaySeconds = getEffectiveTodaySeconds();
        int rawLimitMin = session.getDailyLimitMinutes();
        int dailyLimitMin = rawLimitMin > 0 ? rawLimitMin : 120;
        boolean isManualLock = session.isLocked();

        // 1) Parent Global Lock ONLY when session.isLocked() is true (reaching daily allowance does NOT auto-lock)
        if (isManualLock) {
            if ("com.android.systemui".equals(pkg) && !isPhoneRinging()) {
                dismissNotificationShadeDebounced();
            }
            String title = "⏸️ 手机进入冷却期，去现实世界充个电！";
            String r = session.getLockReason();
            int lockHours = session.getLockDurationHours();
            int remSec = session.getLockRemainingSeconds();
            String baseReason = TextUtils.isEmpty(r) ? "爸妈开启了手机休息模式，先离开屏幕放松一下~" : r;
            String reason;
            if (lockHours > 0 && remSec > 0) {
                int rh = remSec / 3600;
                int rm = (remSec % 3600) / 60;
                reason = baseReason + "\n⏳ 管控 " + lockHours + " 小时中，剩余约 " + rh + "小时" + rm + "分钟";
            } else {
                reason = baseReason;
            }
            if (session.shouldRelaxNotificationShadeForNetwork()) {
                reason += "\n📶 已断网/失联超 5 分钟，已放开下拉通知栏方便重新联网；也可输入 8 位离线应急码解锁";
            }

            if (!TextUtils.isEmpty(pkg) && !LAUNCHER_PACKAGES.contains(pkg) && !getPackageName().equals(pkg)) {
                recordBlockedSafely(pkg);
                if (isKeyguardBypassApp(pkg)) {
                    performGlobalAction(GLOBAL_ACTION_BACK);
                }
                sendHomeDebounced();
            }
            showOrUpdateOverlay(OverlayMode.GLOBAL_LOCK, title, reason, todaySeconds, dailyLimitMin, "");
            return;
        }

        // If previously showing GLOBAL_LOCK and parent just unlocked remotely, clear it immediately
        if (isOverlayShowing && currentOverlayMode == OverlayMode.GLOBAL_LOCK) {
            pomodoroTabVisible = false;
            removeOverlay();
        }

        // 1.5) Anti-Network-Block Guard: triggered ONLY when system ConnectivityManager confirms VALIDATED internet
        //      yet this app fails both our server and public HTTPS probes repeatedly (single-app firewall block).
        if (session.isAppNetworkBlockedGuardActive() && !session.hasActiveParentSettingsPass()) {
            String title = "📡 检测到守护联网权限被关闭";
            String reason = "当前手机网络正常，但「登登自律管控」连续无法联网同步。\n"
                    + "请恢复本应用的 WLAN / 移动数据 / 后台联网权限后点击「🔄 刷新解封状态」（恢复联网将自动解锁）；\n"
                    + "也可由家长输入 8 位离线应急码临时放行 3 分钟恢复联网权限。";
            if (!TextUtils.isEmpty(pkg) && !isLauncherPackage(pkg) && !getPackageName().equals(pkg)) {
                recordBlockedSafely(pkg);
                sendHomeDebounced();
            }
            showOrUpdateOverlay(OverlayMode.NETWORK_BLOCK_GUARD, title, reason, todaySeconds, dailyLimitMin, "");
            return;
        }

        if (isOverlayShowing && currentOverlayMode == OverlayMode.NETWORK_BLOCK_GUARD) {
            removeOverlay();
        }

        // 2) Anti-tamper detection ONLY on real window events (never on 1s tickRunnable) and not when overlay is already shown
        if (fromWindowEvent && !isOverlayShowing && !getPackageName().equals(pkg) && checkTamperingAndBlock(pkg)) {
            return;
        }

        if (isOverlayShowing && currentOverlayMode == OverlayMode.TAMPER_GUARD) {
            long sinceTamperMs = SystemClock.elapsedRealtime() - tamperShownElapsedMs;
            if (session.hasActiveParentSettingsPass()) {
                removeOverlay();
                return;
            }
            if (!isUserInteractingWithSms()) {
                if (fromWindowEvent && sinceTamperMs > 2000L
                        && !isLauncherPackage(pkg)
                        && !GUARDED_SETTINGS_PACKAGES.contains(pkg)) {
                    removeOverlay();
                } else if (sinceTamperMs > 30000L && isLauncherPackage(pkg)) {
                    removeOverlay();
                }
            }
            return;
        }

        // 3) Reaching daily allowance (default 2 hours) + every +30 minutes:
        //    Show a dismissible reminder popup ONCE per milestone & sync WeChat notification (NO auto-lock!)
        if (dailyLimitMin > 0 && todaySeconds >= dailyLimitMin * 60) {
            int extraHalfHours = (todaySeconds - dailyLimitMin * 60) / 1800;
            int currentMilestoneMin = dailyLimitMin + extraHalfHours * 30;
            String todayDate = usageTracker != null ? usageTracker.getTrustedBeijingDateStr() : "";
            int lastShownMin = session.getLastShownReminderMilestone(todayDate);

            if (currentMilestoneMin > lastShownMin) {
                session.markReminderMilestoneShown(todayDate, currentMilestoneMin);
                // Immediately sync with server so WeChat template message fires right alongside this popup
                MonitorForegroundService.requestImmediateSync(this);

                String usedFriendly = formatFriendlyDurationMinutes(currentMilestoneMin);
                String limitFriendly = formatFriendlyDurationMinutes(dailyLimitMin);
                String popupTitle = "⏰ 你今天已经使用" + usedFriendly + "了！";
                String popupReason;
                if (currentMilestoneMin <= dailyLimitMin) {
                    popupReason = "已到达今日设定的 " + limitFriendly + " 可用时长，已同步微信通知爸妈。\n"
                            + "当前手机未自动锁定，记得休息眼睛、完成今日学习任务哦 👀";
                } else {
                    String extraFriendly = formatFriendlyDurationMinutes(currentMilestoneMin - dailyLimitMin);
                    popupReason = "今日设定可用量为 " + limitFriendly + "，已超时使用 " + extraFriendly
                            + "，已再次微信提醒爸妈。\n主动放下手机活动一下身体吧 💪";
                }
                showOrUpdateOverlay(OverlayMode.USAGE_REMINDER_POPUP, popupTitle, popupReason,
                        todaySeconds, dailyLimitMin, "");
                return;
            }
        }

        // Keep active reminder popup until user taps "我知道了"
        if (isOverlayShowing && currentOverlayMode == OverlayMode.USAGE_REMINDER_POPUP) {
            return;
        }

        // Allow own app cleanly when not locked
        if (getPackageName().equals(pkg)) {
            removeOverlay();
            return;
        }

        // 4) Optional per-app rules
        if (!TextUtils.isEmpty(pkg) && !LAUNCHER_PACKAGES.contains(pkg) && !"com.android.systemui".equals(pkg)) {
            JSONObject rules = session.getAppRules();
            JSONObject appRule = rules.optJSONObject(pkg);
            if (appRule != null) {
                boolean appDisabled = appRule.optBoolean("disabled", false);
                int appLimitMin = appRule.optInt("daily_limit_minutes", appRule.optInt("limit_minutes", 0));
                int appSec = usageTracker != null ? usageTracker.getPackageSeconds(pkg) : 0;
                boolean appExceeded = appLimitMin > 0 && appSec >= appLimitMin * 60;

                if (appDisabled || appExceeded) {
                    String appName = usageTracker != null ? usageTracker.resolveAppName(pkg) : pkg;
                    recordBlockedSafely(pkg);
                    sendHomeDebounced();
                    String title = "🚧 「" + appName + "」今日额度已封印";
                    String reason = appDisabled
                            ? "爸妈暂时把「" + appName + "」收进宝箱啦，完成目标后再来解锁~"
                            : "「" + appName + "」今日已使用 " + formatMinutes(appSec) + " 分钟，达到单应用上限 " + appLimitMin + " 分钟";
                    showOrUpdateOverlay(OverlayMode.SINGLE_APP_BLOCK, title, reason, todaySeconds, dailyLimitMin, pkg);
                    return;
                }
            }
        }

        if (isOverlayShowing && currentOverlayMode == OverlayMode.SINGLE_APP_BLOCK) {
            long sinceBlockMs = SystemClock.elapsedRealtime() - singleBlockShownElapsedMs;
            if (!isUserInteractingWithSms()) {
                if (fromWindowEvent && sinceBlockMs > 1500L
                        && !LAUNCHER_PACKAGES.contains(pkg)
                        && !pkg.equals(lastSingleBlockedPkg)) {
                    removeOverlay();
                } else if (sinceBlockMs > 12000L && LAUNCHER_PACKAGES.contains(pkg)) {
                    removeOverlay();
                }
            }
            return;
        }

        removeOverlay();
    }

    private boolean checkTamperingAndBlock(String pkg) {
        if (session == null || !session.isLoggedIn() || session.hasActiveParentSettingsPass()) {
            return false;
        }
        if (isOverlayShowing) {
            return false;
        }
        if (SystemClock.elapsedRealtime() - tamperDismissedElapsedMs < 1500L) {
            return false;
        }
        if (!GUARDED_SETTINGS_PACKAGES.contains(pkg) && !isLauncherPackage(pkg)) {
            return false;
        }
        String tamperReason = detectTamperReason(pkg);
        if (TextUtils.isEmpty(tamperReason)) {
            return false;
        }
        triggerTamperBlock(tamperReason);
        return true;
    }

    private void triggerTamperBlock(String tamperReason) {
        performGlobalAction(GLOBAL_ACTION_BACK);
        sendHomeDebounced();
        // Follow-up BACK + HOME after 120ms guarantees closing stubborn dialogs / DeviceAdminAdd (HIDE_OVERLAY_WINDOWS)
        mainHandler.postDelayed(new Runnable() {
            @Override
            public void run() {
                if (isOverlayShowing && currentOverlayMode == OverlayMode.TAMPER_GUARD) {
                    performGlobalAction(GLOBAL_ACTION_BACK);
                    performGlobalAction(GLOBAL_ACTION_HOME);
                }
            }
        }, 120L);
        int todaySeconds = getEffectiveTodaySeconds();
        int rawLimitMin = session.getDailyLimitMinutes();
        int dailyLimitMin = rawLimitMin > 0 ? rawLimitMin : 120;
        showOrUpdateOverlay(
                OverlayMode.TAMPER_GUARD,
                "🛡️ 守护核心区 · 需家长短信验证通行",
                tamperReason,
                todaySeconds,
                dailyLimitMin,
                ""
        );
    }

    private static String extractEventText(AccessibilityEvent event) {
        if (event == null) {
            return "";
        }
        StringBuilder sb = new StringBuilder();
        try {
            List<CharSequence> texts = event.getText();
            if (texts != null) {
                for (CharSequence cs : texts) {
                    if (!TextUtils.isEmpty(cs)) {
                        sb.append(cs).append(' ');
                    }
                }
            }
            CharSequence desc = event.getContentDescription();
            if (!TextUtils.isEmpty(desc)) {
                sb.append(desc);
            }
        } catch (Throwable ignored) {
        }
        return sb.toString();
    }

    private static String stripQuotesAndSpaces(String raw) {
        if (TextUtils.isEmpty(raw)) {
            return "";
        }
        StringBuilder out = new StringBuilder(raw.length());
        for (int i = 0; i < raw.length(); i++) {
            char ch = raw.charAt(i);
            if (Character.isWhitespace(ch)
                    || ch == '"' || ch == '\''
                    || ch == '“' || ch == '”'
                    || ch == '‘' || ch == '’'
                    || ch == '「' || ch == '」'
                    || ch == '『' || ch == '』') {
                continue;
            }
            out.append(ch);
        }
        return out.toString();
    }

    /**
     * Event-level fast check that works even when Android 13 hides node trees (getRootInActiveWindow() == null)
     * on security-sensitive screens like DeviceAdminAdd, or when com.miui.home pops up its uninstall AlertDialog.
     */
    private String detectEventLevelTamperReason(String pkg, String className, String eventText) {
        String clsLower = className != null ? className.toLowerCase() : "";
        String evLower = eventText != null ? eventText.toLowerCase() : "";
        String evNorm = stripQuotesAndSpaces(evLower);

        // 1) Android 13 / HyperOS DeviceAdminAdd / DeviceAdminSettings screen (Screenshot 1)
        if (clsLower.contains("deviceadmin")) {
            if (HyperOsAdaptationHelper.isDeviceAdminActive(this)) {
                return "检测到正在进入「设备管理应用」停用页，请由爸妈通过短信验证码授权通行（验证后放行 3 分钟）🔒";
            }
        }
        if (GUARDED_SETTINGS_PACKAGES.contains(pkg)) {
            if (evNorm.contains("停用此设备管理应用") || evNorm.contains("取消激活此设备管理应用")
                    || (HyperOsAdaptationHelper.isDeviceAdminActive(this)
                    && evNorm.contains("设备管理应用") && evNorm.contains("登登"))) {
                return "检测到正在尝试停用「设备管理应用」保护，请由爸妈通过短信验证码授权通行（验证后放行 3 分钟）🔒";
            }
            if (HyperOsAdaptationHelper.isUsageStatsGranted(this)
                    && (clsLower.contains("usageaccess") || clsLower.contains("usagestats")
                    || evNorm.contains("使用情况访问") || evNorm.contains("允许访问使用记录")
                    || evNorm.contains("有权查看使用情况") || evNorm.contains("查看应用使用情况"))) {
                return "检测到正在进入「使用情况访问权限」页，为防止关闭时长上报，请由爸妈通过短信验证码授权通行（验证后放行 3 分钟）🔒";
            }
            if (HyperOsAdaptationHelper.isAutostartAndBatteryReady(this)
                    && (clsLower.contains("autostart") || clsLower.contains("startupapp")
                    || clsLower.contains("startupnormalapp"))) {
                return "检测到正在进入「自启动管理」页，为防止关闭后台守护，请由爸妈通过短信验证码授权通行（验证后放行 3 分钟）🔒";
            }
            if (HyperOsAdaptationHelper.isOverlayAndPopupReady(this)
                    && (clsLower.contains("drawoverlay") || clsLower.contains("overlay")
                    || clsLower.contains("permissionseditor"))
                    && (evNorm.contains("登登") || evLower.contains("xbapp"))) {
                return "检测到正在修改「登登自律管控」悬浮窗或后台弹出权限，请由爸妈通过短信验证码授权通行（验证后放行 3 分钟）🔒";
            }
            boolean isOemSecurityOrNetPkg = OEM_SECURITY_OPTIMIZER_PACKAGES.contains(pkg);
            if (clsLower.contains("networkassistant") || clsLower.contains("firewall")
                    || clsLower.contains("netcontrol") || clsLower.contains("appnetwork")
                    || clsLower.contains("restrictnetwork") || clsLower.contains("networkcontrol")
                    || (isOemSecurityOrNetPkg && (evNorm.contains("联网控制") || evNorm.contains("应用联网")
                    || evNorm.contains("后台联网") || evNorm.contains("禁止联网")))) {
                return "检测到正在进入「应用联网控制 / 防火墙」页，为防止关闭守护端联网权限，请由爸妈通过短信验证码授权通行（验证后放行 3 分钟）🔒";
            }
            if ("com.android.vpndialogs".equals(pkg)
                    || clsLower.contains("vpnsettings") || clsLower.contains("vpndialog")
                    || clsLower.contains("privatedns") || clsLower.contains("privacydns")
                    || ((evNorm.contains("私人dns") || evNorm.contains("私有dns"))
                    && (evNorm.contains("主机名") || evNorm.contains("域名") || evNorm.contains("指定")))) {
                return "检测到正在进入「VPN / 私人 DNS」网络配置页，请由爸妈通过短信验证码授权通行（验证后放行 3 分钟）🔒";
            }
        }

        // 2) Launcher desktop uninstall bottom sheet / shortcut menu
        if (isLauncherPackage(pkg)) {
            if (evNorm.contains("卸载登登") || evNorm.contains("删除登登") || evNorm.contains("移除登登")
                    || ((evLower.contains("登登自律管控") || evLower.contains("xbapp"))
                    && (evLower.contains("卸载") || evLower.contains("所有数据也将被删除")))) {
                return "检测到正在尝试从桌面卸载「登登自律管控」，请由爸妈通过短信验证码授权通行（验证后放行 3 分钟）🔒";
            }
        }

        // 3) PackageInstaller uninstall activity
        if (clsLower.contains("uninstall") && (evNorm.contains("登登") || evLower.contains("xbapp"))) {
            return "检测到正在尝试卸载「登登自律管控」，请由爸妈通过短信验证码授权通行（验证后放行 3 分钟）🔒";
        }
        return null;
    }

    private String detectTamperReason(String pkg) {
        if (TextUtils.isEmpty(pkg) || getPackageName().equals(pkg) || "com.android.systemui".equals(pkg)) {
            return null;
        }
        boolean isLauncherPkg = isLauncherPackage(pkg);

        // Scan ONLY TYPE_APPLICATION windows whose root packageName strictly matches `pkg`!
        // Prevents false triggers from SystemUI status bar notifications, our own TYPE_ACCESSIBILITY_OVERLAY,
        // or background Launcher desktop icons when user is inside normal Settings / App Lock screens.
        try {
            List<AccessibilityWindowInfo> windows = getWindows();
            if (windows != null && !windows.isEmpty()) {
                for (int i = windows.size() - 1; i >= 0; i--) {
                    AccessibilityWindowInfo win = windows.get(i);
                    if (win == null || win.getType() != AccessibilityWindowInfo.TYPE_APPLICATION) {
                        continue;
                    }
                    AccessibilityNodeInfo winRoot = null;
                    try {
                        winRoot = win.getRoot();
                        if (winRoot == null) {
                            continue;
                        }
                        CharSequence winPkgCs = winRoot.getPackageName();
                        if (winPkgCs == null || !pkg.equals(winPkgCs.toString())) {
                            continue;
                        }
                        String reason = inspectWindowNodeTree(pkg, isLauncherPkg, winRoot);
                        if (!TextUtils.isEmpty(reason)) {
                            return reason;
                        }
                    } catch (Throwable ignored) {
                    } finally {
                        if (winRoot != null) {
                            try {
                                winRoot.recycle();
                            } catch (Throwable ignored) {
                            }
                        }
                    }
                }
            }
        } catch (Throwable ignored) {
        }

        AccessibilityNodeInfo root = null;
        try {
            root = getRootInActiveWindow();
            if (root != null) {
                CharSequence rootPkgCs = root.getPackageName();
                if (rootPkgCs != null && pkg.equals(rootPkgCs.toString())) {
                    return inspectWindowNodeTree(pkg, isLauncherPkg, root);
                }
            }
        } catch (Throwable ignored) {
        } finally {
            if (root != null) {
                try {
                    root.recycle();
                } catch (Throwable ignored) {
                }
            }
        }
        return null;
    }

    private String inspectWindowNodeTree(String pkg, boolean isLauncherPkg, AccessibilityNodeInfo root) {
        StringBuilder sb = new StringBuilder();
        int[] count = new int[]{0};
        collectNodeTexts(root, sb, count, 260);
        String text = sb.toString().toLowerCase();
        if (TextUtils.isEmpty(text)) {
            return null;
        }
        String norm = stripQuotesAndSpaces(text);

        if (isLauncherPkg) {
            // On Xiaomi desktop (com.miui.home):
            // 1) Exact match on "卸载“登登自律管控”" -> norm contains "卸载登登"
            // 2) Floating popup bubble / bottom sheet window (<= 35 nodes) mentioning both our app and uninstall/app-info
            if (norm.contains("卸载登登") || norm.contains("删除登登") || norm.contains("移除登登")
                    || (count[0] <= 35
                    && (text.contains("登登自律管控") || text.contains("xbapp"))
                    && (text.contains("卸载") || text.contains("所有数据也将被删除")
                    || text.contains("应用信息") || text.contains("移除")))) {
                return "检测到正在尝试从桌面卸载或管理「登登自律管控」，请由爸妈通过短信验证码授权通行（验证后放行 3 分钟）🔒";
            }
            return null;
        }

        boolean isInstallerPkg = "com.miui.packageinstaller".equals(pkg)
                || "com.miui.global.packageinstaller".equals(pkg)
                || "com.samsung.android.packageinstaller".equals(pkg)
                || "com.oplus.appdetail".equals(pkg)
                || "com.android.packageinstaller".equals(pkg)
                || "com.google.android.packageinstaller".equals(pkg);
        boolean mentionsApp = text.contains("登登自律管控")
                || text.contains("xbapp")
                || text.contains("aidengdeng")
                || (isInstallerPkg && text.contains("登登"));
        if (mentionsApp) {
            // Allow Xiaomi App Lock configuration list so parents can lock SecurityCenter without false trigger
            if (text.contains("应用锁")
                    && !text.contains("卸载")
                    && !text.contains("强行停止")
                    && !text.contains("无障碍")
                    && !text.contains("设备管理")) {
                return null;
            }
            // Allow Android's narrow "Install unknown apps" permission toggle for in-app self-update
            if ((text.contains("安装未知应用") || text.contains("允许来自此来源的应用"))
                    && !text.contains("卸载")
                    && !text.contains("强行停止")
                    && !text.contains("无障碍")
                    && !text.contains("设备管理")) {
                return null;
            }
            // Allow in-place APK version updates in package installer, only block uninstall attempts
            if (isInstallerPkg) {
                boolean isUninstall = text.contains("卸载")
                        || text.contains("删除")
                        || text.contains("uninstall");
                if (!isUninstall) {
                    return null;
                }
            }
            return "检测到正在进入「登登自律管控」系统设置或卸载页，请由爸妈通过短信验证码授权通行（验证后放行 3 分钟）🔒";
        }

        if (OEM_SECURITY_OPTIMIZER_PACKAGES.contains(pkg)) {
            // Precisely block OEM security-center optimizer / power-saver / super-battery / autostart pages
            // while NEVER interfering with system privacy/clipboard toasts when opening normal apps
            boolean isOptimizerOrPowerPage = text.contains("一键优化")
                    || text.contains("立即优化")
                    || text.contains("省电优化")
                    || text.contains("一键省电")
                    || text.contains("超级省电")
                    || text.contains("超强省电")
                    || text.contains("延长续航")
                    || text.contains("手机加速")
                    || text.contains("自启动管理")
                    || text.contains("应用启动管理")
                    || text.contains("内存加速")
                    || text.contains("一键清理")
                    || (text.contains("省电与电池") && (text.contains("省电模式") || text.contains("耗电")));
            if (isOptimizerOrPowerPage) {
                return "检测到正在进入「手机管家优化 / 省电 / 超级省电」页，为防止管控后台被清理，请由爸妈通过短信验证码授权通行（放行 3 分钟）🔒";
            }
            boolean isNetworkControlPage = text.contains("联网控制")
                    || text.contains("应用联网")
                    || text.contains("后台联网")
                    || text.contains("禁止联网")
                    || text.contains("wlan联网")
                    || text.contains("数据联网")
                    || text.contains("网络权限")
                    || (text.contains("流量排行") && (text.contains("联网") || text.contains("限制") || text.contains("禁止")))
                    || (text.contains("网络助手") && (text.contains("联网") || text.contains("防火墙") || text.contains("流量")));
            if (isNetworkControlPage) {
                return "检测到正在进入「应用联网控制 / 网络助手」页，为防止关闭守护端联网权限，请由爸妈通过短信验证码授权通行（放行 3 分钟）🔒";
            }
        }

        if ("com.android.settings".equals(pkg) || "com.xiaomi.misettings".equals(pkg) || "com.android.vpndialogs".equals(pkg)) {
            // Explicitly exempt normal Wi-Fi / Cellular Data / SIM management pages so users can always
            // connect to Wi-Fi, switch networks, or toggle mobile data without false triggers.
            boolean isGeneralWifiOrCellularPage = text.contains("可用网络")
                    || text.contains("已保存的网络")
                    || text.contains("添加网络")
                    || text.contains("双卡与移动网络")
                    || text.contains("默认上网卡")
                    || text.contains("默认移动数据")
                    || text.contains("接入点名称")
                    || text.contains("sim卡设置")
                    || text.contains("sim 卡设置")
                    || (text.contains("移动数据") && (text.contains("sim") || text.contains("5g")
                    || text.contains("漫游") || text.contains("热点")));

            boolean isPrivateDnsOrVpnOrProxy = ("com.android.vpndialogs".equals(pkg))
                    || ((text.contains("私人 dns") || text.contains("私人dns")
                    || text.contains("私有 dns") || text.contains("私有dns"))
                    && (text.contains("主机名") || text.contains("域名")
                    || text.contains("指定") || text.contains("请输入") || text.contains("保存")))
                    || (!isGeneralWifiOrCellularPage && text.contains("vpn")
                    && (text.contains("添加") || text.contains("始终开启")
                    || text.contains("配置") || text.contains("新建") || text.contains("断开") || text.contains("连接请求")))
                    || (text.contains("代理") && (text.contains("代理主机名") || text.contains("代理服务器") || text.contains("自动配置")));
            if (isPrivateDnsOrVpnOrProxy) {
                return "检测到正在进入系统「VPN / 私人 DNS / 代理」设置页，请由爸妈通过短信验证码授权通行（验证后放行 3 分钟）🔒";
            }
            if (!isGeneralWifiOrCellularPage
                    && (text.contains("联网控制")
                    || text.contains("应用联网")
                    || text.contains("后台联网")
                    || text.contains("限制后台数据")
                    || text.contains("允许后台使用数据")
                    || text.contains("不受数据流量限制"))) {
                return "检测到正在进入系统「联网控制 / 后台数据限制」页，请由爸妈通过短信验证码授权通行（验证后放行 3 分钟）🔒";
            }
            if (HyperOsAdaptationHelper.isUsageStatsGranted(this)
                    && (text.contains("允许访问使用记录")
                    || text.contains("授予使用情况访问权限")
                    || text.contains("有权查看使用情况")
                    || text.contains("使用情况访问权限")
                    || text.contains("查看应用使用情况"))) {
                return "检测到正在进入「使用情况访问权限」页，为防止关闭时长上报，请由爸妈通过短信验证码授权通行（验证后放行 3 分钟）🔒";
            }
            boolean isDateTimeDetailPage = text.contains("自动设置时间")
                    || text.contains("使用网络提供的时间")
                    || text.contains("自动确定日期和时间")
                    || text.contains("自动设置时区")
                    || (text.contains("日期和时间")
                    && (text.contains("时区") || text.contains("时间格式") || text.contains("24小时制")));
            if (isDateTimeDetailPage) {
                return "检测到正在尝试修改系统「日期和时间」，请由爸妈通过短信验证码授权通行（验证后放行 3 分钟）🔒";
            }
        }
        return null;
    }

    private static void collectNodeTexts(AccessibilityNodeInfo node, StringBuilder out, int[] count, int limit) {
        if (node == null || count[0] >= limit) {
            return;
        }
        count[0]++;
        CharSequence t = node.getText();
        if (!TextUtils.isEmpty(t)) {
            out.append(t).append(' ');
        }
        CharSequence desc = node.getContentDescription();
        if (!TextUtils.isEmpty(desc)) {
            out.append(desc).append(' ');
        }
        int childCount = node.getChildCount();
        for (int i = 0; i < childCount && count[0] < limit; i++) {
            AccessibilityNodeInfo child = null;
            try {
                child = node.getChild(i);
                if (child != null) {
                    collectNodeTexts(child, out, count, limit);
                }
            } catch (Throwable ignored) {
            } finally {
                if (child != null) {
                    try {
                        child.recycle();
                    } catch (Throwable ignored) {
                    }
                }
            }
        }
    }

    private void recordBlockedSafely(String pkg) {
        long now = SystemClock.elapsedRealtime();
        if (!pkg.equals(lastBlockedCountPkg) || (now - lastBlockedCountElapsedMs) > 3000L) {
            lastBlockedCountPkg = pkg;
            lastBlockedCountElapsedMs = now;
            if (usageTracker != null) {
                usageTracker.incrementBlockedCount(pkg);
            }
        }
    }

    private void sendHomeDebounced() {
        long now = SystemClock.elapsedRealtime();
        if (now - lastHomeActionElapsedMs > 1200L) {
            lastHomeActionElapsedMs = now;
            performGlobalAction(GLOBAL_ACTION_HOME);
        }
    }

    private void dismissNotificationShadeDebounced() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) {
            return;
        }
        // After 5+ minutes offline / unable to reach server, relax notification shade dismissal so users can reconnect network
        if (session != null && session.shouldRelaxNotificationShadeForNetwork()) {
            return;
        }
        long now = SystemClock.elapsedRealtime();
        if (now - lastShadeDismissElapsedMs > 500L) {
            lastShadeDismissElapsedMs = now;
            try {
                performGlobalAction(ACTION_DISMISS_NOTIFICATION_SHADE);
            } catch (Throwable ignored) {
            }
        }
    }

    private void showOrUpdateOverlay(OverlayMode mode, String title, String reason,
                                     int todaySeconds, int dailyLimitMin, String blockedPkg) {
        boolean modeChanged = currentOverlayMode != mode || !isOverlayShowing;
        currentOverlayMode = mode;
        if (modeChanged) {
            if (mode == OverlayMode.TAMPER_GUARD) {
                tamperShownElapsedMs = SystemClock.elapsedRealtime();
            } else if (mode == OverlayMode.SINGLE_APP_BLOCK) {
                lastSingleBlockedPkg = blockedPkg;
                singleBlockShownElapsedMs = SystemClock.elapsedRealtime();
            }
        }

        if (overlayView == null) {
            buildOverlayView();
        }

        boolean isReminder = (mode == OverlayMode.USAGE_REMINDER_POPUP);
        if (isReminder || mode == OverlayMode.TAMPER_GUARD || mode == OverlayMode.NETWORK_BLOCK_GUARD) {
            pomodoroTabVisible = false;
        }
        String badgeText = isReminder
                ? "⏰ 屏幕使用时长温馨提醒 · 未自动锁屏"
                : (mode == OverlayMode.NETWORK_BLOCK_GUARD
                ? "📡 守护联网异常保护 · 恢复联网即自动解锁"
                : "⚡ 屏幕能量休眠中 · 现实世界副本开启");
        setTextIfChanged(tvOverlayBadge, badgeText);
        setTextIfChanged(tvOverlayTitle, title);
        setTextIfChanged(tvOverlayReason, reason);

        String limitText = dailyLimitMin > 0 ? formatFriendlyDurationMinutes(dailyLimitMin) : "不限时长";
        int screenOnSec = Math.max(
                usageTracker != null ? usageTracker.getTodayScreenOnSeconds() : 0,
                session != null ? session.getServerTodayScreenOnSeconds() : 0
        );
        screenOnSec = Math.max(screenOnSec, todaySeconds);
        String usageText = "⏱️ APP已用：" + formatMinutes(todaySeconds) + " 分钟 / " + limitText
                + "  ·  ☀️ 亮屏：" + formatMinutes(screenOnSec) + " 分钟";
        setTextIfChanged(tvOverlayUsage, usageText);

        // Toggle visibility between reminder popup vs lock/tamper controls
        int guideVis = (!isReminder && mode != OverlayMode.TAMPER_GUARD && mode != OverlayMode.NETWORK_BLOCK_GUARD && !keypadExpanded)
                ? View.VISIBLE : View.GONE;
        if (guideBannerRow != null && guideBannerRow.getVisibility() != guideVis) {
            guideBannerRow.setVisibility(guideVis);
        }

        int lockControlsVis = isReminder ? View.GONE : View.VISIBLE;
        if (lockControlsContainer.getVisibility() != lockControlsVis) {
            lockControlsContainer.setVisibility(lockControlsVis);
        }

        int ackVis = isReminder ? View.VISIBLE : View.GONE;
        if (btnAckReminder.getVisibility() != ackVis) {
            btnAckReminder.setVisibility(ackVis);
        }

        int homeVis = (!isReminder && mode != OverlayMode.GLOBAL_LOCK && mode != OverlayMode.NETWORK_BLOCK_GUARD) ? View.VISIBLE : View.GONE;
        if (btnDismissHome.getVisibility() != homeVis) {
            btnDismissHome.setVisibility(homeVis);
        }

        syncPomodoroPanelVisibility();
        refreshPomodoroUi();

        if (!isOverlayShowing && windowManager != null) {
            // Permanent FLAG_NOT_FOCUSABLE with built-in 0-9 keypad -> ZERO IME window resize & ZERO flickering
            overlayParams = new WindowManager.LayoutParams(
                    WindowManager.LayoutParams.MATCH_PARENT,
                    WindowManager.LayoutParams.MATCH_PARENT,
                    WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                    WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
                            | WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
                    PixelFormat.TRANSLUCENT
            );
            overlayParams.gravity = Gravity.TOP | Gravity.CENTER_HORIZONTAL;
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                overlayParams.layoutInDisplayCutoutMode =
                        WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES;
            }
            try {
                windowManager.addView(overlayView, overlayParams);
                isOverlayShowing = true;
            } catch (Throwable ignored) {
            }
        }
    }

    private static void setTextIfChanged(TextView tv, String text) {
        if (tv != null && !TextUtils.equals(tv.getText(), text)) {
            tv.setText(text);
        }
    }

    private void setSmsKeypadExpanded(boolean expanded) {
        keypadExpanded = expanded;
        if (keypadContainer != null) {
            keypadContainer.setVisibility(expanded ? View.VISIBLE : View.GONE);
        }
        if (guideBannerRow != null) {
            boolean showGuide = !expanded
                    && currentOverlayMode != OverlayMode.USAGE_REMINDER_POPUP
                    && currentOverlayMode != OverlayMode.TAMPER_GUARD
                    && currentOverlayMode != OverlayMode.NETWORK_BLOCK_GUARD;
            guideBannerRow.setVisibility(showGuide ? View.VISIBLE : View.GONE);
        }
        refreshSmsDisplayBox();
    }

    private void refreshSmsDisplayBox() {
        if (tvSmsCodeDisplay == null) {
            return;
        }
        if (smsCodeBuffer.length() == 0) {
            tvSmsCodeDisplay.setText(keypadExpanded ? "请点下方数字键输入验证码" : "点击此处展开 0-9 数字键盘");
            tvSmsCodeDisplay.setTextColor(Color.parseColor("#6B7280"));
            tvSmsCodeDisplay.setLetterSpacing(0f);
        } else {
            tvSmsCodeDisplay.setText(smsCodeBuffer.toString());
            tvSmsCodeDisplay.setTextColor(Color.parseColor("#111827"));
            tvSmsCodeDisplay.setLetterSpacing(0.22f);
        }
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(Color.parseColor(keypadExpanded ? "#EFF6FF" : "#F9FAFB"));
        bg.setCornerRadius(dp(10));
        bg.setStroke(dp(keypadExpanded ? 2 : 1),
                Color.parseColor(keypadExpanded ? "#2563EB" : "#D1D5DB"));
        tvSmsCodeDisplay.setBackground(bg);
    }

    private void removeOverlay() {
        if (isOverlayShowing && overlayView != null && windowManager != null) {
            try {
                windowManager.removeView(overlayView);
            } catch (Throwable ignored) {
            }
        }
        if (tvOverlayFeedback != null) {
            tvOverlayFeedback.setVisibility(View.GONE);
        }
        keypadExpanded = false;
        if (keypadContainer != null) {
            keypadContainer.setVisibility(View.GONE);
        }
        isOverlayShowing = false;
        currentOverlayMode = OverlayMode.NONE;
    }

    private void buildOverlayView() {
        overlayRoot = new LinearLayout(this);
        overlayRoot.setOrientation(LinearLayout.VERTICAL);
        // Position card in upper-middle screen so keypad never overlaps Xiaomi 10's bottom fingerprint sensor area
        overlayRoot.setGravity(Gravity.TOP | Gravity.CENTER_HORIZONTAL);
        overlayRoot.setBackgroundColor(Color.parseColor("#EB0F172A"));
        overlayRoot.setPadding(dp(18), dp(42), dp(18), dp(24));

        overlayScrollView = new ScrollView(this);
        overlayScrollView.setVerticalScrollBarEnabled(false);

        overlayCard = new LinearLayout(this);
        overlayCard.setOrientation(LinearLayout.VERTICAL);
        overlayCard.setPadding(dp(18), dp(18), dp(18), dp(18));
        GradientDrawable cardBg = new GradientDrawable();
        cardBg.setColor(Color.WHITE);
        cardBg.setCornerRadius(dp(20));
        overlayCard.setBackground(cardBg);

        mainLockPanel = new LinearLayout(this);
        mainLockPanel.setOrientation(LinearLayout.VERTICAL);
        overlayCard.addView(mainLockPanel, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));

        tvOverlayBadge = new TextView(this);
        tvOverlayBadge.setText("⚡ 屏幕能量休眠中 · 现实世界副本开启");
        tvOverlayBadge.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
        tvOverlayBadge.setTextColor(Color.parseColor("#1D4ED8"));
        tvOverlayBadge.setTypeface(null, Typeface.BOLD);
        tvOverlayBadge.setGravity(Gravity.CENTER);
        mainLockPanel.addView(tvOverlayBadge);

        tvOverlayTitle = new TextView(this);
        tvOverlayTitle.setTextSize(TypedValue.COMPLEX_UNIT_SP, 18.5f);
        tvOverlayTitle.setTextColor(Color.parseColor("#111827"));
        tvOverlayTitle.setTypeface(null, Typeface.BOLD);
        tvOverlayTitle.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams titleLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        titleLp.topMargin = dp(8);
        mainLockPanel.addView(tvOverlayTitle, titleLp);

        tvOverlayReason = new TextView(this);
        tvOverlayReason.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f);
        tvOverlayReason.setLineSpacing(dp(3), 1.0f);
        tvOverlayReason.setTextColor(Color.parseColor("#4B5563"));
        tvOverlayReason.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams reasonLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        reasonLp.topMargin = dp(6);
        mainLockPanel.addView(tvOverlayReason, reasonLp);

        guideBannerRow = new LinearLayout(this);
        guideBannerRow.setOrientation(LinearLayout.HORIZONTAL);
        guideBannerRow.setGravity(Gravity.CENTER_VERTICAL);
        guideBannerRow.setPadding(dp(12), dp(8), dp(8), dp(8));
        GradientDrawable guideBg = new GradientDrawable();
        guideBg.setColor(Color.parseColor("#EFF6FF"));
        guideBg.setCornerRadius(dp(12));
        guideBg.setStroke(dp(1), Color.parseColor("#BFDBFE"));
        guideBannerRow.setBackground(guideBg);
        LinearLayout.LayoutParams guideLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        guideLp.topMargin = dp(10);

        tvOverlayGuide = new TextView(this);
        tvOverlayGuide.setText(
                "🎯 满血复活 & 加时指南：\n"
                        + "📚 搞定作业 / 看书充电 ➔ 找爸妈兑换手机加时卡 ✨\n"
                        + "🏀 打球 / 运动 / 听歌放空 ➔ 给眼睛和大脑回波血 💪"
        );
        tvOverlayGuide.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.2f);
        tvOverlayGuide.setLineSpacing(dp(3), 1.0f);
        tvOverlayGuide.setTextColor(Color.parseColor("#1E3A8A"));
        LinearLayout.LayoutParams guideTextLp = new LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        guideTextLp.rightMargin = dp(8);
        guideBannerRow.addView(tvOverlayGuide, guideTextLp);

        // Red-box slot on the right: clickable Pomodoro timer card button
        btnOpenPomodoro = new LinearLayout(this);
        btnOpenPomodoro.setOrientation(LinearLayout.VERTICAL);
        btnOpenPomodoro.setGravity(Gravity.CENTER);
        btnOpenPomodoro.setClickable(true);
        btnOpenPomodoro.setFocusable(true);
        GradientDrawable pomoEntryBg = new GradientDrawable();
        pomoEntryBg.setColor(Color.parseColor("#FFF1F2"));
        pomoEntryBg.setCornerRadius(dp(12));
        pomoEntryBg.setStroke(dp(1), Color.parseColor("#FECDD3"));
        btnOpenPomodoro.setBackground(pomoEntryBg);

        TextView tvPomoEmoji = new TextView(this);
        tvPomoEmoji.setText("🍅");
        tvPomoEmoji.setTextSize(TypedValue.COMPLEX_UNIT_SP, 22f);
        tvPomoEmoji.setGravity(Gravity.CENTER);
        btnOpenPomodoro.addView(tvPomoEmoji);

        tvPomodoroEntryLabel = new TextView(this);
        tvPomodoroEntryLabel.setText("番茄钟");
        tvPomodoroEntryLabel.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f);
        tvPomodoroEntryLabel.setTextColor(Color.parseColor("#BE123C"));
        tvPomodoroEntryLabel.setTypeface(null, Typeface.BOLD);
        tvPomodoroEntryLabel.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams entryLblLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        entryLblLp.topMargin = dp(2);
        btnOpenPomodoro.addView(tvPomodoroEntryLabel, entryLblLp);

        guideBannerRow.addView(btnOpenPomodoro, new LinearLayout.LayoutParams(dp(62), dp(62)));
        mainLockPanel.addView(guideBannerRow, guideLp);

        tvOverlayUsage = new TextView(this);
        tvOverlayUsage.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
        tvOverlayUsage.setTextColor(Color.parseColor("#92400E"));
        tvOverlayUsage.setGravity(Gravity.CENTER);
        tvOverlayUsage.setPadding(dp(12), dp(7), dp(12), dp(7));
        GradientDrawable pillBg = new GradientDrawable();
        pillBg.setColor(Color.parseColor("#FEF3C7"));
        pillBg.setCornerRadius(dp(12));
        tvOverlayUsage.setBackground(pillBg);
        LinearLayout.LayoutParams usageLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        usageLp.topMargin = dp(8);
        mainLockPanel.addView(tvOverlayUsage, usageLp);

        tvOverlayFeedback = new TextView(this);
        tvOverlayFeedback.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
        tvOverlayFeedback.setTextColor(Color.parseColor("#2563EB"));
        tvOverlayFeedback.setGravity(Gravity.CENTER);
        tvOverlayFeedback.setVisibility(View.GONE);
        LinearLayout.LayoutParams fbLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        fbLp.topMargin = dp(8);
        mainLockPanel.addView(tvOverlayFeedback, fbLp);

        // Dismissible Reminder Popup button (shown ONLY in USAGE_REMINDER_POPUP mode)
        btnAckReminder = makeButton("我知道了（继续使用）", "#2563EB", "#FFFFFF");
        LinearLayout.LayoutParams ackLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(44));
        ackLp.topMargin = dp(14);
        btnAckReminder.setVisibility(View.GONE);
        mainLockPanel.addView(btnAckReminder, ackLp);

        // Lock & Tamper Controls Container
        lockControlsContainer = new LinearLayout(this);
        lockControlsContainer.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams lcLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        lcLp.topMargin = dp(10);
        mainLockPanel.addView(lockControlsContainer, lcLp);

        // Row: 📞 拨打电话 + 🔄 刷新状态
        LinearLayout quickRow = new LinearLayout(this);
        quickRow.setOrientation(LinearLayout.HORIZONTAL);
        quickRow.setGravity(Gravity.CENTER_VERTICAL);
        lockControlsContainer.addView(quickRow, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));

        btnOpenDialer = makeButton("📞 拨打电话", "#16A34A", "#FFFFFF");
        quickRow.addView(btnOpenDialer, new LinearLayout.LayoutParams(0, dp(40), 1f));

        btnRefreshPolicy = makeButton("🔄 刷新解封状态", "#EFF6FF", "#1D4ED8");
        LinearLayout.LayoutParams refLp = new LinearLayout.LayoutParams(0, dp(40), 1f);
        refLp.leftMargin = dp(8);
        quickRow.addView(btnRefreshPolicy, refLp);

        btnNotifyParent = makeButton("📩 微信呼叫爸妈申请解封", "#2563EB", "#FFFFFF");
        LinearLayout.LayoutParams b1Lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(40));
        b1Lp.topMargin = dp(8);
        lockControlsContainer.addView(btnNotifyParent, b1Lp);

        // SMS Header + Collapse Keypad Link
        LinearLayout smsHeaderRow = new LinearLayout(this);
        smsHeaderRow.setOrientation(LinearLayout.HORIZONTAL);
        smsHeaderRow.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams phLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        phLp.topMargin = dp(12);
        lockControlsContainer.addView(smsHeaderRow, phLp);

        TextView smsHeader = new TextView(this);
        smsHeader.setText("📱 家长短信码 / 8位离线应急码解封");
        smsHeader.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
        smsHeader.setTextColor(Color.parseColor("#374151"));
        smsHeader.setTypeface(null, Typeface.BOLD);
        smsHeaderRow.addView(smsHeader, new LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

        // SMS Code Display Box + Send SMS Button
        LinearLayout smsRow = new LinearLayout(this);
        smsRow.setOrientation(LinearLayout.HORIZONTAL);
        smsRow.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams srLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        srLp.topMargin = dp(6);
        lockControlsContainer.addView(smsRow, srLp);

        tvSmsCodeDisplay = new TextView(this);
        tvSmsCodeDisplay.setGravity(Gravity.CENTER_VERTICAL);
        tvSmsCodeDisplay.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14.5f);
        tvSmsCodeDisplay.setTypeface(Typeface.MONOSPACE, Typeface.BOLD);
        tvSmsCodeDisplay.setPadding(dp(12), dp(8), dp(12), dp(8));
        smsRow.addView(tvSmsCodeDisplay, new LinearLayout.LayoutParams(0, dp(42), 1f));

        btnSendSmsCode = makeButton("获取验证码", "#2563EB", "#FFFFFF");
        LinearLayout.LayoutParams sendLp = new LinearLayout.LayoutParams(dp(98), dp(42));
        sendLp.leftMargin = dp(8);
        smsRow.addView(btnSendSmsCode, sendLp);

        // Built-in Custom 0-9 Numeric Keypad (positioned high inside the card, away from bottom fingerprint sensor)
        keypadContainer = buildCustomNumericKeypad();
        keypadContainer.setVisibility(View.GONE);
        LinearLayout.LayoutParams kpLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        kpLp.topMargin = dp(8);
        lockControlsContainer.addView(keypadContainer, kpLp);

        refreshSmsDisplayBox();

        btnVerifySmsCode = makeButton("验证短信并解封 / 解锁设置(3分钟)", "#111827", "#FFFFFF");
        LinearLayout.LayoutParams b3Lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(42));
        b3Lp.topMargin = dp(8);
        lockControlsContainer.addView(btnVerifySmsCode, b3Lp);

        btnDismissHome = makeButton("返回桌面", "#F3F4F6", "#4B5563");
        LinearLayout.LayoutParams b4Lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(38));
        b4Lp.topMargin = dp(6);
        lockControlsContainer.addView(btnDismissHome, b4Lp);

        pomodoroPanel = buildPomodoroPanel();
        pomodoroPanel.setVisibility(View.GONE);
        overlayCard.addView(pomodoroPanel, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));

        bindOverlayActions();
        refreshPomodoroUi();

        overlayScrollView.addView(overlayCard);
        LinearLayout.LayoutParams svLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        overlayRoot.addView(overlayScrollView, svLp);
        overlayView = overlayRoot;
    }

    private LinearLayout buildCustomNumericKeypad() {
        LinearLayout grid = new LinearLayout(this);
        grid.setOrientation(LinearLayout.VERTICAL);
        grid.setPadding(dp(6), dp(6), dp(6), dp(6));
        GradientDrawable gridBg = new GradientDrawable();
        gridBg.setColor(Color.parseColor("#F8FAFC"));
        gridBg.setCornerRadius(dp(12));
        gridBg.setStroke(dp(1), Color.parseColor("#E2E8F0"));
        grid.setBackground(gridBg);

        final String[][] rows = new String[][]{
                {"1", "2", "3"},
                {"4", "5", "6"},
                {"7", "8", "9"},
                {"清空", "0", "⌫"}
        };

        for (int r = 0; r < rows.length; r++) {
            LinearLayout rowLayout = new LinearLayout(this);
            rowLayout.setOrientation(LinearLayout.HORIZONTAL);
            LinearLayout.LayoutParams rowLp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
            if (r > 0) {
                rowLp.topMargin = dp(6);
            }
            for (int c = 0; c < 3; c++) {
                final String label = rows[r][c];
                boolean isActionKey = "清空".equals(label) || "⌫".equals(label);
                Button keyBtn = new Button(this);
                keyBtn.setText(label);
                keyBtn.setAllCaps(false);
                keyBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, isActionKey ? 13f : 17f);
                keyBtn.setTypeface(null, Typeface.BOLD);
                keyBtn.setTextColor(Color.parseColor(isActionKey ? "#475569" : "#0F172A"));
                keyBtn.setPadding(0, 0, 0, 0);
                GradientDrawable keyBg = new GradientDrawable();
                keyBg.setColor(Color.parseColor(isActionKey ? "#E2E8F0" : "#FFFFFF"));
                keyBg.setCornerRadius(dp(8));
                keyBg.setStroke(dp(1), Color.parseColor("#CBD5E1"));
                keyBtn.setBackground(keyBg);

                keyBtn.setOnClickListener(new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        if ("清空".equals(label)) {
                            smsCodeBuffer.setLength(0);
                        } else if ("⌫".equals(label)) {
                            if (smsCodeBuffer.length() > 0) {
                                smsCodeBuffer.deleteCharAt(smsCodeBuffer.length() - 1);
                            }
                        } else {
                            if (smsCodeBuffer.length() < 8) {
                                smsCodeBuffer.append(label);
                            }
                        }
                        refreshSmsDisplayBox();
                    }
                });

                LinearLayout.LayoutParams keyLp = new LinearLayout.LayoutParams(0, dp(38), 1f);
                if (c > 0) {
                    keyLp.leftMargin = dp(6);
                }
                rowLayout.addView(keyBtn, keyLp);
            }
            grid.addView(rowLayout, rowLp);
        }
        return grid;
    }

    private void bindOverlayActions() {
        btnAckReminder.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                removeOverlay();
            }
        });

        btnOpenDialer.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                openPhoneDialer();
            }
        });

        btnOpenPomodoro.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                setPomodoroTabVisible(true);
            }
        });

        btnPomodoroBack.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                setPomodoroTabVisible(false);
            }
        });

        btnPomoFocus.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                switchPomodoroMode(0);
            }
        });

        btnPomoShortBreak.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                switchPomodoroMode(1);
            }
        });

        btnPomoLongBreak.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                switchPomodoroMode(2);
            }
        });

        btnPomodoroStartPause.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                togglePomodoroStartPause();
            }
        });

        btnPomodoroReset.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                resetPomodoroToModeDefault();
            }
        });

        tvSmsCodeDisplay.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                setSmsKeypadExpanded(!keypadExpanded);
            }
        });

        btnNotifyParent.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                setFeedback("正在呼叫爸妈微信，请稍候...");
                final String fgPkg = currentForegroundPkg;
                final String fgApp = usageTracker != null ? usageTracker.resolveAppName(fgPkg) : "";
                final int used = getEffectiveTodaySeconds();
                final int limit = session.getDailyLimitMinutes();
                executor.execute(new Runnable() {
                    @Override
                    public void run() {
                        final ApiClient.ApiResult res = apiClient.requestUnlock(
                                "孩子申请开启或延长手机使用权限", fgPkg, fgApp, used, limit);
                        mainHandler.post(new Runnable() {
                            @Override
                            public void run() {
                                if (res.success) {
                                    setFeedback("✅ 已通过微信服务号通知爸妈，解封后点“刷新解封状态”即可~");
                                } else {
                                    setFeedback("⚠️ " + res.message);
                                }
                            }
                        });
                    }
                });
            }
        });

        btnRefreshPolicy.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                setFeedback("正在刷新最新权限状态...");
                executor.execute(new Runnable() {
                    @Override
                    public void run() {
                        final ApiClient.ApiResult res = apiClient.fetchPolicy();
                        mainHandler.post(new Runnable() {
                            @Override
                            public void run() {
                                if (res.success) {
                                    if (currentOverlayMode == OverlayMode.TAMPER_GUARD) {
                                        currentOverlayMode = OverlayMode.NONE;
                                    }
                                    evaluatePolicy(currentForegroundPkg, false);
                                    if (isOverlayShowing) {
                                        setFeedback("当前仍在管控冷却期，先去现实世界充会儿电吧~");
                                    }
                                } else {
                                    setFeedback("⚠️ 刷新失败：" + res.message);
                                }
                            }
                        });
                    }
                });
            }
        });

        btnSendSmsCode.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                setSmsKeypadExpanded(true);
                btnSendSmsCode.setEnabled(false);
                btnSendSmsCode.setText("发送中...");
                setFeedback("正在向家长手机发送短信验证码...");
                executor.execute(new Runnable() {
                    @Override
                    public void run() {
                        final ApiClient.ApiResult res = apiClient.sendParentSmsCode();
                        mainHandler.post(new Runnable() {
                            @Override
                            public void run() {
                                if (res.success) {
                                    setFeedback("✅ 验证码已发送，请用下方数字键盘输入");
                                    smsCountdownSec = 60;
                                    mainHandler.removeCallbacks(smsCountdownRunnable);
                                    mainHandler.post(smsCountdownRunnable);
                                } else {
                                    btnSendSmsCode.setEnabled(true);
                                    btnSendSmsCode.setText("获取验证码");
                                    setFeedback("⚠️ " + res.message);
                                }
                            }
                        });
                    }
                });
            }
        });

        btnVerifySmsCode.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                final String code = smsCodeBuffer.toString().trim();
                if (TextUtils.isEmpty(code)) {
                    setSmsKeypadExpanded(true);
                    setFeedback("请输入家长短信验证码或 8 位离线应急恢复码");
                    return;
                }
                // Pure offline 8-digit one-time recovery code path (works even without network or server)
                if (code.length() == 8 && session.consumeOfflineRecoveryCode(code)) {
                    int remaining = session.getRemainingRecoveryCodeCount();
                    smsCodeBuffer.setLength(0);
                    setSmsKeypadExpanded(false);
                    Intent updateIntent = new Intent(MonitorForegroundService.ACTION_SYNC_UPDATED);
                    updateIntent.setPackage(getPackageName());
                    sendBroadcast(updateIntent);
                    MonitorForegroundService.requestImmediateSync(AppControlAccessibilityService.this);
                    currentOverlayMode = OverlayMode.NONE;
                    evaluatePolicy(currentForegroundPkg, false);
                    Toast.makeText(AppControlAccessibilityService.this,
                            "✅ 离线应急码验证成功（该码已作废，剩余 " + remaining + " 个），已解锁并放行设置 3 分钟",
                            Toast.LENGTH_LONG).show();
                    return;
                }
                setFeedback("正在校验短信验证码...");
                executor.execute(new Runnable() {
                    @Override
                    public void run() {
                        final ApiClient.ApiResult res = apiClient.verifyParentSmsCode(code, true);
                        mainHandler.post(new Runnable() {
                            @Override
                            public void run() {
                                if (res.success) {
                                    smsCodeBuffer.setLength(0);
                                    setSmsKeypadExpanded(false);
                                    Intent updateIntent = new Intent(MonitorForegroundService.ACTION_SYNC_UPDATED);
                                    updateIntent.setPackage(getPackageName());
                                    sendBroadcast(updateIntent);
                                    MonitorForegroundService.requestImmediateSync(AppControlAccessibilityService.this);
                                    currentOverlayMode = OverlayMode.NONE;
                                    evaluatePolicy(currentForegroundPkg, false);
                                    if (!isOverlayShowing) {
                                        Toast.makeText(AppControlAccessibilityService.this,
                                                "✅ 验证成功！已解封并放行系统设置 3 分钟", Toast.LENGTH_LONG).show();
                                    } else {
                                        setFeedback("✅ 短信验证成功！如为单应用禁用请在微信端开启。");
                                    }
                                } else if (res.unauthorized && !session.isLocked()) {
                                    smsCodeBuffer.setLength(0);
                                    setSmsKeypadExpanded(false);
                                    currentOverlayMode = OverlayMode.NONE;
                                    evaluatePolicy(currentForegroundPkg, false);
                                    Toast.makeText(AppControlAccessibilityService.this,
                                            "⚠️ 登录凭证已失效，已触发防死锁熔断并解除锁屏，请家长重新登录",
                                            Toast.LENGTH_LONG).show();
                                } else {
                                    setFeedback("❌ " + res.message);
                                }
                            }
                        });
                    }
                });
            }
        });

        btnDismissHome.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                smsCodeBuffer.setLength(0);
                setSmsKeypadExpanded(false);
                tamperDismissedElapsedMs = SystemClock.elapsedRealtime();
                currentForegroundPkg = !TextUtils.isEmpty(defaultLauncherPkg) ? defaultLauncherPkg : "com.miui.home";
                performGlobalAction(GLOBAL_ACTION_HOME);
                removeOverlay();
            }
        });
    }

    private LinearLayout buildPomodoroPanel() {
        LinearLayout panel = new LinearLayout(this);
        panel.setOrientation(LinearLayout.VERTICAL);

        // Top Bar: Back to Lock Card + Today's Completed Count
        LinearLayout topBar = new LinearLayout(this);
        topBar.setOrientation(LinearLayout.HORIZONTAL);
        topBar.setGravity(Gravity.CENTER_VERTICAL);
        panel.addView(topBar, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));

        btnPomodoroBack = makeButton("← 返回锁定页", "#F1F5F9", "#334155");
        btnPomodoroBack.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
        btnPomodoroBack.setPadding(dp(12), 0, dp(12), 0);
        topBar.addView(btnPomodoroBack, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, dp(36)));

        View spacer = new View(this);
        topBar.addView(spacer, new LinearLayout.LayoutParams(0, dp(1), 1f));

        tvPomodoroStreak = new TextView(this);
        tvPomodoroStreak.setText("🍅 今日已完成 0 个");
        tvPomodoroStreak.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
        tvPomodoroStreak.setTextColor(Color.parseColor("#BE123C"));
        tvPomodoroStreak.setTypeface(null, Typeface.BOLD);
        tvPomodoroStreak.setPadding(dp(10), dp(6), dp(10), dp(6));
        GradientDrawable streakBg = new GradientDrawable();
        streakBg.setColor(Color.parseColor("#FEF2F2"));
        streakBg.setCornerRadius(dp(999));
        tvPomodoroStreak.setBackground(streakBg);
        topBar.addView(tvPomodoroStreak, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT));

        // 3 Classic Pomodoro Mode Tabs: Focus 25m / Short Break 5m / Long Break 15m
        LinearLayout modeRow = new LinearLayout(this);
        modeRow.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams modeLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        modeLp.topMargin = dp(12);
        panel.addView(modeRow, modeLp);

        btnPomoFocus = makeButton("专注 25分", "#E11D48", "#FFFFFF");
        btnPomoFocus.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
        modeRow.addView(btnPomoFocus, new LinearLayout.LayoutParams(0, dp(38), 1f));

        btnPomoShortBreak = makeButton("短休 5分", "#F1F5F9", "#475569");
        btnPomoShortBreak.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
        LinearLayout.LayoutParams sbLp = new LinearLayout.LayoutParams(0, dp(38), 1f);
        sbLp.leftMargin = dp(6);
        modeRow.addView(btnPomoShortBreak, sbLp);

        btnPomoLongBreak = makeButton("长休 15分", "#F1F5F9", "#475569");
        btnPomoLongBreak.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
        LinearLayout.LayoutParams lbLp = new LinearLayout.LayoutParams(0, dp(38), 1f);
        lbLp.leftMargin = dp(6);
        modeRow.addView(btnPomoLongBreak, lbLp);

        // Center Countdown Card
        pomodoroDisplayBox = new LinearLayout(this);
        pomodoroDisplayBox.setOrientation(LinearLayout.VERTICAL);
        pomodoroDisplayBox.setGravity(Gravity.CENTER);
        pomodoroDisplayBox.setPadding(dp(16), dp(22), dp(16), dp(20));
        LinearLayout.LayoutParams boxLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        boxLp.topMargin = dp(12);
        panel.addView(pomodoroDisplayBox, boxLp);

        tvPomodoroPhase = new TextView(this);
        tvPomodoroPhase.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f);
        tvPomodoroPhase.setTypeface(null, Typeface.BOLD);
        tvPomodoroPhase.setGravity(Gravity.CENTER);
        pomodoroDisplayBox.addView(tvPomodoroPhase);

        tvPomodoroClock = new TextView(this);
        tvPomodoroClock.setTextSize(TypedValue.COMPLEX_UNIT_SP, 48f);
        tvPomodoroClock.setTypeface(Typeface.MONOSPACE, Typeface.BOLD);
        tvPomodoroClock.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams clockLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        clockLp.topMargin = dp(6);
        pomodoroDisplayBox.addView(tvPomodoroClock, clockLp);

        pomodoroProgressBar = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        pomodoroProgressBar.setMax(1000);
        pomodoroProgressBar.setProgress(1000);
        LinearLayout.LayoutParams pbLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(8));
        pbLp.topMargin = dp(12);
        pomodoroDisplayBox.addView(pomodoroProgressBar, pbLp);

        tvPomodoroHint = new TextView(this);
        tvPomodoroHint.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
        tvPomodoroHint.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams hintLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        hintLp.topMargin = dp(10);
        pomodoroDisplayBox.addView(tvPomodoroHint, hintLp);

        // Start/Pause + Reset Controls
        LinearLayout actionRow = new LinearLayout(this);
        actionRow.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams actLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        actLp.topMargin = dp(14);
        panel.addView(actionRow, actLp);

        btnPomodoroStartPause = makeButton("▶ 开始专注", "#E11D48", "#FFFFFF");
        actionRow.addView(btnPomodoroStartPause, new LinearLayout.LayoutParams(0, dp(44), 1.6f));

        btnPomodoroReset = makeButton("↺ 重置", "#F1F5F9", "#334155");
        LinearLayout.LayoutParams rstLp = new LinearLayout.LayoutParams(0, dp(44), 1f);
        rstLp.leftMargin = dp(8);
        actionRow.addView(btnPomodoroReset, rstLp);

        return panel;
    }

    private int getPomodoroModeDurationSeconds(int mode) {
        if (mode == 1) {
            return POMO_SHORT_BREAK_SECONDS;
        }
        if (mode == 2) {
            return POMO_LONG_BREAK_SECONDS;
        }
        return POMO_FOCUS_SECONDS;
    }

    private void setPomodoroTabVisible(boolean visible) {
        pomodoroTabVisible = visible;
        syncPomodoroPanelVisibility();
        refreshPomodoroUi();
    }

    private void syncPomodoroPanelVisibility() {
        if (mainLockPanel == null || pomodoroPanel == null) {
            return;
        }
        boolean showPomo = pomodoroTabVisible
                && (currentOverlayMode == OverlayMode.GLOBAL_LOCK
                || currentOverlayMode == OverlayMode.SINGLE_APP_BLOCK);
        int lockVis = showPomo ? View.GONE : View.VISIBLE;
        int pomoVis = showPomo ? View.VISIBLE : View.GONE;
        if (mainLockPanel.getVisibility() != lockVis) {
            mainLockPanel.setVisibility(lockVis);
        }
        if (pomodoroPanel.getVisibility() != pomoVis) {
            pomodoroPanel.setVisibility(pomoVis);
        }
    }

    private void switchPomodoroMode(int mode) {
        pomodoroMode = mode;
        pomodoroRunning = false;
        pomodoroFinished = false;
        pomodoroEndElapsedMs = 0L;
        pomodoroRemainingSeconds = getPomodoroModeDurationSeconds(mode);
        refreshPomodoroUi();
    }

    private void resetPomodoroToModeDefault() {
        pomodoroRunning = false;
        pomodoroFinished = false;
        pomodoroEndElapsedMs = 0L;
        pomodoroRemainingSeconds = getPomodoroModeDurationSeconds(pomodoroMode);
        refreshPomodoroUi();
    }

    private void togglePomodoroStartPause() {
        if (pomodoroRunning) {
            updatePomodoroTick();
            pomodoroRunning = false;
            pomodoroEndElapsedMs = 0L;
            refreshPomodoroUi();
            return;
        }
        if (pomodoroFinished || pomodoroRemainingSeconds <= 0) {
            if (pomodoroFinished && pomodoroMode == 0) {
                switchPomodoroMode(1);
            } else if (pomodoroFinished) {
                switchPomodoroMode(0);
            } else {
                pomodoroFinished = false;
                pomodoroRemainingSeconds = getPomodoroModeDurationSeconds(pomodoroMode);
            }
        }
        pomodoroFinished = false;
        pomodoroEndElapsedMs = SystemClock.elapsedRealtime() + pomodoroRemainingSeconds * 1000L;
        pomodoroRunning = true;
        refreshPomodoroUi();
    }

    private void updatePomodoroTick() {
        if (!pomodoroRunning || pomodoroEndElapsedMs <= 0L) {
            return;
        }
        long remMs = pomodoroEndElapsedMs - SystemClock.elapsedRealtime();
        if (remMs <= 0L) {
            pomodoroRemainingSeconds = 0;
            pomodoroRunning = false;
            pomodoroFinished = true;
            pomodoroEndElapsedMs = 0L;
            if (pomodoroMode == 0 && session != null && usageTracker != null) {
                session.incrementTodayPomodoroCount(usageTracker.getTrustedBeijingDateStr());
            }
            playPomodoroDoneBeep();
        } else {
            pomodoroRemainingSeconds = (int) Math.ceil(remMs / 1000.0);
        }
    }

    private void playPomodoroDoneBeep() {
        try {
            final ToneGenerator tg = new ToneGenerator(AudioManager.STREAM_NOTIFICATION, 75);
            tg.startTone(ToneGenerator.TONE_PROP_BEEP2, 320);
            mainHandler.postDelayed(new Runnable() {
                @Override
                public void run() {
                    try {
                        tg.release();
                    } catch (Throwable ignored) {
                    }
                }
            }, 500L);
        } catch (Throwable ignored) {
        }
    }

    private void refreshPomodoroUi() {
        if (overlayCard == null || pomodoroPanel == null) {
            return;
        }
        String mmss = formatPomodoroMmSs(pomodoroRemainingSeconds);
        if (tvPomodoroEntryLabel != null) {
            String entryTxt = pomodoroRunning ? mmss : "番茄钟";
            setTextIfChanged(tvPomodoroEntryLabel, entryTxt);
        }

        if (session != null && usageTracker != null && tvPomodoroStreak != null) {
            int doneCount = session.getTodayPomodoroCount(usageTracker.getTrustedBeijingDateStr());
            setTextIfChanged(tvPomodoroStreak, "🍅 今日已完成 " + doneCount + " 个");
        }

        boolean isFocus = (pomodoroMode == 0);
        String accentHex = isFocus ? "#E11D48" : "#059669";
        String darkAccentHex = isFocus ? "#9F1239" : "#065F46";
        String softBgHex = isFocus ? "#FFF1F2" : "#ECFDF5";
        String strokeHex = isFocus ? "#FECDD3" : "#A7F3D0";

        stylePomodoroModeTab(btnPomoFocus, pomodoroMode == 0, "#E11D48");
        stylePomodoroModeTab(btnPomoShortBreak, pomodoroMode == 1, "#059669");
        stylePomodoroModeTab(btnPomoLongBreak, pomodoroMode == 2, "#059669");

        if (pomodoroDisplayBox != null) {
            GradientDrawable boxBg = new GradientDrawable();
            boxBg.setColor(Color.parseColor(softBgHex));
            boxBg.setCornerRadius(dp(16));
            boxBg.setStroke(dp(1), Color.parseColor(strokeHex));
            pomodoroDisplayBox.setBackground(boxBg);
        }

        String phaseText;
        String hintText;
        if (pomodoroFinished) {
            phaseText = isFocus ? "🎉 本轮 25 分钟专注完成！" : "✨ 休息结束，精神满满回来啦！";
            hintText = isFocus ? "太棒了！休息 5 分钟保护视力，或找爸妈兑换加时卡" : "点击下方按钮开启下一轮 25 分钟高效专注";
        } else if (isFocus) {
            phaseText = pomodoroRunning ? "📚 专注学习中 · 远离手机分心" : "📚 经典番茄工作法 · 25 分钟专注";
            hintText = "完成 1 个番茄钟，可找爸妈兑换手机加时卡 ✨";
        } else if (pomodoroMode == 1) {
            phaseText = "☕ 短休息 · 眺望远方放松眼睛";
            hintText = "喝口水、做做眼保健操，5 分钟后继续加油";
        } else {
            phaseText = "🌿 长休息 · 起身拉伸活动身体";
            hintText = "离开书桌走动一下，15 分钟恢复满格精力";
        }
        setTextIfChanged(tvPomodoroPhase, phaseText);
        setTextIfChanged(tvPomodoroHint, hintText);
        if (tvPomodoroPhase != null) {
            tvPomodoroPhase.setTextColor(Color.parseColor(darkAccentHex));
        }
        if (tvPomodoroHint != null) {
            tvPomodoroHint.setTextColor(Color.parseColor(isFocus ? "#BE123C" : "#047857"));
        }

        setTextIfChanged(tvPomodoroClock, mmss);
        if (tvPomodoroClock != null) {
            tvPomodoroClock.setTextColor(Color.parseColor(darkAccentHex));
        }

        if (pomodoroProgressBar != null) {
            int total = Math.max(1, getPomodoroModeDurationSeconds(pomodoroMode));
            int progress = Math.max(0, Math.min(1000, Math.round((pomodoroRemainingSeconds * 1000f) / total)));
            pomodoroProgressBar.setProgress(progress);
            pomodoroProgressBar.setProgressTintList(ColorStateList.valueOf(Color.parseColor(accentHex)));
        }

        if (btnPomodoroStartPause != null) {
            String btnLabel;
            if (pomodoroRunning) {
                btnLabel = "⏸ 暂停";
            } else if (pomodoroFinished) {
                btnLabel = isFocus ? "☕ 开始 5 分钟休息" : "🍅 开启下一轮专注";
            } else {
                int full = getPomodoroModeDurationSeconds(pomodoroMode);
                if (pomodoroRemainingSeconds > 0 && pomodoroRemainingSeconds < full) {
                    btnLabel = "▶ 继续";
                } else {
                    btnLabel = isFocus ? "▶ 开始专注" : "▶ 开始休息";
                }
            }
            setTextIfChanged(btnPomodoroStartPause, btnLabel);
            GradientDrawable spBg = new GradientDrawable();
            spBg.setColor(Color.parseColor(accentHex));
            spBg.setCornerRadius(dp(10));
            btnPomodoroStartPause.setBackground(spBg);
        }
    }

    private void stylePomodoroModeTab(Button btn, boolean selected, String selectedBgHex) {
        if (btn == null) {
            return;
        }
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(Color.parseColor(selected ? selectedBgHex : "#F1F5F9"));
        bg.setCornerRadius(dp(10));
        btn.setBackground(bg);
        btn.setTextColor(Color.parseColor(selected ? "#FFFFFF" : "#475569"));
    }

    private static String formatPomodoroMmSs(int totalSeconds) {
        int safe = Math.max(0, totalSeconds);
        int mins = safe / 60;
        int secs = safe % 60;
        return String.format(Locale.US, "%02d:%02d", mins, secs);
    }

    private void setFeedback(String text) {
        if (tvOverlayFeedback != null) {
            tvOverlayFeedback.setVisibility(View.VISIBLE);
            tvOverlayFeedback.setText(text);
        }
    }

    private Button makeButton(String text, String bgHex, String textHex) {
        Button btn = new Button(this);
        btn.setText(text);
        btn.setAllCaps(false);
        btn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f);
        btn.setTextColor(Color.parseColor(textHex));
        btn.setTypeface(null, Typeface.BOLD);
        GradientDrawable gd = new GradientDrawable();
        gd.setColor(Color.parseColor(bgHex));
        gd.setCornerRadius(dp(10));
        btn.setBackground(gd);
        return btn;
    }

    private int dp(int val) {
        return Math.round(val * getResources().getDisplayMetrics().density);
    }

    private static String formatMinutes(int seconds) {
        return String.valueOf(Math.max(0, seconds / 60));
    }

    private static String formatFriendlyDurationMinutes(int minutes) {
        int m = Math.max(0, minutes);
        if (m == 120) {
            return "两小时";
        }
        if (m < 60) {
            return m + "分钟";
        }
        int h = m / 60;
        int rem = m % 60;
        if (rem == 0) {
            return h + "小时";
        }
        return h + "小时" + rem + "分钟";
    }
}
