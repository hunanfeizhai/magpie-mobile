# DSH Go Magpie · 安卓手机连接 Magpie

在 Android 手机上用 Magpie 给 DSH Go 的本机 Harness 配置模型。在 Magpie 里添加一次供应商，就能在 DSH Go 的对话中按供应商选模型。网关和连接器都运行在手机上，日常使用无需连接电脑。

## 下载

- **Android** · [下载安装包（ARM64）](https://github.com/hunanfeizhai/dshgo-magpie/releases/latest/download/Magpie-Android.apk) · [查看版本发布](https://github.com/hunanfeizhai/dshgo-magpie/releases)
- **iPhone / iPad** · [前往 Magpie Mobile 的 iOS 安装说明](https://github.com/AndyChen1024/magpie-mobile/tree/main/magpie-ios)。目前可按说明用 Xcode 构建。如需与 Mac 配对，参见 [Magpie Connect Phone](https://github.com/AndyChen1024/magpie-connect-phone)。

安装后打开 **Magpie → 打开管理台 → 供应商**，添加自己的 API 或登录受支持的账号。回到首页点 **试用模型**，可以先确认模型能回复。

## 在 DSH Go 中使用

先在 [DSH Go](https://github.com/ccch1mneyyy/dsh-Go) 中启动本机引擎。首次使用时安装一次连接器；已经装好 1.1 连接器的用户可直接覆盖安装新版 APK。

1. 启动 DSH Go 的本机引擎。在 Magpie 首页点 **连接 DSH Go**。
2. 在 DSH Go 的插件导入页确认目标是 **本机** 并安装。如提示重启，点 **重启引擎**。
3. 打开一个 DSH Go 本机对话，点顶部模型名，先选供应商，再选模型。

GitHub 暂时无法访问时，点 **API 连接信息 → 连接器离线安装 → 离线安装方式**，复制命令并打开「全部功能」，在 **当前对话 → 终端** 粘贴运行。[查看终端入口截图](docs/DSH-Go-终端入口.png)

以后在 Magpie 添加或移除模型，连接器会每 15 秒刷新一次目录。

网关使用手机的 `127.0.0.1:3425`。需要长期在后台为 DSH Go 提供服务时，ColorOS 可在 **Magpie 应用信息 → 耗电管理** 中选择 **完全允许后台行为**。在 Magpie 首页或前台服务通知中可以停止网关。

## 从电脑迁移

在电脑版 Magpie 导出 `.magpie-backup` 后，可以从微信打开附件，点 **用其他应用打开**，选择 **Magpie**。也可以通过文件管理器分享给 Magpie，或在 Magpie 首页点 **导入电脑备份** 选择下载的文件。

电脑已通过 USB 调试连接手机时，可把备份拖到 [Windows 备份传输工具](https://github.com/hunanfeizhai/dshgo-magpie/releases/latest/download/Magpie-Backup-to-Phone.exe)，也可双击这个工具再选择文件。Windows 工具使用本机的 Android Platform Tools，把文件发送到手机「下载」目录并打开导入页。

在手机输入导出时设置的口令。导入结果页会显示处理数量，网关会重新加载。相同连接合并模型，同名但连接不同的供应商会分别保留。手机的网络与管理设置会保留。登录或插件的可用性取决于对应供应商对 Android 的支持。

### 迁移已有的 WorkBuddy 桥

如果电脑版已经把桥配成自定义 API 供应商，照常导出含供应商密钥的加密备份，在手机导入即可。桥使用手机能访问的域名或局域网 IP 时，沿用备份里的地址和模型。

如果电脑端写的是 `http://127.0.0.1:8787/v1`，而同一个桥已经对手机开放为 `http://192.168.1.20:8787/v1`，在手机导入页打开 **替换电脑本地桥的主机**，填写 `192.168.1.20`。手机会保留端口和路径。这项设置作用于本次备份中的本机桥地址。桥本身也运行在手机上时，保持原地址即可。

使用腾讯账号直接登录 WorkBuddy 的用户，可在手机管理台的 **供应商 → 添加供应商 → WorkBuddy** 登录。Magpie 原生备份会排除 WorkBuddy 的轮换登录凭据。[上游备份实现](https://github.com/yetone/magpie/blob/v0.1.5450/internal/provider/signins_carry.go)

## 从源码构建

使用 Windows、PowerShell 7、JDK 17 和 Android SDK（Platform 34、Build Tools 34.0.0）。

1. 下载 [Magpie 0.1.5450 的 Android ARM64 程序](https://github.com/yetone/magpie-releases/releases/download/v0.1.5450/magpie-cli-android-arm64)，保存为 `app/src/main/jniLibs/arm64-v8a/libmagpie.so`。
2. 下载 [Bun 1.4.2 的 Android ARM64 压缩包](https://github.com/oven-sh/bun/releases/download/bun-v1.4.2/bun-linux-aarch64-android.zip)，将其中的 `bun` 放入同一目录，命名为 `libbun.so`。Bun 用于运行供应商插件。
3. 使用自己的 Android 签名密钥构建。以下示例会提示输入密钥口令，安装包输出到 `dist/Magpie-Android.apk`。

```powershell
./build.ps1 -SdkRoot $env:ANDROID_HOME -JdkRoot $env:JAVA_HOME -Keystore C:/keys/android-release.jks
```

Magpie 和 Bun 的许可随 APK 分发，见 [第三方许可](app/src/main/assets/licenses/)。
