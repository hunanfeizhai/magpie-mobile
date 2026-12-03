package app.magpie.mobile;

import android.app.Activity;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.res.ColorStateList;
import android.graphics.Typeface;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.View;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

public final class DshLinkActivity extends Activity {
    private static final int PAPER = 0xfff4f5ef;
    private static final int INK = 0xff193e37;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private LinearLayout page;
    private TextView status;
    private TextView command;
    private Button install;
    private Button copy;
    private Button start;

    private final Runnable render = new Runnable() {
        @Override public void run() {
            GatewayService.Snapshot gateway = GatewayService.status();
            String url = GatewayService.dshPluginUrl;
            boolean ready = gateway.state == GatewayService.State.RUNNING && url != null;
            String current = ready ? installCommand(url) : "";
            if (!current.contentEquals(command.getText())) command.setText(current);
            command.setVisibility(ready ? View.VISIBLE : View.GONE);
            install.setEnabled(ready);
            copy.setEnabled(ready);
            start.setVisibility(gateway.state == GatewayService.State.STOPPED
                    || gateway.state == GatewayService.State.ERROR ? View.VISIBLE : View.GONE);
            String message = ready ? "安装或更新命令" : gateway.state == GatewayService.State.ERROR
                    ? gateway.diagnostic : gateway.state == GatewayService.State.STARTING
                    ? "正在启动本机网关…" : "启动 Magpie 网关后可复制安装命令。";
            if (!message.contentEquals(status.getText())) status.setText(message);
            handler.postDelayed(this, 600);
        }
    };

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        getWindow().setStatusBarColor(PAPER);
        getWindow().setNavigationBarColor(PAPER);
        getWindow().getDecorView().setSystemUiVisibility(
                View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR | View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR);
        ScrollView scroll = new ScrollView(this);
        scroll.setBackgroundColor(PAPER);
        page = new LinearLayout(this);
        page.setOrientation(LinearLayout.VERTICAL);
        page.setPadding(dp(22), dp(20), dp(22), dp(32));
        scroll.addView(page);
        setContentView(scroll);
        TextView back = text("‹  返回", 16, 0);
        back.setPadding(0, dp(8), dp(14), dp(8));
        back.setOnClickListener(v -> finish());
        text("DSH Go 连接器", 29, 14).setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        text("首次连接或从 1.0 升级时，运行一次命令。连接器 1.1 会在 DSH Go 的模型菜单中按供应商显示模型。", 16, 10);
        text("1. 在 DSH Go 中打开一个本机对话。回到这里，点下方「复制命令并打开『全部功能』」。", 16, 14);
        text("2. 在「当前对话」中点「终端」。如果打开的是对话首页，点左上角展开对话列表，再点底部「全部功能」。", 16, 8);
        text("3. 在终端粘贴命令并按回车。完成后到引擎页重启本机引擎一次，以后模型会自动同步。", 16, 8);
        status = text("", 16, 18);
        status.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        command = text("", 13, 8);
        command.setTypeface(Typeface.MONOSPACE);
        command.setTextIsSelectable(true);
        command.setPadding(dp(12), dp(10), dp(12), dp(10));
        command.setBackgroundColor(0xffe4eee5);
        start = button("启动 Magpie 网关", v -> GatewayService.start(this));
        install = button("复制命令并打开『全部功能』", v -> {
            if (copyCommand()) DshGo.open(this, "all-features");
        });
        copy = button("仅复制命令", v -> copyCommand());
        button("打开 DSH Go 引擎页", v -> DshGo.open(this, "engine"));
    }

    private static String installCommand(String url) {
        return "d=\"$HOME/.local/share/magpie-mobile\"; old=\"$HOME/.dsh/dsh-go/plugins/dsh-magpie-mobile-sync\"; "
                + "if [ ! -f \"$d/package.json\" ] && [ -f \"$old/package.json\" ]; then d=\"$old\"; fi; mkdir -p \"$d\" && "
                + "node -e 'require(\"node:http\").get(process.argv[1],r=>r.pipe(process.stdout))' "
                + "'" + url + "' | tar -xz --strip-components=1 -C \"$d\" && "
                + "dsh plugin --profile web add \"$d\"";
    }

    private boolean copyCommand() {
        String url = GatewayService.dshPluginUrl;
        if (url == null || GatewayService.status().state != GatewayService.State.RUNNING) {
            Toast.makeText(this, "请先启动 Magpie 网关", Toast.LENGTH_SHORT).show();
            return false;
        }
        getSystemService(ClipboardManager.class).setPrimaryClip(
                ClipData.newPlainText("DSH Go 连接器命令", installCommand(url)));
        Toast.makeText(this, "已复制连接器命令", Toast.LENGTH_SHORT).show();
        return true;
    }

    @Override protected void onResume() {
        super.onResume();
        handler.post(render);
    }

    @Override protected void onPause() {
        handler.removeCallbacks(render);
        super.onPause();
    }

    private TextView text(String value, int size, int top) {
        TextView view = new TextView(this);
        view.setText(value);
        view.setTextColor(INK);
        view.setTextSize(size);
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(-1, -2);
        params.topMargin = dp(top);
        page.addView(view, params);
        return view;
    }

    private Button button(String value, View.OnClickListener action) {
        Button view = new Button(this);
        view.setText(value);
        view.setAllCaps(false);
        view.setTextColor(INK);
        view.setBackgroundTintList(ColorStateList.valueOf(0xffdce9df));
        view.setOnClickListener(action);
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(-1, -2);
        params.topMargin = dp(8);
        page.addView(view, params);
        return view;
    }

    private int dp(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }
}
