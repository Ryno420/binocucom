# Puts a "Binocucom - Pair phone" shortcut on the Desktop that runs pair_phone.cmd.
# Safe to re-run (overwrites the shortcut).
$ErrorActionPreference = 'Stop'
$target = Join-Path $PSScriptRoot 'pair_phone.cmd'
$desktop = [Environment]::GetFolderPath('Desktop')
$lnkPath = Join-Path $desktop 'Binocucom - Pair phone.lnk'
$shell = New-Object -ComObject WScript.Shell
$lnk = $shell.CreateShortcut($lnkPath)
$lnk.TargetPath = $target
$lnk.WorkingDirectory = Split-Path $PSScriptRoot -Parent
$lnk.Description = 'Show the Binocucom pairing QR code'
$lnk.IconLocation = "$env:SystemRoot\System32\shell32.dll,94"
$lnk.Save()
Write-Host "Shortcut created: $lnkPath"
