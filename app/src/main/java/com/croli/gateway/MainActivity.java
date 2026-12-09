package com.croli.gateway;

import android.Manifest;
import android.animation.ArgbEvaluator;
import android.animation.ValueAnimator;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.res.ColorStateList;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.LayoutInflater;
import android.view.MotionEvent;
import android.view.View;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.appcompat.app.AlertDialog;
import androidx.appcompat.app.AppCompatActivity;
import androidx.coordinatorlayout.widget.CoordinatorLayout;
import androidx.core.app.ActivityCompat;
import androidx.core.content.ContextCompat;

import com.google.android.material.button.MaterialButton;
import com.google.android.material.card.MaterialCardView;
import com.google.android.material.chip.Chip;
import com.google.android.material.chip.ChipGroup;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.google.android.material.materialswitch.MaterialSwitch;
import com.google.android.material.progressindicator.LinearProgressIndicator;
import com.google.android.material.snackbar.Snackbar;
import com.google.android.material.textfield.TextInputEditText;
import com.google.android.material.textfield.TextInputLayout;

import java.text.NumberFormat;
import java.util.Locale;

/**
 * Croli 本地网关主界面（Material 3）。
 */
public class MainActivity extends AppCompatActivity {

    /** LoginActivity 登录注册成功后会置为 true，onResume 中检测并重启网关。 */
    public static volatile boolean pendingRestart = false;

    private static final int REQ_LOGIN = 1001;
    private static final int REQ_NOTIF_PERM = 1002;

    private static final int STATE_NONE = -1;
    private static final int STATE_STOPPED = 0;
    private static final int STATE_RUNNING = 1;
    private static final int STATE_ERROR = 2;

    private static final int MAX_LOG_LINES = 300;

    // 视图引用
    private CoordinatorLayout rootCoordinator;
    private TextView tvHeaderSubtitle;

    // 1. 网关状态卡片
    private MaterialCardView cardGateway;
    private LinearLayout layoutStatusBadge;
    private View viewStatusDot;
    private TextView tvGatewayStatus;
    private TextView tvGatewayDetail;
    private TextView tvGatewayUrl;
    private MaterialButton btnCopyUrl;
    private MaterialButton btnToggleGateway;

    // 2. 积分卡片
    private TextView tvCreditsBalance;
    private TextView tvCheckinResult;
    private LinearProgressIndicator progressCheckin;
    private MaterialButton btnRefreshBalance;
    private MaterialButton btnCheckin;
    private MaterialSwitch switchAutoCheckin;

    // 3. 使用说明卡片
    private LinearLayout rowGuideBaseUrl;
    private TextView tvGuideBaseUrl;
    private LinearLayout rowGuideApiKey;
    private ChipGroup chipGroupModels;

    // 4. 操作按钮组
    private MaterialButton btnLoginRegister;
    private MaterialButton btnEditCreds;
    private MaterialButton btnTokenRegister;

    // 5. 日志区
    private TextView tvLogsCount;
    private MaterialButton btnCopyLogs;
    private MaterialButton btnClearLogs;
    private ScrollView scrollLogs;
    private TextView tvLogs;

    // 运行态
    private final Handler uiHandler = new Handler(Looper.getMainLooper());
    private int currentVisualState = STATE_NONE;
    private int currentCardBgColor = 0;
    private int currentCardStrokeColor = 0;
    private ValueAnimator cardColorAnimator;

    private String lastLogSnapshot = null;
    private String lastCheckinSummary = "";
    private int lastKnownBalance = -1;
    private volatile boolean checkinBusy = false;
    private volatile boolean balanceBusy = false;
    private boolean startGatewayAfterPerm = false;

