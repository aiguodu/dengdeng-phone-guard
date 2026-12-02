package cn.aidengdeng.xbapp.api;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.text.TextUtils;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;

/**
 * Pure Java HttpURLConnection + org.json API client for DengDeng Cloud API.
 */
public class ApiClient {
    private static final int CONNECT_TIMEOUT_MS = 8000;
    private static final int READ_TIMEOUT_MS = 12000;
    private static final int PROBE_TIMEOUT_MS = 3500;
    private static final String[] PUBLIC_CONNECTIVITY_PROBES = new String[]{
            "https://connect.rom.miui.com/generate_204",
            "https://www.baidu.com/"
    };

    private final SessionManager session;

    public static class ApiResult {
        public final boolean success;
        public final int httpCode;
        public final boolean unauthorized;
        public final String message;
        public final JSONObject data;
        public final JSONObject raw;

        public ApiResult(boolean success, int httpCode, boolean unauthorized, String message, JSONObject data, JSONObject raw) {
            this.success = success;
            this.httpCode = httpCode;
            this.unauthorized = unauthorized;
            this.message = message;
            this.data = data;
            this.raw = raw;
        }
    }

    public ApiClient(Context context) {
        this.session = SessionManager.getInstance(context);
    }

    public ApiResult login(String phone, String password) {
        try {
            JSONObject body = new JSONObject();
            body.put("phone", phone);
            body.put("password", password);
            body.put("device_id", session.getDeviceId());
            body.put("device_name", session.getDeviceName());
            ApiResult res = request("POST", "/api/users/login", body, false);
            if (res.success && res.data != null) {
                String token = res.data.optString("token", "");
                if (!TextUtils.isEmpty(token)) {
                    session.saveLogin(token, res.data.optJSONObject("user"), res.data.optString("expires_at", ""));
                }
            }
            return res;
        } catch (Exception e) {
            return errorResult(e);
        }
    }

    public ApiResult sendCode(String phone) {
        try {
            JSONObject body = new JSONObject();
            body.put("phone", phone);
            return request("POST", "/api/users/send-code", body, false);
        } catch (Exception e) {
            return errorResult(e);
        }
    }

    public ApiResult loginByCode(String phone, String code) {
        try {
            JSONObject body = new JSONObject();
            body.put("phone", phone);
            body.put("code", code);
            body.put("device_id", session.getDeviceId());
            body.put("device_name", session.getDeviceName());
            ApiResult res = request("POST", "/api/users/login-by-code", body, false);
            if (res.success && res.data != null) {
                String token = res.data.optString("token", "");
                if (!TextUtils.isEmpty(token)) {
                    session.saveLogin(token, res.data.optJSONObject("user"), res.data.optString("expires_at", ""));
                }
            }
            return res;
        } catch (Exception e) {
            return errorResult(e);
        }
    }

    public ApiResult syncDevice(JSONObject payload) {
        ApiResult res = request("POST", "/api/phone-control/device/sync", payload, true);
        if (res.success && res.data != null) {
            session.recordSyncSuccess();
            session.updatePolicyFromServer(res.data);
        } else {
            session.recordSyncFailure(res.unauthorized);
            evaluateAppNetworkBlockAfterFailure(res);
        }
        return res;
    }

    public ApiResult fetchPolicy() {
        ApiResult res = request("GET", "/api/phone-control/device/policy", null, true);
        if (res.success && res.data != null) {
            session.recordSyncSuccess();
            session.updatePolicyFromServer(res.data);
        } else {
            session.recordSyncFailure(res.unauthorized);
            evaluateAppNetworkBlockAfterFailure(res);
        }
        return res;
    }

    private void evaluateAppNetworkBlockAfterFailure(ApiResult res) {
        if (res == null) {
            return;
        }
        if (res.httpCode > 0) {
            session.recordAppNetworkBlockProbeResult(false, true, res.httpCode);
            return;
        }
        boolean sysValidated = session.isSystemNetworkValidated();
        if (!sysValidated) {
            session.recordAppNetworkBlockProbeResult(false, false, 0);
            return;
        }
        boolean publicOk = probePublicConnectivity();
        session.recordAppNetworkBlockProbeResult(true, publicOk, 0);
    }

