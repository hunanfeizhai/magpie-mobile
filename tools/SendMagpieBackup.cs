using System;
using System.Collections.Generic;
using System.Diagnostics;
using System.Drawing;
using System.IO;
using System.Linq;
using System.Text;
using System.Text.RegularExpressions;
using System.Threading;
using System.Threading.Tasks;
using System.Windows.Forms;

internal static class SendMagpieBackup {
    const string Title = "发送 Magpie 备份到手机";
    const string Extension = ".magpie-backup";
    const string Activity = "app.magpie.mobile/.BackupImportActivity";
    const string MediaFiles = "content://media/external/file";
    const string Downloads = "/sdcard/Download/";
    static string adb;

    [STAThread]
    static void Main(string[] args) {
        Application.EnableVisualStyles();
        try {
            if (args.Length > 1) throw new Exception("请每次发送一个备份文件。");
            string file = args.FirstOrDefault();
            if (file == null) {
                using (var dialog = new OpenFileDialog {
                    Title = "选择电脑端 Magpie 导出的备份",
                    Filter = "Magpie 备份 (*.magpie-backup)|*.magpie-backup"
                }) {
                    if (dialog.ShowDialog() != DialogResult.OK) return;
                    file = dialog.FileName;
                }
            }
            file = Path.GetFullPath(file);
            if (!File.Exists(file) || !Path.GetExtension(file).Equals(Extension, StringComparison.OrdinalIgnoreCase))
                throw new Exception("请选择已有的 .magpie-backup 备份文件。");
            adb = FindAdb();
            string serial = ChooseDevice();
            if (serial != null) ShowTransfer(serial, file);
        } catch (Exception error) {
            MessageBox.Show(error.Message, Title, MessageBoxButtons.OK, MessageBoxIcon.Warning);
            Environment.ExitCode = 1;
        }
    }

