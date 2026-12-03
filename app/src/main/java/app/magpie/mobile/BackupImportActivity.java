package app.magpie.mobile;

import android.app.Activity;
import android.content.ActivityNotFoundException;
import android.content.ClipData;
import android.content.Intent;
import android.content.res.ColorStateList;
import android.database.Cursor;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Bundle;
import android.provider.OpenableColumns;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.view.inputmethod.InputMethodManager;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.io.IOException;
import java.util.Locale;

public final class BackupImportActivity extends Activity {
    private static final int PICK_BACKUP = 1;
    private static final int PAPER = 0xfff4f5ef;
    private static final int INK = 0xff193e37;
    private static final int MUTED = 0xff53655f;
    private static final int ERROR = 0xff883e30;
    private static final int FULL = LinearLayout.LayoutParams.MATCH_PARENT;
    private static final int WRAP = LinearLayout.LayoutParams.WRAP_CONTENT;
    private TextView fileName;
    private TextView feedback;
    private Button choose;
    private Button submit;
    private EditText password;
    private CheckBox replaceBridgeHost;
    private EditText bridgeHost;
    private Uri source;
    private boolean importing;
    private boolean completed;

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        getWindow().setStatusBarColor(PAPER);
        getWindow().setNavigationBarColor(PAPER);
        getWindow().getDecorView().setSystemUiVisibility(
                View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR | View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR);
        ScrollView scroll = new ScrollView(this);
        scroll.setFillViewport(true);
        scroll.setBackgroundColor(PAPER);
        LinearLayout page = new LinearLayout(this);
        page.setOrientation(LinearLayout.VERTICAL);
        page.setPadding(dp(20), dp(12), dp(20), dp(28));
        page.setFocusableInTouchMode(true);
        scroll.addView(page);
        setContentView(scroll);

        Button back = new Button(this, null, android.R.attr.borderlessButtonStyle);
        back.setText("返回");
        back.setTextColor(INK);
        back.setOnClickListener(v -> onBackPressed());
        page.addView(back, new LinearLayout.LayoutParams(WRAP, WRAP));
        TextView title = text("导入电脑备份", 27);
        title.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        add(page, title, 12);
        add(page, text("选择电脑端导出的 .magpie-backup 文件，输入创建备份时设置的口令。", 16), 10);

