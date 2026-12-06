param(
    [Parameter(Mandatory = $true)][string]$Sdk,
    [Parameter(Mandatory = $true)][string]$Java,
    [Parameter(Mandatory = $true)][string]$KeyStore,
    [string]$KeyAlias = 'mindustry-launcher',
    [ValidateRange(0, 2100000000)][int]$ReleaseVersion = 0,
    [ValidateRange(0, 2100000000)][int]$VersionCode = 0,
    [ValidateRange(1, 2100000000)][int]$ToolchainRevision = 2,
    [Parameter(Mandatory = $true)][string]$Runtime,
    [string]$MenuAssets = (Join-Path $PSScriptRoot '../windows/Assets'),
    [switch]$Debuggable,
    [switch]$EmbedRuntime,
    [string]$Output
)

$ErrorActionPreference = 'Stop'
$env:JAVA_HOME = (Resolve-Path -LiteralPath $Java).Path
$sdkRoot = (Resolve-Path -LiteralPath $Sdk).Path
$runtimeRoot = (Resolve-Path -LiteralPath $Runtime).Path
$android = Join-Path $sdkRoot 'platforms/android-35/android.jar'
$tools = Join-Path $sdkRoot 'build-tools/35.0.1'
$stage = Join-Path ([System.IO.Path]::GetTempPath()) ('mindustry-launcher-apk-' + [guid]::NewGuid().ToString('N'))
$res = (New-Item -ItemType Directory -Path (Join-Path $stage 'res')).FullName
$gen = (New-Item -ItemType Directory -Path (Join-Path $stage 'generated')).FullName
$classes = (New-Item -ItemType Directory -Path (Join-Path $stage 'classes')).FullName
$dex = (New-Item -ItemType Directory -Path (Join-Path $stage 'dex')).FullName
$unsigned = Join-Path $stage 'unsigned.apk'
$aligned = Join-Path $stage 'aligned.apk'
$assets = (New-Item -ItemType Directory -Path (Join-Path $stage 'assets')).FullName
if (Test-Path -LiteralPath "$PSScriptRoot/assets") { Copy-Item -Path "$PSScriptRoot/assets/*" -Destination $assets -Recurse }
$toolAssets = (New-Item -ItemType Directory -Path (Join-Path $assets 'toolchain')).FullName
$tag = 'v' + [Math]::Max(1, $ReleaseVersion)
if (!$Output) {
    $artifactVersion = if ($ReleaseVersion -gt 0) { $tag } else { 'dev' }
    $Output = Join-Path $PSScriptRoot "build/Mindustry-Launcher-$artifactVersion.apk"
}
$catalog = @{ revision = $ToolchainRevision }
Get-ChildItem -LiteralPath "$runtimeRoot/assets/toolchain" -Filter '*.zip' -File | ForEach-Object {
    $abi = $_.BaseName
    $catalog[$abi] = @{
        name = "Mindustry-Launcher-$tag-Tools-$abi-r$ToolchainRevision.zip"
        tag = $tag
        size = $_.Length
        sha256 = (Get-FileHash -LiteralPath $_.FullName).Hash.ToLowerInvariant()
    }
    if ($EmbedRuntime) { Copy-Item -LiteralPath $_.FullName -Destination $toolAssets }
}
$catalog | ConvertTo-Json -Depth 4 -Compress | Set-Content -LiteralPath "$toolAssets/catalog.json" -Encoding utf8NoBOM
Copy-Item -LiteralPath "$PSScriptRoot/builder/on-device-build.py", "$PSScriptRoot/builder/LauncherSaveProvider.java" -Destination $assets
Copy-Item -LiteralPath "$PSScriptRoot/../patches/performance.json", "$PSScriptRoot/../patches/LauncherMenu.java", "$PSScriptRoot/../patches/LauncherMods.java", "$PSScriptRoot/../patches/LauncherSquads.java" -Destination $assets
$menu = (New-Item -ItemType Directory -Path (Join-Path $assets 'menu')).FullName
foreach ($texture in 'flare','flare-shadow','flare-soft-shadow','darksand1','darksand2','darksand3','dune-wall1','dune-wall2','dune-wall-large',
    'ore-coal1','ore-coal2','ore-coal3','basalt-boulder1','basalt-boulder2') {
    Copy-Item -LiteralPath (Join-Path $MenuAssets "$texture.png") -Destination $menu
}