    /**
     * Probes lightweight public HTTPS endpoints to verify whether THIS app has general internet access.
     * If system ConnectivityManager reports VALIDATED internet yet both our server and all public probes fail
     * at socket/DNS level, the OS firewall / OEM network control has explicitly blocked this app.
     */
    public boolean probePublicConnectivity() {
        for (String endpoint : PUBLIC_CONNECTIVITY_PROBES) {
            HttpURLConnection conn = null;
            try {
                URL url = new URL(endpoint);
                conn = (HttpURLConnection) url.openConnection();
                conn.setInstanceFollowRedirects(false);
                conn.setRequestMethod("HEAD");
                conn.setConnectTimeout(PROBE_TIMEOUT_MS);
                conn.setReadTimeout(PROBE_TIMEOUT_MS);
                int code = conn.getResponseCode();
                if (code >= 100 && code < 600) {
                    return true;
                }
            } catch (Throwable ignored) {
            } finally {
                if (conn != null) {
                    conn.disconnect();
                }
            }
        }
        return false;
    }

    public ApiResult reportClientAutoUnlock(String reason, long unlockedAtMs) {
        try {
            JSONObject body = new JSONObject();
            body.put("device_id", session.getDeviceId());
            body.put("device_name", session.getDeviceName());
            body.put("reason", !TextUtils.isEmpty(reason) ? reason : "max_24h_exceeded");
            body.put("unlocked_at", SessionManager.formatIsoUtcMillis(unlockedAtMs > 0L ? unlockedAtMs : session.getTrustedNowMillis()));
            body.put("is_locked", 0);
            body.put("remaining_recovery_codes", session.getRemainingRecoveryCodeCount());
            ApiResult res = request("POST", "/api/phone-control/device/client-unlock", body, true);
            if (res.success) {
                session.clearPendingClientUnlockSync();
                if (res.data != null && res.data.has("is_locked")) {
                    session.updatePolicyFromServer(res.data);
                }
            }
            return res;
        } catch (Exception e) {
            return errorResult(e);
        }
    }

    public ApiResult pushRecoveryCodesToWechat() {
        try {
            JSONArray codes = session.getUnusedRecoveryCodesArray();
            if (codes.length() == 0) {
                return new ApiResult(false, 0, false, "暂无可用离线应急恢复码", null, null);
            }
            JSONObject body = new JSONObject();
            body.put("device_id", session.getDeviceId());
            body.put("device_name", session.getDeviceName());
            body.put("recovery_codes", codes);
            body.put("total_count", SessionManager.RECOVERY_CODE_COUNT);
            body.put("unused_count", codes.length());
            ApiResult res = request("POST", "/api/phone-control/device/push-recovery-codes", body, true);
            if (res.success) {
                session.markRecoveryCodesPushedToWechat();
            }
            return res;
        } catch (Exception e) {
            return errorResult(e);
        }
    }

    public ApiResult requestUnlock(String reason, String fgPkg, String fgApp, int todaySeconds, int dailyLimitMinutes) {
        try {
            JSONObject body = new JSONObject();
            body.put("reason", TextUtils.isEmpty(reason) ? "孩子申请家长开启手机使用权限" : reason);
            body.put("device_id", session.getDeviceId());
            body.put("device_name", session.getDeviceName());
            body.put("current_foreground_pkg", fgPkg != null ? fgPkg : "");
            body.put("current_foreground_app", fgApp != null ? fgApp : "");
            body.put("today_total_seconds", todaySeconds);
            body.put("daily_limit_minutes", dailyLimitMinutes);
            return request("POST", "/api/phone-control/device/request-unlock", body, true);
        } catch (Exception e) {
            return errorResult(e);
        }
    }

