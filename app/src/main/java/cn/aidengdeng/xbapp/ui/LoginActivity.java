package cn.aidengdeng.xbapp.ui;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.DialogInterface;
import android.content.Intent;
import android.graphics.Color;
import android.os.Bundle;
import android.os.CountDownTimer;
import android.text.TextUtils;
import android.view.View;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONObject;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import cn.aidengdeng.xbapp.R;
import cn.aidengdeng.xbapp.api.ApiClient;
import cn.aidengdeng.xbapp.api.SessionManager;

/**
 * Login screen supporting Password login, SMS Verification Code login, and Server URL configuration.
 */
public class LoginActivity extends Activity {
    private SessionManager session;
    private ApiClient apiClient;
    private final ExecutorService executor = Executors.newSingleThreadExecutor();

    private boolean isCodeTab = false;
    private CountDownTimer codeTimer;

    private TextView tvDeviceBanner;
    private TextView tvDeviceIdInfo;
    private TextView tvServerUrlInfo;
    private TextView tvLoginStatus;
    private Button btnTabPassword;
    private Button btnTabCode;
    private Button btnSendCode;
    private Button btnLogin;
    private Button btnServerConfig;
    private EditText etPhone;
    private EditText etPassword;
    private EditText etCode;
    private LinearLayout layoutPassword;
    private LinearLayout layoutCode;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        session = SessionManager.getInstance(this);
        apiClient = new ApiClient(this);

        if (session.isLoggedIn()) {
            goToMain();
            return;
        }