    private final Runnable tickRunnable = new Runnable() {
        @Override
        public void run() {
            refreshGatewayUi(true);
            refreshLogsUi();
            uiHandler.postDelayed(this, 1000L);
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_main);

        bindViews();
        setupListeners();
        requestNotificationPermissionIfNeeded(false);

        refreshAllUi(false);

        // 打开 App 自动签到逻辑，或拉取当前余额
        Creds c = Creds.load(this);
        if (Prefs.autoCheckin(this) && !Daily.doneToday(this) && c.canCheckIn()) {
            performCheckin(true, true);
        } else if (c.canCheckIn()) {
            refreshBalanceAsync(false);
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (pendingRestart) {
            pendingRestart = false;
            showSnack("凭据已更新，正在重启网关…");
            restartGateway();
            if (Creds.load(this).canCheckIn()) {
                refreshBalanceAsync(false);
            }
        }
        refreshAllUi(currentVisualState != STATE_NONE);
        uiHandler.removeCallbacks(tickRunnable);
        uiHandler.postDelayed(tickRunnable, 1000L);
    }

    @Override
    protected void onPause() {
        uiHandler.removeCallbacks(tickRunnable);
        super.onPause();
    }

    @Override
    protected void onDestroy() {
        uiHandler.removeCallbacksAndMessages(null);
        if (cardColorAnimator != null) {
            cardColorAnimator.cancel();
            cardColorAnimator = null;
        }
        super.onDestroy();
    }

    // ------------------------------------------------------------ 视图初始化

    private void bindViews() {
        rootCoordinator = findViewById(R.id.root_coordinator);
        tvHeaderSubtitle = findViewById(R.id.tv_header_subtitle);

        cardGateway = findViewById(R.id.card_gateway);
        layoutStatusBadge = findViewById(R.id.layout_status_badge);
        viewStatusDot = findViewById(R.id.view_status_dot);
        tvGatewayStatus = findViewById(R.id.tv_gateway_status);
        tvGatewayDetail = findViewById(R.id.tv_gateway_detail);
        tvGatewayUrl = findViewById(R.id.tv_gateway_url);
        btnCopyUrl = findViewById(R.id.btn_copy_url);
        btnToggleGateway = findViewById(R.id.btn_toggle_gateway);

        tvCreditsBalance = findViewById(R.id.tv_credits_balance);
        tvCheckinResult = findViewById(R.id.tv_checkin_result);
        progressCheckin = findViewById(R.id.progress_checkin);
        btnRefreshBalance = findViewById(R.id.btn_refresh_balance);
        btnCheckin = findViewById(R.id.btn_checkin);
        switchAutoCheckin = findViewById(R.id.switch_auto_checkin);

        rowGuideBaseUrl = findViewById(R.id.row_guide_base_url);
        tvGuideBaseUrl = findViewById(R.id.tv_guide_base_url);
        rowGuideApiKey = findViewById(R.id.row_guide_api_key);
        chipGroupModels = findViewById(R.id.chip_group_models);

        btnLoginRegister = findViewById(R.id.btn_login_register);
        btnEditCreds = findViewById(R.id.btn_edit_creds);
        btnTokenRegister = findViewById(R.id.btn_token_register);

        tvLogsCount = findViewById(R.id.tv_logs_count);
        btnCopyLogs = findViewById(R.id.btn_copy_logs);
        btnClearLogs = findViewById(R.id.btn_clear_logs);
        scrollLogs = findViewById(R.id.scroll_logs);
        tvLogs = findViewById(R.id.tv_logs);
    }

    private void setupListeners() {
        // 复制网关地址
        btnCopyUrl.setOnClickListener(v -> copyText("网关地址", currentBaseUrl()));

        // 启动 / 停止网关
        btnToggleGateway.setOnClickListener(v -> {
            if (GatewayService.isRunning()) {
                stopGateway();
            } else {
                startGateway();
            }
        });

        // 积分与签到
        btnRefreshBalance.setOnClickListener(v -> refreshBalanceAsync(true));
        btnCheckin.setOnClickListener(v -> performCheckin(false, false));

        switchAutoCheckin.setChecked(Prefs.autoCheckin(this));
        switchAutoCheckin.setOnCheckedChangeListener((buttonView, isChecked) -> {
            Prefs.setAutoCheckin(this, isChecked);
            showSnack(isChecked ? "已开启打开 App 自动签到" : "已关闭自动签到");
        });

        // 使用说明点击复制
        rowGuideBaseUrl.setOnClickListener(v -> copyText("Base URL", currentBaseUrl()));
        rowGuideApiKey.setOnClickListener(v -> copyText("API Key", "sk-croli"));

        int chipCount = chipGroupModels.getChildCount();
        for (int i = 0; i < chipCount; i++) {
            View child = chipGroupModels.getChildAt(i);
            if (child instanceof Chip) {
                Chip chip = (Chip) child;
                chip.setOnClickListener(v -> {
                    String model = chip.getText() != null ? chip.getText().toString() : "";
                    if (!model.isEmpty()) {
                        copyText("模型名称 " + model, model);
                    }
                });
            }
        }

        // 操作按钮组
        btnLoginRegister.setOnClickListener(v -> openLoginActivity());
        btnEditCreds.setOnClickListener(v -> showEditCredsDialog());
        btnTokenRegister.setOnClickListener(v -> showTokenRegisterDialog());

        // 日志区操作与嵌套滚动优化
        btnCopyLogs.setOnClickListener(v -> {
            String raw = Lg.tail();
            if (raw.isEmpty()) {
                showSnack("当前没有可复制的日志");
            } else {
                copyText("运行日志", raw);
            }
        });

        btnClearLogs.setOnClickListener(v -> {
            Lg.clear();
            lastLogSnapshot = null;
            refreshLogsUi();
            showSnack("日志已清空");
        });

        scrollLogs.setOnTouchListener((v, event) -> {
            if (v.getParent() != null) {
                int action = event.getAction() & MotionEvent.ACTION_MASK;
                if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
                    v.getParent().requestDisallowInterceptTouchEvent(false);
                } else {
                    v.getParent().requestDisallowInterceptTouchEvent(true);
                }
            }
            return false;
        });
    }

