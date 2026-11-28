package cn.aidengdeng.xbapp.helper;

import android.accessibilityservice.AccessibilityServiceInfo;
import android.app.Activity;
import android.app.AppOpsManager;
import android.app.admin.DevicePolicyManager;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Build;
import android.os.PowerManager;
import android.os.Process;
import android.provider.Settings;
import android.text.TextUtils;
import android.view.accessibility.AccessibilityManager;

import java.lang.reflect.Method;
import java.util.List;
import java.util.Locale;

import cn.aidengdeng.xbapp.api.SessionManager;
import cn.aidengdeng.xbapp.receiver.GuardDeviceAdminReceiver;
import cn.aidengdeng.xbapp.service.AppControlAccessibilityService;

/**
 * Multi-OEM permission checks, deep-links, and keepalive guides
 * (supports Xiaomi/Redmi HyperOS & MIUI as well as Huawei, Honor, OPPO/OnePlus/realme,
 * vivo/iQOO, Samsung One UI, Meizu Flyme, and Stock/AOSP Android 8.0–15).
 */
public class HyperOsAdaptationHelper {
    private static final int MIUI_OP_BACKGROUND_START_ACTIVITY = 10021;

    private HyperOsAdaptationHelper() {
    }

    public static boolean isAccessibilityEnabled(Context context) {
        if (AppControlAccessibilityService.getInstance() != null) {
            return true;
        }
        String pkg = context.getPackageName();
        String expectedFull = pkg + "/" + AppControlAccessibilityService.class.getName();
        String expectedShort = pkg + "/.service.AppControlAccessibilityService";

        try {
            AccessibilityManager am = (AccessibilityManager) context.getSystemService(Context.ACCESSIBILITY_SERVICE);
            if (am != null) {
                List<AccessibilityServiceInfo> list = am.getEnabledAccessibilityServiceList(AccessibilityServiceInfo.FEEDBACK_ALL_MASK);
                for (AccessibilityServiceInfo info : list) {
                    String id = info.getId();
                    if (expectedFull.equals(id) || expectedShort.equals(id)) {
                        return true;
                    }
                }
            }
        } catch (Throwable ignored) {
        }

        try {
            int enabled = Settings.Secure.getInt(context.getContentResolver(), Settings.Secure.ACCESSIBILITY_ENABLED, 0);
            if (enabled == 1) {
                String settingValue = Settings.Secure.getString(
                        context.getContentResolver(),
                        Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES
                );
                if (!TextUtils.isEmpty(settingValue)) {
                    return settingValue.contains(expectedFull) || settingValue.contains(expectedShort);
                }
            }
        } catch (Throwable ignored) {
        }
        return false;
    }