        setContentView(R.layout.activity_login);
        bindViews();
        refreshMeta();
    }

    private void bindViews() {
        tvDeviceBanner = findViewById(R.id.tvDeviceBanner);
        tvDeviceIdInfo = findViewById(R.id.tvDeviceIdInfo);
        tvServerUrlInfo = findViewById(R.id.tvServerUrlInfo);
        tvLoginStatus = findViewById(R.id.tvLoginStatus);
        btnTabPassword = findViewById(R.id.btnTabPassword);
        btnTabCode = findViewById(R.id.btnTabCode);
        btnSendCode = findViewById(R.id.btnSendCode);
        btnLogin = findViewById(R.id.btnLogin);
        btnServerConfig = findViewById(R.id.btnServerConfig);
        etPhone = findViewById(R.id.etPhone);
        etPassword = findViewById(R.id.etPassword);
        etCode = findViewById(R.id.etCode);
        layoutPassword = findViewById(R.id.layoutPassword);
        layoutCode = findViewById(R.id.layoutCode);

        btnTabPassword.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                switchTab(false);
            }
        });

        btnTabCode.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                switchTab(true);
            }
        });

        btnServerConfig.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                showServerConfigDialog();
            }
        });

        btnSendCode.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                doSendCode();
            }
        });

        btnLogin.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                doLogin();
            }
        });
    }

    private void refreshMeta() {
        tvDeviceBanner.setText(session.getDisplayHardwareBanner());
        tvDeviceIdInfo.setText("设备ID: " + session.getDeviceId());
        tvServerUrlInfo.setText("服务器: " + session.getServerBaseUrl());
    }

    private void switchTab(boolean codeTab) {
        isCodeTab = codeTab;
        tvLoginStatus.setVisibility(View.GONE);
        if (codeTab) {
            btnTabCode.setBackgroundResource(R.drawable.bg_btn_primary);
            btnTabCode.setTextColor(Color.WHITE);
            btnTabPassword.setBackgroundColor(Color.TRANSPARENT);
            btnTabPassword.setTextColor(Color.parseColor("#4B5563"));
            layoutPassword.setVisibility(View.GONE);
            layoutCode.setVisibility(View.VISIBLE);
        } else {
            btnTabPassword.setBackgroundResource(R.drawable.bg_btn_primary);
            btnTabPassword.setTextColor(Color.WHITE);
            btnTabCode.setBackgroundColor(Color.TRANSPARENT);
            btnTabCode.setTextColor(Color.parseColor("#4B5563"));
            layoutPassword.setVisibility(View.VISIBLE);
            layoutCode.setVisibility(View.GONE);
        }
    }

    private void showServerConfigDialog() {
        final LinearLayout container = new LinearLayout(this);
        container.setOrientation(LinearLayout.VERTICAL);
        int pad = Math.round(18 * getResources().getDisplayMetrics().density);
        container.setPadding(pad, pad / 2, pad, 0);

        final EditText input = new EditText(this);
        input.setText(session.getServerBaseUrl());
        input.setHint("https://b.aidengdeng.cn");
        input.setSingleLine(true);
        container.addView(input);

        LinearLayout presets = new LinearLayout(this);
        presets.setOrientation(LinearLayout.HORIZONTAL);
        Button btnProd = new Button(this);
        btnProd.setText("正式服");
        btnProd.setAllCaps(false);
        btnProd.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                input.setText(SessionManager.DEFAULT_BASE_URL);
            }
        });
        Button btnLocal = new Button(this);
        btnLocal.setText("模拟器 10.0.2.2:8000");
        btnLocal.setAllCaps(false);
        btnLocal.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                input.setText("http://10.0.2.2:8000");
            }
        });
        presets.addView(btnProd);
        presets.addView(btnLocal);
        container.addView(presets);

        new AlertDialog.Builder(this)
                .setTitle("服务器地址配置")
                .setView(container)
                .setPositiveButton("保存", new DialogInterface.OnClickListener() {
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
            refreshMeta();
            Toast.makeText(LoginActivity.this, "已更新服务器: " + session.getServerBaseUrl(), Toast.LENGTH_SHORT).show();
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
                        refreshMeta();
                        Toast.makeText(LoginActivity.this, "已切换至自建服务器: " + session.getServerBaseUrl(), Toast.LENGTH_LONG).show();
                    }
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private void doSendCode() {
        final String phone = etPhone.getText().toString().trim();
        if (TextUtils.isEmpty(phone) || phone.length() < 11) {
            showError("请先输入正确的11位手机号");
            return;
        }
        tvLoginStatus.setVisibility(View.GONE);
        btnSendCode.setEnabled(false);
        executor.execute(new Runnable() {
            @Override
            public void run() {
                final ApiClient.ApiResult res = apiClient.sendCode(phone);
                runOnUiThread(new Runnable() {
                    @Override
                    public void run() {
                        if (res.success) {
                            Toast.makeText(LoginActivity.this, "验证码已发送", Toast.LENGTH_SHORT).show();
                            startCountdown();
                        } else {
                            btnSendCode.setEnabled(true);
                            showError(res.message);
                        }
                    }
                });
            }
        });
    }

    private void startCountdown() {
        if (codeTimer != null) {
            codeTimer.cancel();
        }
        codeTimer = new CountDownTimer(60000L, 1000L) {
            @Override
            public void onTick(long millisUntilFinished) {
                btnSendCode.setText((millisUntilFinished / 1000L) + "s");
            }

            @Override
            public void onFinish() {
                btnSendCode.setEnabled(true);
                btnSendCode.setText("获取验证码");
            }
        }.start();
    }

    private void doLogin() {
        final String phone = etPhone.getText().toString().trim();
        if (TextUtils.isEmpty(phone)) {
            showError("请输入手机号");
            return;
        }
        final String secret = isCodeTab
                ? etCode.getText().toString().trim()
                : etPassword.getText().toString().trim();
        if (TextUtils.isEmpty(secret)) {
            showError(isCodeTab ? "请输入短信验证码" : "请输入账号密码");
            return;
        }

        tvLoginStatus.setVisibility(View.GONE);
        btnLogin.setEnabled(false);
        btnLogin.setText("正在登录...");

        executor.execute(new Runnable() {
            @Override
            public void run() {
                final ApiClient.ApiResult res = isCodeTab
                        ? apiClient.loginByCode(phone, secret)
                        : apiClient.login(phone, secret);
                runOnUiThread(new Runnable() {
                    @Override
                    public void run() {
                        btnLogin.setEnabled(true);
                        btnLogin.setText("登录并绑定设备");
                        if (res.success && session.isLoggedIn()) {
                            JSONObject welcome = res.data != null ? res.data.optJSONObject("phone_control_welcome") : null;
                            if (welcome != null && welcome.optBoolean("sent", false)) {
                                Toast.makeText(LoginActivity.this,
                                        "✅ 登录成功！已向家长微信服务号推送首条管控入口通知",
                                        Toast.LENGTH_LONG).show();
                            } else if (!session.isWxMpBound()) {
                                Toast.makeText(LoginActivity.this,
                                        "登录成功！请点首页「关注服务号」或在登登AI大屏绑定账户",
                                        Toast.LENGTH_LONG).show();
                            } else {
                                Toast.makeText(LoginActivity.this, "登录成功", Toast.LENGTH_SHORT).show();
                            }
                            goToMain();
                        } else {
                            showError(res.message);
                        }
                    }
                });
            }
        });
    }

    private void showError(String msg) {
        tvLoginStatus.setText(msg);
        tvLoginStatus.setVisibility(View.VISIBLE);
    }

    private void goToMain() {
        Intent intent = new Intent(this, MainActivity.class);
        startActivity(intent);
        finish();
    }

    @Override
    protected void onDestroy() {
        if (codeTimer != null) {
            codeTimer.cancel();
        }
        executor.shutdownNow();
        super.onDestroy();
    }
}
