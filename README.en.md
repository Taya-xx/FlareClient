# Mindustry Launcher

[한국어](README.md) · **English** · [简体中文](README.zh-CN.md)

Mindustry Launcher manages profiles for different versions of Mindustry on Windows and Android. It builds the desktop game on Windows and the game APK directly on your Android phone.

## How to set up

Create a GitHub account, then create a new repository, give it a name, and set its visibility to Private. To sync your data, select the same **private repository** on both devices.

The launcher checks GitHub Releases on startup and downloads a newer version when one is available.

To sign in to GitHub, copy the verification code and authorize the launcher in your browser. Return to the launcher and select the repository you want to sync with.

In Profiles, select New profile, choose a user and a version, then create the profile.

Select **Play** on a profile to download the build tools for your device and the source code for the selected Mindustry version. The launcher builds a JAR or APK from that source. You can open the game from its launcher profile. On Android, it also appears in the system’s installed apps list. Older versions can be built on Android if they have a compatible build configuration.

## Android

Install the launcher APK on a 64-bit ARM or x86_64 device running Android 9 or later.

## Windows

Requires the .NET 10 SDK and Windows x64.

## Info

The original game, logo, and sprites come from [Mindustry](https://github.com/Anuken/Mindustry). The source code is available under the [GPL-3.0](LICENSE).
