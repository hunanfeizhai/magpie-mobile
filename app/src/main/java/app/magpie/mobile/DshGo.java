package app.magpie.mobile;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.net.Uri;
import android.widget.Toast;

final class DshGo {
    private static final String PACKAGE = "io.github.ccch1mneyyy.dsh_app";

    static void installConnector(Activity from) {
        Intent install = new Intent(Intent.ACTION_VIEW, Uri.parse(from.getString(R.string.dsh_connector_link)))
                .setPackage(PACKAGE);
        if (!launch(from, install)) {
            new AlertDialog.Builder(from)
                    .setTitle("连接 DSH Go")
                    .setMessage("请安装 DSH Go 并启动本机引擎，然后回到这里连接。")
                    .setPositiveButton("下载 DSH Go", (dialog, which) -> launch(from,
                            new Intent(Intent.ACTION_VIEW, Uri.parse("https://github.com/ccch1mneyyy/dsh-Go/releases/latest"))))
                    .setNeutralButton("离线安装说明", (dialog, which) -> from.startActivity(new Intent(from, DshLinkActivity.class)))
                    .setNegativeButton("关闭", null).show();
        }
    }

    static void open(Activity from, String page) {
        Intent launcher = from.getPackageManager().getLaunchIntentForPackage(PACKAGE);
        Intent deepLink = new Intent(Intent.ACTION_VIEW, Uri.parse("dshgo://open/" + (page == null ? "engine" : page)))
                .setPackage(PACKAGE);
        if (launch(from, page == null ? launcher : deepLink)) return;
        if (launch(from, page == null ? deepLink : launcher)) {
            String hint = "all-features".equals(page) ? "点对话列表底部的「全部功能」"
                    : page == null ? "请返回 DSH Go 的本机对话" : "请在 DSH Go 中打开引擎页";
            Toast.makeText(from, hint, Toast.LENGTH_LONG).show();
            return;
        }
        new AlertDialog.Builder(from).setTitle("无法打开 DSH Go")
                .setMessage("请从手机桌面打开 DSH Go，并确认它已在当前用户空间启用。")
                .setPositiveButton("关闭", null).show();
    }

    private static boolean launch(Activity from, Intent intent) {
        if (intent == null) return false;
        try {
            from.startActivity(intent);
            return true;
        } catch (ActivityNotFoundException | SecurityException e) {
            return false;
        }
    }
}
