# Mindustry Launcher

**한국어** · [English](README.en.md) · [简体中文](README.zh-CN.md)

Mindustry를 버전별 프로필로 관리하는 Windows·Android 런처입니다. Windows에서는 데스크톱 빌드를, Android에서는 휴대폰 안에서 게임 APK 빌드를 실행합니다.

GitHub 로그인 후 두 기기에서 같은 **비공개 저장소**를 선택하면 프로필, 사용자 공유 설정, 프로필 이미지, 게임 세이브와 공유 저장을 동기화합니다. 동기화는 앱을 열 때와 설정의 동기화 버튼에서 실행됩니다. Windows 게임 빌드와 Android APK는 각 기기에 남습니다. 한 번에 동기화하는 데이터 한도는 48 MiB입니다.

공개 배포판은 시작할 때 GitHub 릴리즈를 확인하고 새 버전을 내려받습니다. Windows는 런처를 다시 시작해 적용하며 Android는 시스템 설치 화면에서 승인해야 합니다.

Windows와 Android 모두 최초 실행 시 시스템 표시 언어를 사용합니다. 설정에서 한국어, English, 简体中文을 선택할 수 있습니다. 지원하지 않는 시스템 언어에서는 영어로 시작합니다.

## Android

Android 9 이상인 64비트 ARM 또는 x86_64 기기에서 Launcher APK를 설치합니다. 기존 v1 사용자는 갱신된 APK를 받아 기존 앱 위에 설치합니다.

프로필에서 **실행**을 누르면 Launcher가 이 기기에 맞는 빌드 도구 데이터와 선택한 Mindustry 소스를 내려받아 APK를 만듭니다. 준비한 도구는 다음 빌드에 재사용하며 설정의 **캐시 삭제**로 지울 수 있습니다. Android 설치 화면에서 새 게임 APK 설치를 승인합니다. 게임은 Launcher의 프로필에서 열 수 있고 Android의 설치된 앱 목록에도 표시됩니다. 구버전은 호환되는 Android 빌드 구조가 있는 경우에 빌드할 수 있습니다.

GitHub 로그인은 승인 코드를 복사해 브라우저에서 승인한 후 Launcher로 돌아와 동기화 저장소를 선택합니다.

Android Launcher를 소스로 빌드할 때 `android/builder/bundle-runtime.py`에 `--out`, `--cache`, `--llvm`를 지정해 도구를 준비하고 출력 폴더를 `android/build.ps1`의 `-Runtime`에 전달합니다. 빌드에는 Android SDK 35, JDK와 ARM64·x86_64 타깃을 지원하는 LLVM이 필요합니다. 도구 아카이브의 `notices`에 사용한 패키지 버전, 해시와 소스 링크가 들어 있습니다.

## Windows

기존 Windows v1 사용자는 [v1 릴리즈](https://github.com/Taya-xx/MindustryLauncher/releases/tag/v1)에서 최신 Windows ZIP을 받은 뒤, 런처를 닫고 기존 설치 폴더에 압축을 풀어 업데이트합니다.

```powershell
dotnet publish windows/MindustryHub.csproj -c Release
```

.NET 10 SDK와 Windows x64가 필요합니다. 기본 빌드는 자동 업데이트가 꺼져 있는 개발판입니다. 기존 Windows 설치를 옮길 때 실행 파일과 같은 위치에 `Data` 폴더를 둡니다.

게임 원본과 로고·스프라이트는 [Mindustry](https://github.com/Anuken/Mindustry)에서 가져왔습니다. 소스 코드는 [GPL-3.0](LICENSE)으로 제공됩니다.