    // ------------------------------------------------------------ 网关控制

    private void startGateway() {
        Creds c = Creds.load(this);
        if (!c.valid()) {
            Lg.w("启动被拦截：凭据不完整");
            refreshLogsUi();
            Snackbar.make(rootCoordinator, "尚未配置完整凭据，请先登录或填写凭据", Snackbar.LENGTH_LONG)
                    .setAction("去登录", v -> openLoginActivity())
                    .show();
            return;
        }

        if (requestNotificationPermissionIfNeeded(true)) {
            return;
        }

        startGatewayServiceNow();
    }

    private void startGatewayServiceNow() {
        try {
            Intent intent = new Intent(this, GatewayService.class)
                    .setAction(GatewayService.ACTION_START);
            startForegroundService(intent);
            showSnack("正在启动本地网关…");
            scheduleFastStatusChecks();
        } catch (Exception e) {
            Lg.w("启动服务异常: " + e);
            showSnack("启动服务失败：" + e.getMessage());
            refreshAllUi(true);
        }
    }

    private void stopGateway() {
        try {
            Intent intent = new Intent(this, GatewayService.class)
                    .setAction(GatewayService.ACTION_STOP);
            startService(intent);
            showSnack("已发送停止网关指令");
            scheduleFastStatusChecks();
        } catch (Exception e) {
            Lg.w("停止服务异常: " + e);
            showSnack("停止服务失败：" + e.getMessage());
            refreshAllUi(true);
        }
    }

    private void restartGateway() {
        Creds c = Creds.load(this);
        if (!c.valid()) {
            refreshAllUi(true);
            return;
        }
        if (GatewayService.isRunning()) {
            try {
                startService(new Intent(this, GatewayService.class)
                        .setAction(GatewayService.ACTION_STOP));
            } catch (Exception e) {
                Lg.w("重启前停止网关异常: " + e);
            }
            uiHandler.postDelayed(() -> {
                if (!isFinishing() && !isDestroyed()) {
                    startGatewayServiceNow();
                }
            }, 300L);
        } else {
            startGateway();
        }
    }

    private void scheduleFastStatusChecks() {
        uiHandler.postDelayed(() -> refreshAllUi(true), 150L);
        uiHandler.postDelayed(() -> refreshAllUi(true), 450L);
        uiHandler.postDelayed(() -> refreshAllUi(true), 900L);
    }

    // ------------------------------------------------------------ 权限申请

