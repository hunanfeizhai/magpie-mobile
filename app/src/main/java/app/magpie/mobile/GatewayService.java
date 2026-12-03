package app.magpie.mobile;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.SystemClock;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.InetSocketAddress;
import java.net.Proxy;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;

public final class GatewayService extends Service {
    private static final String LOOPBACK = "127.0.0.1";
    private static final int GATEWAY_PORT = 3425;
    private static final int WEB_PORT = 3430;
    private static final String GATEWAY_ADDRESS = LOOPBACK + ":" + GATEWAY_PORT;
    private static final String WEB_ADDRESS = LOOPBACK + ":" + WEB_PORT;
    public static final String API_URL = "http://" + GATEWAY_ADDRESS + "/v1";
    public static final String WEB_URL = "http://" + WEB_ADDRESS + "/";
    public static volatile String dshPluginUrl;

    public enum State { STOPPED, STARTING, RUNNING, STOPPING, ERROR }

    public static final class Snapshot {
        public final State state;
        public final String diagnostic;

        Snapshot(State state, String diagnostic) {
            this.state = state;
            this.diagnostic = diagnostic;
        }
    }

    private static final String ACTION_STOP = "app.magpie.mobile.STOP";
    private static final String CHANNEL = "gateway";
    private static final int NOTIFICATION_ID = 3425;
    private static volatile Snapshot snapshot = new Snapshot(State.STOPPED, "");
    private final Handler main = new Handler(Looper.getMainLooper());
    private volatile boolean stopping;
    private volatile Process child;
    private boolean destroyed;
    private boolean importing;
    private Thread worker;

    public static Snapshot status() {
        return snapshot;
    }

    public static void start(Context context) {
        context.startForegroundService(new Intent(context, GatewayService.class));
    }

    public static void stop(Context context) {
        context.startService(new Intent(context, GatewayService.class).setAction(ACTION_STOP));
    }

    private static synchronized String webKey(Context context) {
        SharedPreferences prefs = context.getSharedPreferences("gateway", MODE_PRIVATE);
        String key = prefs.getString("webKey", null);
        if (key == null) {
            key = UUID.randomUUID().toString();
            prefs.edit().putString("webKey", key).apply();
        }
        return key;
    }

    public static String managementUrl(Context context) {
        return WEB_URL + "?k=" + webKey(context);
    }

