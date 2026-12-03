package app.magpie.mobile;

import android.Manifest;
import android.app.Activity;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

public final class MainActivity extends Activity {
    private static final int PAPER = 0xfff4f5ef;
    private static final int INK = 0xff193e37;
    private static final int MUTED = 0xff53655f;
    private static final int LINE = 0xffd5dcd4;
    private static final int WHITE = Color.WHITE;
    private static final int WRAP = LinearLayout.LayoutParams.WRAP_CONTENT;
    private static final int FULL = LinearLayout.LayoutParams.MATCH_PARENT;
    private static boolean openedInProcess;

    private final Handler handler = new Handler(Looper.getMainLooper());
    private TextView badge;
    private TextView message;
    private Button mainAction;
    private Button stopAction;
    private Button tryAction;
    private GatewayService.State lastState;
    private String lastDiagnostic;

    private final Runnable refresh = new Runnable() {
        @Override public void run() {
            renderState();
            handler.postDelayed(this, 600);
        }
    };

    @Override protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        getWindow().setStatusBarColor(PAPER);
        getWindow().setNavigationBarColor(PAPER);
        getWindow().getDecorView().setSystemUiVisibility(
                View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR | View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR);

        ScrollView scroll = new ScrollView(this);
        scroll.setFillViewport(true);
        scroll.setBackgroundColor(PAPER);
        LinearLayout content = column();
        content.setPadding(dp(20), dp(28), dp(20), dp(32));
        FrameLayout.LayoutParams centered = new FrameLayout.LayoutParams(
                Math.min(getResources().getDisplayMetrics().widthPixels, dp(560)), WRAP,
                Gravity.TOP | Gravity.CENTER_HORIZONTAL);
        scroll.addView(content, centered);
        setContentView(scroll);

        LinearLayout header = new LinearLayout(this);
        header.setGravity(Gravity.CENTER_VERTICAL);
        ImageView icon = new ImageView(this);
        icon.setImageResource(R.drawable.ic_magpie);
        header.addView(icon, new LinearLayout.LayoutParams(dp(43), dp(43)));
        TextView name = label("Magpie", 29, INK, true);
        name.setPadding(dp(12), 0, 0, 0);
        header.addView(name);
        content.addView(header);

        LinearLayout gateway = card(0xffe4eee5, 0xffcbdacb);
        append(content, gateway, 26);
        badge = label("", 13, INK, true);
        badge.setPadding(dp(11), dp(5), dp(11), dp(5));
        badge.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        gateway.addView(badge, new LinearLayout.LayoutParams(WRAP, WRAP));
        append(gateway, label("本机网关", 29, INK, true), 14);
        message = label("", 15, MUTED, false);
        append(gateway, message, 8);
        mainAction = button("", true);
        mainAction.setOnClickListener(v -> {
            if (GatewayService.status().state == GatewayService.State.RUNNING) {
                openManagement();
            } else {
                startGateway();
            }
        });
        append(gateway, mainAction, 20);
        stopAction = button("停止网关", false);
        stopAction.setOnClickListener(v -> {
            if (importInProgress()) return;
            GatewayService.stop(this);
            renderState();
        });
        append(gateway, stopAction, 8);
        Button importBackup = button("导入电脑备份", false);
        importBackup.setOnClickListener(v -> startActivity(new Intent(this, BackupImportActivity.class)));
        append(gateway, importBackup, 8);