    public static void openAccessibilitySettings(Context context) {
        if (!isAccessibilityEnabled(context)) {
            SessionManager.getInstance(context).grantParentSettingsPass(15_000L);
        }
        Intent intent = new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS);
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        startSafely(context, intent);
    }

    public static boolean isDeviceAdminActive(Context context) {
        try {
            DevicePolicyManager dpm = (DevicePolicyManager) context.getSystemService(Context.DEVICE_POLICY_SERVICE);
            if (dpm == null) {
                return false;
            }
            ComponentName admin = new ComponentName(context, GuardDeviceAdminReceiver.class);
            return dpm.isAdminActive(admin);
        } catch (Throwable e) {
            return false;
        }
    }

    public static boolean launchDeviceAdminActivationForResult(Activity activity, int requestCode) {
        if (activity == null) {
            return false;
        }
        if (!isDeviceAdminActive(activity)) {
            SessionManager.getInstance(activity).grantParentSettingsPass(45_000L);
        }
        ComponentName admin = new ComponentName(activity, GuardDeviceAdminReceiver.class);
        Intent intent = new Intent(DevicePolicyManager.ACTION_ADD_DEVICE_ADMIN);
        intent.putExtra(DevicePolicyManager.EXTRA_DEVICE_ADMIN, admin);
        intent.putExtra(DevicePolicyManager.EXTRA_ADD_EXPLANATION,
                "激活设备管理器后可防止「登登自律管控」被孩子在桌面长按直接卸载。");
        try {
            PackageManager pm = activity.getPackageManager();
            if (intent.resolveActivity(pm) != null) {
                activity.startActivityForResult(intent, requestCode);
                return true;
            }
        } catch (Throwable ignored) {
        }
        return false;
    }

    public static void openDeviceAdminActivation(Context context) {
        if (context instanceof Activity) {
            if (launchDeviceAdminActivationForResult((Activity) context, 102)) {
                return;
            }
        }
        openSystemSettingsForDeviceAdmin(context);
    }

    public static boolean openSystemSettingsForDeviceAdmin(Context context) {
        if (!isDeviceAdminActive(context)) {
            SessionManager.getInstance(context).grantParentSettingsPass(60_000L);
        }
        Intent settings = new Intent(Settings.ACTION_SETTINGS);
        settings.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        if (startSafely(context, settings)) {
            return true;
        }
        Intent fallback = new Intent(Settings.ACTION_SECURITY_SETTINGS);
        fallback.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        if (startSafely(context, fallback)) {
            return true;
        }
        try {
            context.startActivity(settings);
            return true;
        } catch (Throwable ignored) {
        }
        return false;
    }

    public static boolean isUsageStatsGranted(Context context) {
        try {
            AppOpsManager appOps = (AppOpsManager) context.getSystemService(Context.APP_OPS_SERVICE);
            if (appOps == null) {
                return false;
            }
            int mode;
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                mode = appOps.unsafeCheckOpNoThrow(
                        AppOpsManager.OPSTR_GET_USAGE_STATS,
                        Process.myUid(),
                        context.getPackageName()
                );
            } else {
                mode = appOps.checkOpNoThrow(
                        AppOpsManager.OPSTR_GET_USAGE_STATS,
                        Process.myUid(),
                        context.getPackageName()
                );
            }
            return mode == AppOpsManager.MODE_ALLOWED;
        } catch (Throwable e) {
            return false;
        }
    }

    public static void openUsageStatsSettings(Context context) {
        Intent intent = new Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS);
        intent.setData(Uri.parse("package:" + context.getPackageName()));
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        if (!startSafely(context, intent)) {
            Intent fallback = new Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS);
            fallback.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            startSafely(context, fallback);
        }
    }

    public static boolean isOverlayGranted(Context context) {
        return Settings.canDrawOverlays(context);
    }

    public static boolean isXiaomiDevice() {
        return "xiaomi".equals(getOemFamily());
    }

    public static String getOemFamily() {
        String brand = Build.BRAND != null ? Build.BRAND.toLowerCase(Locale.ROOT) : "";
        String manufacturer = Build.MANUFACTURER != null ? Build.MANUFACTURER.toLowerCase(Locale.ROOT) : "";
        String combined = brand + " " + manufacturer;
        if (combined.contains("honor")) {
            return "honor";
        }
        if (combined.contains("huawei")) {
            return "huawei";
        }
        if (combined.contains("xiaomi") || combined.contains("redmi") || combined.contains("poco")) {
            return "xiaomi";
        }
        if (combined.contains("oppo") || combined.contains("oneplus") || combined.contains("realme")) {
            return "oppo";
        }
        if (combined.contains("vivo") || combined.contains("iqoo")) {
            return "vivo";
        }
        if (combined.contains("samsung")) {
            return "samsung";
        }
        if (combined.contains("meizu")) {
            return "meizu";
        }
        return "generic";
    }

    public static String getOemDisplayName() {
        String family = getOemFamily();
        switch (family) {
            case "xiaomi":
                return "小米 / 红米";
            case "huawei":
                return "华为";
            case "honor":
                return "荣耀";
            case "oppo":
                return "OPPO / 一加 / 真我";
            case "vivo":
                return "vivo / iQOO";
            case "samsung":
                return "三星";
            case "meizu":
                return "魅族";
            default:
                return "通用安卓";
        }
    }

    /**
     * Checks Xiaomi AppOps 10021 (Background Popup / Start Activity from Background).
     * Returns true on non-Xiaomi devices or if the op cannot be queried cleanly.
     */
    public static boolean isXiaomiBackgroundPopupGranted(Context context) {
        if (!isXiaomiDevice()) {
            return true;
        }
        try {
            AppOpsManager appOps = (AppOpsManager) context.getSystemService(Context.APP_OPS_SERVICE);
            if (appOps == null) {
                return true;
            }
            Method checkOpNoThrow = AppOpsManager.class.getMethod("checkOpNoThrow", int.class, int.class, String.class);
            Object res = checkOpNoThrow.invoke(appOps, MIUI_OP_BACKGROUND_START_ACTIVITY, Process.myUid(), context.getPackageName());
            if (res instanceof Integer) {
                return ((Integer) res) == AppOpsManager.MODE_ALLOWED;
            }
        } catch (Throwable ignored) {
        }
        return true;
    }

    public static boolean isOverlayAndPopupReady(Context context) {
        return isOverlayGranted(context) && isXiaomiBackgroundPopupGranted(context);
    }

    public static void openOverlayAndPopupSettings(Context context) {
        // First ensure standard Android overlay permission if missing
        if (!isOverlayGranted(context)) {
            Intent overlayIntent = new Intent(
                    Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                    Uri.parse("package:" + context.getPackageName())
            );
            overlayIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            if (startSafely(context, overlayIntent)) {
                return;
            }
        }

        String family = getOemFamily();
        if ("xiaomi".equals(family)) {
            if (openMiuiPermissionEditor(context)) {
                return;
            }
        } else if ("vivo".equals(family)) {
            if (tryStartComponents(context, new String[][]{
                    {"com.vivo.permissionmanager", "com.vivo.permissionmanager.activity.SoftPermissionDetailActivity"},
                    {"com.iqoo.secure", "com.iqoo.secure.safeguard.PurviewTabActivity"}
            }, "packagename", context.getPackageName())) {
                return;
            }
        } else if ("oppo".equals(family)) {
            if (tryStartComponents(context, new String[][]{
                    {"com.oplus.safecenter", "com.oplus.safecenter.permission.PermissionManagerActivity"},
                    {"com.coloros.safecenter", "com.coloros.safecenter.permission.PermissionManagerActivity"}
            }, null, null)) {
                return;
            }
        } else if ("huawei".equals(family) || "honor".equals(family)) {
            if (tryStartComponents(context, new String[][]{
                    {"com.huawei.systemmanager", "com.huawei.permissionmanager.ui.MainActivity"},
                    {"com.hihonor.systemmanager", "com.hihonor.permissionmanager.ui.MainActivity"}
            }, null, null)) {
                return;
            }
        }

        Intent overlayIntent = new Intent(
                Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                Uri.parse("package:" + context.getPackageName())
        );
        overlayIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        if (!startSafely(context, overlayIntent)) {
            openAppDetailsSettings(context);
        }
    }

    public static boolean openMiuiPermissionEditor(Context context) {
        Intent miuiIntent = new Intent("miui.intent.action.APP_PERM_EDITOR");
        miuiIntent.setClassName(
                "com.miui.securitycenter",
                "com.miui.permcenter.permissions.PermissionsEditorActivity"
        );
        miuiIntent.putExtra("extra_pkgname", context.getPackageName());
        miuiIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        if (startSafely(context, miuiIntent)) {
            return true;
        }

        Intent miuiGeneric = new Intent("miui.intent.action.APP_PERM_EDITOR");
        miuiGeneric.setPackage("com.miui.securitycenter");
        miuiGeneric.putExtra("extra_pkgname", context.getPackageName());
        miuiGeneric.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        return startSafely(context, miuiGeneric);
    }

    public static boolean isIgnoringBatteryOptimizations(Context context) {
        try {
            PowerManager pm = (PowerManager) context.getSystemService(Context.POWER_SERVICE);
            return pm != null && pm.isIgnoringBatteryOptimizations(context.getPackageName());
        } catch (Throwable e) {
            return false;
        }
    }

    public static boolean isAutostartAndBatteryReady(Context context) {
        return isIgnoringBatteryOptimizations(context) && SessionManager.getInstance(context).isAutostartConfirmed();
    }

    public static void openBatteryOptimizationRequest(Context context) {
        Intent intent = new Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS);
        intent.setData(Uri.parse("package:" + context.getPackageName()));
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        if (!startSafely(context, intent)) {
            Intent settings = new Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS);
            settings.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            startSafely(context, settings);
        }
    }

    public static boolean openXiaomiAutostartSettings(Context context) {
        SessionManager.getInstance(context).setAutostartConfirmed(true);
        if (tryStartComponents(context, new String[][]{
                {"com.miui.securitycenter", "com.miui.permcenter.autostart.AutoStartManagementActivity"},
                {"com.miui.securitycenter", "com.miui.securitycenter.permission.AutostartManagementActivity"}
        }, null, null)) {
            return true;
        }
        return openAppDetailsSettings(context);
    }

    public static boolean openOemAutostartSettings(Context context) {
        SessionManager.getInstance(context).setAutostartConfirmed(true);
        String family = getOemFamily();
        switch (family) {
            case "xiaomi":
                return openXiaomiAutostartSettings(context);
            case "huawei":
                if (tryStartComponents(context, new String[][]{
                        {"com.huawei.systemmanager", "com.huawei.systemmanager.startupmgr.ui.StartupNormalAppListActivity"},
                        {"com.huawei.systemmanager", "com.huawei.systemmanager.appcontrol.activity.StartupAppControlActivity"},
                        {"com.huawei.systemmanager", "com.huawei.systemmanager.optimize.process.ProtectActivity"}
                }, null, null)) {
                    return true;
                }
                break;
            case "honor":
                if (tryStartComponents(context, new String[][]{
                        {"com.hihonor.systemmanager", "com.hihonor.systemmanager.startupmgr.ui.StartupNormalAppListActivity"},
                        {"com.hihonor.systemmanager", "com.hihonor.systemmanager.appcontrol.activity.StartupAppControlActivity"},
                        {"com.huawei.systemmanager", "com.huawei.systemmanager.startupmgr.ui.StartupNormalAppListActivity"}
                }, null, null)) {
                    return true;
                }
                break;
            case "oppo":
                if (tryStartComponents(context, new String[][]{
                        {"com.oplus.safecenter", "com.oplus.safecenter.startupapp.StartupAppListActivity"},
                        {"com.coloros.safecenter", "com.coloros.safecenter.startupapp.StartupAppListActivity"},
                        {"com.coloros.safecenter", "com.coloros.safecenter.permission.startup.StartupAppListActivity"},
                        {"com.oppo.safe", "com.oppo.safe.permission.startup.StartupAppListActivity"},
                        {"com.oneplus.security", "com.oneplus.security.chainlaunch.view.ChainLaunchAppListActivity"}
                }, null, null)) {
                    return true;
                }
                break;
            case "vivo":
                if (tryStartComponents(context, new String[][]{
                        {"com.iqoo.secure", "com.iqoo.secure.ui.phoneoptimize.BgStartUpManager"},
                        {"com.iqoo.secure", "com.iqoo.secure.ui.phoneoptimize.AddWhiteListActivity"},
                        {"com.vivo.permissionmanager", "com.vivo.permissionmanager.activity.BgStartUpManagerActivity"},
                        {"com.iqoo.secure", "com.iqoo.secure.safeguard.PurviewTabActivity"}
                }, null, null)) {
                    return true;
                }
                break;
            case "samsung":
                if (tryStartComponents(context, new String[][]{
                        {"com.samsung.android.lool", "com.samsung.android.sm.ui.battery.BatteryActivity"},
                        {"com.samsung.android.sm_cn", "com.samsung.android.sm.ui.ram.AutoRunActivity"},
                        {"com.samsung.android.sm", "com.samsung.android.sm.ui.battery.BatteryActivity"}
                }, null, null)) {
                    return true;
                }
                break;
            case "meizu":
                Intent flyme = new Intent("com.meizu.safe.security.SHOW_APPSEC");
                flyme.addCategory(Intent.CATEGORY_DEFAULT);
                flyme.putExtra("packageName", context.getPackageName());
                flyme.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                if (startSafely(context, flyme)) {
                    return true;
                }
                break;
            default:
                break;
        }
        return openAppDetailsSettings(context);
    }

    public static boolean openAppDetailsSettings(Context context) {
        Intent appDetails = new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS);
        appDetails.setData(Uri.parse("package:" + context.getPackageName()));
        appDetails.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        return startSafely(context, appDetails);
    }

    public static String getOemKeepaliveGuideTitle() {
        return getOemDisplayName() + " 后台保活与省电配置";
    }

    public static String getOemKeepaliveGuideMessage() {
        String family = getOemFamily();
        switch (family) {
            case "huawei":
            case "honor":
                return "建议在手机管家「应用启动管理」中关闭本应用的自动管理，并手动打开「允许自启动、允许关联启动、允许后台活动」3项开关，同时将电池优化设为不受限制。";
            case "oppo":
                return "建议开启「允许自启动」并在「应用详情 → 耗电管理 / 电池用量」中选择「允许完全后台行为 / 不优化」，同时在多任务视图中锁定本应用。";
            case "vivo":
                return "建议在 i管家 中开启本应用的「自启动」与「允许后台高耗电」，并在权限设置中打开「后台弹出界面」，防止锁屏时被系统拦截。";
            case "samsung":
                return "建议进入「设置 → 应用程序 → 登登自律管控 → 电池」选择「不受限制」，并在「设备维护 → 电池 → 后台使用限制」中将本应用加入「永不休眠应用」。";
            case "xiaomi":
                return "建议同时打开「自启动」开关，并将省电策略设为「无限制」，同时确保权限管理中的「后台弹出界面」保持允许，确保守护服务不被系统清理。";
            case "meizu":
                return "建议在「手机管家 → 权限管理 → 后台管理」中将本应用设为「保持后台运行」，并开启自启动与省电无限制。";
            default:
                return "建议在系统「应用信息 → 电池用量」中选择「不受限制 / 不优化」，并在系统进程管理中保持本应用允许后台运行。";
        }
    }

    private static boolean tryStartComponents(Context context, String[][] candidates, String extraKey, String extraVal) {
        for (String[] pair : candidates) {
            Intent intent = new Intent();
            intent.setComponent(new ComponentName(pair[0], pair[1]));
            if (!TextUtils.isEmpty(extraKey) && extraVal != null) {
                intent.putExtra(extraKey, extraVal);
            }
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            if (startSafely(context, intent)) {
                return true;
            }
        }
        return false;
    }

    public static void openAutostartAndBatterySettings(Context context) {
        if (!isIgnoringBatteryOptimizations(context)) {
            openBatteryOptimizationRequest(context);
            return;
        }
        openOemAutostartSettings(context);
    }

    private static boolean startSafely(Context context, Intent intent) {
        try {
            PackageManager pm = context.getPackageManager();
            if (intent.resolveActivity(pm) != null) {
                context.startActivity(intent);
                return true;
            }
        } catch (Throwable ignored) {
        }
        return false;
    }
}
