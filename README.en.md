# Flare Client

[한국어](README.md) · **English** · [简体中文](README.zh-CN.md)

Flare Client manages profiles for different versions of Mindustry on Windows and Android. It builds the desktop game on Windows and the game APK directly on your Android phone.

## How to set up

Create a GitHub account, then create a new repository, give it a name, and set its visibility to Private. To sync your data, select the same **private repository** on both devices.

The launcher checks GitHub Releases on startup and downloads a newer version when one is available.

To sign in to GitHub, copy the verification code and authorize the launcher in your browser. Return to the launcher and select the repository you want to sync with.

In Profiles, select New profile, choose a user and a version, then create the profile.

Select **Play** on a profile to download the build tools for your device and the source code for the selected Mindustry version. The launcher builds a JAR or APK from that source. You can open the game from its launcher profile. On Android, it also appears in the system’s installed apps list. Older versions can be built on Android if they have a compatible build configuration.

## Android

Install the launcher APK on a 64-bit ARM or x86_64 device running Android 9 or later.

## Windows

Runs on Windows x64. Building the launcher from source requires the .NET 10 SDK.

If you own Mindustry on Steam, connect under **Settings → Steam connection**, then play a **Flare Build** profile. The launcher builds v160.8 with Steam support. If Steam is closed, the launcher opens it and waits for you to sign in. Vanilla profiles use the standard build.

### Set up DLSS Frame Generation

1. Download and extract `streamline-sdk-v2.14.16.zip` from [NVIDIA Streamline v2.14.16](https://github.com/NVIDIA-RTX/Streamline/releases/tag/v2.14.16).
2. Create a `dlss` folder beside `Mindustry Launcher.exe` and copy these files from the SDK's `bin/x64` folder. `sl.interposer.dll`, `sl.common.dll`, `sl.reflex.dll`, `sl.pcl.dll`, `sl.dlss_g.dll`, `nvngx_dlssg.dll`
3. Launch a Flare Build profile and turn on **Flare Mods → Improved Graphics**. If the system supports Frame Generation, **NVIDIA DLSS Frame Generation (Experimental)** appears in the card's **Settings**. Windows requires hardware-accelerated GPU scheduling to be enabled.

## Info

The original game, logo, and sprites come from [Mindustry](https://github.com/Anuken/Mindustry). The source code is available under the [GPL-3.0](LICENSE).

[Flare Client Copyright Notice](NOTICE.md)