function Run([string]$command, [string[]]$parameters) {
    & $command @parameters
    if ($LASTEXITCODE -ne 0) { throw "$command returned $LASTEXITCODE" }
}

Run "$tools/aapt2.exe" @('compile', '--dir', "$PSScriptRoot/res", '-o', "$res/assets.zip")
$manifestPath = "$PSScriptRoot/AndroidManifest.xml"
[xml]$manifest = Get-Content -Raw -LiteralPath $manifestPath
$namespace = 'http://schemas.android.com/apk/res/android'
if ($VersionCode -gt 0) {
    $manifest.manifest.SetAttribute('versionCode', $namespace, [string]$VersionCode) | Out-Null
}
if ($Debuggable) { $manifest.manifest.application.SetAttribute('debuggable', $namespace, 'true') | Out-Null }
if ($ReleaseVersion -gt 0) {
    $manifest.manifest.SetAttribute('versionName', $namespace, "v$ReleaseVersion") | Out-Null
    $metadata = $manifest.CreateElement('meta-data')
    $metadata.SetAttribute('name', $namespace, 'io.github.tayaxx.mindustrylauncher.PUBLIC_RELEASE') | Out-Null
    $metadata.SetAttribute('value', $namespace, 'true') | Out-Null
    $manifest.manifest.application.AppendChild($metadata) | Out-Null
}
$manifestPath = Join-Path $stage 'AndroidManifest.xml'
$manifest.Save($manifestPath)
$argsList = @('link', '-I', $android, '--manifest', $manifestPath, '--java', $gen,
    '-o', $unsigned, "$res/assets.zip")
Run "$tools/aapt2.exe" $argsList
$sources = @(Get-ChildItem -LiteralPath "$PSScriptRoot/src", $gen -Filter '*.java' -File -Recurse |
    Select-Object -ExpandProperty FullName)
Run "$env:JAVA_HOME/bin/javac.exe" (@('-encoding', 'UTF-8', '--release', '11', '-classpath', $android, '-d', $classes) + $sources)
Run "$env:JAVA_HOME/bin/jar.exe" @('--create', '--file', "$stage/classes.jar", '-C', $classes, '.')
Run "$env:JAVA_HOME/bin/java.exe" @('-cp', "$tools/lib/d8.jar", 'com.android.tools.r8.D8', '--lib', $android,
    '--min-api', '28', '--output', $dex, "$stage/classes.jar")
Run "$env:JAVA_HOME/bin/jar.exe" @('--update', '--file', $unsigned, '-C', $dex, 'classes.dex',
    '-C', $stage, 'assets', '-C', $runtimeRoot, 'lib')
Run "$tools/zipalign.exe" @('-P', '16', '-f', '4', $unsigned, $aligned)
[void](New-Item -ItemType Directory -Force -Path (Split-Path -Parent $Output))
Run "$env:JAVA_HOME/bin/java.exe" @('-jar', "$tools/lib/apksigner.jar", 'sign', '--ks', $KeyStore,
    '--ks-key-alias', $KeyAlias, '--ks-pass', 'env:MINDUSTRY_APK_STORE_PASSWORD', '--key-pass',
    'env:MINDUSTRY_APK_STORE_PASSWORD', '--out', $Output, $aligned)
Run "$env:JAVA_HOME/bin/java.exe" @('-jar', "$tools/lib/apksigner.jar", 'verify', '--verbose', $Output)
