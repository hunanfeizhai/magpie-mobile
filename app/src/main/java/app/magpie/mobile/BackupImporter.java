package app.magpie.mobile;

import android.content.Context;
import android.net.Uri;
import android.os.SystemClock;

import java.io.BufferedReader;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.Arrays;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import java.util.concurrent.atomic.AtomicReference;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public final class BackupImporter {
    private static final AtomicReference<FutureTask<String>> pending = new AtomicReference<>();
    private static final Pattern PROVIDERS = Pattern.compile("providers: (\\d+) added, (\\d+) replaced");
    private static final Pattern SIGN_INS = Pattern.compile("sign-ins: (\\d+) added, (\\d+) updated, (\\d+) kept");
    private static final Pattern USAGE = Pattern.compile("usage history: (\\d+) calls added");

    public static boolean isBusy() { return pending.get() != null; }
    static FutureTask<String> pending() { return pending.get(); }
    static void finished(FutureTask<String> task) { pending.compareAndSet(task, null); }

    public static String restore(Context context, Uri uri, String passphrase, String bridgeHost) throws Exception {
        if (uri == null || !"content".equals(uri.getScheme())) throw new IOException("请选择备份文件。");
        if (passphrase == null || passphrase.isEmpty()) throw new IOException("请输入备份密码。");
        Context app = context.getApplicationContext();
        char[] password = passphrase.toCharArray();
        FutureTask<String> task = new FutureTask<>(() -> {
            try {
                return apply(app, uri, password, bridgeHost);
            } finally {
                Arrays.fill(password, '\0');
            }
        });
        if (!pending.compareAndSet(null, task)) {
            Arrays.fill(password, '\0');
            throw new IOException("正在导入另一份备份。");
        }
        try {
            GatewayService.start(app);
        } catch (RuntimeException e) {
            finished(task);
            Arrays.fill(password, '\0');
            throw new IOException("请从手机前台打开 Magpie，再试一次。", e);
        }
        String result;
        try {
            result = task.get();
        } catch (ExecutionException e) {
            Throwable failure = e.getCause();
            if (failure instanceof Exception) throw (Exception) failure;
            throw new IOException("备份导入失败。", failure);
        }
        long until = SystemClock.elapsedRealtime() + 35000;
        while (SystemClock.elapsedRealtime() < until) {
            GatewayService.Snapshot state = GatewayService.status();
            if (state.state == GatewayService.State.RUNNING) return result + "\n本机网关已重新加载。";
            if (state.state == GatewayService.State.ERROR) return result + "\n网关启动失败，请在首页查看原因。";
            Thread.sleep(150);
        }
        return result + "\n请在首页查看本机网关的启动状态。";
    }

    private static Path work(Context context) throws IOException {
        Path path = new File(context.getNoBackupFilesDir(), "magpie-import").toPath();
        return Files.createDirectories(path);
    }

    // The snapshot remains under its original name until the import commits.
    // A fresh service can restore it after Android ends the app during an import.
    static void recover(Context context) throws IOException {
        Path work = work(context);
        Path original = work.resolve("original");
        if (Files.exists(original)) {
            Path live = context.getFilesDir().toPath();
            erase(live);
            Files.move(original, live, StandardCopyOption.ATOMIC_MOVE);
        }
        erase(work.resolve("copying"));
        erase(work.resolve("retired"));
        Files.deleteIfExists(work.resolve("incoming.enc"));
        Files.deleteIfExists(work.resolve("mobile.enc"));
    }

    private static String apply(Context context, Uri uri, char[] password, String bridgeHost) throws Exception {
        recover(context);
        Path work = work(context);
        Path incoming = work.resolve("incoming.enc");
        Path mobile = work.resolve("mobile.enc");
        Path live = context.getFilesDir().toPath();
        Path original = work.resolve("original");
        try {
            try (InputStream source = context.getContentResolver().openInputStream(uri)) {
                if (source == null) throw new IOException("无法读取所选文件。");
                Files.copy(source, incoming);
            }
            BackupPayload payload = BackupPayload.open(incoming.toFile(), password);
            payload.writeMobile(mobile.toFile(), password, live.resolve("config/magpie/providers.json").toFile(), bridgeHost);
            Path copying = work.resolve("copying");
            copyTree(live, copying);
            Files.move(copying, original, StandardCopyOption.ATOMIC_MOVE);
            String changes = restoreNative(context, mobile.toFile(), password);
            Files.move(original, work.resolve("retired"), StandardCopyOption.ATOMIC_MOVE);
            return payload.summary() + "\n" + changes;
        } finally {
            recover(context);
        }
    }

    private static String restoreNative(Context context, File backup, char[] password) throws Exception {
        try (LoopbackProxy proxy = new LoopbackProxy(context.getAssets())) {
            ProcessBuilder command = GatewayService.nativeCommand(context, proxy.url(), "restore", "--no-agents",
                    "--no-agent-settings", "--no-library", backup.getAbsolutePath());
            command.redirectErrorStream(true);
            Process child = command.start();
            try {
                // The CLI accepts its passphrase on one line from stdin.
                byte[] pass = new String(password).getBytes(StandardCharsets.UTF_8);
                try (OutputStream stdin = child.getOutputStream()) {
                    stdin.write(pass);
                    stdin.write('\n');
                } finally {
                    Arrays.fill(pass, (byte) 0);
                }
                String providers = "";
                String signIns = "";
                String usage = "";
                int pluginFailures = 0;
                try (BufferedReader out = new BufferedReader(new InputStreamReader(child.getInputStream(), StandardCharsets.UTF_8))) {
                    String line;
                    while ((line = out.readLine()) != null) {
                        Matcher p = PROVIDERS.matcher(line);
                        if (p.find()) providers = "供应商新增 " + p.group(1) + " 个，更新 " + p.group(2) + " 个。";
                        Matcher s = SIGN_INS.matcher(line);
                        if (s.find()) signIns = "\n登录记录新增 " + s.group(1) + " 条，更新 " + s.group(2) + " 条，沿用 " + s.group(3) + " 条。";
                        Matcher u = USAGE.matcher(line);
                        if (u.find()) usage = "\n新增 " + u.group(1) + " 条使用记录。";
                        if (line.contains("Couldn't add the plugin ")) pluginFailures++;
                    }
                }
                if (child.waitFor() != 0) throw new IOException("Magpie 未能完成导入，手机原有配置已保留。");
                String plugins = pluginFailures == 0 ? "" : "\n有 " + pluginFailures + " 个插件安装失败，可在管理台查看并重试。";
                return (providers.isEmpty() ? "供应商配置已导入。" : providers) + signIns + usage + plugins;
            } finally {
                if (child.isAlive()) {
                    child.destroyForcibly();
                    child.waitFor();
                }
            }
        }
    }

    private static void copyTree(Path from, Path to) throws IOException {
        Files.walkFileTree(from, new SimpleFileVisitor<Path>() {
            @Override public FileVisitResult preVisitDirectory(Path dir, BasicFileAttributes attributes) throws IOException {
                Files.createDirectory(to.resolve(from.relativize(dir)));
                return FileVisitResult.CONTINUE;
            }
            @Override public FileVisitResult visitFile(Path file, BasicFileAttributes attributes) throws IOException {
                Path dest = to.resolve(from.relativize(file));
                if (attributes.isSymbolicLink()) {
                    Files.createSymbolicLink(dest, Files.readSymbolicLink(file));
                } else if (attributes.isRegularFile()) {
                    Files.copy(file, dest, StandardCopyOption.COPY_ATTRIBUTES, LinkOption.NOFOLLOW_LINKS);
                }
                return FileVisitResult.CONTINUE;
            }
        });
    }

    private static void erase(Path root) throws IOException {
        if (!Files.exists(root, LinkOption.NOFOLLOW_LINKS)) return;
        Files.walkFileTree(root, new SimpleFileVisitor<Path>() {
            @Override public FileVisitResult visitFile(Path file, BasicFileAttributes attributes) throws IOException {
                Files.delete(file);
                return FileVisitResult.CONTINUE;
            }
            @Override public FileVisitResult postVisitDirectory(Path directory, IOException error) throws IOException {
                if (error != null) throw error;
                Files.delete(directory);
                return FileVisitResult.CONTINUE;
            }
        });
    }
}
