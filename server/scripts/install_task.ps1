# Registers the "Binocucom Server" scheduled task: runs the launcher at logon for the
# current user, in the interactive session (so G:\My Drive is visible), with no time limit.
# Re-run after editing run_server.ps1: it re-copies the launcher to %LOCALAPPDATA%\Binocucom.
#
#   powershell -ExecutionPolicy Bypass -File "G:\My Drive\Binocucom\server\scripts\install_task.ps1"
#   powershell -ExecutionPolicy Bypass -File "G:\My Drive\Binocucom\server\scripts\install_task.ps1" -Uninstall
param([switch]$Uninstall)
$ErrorActionPreference = 'Stop'

$taskName = 'Binocucom Server'
$state    = Join-Path $env:LOCALAPPDATA 'Binocucom'
$launcher = Join-Path $state 'run_server.ps1'

if ($Uninstall) {
    & (Join-Path $PSScriptRoot 'stop_server.ps1')
    Unregister-ScheduledTask -TaskName $taskName -Confirm:$false -ErrorAction SilentlyContinue
    Write-Host "Removed task '$taskName'. Launcher copy left at $launcher."
    return
}

New-Item -ItemType Directory -Force -Path $state | Out-Null
Copy-Item -LiteralPath (Join-Path $PSScriptRoot 'run_server.ps1') -Destination $launcher -Force

# Shells started by a packaged app (the Claude desktop app, for one) get new AppData
# folders silently redirected into %LOCALAPPDATA%\Packages\<app>\LocalCache\Local.
# Task Scheduler can't see those, so the task would fail with 0xFFFD0000.
$shadow = Get-ChildItem -Path "$env:LOCALAPPDATA\Packages\*\LocalCache\Local\Binocucom\run_server.ps1" -ErrorAction SilentlyContinue
if ($shadow) {
    throw ("Windows redirected the launcher copy to '{0}' because this shell runs inside a packaged app. " +
           "Delete that Binocucom folder and run this script from a normal PowerShell window (Start menu).") -f $shadow[0].DirectoryName
}

$user      = "$env:USERDOMAIN\$env:USERNAME"
$action    = New-ScheduledTaskAction -Execute 'powershell.exe' `
               -Argument "-NoProfile -NonInteractive -WindowStyle Hidden -ExecutionPolicy Bypass -File `"$launcher`""
$trigger   = New-ScheduledTaskTrigger -AtLogOn -User $user
$principal = New-ScheduledTaskPrincipal -UserId $user -LogonType Interactive -RunLevel Limited
$settings  = New-ScheduledTaskSettingsSet -ExecutionTimeLimit ([TimeSpan]::Zero) -MultipleInstances IgnoreNew `
               -AllowStartIfOnBatteries -DontStopIfGoingOnBatteries -StartWhenAvailable

Register-ScheduledTask -TaskName $taskName -Action $action -Trigger $trigger -Principal $principal `
    -Settings $settings -Force `
    -Description 'Binocucom phone bridge (127.0.0.1:4545, published by tailscale serve). Source: G:\My Drive\Binocucom\server' | Out-Null

Write-Host "Registered '$taskName' for $user. Start it now with: Start-ScheduledTask -TaskName '$taskName'"