        LinearLayout models = card(WHITE, LINE);
        append(content, models, 16);
        append(models, label("使用模型", 22, INK, true), 0);
        append(models, label("在 Magpie 里选择模型并发送消息，或打开 DSH Go 继续工作。", 15, MUTED, false), 8);
        tryAction = button("试用模型", true);
        tryAction.setOnClickListener(v -> startActivity(new Intent(this, ModelTestActivity.class)));
        append(models, tryAction, 16);
        Button openDsh = button("打开 DSH Go", false);
        openDsh.setOnClickListener(v -> DshGo.open(this, null));
        append(models, openDsh, 8);
        Button linkDsh = new Button(this, null, android.R.attr.borderlessButtonStyle);
        linkDsh.setText("连接 DSH Go");
        linkDsh.setAllCaps(false);
        linkDsh.setTextColor(INK);
        linkDsh.setOnClickListener(v -> DshGo.installConnector(this));
        append(models, linkDsh, 2);
        Button details = new Button(this, null, android.R.attr.borderlessButtonStyle);
        details.setText("API 连接信息");
        details.setAllCaps(false);
        details.setTextColor(MUTED);
        details.setOnClickListener(v -> new android.app.AlertDialog.Builder(this)
                .setTitle("API 连接信息")
                .setMessage("OpenAI 兼容地址\n" + GatewayService.API_URL
                        + "\n\n默认 API Key 可填 magpie。开启密钥校验后，请使用管理台签发的密钥。")
                .setPositiveButton("复制地址", (dialog, which) -> copyAddress())
                .setNeutralButton("连接器离线安装", (dialog, which) -> startActivity(new Intent(this, DshLinkActivity.class)))
                .setNegativeButton("关闭", null).show());
        append(content, details, 6);
        boolean opening = savedInstanceState == null || !openedInProcess;
        openedInProcess = true;
        if (opening && GatewayService.status().state == GatewayService.State.STOPPED
                && !BackupImporter.isBusy()) startGateway();
    }

    @Override protected void onResume() {
        super.onResume();
        refresh.run();
    }

    @Override protected void onPause() {
        handler.removeCallbacks(refresh);
        super.onPause();
    }

    private void startGateway() {
        if (importInProgress()) return;
        try {
            GatewayService.start(this);
            renderState();
        } catch (RuntimeException e) {
            showProblem("无法启动网关", e);
            return;
        }
        if (Build.VERSION.SDK_INT >= 33
                && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
                && !getPreferences(MODE_PRIVATE).getBoolean("askedNotifications", false)) {
            getPreferences(MODE_PRIVATE).edit().putBoolean("askedNotifications", true).apply();
            requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, 1);
        }
    }

    private boolean importInProgress() {
        if (!BackupImporter.isBusy()) return false;
        Toast.makeText(this, "正在导入备份，请稍候", Toast.LENGTH_SHORT).show();
        return true;
    }

    private void openManagement() {
        startActivity(new Intent(this, ConsoleActivity.class));
    }

    private void showProblem(String title, Exception problem) {
        new android.app.AlertDialog.Builder(this).setTitle(title)
                .setMessage(problem.getLocalizedMessage()).setPositiveButton("关闭", null).show();
    }

    private void copyAddress() {
        ClipboardManager clipboard = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
        clipboard.setPrimaryClip(ClipData.newPlainText("Magpie API", GatewayService.API_URL));
        if (Build.VERSION.SDK_INT < 33) {
            Toast.makeText(this, "已复制 API 地址", Toast.LENGTH_SHORT).show();
        }
    }

    private void renderState() {
        GatewayService.Snapshot snapshot = GatewayService.status();
        if (lastState == snapshot.state && android.text.TextUtils.equals(lastDiagnostic, snapshot.diagnostic)) return;
        lastState = snapshot.state;
        lastDiagnostic = snapshot.diagnostic;
        String status;
        String detail;
        String action;
        int badgeColor = 0xfff4f7f1;
        int badgeText = INK;
        switch (snapshot.state) {
            case STARTING:
                status = "正在启动";
                detail = "正在启动手机上的网关和管理台…";
                action = "启动中…";
                break;
            case RUNNING:
                status = "运行中";
                detail = "在管理台统一添加和登录供应商，已连接的模型可在手机上使用。";
                action = "打开管理台";
                badgeColor = 0xffc3e3cd;
                break;
            case STOPPING:
                status = "正在停止";
                detail = "正在关闭本机服务…";
                action = "停止中…";
                break;
            case ERROR:
                status = "运行失败";
                detail = snapshot.diagnostic == null || snapshot.diagnostic.isEmpty()
                        ? "进程已退出，可以重新启动。" : snapshot.diagnostic;
                action = "重新启动";
                badgeColor = 0xfffae1d9;
                badgeText = 0xff863b2a;
                break;
            default:
                status = "已停止";
                detail = "启动后，手机上的应用可通过本机地址访问模型。";
                action = "启动网关";
        }
        badge.setText(status);
        badge.setTextColor(badgeText);
        badge.setBackground(shape(badgeColor, 20, 0));
        message.setText(detail);
        message.setTextIsSelectable(snapshot.state == GatewayService.State.ERROR);
        mainAction.setText(action);
        boolean busy = snapshot.state == GatewayService.State.STARTING || snapshot.state == GatewayService.State.STOPPING;
        mainAction.setEnabled(!busy);
        mainAction.setAlpha(busy ? 0.55f : 1f);
        boolean running = snapshot.state == GatewayService.State.RUNNING;
        tryAction.setEnabled(running);
        tryAction.setAlpha(running ? 1f : 0.55f);
        stopAction.setVisibility(snapshot.state == GatewayService.State.RUNNING
                || snapshot.state == GatewayService.State.STARTING ? View.VISIBLE : View.GONE);
    }

    private LinearLayout column() {
        LinearLayout layout = new LinearLayout(this);
        layout.setOrientation(LinearLayout.VERTICAL);
        return layout;
    }

    private LinearLayout card(int color, int border) {
        LinearLayout layout = column();
        layout.setPadding(dp(20), dp(20), dp(20), dp(20));
        layout.setBackground(shape(color, 20, border));
        return layout;
    }

    private TextView label(String text, int size, int color, boolean bold) {
        TextView view = new TextView(this);
        view.setText(text);
        view.setTextSize(size);
        view.setTextColor(color);
        view.setIncludeFontPadding(false);
        view.setLineSpacing(dp(2), 1f);
        if (bold) view.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        return view;
    }

    private Button button(String text, boolean primary) {
        Button view = new Button(this);
        view.setText(text);
        view.setAllCaps(false);
        view.setTextSize(16);
        view.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        view.setTextColor(primary ? WHITE : INK);
        view.setStateListAnimator(null);
        view.setMinHeight(dp(48));
        view.setMinimumHeight(dp(48));
        view.setPadding(dp(12), dp(7), dp(12), dp(7));
        view.setBackground(new RippleDrawable(ColorStateList.valueOf(primary ? 0x44ffffff : 0x22193e37),
                shape(primary ? INK : WHITE, 11, primary ? 0 : LINE), null));
        return view;
    }

    private void append(LinearLayout parent, View child, int top) {
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(FULL, WRAP);
        params.topMargin = dp(top);
        parent.addView(child, params);
    }

    private GradientDrawable shape(int color, int radius, int stroke) {
        GradientDrawable background = new GradientDrawable();
        background.setColor(color);
        background.setCornerRadius(dp(radius));
        if (stroke != 0) background.setStroke(dp(1), stroke);
        return background;
    }

    private int dp(float value) {
        return Math.round(getResources().getDisplayMetrics().density * value);
    }
}
