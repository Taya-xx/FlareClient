# Mindustry Launcher

Mindustry를 버전별 프로필로 관리하는 Windows·Android 런처입니다. Windows에서는 데스크톱 빌드를, Android에서는 휴대폰 안에서 게임 APK 빌드를 실행합니다.

GitHub 로그인 후 두 기기에서 같은 **비공개 저장소**를 선택하면 프로필, 사용자 공유 설정, 프로필 이미지, 게임 세이브와 공유 저장을 동기화합니다. 동기화는 앱을 열 때와 설정의 동기화 버튼에서 실행됩니다. Windows 게임 빌드와 Android APK는 각 기기에 남습니다. 한 번에 동기화하는 데이터 한도는 48 MiB입니다.

공개 배포판은 시작할 때 GitHub 릴리즈를 확인하고 새 버전을 내려받습니다. Windows는 런처를 다시 시작해 적용하며 Android는 시스템 설치 화면에서 승인해야 합니다.

## Android

Android 9 이상에서 Launcher APK를 설치합니다. 휴대폰에서 게임 소스를 빌드하려면 [Termux](https://github.com/termux/termux-app/releases)를 설치하고 Termux에서 다음 준비를 한 번 실행합니다.

```sh
pkg update && pkg upgrade
pkg install python openjdk-17 aapt aapt2 git curl unzip
mkdir -p "$HOME/.mindustry-launcher" "$HOME/.termux"
base=https://raw.githubusercontent.com/Taya-xx/MindustryLauncher/v1/android/builder
curl --fail --location "$base/on-device-build.py" -o "$HOME/.mindustry-launcher/on-device-build.py"
curl --fail --location "$base/LauncherSaveProvider.java" -o "$HOME/.mindustry-launcher/LauncherSaveProvider.java"
printf '\nallow-external-apps = true\n' >> "$HOME/.termux/termux.properties"
```

Launcher에서 프로필을 열고 **실행 → 빌드**를 선택합니다. Termux 명령 실행 권한과 APK 설치 화면은 Android에서 승인합니다. 설치된 게임은 해당 프로필에서 실행하며 Android의 설치된 앱 목록에도 표시됩니다. v160.8은 Android 에뮬레이터에서 빌드를 검증했습니다. 구버전은 호환되는 Android 빌드 구조가 있는 경우에 빌드할 수 있습니다.

## Windows

```powershell
dotnet publish windows/MindustryHub.csproj -c Release
```

.NET 10 SDK와 Windows x64가 필요합니다. 기본 빌드는 자동 업데이트가 꺼져 있는 개발판입니다. 기존 Windows 설치를 옮길 때 실행 파일과 같은 위치에 `Data` 폴더를 둡니다.

게임 원본과 로고·스프라이트는 [Mindustry](https://github.com/Anuken/Mindustry)에서 가져왔습니다. 소스 코드는 [GPL-3.0](LICENSE)으로 제공됩니다.
