# Flare Client

**한국어** · [English](README.en.md) · [简体中文](README.zh-CN.md)

[Flare Client 공식 다운로드 페이지](https://taya-xx.github.io/FlareClientWeb/)

Mindustry를 버전별 프로필로 관리하는 Windows·Android 런처입니다. Windows에서는 데스크톱 빌드를, Android에서는 휴대폰 안에서 게임 APK 빌드를 실행합니다.

## 첫 실행 준비

GitHub 계정 생성 후 새 Repository를 생성해서 이름을 지정한 후 Private로 설정합니다. 두 기기에서 같은 **비공개 저장소**를 선택하면 동기화 됩니다.

런처를 시작할 때 GitHub 릴리즈를 확인하고 새 버전을 내려받습니다.

GitHub 로그인은 승인 코드를 복사해 브라우저에서 승인한 후 Launcher로 돌아와 동기화 저장소를 선택합니다.

프로필에서 생성을 눌러 프로필을 생성한 후, 사용자를 선택하고, 버전을 선택하고 생성합니다.

프로필에서 **실행**을 누르면 Launcher가 이 기기에 맞는 빌드 도구 데이터와 선택한 Mindustry 소스를 내려받아 JAR이나 APK를 빌드합니다. 게임은 Launcher의 프로필에서 열 수 있고 Android의 설치된 앱 목록에도 표시됩니다. 구버전은 호환되는 Android 빌드 구조가 있는 경우에 빌드할 수 있습니다.

## 안드로이드

Android 9 이상인 64비트 ARM 또는 x86_64 기기에서 Launcher APK를 설치합니다.

## 윈도우

Windows x64에서 실행합니다. 소스에서 런처를 빌드할 때는 .NET 10 SDK가 필요합니다.

Steam에서 Mindustry를 보유하고 있다면 **설정 → Steam 연결**에서 연결한 뒤 **플레어 빌드** 프로필을 실행하세요. v160.8을 Steam 지원으로 빌드하며, Steam이 꺼져 있으면 런처가 Steam을 열고 로그인을 기다립니다. 바닐라 프로필은 일반 빌드를 사용합니다.

### DLSS 프레임 생성 설치

1. [NVIDIA Streamline v2.14.16](https://github.com/NVIDIA-RTX/Streamline/releases/tag/v2.14.16)에서 `streamline-sdk-v2.14.16.zip`을 받아 압축을 풉니다.
2. `Mindustry Launcher.exe` 옆에 `dlss` 폴더를 만들고, SDK의 `bin/x64`에서 다음 파일을 복사합니다. `sl.interposer.dll`, `sl.common.dll`, `sl.reflex.dll`, `sl.pcl.dll`, `sl.dlss_g.dll`, `nvngx_dlssg.dll`
3. 플레어 빌드로 게임을 열고 **플레어 모드 → 개선된 그래픽**을 켭니다. 시스템이 프레임 생성을 지원하면 카드의 **설정**에 **NVIDIA DLSS 프레임 생성 (실험적)**이 표시됩니다. Windows에서 하드웨어 가속 GPU 일정 예약이 활성화되어 있어야 합니다.

## 정보

게임 원본과 로고·스프라이트는 [Mindustry](https://github.com/Anuken/Mindustry)에서 가져왔습니다. 소스 코드는 [GPL-3.0](LICENSE)으로 제공됩니다.

[Flare Client 저작권 고지](NOTICE.md)