    @Override public void onCreate() {
        super.onCreate();
        getSystemService(NotificationManager.class).createNotificationChannel(
                new NotificationChannel(CHANNEL, "本机网关", NotificationManager.IMPORTANCE_LOW));
    }

    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        if (BackupImporter.isBusy()) {
            startForeground(NOTIFICATION_ID, notification("正在导入备份"));
            if (worker == null) {
                beginImport();
            } else if (!importing) {
                snapshot = new Snapshot(State.STOPPING, "");
                requestStop();
            }
            return START_STICKY;
        }
        if (intent != null && ACTION_STOP.equals(intent.getAction())) {
            if (worker == null) {
                stopSelf();
            } else {
                snapshot = new Snapshot(State.STOPPING, "");
                requestStop();
            }
            return START_NOT_STICKY;
        }
        if (worker == null) beginGateway();
        return START_STICKY;
    }

    private void beginGateway() {
        stopping = false;
        snapshot = new Snapshot(State.STARTING, "");
        startForeground(NOTIFICATION_ID, notification("正在启动"));
        worker = new Thread(this::runGateway, "magpie-gateway");
        worker.start();
    }

    private void beginImport() {
        FutureTask<String> task = BackupImporter.pending();
        importing = true;
        snapshot = new Snapshot(State.STOPPING, "");
        worker = new Thread(() -> {
            task.run();
            main.post(() -> {
                BackupImporter.finished(task);
                if (destroyed) return;
                importing = false;
                beginGateway();
            });
        }, "magpie-backup");
        worker.start();
    }

    private Notification notification(String message) {
        int flags = PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT;
        PendingIntent open = PendingIntent.getActivity(this, 0, new Intent(this, MainActivity.class), flags);
        PendingIntent stop = PendingIntent.getService(this, 1,
                new Intent(this, GatewayService.class).setAction(ACTION_STOP), flags);
        return new Notification.Builder(this, CHANNEL)
                .setContentTitle("Magpie 本机网关")
                .setContentText(message)
                .setContentIntent(open)
                .setSmallIcon(R.drawable.ic_magpie)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .addAction(new Notification.Action.Builder(null, "停止网关", stop).build())
                .build();
    }

    private void requestStop() {
        stopping = true;
        Process process = child;
        if (process != null) {
            process.destroy();
            main.postDelayed(() -> {
                if (process.isAlive()) process.destroyForcibly();
            }, 8000);
        }
    }

    private void runGateway() {
        String error = "";
        Process process = null;
        LoopbackProxy outbound = null;
        try {
            BackupImporter.recover(this);
            checkFree(GATEWAY_PORT);
            checkFree(WEB_PORT);
            if (!stopping) {
                outbound = new LoopbackProxy(getAssets());
                dshPluginUrl = outbound.pluginUrl();
                process = launch(outbound.url());
                child = process;
                if (!stopping) {
                    waitUntilReady(process);
                }
                if (!stopping) {
                    main.post(() -> {
                        if (destroyed || stopping) return;
                        snapshot = new Snapshot(State.RUNNING, "");
                        getSystemService(NotificationManager.class).notify(NOTIFICATION_ID,
                                notification("正在运行 · " + GATEWAY_ADDRESS));
                    });
                    int code = process.waitFor();
                    if (code != 0) error = exitMessage(code);
                }
            }
        } catch (Exception e) {
            error = e.getMessage() != null ? e.getMessage() : "网关启动失败";
        } finally {
            if (process != null && process.isAlive()) {
                process.destroy();
                try {
                    if (!process.waitFor(8, TimeUnit.SECONDS)) process.destroyForcibly().waitFor();
                } catch (InterruptedException e) {
                    process.destroyForcibly();
                    Thread.currentThread().interrupt();
                }
            }
            if (outbound != null) outbound.close();
            dshPluginUrl = null;
            child = null;
            String message = error;
            main.post(() -> {
                if (destroyed) return;
                worker = null;
                if (BackupImporter.isBusy()) {
                    beginImport();
                    return;
                }
                snapshot = stopping || message.isEmpty()
                        ? new Snapshot(State.STOPPED, "") : new Snapshot(State.ERROR, message);
                stopForeground(STOP_FOREGROUND_REMOVE);
                stopSelf();
            });
        }
    }

    private static void checkFree(int port) throws IOException {
        try (ServerSocket socket = new ServerSocket()) {
            socket.setReuseAddress(true);
            socket.bind(new InetSocketAddress(LOOPBACK, port));
        } catch (java.net.BindException e) {
            throw new IOException("本机端口 " + port + " 已被占用。请停止使用该端口的服务后重试。", e);
        }
    }

    private Process launch(String proxyUrl) throws IOException {
        ProcessBuilder builder = nativeCommand(this, proxyUrl, "web",
                "--addr", WEB_ADDRESS, "--no-open", "--gateway");
        builder.environment().put("MAGPIE_WEB_KEY", webKey(this));
        // Upstream prints its management sign-in link on stdout.
        builder.redirectErrorStream(true);
        builder.redirectOutput(new File("/dev/null"));
        return builder.start();
    }

    static ProcessBuilder nativeCommand(Context context, String proxyUrl, String... args) {
        File executable = new File(context.getApplicationInfo().nativeLibraryDir, "libmagpie.so");
        File home = context.getFilesDir();
        java.util.ArrayList<String> command = new java.util.ArrayList<>();
        command.add(executable.getAbsolutePath());
        java.util.Collections.addAll(command, args);
        ProcessBuilder builder = new ProcessBuilder(command);
        builder.directory(home);
        Map<String, String> env = builder.environment();
        env.put("HOME", home.getAbsolutePath());
        env.put("XDG_CONFIG_HOME", new File(home, "config").getAbsolutePath());
        env.put("XDG_DATA_HOME", new File(home, "data").getAbsolutePath());
        env.put("XDG_STATE_HOME", new File(home, "state").getAbsolutePath());
        env.put("XDG_CACHE_HOME", context.getCacheDir().getAbsolutePath());
        env.put("TMPDIR", context.getCacheDir().getAbsolutePath());
        env.put("MAGPIE_BUN", new File(context.getApplicationInfo().nativeLibraryDir, "libbun.so").getAbsolutePath());
        env.put("MAGPIE_ADDR", GATEWAY_ADDRESS);
        env.put("MAGPIE_DRAIN", "3s");
        env.put("HTTP_PROXY", proxyUrl);
        env.put("HTTPS_PROXY", proxyUrl);
        env.put("http_proxy", proxyUrl);
        env.put("https_proxy", proxyUrl);
        env.put("NO_PROXY", "localhost,127.0.0.1,::1");
        env.put("no_proxy", "localhost,127.0.0.1,::1");
        return builder;
    }

    private void waitUntilReady(Process process) throws IOException, InterruptedException {
        long deadline = SystemClock.elapsedRealtime() + 30000;
        while (!stopping && process.isAlive()) {
            if (gatewayReady() && webReady()) return;
            if (SystemClock.elapsedRealtime() >= deadline) {
                throw new IOException("等待本机网关或管理台启动超时。");
            }
            process.waitFor(180, TimeUnit.MILLISECONDS);
        }
        if (!stopping) throw new IOException(exitMessage(process.exitValue()));
    }

    private static String exitMessage(int code) {
        return "Magpie 内核已退出（" + code + "）。";
    }

    private static boolean gatewayReady() {
        HttpURLConnection http = null;
        try {
            http = (HttpURLConnection) new URL("http://" + GATEWAY_ADDRESS + "/").openConnection(Proxy.NO_PROXY);
            http.setConnectTimeout(400);
            http.setReadTimeout(800);
            http.setInstanceFollowRedirects(false);
            if (http.getResponseCode() != 200) return false;
            try (InputStream input = http.getInputStream()) {
                byte[] response = new byte[4096];
                int size = 0;
                while (size < response.length) {
                    int count = input.read(response, size, response.length - size);
                    if (count < 0) break;
                    size += count;
                }
                return new String(response, 0, size, StandardCharsets.UTF_8).contains("\"magpie\"");
            }
        } catch (IOException e) {
            return false;
        } finally {
            if (http != null) http.disconnect();
        }
    }

    private static boolean webReady() {
        try (Socket socket = new Socket()) {
            socket.connect(new InetSocketAddress(LOOPBACK, WEB_PORT), 400);
            return true;
        } catch (IOException e) {
            return false;
        }
    }

    @Override public void onDestroy() {
        destroyed = true;
        if (worker != null) {
            requestStop();
            snapshot = new Snapshot(State.STOPPED, "");
        }
        super.onDestroy();
    }

    @Override public IBinder onBind(Intent intent) {
        return null;
    }
}
