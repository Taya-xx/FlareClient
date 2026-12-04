param(
    [Parameter(Mandatory = $true)][string]$Sdk,
    [Parameter(Mandatory = $true)][string]$Java,
    [Parameter(Mandatory = $true)][string]$KeyStore,
    [string]$KeyAlias = 'mindustry-launcher',
    [ValidateRange(0, 2100000000)][int]$ReleaseVersion = 0,
    [string]$Output = (Join-Path $PSScriptRoot 'build/Mindustry-Launcher-v1.apk')
)

$ErrorActionPreference = 'Stop'
$env:JAVA_HOME = (Resolve-Path -LiteralPath $Java).Path
$sdkRoot = (Resolve-Path -LiteralPath $Sdk).Path
$android = Join-Path $sdkRoot 'platforms/android-35/android.jar'
$tools = Join-Path $sdkRoot 'build-tools/35.0.1'
$stage = Join-Path ([System.IO.Path]::GetTempPath()) ('mindustry-launcher-apk-' + [guid]::NewGuid().ToString('N'))
$res = (New-Item -ItemType Directory -Path (Join-Path $stage 'res')).FullName
$gen = (New-Item -ItemType Directory -Path (Join-Path $stage 'generated')).FullName
$classes = (New-Item -ItemType Directory -Path (Join-Path $stage 'classes')).FullName
$dex = (New-Item -ItemType Directory -Path (Join-Path $stage 'dex')).FullName
$unsigned = Join-Path $stage 'unsigned.apk'
$aligned = Join-Path $stage 'aligned.apk'

function Run([string]$command, [string[]]$parameters) {
    & $command @parameters
    if ($LASTEXITCODE -ne 0) { throw "$command returned $LASTEXITCODE" }
}

Run "$tools/aapt2.exe" @('compile', '--dir', "$PSScriptRoot/res", '-o', "$res/assets.zip")
$manifestPath = "$PSScriptRoot/AndroidManifest.xml"
if ($ReleaseVersion -gt 0) {
    [xml]$manifest = Get-Content -Raw -LiteralPath $manifestPath
    $namespace = 'http://schemas.android.com/apk/res/android'
    $manifest.manifest.SetAttribute('versionCode', $namespace, [string]$ReleaseVersion) | Out-Null
    $manifest.manifest.SetAttribute('versionName', $namespace, "v$ReleaseVersion") | Out-Null
    $metadata = $manifest.CreateElement('meta-data')
    $metadata.SetAttribute('name', $namespace, 'io.github.tayaxx.mindustrylauncher.PUBLIC_RELEASE') | Out-Null
    $metadata.SetAttribute('value', $namespace, 'true') | Out-Null
    $manifest.manifest.application.AppendChild($metadata) | Out-Null
    $manifestPath = Join-Path $stage 'AndroidManifest.xml'
    $manifest.Save($manifestPath)
}
$argsList = @('link', '-I', $android, '--manifest', $manifestPath, '--java', $gen,
    '-o', $unsigned, "$res/assets.zip")
if (Test-Path -LiteralPath "$PSScriptRoot/assets") { $argsList += @('-A', "$PSScriptRoot/assets") }
Run "$tools/aapt2.exe" $argsList
$sources = @(Get-ChildItem -LiteralPath "$PSScriptRoot/src", $gen -Filter '*.java' -File -Recurse |
    Select-Object -ExpandProperty FullName)
Run "$env:JAVA_HOME/bin/javac.exe" (@('-encoding', 'UTF-8', '--release', '11', '-classpath', $android, '-d', $classes) + $sources)
Run "$env:JAVA_HOME/bin/jar.exe" @('--create', '--file', "$stage/classes.jar", '-C', $classes, '.')
Run "$env:JAVA_HOME/bin/java.exe" @('-cp', "$tools/lib/d8.jar", 'com.android.tools.r8.D8', '--lib', $android,
    '--min-api', '28', '--output', $dex, "$stage/classes.jar")
Run "$env:JAVA_HOME/bin/jar.exe" @('--update', '--file', $unsigned, '-C', $dex, 'classes.dex')
Run "$tools/zipalign.exe" @('-p', '-f', '4', $unsigned, $aligned)
[void](New-Item -ItemType Directory -Force -Path (Split-Path -Parent $Output))
Run "$env:JAVA_HOME/bin/java.exe" @('-jar', "$tools/lib/apksigner.jar", 'sign', '--ks', $KeyStore,
    '--ks-key-alias', $KeyAlias, '--ks-pass', 'env:MINDUSTRY_APK_STORE_PASSWORD', '--key-pass',
    'env:MINDUSTRY_APK_STORE_PASSWORD', '--out', $Output, $aligned)
Run "$env:JAVA_HOME/bin/java.exe" @('-jar', "$tools/lib/apksigner.jar", 'verify', '--verbose', $Output)
