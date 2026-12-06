using System.Globalization;
using System.IO;

namespace Hub;

internal sealed record LauncherLanguage(string Code, string DisplayName);

internal static class HubText
{
    private static readonly LauncherLanguage Korean = new("ko", "한국어");
    private static readonly LauncherLanguage English = new("en", "English");
    private static readonly LauncherLanguage Chinese = new("zh-CN", "简体中文");
    internal static IReadOnlyList<LauncherLanguage> Languages { get; } = [Korean, English, Chinese];
    internal static LauncherLanguage Current { get; private set; } = Korean;

    private static string PreferencePath(HubPaths paths) => Path.Combine(paths.Data, "language.json");

    internal static void Initialize(HubPaths paths, bool saveDefault = true)
    {
        Current = SystemLanguage(CultureInfo.CurrentUICulture);
        try
        {
            string? code = AtomicJson.Read<string>(PreferencePath(paths));
            if (Languages.FirstOrDefault(language => language.Code == code) is { } saved)
                Current = saved;
            else if (saveDefault)
                Save(paths, Current);
        }
        catch (IOException) { }
        catch (UnauthorizedAccessException) { }
    }

    internal static void Save(HubPaths paths, LauncherLanguage language)
    {
        AtomicJson.Write(PreferencePath(paths), language.Code);
        Current = language;
    }

    internal static LauncherLanguage SystemLanguage(CultureInfo culture)
    {
        for (; culture.Name.Length > 0; culture = culture.Parent)
        {
            switch (culture.Name)
            {
                case "ko": return Korean;
                case "zh":
                case "zh-Hans": return Chinese;
                case "zh-Hant": return English;
            }
        }
        return English;
    }

    internal static string FamilyName(string family) => family == "Classic" ? Tr("Classic") : family;

    internal static string Tr(string key)
    {
        var message = Messages[key];
        return (Current.Code switch { "ko" => message.Korean, "zh-CN" => message.Chinese, _ => message.English }) ?? message.Korean;
    }

    internal static string Tr(string key, params object[] arguments) =>
        string.Format(CultureInfo.GetCultureInfo(Current.Code), Tr(key), arguments);

