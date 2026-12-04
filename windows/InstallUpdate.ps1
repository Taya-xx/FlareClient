param([int]$SourcePid)

$ErrorActionPreference = 'Stop'
$folder = Split-Path -Parent $PSScriptRoot
$executable = 'Mindustry Launcher.exe'
$app = Join-Path $folder $executable
$parentProcess = Get-Process -Id $SourcePid -ErrorAction SilentlyContinue
if ($parentProcess -and !$parentProcess.WaitForExit(60000)) { exit 1 }

$files = @(Get-ChildItem -LiteralPath $PSScriptRoot -File | Where-Object {
    $_.Name -ceq $executable -or $_.Extension -ceq '.dll'
} | Sort-Object @{Expression = { $_.Name -ceq $executable }})
$installed = [System.Collections.Generic.List[string]]::new()
$backups = [System.Collections.Generic.List[string]]::new()
$ready = $false
try {
    foreach ($file in $files) {
        $target = Join-Path $folder $file.Name
        if ([IO.File]::Exists($target)) {
            [IO.File]::Move($target, (Join-Path $PSScriptRoot ($file.Name + '.old')))
            $backups.Add($file.Name)
        }
        [IO.File]::Move($file.FullName, $target)
        $installed.Add($file.Name)
    }
    Start-Process -FilePath $app -WorkingDirectory $folder
    $ready = $true
} catch {
    foreach ($name in $installed) { [IO.File]::Delete((Join-Path $folder $name)) }
    foreach ($name in $backups) {
        [IO.File]::Move((Join-Path $PSScriptRoot ($name + '.old')), (Join-Path $folder $name))
    }
    Start-Process -FilePath $app -ArgumentList '--skip-launcher-update' -WorkingDirectory $folder
    $ready = $true
} finally {
    if ($ready) {
        foreach ($file in Get-ChildItem -LiteralPath $PSScriptRoot -File) { [IO.File]::Delete($file.FullName) }
        [IO.Directory]::Delete($PSScriptRoot)
    }
}
