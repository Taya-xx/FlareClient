# Mindustry Launcher

[한국어](README.md) · [English](README.en.md) · **简体中文**

Mindustry Launcher 是一款适用于 Windows 和 Android 的启动器，可为不同版本的 Mindustry 管理独立的启动配置。Windows 版在电脑上构建桌面版游戏，Android 版直接在手机上构建游戏 APK。

## 配置方法

注册 GitHub 账号后，新建一个仓库，为其命名，并将可见性设为私有。在两台设备上选择同一个**私有仓库**，即可同步数据。

启动器会在打开时检查 GitHub 上的发布版本，并在有新版时下载更新。

登录 GitHub 时，先复制验证码，在浏览器中完成授权，再返回启动器选择用于同步的仓库。

在启动配置页面点击「新建启动配置」，选择用户和版本，然后确认创建。

在启动配置中点击**启动**后，启动器会下载适合当前设备的构建工具和所选版本的 Mindustry 源代码，并构建 JAR 或 APK。游戏可以从对应的启动配置打开。在 Android 上，游戏也会显示在系统的已安装应用列表中。旧版游戏需要具备兼容的 Android 构建配置才能构建。

## Android

在运行 Android 9 或更高版本的 64 位 ARM 或 x86_64 设备上安装启动器 APK。

## Windows

需要 .NET 10 SDK 和 64 位 Windows。

## 项目信息

游戏原作、标志和精灵图来自 [Mindustry](https://github.com/Anuken/Mindustry)。源代码采用 [GPL-3.0](LICENSE) 许可证。
