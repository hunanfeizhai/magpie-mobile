package app.magpie.mobile;

import android.app.Activity;
import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.graphics.Typeface;
import android.net.Uri;
import android.os.Bundle;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.webkit.ValueCallback;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceError;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;
import android.widget.Toast;

public final class ConsoleActivity extends Activity {
    private static final int INK = 0xff193e37;
    private static final int PAPER = 0xfff4f5ef;
    private static final int FULL = ViewGroup.LayoutParams.MATCH_PARENT;
    private static final int PICK_FILE = 1;
    private static final Uri ORIGIN = Uri.parse(GatewayService.WEB_URL);
    private WebView web;
    private LinearLayout errorPanel;
    private TextView errorText;
    private ProgressBar progress;
    private ValueCallback<Uri[]> fileSelection;

    @Override protected void onCreate(Bundle savedState) {
        super.onCreate(savedState);
        getWindow().setStatusBarColor(PAPER);
        getWindow().setNavigationBarColor(PAPER);
        getWindow().getDecorView().setSystemUiVisibility(
                View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR | View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(PAPER);
        LinearLayout bar = new LinearLayout(this);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.addView(action("返回", v -> onBackPressed()));
        TextView title = new TextView(this);
        title.setText("Magpie 管理台");
        title.setTextSize(17);
        title.setTextColor(INK);
        title.setGravity(Gravity.CENTER);
        title.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        bar.addView(title, new LinearLayout.LayoutParams(0, FULL, 1));
        bar.addView(action("刷新", v -> {
            if (errorPanel.getVisibility() == View.VISIBLE) openConsole();
            else web.reload();
        }));
        root.addView(bar, new LinearLayout.LayoutParams(FULL, dp(50)));
        progress = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        progress.setMax(100);
        root.addView(progress, new LinearLayout.LayoutParams(FULL, dp(2)));
        FrameLayout body = new FrameLayout(this);
        root.addView(body, new LinearLayout.LayoutParams(FULL, 0, 1));
        web = new WebView(this);
        body.addView(web, new FrameLayout.LayoutParams(FULL, FULL));
        errorPanel = new LinearLayout(this);
        errorPanel.setOrientation(LinearLayout.VERTICAL);
        errorPanel.setGravity(Gravity.CENTER);
        errorPanel.setPadding(dp(24), dp(16), dp(24), dp(16));
        errorPanel.setBackgroundColor(PAPER);
        errorText = new TextView(this);
        errorText.setGravity(Gravity.CENTER);
        errorText.setTextColor(INK);
        errorText.setTextSize(16);
        errorPanel.addView(errorText);
        errorPanel.addView(action("重试", v -> openConsole()));
        errorPanel.setVisibility(View.GONE);
        body.addView(errorPanel, new FrameLayout.LayoutParams(FULL, FULL));
        setContentView(root);

        WebSettings settings = web.getSettings();
        settings.setJavaScriptEnabled(true);
        settings.setDomStorageEnabled(true);
        settings.setAllowFileAccess(false);
        settings.setAllowContentAccess(false);
        settings.setJavaScriptCanOpenWindowsAutomatically(true);
        settings.setUseWideViewPort(true);
        settings.setLoadWithOverviewMode(true);
        settings.setBuiltInZoomControls(true);
        settings.setDisplayZoomControls(false);
        web.setWebViewClient(new BrowserClient());
        web.setWebChromeClient(new ConsoleChrome());
        if (savedState == null || web.restoreState(savedState) == null) openConsole();
    }

    private Button action(String text, View.OnClickListener listener) {
        Button button = new Button(this, null, android.R.attr.borderlessButtonStyle);
        button.setText(text);
        button.setAllCaps(false);
        button.setTextColor(INK);
        button.setMinWidth(dp(64));
        button.setOnClickListener(listener);
        return button;
    }

    private void openConsole() {
        errorPanel.setVisibility(View.GONE);
        web.loadUrl(GatewayService.managementUrl(this));
    }

    private static boolean isConsole(Uri uri) {
        return ORIGIN.getScheme().equals(uri.getScheme())
                && ORIGIN.getEncodedAuthority().equals(uri.getEncodedAuthority());
    }

    private void showError(String reason) {
        progress.setVisibility(View.INVISIBLE);
        errorText.setText("无法加载本机管理台\n" + reason);
        errorPanel.setVisibility(View.VISIBLE);
    }

    private final class BrowserClient extends WebViewClient {
        @Override public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
            Uri uri = request.getUrl();
            if (isConsole(uri)) return false;
            if (request.isForMainFrame() && "https".equals(uri.getScheme())) {
                try {
                    startActivity(new Intent(Intent.ACTION_VIEW, uri).addCategory(Intent.CATEGORY_BROWSABLE));
                } catch (ActivityNotFoundException e) {
                    Toast.makeText(ConsoleActivity.this, "没有找到可以打开链接的浏览器", Toast.LENGTH_LONG).show();
                }
            }
            return true;
        }

        @Override public WebResourceResponse shouldInterceptRequest(WebView view, WebResourceRequest request) {
            if (request.isForMainFrame() && !isConsole(request.getUrl())) {
                return new WebResourceResponse("text/plain", "utf-8", 403, "External navigation", null, null);
            }
            return null;
        }

        @Override public void onReceivedError(WebView view, WebResourceRequest request, WebResourceError error) {
            if (request.isForMainFrame()) showError("请检查网关是否运行，然后重试。");
        }

        @Override public void onReceivedHttpError(WebView view, WebResourceRequest request, WebResourceResponse response) {
            if (request.isForMainFrame()) showError("HTTP " + response.getStatusCode());
        }
    }

    private final class ConsoleChrome extends WebChromeClient {
        @Override public void onProgressChanged(WebView view, int percent) {
            progress.setProgress(percent);
            progress.setVisibility(percent < 100 ? View.VISIBLE : View.INVISIBLE);
        }

        @Override public boolean onShowFileChooser(WebView view, ValueCallback<Uri[]> callback,
                                                  FileChooserParams params) {
            if (fileSelection != null) fileSelection.onReceiveValue(null);
            fileSelection = callback;
            try {
                startActivityForResult(params.createIntent(), PICK_FILE);
            } catch (ActivityNotFoundException e) {
                fileSelection.onReceiveValue(null);
                fileSelection = null;
                Toast.makeText(ConsoleActivity.this, "没有找到文件选择器", Toast.LENGTH_LONG).show();
            }
            return true;
        }
    }

    @Override protected void onActivityResult(int request, int result, Intent data) {
        super.onActivityResult(request, result, data);
        if (request == PICK_FILE && fileSelection != null) {
            fileSelection.onReceiveValue(WebChromeClient.FileChooserParams.parseResult(result, data));
            fileSelection = null;
        }
    }

    @Override public void onBackPressed() {
        if (errorPanel.getVisibility() != View.VISIBLE && web.canGoBack()) web.goBack();
        else super.onBackPressed();
    }

    @Override protected void onSaveInstanceState(Bundle state) {
        super.onSaveInstanceState(state);
        if (errorPanel.getVisibility() != View.VISIBLE) web.saveState(state);
    }

    @Override protected void onDestroy() {
        if (fileSelection != null) fileSelection.onReceiveValue(null);
        ((ViewGroup) web.getParent()).removeView(web);
        web.destroy();
        super.onDestroy();
    }

    private int dp(int size) {
        return Math.round(getResources().getDisplayMetrics().density * size);
    }
}