    private static readonly Dictionary<string, (string Korean, string? English, string? Chinese)> Messages = new()
    {
        ["Home"] = ("메인", "Home", "首页"),
        ["Profiles"] = ("프로필", "Profiles", "启动配置"),
        ["Users"] = ("사용자", "Users", "用户"),
        ["Settings"] = ("설정", "Settings", "设置"),
        ["Minimize"] = ("최소화", "Minimize", "最小化"),
        ["Maximize"] = ("최대화", "Maximize", "最大化"),
        ["Close"] = ("닫기", "Close", "关闭"),
        ["ContinueGame"] = ("계속하기", "Continue", "继续游戏"),
        ["NoLastProfile"] = ("실행한 프로필이 없습니다", "No recently played profile", "尚未启动过任何配置"),
        ["Play"] = ("실행", "Play", "启动"),
        ["ProfileSettings"] = ("프로필 설정", "Profile settings", "启动配置设置"),
        ["NewProfile"] = ("프로필 생성", "New profile", "新建启动配置"),
        ["PickProfileImage"] = ("프로필 이미지 선택", "Choose profile image", "选择配置图片"),
        ["DefaultImage"] = ("기본 이미지", "Default image", "默认图片"),
        ["ImageReadFailed"] = ("이 이미지 파일을 읽을 수 없습니다.", "This image could not be read.", "无法读取此图片。"),
        ["Name"] = ("이름", "Name", "名称"),
        ["Description"] = ("설명", "Description", "说明"),
        ["NameRequired"] = ("이름 *", "Name *", "名称 *"),
        ["UserOptional"] = ("사용자 (선택)", "User (optional)", "用户（可选）"),
        ["DescriptionOptional"] = ("설명 (선택)", "Description (optional)", "说明（可选）"),
        ["GameEdition"] = ("게임 유형", "Game edition", "游戏版本类型"),
        ["VanillaEdition"] = ("바닐라", "Vanilla", "原版"),
        ["LauncherEdition"] = ("런처수정", "Launcher-modified", "启动器修改版"),
        ["LauncherMods"] = ("런처 모드", "Launcher Mods", "启动器模组"),
        ["PerformanceDetail"] = ("런처수정에는 인게임 메뉴 변경과 최적화가 포함됩니다.", "The launcher-modified edition adds a custom in-game menu and performance improvements.", "启动器修改版包含自定义游戏主菜单和性能优化。"),
        ["PerformanceUnavailable"] = ("런처수정은 현재 v160.8에서 사용할 수 있습니다.", "The launcher-modified edition is currently available for v160.8.", "目前只有 v160.8 支持启动器修改版。"),
        ["PerformanceSourceMismatch"] = ("최적화를 적용할 소스가 예상과 다릅니다. {0}", "The source for this optimization does not match the expected version. {0}", "无法应用性能优化，源代码与预期版本不一致。{0}"),
        ["VersionRequired"] = ("버전 *", "Version *", "版本 *"),
        ["ChooseRelease"] = ("릴리스 선택", "Choose a release", "选择发布版本"),
        ["VersionList"] = ("버전 목록", "Version list", "版本列表"),
        ["NoSelection"] = ("선택 없음", "None", "未选择"),
        ["InternetRequired"] = ("생성할 때 인터넷 연결이 필요합니다.", "Creating a profile requires an internet connection.", "新建启动配置需要联网。"),
        ["Retry"] = ("다시 조회", "Retry", "重试"),
        ["Cancel"] = ("취소", "Cancel", "取消"),
        ["Create"] = ("생성", "Create", "创建"),
        ["Save"] = ("저장", "Save", "保存"),
        ["FetchingReleases"] = ("GitHub에서 최신 버전 목록을 가져오는 중…", "Fetching the latest release list from GitHub…", "正在从 GitHub 获取最新版本列表…"),
        ["ReleaseFetchFailed"] = ("버전 목록을 가져오지 못했습니다. 인터넷 연결을 확인해 주세요.", "Could not load the release list. Check your internet connection.", "无法获取版本列表，请检查网络连接。"),
        ["EnterProfileName"] = ("프로필 이름을 입력해 주세요.", "Enter a profile name.", "请输入启动配置名称。"),
        ["SelectVersion"] = ("버전을 선택해 주세요.", "Choose a version.", "请选择一个版本。"),
        ["ProfileInUse"] = ("게임 종료와 공유 저장이 끝난 뒤 버전이나 사용자를 변경해 주세요.", "Wait for the game to close and shared saves to finish before changing the version or user.", "请退出游戏并等待共享存档处理完成，再更改版本或用户。"),
        ["ProfileChangedDuringEdit"] = ("편집 중에 프로필이 변경되었습니다. 프로필 설정을 다시 열어 주세요.", "This profile changed while you were editing. Reopen its settings.", "此启动配置在编辑期间发生了更改。请重新打开设置。"),
        ["CloseGameToRebuild"] = ("실행 중인 게임을 종료한 뒤 다시 빌드해 주세요.", "Close the running game before rebuilding.", "请退出正在运行的游戏后再重新构建。"),
        ["BuildLog"] = ("빌드 로그", "Build log", "构建日志"),
        ["DeleteProfile"] = ("프로필 삭제", "Delete profile", "删除启动配置"),
        ["SaveFolder"] = ("저장 폴더", "Save folder", "存档文件夹"),
        ["GitHubAccount"] = ("GitHub 계정", "GitHub account", "GitHub 账户"),
        ["Logout"] = ("로그아웃", "Sign out", "退出登录"),
        ["GitHubSync"] = ("GitHub 동기화", "GitHub sync", "GitHub 同步"),
        ["SyncContents"] = ("프로필, 사용자, 세이브와 공유 저장", "Profiles, users, game saves and shared data", "启动配置、用户、游戏存档和共享数据"),
        ["Sync"] = ("동기화", "Sync now", "立即同步"),
        ["ConnectSyncRepo"] = ("동기화 저장소 연결", "Connect a repository for sync", "连接同步仓库"),
        ["GitHubLogin"] = ("GitHub 로그인", "Sign in to GitHub", "登录 GitHub"),
        ["BackgroundAnimation"] = ("메인 배경 애니메이션", "Home background animation", "首页背景动画"),
        ["BackgroundDetail"] = ("검은 모래 지형 위에서 플레어가 움직입니다.", "Flare units fly over dark sand.", "星辉单位在黑沙上空飞行。"),
        ["On"] = ("켜짐", "On", "开启"),
        ["Off"] = ("꺼짐", "Off", "关闭"),
        ["Refresh"] = ("새로 고침", "Refresh", "刷新"),
        ["GitHubReleases"] = ("GitHub 릴리스", "GitHub releases", "GitHub 发布版本"),
        ["DataFolder"] = ("데이터 폴더", "Data folder", "数据文件夹"),
        ["DataFolderDetail"] = ("프로필의 게임 파일과 저장 데이터가 들어 있습니다.", "Contains the game files and saved data for your profiles.", "存放各启动配置的游戏文件和存档。"),
        ["Open"] = ("열기", "Open", "打开"),
        ["ClearCache"] = ("캐시 삭제", "Clear cache", "清除缓存"),
        ["MeasuringCache"] = ("삭제할 수 있는 용량을 확인하는 중…", "Calculating reclaimable space…", "正在计算可释放的空间…"),
        ["Delete"] = ("삭제", "Delete", "删除"),
        ["ClearingCache"] = ("삭제 중…", "Clearing…", "正在清除…"),
        ["EndProfileBeforeDelete"] = ("이 프로필의 빌드 또는 실행을 종료한 뒤 삭제해 주세요.", "Stop building or running this profile before deleting it.", "请先停止构建或退出此配置启动的游戏，再删除此配置。"),
        ["LinkedUserMissing"] = ("연결된 사용자를 찾을 수 없습니다. 프로필 설정을 확인해 주세요.", "The linked user could not be found. Check the profile settings.", "找不到关联用户，请检查启动配置设置。"),
        ["VersionFamilyMismatch"] = ("프로필과 사용자 대분류 버전이 다릅니다.", "The profile and user belong to different version families.", "启动配置和用户所属的版本系列不同。"),
        ["ShareLog"] = ("공유 저장 로그", "Shared save log", "共享存档日志"),
        ["GameWindowTimeout"] = ("게임 창이 50초 안에 열리지 않았습니다.", "The game window did not open within 50 seconds.", "游戏窗口在 50 秒内未打开。"),
        ["DismissNotice"] = ("알림 닫기", "Dismiss notification", "关闭通知"),
        ["NewUser"] = ("사용자 생성", "New user", "新建用户"),
        ["CopyUser"] = ("사용자 복사", "Copy user", "复制用户"),
        ["EditUserName"] = ("사용자 이름 편집", "Edit user name", "编辑用户名"),
        ["ShareItems"] = ("공유 항목", "Shared items", "共享项目"),
        ["DeleteUser"] = ("사용자 삭제", "Delete user", "删除用户"),
        ["StopBeforeChangingShares"] = ("같은 사용자의 게임과 공유 저장을 마친 뒤 설정을 변경해 주세요.", "Close this user's games and wait for shared saves to finish before changing what is shared.", "请退出此用户的游戏并等待共享存档处理完成，再更改共享项目。"),
        ["Partial"] = ("일부 켜짐", "Partly on", "部分开启"),
        ["UserSettings"] = ("사용자 설정", "User settings", "用户设置"),
        ["UserName"] = ("사용자 이름", "User name", "用户名"),
        ["UserNameRequired"] = ("사용자 이름 *", "User name *", "用户名 *"),
        ["VersionFamily"] = ("대분류 버전", "Version family", "版本系列"),
        ["EnterUserName"] = ("사용자 이름을 입력해 주세요.", "Enter a user name.", "请输入用户名。"),
        ["StopBeforeDeletingUser"] = ("같은 사용자의 게임과 공유 저장을 마친 뒤 삭제해 주세요.", "Close this user's games and wait for shared saves to finish before deleting the user.", "请退出此用户的游戏并等待共享存档处理完成，再删除用户。"),
        ["ChooseUser"] = ("사용자 선택", "Choose a user", "选择用户"),
        ["CompatibleUsers"] = ("선택 가능한 사용자", "Compatible users", "可选用户"),
        ["NoUser"] = ("<선택 없음>", "<None>", "<不选择>"),
        ["OAuthClientId"] = ("GitHub OAuth Client ID", "GitHub OAuth client ID", "GitHub OAuth 客户端 ID"),
        ["OAuthClientHint"] = ("Device Flow를 켠 OAuth App의 Client ID를 입력해 주세요.", "Enter the client ID of a GitHub OAuth app with device flow enabled.", "请输入已启用设备流的 GitHub OAuth 应用的客户端 ID。"),
        ["Continue"] = ("계속", "Continue", "继续"),
        ["AuthorizeGitHub"] = ("GitHub에서 인증", "Authorize on GitHub", "在 GitHub 上授权"),
        ["EnterDeviceCode"] = ("브라우저에서 아래 코드를 입력해 주세요.", "Enter the code below in your browser.", "请在浏览器中输入下方的验证码。"),
        ["OpenGitHub"] = ("GitHub 열기", "Open GitHub", "打开 GitHub"),
        ["CopyCode"] = ("코드 복사", "Copy code", "复制验证码"),
        ["CopyCodeFailed"] = ("복사 실패", "Copy failed", "复制失败"),
        ["NoWritableRepo"] = ("쓰기가 가능한 비공개 GitHub 저장소가 없습니다.", "No private GitHub repositories with write access were found.", "找不到有写入权限的 GitHub 私有仓库。"),
        ["SelectSyncRepo"] = ("동기화 저장소 선택", "Choose a sync repository", "选择同步仓库"),
        ["SyncRepo"] = ("동기화 저장소", "Sync repository", "同步仓库"),
        ["Connect"] = ("연결", "Connect", "连接"),
        ["FinishBeforeSync"] = ("게임이나 공유 저장이 끝난 뒤 동기화해 주세요.", "Close the game and wait for shared saves before syncing.", "请退出游戏并等待共享存档处理完成，再进行同步。"),
        ["RemoteChanged"] = ("다른 기기에서 저장 데이터가 바뀌었습니다. 잠시 후 다시 동기화해 주세요.", "Saved data changed on another device. Try syncing again shortly.", "存档数据已在其他设备上更改，请稍后重试。"),
        ["SyncComplete"] = ("GitHub 데이터 동기화가 끝났습니다.", "GitHub sync complete.", "GitHub 数据同步完成。"),
        ["AlreadyRunning"] = ("이 폴더의 Mindustry Launcher가 이미 실행 중입니다.", "Mindustry Launcher is already running from this folder.", "此文件夹中的 Mindustry Launcher 已在运行。"),
        ["Language"] = ("언어", "Language", "语言"),
        ["Restore"] = ("복원", "Restore", "还原"),
        ["Classic"] = ("클래식", "Classic", "经典版"),
        ["ImageFiles"] = ("이미지 파일", "Image files", "图片文件"),
        ["AllFiles"] = ("모든 파일", "All files", "所有文件"),
        ["NewProfileImageArea"] = ("새 프로필 이미지 영역", "New profile image area", "新建启动配置的图片区"),
        ["PlayNamed"] = ("{0} 실행", "Play {0}", "启动 {0}"),
        ["NamedProfileSettings"] = ("{0} 설정", "Settings for {0}", "{0} 的设置"),
        ["VersionChoice"] = ("{0} 버전", "Version {0}", "{0} 版本"),
        ["ReleaseSelection"] = ("릴리스 선택 · {0}", "Choose a release · {0}", "选择发布版本 · {0}"),
        ["SourceBuildPreparing"] = ("{0} 소스 빌드 준비 중", "Preparing to build {0} from source", "正在准备从源代码构建 {0}"),
        ["ProfileCreated"] = ("{0} 프로필이 생성되었습니다.", "Created profile {0}.", "已新建启动配置 {0}。"),
        ["ProfileSaved"] = ("{0} 프로필을 저장했습니다.", "Saved profile {0}.", "已保存启动配置 {0}。"),
        ["PreparationCancelled"] = ("{0} 준비를 취소했습니다.", "Canceled preparation for {0}.", "已取消准备 {0}。"),
        ["ProfileSaveFailed"] = ("프로필 저장 실패 · {0}", "Could not save profile · {0}", "无法保存启动配置 · {0}"),
        ["ReleaseCount"] = ("릴리스 {0}개", "{0} releases", "共 {0} 个发布版本"),
        ["CacheMeasureFailed"] = ("캐시 용량을 확인할 수 없습니다. {0}", "Could not calculate cache size. {0}", "无法计算缓存大小。{0}"),
        ["CacheCleared"] = ("캐시 {0}를 비웠습니다.", "Cleared {0} of cache.", "已清除 {0} 缓存。"),
        ["CachePartlyCleared"] = ("캐시 {0}를 비웠습니다. 사용 중이거나 접근할 수 없는 캐시가 남아 있습니다.", "Cleared {0} of cache. Some cache files are in use or inaccessible.", "已清除 {0} 缓存。部分缓存仍在使用或无法访问。"),
        ["CacheClearFailed"] = ("캐시를 삭제할 수 없습니다. {0}", "Could not clear the cache. {0}", "无法清除缓存。{0}"),
        ["CacheReclaimable"] = ("{0}를 비울 수 있습니다.", "{0} can be freed.", "可释放 {0} 空间。"),
        ["ConfirmDeleteProfile"] = ("‘{0}’ 프로필과 해당 프로필의 모든 버전 저장을 삭제하시겠습니까?", "Delete the profile “{0}” and its saved data for all versions?", "要删除启动配置“{0}”及其所有版本的存档吗？"),
        ["ProfileDeleteFailed"] = ("프로필 폴더를 삭제할 수 없습니다. {0}", "Could not delete the profile folder. {0}", "无法删除启动配置文件夹。{0}"),
        ["ReleasesLoaded"] = ("GitHub 릴리스 {0}개를 불러왔습니다.", "Loaded {0} releases from GitHub.", "已从 GitHub 获取 {0} 个发布版本。"),
        ["ReleaseRefreshFailed"] = ("릴리스 목록을 새로 고칠 수 없습니다. {0}", "Could not refresh the release list. {0}", "无法刷新发布版本列表。{0}"),
        ["WindowsBuildPreparing"] = ("{0} Windows 빌드 준비 중", "Preparing the Windows build of {0}", "正在准备构建 {0} 的 Windows 版本"),
        ["PrepareSharedSaves"] = ("{0} 공유 저장 준비 중", "Preparing shared saves for {0}", "正在为 {0} 准备共享存档"),
        ["Launching"] = ("{0} 실행 중", "Starting {0}", "正在启动 {0}"),
        ["ProfileStarted"] = ("{0} 실행됨", "Started {0}", "已启动 {0}"),
        ["LaunchCancelled"] = ("{0} 실행 준비를 취소했습니다.", "Canceled launch of {0}.", "已取消启动 {0}。"),
        ["LastPlayedSaveFailed"] = ("마지막 실행 정보를 저장할 수 없습니다. {0}", "Could not save the last played profile. {0}", "无法保存上次启动的配置。{0}"),
        ["GameExitedCode"] = ("게임이 시작 중 종료되었습니다 (종료 코드 {0}).", "The game closed during startup (exit code {0}).", "游戏在启动时退出（退出代码 {0}）。"),
        ["UserCopied"] = ("{0} 사용자를 만들었습니다.", "Created user {0}.", "已创建用户 {0}。"),
        ["UserCopyFailed"] = ("사용자 복사 실패 · {0}", "Could not copy user · {0}", "无法复制用户 · {0}"),
        ["ShareNamed"] = ("{0} 공유", "Share {0}", "共享{0}"),
        ["ShareState"] = ("{0} 공유 · {1}", "Share {0} · {1}", "共享{0} · {1}"),
        ["VersionFamilyChoice"] = ("{0} 대분류", "{0} version family", "{0} 版本系列"),
        ["ConfirmDeleteUser"] = ("‘{0}’ 사용자를 삭제하시겠습니까? 현재 공유 중인 데이터를 연결된 프로필에 각각 복사한 뒤 연결을 해제합니다.", "Delete “{0}”? Currently shared data will be copied to each linked profile before unlinking.", "要删除用户“{0}”吗？当前共享的数据将分别复制到各个关联的启动配置，然后解除关联。"),
        ["UserSelection"] = ("사용자 선택 · {0}", "Choose a user · {0}", "选择用户 · {0}"),
        ["PrivateReposFor"] = ("{0}의 비공개 저장소", "Private repositories for {0}", "{0} 的私有仓库"),
        ["SyncConflicts"] = ("동기화 충돌 {0}개에 이 기기의 변경을 적용했습니다.", "Resolved {0} sync conflict(s) using this device's changes.", "已使用此设备的更改解决 {0} 个同步冲突。"),
        ["SyncFailed"] = ("GitHub 동기화 실패 · {0}", "GitHub sync failed · {0}", "GitHub 同步失败 · {0}"),
        ["DownloadingUpdate"] = ("Mindustry Launcher v{0} 다운로드 중…", "Downloading Mindustry Launcher v{0}…", "正在下载 Mindustry Launcher v{0}…"),
        ["LauncherVersion"] = ("런처 버전", "Launcher version", "启动器版本"),
        ["CheckLauncherUpdate"] = ("업데이트 확인", "Check for updates", "检查更新"),
        ["CheckingLauncherUpdate"] = ("런처 업데이트 확인 중…", "Checking for launcher updates…", "正在检查启动器更新…"),
        ["LauncherUpToDate"] = ("Mindustry Launcher v{0}은 최신 버전입니다.", "Mindustry Launcher v{0} is up to date.", "Mindustry Launcher v{0} 已是最新版本。"),
        ["UpdateReleaseUnreadable"] = ("GitHub에서 런처 업데이트 정보를 확인하지 못했습니다.", "Could not read the launcher update information from GitHub.", "无法从 GitHub 获取启动器更新信息。"),
        ["UpdateFailed"] = ("Launcher 업데이트를 적용할 수 없습니다 · {0}", "Could not apply the launcher update · {0}", "无法应用启动器更新 · {0}"),
        ["ReleaseVersionMismatch"] = ("릴리스와 프로필의 버전이 다릅니다.", "The release and profile versions differ.", "发布版本与启动配置的版本不一致。"),
        ["FetchingSource"] = ("GitHub에서 소스 가져오는 중", "Fetching source code from GitHub", "正在从 GitHub 获取源代码"),
        ["GradleWrapperMissing"] = ("이 태그에 Gradle 빌드 설정이 없습니다.", "This tag has no Gradle build configuration.", "此标签没有 Gradle 构建配置。"),
        ["BuildingArc"] = ("해당 버전의 Arc 소스 빌드 중", "Building this version of Arc from source", "正在从源代码构建此版本所需的 Arc"),
        ["BuildingDesktop"] = ("Mindustry 데스크톱 소스 빌드 중", "Building Mindustry desktop from source", "正在从源代码构建 Mindustry 桌面版"),
        ["RunnableJarMissing"] = ("실행 가능한 데스크톱 JAR를 찾지 못했습니다.", "No runnable desktop JAR was found.", "找不到可运行的桌面版 JAR。"),
        ["DesktopBuildMissing"] = ("데스크톱 빌드 결과물이 없습니다.", "The desktop build produced no output.", "找不到桌面版构建产物。"),
        ["CheckingBuild"] = ("빌드 결과 확인 중", "Checking the build output", "正在检查构建产物"),
        ["BuildComplete"] = ("소스 빌드 완료", "Source build complete", "源代码构建完成"),
        ["PendingSharedSave"] = ("이 프로필에 정리할 공유 저장이 있습니다. 연결된 사용자로 다시 실행해 주세요.", "This profile has a pending shared save. Launch it again with the linked user.", "此启动配置有待处理的共享存档，请用关联用户重新启动。"),
        ["BuildVersionMismatch"] = ("빌드와 프로필의 버전이 다릅니다.", "The build and profile versions differ.", "构建版本与启动配置的版本不一致。"),
        ["JavaMissing"] = ("프로필 실행에 필요한 Java가 없습니다.", "Java required to run this profile is missing.", "缺少运行此启动配置所需的 Java。"),
        ["GameFilesChanged"] = ("프로필의 게임 파일이 변경되었습니다. 프로필 설정에서 다시 빌드해 주세요.", "The profile's game files have changed. Rebuild it in the profile settings.", "此启动配置的游戏文件已更改，请在启动配置设置中重新构建。"),
        ["GameProcessFailed"] = ("Mindustry 실행 프로세스를 만들 수 없습니다.", "Could not start the Mindustry process.", "无法启动 Mindustry 进程。"),
        ["GradleChecksumMissing"] = ("Gradle의 공식 SHA-256을 읽을 수 없습니다.", "Could not read the official Gradle SHA-256 checksum.", "无法读取 Gradle 的官方 SHA-256 校验值。"),
        ["ToolChecksumMismatch"] = ("도구 다운로드의 SHA-256이 일치하지 않습니다.", "The downloaded tool's SHA-256 checksum does not match.", "下载的工具的 SHA-256 校验值不匹配。"),
        ["InvalidToolDownload"] = ("다운로드한 도구가 올바르지 않습니다.", "The downloaded tool is invalid.", "下载的工具文件无效。"),
        ["DownloadInterrupted"] = ("다운로드가 중간에 끊겼습니다.", "The download was interrupted.", "下载已中断。"),
        ["InvalidArchivePath"] = ("압축 파일에 잘못된 경로가 포함되어 있습니다.", "The archive contains an invalid path.", "压缩包中包含无效路径。"),
        ["ArchiveFolderMissing"] = ("압축 파일에서 최상위 폴더를 찾지 못했습니다.", "The archive has no top-level folder.", "压缩包中找不到顶层文件夹。"),
        ["GradleVersionUnknown"] = ("해당 태그의 Gradle 배포 버전을 확인할 수 없습니다.", "Could not determine the Gradle distribution version for this tag.", "无法确定此标签所用的 Gradle 发行版本。"),
        ["ArcCommitUnknown"] = ("당시 Arc 커밋을 확인할 수 없습니다.", "Could not identify the matching Arc commit.", "无法确定对应的 Arc 提交。"),
        ["Campaign"] = ("캠페인", "Campaign", "战役"),
        ["Research"] = ("연구", "Research", "研究"),
        ["ResearchUnlocks"] = ("콘텐츠 해금", "Content unlocks", "内容解锁"),
        ["ResearchResources"] = ("연구에 투입한 자원", "Resources invested in research", "已投入的研究资源"),
        ["GameSettings"] = ("게임 설정", "Game settings", "游戏设置"),
        ["Audio"] = ("오디오", "Audio", "音频"),
        ["Display"] = ("화면과 그래픽", "Display and graphics", "显示与画质"),
        ["Controls"] = ("키 설정과 조작", "Key bindings and controls", "按键绑定与操作"),
        ["OtherGameSettings"] = ("기타 게임 설정", "Other game settings", "其他游戏设置"),
        ["Mods"] = ("모드", "Mods", "模组"),
        ["ModFiles"] = ("설치된 모드 파일", "Installed mods", "已安装的模组"),
        ["ModOptions"] = ("모드 활성화와 설정", "Enabled mods and their settings", "模组启用状态和设置"),
        ["Schematics"] = ("설계도", "Schematics", "蓝图"),
        ["SchematicFiles"] = ("설계도 파일", "Schematic files", "蓝图文件"),
        ["SchematicTags"] = ("설계도 태그", "Schematic tags", "蓝图标签"),
        ["CustomGame"] = ("사용자 지정 게임", "Custom game", "自定义游戏"),
        ["CustomMaps"] = ("사용자 지정 맵", "Custom maps", "自定义地图"),
        ["CustomRules"] = ("게임 규칙과 설정", "Game rules and settings", "游戏规则与设置"),
        ["CustomSaves"] = ("사용자 지정 게임 저장 파일", "Custom game saves", "自定义游戏存档"),
        ["OtherData"] = ("기타 데이터", "Other data", "其他数据"),
        ["FavoriteServers"] = ("즐겨찾는 서버", "Favorite servers", "收藏的服务器"),
        ["Screenshots"] = ("스크린샷", "Screenshots", "截图"),
        ["EditorSettings"] = ("맵 편집기 설정", "Map editor settings", "地图编辑器设置"),
        ["Records"] = ("기록과 통계", "Records and statistics", "记录与统计"),
        ["ReadGameSettingsFailed"] = ("게임 설정 파일을 읽을 수 없습니다.", "Could not read the game settings file.", "无法读取游戏设置文件。"),
        ["InvalidClassicSettings"] = ("Classic 설정 파일 형식이 올바르지 않습니다.", "The Classic settings file has an invalid format.", "经典版设置文件格式无效。"),
        ["InvalidSettingsCount"] = ("설정 항목 수가 올바르지 않습니다.", "The number of settings entries is invalid.", "设置项数量无效。"),
        ["UnknownSettingType"] = ("알 수 없는 설정 값 형식입니다.", "Unknown game setting type.", "无法识别游戏设置的数据类型。"),
        ["InvalidSettingSize"] = ("설정 값 크기가 올바르지 않습니다.", "The game setting has an invalid size.", "游戏设置项的大小无效。"),
        ["InvalidSettingCharacter"] = ("설정 항목의 문자가 올바르지 않습니다.", "A game setting contains an invalid character.", "游戏设置项中包含无效字符。"),
        ["FinishBeforeCopy"] = ("같은 사용자의 게임과 공유 저장을 마친 뒤 복사해 주세요.", "Close this user's games and wait for shared saves before copying.", "请退出此用户的游戏并等待共享存档处理完成，再复制此用户。"),
        ["ShareFolderLink"] = ("연결된 공유 폴더를 복사할 수 없습니다.", "A shared folder that is a filesystem link cannot be copied.", "无法复制通过文件系统链接关联的共享文件夹。"),
        ["FinishBeforeApplying"] = ("사용자의 게임과 공유 저장을 마친 뒤 적용해 주세요.", "Close the user's games and wait for shared saves before applying changes.", "请退出该用户的游戏并等待共享存档处理完成，再应用更改。"),
        ["RecoveryUserMissing"] = ("복구할 사용자를 찾을 수 없습니다.", "Could not find the user for save recovery.", "找不到需要恢复存档的用户。"),
        ["LauncherPathMissing"] = ("Hub 실행 경로를 찾을 수 없습니다.", "Could not find the path to the launcher.", "找不到启动器的程序路径。"),
        ["SharedLaunchFailed"] = ("공유 실행을 준비할 수 없습니다.", "Could not prepare the game for launch with shared saves.", "无法为使用共享存档启动游戏做好准备。"),
        ["GameExitedEarly"] = ("게임이 시작 중 종료되었습니다.", "The game closed during startup.", "游戏在启动时退出。"),
        ["SharedLaunchExitedEarly"] = ("공유 게임 실행을 준비하는 중 종료되었습니다.", "The launch helper exited while preparing shared saves.", "启动助手在准备共享存档时退出。"),
        ["ShareRequestUnreadable"] = ("공유 실행 요청을 읽을 수 없습니다.", "Could not read the shared launch request.", "无法读取使用共享存档启动游戏的请求。"),
        ["ShareSettingsChanged"] = ("프로필의 공유 설정이 변경되었습니다.", "The profile's sharing settings have changed.", "此启动配置的共享设置已更改。"),
        ["NoLinkedUser"] = ("연결된 사용자가 없습니다.", "There is no linked user.", "没有关联用户。"),
        ["SameFamilyRequired"] = ("같은 대분류 버전끼리 공유할 수 있습니다.", "Sharing requires the same version family.", "只有同一版本系列才能共享数据。"),
        ["NoSharedContent"] = ("공유할 항목이나 적용한 콘텐츠가 없습니다.", "There are no selected items or installed content to share.", "没有可共享的项目或已应用的内容。"),
        ["ProfileGameMissing"] = ("프로필의 게임 파일을 찾을 수 없습니다.", "Could not find the profile's game files.", "找不到此启动配置的游戏文件。"),
        ["OtherSharedGameRunning"] = ("같은 사용자의 다른 게임이 실행 중이거나 저장을 정리 중입니다.", "Another game is running or saving for the same user.", "同一用户的另一个游戏正在运行或处理存档。"),
        ["ShareJournalUnreadable"] = ("이전 공유 저장 기록을 읽을 수 없습니다.", "Could not read the previous shared save journal.", "无法读取上次共享存档的处理记录。"),
        ["ClosePreviousSharedGame"] = ("이전 공유 게임을 먼저 종료해 주세요.", "Close the previous game using shared saves first.", "请先退出上一个使用共享存档的游戏。"),
        ["SharedSaveFailed"] = ("공유 저장을 완료하지 못했습니다.", "Could not finish saving shared data.", "未能完成共享存档处理。"),
        ["ReleaseSeedMissing"] = ("기본 릴리스 목록이 없습니다.", "The built-in release list is missing.", "缺少内置发布版本列表。"),
        ["EmptyReleaseResponse"] = ("GitHub 릴리스 응답이 비어 있습니다.", "GitHub returned an empty release response.", "GitHub 的发布版本响应为空。"),
        ["EmptyReleaseList"] = ("GitHub 릴리스 목록이 비어 있습니다.", "The GitHub release list is empty.", "GitHub 发布版本列表为空。"),
        ["InvalidTag"] = ("잘못된 Git 태그입니다.", "Invalid Git tag.", "Git 标签无效。"),
        ["ProfilesUnreadable"] = ("프로필 설정을 읽을 수 없습니다.", "Could not read the profile settings.", "无法读取启动配置设置。"),
        ["ChooseSameFamilyUser"] = ("같은 대분류 버전의 사용자만 선택할 수 있습니다.", "Choose a user from the same version family.", "只能选择同一版本系列的用户。"),
        ["EnterUserNameAndFamily"] = ("사용자 이름과 대분류 버전을 입력해 주세요.", "Enter a user name and choose a version family.", "请输入用户名并选择版本系列。"),
        ["DuplicateUserName"] = ("같은 대분류에 이 이름의 사용자가 이미 있습니다.", "A user with this name already exists in this version family.", "此版本系列中已有同名用户。"),
        ["UserFamilyFixed"] = ("사용자의 대분류 버전은 생성할 때 정합니다.", "The version family is set when the user is created.", "版本系列在创建用户时确定。"),
        ["CopyUserMissing"] = ("복사할 사용자를 찾을 수 없습니다.", "Could not find the user to copy.", "找不到要复制的用户。"),
        ["CopySuffix"] = (" 복사본", " copy", "的副本"),
        ["InvalidSyncPath"] = ("동기화 파일의 경로 형식이 맞지 않습니다.", "The sync file path is invalid.", "同步文件路径无效。"),
        ["InvalidSyncedProfile"] = ("동기화 프로필의 형식이 맞지 않습니다.", "The synced profile is invalid.", "同步的启动配置格式无效。"),
        ["InvalidSyncedUser"] = ("동기화 사용자의 형식이 맞지 않습니다.", "The synced user is invalid.", "同步的用户数据格式无效。"),
        ["InvalidSyncFileName"] = ("동기화 파일 이름을 확인해 주세요.", "Check the sync file name.", "请检查同步文件名。"),
        ["SyncFileTooLarge"] = ("GitHub 동기화 파일이 48MiB를 넘습니다.", "The GitHub sync file exceeds 48 MiB.", "GitHub 同步文件超过 48 MiB。"),
        ["InvalidSyncArchive"] = ("GitHub 동기화 파일의 크기 또는 경로를 확인해 주세요.", "Check the size or path of the GitHub sync file.", "请检查 GitHub 同步文件的大小或路径。"),
        ["SingleSyncFileTooLarge"] = ("동기화 파일 한 개가 48MiB를 넘습니다.", "An individual sync file exceeds 48 MiB.", "有一个同步文件超过 48 MiB。"),
        ["SyncDataTooLarge"] = ("저장 데이터가 GitHub 동기화 한도인 48MiB를 넘습니다.", "The saved data exceeds the GitHub sync limit of 48 MiB.", "存档数据超过 GitHub 同步的 48 MiB 上限。"),
        ["InvalidOAuthClient"] = ("GitHub OAuth Client ID를 확인해 주세요.", "Check the GitHub OAuth client ID.", "请检查 GitHub OAuth 客户端 ID。"),
        ["EnableDeviceFlow"] = ("GitHub OAuth 앱 설정에서 Device Flow를 켜 주세요.", "Enable device flow in the GitHub OAuth app settings.", "请在 GitHub OAuth 应用的设置中启用设备流。"),
        ["OAuthDenied"] = ("GitHub 로그인이 거부되었습니다.", "GitHub authorization was denied.", "GitHub 授权请求已被拒绝。"),
        ["OAuthExpired"] = ("GitHub 인증이 만료되었습니다.", "GitHub authorization expired.", "GitHub 授权已过期。"),
        ["OAuthTimeout"] = ("GitHub 인증 시간이 초과되었습니다.", "GitHub authorization timed out.", "GitHub 授权已超时。"),
        ["UsePrivateRepo"] = ("저장 데이터의 동기화에는 비공개 GitHub 저장소를 연결해 주세요.", "Connect a private GitHub repository to sync saved data.", "请连接一个 GitHub 私有仓库来同步存档数据。"),
        ["InvalidSyncPayload"] = ("GitHub 동기화 파일의 크기 또는 형식이 올바르지 않습니다.", "The GitHub sync file has an invalid size or format.", "GitHub 同步文件的大小或格式无效。"),
        ["CompressedSyncTooLarge"] = ("압축된 GitHub 동기화 파일이 48MiB를 넘습니다.", "The compressed GitHub sync file exceeds 48 MiB.", "压缩后的 GitHub 同步文件超过 48 MiB。"),
        ["GitHubReauthenticate"] = ("GitHub 인증이 만료되었습니다. 설정에서 다시 로그인해 주세요.", "GitHub authorization expired. Sign in again from Settings.", "GitHub 授权已过期，请在设置中重新登录。"),
        ["GitHubForbidden"] = ("GitHub 저장소에 대한 접근 권한 또는 API 한도를 확인해 주세요.", "Check your GitHub repository access and API rate limit.", "请检查 GitHub 仓库访问权限或 API 限额。"),
        ["SeparateSyncRepo"] = ("별도의 동기화 저장소를 선택해 주세요.", "Choose a separate repository for synced data.", "请选择单独的仓库来存放同步数据。"),
        ["UpdateScriptMissing"] = ("업데이트 설치 스크립트가 없습니다.", "The update installation script is missing.", "缺少更新安装脚本。"),
        ["UpdateSizeMismatch"] = ("GitHub의 업데이트 파일 크기가 일치하지 않습니다.", "The update file size does not match the GitHub release.", "更新文件大小与 GitHub 发布版本不符。"),
        ["UpdateHashMismatch"] = ("GitHub의 업데이트 파일 해시가 일치하지 않습니다.", "The update file checksum does not match the GitHub release.", "更新文件的校验值与 GitHub 发布版本不符。"),
        ["InvalidUpdatePackage"] = ("Windows 업데이트 묶음의 파일 구성이 올바르지 않습니다.", "The Windows update package contains invalid files.", "Windows 更新包中的文件不符合要求。"),
        ["UpdateExecutableMissing"] = ("Windows 업데이트 묶음에 실행 파일이 없습니다.", "The Windows update package has no executable.", "Windows 更新包中缺少可执行文件。"),
        ["UpdateInstallerFailed"] = ("Windows 업데이트 설치를 시작할 수 없습니다.", "Could not start the Windows update installer.", "无法启动 Windows 更新安装程序。"),
        ["PreparingBuildTools"] = ("빌드 도구 준비 중 · Java {0}", "Preparing build tools · Java {0}", "正在准备构建工具 · Java {0}"),
        ["GradleBuildFailed"] = ("Gradle 빌드 실패 (종료 코드 {0}). 빌드 로그를 열어 확인할 수 있습니다.", "Gradle build failed (exit code {0}). See the build log for details.", "Gradle 构建失败（退出代码 {0}）。详情请查看构建日志。"),
        ["GameClosedImmediately"] = ("Mindustry가 바로 종료되었습니다 (종료 코드 {0}).", "Mindustry closed immediately (exit code {0}).", "Mindustry 启动后立即退出（退出代码 {0}）。"),
        ["JdkUnavailable"] = ("Azul에서 Windows x64 JDK {0}를 찾지 못했습니다.", "Could not find Azul JDK {0} for Windows x64.", "在 Azul 上找不到适用于 Windows x64 的 JDK {0}。"),
        ["ArcBuildFailed"] = ("Arc 소스 빌드 실패 (종료 코드 {0}).", "Arc source build failed (exit code {0}).", "Arc 源代码构建失败（退出代码 {0}）。"),
        ["ImageResourceMissing"] = ("화면 이미지 리소스를 찾을 수 없습니다. ({0})", "Could not find the image resource ({0}).", "找不到图片资源（{0}）。"),
        ["SaveHasLink"] = ("연결 파일 또는 폴더가 포함된 저장에서는 공유를 준비할 수 없습니다. ({0})", "Could not prepare a save for sharing because it contains a filesystem link ({0}).", "存档中包含文件系统链接，无法准备共享存档（{0}）。"),
        ["GameCrashed"] = ("게임이 비정상 종료되었습니다 (종료 코드 {0}).", "The game closed unexpectedly (exit code {0}).", "游戏异常退出（退出代码 {0}）。"),
        ["NumberedCopy"] = (" 복사본 {0}", " copy {0}", "的副本 {0}"),
        ["GitHubRequestFailed"] = ("GitHub 요청 실패 ({0})", "GitHub request failed ({0})", "GitHub 请求失败（{0}）"),
        ["LanguageDetail"] = ("런처 화면에 표시할 언어를 선택합니다.", "Choose the language for the launcher interface.", "选择启动器的界面语言。"),
        ["SyncLoading"] = ("GitHub 데이터를 동기화하는 중…", "Syncing data with GitHub…", "正在与 GitHub 同步数据…"),
        ["BuildStep"] = ("{0} 소스 빌드 · {1}", "Building {0} from source · {1}", "正在从源代码构建 {0} · {1}"),
        ["LanguageSaveFailed"] = ("언어 설정을 저장할 수 없습니다. {0}", "Could not save the language setting. {0}", "无法保存语言设置。{0}"),
        ["Selected"] = ("선택됨", "Selected", "已选择"),
        ["Expand"] = ("{0} 펼치기", "Expand {0}", "展开{0}"),
        ["Collapse"] = ("{0} 접기", "Collapse {0}", "收起{0}"),
    };
}
