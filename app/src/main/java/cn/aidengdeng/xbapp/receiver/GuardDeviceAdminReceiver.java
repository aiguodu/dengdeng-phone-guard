package cn.aidengdeng.xbapp.receiver;

import android.app.admin.DeviceAdminReceiver;
import android.content.Context;
import android.content.Intent;

import cn.aidengdeng.xbapp.api.SessionManager;

/**
 * DeviceAdminReceiver for 登登自律管控.
 * Note: On Xiaomi HyperOS 1.0, com.miui.home can still show its own uninstall sheet for normal DeviceAdmin
 * (unless promoted to Device Owner via ADB), so AppControlAccessibilityService also intercepts com.miui.home's
 * uninstall sheet and Settings' DeviceAdminAdd screen.
 */
public class GuardDeviceAdminReceiver extends DeviceAdminReceiver {
    @Override
    public void onEnabled(Context context, Intent intent) {
        super.onEnabled(context, intent);
        // Clear temporary 30s activation setup pass immediately once DeviceAdmin is enabled
        SessionManager.getInstance(context).clearSetupPassIfShort();
    }

    @Override
    public CharSequence onDisableRequested(Context context, Intent intent) {
        return "关闭设备管理员将导致自律管控防卸载失效，请确认已获得家长许可。";
    }
}