        fileName = text("尚未选择文件", 16);
        fileName.setPadding(dp(14), dp(13), dp(14), dp(13));
        fileName.setBackground(surface());
        add(page, fileName, 18);
        choose = new Button(this);
        choose.setText("选择备份文件");
        choose.setTextColor(INK);
        choose.setOnClickListener(v -> pickFile());
        add(page, choose, 2);
        add(page, text("备份口令", 16), 16);
        password = new EditText(this);
        password.setSingleLine(true);
        password.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        password.setHint("输入备份口令");
        password.setSaveEnabled(false);
        password.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO);
        password.setTextSize(16);
        password.setPadding(dp(14), dp(11), dp(14), dp(11));
        password.setBackground(surface());
        add(page, password, 8);

        replaceBridgeHost = new CheckBox(this);
        replaceBridgeHost.setText("替换电脑本地桥的主机（可选）");
        replaceBridgeHost.setTextColor(INK);
        add(page, replaceBridgeHost, 10);
        LinearLayout hostOptions = new LinearLayout(this);
        hostOptions.setOrientation(LinearLayout.VERTICAL);
        TextView explanation = text("如果电脑上的 API 桥已允许手机访问，填入手机能访问的电脑 IP 或主机名。备份中所有指向本机回环地址的普通 API 连接将统一使用这台主机，沿用各自的端口和路径。多个桥位于不同主机时，可在导入后到管理台逐项编辑。", 14);
        explanation.setTextColor(MUTED);
        add(hostOptions, explanation, 2);
        bridgeHost = new EditText(this);
        bridgeHost.setSingleLine(true);
        bridgeHost.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        bridgeHost.setHint("电脑 IP 或主机名");
        bridgeHost.setTextSize(16);
        bridgeHost.setPadding(dp(14), dp(11), dp(14), dp(11));
        bridgeHost.setBackground(surface());
        add(hostOptions, bridgeHost, 8);
        hostOptions.setVisibility(View.GONE);
        add(page, hostOptions, 0);
        replaceBridgeHost.setOnCheckedChangeListener((button, enabled) -> {
            hostOptions.setVisibility(enabled ? View.VISIBLE : View.GONE);
            if (!enabled) bridgeHost.setError(null);
        });

        TextView note = text("相同连接的模型会合并。同名连接的地址或凭据不同时，两条连接会分别保留。备份中的新连接会添加，同 ID 的模型分组会更新，使用记录会合并。手机独有的连接、本机网络和管理设置会保留。桌面 Agent 配置和资料库留在电脑端。\n\n导入期间网关会短暂停止，完成后重新启动。", 14);
        note.setTextColor(MUTED);
        add(page, note, 16);
        submit = new Button(this);
        submit.setTextColor(0xffffffff);
        submit.setTextSize(16);
        submit.setBackgroundTintList(ColorStateList.valueOf(INK));
        submit.setOnClickListener(v -> {
            if (completed) {
                startActivity(new Intent(this, MainActivity.class)
                        .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP));
                finish();
            } else beginImport();
        });
        add(page, submit, 12);
        feedback = text("", 16);
        feedback.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        feedback.setTextIsSelectable(true);
        add(page, feedback, 12);

        if (state != null) {
            source = state.getParcelable("document");
            completed = state.getBoolean("completed");
            bridgeHost.setText(state.getString("bridgeHost", ""));
            replaceBridgeHost.setChecked(state.getBoolean("replaceBridgeHost"));
            fileName.setText(state.getString("name", "尚未选择文件"));
            feedback.setText(state.getBoolean("importing")
                    ? "请到首页查看网关和已导入的配置。" : state.getString("result", ""));
        } else {
            acceptIntent(getIntent());
        }
        updateControls();
    }

    @Override protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        if (importing) {
            Toast.makeText(this, "正在导入当前备份，请稍候", Toast.LENGTH_SHORT).show();
            return;
        }
        setIntent(intent);
        acceptIntent(intent);
        updateControls();
    }

    private void acceptIntent(Intent intent) {
        String action = intent.getAction();
        if (!Intent.ACTION_VIEW.equals(action) && !Intent.ACTION_SEND.equals(action)) return;
        Uri uri = null;
        if (Intent.ACTION_VIEW.equals(action)) uri = intent.getData();
        if (Intent.ACTION_SEND.equals(action)) {
            Object item = intent.getParcelableExtra(Intent.EXTRA_STREAM);
            if (item instanceof Uri) uri = (Uri) item;
            ClipData clip = intent.getClipData();
            if (uri == null && clip != null && clip.getItemCount() > 0) uri = clip.getItemAt(0).getUri();
        }
        if (uri != null) select(uri);
        else {
            source = null;
            completed = false;
            password.setText("");
            fileName.setText("尚未选择文件");
            showFailure("请选择 .magpie-backup 备份文件。");
        }
    }

    private void pickFile() {
        Intent picker = new Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*");
        try {
            startActivityForResult(picker, PICK_BACKUP);
        } catch (ActivityNotFoundException e) {
            showFailure("没有找到可用的系统文件选择器。可从文件管理器将备份分享给 Magpie。");
        }
    }

    @Override protected void onActivityResult(int request, int result, Intent intent) {
        super.onActivityResult(request, result, intent);
        if (request == PICK_BACKUP && result == RESULT_OK && intent != null && intent.getData() != null) {
            select(intent.getData());
            updateControls();
        }
    }

    private void select(Uri uri) {
        if (source != null && !source.equals(uri)) {
            replaceBridgeHost.setChecked(false);
            bridgeHost.setText("");
        }
        completed = false;
        password.setText("");
        source = null;
        fileName.setText("尚未选择文件");
        if (!"content".equals(uri.getScheme())) {
            showFailure("请用系统文件选择器打开备份文件。");
            return;
        }
        String name = null;
        try (Cursor cursor = getContentResolver().query(uri, new String[]{OpenableColumns.DISPLAY_NAME},
                null, null, null)) {
            if (cursor != null && cursor.moveToFirst()) {
                int column = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME);
                if (column >= 0) name = cursor.getString(column);
            }
        } catch (RuntimeException ignored) {
            // Some document providers supply a stream without display metadata.
        }
        if (name != null && !name.isEmpty() && !name.toLowerCase(Locale.ROOT).endsWith(".magpie-backup")) {
            showFailure("此文件不是 Magpie 备份。请选择扩展名为 .magpie-backup 的文件。");
            return;
        }
        source = uri;
        fileName.setText(name == null || name.isEmpty() ? "已选择备份文件" : name);
        feedback.setText("");
    }

    private void beginImport() {
        if (source == null || importing) return;
        if (BackupImporter.isBusy()) {
            showFailure("另一个备份正在导入，请稍候。");
            return;
        }
        String passphrase = password.getText().toString();
        if (passphrase.isEmpty()) {
            password.setError("请输入备份口令");
            password.requestFocus();
            return;
        }
        String targetHost = "";
        if (replaceBridgeHost.isChecked()) {
            try {
                targetHost = BackupPayload.normalizeBridgeHost(bridgeHost.getText().toString());
                if (targetHost.isEmpty()) throw new IOException("请输入手机可访问的电脑 IP 或主机名。");
            } catch (IOException error) {
                bridgeHost.setError(error.getMessage());
                bridgeHost.requestFocus();
                return;
            }
        }
        ((InputMethodManager) getSystemService(INPUT_METHOD_SERVICE))
                .hideSoftInputFromWindow(password.getWindowToken(), 0);
        Uri selected = source;
        String requestedHost = targetHost;
        importing = true;
        feedback.setTextColor(MUTED);
        feedback.setText("正在导入备份并重载网关…");
        updateControls();
        new Thread(() -> {
            try {
                String result = BackupImporter.restore(getApplicationContext(), selected, passphrase, requestedHost);
                runOnUiThread(() -> finishImport(true, result));
            } catch (Exception error) {
                String reason = error.getMessage();
                runOnUiThread(() -> finishImport(false,
                        reason == null || reason.isEmpty() ? "无法完成备份导入。" : reason));
            }
        }, "magpie-backup-import").start();
    }

    private void finishImport(boolean success, String result) {
        if (isFinishing() || isDestroyed()) return;
        importing = false;
        completed = success;
        if (success) {
            password.setText("");
            feedback.setTextColor(INK);
            feedback.setText(result);
        } else showFailure(result);
        updateControls();
    }

    private void showFailure(String message) {
        feedback.setTextColor(ERROR);
        feedback.setText(message);
    }

    private void updateControls() {
        boolean active = source != null && !importing;
        choose.setEnabled(!importing);
        password.setEnabled(!importing && !completed);
        replaceBridgeHost.setEnabled(!importing && !completed);
        bridgeHost.setEnabled(!importing && !completed);
        submit.setText(completed ? "查看首页" : importing ? "导入中…" : "确认导入并重载");
        submit.setEnabled(active);
        submit.setAlpha(active ? 1f : 0.5f);
    }

    @Override public void onBackPressed() {
        if (importing) Toast.makeText(this, "正在导入备份，请稍候", Toast.LENGTH_SHORT).show();
        else super.onBackPressed();
    }

    @Override protected void onSaveInstanceState(Bundle out) {
        super.onSaveInstanceState(out);
        out.putParcelable("document", source);
        out.putString("name", fileName.getText().toString());
        out.putBoolean("completed", completed);
        out.putBoolean("importing", importing);
        out.putBoolean("replaceBridgeHost", replaceBridgeHost.isChecked());
        if (replaceBridgeHost.isChecked()) out.putString("bridgeHost", bridgeHost.getText().toString());
        if (!importing) out.putString("result", feedback.getText().toString());
    }

    private TextView text(String label, int size) {
        TextView v = new TextView(this);
        v.setText(label);
        v.setTextSize(size);
        v.setTextColor(INK);
        v.setGravity(Gravity.START);
        return v;
    }

    private GradientDrawable surface() {
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(0xffffffff);
        bg.setStroke(dp(1), 0xffd5dcd4);
        bg.setCornerRadius(dp(12));
        return bg;
    }

    private void add(LinearLayout page, View child, int margin) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(FULL, WRAP);
        lp.topMargin = dp(margin);
        page.addView(child, lp);
    }

    private int dp(int n) {
        return Math.round(getResources().getDisplayMetrics().density * n);
    }
}
