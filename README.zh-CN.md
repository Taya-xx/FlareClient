# Mindustry Launcher

[한국어](README.md) · [English](README.en.md) · **简体中文**

Mindustry Launcher 是一款适用于 Windows 和 Android 的启动器，可为不同版本的 Mindustry 管理独立的启动配置。Windows 版在电脑上构建游戏，Android 版在手机上构建游戏 APK。

登录 GitHub 后，在两台设备上选择同一个**私有仓库**，即可同步启动配置、用户共享设置、配置图片、游戏存档和共享存档。启动器会在打开时检查同步，也可以在设置中手动同步。Windows 游戏构建产物和 Android APK 分别保存在各自的设备上。同步数据的大小上限为 48 MiB。

公开发行版会在启动时检查 GitHub 上是否有新版。Windows 版重启启动器后应用更新，Android 版需在系统安装界面确认。

Windows 版和 Android 版首次启动时使用系统显示语言。你也可以在设置中选择 한국어、English 或简体中文。如果系统语言不受支持，启动器将以英语显示。

## Android

请在运行 Android 9 或更高版本的 64 位 ARM 或 x86_64 设备上安装启动器 APK。已安装 v1 的用户可直接覆盖安装更新后的启动器 APK。

在启动配置中点击**启动**后，启动器会下载适合设备的构建工具，并从源代码构建所选版本的 Mindustry APK。下载后的工具可供后续构建重复使用，也可在设置中选择**清除缓存**来移除。系统提示安装游戏 APK 时，请确认安装。安装完成后，可以从启动器的配置中打开游戏，也可在 Android 的已安装应用列表中查看。构建旧版游戏需要该版本具备兼容的 Android 构建配置。

登录 GitHub 时，先复制验证码并在浏览器中授权，然后返回启动器选择同步仓库。

如需从源代码构建 Android 启动器，请运行 `android/builder/bundle-runtime.py`，用 `--out`、`--cache` 和 `--llvm` 指定路径并准备工具。再将输出文件夹通过 `-Runtime` 参数传给 `android/build.ps1`。构建需要 Android SDK 35、JDK，以及支持 ARM64 和 x86_64 目标架构的 LLVM。工具压缩包中的 `notices` 列出了软件包版本、校验值和源代码链接。

## Windows

已有 Windows v1 的用户可从 [v1 发布页](https://github.com/Taya-xx/MindustryLauncher/releases/tag/v1)下载最新的 Windows ZIP。关闭启动器后，将 ZIP 解压至原安装文件夹即可更新。

```powershell
dotnet publish windows/MindustryHub.csproj -c Release
```

构建需要 .NET 10 SDK 和 64 位 Windows。默认构建的是开发版，自动更新处于关闭状态。迁移已有的 Windows 安装时，请将 `Data` 文件夹放在启动器可执行文件旁边。

游戏、标志和精灵图来自 [Mindustry](https://github.com/Anuken/Mindustry)。源代码采用 [GPL-3.0](LICENSE) 许可证。
