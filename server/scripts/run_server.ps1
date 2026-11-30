# Binocucom server launcher. SOURCE lives on Drive (server\scripts\run_server.ps1);
# install_task.ps1 copies it to %LOCALAPPDATA%\Binocucom\run_server.ps1, because the
# scheduled task starts at logon, before Google Drive has mounted G:.
#
# Waits for G:\My Drive\Binocucom\server\main.py, then runs serve.py (127.0.0.1:4545)
# from the off-Drive venv, restarting it whenever it exits. One launcher at a time.
param(
    [string]$ServerDir = 'G:\My Drive\Binocucom\server'
)
$ErrorActionPreference = 'Continue'

$state     = Join-Path $env:LOCALAPPDATA 'Binocucom'
$logs      = Join-Path $state 'logs'
$buildRoot = Join-Path $env:LOCALAPPDATA 'BinocucomBuild'
$py        = Join-Path $buildRoot 'venv\Scripts\python.exe'
$log       = Join-Path $logs 'launcher.log'
$errLog    = Join-Path $logs 'last_stderr.log'
$outLog    = Join-Path $logs 'last_stdout.log'
New-Item -ItemType Directory -Force -Path $logs | Out-Null

$env:PYTHONPYCACHEPREFIX = Join-Path $buildRoot 'pycache'
$env:PYTHONUNBUFFERED    = '1'

function Write-LauncherLog([string]$msg) {
    $line = '{0} {1}' -f (Get-Date -Format 'yyyy-MM-dd HH:mm:ss'), $msg
    [System.IO.File]::AppendAllText($log, $line + [Environment]::NewLine)
}

$created = $false
$mutex = New-Object System.Threading.Mutex($true, 'Local\BinocucomServerLauncher', [ref]$created)
if (-not $created) { Write-LauncherLog 'another launcher is already running; exiting'; exit 0 }

try {
    while ($true) {
        if ((Test-Path -LiteralPath $log) -and ((Get-Item -LiteralPath $log).Length -gt 1MB)) {
            Move-Item -LiteralPath $log -Destination "$log.1" -Force
        }

        $main = Join-Path $ServerDir 'main.py'
        if (-not (Test-Path -LiteralPath $main)) {
            Write-LauncherLog "waiting for $main (Google Drive not mounted yet?)"
            while (-not (Test-Path -LiteralPath $main)) { Start-Sleep -Seconds 10 }
            Write-LauncherLog 'Drive is up'
        }
        if (-not (Test-Path -LiteralPath $py)) {
            Write-LauncherLog "venv missing ($py). Run server\scripts\setup_venv.ps1. Retrying in 60s"
            Start-Sleep -Seconds 60
            continue
        }

        Write-LauncherLog 'starting serve.py'
        $p = Start-Process -FilePath $py -ArgumentList 'serve.py' -WorkingDirectory $ServerDir `
                -NoNewWindow -Wait -PassThru -RedirectStandardError $errLog -RedirectStandardOutput $outLog
        Write-LauncherLog ("serve.py exited with code {0}; restarting in 5s (see logs\server.log, logs\last_stderr.log)" -f $p.ExitCode)
        Start-Sleep -Seconds 5
    }
}
finally {
    $mutex.ReleaseMutex()
}
