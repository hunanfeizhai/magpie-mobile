package app.magpie.mobile;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.content.res.ColorStateList;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.view.inputmethod.InputMethodManager;
import android.widget.AdapterView;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Spinner;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public final class ModelTestActivity extends Activity {
    private static final int PAPER = 0xfff4f5ef;
    private static final int INK = 0xff193e37;
    private static final int MUTED = 0xff53655f;
    private static final int ERROR = 0xff883e30;
    private static final int FULL = LinearLayout.LayoutParams.MATCH_PARENT;
    private static final int WRAP = LinearLayout.LayoutParams.WRAP_CONTENT;
    private static final int MANAGE = 1;
    private final ExecutorService network = Executors.newSingleThreadExecutor();
    private ModelClient client;
    private Map<String, List<String>> catalog = Collections.emptyMap();
    private String activeProvider;
    private Spinner providers;
    private Spinner models;
    private EditText prompt;
    private TextView modelStatus;
    private TextView response;
    private Button send;
    private Button refresh;
    private Button manage;
    private Button editKey;
    private boolean working;

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        client = new ModelClient(getPreferences(MODE_PRIVATE).getString("gatewayKey", "magpie"));
        getWindow().setStatusBarColor(PAPER);
        getWindow().setNavigationBarColor(PAPER);
        getWindow().getDecorView().setSystemUiVisibility(
                View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR | View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR);
        ScrollView scroll = new ScrollView(this);
        scroll.setFillViewport(true);
        scroll.setBackgroundColor(PAPER);
        LinearLayout page = new LinearLayout(this);
        page.setOrientation(LinearLayout.VERTICAL);
        page.setPadding(dp(20), dp(12), dp(20), dp(30));
        page.setFocusableInTouchMode(true);
        scroll.addView(page);
        setContentView(scroll);
        LinearLayout bar = new LinearLayout(this);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        Button back = link("返回", v -> finish());
        bar.addView(back);
        TextView title = text("试用模型", 22, INK);
        title.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        title.setGravity(Gravity.CENTER);
        bar.addView(title, new LinearLayout.LayoutParams(0, WRAP, 1));
        refresh = link("刷新", v -> loadModels(selectedProvider(), selectedModel()));
        bar.addView(refresh);
        add(page, bar, 0);

        add(page, text("供应商", 17, INK), 18);
        providers = selector("选择供应商");
        add(page, providers, 7);
        add(page, text("模型", 17, INK), 14);
        models = selector("选择模型");
        add(page, models, 7);
        modelStatus = text("", 14, MUTED);
        modelStatus.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        add(page, modelStatus, 8);
        manage = link("管理供应商", v -> openConsole());
        add(page, manage, 0);

        add(page, text("消息", 17, INK), 18);
        prompt = new EditText(this);
        prompt.setTextSize(16);
        prompt.setTextColor(INK);
        prompt.setHint("输入想发给模型的消息");
        prompt.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE
                | InputType.TYPE_TEXT_FLAG_CAP_SENTENCES);
        prompt.setMinLines(3);
        prompt.setMaxLines(7);
        prompt.setGravity(Gravity.TOP | Gravity.START);
        prompt.setBackground(surface());
        prompt.setPadding(dp(14), dp(12), dp(14), dp(12));
        add(page, prompt, 8);
        send = new Button(this);
        send.setText("发送");
        send.setTextColor(0xffffffff);
        send.setTextSize(16);
        send.setBackgroundTintList(ColorStateList.valueOf(INK));
        send.setOnClickListener(v -> sendMessage());
        add(page, send, 9);
        add(page, text("回复", 17, INK), 18);
        response = text("发送消息后，回复将显示在这里。", 16, MUTED);
        response.setBackground(surface());
        response.setPadding(dp(14), dp(15), dp(14), dp(15));
        response.setTextIsSelectable(true);
        response.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        add(page, response, 8);
        editKey = link("设置网关密钥", v -> changeKey());
        add(page, editKey, 2);
        editKey.setVisibility(View.GONE);
        if (state != null) {
            prompt.setText(state.getString("prompt", ""));
            if (state.containsKey("response")) response.setText(state.getString("response"));
        }
        listen(providers, () -> {
            String provider = selectedProvider();
            if (!working && provider != null && !Objects.equals(provider, activeProvider)) {
                showProvider(provider, null);
            }
        });
        listen(models, this::rememberSelection);
        loadModels(state == null ? null : state.getString("provider"), state == null ? null : state.getString("model"));
    }

    private void loadModels(String previousProvider, String previousModel) {
        if (working) return;
        modelStatus.setText("正在读取模型…");
        modelStatus.setTextColor(MUTED);
        setWorking(true);
        network.execute(() -> {
            try {
                Map<String, List<String>> result = client.models();
                runOnUiThread(() -> {
                    if (isFinishing() || isDestroyed()) return;
                    catalog = result;
                    String preferred = previousProvider == null
                            ? getPreferences(MODE_PRIVATE).getString("lastProvider", null) : previousProvider;
                    if (!catalog.containsKey(preferred) && previousModel != null) {
                        for (Map.Entry<String, List<String>> entry : catalog.entrySet()) {
                            if (entry.getValue().contains(previousModel)) {
                                preferred = entry.getKey();
                                break;
                            }
                        }
                    }
                    populate(providers, new ArrayList<>(catalog.keySet()), preferred);
                    showProvider(selectedProvider(), previousModel);
                    editKey.setVisibility(View.GONE);
                    setWorking(false);
                    rememberSelection();
                });
            } catch (Exception e) {
                runOnUiThread(() -> {
                    if (isFinishing() || isDestroyed()) return;
                    catalog = Collections.emptyMap();
                    activeProvider = null;
                    providers.setAdapter(null);
                    models.setAdapter(null);
                    report(modelStatus, e);
                    setWorking(false);
                });
            }
        });
    }

    private void showProvider(String provider, String previousModel) {
        activeProvider = provider;
        List<String> ids = catalog.get(provider);
        if (ids == null) ids = Collections.emptyList();
        String preferred = ids.contains(previousModel) ? previousModel
                : getPreferences(MODE_PRIVATE).getString("modelFor/" + provider, null);
        populate(models, ids, preferred);
        if (provider == null) modelStatus.setText("暂无可用模型，请先在管理台连接供应商。");
        else modelStatus.setText("当前来源有 " + ids.size() + " 个模型。");
        setWorking(working);
        rememberSelection();
    }

    private String selectedProvider() {
        return (String) providers.getSelectedItem();
    }

    private void rememberSelection() {
        String id = selectedModel();
        if (working || activeProvider == null || !activeProvider.equals(selectedProvider()) || id == null) return;
        getPreferences(MODE_PRIVATE).edit().putString("lastProvider", activeProvider)
                .putString("modelFor/" + activeProvider, id).apply();
    }

    private Spinner selector(String prompt) {
        Spinner spinner = new Spinner(this, Spinner.MODE_DIALOG);
        spinner.setPrompt(prompt);
        spinner.setMinimumHeight(dp(48));
        spinner.setBackground(surface());
        return spinner;
    }

    private void populate(Spinner spinner, List<String> items, String preferred) {
        ArrayAdapter<String> adapter = new ArrayAdapter<>(this, android.R.layout.simple_spinner_item, items);
        adapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        spinner.setAdapter(adapter);
        int position = items.indexOf(preferred);
        if (position >= 0) spinner.setSelection(position);
    }

    private void listen(Spinner spinner, Runnable selected) {
        spinner.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
            @Override public void onItemSelected(AdapterView<?> view, View item, int position, long id) {
                selected.run();
            }

            @Override public void onNothingSelected(AdapterView<?> view) { }
        });
    }

    private String selectedModel() {
        Object item = models.getSelectedItem();
        return item == null ? null : item.toString();
    }

    private void sendMessage() {
        String model = selectedModel();
        if (working || model == null) return;
        String message = prompt.getText().toString();
        if (message.trim().isEmpty()) {
            prompt.setError("请输入消息");
            prompt.requestFocus();
            return;
        }
        ((InputMethodManager) getSystemService(INPUT_METHOD_SERVICE)).hideSoftInputFromWindow(prompt.getWindowToken(), 0);
        setWorking(true);
        response.setTextColor(MUTED);
        response.setText("等待 " + model + " 回复…");
        network.execute(() -> {
            try {
                String answer = client.complete(model, message);
                runOnUiThread(() -> {
                    if (isFinishing() || isDestroyed()) return;
                    response.setTextColor(INK);
                    response.setText(answer);
                    setWorking(false);
                });
            } catch (Exception e) {
                runOnUiThread(() -> {
                    if (isFinishing() || isDestroyed()) return;
                    report(response, e);
                    setWorking(false);
                });
            }
        });
    }

    private void report(TextView view, Exception error) {
        view.setTextColor(ERROR);
        view.setText(error.getMessage() == null ? error.toString() : error.getMessage());
        if (error instanceof ModelClient.HttpError) {
            int status = ((ModelClient.HttpError) error).status;
            if (status == 401 || status == 403) editKey.setVisibility(View.VISIBLE);
        }
    }

    private void changeKey() {
        EditText input = new EditText(this);
        input.setSingleLine();
        input.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        input.setHint("管理台签发的网关密钥");
        new AlertDialog.Builder(this).setTitle("设置网关密钥").setView(input)
                .setPositiveButton("保存", (dialog, which) -> {
                    String value = input.getText().toString().trim();
                    if (value.isEmpty()) value = "magpie";
                    getPreferences(MODE_PRIVATE).edit().putString("gatewayKey", value).apply();
                    client = new ModelClient(value);
                    loadModels(selectedProvider(), selectedModel());
                }).setNegativeButton("取消", null).show();
    }

    private void setWorking(boolean busy) {
        working = busy;
        boolean available = !busy && selectedModel() != null;
        send.setEnabled(available);
        send.setAlpha(available ? 1f : 0.5f);
        providers.setEnabled(!busy && !catalog.isEmpty());
        models.setEnabled(available);
        refresh.setEnabled(!busy);
        manage.setEnabled(!busy);
        editKey.setEnabled(!busy);
    }

    private void openConsole() {
        startActivityForResult(new Intent(this, ConsoleActivity.class), MANAGE);
    }

    @Override protected void onActivityResult(int request, int result, Intent intent) {
        super.onActivityResult(request, result, intent);
        if (request == MANAGE) loadModels(selectedProvider(), selectedModel());
    }

    @Override protected void onSaveInstanceState(Bundle state) {
        super.onSaveInstanceState(state);
        state.putString("provider", selectedProvider());
        state.putString("model", selectedModel());
        state.putString("prompt", prompt.getText().toString());
        if (!working) state.putString("response", response.getText().toString());
    }

    @Override protected void onDestroy() {
        network.shutdownNow();
        client.cancel();
        super.onDestroy();
    }

    private Button link(String label, View.OnClickListener listener) {
        Button b = new Button(this, null, android.R.attr.borderlessButtonStyle);
        b.setText(label);
        b.setTextColor(INK);
        b.setAllCaps(false);
        b.setOnClickListener(listener);
        return b;
    }

    private TextView text(String value, int size, int color) {
        TextView t = new TextView(this);
        t.setText(value);
        t.setTextSize(size);
        t.setTextColor(color);
        return t;
    }

    private void add(LinearLayout parent, View view, int top) {
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(FULL, WRAP);
        params.topMargin = dp(top);
        parent.addView(view, params);
    }

    private GradientDrawable surface() {
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(0xffffffff);
        bg.setStroke(dp(1), 0xffd5dcd4);
        bg.setCornerRadius(dp(12));
        return bg;
    }

    private int dp(int n) {
        return Math.round(getResources().getDisplayMetrics().density * n);
    }
}