    /**
     * Android 13+ 申请 POST_NOTIFICATIONS 权限。
     *
     * @param deferGatewayStart 若为 true 且需要弹窗申请，则在授权回调后再启动网关
     * @return 是否发起了异步权限弹窗
     */
    private boolean requestNotificationPermissionIfNeeded(boolean deferGatewayStart) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS)
                    != PackageManager.PERMISSION_GRANTED) {
                startGatewayAfterPerm = deferGatewayStart;
                ActivityCompat.requestPermissions(
                        this,
                        new String[]{Manifest.permission.POST_NOTIFICATIONS},
                        REQ_NOTIF_PERM);
                return true;
            }
        }
        return false;
    }

    @Override
    public void onRequestPermissionsResult(
            int requestCode,
            @NonNull String[] permissions,
            @NonNull int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode == REQ_NOTIF_PERM) {
            boolean granted = grantResults.length > 0
                    && grantResults[0] == PackageManager.PERMISSION_GRANTED;
            if (!granted) {
                Lg.w("未授予通知权限，前台服务通知可能无法显示");
            }
            if (startGatewayAfterPerm) {
                startGatewayAfterPerm = false;
                startGatewayServiceNow();
            }
        }
    }

    // ------------------------------------------------------------ 登录页回调

    @SuppressWarnings("deprecation")
    private void openLoginActivity() {
        startActivityForResult(new Intent(this, LoginActivity.class), REQ_LOGIN);
    }

    @Override
    @SuppressWarnings("deprecation")
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == REQ_LOGIN && resultCode == RESULT_OK) {
            refreshAllUi(true);
        }
    }

    // ------------------------------------------------------------ 签到与余额

    private void performCheckin(boolean skipIfDone, boolean isAuto) {
        if (checkinBusy) {
            if (!isAuto) showSnack("签到任务正在进行中，请稍候…");
            return;
        }
        Creds c = Creds.load(this);
        if (!c.canCheckIn()) {
            tvCheckinResult.setText("未配置 Access Token，请先用 TOKEN 注册或在编辑凭据中填写");
            if (!isAuto) {
                Snackbar.make(rootCoordinator, "签到需要 Access Token，请先配置", Snackbar.LENGTH_LONG)
                        .setAction("编辑凭据", v -> showEditCredsDialog())
                        .show();
            }
            return;
        }

        checkinBusy = true;
        progressCheckin.setVisibility(View.VISIBLE);
        btnCheckin.setEnabled(false);
        tvCheckinResult.setText(isAuto ? "正在执行自动签到与任务…" : "正在执行签到与每日任务…");

        Context appCtx = getApplicationContext();
        new Thread(() -> {
            Daily.Report r = Daily.run(appCtx, skipIfDone);
            uiHandler.post(() -> {
                checkinBusy = false;
                if (isFinishing() || isDestroyed()) return;

                progressCheckin.setVisibility(View.GONE);
                btnCheckin.setEnabled(true);

                if (r.balanceAfter >= 0) {
                    lastKnownBalance = r.balanceAfter;
                    tvCreditsBalance.setText(formatCredits(r.balanceAfter));
                } else if (r.balanceBefore >= 0) {
                    lastKnownBalance = r.balanceBefore;
                    tvCreditsBalance.setText(formatCredits(r.balanceBefore));
                }

                if (r.error != null && !r.error.isEmpty()) {
                    lastCheckinSummary = "签到失败：" + r.error;
                    Lg.w(lastCheckinSummary);
                    tvCheckinResult.setText(lastCheckinSummary);
                    showSnack(lastCheckinSummary);
                } else {
                    int gained = r.gained();
                    String summary = r.summary();
                    if (gained > 0) {
                        lastCheckinSummary = "今日已获 +" + gained + " 积分（" + summary + "）";
                    } else {
                        lastCheckinSummary = summary;
                    }
                    Lg.i("每日任务结果: " + lastCheckinSummary
                            + (r.balanceAfter >= 0 ? " · 余额 " + r.balanceAfter : ""));
                    tvCheckinResult.setText(lastCheckinSummary);
                    showSnack(isAuto ? ("自动签到：" + lastCheckinSummary) : lastCheckinSummary);
                }
                refreshLogsUi();
            });
        }, "croli-daily-checkin").start();
    }

    private void refreshBalanceAsync(boolean userInitiated) {
        if (balanceBusy) return;
        Creds c = Creds.load(this);
        if (!c.canCheckIn()) {
            if (userInitiated) {
                Snackbar.make(rootCoordinator, "尚未配置 Access Token，无法查询积分", Snackbar.LENGTH_LONG)
                        .setAction("填凭据", v -> showEditCredsDialog())
                        .show();
            }
            return;
        }

        balanceBusy = true;
        if (userInitiated) {
            btnRefreshBalance.setEnabled(false);
        }
        final String token = c.accessToken;
        new Thread(() -> {
            int bal = Daily.balance(token);
            uiHandler.post(() -> {
                balanceBusy = false;
                if (isFinishing() || isDestroyed()) return;
                btnRefreshBalance.setEnabled(true);
                if (bal >= 0) {
                    lastKnownBalance = bal;
                    tvCreditsBalance.setText(formatCredits(bal));
                    if (userInitiated) {
                        showSnack("当前积分余额：" + formatCredits(bal));
                    }
                } else if (userInitiated) {
                    showSnack("查询余额失败，Access Token 可能已过期");
                }
            });
        }, "croli-balance").start();
    }

    // ------------------------------------------------------------ 对话框：编辑凭据

    private void showEditCredsDialog() {
        Creds current = Creds.load(this);
        int currentPort = Prefs.port(this);

        View view = LayoutInflater.from(this).inflate(R.layout.dialog_edit_creds, null, false);
        TextInputLayout tilCsk = view.findViewById(R.id.til_csk);
        TextInputEditText etCsk = view.findViewById(R.id.et_csk);
        TextInputLayout tilDevkey = view.findViewById(R.id.til_devkey);
        TextInputEditText etDevkey = view.findViewById(R.id.et_devkey);
        TextInputLayout tilDeviceId = view.findViewById(R.id.til_device_id);
        TextInputEditText etDeviceId = view.findViewById(R.id.et_device_id);
        TextInputEditText etLabel = view.findViewById(R.id.et_label);
        TextInputEditText etAccessToken = view.findViewById(R.id.et_access_token);
        TextInputLayout tilPort = view.findViewById(R.id.til_port);
        TextInputEditText etPort = view.findViewById(R.id.et_port);

        etCsk.setText(current.csk);
        etDevkey.setText(current.devkey);
        etDeviceId.setText(current.deviceId);
        etLabel.setText(current.label);
        etAccessToken.setText(current.accessToken);
        etPort.setText(String.valueOf(currentPort));

        AlertDialog dialog = new MaterialAlertDialogBuilder(this)
                .setTitle("编辑凭据")
                .setView(view)
                .setPositiveButton("保存", null)
                .setNegativeButton("取消", null)
                .setNeutralButton("清空凭据", null)
                .create();

        dialog.show();

        Button btnSave = dialog.getButton(AlertDialog.BUTTON_POSITIVE);
        btnSave.setOnClickListener(v -> {
            tilCsk.setError(null);
            tilDevkey.setError(null);
            tilDeviceId.setError(null);
            tilPort.setError(null);

            String csk = textOf(etCsk);
            String devkey = textOf(etDevkey).replaceAll("\\s+", "");
            String deviceId = textOf(etDeviceId).toLowerCase(Locale.US);
            String label = textOf(etLabel);
            String accessToken = normalizeToken(textOf(etAccessToken));
            String portStr = textOf(etPort);

            int newPort = Gateway.DEFAULT_PORT;
            if (!portStr.isEmpty()) {
                try {
                    newPort = Integer.parseInt(portStr);
                } catch (NumberFormatException e) {
                    newPort = -1;
                }
            }
            if (newPort < 1024 || newPort > 65535) {
                tilPort.setError("端口范围需在 1024 ~ 65535 之间");
                return;
            }

            boolean anyCredFilled = !csk.isEmpty() || !devkey.isEmpty() || !deviceId.isEmpty();
            if (anyCredFilled) {
                if (csk.isEmpty()) {
                    tilCsk.setError("请填写 CSK");
                    return;
                }
                if (devkey.isEmpty()) {
                    tilDevkey.setError("请填写设备私钥 PKCS#8");
                    return;
                }
                if (deviceId.length() != 64) {
                    tilDeviceId.setError("设备 ID 必须为 64 位十六进制字符串");
                    return;
                }
            }

            Creds updated = new Creds(csk, devkey, deviceId, label.isEmpty() ? "manual" : label);
            updated.accessToken = accessToken;
            if (accessToken.equals(current.accessToken)) {
                updated.refreshToken = current.refreshToken;
                updated.expiresAt = current.expiresAt;
            }
            Creds.save(this, updated);
            Prefs.setPort(this, newPort);
            Lg.i("已保存凭据配置（端口 " + newPort + "）");

            dialog.dismiss();
            refreshAllUi(true);

            if (GatewayService.isRunning() && updated.valid()) {
                showSnack("凭据已保存，正在重启网关…");
                restartGateway();
            } else {
                showSnack("凭据与设置已保存");
            }

            if (updated.canCheckIn() && !accessToken.equals(current.accessToken)) {
                refreshBalanceAsync(false);
            }
        });

        Button btnClear = dialog.getButton(AlertDialog.BUTTON_NEUTRAL);
        btnClear.setOnClickListener(v -> new MaterialAlertDialogBuilder(this)
                .setTitle("清空本地凭据")
                .setMessage("确定要清除本机保存的 CSK、设备私钥与 Token 吗？")
                .setPositiveButton("确认清空", (d, w) -> {
                    Creds.clear(this);
                    lastKnownBalance = -1;
                    lastCheckinSummary = "";
                    tvCreditsBalance.setText("--");
                    Lg.i("已清空本地凭据");
                    if (GatewayService.isRunning()) {
                        stopGateway();
                    }
                    dialog.dismiss();
                    refreshAllUi(true);
                    showSnack("本地凭据已清空");
                })
                .setNegativeButton("取消", null)
                .show());
    }

    // ------------------------------------------------------------ 对话框：用 TOKEN 注册设备

    private void showTokenRegisterDialog() {
        Creds current = Creds.load(this);

        View view = LayoutInflater.from(this).inflate(R.layout.dialog_token_register, null, false);
        TextInputLayout tilToken = view.findViewById(R.id.til_reg_token);
        TextInputEditText etToken = view.findViewById(R.id.et_reg_token);
        TextInputEditText etDeviceName = view.findViewById(R.id.et_reg_device_name);

        if (!current.accessToken.isEmpty()) {
            etToken.setText(current.accessToken);
        }
        String defaultDevName = !current.label.isEmpty()
                ? current.label
                : (Build.MODEL != null && !Build.MODEL.isEmpty() ? Build.MODEL : "android");
        etDeviceName.setText(defaultDevName);

        AlertDialog dialog = new MaterialAlertDialogBuilder(this)
                .setTitle("用 TOKEN 注册设备")
                .setView(view)
                .setPositiveButton("注册设备", null)
                .setNegativeButton("取消", null)
                .create();

        dialog.show();

        Button btnRegister = dialog.getButton(AlertDialog.BUTTON_POSITIVE);
        Button btnCancel = dialog.getButton(AlertDialog.BUTTON_NEGATIVE);

        btnRegister.setOnClickListener(v -> {
            tilToken.setError(null);
            final String token = normalizeToken(textOf(etToken));
            String devNameInput = textOf(etDeviceName);
            final String deviceName = devNameInput.isEmpty() ? "android" : devNameInput;

            if (token.isEmpty()) {
                tilToken.setError("请输入 Clerk Access Token");
                return;
            }

            btnRegister.setEnabled(false);
            btnRegister.setText("注册中…");
            btnCancel.setEnabled(false);
            etToken.setEnabled(false);
            etDeviceName.setEnabled(false);
            dialog.setCancelable(false);

            new Thread(() -> {
                try {
                    Lg.i("正在使用 TOKEN 获取账号 CSK…");
                    String csk = Registrar.fetchCsk(token);
                    if (csk == null || csk.isEmpty()) {
                        String errMsg = "获取 CSK 失败，请检查 Token 是否有效或已过期";
                        Lg.w(errMsg);
                        uiHandler.post(() -> {
                            if (isFinishing() || isDestroyed()) return;
                            restoreTokenDialogState(dialog, btnRegister, btnCancel, etToken, etDeviceName);
                            tilToken.setError(errMsg);
                            refreshLogsUi();
                        });
                        return;
                    }

                    Lg.i("已获取 CSK (" + csk.substring(0, Math.min(12, csk.length())) + "…)，正在注册设备…");
                    Registrar.Result r = Registrar.register(token, null, deviceName);
                    if (!r.ok) {
                        StringBuilder errSb = new StringBuilder("设备注册失败：").append(r.error);
                        if ("account_device_limit".equals(r.error)) {
                            errSb.append("（设备名额已满，请先前往 croli.net 删除不用的设备）");
                        }
                        String errMsg = errSb.toString();
                        Lg.w(errMsg);
                        uiHandler.post(() -> {
                            if (isFinishing() || isDestroyed()) return;
                            restoreTokenDialogState(dialog, btnRegister, btnCancel, etToken, etDeviceName);
                            tilToken.setError(errMsg);
                            refreshLogsUi();
                        });
                        return;
                    }

                    Creds nc = new Creds(csk, r.pkcs8, r.deviceId, deviceName);
                    nc.accessToken = token;
                    Creds.save(MainActivity.this, nc);
                    Lg.i("TOKEN 设备注册成功: device=" + r.deviceId.substring(0, 12) + "…");

                    uiHandler.post(() -> {
                        if (isFinishing() || isDestroyed()) return;
                        dialog.dismiss();
                        refreshAllUi(true);
                        showSnack("设备注册成功，正在启动网关…");
                        restartGateway();
                        refreshBalanceAsync(false);
                    });
                } catch (Exception e) {
                    String errMsg = "注册过程出错：" + e.getMessage();
                    Lg.w(errMsg);
                    uiHandler.post(() -> {
                        if (isFinishing() || isDestroyed()) return;
                        restoreTokenDialogState(dialog, btnRegister, btnCancel, etToken, etDeviceName);
                        tilToken.setError(errMsg);
                        refreshLogsUi();
                    });
                }
            }, "croli-token-register").start();
        });
    }

    private void restoreTokenDialogState(
            AlertDialog dialog,
            Button btnRegister,
            Button btnCancel,
            TextInputEditText etToken,
            TextInputEditText etDeviceName) {
        btnRegister.setEnabled(true);
        btnRegister.setText("注册设备");
        btnCancel.setEnabled(true);
        etToken.setEnabled(true);
        etDeviceName.setEnabled(true);
        dialog.setCancelable(true);
    }

    // ------------------------------------------------------------ UI 刷新与颜色过渡

    private void refreshAllUi(boolean animate) {
        refreshGatewayUi(animate);
        refreshCreditsUi();
        refreshLogsUi();
    }

    private void refreshGatewayUi(boolean animate) {
        boolean running = GatewayService.isRunning();
        Gateway gw = GatewayService.gateway();
        String lastErr = GatewayService.lastError();
        Creds creds = Creds.load(this);

        int port = (running && gw != null) ? gw.port() : Prefs.port(this);
        String baseUrl = "http://127.0.0.1:" + port + "/v1";
        tvGatewayUrl.setText(baseUrl);
        tvGuideBaseUrl.setText(baseUrl);

        // 顶部副标题展示凭据就绪情况
        if (creds.valid()) {
            String shortDev = creds.deviceId.substring(0, 12);
            String labelPart = creds.label.isEmpty() ? "" : (" · " + creds.label);
            tvHeaderSubtitle.setText("本地 OpenAI 兼容网关 · 设备 " + shortDev + labelPart);
        } else {
            tvHeaderSubtitle.setText("本地 OpenAI 兼容网关 · 尚未配置凭据");
        }

        int targetState;
        if (running) {
            targetState = STATE_RUNNING;
        } else if (lastErr != null && !lastErr.isEmpty()) {
            targetState = STATE_ERROR;
        } else {
            targetState = STATE_STOPPED;
        }

        // 状态描述文字
        if (running) {
            tvGatewayStatus.setText(R.string.gateway_running);
            String labelSuffix = creds.label.isEmpty() ? "" : (" · 标签: " + creds.label);
            tvGatewayDetail.setText("正在监听 0.0.0.0:" + port + labelSuffix);
        } else if (targetState == STATE_ERROR) {
            tvGatewayStatus.setText(R.string.gateway_error);
            tvGatewayDetail.setText("错误：" + lastErr);
        } else {
            tvGatewayStatus.setText(R.string.gateway_stopped);
            if (creds.valid()) {
                tvGatewayDetail.setText("凭据已就绪，点击下方按钮即可启动本地网关");
            } else {
                tvGatewayDetail.setText("请先点击下方「登录并注册」或使用 TOKEN 注册设备");
            }
        }

        // 颜色与按钮形态切换（状态变化时带动画过渡）
        if (targetState != currentVisualState) {
            int prevState = currentVisualState;
            currentVisualState = targetState;
            applyGatewayStateColors(targetState, animate && prevState != STATE_NONE);

            if (animate && prevState != STATE_NONE) {
                if (targetState == STATE_RUNNING) {
                    showSnack("网关已启动：" + baseUrl);
                } else if (targetState == STATE_ERROR) {
                    showSnack("网关启动失败：" + lastErr);
                } else if (prevState == STATE_RUNNING) {
                    showSnack("网关已停止");
                }
            }
        }
    }

    private void applyGatewayStateColors(int state, boolean animate) {
        final int targetCardBg;
        final int targetCardStroke;
        final int badgeBg;
        final int badgeFg;

        if (state == STATE_RUNNING) {
            targetCardBg = ContextCompat.getColor(this, R.color.croli_running_card_bg);
            targetCardStroke = ContextCompat.getColor(this, R.color.croli_running_card_stroke);
            badgeBg = ContextCompat.getColor(this, R.color.croli_running_badge_bg);
            badgeFg = ContextCompat.getColor(this, R.color.croli_running_fg);
        } else if (state == STATE_ERROR) {
            targetCardBg = ContextCompat.getColor(this, R.color.croli_error_card_bg);
            targetCardStroke = ContextCompat.getColor(this, R.color.croli_error_card_stroke);
            badgeBg = ContextCompat.getColor(this, R.color.croli_error_badge_bg);
            badgeFg = ContextCompat.getColor(this, R.color.croli_error_fg);
        } else {
            targetCardBg = ContextCompat.getColor(this, R.color.croli_stopped_card_bg);
            targetCardStroke = ContextCompat.getColor(this, R.color.croli_stopped_card_stroke);
            badgeBg = ContextCompat.getColor(this, R.color.croli_stopped_badge_bg);
            badgeFg = ContextCompat.getColor(this, R.color.croli_stopped_fg);
        }

        layoutStatusBadge.setBackgroundTintList(ColorStateList.valueOf(badgeBg));
        viewStatusDot.setBackgroundTintList(ColorStateList.valueOf(badgeFg));
        tvGatewayStatus.setTextColor(badgeFg);

        boolean running = (state == STATE_RUNNING);
        int btnBg = ContextCompat.getColor(
                this, running ? R.color.croli_stop_btn_bg : R.color.croli_start_btn_bg);
        int btnFg = ContextCompat.getColor(
                this, running ? R.color.croli_stop_btn_fg : R.color.croli_start_btn_fg);

        btnToggleGateway.setText(running ? R.string.gateway_stop : R.string.gateway_start);
        btnToggleGateway.setIconResource(running ? R.drawable.ic_stop : R.drawable.ic_play);
        btnToggleGateway.setBackgroundTintList(ColorStateList.valueOf(btnBg));
        btnToggleGateway.setTextColor(btnFg);
        btnToggleGateway.setIconTint(ColorStateList.valueOf(btnFg));

        if (cardColorAnimator != null) {
            cardColorAnimator.cancel();
        }

        if (!animate || currentCardBgColor == 0) {
            currentCardBgColor = targetCardBg;
            currentCardStrokeColor = targetCardStroke;
            cardGateway.setCardBackgroundColor(targetCardBg);
            cardGateway.setStrokeColor(targetCardStroke);
        } else {
            final int startBg = currentCardBgColor;
            final int startStroke = currentCardStrokeColor;
            final ArgbEvaluator evaluator = new ArgbEvaluator();

            cardColorAnimator = ValueAnimator.ofFloat(0f, 1f);
            cardColorAnimator.setDuration(280L);
            cardColorAnimator.addUpdateListener(anim -> {
                float fraction = anim.getAnimatedFraction();
                int bg = (Integer) evaluator.evaluate(fraction, startBg, targetCardBg);
                int stroke = (Integer) evaluator.evaluate(fraction, startStroke, targetCardStroke);
                currentCardBgColor = bg;
                currentCardStrokeColor = stroke;
                cardGateway.setCardBackgroundColor(bg);
                cardGateway.setStrokeColor(stroke);
            });
            cardColorAnimator.start();
        }
    }

    private void refreshCreditsUi() {
        Creds c = Creds.load(this);
        if (lastKnownBalance >= 0) {
            tvCreditsBalance.setText(formatCredits(lastKnownBalance));
        } else {
            tvCreditsBalance.setText("--");
        }

        if (checkinBusy) {
            return;
        }

        if (!lastCheckinSummary.isEmpty()) {
            tvCheckinResult.setText(lastCheckinSummary);
        } else if (!c.canCheckIn()) {
            tvCheckinResult.setText("未保存 Access Token（可用 TOKEN 注册或在编辑凭据中填入）");
        } else if (Daily.doneToday(this)) {
            tvCheckinResult.setText("今日已签到（" + Prefs.lastCheckin(this) + "）");
        } else {
            String last = Prefs.lastCheckin(this);
            if (last != null && !last.isEmpty()) {
                tvCheckinResult.setText("今日尚未签到 · 上次签到 " + last);
            } else {
                tvCheckinResult.setText("今日尚未签到，点击下方按钮领取每日积分");
            }
        }

        boolean prefAuto = Prefs.autoCheckin(this);
        if (switchAutoCheckin.isChecked() != prefAuto) {
            switchAutoCheckin.setChecked(prefAuto);
        }
    }

    private void refreshLogsUi() {
        String raw = Lg.tail();
        if (raw.equals(lastLogSnapshot)) {
            return;
        }
        lastLogSnapshot = raw;

        if (raw.isEmpty()) {
            tvLogs.setText(R.string.logs_empty);
            tvLogsCount.setText("0 / " + MAX_LOG_LINES + " 行");
            return;
        }

        String trimmed = raw.endsWith("\n") ? raw.substring(0, raw.length() - 1) : raw;
        String[] lines = trimmed.split("\n");
        int total = lines.length;
        String display = trimmed;
        if (total > MAX_LOG_LINES) {
            StringBuilder sb = new StringBuilder();
            for (int i = total - MAX_LOG_LINES; i < total; i++) {
                if (sb.length() > 0) sb.append('\n');
                sb.append(lines[i]);
            }
            display = sb.toString();
            total = MAX_LOG_LINES;
        }

        tvLogs.setText(display);
        tvLogsCount.setText(total + " / " + MAX_LOG_LINES + " 行");
        scrollLogs.post(() -> scrollLogs.fullScroll(View.FOCUS_DOWN));
    }

    // ------------------------------------------------------------ 工具方法

    private String currentBaseUrl() {
        Gateway gw = GatewayService.gateway();
        int port = (GatewayService.isRunning() && gw != null) ? gw.port() : Prefs.port(this);
        return "http://127.0.0.1:" + port + "/v1";
    }

    private void copyText(String label, String value) {
        ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
        if (cm != null) {
            cm.setPrimaryClip(ClipData.newPlainText(label, value));
            showSnack("已复制" + label);
        }
    }

    private void showSnack(String msg) {
        if (rootCoordinator != null && !isFinishing() && !isDestroyed()) {
            Snackbar.make(rootCoordinator, msg, Snackbar.LENGTH_SHORT).show();
        }
    }

    private static String textOf(TextInputEditText et) {
        if (et == null || et.getText() == null) return "";
        return et.getText().toString().trim();
    }

    private static String normalizeToken(String raw) {
        if (raw == null) return "";
        String s = raw.trim();
        if (s.regionMatches(true, 0, "Bearer ", 0, 7)) {
            s = s.substring(7).trim();
        }
        return s.replaceAll("\\s+", "");
    }

    private static String formatCredits(int n) {
        return NumberFormat.getIntegerInstance(Locale.US).format(n);
    }
}