    public ApiResult sendParentSmsCode() {
        try {
            ApiResult res = request("POST", "/api/phone-control/device/send-parent-code", new JSONObject(), true);
            if (res.success || res.httpCode != 404) {
                return res;
            }
            String phone = session.getUserPhone();
            if (!TextUtils.isEmpty(phone)) {
                JSONObject body = new JSONObject();
                body.put("phone", phone);
                return request("POST", "/api/users/send-code", body, false);
            }
            return res;
        } catch (Exception e) {
            return errorResult(e);
        }
    }

    public ApiResult verifyParentSmsCode(String code, boolean unlock) {
        try {
            JSONObject body = new JSONObject();
            body.put("code", code);
            body.put("unlock", unlock);
            body.put("device_id", session.getDeviceId());
            ApiResult res = request("POST", "/api/phone-control/device/verify-parent-code", body, true);
            if (res.success) {
                session.recordSyncSuccess();
                int passSec = res.data != null ? res.data.optInt("settings_pass_seconds", 180) : 180;
                session.grantParentSettingsPass(Math.max(60, passSec) * 1000L);
                if (unlock) {
                    session.setLocked(false);
                    session.clearPendingClientUnlockSync();
                    JSONObject policyObj = res.data != null ? res.data.optJSONObject("policy") : null;
                    if (policyObj != null) {
                        session.updatePolicyFromServer(policyObj);
                    } else if (res.data != null && res.data.has("is_locked")) {
                        session.updatePolicyFromServer(res.data);
                    }
                }
            } else if (res.unauthorized) {
                session.recordSyncFailure(true);
            }
            return res;
        } catch (Exception e) {
            return errorResult(e);
        }
    }

    public ApiResult getWechatMpInfo() {
        ApiResult res = request("GET", "/api/wechat/mp/info", null, true);
        if (res.success && res.data != null) {
            boolean bound = res.data.optBoolean("bound", false);
            String openId = res.data.optString("wx_openid", "");
            session.setWxMpBound(bound, openId);
        }
        return res;
    }

    public ApiResult createWechatMpBindQrCode() {
        return request("POST", "/api/wechat/mp/bind/qrcode", new JSONObject(), true);
    }

    public ApiResult pollWechatMpBindStatus(String bindToken) {
        try {
            String encoded = URLEncoder.encode(bindToken != null ? bindToken : "", "UTF-8");
            ApiResult res = request("GET", "/api/wechat/mp/bind/status?bindToken=" + encoded, null, true);
            if (res.success && res.data != null) {
                String status = res.data.optString("status", "");
                boolean bound = res.data.optBoolean("bound", false) || "confirmed".equalsIgnoreCase(status);
                String openId = res.data.optString("wx_openid", res.data.optString("openid", ""));
                if (bound) {
                    session.setWxMpBound(true, openId);
                }
            }
            return res;
        } catch (Exception e) {
            return errorResult(e);
        }
    }

    private static final int MAX_RESPONSE_CHARS = 512 * 1024;
    private static final int MAX_BITMAP_BYTES = 2 * 1024 * 1024;

    public Bitmap downloadBitmap(String imageUrl) {
        if (TextUtils.isEmpty(imageUrl)) {
            return null;
        }
        HttpURLConnection conn = null;
        try {
            URL url = new URL(imageUrl);
            String protocol = url.getProtocol() != null ? url.getProtocol().toLowerCase() : "";
            if (!"https".equals(protocol)) {
                return null;
            }
            conn = (HttpURLConnection) url.openConnection();
            conn.setInstanceFollowRedirects(true);
            conn.setConnectTimeout(CONNECT_TIMEOUT_MS);
            conn.setReadTimeout(READ_TIMEOUT_MS);
            if (conn.getResponseCode() >= 200 && conn.getResponseCode() < 300) {
                int contentLength = conn.getContentLength();
                if (contentLength > MAX_BITMAP_BYTES) {
                    return null;
                }
                try (InputStream is = conn.getInputStream()) {
                    java.io.ByteArrayOutputStream baos = new java.io.ByteArrayOutputStream();
                    byte[] buf = new byte[8192];
                    int total = 0;
                    int n;
                    while ((n = is.read(buf)) != -1) {
                        total += n;
                        if (total > MAX_BITMAP_BYTES) {
                            return null;
                        }
                        baos.write(buf, 0, n);
                    }
                    byte[] data = baos.toByteArray();
                    return BitmapFactory.decodeByteArray(data, 0, data.length);
                }
            }
        } catch (Throwable ignored) {
        } finally {
            if (conn != null) {
                conn.disconnect();
            }
        }
        return null;
    }

