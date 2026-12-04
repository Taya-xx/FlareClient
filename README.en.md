# Mindustry Launcher

[한국어](README.md) · **English** · [简体中文](README.zh-CN.md)

Mindustry Launcher manages version-specific profiles on Windows and Android. It builds the desktop game on Windows and builds game APKs on the Android device.

Sign in to GitHub and choose the same **private repository** on both devices to sync profiles, user sharing settings, profile images, game saves, and shared saves. Sync runs at startup and from Settings. The Windows game builds and Android APKs stay on their respective devices. The sync limit is 48 MiB.

Public builds check GitHub for a newer release at startup. Windows applies the update after restarting the launcher. Android asks for approval in the system installer.

Windows and Android use the system display language on first launch. You can select 한국어, English, or 简体中文 in Settings. The launcher starts in English if the system language is unsupported.

## Android

Install the Launcher APK on a 64-bit ARM or x86_64 device running Android 9 or later. If you already use v1, install the refreshed launcher APK over your existing copy.

Select **Play** on a profile to download the build tools for your device and build the selected Mindustry version from source. The launcher reuses the tools for later builds. You can remove them with **Clear cache** in Settings. Approve the game APK installation when Android prompts you. You can open the game from its launcher profile, and Android lists it under installed apps. Older versions require a compatible Android build configuration.

To sign in to GitHub, copy the verification code, authorize in your browser, then return to the launcher to choose a sync repository.

To build the Android launcher from source, run `android/builder/bundle-runtime.py` with `--out`, `--cache`, and `--llvm` to prepare the tools. Pass the output folder to `android/build.ps1` using `-Runtime`. Building requires Android SDK 35, a JDK, and LLVM with ARM64 and x86_64 target support. The tool archives include package versions, checksums, and source links in `notices`.

## Windows

To update an existing Windows v1 installation, download the latest Windows ZIP from the [v1 release](https://github.com/Taya-xx/MindustryLauncher/releases/tag/v1), close the launcher, and extract it into your existing installation folder.

```powershell
dotnet publish windows/MindustryHub.csproj -c Release
```

Building requires the .NET 10 SDK and Windows x64. The default build is a developer build with automatic updates disabled. When moving an existing Windows installation, keep the `Data` folder next to the launcher executable.

The game, logo, and sprites come from [Mindustry](https://github.com/Anuken/Mindustry). The source code is available under the [GPL-3.0](LICENSE).
