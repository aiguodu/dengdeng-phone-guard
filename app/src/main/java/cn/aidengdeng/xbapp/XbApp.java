package cn.aidengdeng.xbapp;

import android.app.Application;

import cn.aidengdeng.xbapp.api.SessionManager;

public class XbApp extends Application {
    @Override
    public void onCreate() {
        super.onCreate();
        SessionManager.getInstance(this);
    }
}