    private ApiResult request(String method, String path, JSONObject jsonBody, boolean requireAuth) {
        HttpURLConnection conn = null;
        try {
            String fullUrl = session.getServerBaseUrl() + path;
            URL url = new URL(fullUrl);
            conn = (HttpURLConnection) url.openConnection();
            conn.setInstanceFollowRedirects(false);
            conn.setRequestMethod(method);
            conn.setConnectTimeout(CONNECT_TIMEOUT_MS);
            conn.setReadTimeout(READ_TIMEOUT_MS);
            conn.setRequestProperty("Accept", "application/json");
            conn.setRequestProperty("Content-Type", "application/json; charset=UTF-8");

            if (requireAuth) {
                String token = session.getToken();
                if (TextUtils.isEmpty(token)) {
                    return new ApiResult(false, 401, true, "未登录或登录令牌为空", null, null);
                }
                conn.setRequestProperty("Authorization", "Bearer " + token);
            }

            if (jsonBody != null && ("POST".equals(method) || "PUT".equals(method) || "PATCH".equals(method))) {
                conn.setDoOutput(true);
                byte[] bytes = jsonBody.toString().getBytes(StandardCharsets.UTF_8);
                conn.setFixedLengthStreamingMode(bytes.length);
                try (OutputStream os = conn.getOutputStream()) {
                    os.write(bytes);
                }
            }

            int code = conn.getResponseCode();
            InputStream stream = code >= 400 ? conn.getErrorStream() : conn.getInputStream();
            String respText = readAll(stream);

            JSONObject raw = TextUtils.isEmpty(respText) ? new JSONObject() : new JSONObject(respText);
            boolean ok = raw.has("success") ? raw.optBoolean("success", false) : (code >= 200 && code < 300);
            String msg = raw.optString("message", raw.optString("error", ok ? "请求成功" : "请求失败 (" + code + ")"));
            JSONObject data = raw.optJSONObject("data");
            if (data == null && ok && raw.length() > 0) {
                data = raw;
            }
            boolean unauthorized = (code == 401);
            return new ApiResult(ok, code, unauthorized, msg, data, raw);
        } catch (Exception e) {
            return errorResult(e);
        } finally {
            if (conn != null) {
                conn.disconnect();
            }
        }
    }

    private static String readAll(InputStream is) {
        if (is == null) {
            return "";
        }
        try (BufferedReader reader = new BufferedReader(new InputStreamReader(is, StandardCharsets.UTF_8))) {
            StringBuilder sb = new StringBuilder();
            char[] buf = new char[4096];
            int n;
            while ((n = reader.read(buf)) != -1) {
                if (sb.length() + n > MAX_RESPONSE_CHARS) {
                    sb.append(buf, 0, Math.max(0, MAX_RESPONSE_CHARS - sb.length()));
                    break;
                }
                sb.append(buf, 0, n);
            }
            return sb.toString();
        } catch (Exception e) {
            return "";
        }
    }

    private static ApiResult errorResult(Exception e) {
        String msg = e.getMessage();
        if (TextUtils.isEmpty(msg)) {
            msg = e.getClass().getSimpleName();
        }
        return new ApiResult(false, 0, false, "网络异常: " + msg, null, null);
    }
}
