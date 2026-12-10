param(
    [Parameter(Mandatory)][string] $StreamlineSdk,
    [Parameter(Mandatory)][string] $Clang,
    [Parameter(Mandatory)][string] $OutputDirectory,
    [switch] $BridgeOnly
)
$ErrorActionPreference = 'Stop'
$archive = (Resolve-Path -LiteralPath $StreamlineSdk).ProviderPath
$compiler = (Resolve-Path -LiteralPath $Clang).ProviderPath
$expected = '32041E51DB0CAB709A271B72A352281B690C2ABBD669A827809401A5DD23956B'
if ((Get-FileHash -LiteralPath $archive).Hash -ne $expected) {
    throw 'Expected the official x64 Streamline SDK archive streamline-sdk-v2.14.16.zip.'
}
$out = [IO.Path]::GetFullPath($OutputDirectory)
if (Test-Path -LiteralPath $out) { throw 'Use a new output directory for the DLSS runtime.' }
$sdk = New-Item -ItemType Directory -Path (Join-Path ([IO.Path]::GetTempPath()) ('flare-streamline-' + [Guid]::NewGuid().ToString('N')))
try {
    $plugins = 'sl.interposer.dll', 'sl.common.dll', 'sl.reflex.dll', 'sl.pcl.dll', 'sl.dlss_g.dll', 'nvngx_dlssg.dll'
    $notices = 'nvngx_dlss.license.txt', 'reflex.license.txt'
    $members = @($plugins + $notices | ForEach-Object { 'bin/x64/' + $_ })
    & tar.exe -xf $archive -C $sdk.FullName include license.txt @members
    if ($LASTEXITCODE -ne 0) { throw 'Could not extract the Streamline SDK.' }
    foreach ($plugin in $plugins) {
        $file = Join-Path $sdk "bin/x64/$plugin"
        $signature = Get-AuthenticodeSignature -LiteralPath $file
        if ($signature.Status -ne 'Valid' -or $signature.SignerCertificate.Subject -notmatch '(?:^|, )CN=NVIDIA Corporation(?:,|$)') {
            throw "The NVIDIA signature could not be verified for $plugin."
        }
    }

    $library = Join-Path $sdk 'FlareDlss.dll'
    $libraries = '-lopengl32', '-ld3d12', '-ld3d11', '-ldxgi', '-ld3dcompiler', '-lgdi32', '-luser32'
    $shader = Get-Content -LiteralPath "$PSScriptRoot/motion.hlsl" -Raw -Encoding utf8
    $header = 'inline constexpr char flareMotionSource[] = R"FLARE_MOTION(' + $shader + ')FLARE_MOTION";'
    [IO.File]::WriteAllText((Join-Path $sdk 'FlareDlssMotion.h'), $header)
    & $compiler '-std=c++20' '-O2' '-static' '-shared' "-I$($sdk.FullName)/include" "-I$($sdk.FullName)" "$PSScriptRoot/FlareDlss.cpp" '-o' $library @libraries
    if ($LASTEXITCODE -ne 0) { throw 'The DLSS presentation bridge could not be built.' }

    New-Item -ItemType Directory -Path $out | Out-Null
    Copy-Item -LiteralPath $library -Destination $out
    if (!$BridgeOnly) {
        foreach ($name in $plugins + $notices) {
            Copy-Item -LiteralPath (Join-Path $sdk "bin/x64/$name") -Destination $out
        }
        Copy-Item -LiteralPath (Join-Path $sdk 'license.txt') -Destination (Join-Path $out 'Streamline.LICENSE.txt')
    }
    Write-Output $out
} finally {
    $resolved = (Resolve-Path -LiteralPath $sdk.FullName).ProviderPath
    $tempRoot = (Resolve-Path -LiteralPath ([IO.Path]::GetTempPath())).ProviderPath.TrimEnd('\')
    if ($resolved.StartsWith($tempRoot + '\flare-streamline-', [StringComparison]::OrdinalIgnoreCase)) {
        Remove-Item -LiteralPath $resolved -Recurse
    }
}
