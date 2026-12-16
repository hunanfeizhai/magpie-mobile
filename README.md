# Magpie 手机版

把 Magpie 装进 Android 手机。打开 App 就能启动本机网关、管理供应商和试用模型。用 DSH Go 时，在 Magpie 里配一次供应商，之后就能在对话里先选供应商、再选模型。日常使用无需连接电脑。

## 下载

- **Android** · [下载安装包（ARM64）](https://github.com/hunanfeizhai/magpie-mobile/releases/latest/download/Magpie-Android.apk) · [查看版本发布](https://github.com/hunanfeizhai/magpie-mobile/releases)
- **iPhone / iPad** · 另一个项目 Magpie Mobile 提供 Xcode 构建安装说明，配套插件可用于与 Mac 配对。[iOS 安装说明](https://github.com/AndyChen1024/magpie-mobile/tree/main/magpie-ios) · [Mac 配对插件](https://github.com/AndyChen1024/magpie-connect-phone)

## 主要功能

- **手机本机运行。** APK 内置 Magpie 网关和用于运行供应商插件的 Bun。打开 App 即可启动网关，在管理台添加供应商、配置路由和查看用量，也可以先在 App 里试发一条消息。
- **连接官方 DSH Go。** 继续使用已安装的官方 DSH Go。在 Magpie 首页点「连接 DSH Go」，到插件安装页确认安装到本机。在线安装流程无需打开终端。
- **模型按供应商自动同步。** 添加或移除模型后，连接器约每 15 秒刷新一次目录。进入 DSH Go 对话时，可以先选供应商，再选模型。
- **从电脑迁移配置。** 微信或文件管理器收到 `.magpie-backup` 后，可以直接交给 Magpie 打开并输入口令。已配置为自定义供应商的 API 桥也能一起带过来。如果原来填的是 `127.0.0.1`，导入时可换成桥已经向手机开放的主机地址，保留端口和接口路径。

## 开始使用

安装后打开 **Magpie → 打开管理台 → 供应商**，添加自己的 API 或登录受支持的账号。回到首页点 **试用模型**，可以先确认模型能回复。

### 在 DSH Go 中使用

先在 [DSH Go](https://github.com/ccch1mneyyy/dsh-Go) 中启动本机引擎。首次使用时安装一次连接器；已经装好 1.1 连接器的用户可直接覆盖安装新版 APK。

1. 启动 DSH Go 的本机引擎。在 Magpie 首页点 **连接 DSH Go**。
2. 在 DSH Go 的插件导入页确认目标是 **本机** 并安装。如提示重启，点 **重启引擎**。
3. 打开一个 DSH Go 本机对话，点顶部模型名，先选供应商，再选模型。

GitHub 暂时无法访问时，点 **API 连接信息 → 连接器离线安装 → 离线安装方式**，复制命令并打开「全部功能」，在 **当前对话 → 终端** 粘贴运行。[查看终端入口截图](docs/DSH-Go-终端入口.png)

网关使用手机的 `127.0.0.1:3425`。需要长期在后台为 DSH Go 提供服务时，ColorOS 可在 **Magpie 应用信息 → 耗电管理** 中选择 **完全允许后台行为**。在 Magpie 首页或前台服务通知中可以停止网关。

DSH Go 连接器使用 OpenAI Chat Completions 接口。其他客户端接入时，需要支持自定义模型服务地址。

## 从电脑迁移

在电脑版 Magpie 导出 `.magpie-backup` 后，可以从微信打开附件，点 **用其他应用打开**，选择 **Magpie**。也可以通过文件管理器分享给 Magpie，或在 Magpie 首页点 **导入电脑备份** 选择下载的文件。

电脑已通过 USB 调试连接手机时，可把备份拖到 [Windows 备份传输工具](https://github.com/hunanfeizhai/magpie-mobile/releases/latest/download/Magpie-Backup-to-Phone.exe)，也可双击这个工具再选择文件。Windows 工具使用本机的 Android Platform Tools，把文件发送到手机「下载」目录并打开导入页。

在手机输入导出时设置的口令。导入结果页会显示处理数量，网关会重新加载。相同连接合并模型，同名但连接不同的供应商会分别保留。手机的网络与管理设置会保留。登录或插件的可用性取决于对应供应商对 Android 的支持。

### 迁移已有的 WorkBuddy 桥

如果电脑版已经把桥配成自定义 API 供应商，照常导出含供应商密钥的加密备份，在手机导入即可。桥使用手机能访问的域名或局域网 IP 时，沿用备份里的地址和模型。

如果电脑端写的是 `http://127.0.0.1:8787/v1`，而同一个桥已经对手机开放为 `http://192.168.1.20:8787/v1`，在手机导入页打开 **替换电脑本地桥的主机**，填写 `192.168.1.20`。手机会保留端口和路径。这项设置作用于本次备份中的本机桥地址。桥本身也运行在手机上时，保持原地址即可。

使用腾讯账号直接登录 WorkBuddy 的用户，可在手机管理台的 **供应商 → 添加供应商 → WorkBuddy** 登录。普通备份会把 WorkBuddy 等需要轮换凭据的登录留在电脑上。手机版 1.3.2 起支持 v1、v2 和 v3 加密备份。若要把登录转到手机，可在支持此功能的电脑版导出时勾选登录信息，再在高级选项中选择迁移登录。导出成功后，电脑会移除这些登录，请只在一台设备上导入。需要电脑和手机同时使用时，请在手机上单独登录。[上游迁移说明](https://github.com/yetone/magpie/blob/v0.1.6632/docs/subsystems/sync-backup.md#sign-ins-when-picked)

## 从源码构建

使用 Windows、PowerShell 7、JDK 17 和 Android SDK（Platform 34、Build Tools 34.0.0）。

1. 下载 [Magpie 0.1.6632 的 Android ARM64 程序](https://github.com/yetone/magpie-releases/releases/download/v0.1.6632/magpie-cli-android-arm64)，保存为 `app/src/main/jniLibs/arm64-v8a/libmagpie.so`。
2. 下载 [Bun 1.4.2 的 Android ARM64 压缩包](https://github.com/oven-sh/bun/releases/download/bun-v1.4.2/bun-linux-aarch64-android.zip)，将其中的 `bun` 放入同一目录，命名为 `libbun.so`。Bun 用于运行供应商插件。
3. 使用自己的 Android 签名密钥构建。以下示例会提示输入密钥口令，安装包输出到 `dist/Magpie-Android.apk`。

```powershell
./build.ps1 -SdkRoot $env:ANDROID_HOME -JdkRoot $env:JAVA_HOME -Keystore C:/keys/android-release.jks
```

Magpie 和 Bun 的许可随 APK 分发，见 [第三方许可](app/src/main/assets/licenses/)。