    static string FindAdb() {
        var dirs = new List<string> { AppDomain.CurrentDomain.BaseDirectory };
        dirs.AddRange((Environment.GetEnvironmentVariable("PATH") ?? "").Split(Path.PathSeparator));
        foreach (string variable in new [] { "ANDROID_SDK_ROOT", "ANDROID_HOME" }) {
            string sdk = Environment.GetEnvironmentVariable(variable);
            if (!String.IsNullOrWhiteSpace(sdk)) dirs.Add(Path.Combine(sdk, "platform-tools"));
        }
        dirs.Add(Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.LocalApplicationData),
                              "Android", "Sdk", "platform-tools"));
        foreach (string dir in dirs.Where(d => !String.IsNullOrWhiteSpace(d))) {
            string file = Path.Combine(dir.Trim().Trim('"'), "adb.exe");
            if (File.Exists(file)) return file;
        }
        throw new Exception("没有找到 adb.exe。请安装 Android SDK Platform-Tools 并将其加入 PATH，也可将此工具放进 platform-tools 文件夹。");
    }

    static string ChooseDevice() {
        string listing = Run("devices", "-l").Require();
        var devices = new Dictionary<string, string>();
        foreach (Match row in Regex.Matches(listing, @"(?m)^(\S+)\s+device\b([^\r\n]*)")) {
            string serial = row.Groups[1].Value;
            if (serial.Contains(":") || serial.StartsWith("emulator-") || serial.Contains("._tcp")) continue;
            var model = Regex.Match(row.Groups[2].Value, @"\bmodel:(\S+)");
            devices.Add(serial, model.Success ? model.Groups[1].Value.Replace('_', ' ') + "   ·   " + serial : serial);
        }
        if (devices.Count == 0)
            throw new Exception("没有已授权的 USB 手机。请用数据线连接，开启 USB 调试，解锁手机并允许这台电脑调试后重试。");
        if (devices.Count == 1) return devices.Keys.First();
        using (var form = new Form {
            Text = "选择接收备份的手机", ClientSize = new Size(410, 190),
            StartPosition = FormStartPosition.CenterScreen, FormBorderStyle = FormBorderStyle.FixedDialog,
            MinimizeBox = false, MaximizeBox = false
        }) {
            var list = new ListBox { Dock = DockStyle.Fill, DataSource = devices.ToList(), DisplayMember = "Value" };
            var select = new Button { Dock = DockStyle.Bottom, Text = "发送到选中的手机", Height = 40, DialogResult = DialogResult.OK };
            form.Controls.Add(list);
            form.Controls.Add(select);
            form.AcceptButton = select;
            if (form.ShowDialog() != DialogResult.OK) return null;
            return ((KeyValuePair<string, string>)list.SelectedItem).Key;
        }
    }

    static void ShowTransfer(string serial, string file) {
        using (var form = new Form {
            Text = Title, StartPosition = FormStartPosition.CenterScreen, ClientSize = new Size(410, 88),
            FormBorderStyle = FormBorderStyle.FixedDialog, ControlBox = false
        }) {
            var label = new Label { Text = "正在传送备份并打开手机导入页…", AutoSize = true, Left = 16, Top = 16 };
            form.Controls.Add(label);
            form.Controls.Add(new ProgressBar { Style = ProgressBarStyle.Marquee, Left = 16, Top = 46, Width = 376 });
            Exception failure = null;
            string result = null;
            form.Shown += async delegate {
                try { result = await Task.Run(() => Transfer(serial, file)); }
                catch (Exception error) { failure = error; }
                form.Close();
            };
            form.ShowDialog();
            if (failure != null) throw failure;
            MessageBox.Show(result, Title, MessageBoxButtons.OK, MessageBoxIcon.Information);
        }
    }

    static string Transfer(string serial, string local) {
        string original = Path.GetFileName(local);
        string name = original;
        Shell(serial, "mkdir", "-p", Downloads).Require();
        for (int suffix = 2; Shell(serial, "test", "-e", Downloads + name).Code == 0; suffix++)
            name = Path.GetFileNameWithoutExtension(original) + " (" + suffix + ")" + Path.GetExtension(original);
        string staging = Downloads + ".magpie-" + Guid.NewGuid().ToString("N") + ".pending";
        try {
            Run("-s", serial, "push", local, staging).Require();
            Shell(serial, "mv", staging, Downloads + name).Require();
        } finally {
            Shell(serial, "rm", "-f", staging);
        }
        string resolved = Shell(serial, "readlink", "-f", Downloads).Output.Trim();
        string deviceDirectory = resolved.StartsWith("/storage/") ? resolved.TrimEnd('/') + "/" : "/sdcard/Download/";
        string scanUri = "file://" + deviceDirectory + Uri.EscapeDataString(name);
        Shell(serial, "am", "broadcast", "--user", "current", "-a", "android.intent.action.MEDIA_SCANNER_SCAN_FILE", "-d", scanUri);
        string where = "_data='" + (deviceDirectory + name).Replace("'", "''") + "'";
        for (int attempt = 0; attempt < 14; attempt++) {
            var query = Shell(serial, "content", "query", "--uri", MediaFiles, "--projection", "_id", "--where", where);
            var id = Regex.Match(query.Output, @"\b_id=(\d+)\b");
            if (id.Success) {
                var open = Shell(serial, "am", "start", "-W", "--user", "current", "-n", Activity,
                    "-a", "android.intent.action.VIEW", "-d", MediaFiles + "/" + id.Groups[1].Value,
                    "-t", "application/octet-stream", "--grant-read-uri-permission");
                if (Opened(open)) return "已发送到手机的下载目录：\n" + name + "\n\n请在手机 Magpie 的导入页输入备份口令。";
                break;
            }
            if (query.Code != 0 || query.Output.Contains("Exception")) break;
            Thread.Sleep(350);
        }
        var manual = Shell(serial, "am", "start", "-W", "--user", "current", "-n", Activity);
        if (Opened(manual))
            return "备份已传到手机。请在 Magpie 导入页点「选择备份文件」，进入「下载」并选择：\n" + name;
        throw new Exception("文件已传到手机的下载目录：\n" + name
            + "\n\n无法打开 Magpie 导入页。请安装支持备份导入的 Magpie，再从首页打开「导入电脑备份」。");
    }

    static bool Opened(Result result) {
        return result.Code == 0 && !Regex.IsMatch(result.Output, @"(?im)^\s*(error|exception|securityexception)|permission denial");
    }

    static Result Shell(string serial, params string[] arguments) {
        string command = String.Join(" ", arguments.Select(a => "'" + a.Replace("'", "'\\''") + "'"));
        return Run("-s", serial, "shell", command);
    }

    sealed class Result {
        internal int Code;
        internal string Output;
        internal string Require() {
            if (Code != 0) throw new Exception("ADB 操作失败。\n" + Output.Trim());
            return Output;
        }
    }

    static Result Run(params string[] arguments) {
        var start = new ProcessStartInfo(adb, String.Join(" ", arguments.Select(WindowsArgument))) {
            UseShellExecute = false, CreateNoWindow = true, RedirectStandardOutput = true, RedirectStandardError = true,
            StandardOutputEncoding = Encoding.UTF8, StandardErrorEncoding = Encoding.UTF8
        };
        using (var process = Process.Start(start)) {
            Task<string> output = process.StandardOutput.ReadToEndAsync();
            Task<string> error = process.StandardError.ReadToEndAsync();
            process.WaitForExit();
            return new Result { Code = process.ExitCode, Output = output.Result + "\n" + error.Result };
        }
    }

    static string WindowsArgument(string argument) {
        var result = new StringBuilder("\"");
        int slashes = 0;
        foreach (char c in argument) {
            if (c == '\\') { slashes++; continue; }
            result.Append('\\', c == '"' ? 2 * slashes + 1 : slashes);
            result.Append(c);
            slashes = 0;
        }
        return result.Append('\\', 2 * slashes).Append('"').ToString();
    }
}
