# Flare Client

[한국어](README.md) · [English](README.en.md) · **简体中文**

Flare Client 是一款适用于 Windows 和 Android 的启动器，可为不同版本的 Mindustry 管理独立的启动配置。Windows 版在电脑上构建桌面版游戏，Android 版直接在手机上构建游戏 APK。

## 配置方法

注册 GitHub 账号后，新建一个仓库，为其命名，并将可见性设为私有。在两台设备上选择同一个**私有仓库**，即可同步数据。

启动器会在打开时检查 GitHub 上的发布版本，并在有新版时下载更新。

登录 GitHub 时，先复制验证码，在浏览器中完成授权，再返回启动器选择用于同步的仓库。

在启动配置页面点击「新建启动配置」，选择用户和版本，然后确认创建。

在启动配置中点击**启动**后，启动器会下载适合当前设备的构建工具和所选版本的 Mindustry 源代码，并构建 JAR 或 APK。游戏可以从对应的启动配置打开。在 Android 上，游戏也会显示在系统的已安装应用列表中。旧版游戏需要具备兼容的 Android 构建配置才能构建。

## Android

在运行 Android 9 或更高版本的 64 位 ARM 或 x86_64 设备上安装启动器 APK。

## Windows

支持 64 位 Windows。从源代码构建启动器需要 .NET 10 SDK。

如果你的 Steam 账号拥有 Mindustry，请在**设置 → Steam 关联**中完成关联，再启动 **Flare 构建版**的启动配置。启动器会构建支持 Steam 的 v160.8 版本。如果 Steam 尚未运行，启动器会打开 Steam 并等待你登录。原版启动配置使用常规构建。

### 配置 DLSS 帧生成

1. 从 [NVIDIA Streamline v2.14.16](https://github.com/NVIDIA-RTX/Streamline/releases/tag/v2.14.16) 下载并解压 `streamline-sdk-v2.14.16.zip`。
2. 在 `Mindustry Launcher.exe` 同级目录下创建 `dlss` 文件夹，并从 SDK 的 `bin/x64` 目录复制以下文件。`sl.interposer.dll`, `sl.common.dll`, `sl.reflex.dll`, `sl.pcl.dll`, `sl.dlss_g.dll`, `nvngx_dlssg.dll`
3. 启动 Flare 构建版，在 **Flare 模组 → 图形增强**中开启该模组。如果系统支持帧生成，卡片的**设置**中会显示 **NVIDIA DLSS 帧生成（实验性）**。Windows 须开启硬件加速 GPU 计划。

## 项目信息

游戏原作、标志和精灵图来自 [Mindustry](https://github.com/Anuken/Mindustry)。源代码采用 [GPL-3.0](LICENSE) 许可证。

[Flare Client 版权声明（英文）](NOTICE.md)
